package app.whereuat.group;

/**
 * Published (as a Spring application event) after a group or membership change, for real-time delivery to
 * watchers and to invalidate membership caches (design §8.1, §8.4).
 *
 * @param userId the member who joined or left, or who rotated the code
 */
public record GroupEvent(Type type, String groupId, String userId) {

    public enum Type {
        GROUP_CREATED("group.created", true),
        MEMBER_JOINED("member.joined", true),
        MEMBER_LEFT("member.left", true),
        GROUP_DELETED("group.deleted", true),
        JOIN_CODE_ROTATED("group.joinCodeRotated", false),
        /** A failed join removed the group it had reserved in the user's index; not sent to clients. */
        JOIN_UNDONE(null, true),
        /** The reconciliation job fixed the user's index; not sent to clients. */
        INDEX_REPAIRED(null, true);

        private final String wireName;
        private final boolean changesMembership;

        Type(String wireName, boolean changesMembership) {
            this.wireName = wireName;
            this.changesMembership = changesMembership;
        }

        /** Name in {@code /topic/group.{id}} messages, or {@code null} if clients aren't told. */
        public String wireName() {
            return wireName;
        }

        /** Whether {@code userId}'s set of groups changed. */
        public boolean changesMembership() {
            return changesMembership;
        }
    }
}
