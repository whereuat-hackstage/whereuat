package app.whereuat.beacon;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Sent to {@code /app/sightings} by a phone that is online: its own position and the WhereUAt beacons it heard in
 * the last few seconds (design §8.8).
 */
public record SightingMessage(
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng,
        @PositiveOrZero @DecimalMax("100000") Double acc,
        @NotEmpty @Size(max = SightingMessage.MAX_BEACONS) List<@Valid @NotNull Beacon> beacons) {

    public static final int MAX_BEACONS = 32;

    /** A beacon id and its signal strength in dBm (closer is stronger, about -40 at 1 m to -100 far away). */
    public record Beacon(
            @NotNull @Pattern(regexp = "[0-9a-f]{16}") String id,
            @NotNull @Min(-127) @Max(20) Integer rssi) {
    }
}
