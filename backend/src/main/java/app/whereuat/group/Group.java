package app.whereuat.group;

import java.time.Instant;

public record Group(String id, String name, String ownerId, String joinCode, Instant createdAt, long memberCount) {

    public boolean isOwner(String userId) {
        return ownerId.equals(userId);
    }
}
