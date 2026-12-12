package app.whereuat.location;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/** Compact location a phone sends to {@code /app/location} (design §9.3.3); the server stamps the time. */
public record LocationMessage(
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng,
        @PositiveOrZero @DecimalMax("100000") Double acc,
        @Min(0) @Max(100) Integer bat) {
}
