package app.whereuat.group;

import app.whereuat.common.ApiException;
import app.whereuat.ratelimit.RateLimiter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Groups and QR join codes (design §6.3, §7). Membership lives in {@code group:{id}:members} (source of truth);
 * {@code user:{id}:groups} is a derived index that also enforces the per-user group limit.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GroupService {
    private static final int JOIN_CODE_BYTES = 12;
    private static final int JOIN_CODE_ATTEMPTS = 5;

    private final SecureRandom random = new SecureRandom();
    private final GroupStore store;
    private final RateLimiter rateLimiter;
    private final GroupProperties properties;
    private final Clock clock;
    private final MembershipLock membershipLock;
    private final ApplicationEventPublisher events;

    public Group create(String ownerId, String name) {
        // Locked so the reconciliation job can't drop the reserved index entry before the group exists.
        return membershipLock.withLock(ownerId, () -> createGroup(ownerId, name));
    }

    private Group createGroup(String ownerId, String name) {
        var groupId = UUID.randomUUID().toString();
        if (store.reserveIndexSlot(ownerId, groupId, properties.maxGroupsPerUser()) == GroupStore.Reservation.LIMIT_REACHED) {
            throw ApiException.conflict("GROUP_LIMIT_REACHED");
        }
        String joinCode = null;
        try {
            joinCode = claimNewJoinCode(groupId);
            var group = new Group(groupId, name.trim(), ownerId, joinCode, clock.instant(), 1);
            store.create(group);
            log.info("User {} created group {}", ownerId, groupId);
            events.publishEvent(new GroupEvent(GroupEvent.Type.GROUP_CREATED, groupId, ownerId));
            return group;
        } catch (RuntimeException exception) {
            if (joinCode != null) {
                store.releaseJoinCode(joinCode, groupId);
            }
            store.removeFromIndex(ownerId, groupId);
            throw exception;
        }
    }

    public List<Group> groupsOf(String userId) {
        return store.findAllByIds(store.userGroupIds(userId));
    }

    public GroupDetails details(String groupId, String userId) {
        var group = groupOfMember(groupId, userId);
        return new GroupDetails(group, store.members(groupId));
    }

    public record GroupDetails(Group group, List<Member> members) {
    }

    /** Scanning a QR joins at once (no approval). Joining a group you're already in is a no-op. */
    public Group join(String userId, String joinCode) {
        rateLimiter.acquireOrThrow("group-join", userId, properties.joinsPerMinute(), Duration.ofMinutes(1));
        var groupId = store.findGroupIdByJoinCode(joinCode).orElseThrow(() -> ApiException.notFound("JOIN_CODE_NOT_FOUND"));
        membershipLock.withLock(userId, () -> addMember(groupId, joinCode, userId));
        return store.findById(groupId).orElseThrow(() -> ApiException.notFound("JOIN_CODE_NOT_FOUND"));
    }

    private void addMember(String groupId, String joinCode, String userId) {
        if (!store.isMember(groupId, userId)) {
            // Index first, so the per-user limit holds under concurrent joins; undone if the join fails.
            var reservation = store.reserveIndexSlot(userId, groupId, properties.maxGroupsPerUser());
            if (reservation == GroupStore.Reservation.LIMIT_REACHED) {
                throw ApiException.conflict("GROUP_LIMIT_REACHED");
            }
            var result = store.addMember(groupId, joinCode, userId, clock.instant(), properties.maxMembers());
            if (result == GroupStore.JoinResult.GROUP_FULL || result == GroupStore.JoinResult.GROUP_NOT_FOUND) {
                if (reservation == GroupStore.Reservation.ADDED) {
                    store.removeFromIndex(userId, groupId);
                    // A cache may have loaded the index while it held the reservation.
                    events.publishEvent(new GroupEvent(GroupEvent.Type.JOIN_UNDONE, groupId, userId));
                }
                throw result == GroupStore.JoinResult.GROUP_FULL
                        ? ApiException.conflict("GROUP_FULL")
                        : ApiException.notFound("JOIN_CODE_NOT_FOUND");
            }
            if (result == GroupStore.JoinResult.JOINED) {
                log.info("User {} joined group {}", userId, groupId);
                events.publishEvent(new GroupEvent(GroupEvent.Type.MEMBER_JOINED, groupId, userId));
            }
        }
    }

    /** Leave (target = requester) or remove another member (owner only). */
    public void removeMember(String groupId, String requesterId, String targetId) {
        var group = groupOfMember(groupId, requesterId);
        if (!targetId.equals(requesterId)) {
            if (!group.isOwner(requesterId)) {
                throw ApiException.forbidden("NOT_GROUP_OWNER");
            }
            if (!store.isMember(groupId, targetId)) {
                throw ApiException.notFound("MEMBER_NOT_FOUND");
            }
        }
        leave(groupId, targetId);
    }

    /** New join code for the group; the old QR stops working. Owner only. */
    public Group rotateJoinCode(String groupId, String requesterId) {
        var group = groupOfMember(groupId, requesterId);
        if (!group.isOwner(requesterId)) {
            throw ApiException.forbidden("NOT_GROUP_OWNER");
        }
        var newCode = claimNewJoinCode(groupId);
        var oldCode = store.replaceJoinCode(groupId, requesterId, newCode);
        if (oldCode.isEmpty()) {
            // Ownership changed or the group was deleted in the meantime.
            store.releaseJoinCode(newCode, groupId);
            throw ApiException.forbidden("NOT_GROUP_OWNER");
        }
        store.releaseJoinCode(oldCode.get(), groupId);
        log.info("Rotated join code of group {}", groupId);
        events.publishEvent(new GroupEvent(GroupEvent.Type.JOIN_CODE_ROTATED, groupId, requesterId));
        return store.findById(groupId).orElseThrow(() -> ApiException.notFound("GROUP_NOT_FOUND"));
    }

    /** Account deletion: leaves every group, passing on ownership or deleting groups as usual. */
    public void leaveAll(String userId) {
        store.userGroupIds(userId).forEach(groupId -> leave(groupId, userId));
    }

    private void leave(String groupId, String userId) {
        membershipLock.withLock(userId, () -> removeFromGroup(groupId, userId));
    }

    private void removeFromGroup(String groupId, String userId) {
        // Index first (design §6.3): if the next step fails, membership is intact and a retry or the
        // reconciliation job restores a consistent state.
        store.removeFromIndex(userId, groupId);
        var result = store.removeMember(groupId, userId);
        if (result.deletedJoinCode() != null) {
            store.releaseJoinCode(result.deletedJoinCode(), groupId);
            log.info("Deleted group {}: its last member left", groupId);
            events.publishEvent(new GroupEvent(GroupEvent.Type.GROUP_DELETED, groupId, userId));
        } else if (result.removed()) {
            if (result.newOwnerId() != null) {
                log.info("Ownership of group {} passed to {}", groupId, result.newOwnerId());
            }
            events.publishEvent(new GroupEvent(GroupEvent.Type.MEMBER_LEFT, groupId, userId));
        }
    }

    /** Non-members get 404 rather than 403, so group IDs can't be probed. */
    private Group groupOfMember(String groupId, String userId) {
        return store.findById(groupId)
                .filter(group -> store.isMember(groupId, userId))
                .orElseThrow(() -> ApiException.notFound("GROUP_NOT_FOUND"));
    }

    private String claimNewJoinCode(String groupId) {
        for (int attempt = 0; attempt < JOIN_CODE_ATTEMPTS; attempt++) {
            var bytes = new byte[JOIN_CODE_BYTES];
            random.nextBytes(bytes);
            var code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            if (store.claimJoinCode(code, groupId)) {
                return code;
            }
        }
        throw new IllegalStateException("Could not generate a unique join code");
    }
}
