package app.whereuat.loadtest;

import app.whereuat.common.BaseResponse;
import app.whereuat.loadtest.dto.LoadTestTokenRequest;
import app.whereuat.loadtest.dto.LoadTestTokenResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Load tests only. Enable it only on an internal-ingress app, never on the public backend (#15).
 * The shared secret is checked by {@link LoadTestSecretCheck} before the body is read.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "whereuat.loadtest.enabled", havingValue = "true")
public class LoadTestTokenController {
    public static final String PATH = "/internal/test/tokens";

    private final LoadTestTokenService tokenService;

    @PostMapping(PATH)
    public BaseResponse<LoadTestTokenResponse> mint(@Valid @RequestBody LoadTestTokenRequest request) {
        return BaseResponse.ok(tokenService.mint(request.userIds()));
    }
}
