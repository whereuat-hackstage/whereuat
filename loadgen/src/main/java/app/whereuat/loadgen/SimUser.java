package app.whereuat.loadgen;

import java.net.URI;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * One simulated phone (design §17.3), run on its own virtual thread: one WebSocket, a location every 5 s,
 * and, for watchers, one group map open at a time. Only this thread writes to the socket.
 */
final class SimUser implements WebSocket.Listener {
    static final long SEND_INTERVAL_MS = 5_000;
    private static final long TIMEOUT_S = 10;
    /** Sends this soon after a watcher subscribes aren't expected: the subscription may not be live yet. */
    private static final long WATCH_GRACE_NS = TimeUnit.SECONDS.toNanos(2);
    private static final long LOST_AFTER_NS = TimeUnit.SECONDS.toNanos(10);
    private static final double METERS_PER_DEGREE = 111_320;
    /** Stationary, walking, driving: 50 / 35 / 15 % (§17.3). */
    private static final double[] SPEEDS = {0, 1.4, 10};

    /** A location this watcher should receive: sent by {@code seq}-th message, through {@code groupId}. */
    private record Pending(String groupId, long seq, long sentNanos) {
    }

    final String id;
    final Set<String> groups = ConcurrentHashMap.newKeySet();
    final boolean watcher;
    private final String token;
    private final Simulator sim;

    private final double speed;
    private final int battery;
    private double lat;
    private double lng;
    private double targetLat;
    private double targetLng;
    private final double homeLat;
    private final double homeLng;
    private long seq;
    private long backoffMs = 1_000;

    private volatile WebSocket socket;
    private volatile CompletableFuture<Void> connected;
    /** Connected and subscribed; senders only expect deliveries to online watchers. */
    volatile boolean online;
    /** Set by {@link #dropConnection}, so the failures it causes aren't counted as errors. */
    private volatile boolean dropped;
    private boolean connecting;
    private final StringBuilder partial = new StringBuilder();

    volatile String watchedGroup;
    private volatile long watchingSince;
    private long watchUntil;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Map<String, Long> lastSeq = new ConcurrentHashMap<>();

    SimUser(String id, String token, Iterable<String> groupIds, boolean watcher, Simulator sim) {
        this.id = id;
        this.token = token;
        this.watcher = watcher;
        this.sim = sim;
        groupIds.forEach(groups::add);
        var random = ThreadLocalRandom.current();
        double mode = random.nextDouble();
        speed = SPEEDS[mode < 0.5 ? 0 : mode < 0.85 ? 1 : 2];
        battery = random.nextInt(20, 101);
        var point = sim.randomPoint();
        homeLat = lat = point[0];
        homeLng = lng = point[1];
        point = sim.randomPoint();
        targetLat = point[0];
        targetLng = point[1];
    }

    /** Body of this user's virtual thread. */
    void run() {
        sleep(ThreadLocalRandom.current().nextLong(SEND_INTERVAL_MS));
        long next = System.currentTimeMillis();
        while (!sim.stopping()) {
            if (socket == null && !connect()) {
                sleep(backoffMs + ThreadLocalRandom.current().nextLong(backoffMs));
                backoffMs = Math.min(backoffMs * 2, 30_000);
                continue;
            }
            switchWatchIfDue();
            long sentAt = System.currentTimeMillis();
            sendLocation();
            // Fixed cadence from the actual send: per-message jitter, or a late send after a reconnect, would put
            // some gaps under the backend's 4 s throttle.
            next = Math.max(next, sentAt) + SEND_INTERVAL_MS;
            sleep(next - System.currentTimeMillis());
        }
        var current = socket;
        if (current != null) {
            current.abort();
        }
    }

    String token() {
        return token;
    }

    boolean isConnected() {
        return socket != null;
    }

    /** Signal loss: the connection drops and the user's thread reconnects with backoff. */
    void dropConnection() {
        var current = socket;
        if (current != null) {
            dropped = true;
            current.abort();
            disconnected(current);
        }
    }

    /** Called by a sender on this replica of the simulator when this watcher should get its location. */
    void expect(String senderId, double lat, double lng, String groupId, long seq, long sentNanos) {
        if (online && groupId.equals(watchedGroup) && sentNanos - watchingSince > WATCH_GRACE_NS) {
            pending.put(key(senderId, lat, lng), new Pending(groupId, seq, sentNanos));
        }
    }

