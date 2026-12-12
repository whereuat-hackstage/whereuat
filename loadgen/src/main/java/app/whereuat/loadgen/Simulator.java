package app.whereuat.loadgen;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/**
 * Simulates seeded users over WebSocket and reports what a phone would see (design §17.3, §17.6).
 * Latency and lost/out-of-order updates are measured inside this process: when a user sends a location, every
 * local user watching one of its groups expects that exact position. With several instances, only pairs on the
 * same instance are measured, which is a sample of the whole.
 */
final class Simulator {
    private static final int TOKEN_BATCH = 1_000;
    private static final Duration REPORT_EVERY = Duration.ofSeconds(10);

    // HTTP/1.1: over plain http the default HTTP/2 tries an h2c upgrade first.
    final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .connectTimeout(Duration.ofSeconds(10)).build();
    final JsonMapper json = JsonMapper.builder().build();
    final URI wsUri;

    final LongAdder connects = new LongAdder();
    final LongAdder connectFailures = new LongAdder();
    final LongAdder reconnects = new LongAdder();
    final LongAdder sent = new LongAdder();
    final LongAdder sendErrors = new LongAdder();
    final LongAdder errorFrames = new LongAdder();
    final LongAdder delivered = new LongAdder();
    final LongAdder lost = new LongAdder();
    final LongAdder outOfOrder = new LongAdder();
    final LongAdder untracked = new LongAdder();
    final LongAdder left = new LongAdder();
    final LongAdder joined = new LongAdder();
    final LongAdder churnErrors = new LongAdder();
    final Histogram connectMs = new Histogram();
    final Histogram latencyMs = new Histogram();

    private final SimulatorConfig config;
    private final LoadgenConfig seed;
    private final Map<String, LongAdder> failures = new ConcurrentHashMap<>();
    private final Map<String, Set<SimUser>> watchersByGroup = new ConcurrentHashMap<>();
    private final List<SimUser> users = new ArrayList<>();
    private final CountDownLatch stopped = new CountDownLatch(1);
    private final ExecutorService churnTasks = Executors.newVirtualThreadPerTaskExecutor();

    Simulator(SimulatorConfig config, LoadgenConfig seed) {
        this.config = config;
        this.seed = seed;
        this.wsUri = SimUser.wsUri(config.apiUrl());
    }

