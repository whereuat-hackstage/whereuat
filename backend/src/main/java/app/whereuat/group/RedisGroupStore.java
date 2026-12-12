package app.whereuat.group;

import app.whereuat.common.RedisWrites;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Redis layout (design §6.2):
 * <pre>
 * group:{groupId}           HASH   name, ownerId, joinCode, createdAt
 * group:{groupId}:members   ZSET   userId -> joinedAt (epoch ms)       source of truth for membership
 * user:{userId}:groups      SET    groupIds                            derived index
 * joincode:{joinCode}       STRING groupId
 * </pre>
 * The braces in the group keys are real Redis Cluster hash tags: a group's hash and member set share a slot,
 * so every group-side change is one Lua script. Changes that also touch the user index or the join code key
 * span slots and are ordered so a reconciliation job (#24) can repair a partial write.
 */
@Component
@RequiredArgsConstructor
public class RedisGroupStore implements GroupStore {
    /** 1 = added, 0 = already in the index, -1 = the user is already in {@code ARGV[2]} groups. */
    private static final RedisScript<Long> RESERVE_INDEX_SLOT = RedisScript.of("""
            if redis.call('SISMEMBER', KEYS[1], ARGV[1]) == 1 then return 0 end
            if redis.call('SCARD', KEYS[1]) >= tonumber(ARGV[2]) then return -1 end
            redis.call('SADD', KEYS[1], ARGV[1])
            return 1
            """, Long.class);

    private static final RedisScript<Long> CREATE = RedisScript.of("""
            redis.call('HSET', KEYS[1], 'name', ARGV[1], 'ownerId', ARGV[2], 'joinCode', ARGV[3], 'createdAt', ARGV[4])
            return redis.call('ZADD', KEYS[2], ARGV[5], ARGV[2])
            """, Long.class);

    /** 1 = joined, 0 = already a member, -1 = group full, -2 = group gone or {@code ARGV[4]} isn't its current code. */
    private static final RedisScript<Long> ADD_MEMBER = RedisScript.of("""
            if redis.call('HGET', KEYS[1], 'joinCode') ~= ARGV[4] then return -2 end
            if redis.call('ZSCORE', KEYS[2], ARGV[1]) then return 0 end
            if redis.call('ZCARD', KEYS[2]) >= tonumber(ARGV[3]) then return -1 end
            redis.call('ZADD', KEYS[2], ARGV[2], ARGV[1])
            return 1
            """, Long.class);

    /** {0} = not a member, {1} = removed, {2, joinCode} = group deleted, {3, newOwnerId} = ownership passed on. */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> REMOVE_MEMBER = RedisScript.of("""
            if redis.call('ZREM', KEYS[2], ARGV[1]) == 0 then return {0} end
            if redis.call('ZCARD', KEYS[2]) == 0 then
              local code = redis.call('HGET', KEYS[1], 'joinCode')
              redis.call('DEL', KEYS[1], KEYS[2])
              return {2, code}
            end
            if redis.call('HGET', KEYS[1], 'ownerId') == ARGV[1] then
              local next = redis.call('ZRANGE', KEYS[2], 0, 0)[1]
              redis.call('HSET', KEYS[1], 'ownerId', next)
              return {3, next}
            end
            return {1}
            """, List.class);

    /** Returns the old join code, or nil if the group is gone or {@code ARGV[1]} isn't the owner. */
    private static final RedisScript<String> REPLACE_JOIN_CODE = RedisScript.of("""
            if redis.call('HGET', KEYS[1], 'ownerId') ~= ARGV[1] then return false end
            local old = redis.call('HGET', KEYS[1], 'joinCode')
            redis.call('HSET', KEYS[1], 'joinCode', ARGV[2])
            return old
            """, String.class);

    private final StringRedisTemplate redis;

    @Override
    public Optional<Group> findById(String groupId) {
        return findAllByIds(List.of(groupId)).stream().findFirst();
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Group> findAllByIds(List<String> groupIds) {
        if (groupIds.isEmpty()) {
            return List.of();
        }
        var results = pipelined(ops -> groupIds.forEach(id -> {
            ops.opsForHash().entries(groupKey(id));
            ops.opsForZSet().zCard(membersKey(id));
        }));
        var groups = new ArrayList<Group>(groupIds.size());
        for (int i = 0; i < groupIds.size(); i++) {
            var hash = (Map<Object, Object>) results.get(2 * i);
            if (!hash.isEmpty()) {
                groups.add(fromHash(groupIds.get(i), hash, (Long) results.get(2 * i + 1)));
            }
        }
        return groups;
    }

    @Override
    public Optional<String> findGroupIdByJoinCode(String joinCode) {
        return Optional.ofNullable(redis.opsForValue().get(joinCodeKey(joinCode)));
    }

    @Override
    public boolean claimJoinCode(String joinCode, String groupId) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(joinCodeKey(joinCode), groupId));
    }

    @Override
    public void releaseJoinCode(String joinCode, String groupId) {
        RedisWrites.deleteIfEquals(redis, joinCodeKey(joinCode), groupId);
    }

    @Override
    public void create(Group group) {
        redis.execute(CREATE, List.of(groupKey(group.id()), membersKey(group.id())),
                group.name(), group.ownerId(), group.joinCode(), group.createdAt().toString(),
                Long.toString(group.createdAt().toEpochMilli()));
    }

    @Override
    public boolean isMember(String groupId, String userId) {
        return redis.opsForZSet().score(membersKey(groupId), userId) != null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Member> members(String groupId) {
        var entries = redis.opsForZSet().rangeWithScores(membersKey(groupId), 0, -1);
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        var ordered = new ArrayList<>(entries);
        var results = pipelined(ops -> ordered.forEach(entry -> {
            ops.opsForHash().get("user:" + entry.getValue(), "username");
            ops.opsForHash().entries("loc:" + entry.getValue());
        }));
        var members = new ArrayList<Member>(ordered.size());
        for (int i = 0; i < ordered.size(); i++) {
            var entry = ordered.get(i);
            members.add(new Member(
                    entry.getValue(),
                    (String) results.get(2 * i),
                    Instant.ofEpochMilli(entry.getScore().longValue()),
                    toLocation((Map<Object, Object>) results.get(2 * i + 1))));
        }
        return members;
    }

    @Override
    public List<String> userGroupIds(String userId) {
        var ids = redis.opsForSet().members(userGroupsKey(userId));
        return ids == null ? List.of() : List.copyOf(ids);
    }

    @Override
    public Reservation reserveIndexSlot(String userId, String groupId, int limit) {
        Long result = redis.execute(RESERVE_INDEX_SLOT, List.of(userGroupsKey(userId)), groupId, Integer.toString(limit));
        return switch (result == null ? -1 : result.intValue()) {
            case 1 -> Reservation.ADDED;
            case 0 -> Reservation.ALREADY_PRESENT;
            default -> Reservation.LIMIT_REACHED;
        };
    }

    @Override
    public void removeFromIndex(String userId, String groupId) {
        redis.opsForSet().remove(userGroupsKey(userId), groupId);
    }

    @Override
    public JoinResult addMember(String groupId, String joinCode, String userId, Instant joinedAt, int maxMembers) {
        Long result = redis.execute(ADD_MEMBER, List.of(groupKey(groupId), membersKey(groupId)),
                userId, Long.toString(joinedAt.toEpochMilli()), Integer.toString(maxMembers), joinCode);
        return switch (result == null ? -2 : result.intValue()) {
            case 1 -> JoinResult.JOINED;
            case 0 -> JoinResult.ALREADY_MEMBER;
            case -1 -> JoinResult.GROUP_FULL;
            default -> JoinResult.GROUP_NOT_FOUND;
        };
    }

    @Override
    public LeaveResult removeMember(String groupId, String userId) {
        List<?> result = redis.execute(REMOVE_MEMBER, List.of(groupKey(groupId), membersKey(groupId)), userId);
        var status = result == null || result.isEmpty() ? 0L : (Long) result.get(0);
        var detail = result != null && result.size() > 1 ? (String) result.get(1) : null;
        return new LeaveResult(status != 0L, status == 3L ? detail : null, status == 2L ? detail : null);
    }

    @Override
    public Optional<String> replaceJoinCode(String groupId, String ownerId, String newCode) {
        return Optional.ofNullable(redis.execute(REPLACE_JOIN_CODE, List.of(groupKey(groupId)), ownerId, newCode));
    }

    private List<Object> pipelined(java.util.function.Consumer<RedisOperations<String, String>> commands) {
        return redis.executePipelined(new SessionCallback<>() {
            @Override
            @SuppressWarnings("unchecked")
            public <K, V> Object execute(RedisOperations<K, V> operations) {
                commands.accept((RedisOperations<String, String>) operations);
                return null;
            }
        });
    }

    private static Group fromHash(String id, Map<Object, Object> hash, Long memberCount) {
        return new Group(id,
                (String) hash.get("name"),
                (String) hash.get("ownerId"),
                (String) hash.get("joinCode"),
                Instant.parse((String) hash.get("createdAt")),
                memberCount == null ? 0 : memberCount);
    }

    /**
     * {@code loc:{userId}} is written by the location handler (#4): lat, lng, accuracy, battery, ts (epoch s), and
     * src + rssi when the position was relayed over Bluetooth (design §8.8).
     */
    private static Member.Location toLocation(Map<Object, Object> hash) {
        if (hash == null || hash.isEmpty()) {
            return null;
        }
        return new Member.Location(
                Double.parseDouble((String) hash.get("lat")),
                Double.parseDouble((String) hash.get("lng")),
                hash.containsKey("accuracy") ? Double.valueOf((String) hash.get("accuracy")) : null,
                hash.containsKey("battery") ? Integer.valueOf((String) hash.get("battery")) : null,
                Instant.ofEpochSecond(Long.parseLong((String) hash.get("ts"))),
                (String) hash.get("src"));
    }

    private static String groupKey(String groupId) {
        return "group:{" + groupId + "}";
    }

    private static String membersKey(String groupId) {
        return groupKey(groupId) + ":members";
    }

    private static String userGroupsKey(String userId) {
        return "user:" + userId + ":groups";
    }

    private static String joinCodeKey(String joinCode) {
        return "joincode:" + joinCode;
    }
}