    /** The send failed: nothing will arrive. */
    void unexpect(String senderId, double lat, double lng) {
        pending.remove(key(senderId, lat, lng));
    }

    /** Counts expected locations that never arrived; run every second. */
    void sweep(long now) {
        var group = watchedGroup;
        pending.values().removeIf(p -> {
            if (!p.groupId().equals(group)) {
                return true;
            }
            if (now - p.sentNanos() > LOST_AFTER_NS) {
                sim.lost.increment();
                return true;
            }
            return false;
        });
    }

    private boolean connect() {
        long started = System.nanoTime();
        connected = new CompletableFuture<>();
        dropped = false;
        connecting = true;
        partial.setLength(0);
        WebSocket ws = null;
        try {
            ws = sim.http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(TIMEOUT_S))
                    .buildAsync(sim.wsUri, this).get(TIMEOUT_S, TimeUnit.SECONDS);
            socket = ws;
            // The client wants server heartbeats every 20 s (§8.6); its own locations keep the other direction busy.
            send(Stomp.frame("CONNECT", "", "accept-version", "1.2", "host", sim.wsUri.getHost(),
                    "heart-beat", "0,20000", "Authorization", "Bearer " + token));
            connected.get(TIMEOUT_S, TimeUnit.SECONDS);
            send(Stomp.frame("SUBSCRIBE", "", "id", "q", "destination", "/user/queue/locations"));
            if (watchedGroup != null && groups.contains(watchedGroup)) {
                watch(watchedGroup);
            } else {
                watchedGroup = null;
            }
            sim.connectMs.record(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            sim.connects.increment();
            backoffMs = 1_000;
            online = true;
            return true;
        } catch (Exception e) {
            if (!dropped) {
                sim.connectFailures.increment();
                sim.failed("connect", e);
            }
            if (ws != null) {
                ws.abort();
                disconnected(ws);
            }
            return false;
        } finally {
            connecting = false;
        }
    }

    private void switchWatchIfDue() {
        if (!watcher || (watchedGroup != null && System.currentTimeMillis() < watchUntil
                && groups.contains(watchedGroup))) {
            return;
        }
        if (watchedGroup != null) {
            send(Stomp.frame("UNSUBSCRIBE", "", "id", "g"));
            sim.unwatch(this, watchedGroup);
            watchedGroup = null;
        }
        var choices = new ArrayList<>(groups);
        if (!choices.isEmpty()) {
            watch(choices.get(ThreadLocalRandom.current().nextInt(choices.size())));
            // Switch group every 1–5 min (§17.3).
            watchUntil = System.currentTimeMillis() + ThreadLocalRandom.current().nextLong(60_000, 300_001);
        }
    }

    private void watch(String groupId) {
        watchedGroup = groupId;
        watchingSince = System.nanoTime();
        sim.watch(this, groupId);
        send(Stomp.frame("SUBSCRIBE", "", "id", "g", "destination", "/topic/group." + groupId));
    }

    private void sendLocation() {
        move();
        double sentLat = round(lat + (speed == 0 ? jitterDegrees() : 0));
        double sentLng = round(lng + (speed == 0 ? jitterDegrees() / Math.cos(Math.toRadians(lat)) : 0));
        var json = "{\"lat\":%s,\"lng\":%s,\"acc\":%d,\"bat\":%d}".formatted(sentLat, sentLng,
                ThreadLocalRandom.current().nextInt(5, 21), battery);
        // Expect before sending: a fast delivery can reach a watcher before sendText returns.
        seq++;
        long now = System.nanoTime();
        var expecting = new ArrayList<SimUser>();
        for (var groupId : groups) {
            for (var watcherUser : sim.watchersOf(groupId)) {
                if (watcherUser != this) {
                    watcherUser.expect(id, sentLat, sentLng, groupId, seq, now);
                    expecting.add(watcherUser);
                }
            }
        }
        if (send(Stomp.frame("SEND", json, "destination", "/app/location", "content-type", "application/json"))) {
            sim.sent.increment();
        } else {
            expecting.forEach(watcherUser -> watcherUser.unexpect(id, sentLat, sentLng));
        }
    }

