package app.whereuat.festival;

import app.whereuat.festival.FestivalArea.Cell;
import app.whereuat.group.Member;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Redis layout (design §6.2):
 * <pre>
 * {festival}:cell    HASH    userId -> heatmap cell "x:y" of the user's latest position inside the area
 * {festival}:seen    ZSET    userId -> time of that position (epoch s)
 * festival:heatmap   STRING  shown cells as "x:y:people", space separated     PX 3 × interval
 * lock:heatmap       STRING  token of the replica computing this interval      PX ~interval
 * </pre>
 * The two presence keys share the {@code {festival}} hash tag, so they change together in one Lua script. Only the
 * cell is kept, not the position: the exact position stays in {@code loc:{userId}} for the user's groups.
 */
@Component
@RequiredArgsConstructor
public class FestivalStore {
    static final String CELLS = "{festival}:cell";
    static final String SEEN = "{festival}:seen";
    static final String HEATMAP = "festival:heatmap";
    static final String LOCK = "lock:heatmap";

    private static final RedisScript<Long> RECORD = RedisScript.of("""
            redis.call('HSET', KEYS[1], ARGV[1], ARGV[2])
            return redis.call('ZADD', KEYS[2], ARGV[3], ARGV[1])
            """, Long.class);

    private static final RedisScript<Long> FORGET = RedisScript.of("""
            redis.call('HDEL', KEYS[1], ARGV[1])
            return redis.call('ZREM', KEYS[2], ARGV[1])
            """, Long.class);

    /** Drops users last seen before {@code ARGV[1]} (epoch s) and returns the cells of everyone left. */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ACTIVE_CELLS = RedisScript.of("""
            local stale = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', '(' .. ARGV[1])
            for i = 1, #stale, 1000 do
              redis.call('HDEL', KEYS[1], unpack(stale, i, math.min(i + 999, #stale)))
            end
            redis.call('ZREMRANGEBYSCORE', KEYS[2], '-inf', '(' .. ARGV[1])
            return redis.call('HVALS', KEYS[1])
            """, List.class);

    private final StringRedisTemplate redis;
    private final FestivalArea area;

    /** Called for every saved location; positions outside the area are ignored and age out of the window. */
    public void record(String userId, Member.Location location) {
        if (!area.contains(location.lat(), location.lng())) {
            return;
        }
        var cell = area.cellOf(location.lat(), location.lng());
        redis.execute(RECORD, List.of(CELLS, SEEN), userId, cell.key(),
                Long.toString(location.timestamp().getEpochSecond()));
    }

    public void forget(String userId) {
        redis.execute(FORGET, List.of(CELLS, SEEN), userId);
    }

    /** The shown cells and their head counts, or an empty map before the first computation. */
    public Map<Cell, Integer> heatmap() {
        var encoded = redis.opsForValue().get(HEATMAP);
        var cells = new LinkedHashMap<Cell, Integer>();
        if (encoded != null && !encoded.isBlank()) {
            for (var entry : encoded.split(" ")) {
                int split = entry.lastIndexOf(':');
                cells.put(Cell.parse(entry.substring(0, split)), Integer.parseInt(entry.substring(split + 1)));
            }
        }
        return cells;
    }

    @SuppressWarnings("unchecked")
    List<String> activeCells(Instant since) {
        return (List<String>) redis.execute(ACTIVE_CELLS, List.of(CELLS, SEEN), Long.toString(since.getEpochSecond()));
    }

    void saveHeatmap(Map<Cell, Integer> cells, Duration ttl) {
        var encoded = cells.entrySet().stream()
                .map(entry -> entry.getKey().key() + ":" + entry.getValue())
                .collect(Collectors.joining(" "));
        redis.opsForValue().set(HEATMAP, encoded, ttl);
    }

    boolean tryLead(String token, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LOCK, token, ttl));
    }
}
