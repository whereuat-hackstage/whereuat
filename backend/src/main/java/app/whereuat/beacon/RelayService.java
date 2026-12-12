package app.whereuat.beacon;

import app.whereuat.common.RedisWrites;
import app.whereuat.group.Member;
import app.whereuat.location.LocationService;
import app.whereuat.realtime.GroupChannel;
import app.whereuat.realtime.MembershipCache;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Offline relay (design §8.8). A phone without internet keeps advertising its beacon id over Bluetooth; phones
 * nearby that are online report the ids they hear with their own position. When the beacon's owner hasn't sent a
 * position of their own for {@link #STALE_AFTER}, the reporter's position becomes theirs, marked {@code src=ble},
 * and goes to their groups like any other location.
 */
@Service
@RequiredArgsConstructor
public class RelayService {
    /** Same pace as locations: one report per 4 s per phone. */
    private static final Duration MIN_INTERVAL = Duration.ofSeconds(4);
    /** An online phone saves its position every 15 s, so 60 s without one means it's offline. */
    static final Duration STALE_AFTER = Duration.ofSeconds(60);
    /** A relayed position is replaced at most this often, unless a phone closer to the user reports it. */
    static final Duration RELAY_EVERY = Duration.ofSeconds(15);
    /** Typical advertised power at 1 m and free-space path loss, to turn signal strength into metres. */
    private static final double RSSI_AT_1M = -59;
    private static final double PATH_LOSS = 2.0;
    private static final double MAX_DISTANCE_M = 50;

    /**
     * Replaces {@code loc:{userId}} with a relayed position, unless the user hasn't shared a position of their own in
     * the last day (the key's TTL: users who don't share are never located this way), their own position is fresher
     * than ARGV[2] s, or an earlier relayed one is younger than ARGV[3] s and came from a phone at least as close.
     * ARGV: now (epoch s), stale after, relay every, rssi, then TTL (ms) and the fields. Returns 1 if replaced.
     */
    private static final RedisScript<Long> RELAY = RedisScript.of("""
            local current = redis.call('HMGET', KEYS[1], 'ts', 'src', 'rssi')
            if not current[1] then
              return 0
            end
            local age = tonumber(ARGV[1]) - tonumber(current[1])
            if current[2] == 'ble' then
              if age < tonumber(ARGV[3]) and tonumber(ARGV[4]) <= tonumber(current[3] or '-1000') then
                return 0
              end
            elseif age < tonumber(ARGV[2]) then
              return 0
            end
            redis.call('DEL', KEYS[1])
            redis.call('HSET', KEYS[1], unpack(ARGV, 6))
            redis.call('PEXPIRE', KEYS[1], ARGV[5])
            return 1
            """, Long.class);

    private final BeaconStore beacons;
    private final StringRedisTemplate redis;
    private final LocationService locations;
    private final MembershipCache membershipCache;
    private final GroupChannel groupChannel;
    private final Clock clock;
    private final MeterRegistry meters;
    /** Reporter userId -> time of their last accepted report. */
    private final Map<String, Instant> lastReport = new ConcurrentHashMap<>();

    public void ingest(String reporterId, SightingMessage message) {
        var now = clock.instant();
        var admitted = new boolean[1];
        lastReport.compute(reporterId, (id, last) -> {
            admitted[0] = last == null || !now.isBefore(last.plus(MIN_INTERVAL));
            return admitted[0] ? now : last;
        });
        if (!admitted[0]) {
            meters.counter("whereuat.relay.throttled").increment();
            return;
        }

        // The same beacon can be heard several times in one window: keep the strongest signal.
        var strongest = new LinkedHashMap<String, Integer>();
        for (var beacon : message.beacons()) {
            strongest.merge(beacon.id(), beacon.rssi(), Math::max);
        }
        var timestamp = Instant.ofEpochSecond(now.getEpochSecond());
        strongest.forEach((beaconId, rssi) -> beacons.userOf(beaconId)
                .filter(userId -> !userId.equals(reporterId))
                .ifPresentOrElse(
                        userId -> relay(userId, message, rssi, timestamp),
                        () -> meters.counter("whereuat.relay.unknown").increment()));
    }

    private void relay(String userId, SightingMessage message, int rssi, Instant timestamp) {
        var accuracy = Math.round((message.acc() == null ? 0 : message.acc()) + distanceMetres(rssi));
        var location = new Member.Location(LocationService.round(message.lat()), LocationService.round(message.lng()),
                (double) accuracy, null, timestamp, Member.Location.RELAYED);
        var fields = LocationService.toHash(location);
        fields.put("rssi", Integer.toString(rssi));
        var args = new ArrayList<Object>();
        args.add(Long.toString(timestamp.getEpochSecond()));
        args.add(Long.toString(STALE_AFTER.toSeconds()));
        args.add(Long.toString(RELAY_EVERY.toSeconds()));
        args.add(Integer.toString(rssi));
        args.addAll(List.of(RedisWrites.ttlAndFields(fields, LocationService.LOCATION_TTL)));
        if (!Long.valueOf(1).equals(redis.execute(RELAY, List.of(LocationService.key(userId)), args.toArray()))) {
            meters.counter("whereuat.relay.skipped").increment();
            return;
        }
        meters.counter("whereuat.relay.accepted").increment();
        locations.recordForHeatmap(userId, location);
        groupChannel.publishLocation(membershipCache.groupsOf(userId), userId, location);
    }

    /** Rough distance from signal strength, capped: Bluetooth rarely reaches further at a crowded festival. */
    static double distanceMetres(int rssi) {
        var metres = Math.pow(10, (RSSI_AT_1M - rssi) / (10 * PATH_LOSS));
        return Math.clamp(metres, 1, MAX_DISTANCE_M);
    }

    @EventListener
    void forget(SessionDisconnectEvent event) {
        if (event.getUser() != null) {
            lastReport.remove(event.getUser().getName());
        }
    }
}
