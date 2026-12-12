package app.whereuat.group;

import java.time.Instant;

public record Member(String userId, String username, Instant joinedAt, Location location) {

    /** Latest known position from {@code loc:{userId}}; {@code null} until the user has sent one. */
    public record Location(double lat, double lng, Double accuracy, Integer battery, Instant timestamp) {
    }
}
