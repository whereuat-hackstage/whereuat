package app.whereuat.beacon;

import app.whereuat.common.BaseResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The id the phone advertises over Bluetooth (design §8.8). The app keeps it, so it can advertise offline. */
@RestController
@RequiredArgsConstructor
public class BeaconController {
    private final BeaconStore beacons;

    public record Beacon(String beaconId) {
    }

    @GetMapping("/me/beacon")
    public BaseResponse<Beacon> beacon(@AuthenticationPrincipal Jwt jwt) {
        return BaseResponse.ok(new Beacon(beacons.beaconOf(jwt.getSubject())));
    }
}
