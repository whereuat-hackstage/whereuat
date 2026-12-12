package app.whereuat.loadtest;

import app.whereuat.common.BaseResponse;
import app.whereuat.loadtest.dto.LoadTestTokenRequest;
import app.whereuat.loadtest.dto.LoadTestTokenResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Load tests only. Must also be reachable on internal ingress only (infra, #15). */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "whereuat.loadtest.enabled", havingValue = "true")
public class LoadTestTokenController {
    private final LoadTestTokenService tokenService;

    @PostMapping("/internal/test/tokens")
    public BaseResponse<LoadTestTokenResponse> mint(
            @RequestHeader(name = "X-Loadtest-Secret", required = false) String secret,
            @Valid @RequestBody LoadTestTokenRequest request) {
        return BaseResponse.ok(tokenService.mint(secret, request.userIds()));
    }
}