    /** Runs for the configured duration; {@code true} if the §17.6 client-side targets were met. */
    boolean run() throws Exception {
        var groupsOf = localGroups();
        var tokens = mintTokens(new ArrayList<>(groupsOf.keySet()));
        var random = ThreadLocalRandom.current();
        groupsOf.forEach((userId, groups) ->
                users.add(new SimUser(userId, tokens.get(userId), groups, random.nextDouble() < config.watcherShare(), this)));
        System.out.printf("Simulating %d users (%d watchers) against %s for %s%n", users.size(),
                users.stream().filter(u -> u.watcher).count(), config.apiUrl(), config.duration());

        long start = System.currentTimeMillis();
        long deadline = start + config.duration().toMillis();
        var threads = new ArrayList<Thread>();
        Thread.ofVirtual().start(() -> rampUp(threads));
        var churn = Thread.ofVirtual().start(this::membershipChurn);
        var drops = Thread.ofVirtual().start(this::connectionChurn);

        long nextReport = start + REPORT_EVERY.toMillis();
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(1_000);
            long now = System.nanoTime();
            users.forEach(user -> user.sweep(now));
            if (System.currentTimeMillis() >= nextReport) {
                report((System.currentTimeMillis() - start) / 1000);
                nextReport += REPORT_EVERY.toMillis();
            }
        }
        stopped.countDown();
        churn.join(Duration.ofSeconds(5));
        // Users waiting to rejoin a group rejoin now, so Redis matches the seeded plan for the next run.
        churnTasks.close();
        drops.join(Duration.ofSeconds(5));
        synchronized (threads) {
            for (var thread : threads) {
                thread.join(Duration.ofSeconds(10));
            }
        }
        return summary();
    }

    boolean stopping() {
        return stopped.getCount() == 0;
    }

    /** Counts a failure by what went wrong, for the summary. */
    void failed(String what, Throwable error) {
        var cause = error.getCause() != null ? error.getCause() : error;
        var reason = what + ": " + cause.getClass().getSimpleName() + " " + cause.getMessage();
        failures.computeIfAbsent(reason.length() > 160 ? reason.substring(0, 160) : reason, r -> new LongAdder())
                .increment();
    }

    Set<SimUser> watchersOf(String groupId) {
        return watchersByGroup.getOrDefault(groupId, Set.of());
    }

    void watch(SimUser user, String groupId) {
        watchersByGroup.computeIfAbsent(groupId, id -> ConcurrentHashMap.newKeySet()).add(user);
    }

    void unwatch(SimUser user, String groupId) {
        var watchers = watchersByGroup.get(groupId);
        if (watchers != null) {
            watchers.remove(user);
        }
    }

    double[] randomPoint() {
        var box = config.bbox();
        var random = ThreadLocalRandom.current();
        return new double[] {random.nextDouble(box[0], box[2]), random.nextDouble(box[1], box[3])};
    }

    /** This instance's users and their groups, from the same deterministic plan the seeder wrote. */
    private Map<String, List<String>> localGroups() {
        var plan = SeedPlan.generate(seed.users(), seed.randomSeed());
        int first = config.firstUser();
        int end = first + config.users();
        var groupsOf = new HashMap<String, List<String>>();
        for (int user = first; user < end; user++) {
            groupsOf.put(Seeder.userId(user), new ArrayList<>());
        }
        for (int group = 0; group < plan.groups().size(); group++) {
            for (int user : plan.groups().get(group)) {
                if (user >= first && user < end) {
                    groupsOf.get(Seeder.userId(user)).add(Seeder.groupId(group));
                }
            }
        }
        return groupsOf;
    }

    /** Access tokens from the backend's load-test endpoint (#6), 1000 users per call. */
    private Map<String, String> mintTokens(List<String> userIds) throws Exception {
        var tokens = new HashMap<String, String>();
        for (int i = 0; i < userIds.size(); i += TOKEN_BATCH) {
            var batch = userIds.subList(i, Math.min(i + TOKEN_BATCH, userIds.size()));
            var request = HttpRequest.newBuilder(config.apiUrl().resolve("/internal/test/tokens"))
                    .header("Content-Type", "application/json")
                    .header("X-Loadtest-Secret", config.loadtestSecret())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("userIds", batch))))
                    .build();
            var data = call(request, "token minting");
            data.get("accessTokens").properties().forEach(entry -> tokens.put(entry.getKey(), entry.getValue().asString()));
        }
        return tokens;
    }

    /** Starts {@code connectsPerSecond} users per second, so the backend sees a ramp, not a wall. */
    private void rampUp(List<Thread> threads) {
        int perTick = Math.max(1, config.connectsPerSecond() / 10);
        for (int i = 0; i < users.size() && !stopping(); i++) {
            var user = users.get(i);
            synchronized (threads) {
                threads.add(Thread.ofVirtual().name(user.id).start(user::run));
            }
            if ((i + 1) % perTick == 0) {
                sleep(100);
            }
        }
    }

    /** Leaves and rejoins groups through the real REST API (§17.3), {@code membershipChurnPerSecond} per second. */
    private void membershipChurn() {
        if (config.membershipChurnPerSecond() <= 0) {
            return;
        }
        long pauseMs = Math.max(1, (long) (1000 / config.membershipChurnPerSecond()));
        while (!stopping()) {
            sleep(pauseMs);
            if (stopping()) {
                break;
            }
            var user = users.get(ThreadLocalRandom.current().nextInt(users.size()));
            var choices = new ArrayList<>(user.groups);
            choices.remove(user.watchedGroup);
            if (user.groups.size() > 1 && !choices.isEmpty()) {
                var groupId = choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
                churnTasks.submit(() -> leaveAndRejoin(user, groupId));
            }
        }
    }

    private void leaveAndRejoin(SimUser user, String groupId) {
        try {
            String joinCode = null;
            for (var group : call(authorized(user, "/me/groups").GET().build(), "my groups")) {
                if (group.get("id").asString().equals(groupId)) {
                    joinCode = group.get("joinCode").asString();
                }
            }
            if (joinCode == null) {
                churnErrors.increment();
                return;
            }
            user.groups.remove(groupId);
            call(authorized(user, "/groups/" + groupId + "/members/" + user.id).DELETE().build(), "leave");
            left.increment();
            stopped.await(ThreadLocalRandom.current().nextLong(10_000, 30_001), TimeUnit.MILLISECONDS);
            call(authorized(user, "/groups/join/" + joinCode).POST(HttpRequest.BodyPublishers.noBody()).build(), "join");
            user.groups.add(groupId);
            joined.increment();
        } catch (Exception e) {
            churnErrors.increment();
            failed("churn", e);
        }
    }

    /** About {@code reconnectSharePerMinute} of users lose their connection each minute (§17.3). */
    private void connectionChurn() {
        double perSecond = users.size() * config.reconnectSharePerMinute() / 60;
        double owed = 0;
        while (!stopping()) {
            sleep(1_000);
            owed += perSecond;
            for (; owed >= 1; owed--) {
                var user = users.get(ThreadLocalRandom.current().nextInt(users.size()));
                if (user.isConnected()) {
                    user.dropConnection();
                    reconnects.increment();
                }
            }
        }
    }

    private HttpRequest.Builder authorized(SimUser user, String path) {
        return HttpRequest.newBuilder(config.apiUrl().resolve(path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + user.token());
    }

    /** The {@code data} of a {@code BaseResponse}, or an exception for any non-2xx. */
    private JsonNode call(HttpRequest request, String what) throws Exception {
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException(what + " failed: HTTP " + response.statusCode() + " " + response.body());
        }
        return json.readTree(response.body()).get("data");
    }

    private void report(long seconds) {
        long connected = users.stream().filter(SimUser::isConnected).count();
        System.out.printf("[%4ds] connected=%d/%d sent=%d delivered=%d lost=%d out-of-order=%d latency %s"
                        + " | connect %s fails=%d | errors send=%d frames=%d | churn left=%d joined=%d errors=%d"
                        + " drops=%d%n",
                seconds, connected, users.size(), sent.sum(), delivered.sum(), lost.sum(), outOfOrder.sum(),
                latencyMs.summary(), connectMs.summary(), connectFailures.sum(), sendErrors.sum(), errorFrames.sum(),
                left.sum(), joined.sum(), churnErrors.sum(), reconnects.sum());
    }

    /** Final numbers against the client-side targets of §17.6. */
    private boolean summary() {
        long attempts = connects.sum() + connectFailures.sum();
        long messages = sent.sum();
        long messageErrors = sendErrors.sum() + errorFrames.sum();
        long expected = delivered.sum() + lost.sum();
        double connectFailRate = attempts == 0 ? 0 : 100.0 * connectFailures.sum() / attempts;
        double errorRate = messages == 0 ? 0 : 100.0 * messageErrors / messages;
        // Lost counts expected deliveries (watcher x location), so it's a share of those, not of locations sent.
        double lostRate = expected == 0 ? 0 : 100.0 * lost.sum() / expected;
        long p95 = latencyMs.percentile(95);
        long p99 = latencyMs.percentile(99);
        // No measured delivery means nothing was checked, which isn't a pass.
        boolean pass = delivered.sum() > 0 && p95 <= 1_500 && p99 <= 3_000 && connectFailRate < 0.1 && errorRate < 0.1
                && lostRate < 0.1;
        System.out.printf("""

                        === Summary (%d users, %s) ===
                        Connects:       %d ok, %d failed (%.3f %%), %s
                        Locations sent: %d, delivered to watchers %d, lost %d (%.3f %%), out of order %d, untracked %d
                        Latency:        %s (target p95 <= 1500, p99 <= 3000)
                        Message errors: %d (%.3f %%): send %d, ERROR or bad frames %d
                        Churn:          left %d, joined %d, errors %d, dropped connections %d
                        Result:         %s
                        """,
                users.size(), config.duration(), connects.sum(), connectFailures.sum(), connectFailRate,
                connectMs.summary(), messages, delivered.sum(), lost.sum(), lostRate, outOfOrder.sum(), untracked.sum(),
                latencyMs.summary(), messageErrors, errorRate, sendErrors.sum(), errorFrames.sum(),
                left.sum(), joined.sum(), churnErrors.sum(), reconnects.sum(), pass ? "PASS" : "FAIL");
        failures.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()))
                .limit(10)
                .forEach(entry -> System.out.printf("  %6d x %s%n", entry.getValue().sum(), entry.getKey()));
        return pass;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
