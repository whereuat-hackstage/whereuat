package app.whereuat.auth;

import app.whereuat.auth.dto.EmailRequest;
import app.whereuat.auth.dto.LoginRequest;
import app.whereuat.auth.dto.RefreshTokenRequest;
import app.whereuat.auth.dto.RegisterRequest;
import app.whereuat.auth.dto.ResetPasswordRequest;
import app.whereuat.auth.dto.TokenResponse;
import app.whereuat.auth.dto.VerifyEmailRequest;
import app.whereuat.common.BaseResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/auth")
public class AuthController {
    private final AuthService authService;

    @PostMapping("/register")
    public ResponseEntity<BaseResponse<Void>> register(@Valid @RequestBody RegisterRequest request,
                                                       HttpServletRequest http) {
        authService.register(request, http.getLocale().getLanguage(), http.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(BaseResponse.ok());
    }

    @PostMapping("/verify-email")
    public BaseResponse<TokenResponse> verifyEmail(@Valid @RequestBody VerifyEmailRequest request) {
        return BaseResponse.ok(authService.verifyEmail(request));
    }

    @PostMapping("/resend-verification")
    public ResponseEntity<BaseResponse<Void>> resendVerification(@Valid @RequestBody EmailRequest request) {
        authService.resendVerification(request.email());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(BaseResponse.ok());
    }

    @PostMapping("/login")
    public BaseResponse<TokenResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return BaseResponse.ok(authService.login(request, http.getRemoteAddr()));
    }

    @PostMapping("/refresh")
    public BaseResponse<TokenResponse> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return BaseResponse.ok(authService.refresh(request.refreshToken()));
    }

    @PostMapping("/logout")
    public BaseResponse<Void> logout(@Valid @RequestBody RefreshTokenRequest request) {
        authService.logout(request.refreshToken());
        return BaseResponse.ok();
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<BaseResponse<Void>> forgotPassword(@Valid @RequestBody EmailRequest request) {
        authService.forgotPassword(request.email());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(BaseResponse.ok());
    }

    @PostMapping("/reset-password")
    public BaseResponse<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        authService.resetPassword(request);
        return BaseResponse.ok();
    }

}
