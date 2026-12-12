package app.whereuat.group;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface GroupStore {

    /** Outcome of {@link #reserveIndexSlot}. */
    enum Reservation { ADDED, ALREADY_PRESENT, LIMIT_REACHED }

    /** Outcome of {@link #addMember}. */
    enum JoinResult { JOINED, ALREADY_MEMBER, GROUP_FULL, GROUP_NOT_FOUND }

    /** Outcome of {@link #removeMember}: {@code deletedJoinCode} is set when the last member left. */
    record LeaveResult(boolean removed, String newOwnerId, String deletedJoinCode) {
    }

    Optional<Group> findById(String groupId);

    /** Groups listed in the user's index (missing groups are skipped). */
    List<Group> findAllByIds(List<String> groupIds);

    Optional<String> findGroupIdByJoinCode(String joinCode);

    /** Reserves a join code for a group; returns {@code false} if the code is already taken. */
    boolean claimJoinCode(String joinCode, String groupId);

    void releaseJoinCode(String joinCode, String groupId);

    /** Creates the group with its owner as the only member. */
    void create(Group group);

    boolean isMember(String groupId, String userId);

    /** Members ordered by join time, with usernames and latest locations. */
    List<Member> members(String groupId);

    /** {@code user:{userId}:groups}, the derived index of the user's groups. */
    List<String> userGroupIds(String userId);

    /** Adds the group to the user's index unless they're already in {@code limit} groups. */
    Reservation reserveIndexSlot(String userId, String groupId, int limit);

    void removeFromIndex(String userId, String groupId);

    /**
     * Adds the member if {@code joinCode} is still the group's current code, so a join can't succeed with a code
     * that was rotated after it was looked up. {@link JoinResult#GROUP_NOT_FOUND} covers both cases.
     */
    JoinResult addMember(String groupId, String joinCode, String userId, Instant joinedAt, int maxMembers);

    /**
     * Removes the member. If they were the owner, the longest-standing member becomes owner; if they were the
     * last member, the group is deleted.
     */
    LeaveResult removeMember(String groupId, String userId);

    /** Replaces the join code if {@code ownerId} owns the group; returns the old code, or empty otherwise. */
    Optional<String> replaceJoinCode(String groupId, String ownerId, String newCode);
}
