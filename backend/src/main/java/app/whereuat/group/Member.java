package app.whereuat.group;

import java.time.Instant;

public record Member(String userId, String username, Instant joinedAt, Location location) {

    /**
     * Latest known position from {@code loc:{userId}}; {@code null} until the user has sent one. {@code source} is
     * {@code null} for the phone's own GPS and {@link #RELAYED} when a nearby phone saw the user's Bluetooth beacon
     * while the user was offline (design §8.8).
     */
    public record Location(double lat, double lng, Double accuracy, Integer battery, Instant timestamp,
                           String source) {
        public static final String RELAYED = "ble";

        public Location(double lat, double lng, Double accuracy, Integer battery, Instant timestamp) {
            this(lat, lng, accuracy, battery, timestamp, null);
        }
    }
}
