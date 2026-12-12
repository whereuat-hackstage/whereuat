package app.whereuat.group;

import java.time.Instant;

/** {@code phone}: E.164 or {@code null}; members of a shared group may text each other a location by SMS. */
public record Member(String userId, String username, String phone, Instant joinedAt, Location location) {

    /** Latest known position from {@code loc:{userId}}; {@code null} until the user has sent one. */
    public record Location(double lat, double lng, Double accuracy, Integer battery, Instant timestamp) {
    }
}