    /** Random walk between waypoints at this user's speed. */
    private void move() {
        if (speed == 0) {
            lat = homeLat;
            lng = homeLng;
            return;
        }
        double step = speed * SEND_INTERVAL_MS / 1000.0;
        double cos = Math.cos(Math.toRadians(lat));
        double dy = (targetLat - lat) * METERS_PER_DEGREE;
        double dx = (targetLng - lng) * METERS_PER_DEGREE * cos;
        double distance = Math.hypot(dx, dy);
        if (distance <= step) {
            lat = targetLat;
            lng = targetLng;
            var point = sim.randomPoint();
            targetLat = point[0];
            targetLng = point[1];
        } else {
            lat += (targetLat - lat) * step / distance;
            lng += (targetLng - lng) * step / distance;
        }
    }

    /** GPS noise of ±5 m for stationary users. */
    private static double jitterDegrees() {
        return ThreadLocalRandom.current().nextDouble(-5, 5) / METERS_PER_DEGREE;
    }

    /** Same rounding as the backend (5 decimals), so a received location matches the one sent exactly. */
    static double round(double coordinate) {
        return Math.round(coordinate * 100_000) / 100_000.0;
    }

    private static String key(String userId, double lat, double lng) {
        return userId + '|' + lat + '|' + lng;
    }

    private boolean send(String frame) {
        var ws = socket;
        if (ws == null) {
            return false;
        }
        try {
            ws.sendText(frame, true).get(TIMEOUT_S, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            if (!dropped && !connecting) {
                sim.sendErrors.increment();
                sim.failed("send", e);
            }
            ws.abort();
            disconnected(ws);
            return false;
        }
    }

    private void disconnected(WebSocket ws) {
        if (socket == ws) {
            socket = null;
            online = false;
            pending.clear();
            if (watchedGroup != null) {
                sim.unwatch(this, watchedGroup);
            }
            connected.completeExceptionally(new IllegalStateException("closed"));
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            var frame = Stomp.parse(partial.toString());
            partial.setLength(0);
            if (frame != null) {
                handle(frame);
            }
        }
        ws.request(1);
        return null;
    }

    void handle(Stomp frame) {
        switch (frame.command()) {
            case "CONNECTED" -> connected.complete(null);
            // Only the locations queue; group topics carry events (#42), not locations.
            case "MESSAGE" -> {
                if ("q".equals(frame.headers().get("subscription"))) {
                    received(frame.body());
                }
            }
            case "ERROR" -> {
                sim.errorFrames.increment();
                var error = new IllegalStateException(frame.headers().get("message"));
                sim.failed("ERROR frame", error);
                var group = watchedGroup;
                if ("FORBIDDEN".equals(error.getMessage()) && group != null) {
                    // Not a member any more (e.g. Redis no longer matches the seeded plan): stop watching it.
                    groups.remove(group);
                }
                connected.completeExceptionally(error);
            }
            default -> { }
        }
    }

    /** A {@code /user/queue/locations} frame: a JSON array of {@code {userId, lat, lng, ...}}. */
    private void received(String body) {
        long now = System.nanoTime();
        try {
            for (var update : sim.json.readTree(body)) {
                var sender = update.get("userId").asString();
                var expected = pending.remove(key(sender, update.get("lat").asDouble(), update.get("lng").asDouble()));
                if (expected == null) {
                    // Snapshots and locations sent around a (re)subscribe aren't tracked.
                    sim.untracked.increment();
                    continue;
                }
                sim.latencyMs.record(TimeUnit.NANOSECONDS.toMillis(now - expected.sentNanos()));
                sim.delivered.increment();
                var previous = lastSeq.put(sender, expected.seq());
                if (previous != null && previous > expected.seq()) {
                    sim.outOfOrder.increment();
                    lastSeq.put(sender, previous);
                }
            }
        } catch (RuntimeException e) {
            sim.errorFrames.increment();
            sim.failed("bad frame", e);
        }
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
        disconnected(ws);
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        disconnected(ws);
    }

    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static URI wsUri(URI apiUrl) {
        return URI.create(apiUrl.toString().replaceFirst("^http", "ws").replaceAll("/$", "") + "/ws");
    }
}
