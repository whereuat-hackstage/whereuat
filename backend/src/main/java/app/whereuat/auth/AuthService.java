package app.whereuat.auth;

import app.whereuat.auth.dto.LoginRequest;
import app.whereuat.auth.dto.RegisterRequest;
import app.whereuat.auth.dto.ResetPasswordRequest;
import app.whereuat.auth.dto.TokenResponse;
import app.whereuat.auth.dto.VerifyEmailRequest;
import app.whereuat.common.ApiException;
import app.whereuat.common.Retry;
import app.whereuat.email.EmailOutbox;
import app.whereuat.email.EmailType;
import app.whereuat.email.OutboxEmail;
import app.whereuat.ratelimit.RateLimiter;
import app.whereuat.user.User;
import app.whereuat.user.UserStatus;
import app.whereuat.user.UserStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Sign-up with email confirmation, login, refresh rotation and password reset (design §11).
 * Endpoints that take only an email (resend, forgot password) never reveal whether an account exists.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {
    private static final int ACTIVATION_ATTEMPTS = 4;
    private static final Duration ACTIVATION_BASE_DELAY = Duration.ofMillis(50);

    private final UserStore userStore;
    private final PasswordHasher passwordHasher;
    private final PasswordPolicy passwordPolicy;
    private final VerificationCodeService codes;
    private final RefreshTokenService refreshTokens;
    private final AccessTokenService accessTokens;
    private final EmailOutbox emailOutbox;
    private final RateLimiter rateLimiter;
    private final AuthProperties properties;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    /**
     * Creates a pending account. An email that already has an account, verified or not, is rejected: replacing
     * a pending account's password would let anyone who knows the email set the password its owner activates.
     * Lost codes are handled by {@link #resendVerification(String)}.
     */
    public void register(RegisterRequest request, String locale) {
        var username = normalize(request.username());
        var email = normalize(request.email());
        passwordPolicy.check(request.password(), username, email);

        var userId = UUID.randomUUID().toString();
        var ttl = properties.pendingUserTtl();
        if (!userStore.claimUsername(username, userId, ttl)) {
            throw ApiException.conflict("USERNAME_TAKEN");
        }
        if (!userStore.claimEmail(email, userId, ttl)) {
            userStore.releaseUsername(username, userId);
            throw ApiException.conflict("EMAIL_TAKEN");
        }

        var user = User.builder()
                .id(userId)
                .username(username)
                .email(email)
                .passwordHash(passwordHasher.hash(request.password()))
                .status(UserStatus.PENDING)
                .locale(locale)
                .createdAt(clock.instant())
                .build();
        try {
            userStore.createPending(user, ttl);
        } catch (RuntimeException exception) {
            userStore.releaseUsername(username, userId);
            userStore.releaseEmail(email, userId);
            throw exception;
        }
        log.info("Registered pending user {}", userId);
        sendCode(user, CodePurpose.VERIFY_EMAIL, EmailType.VERIFY_EMAIL);
    }

    public TokenResponse verifyEmail(VerifyEmailRequest request) {
        var user = userStore.findByEmail(normalize(request.email()))
                .orElseThrow(() -> ApiException.badRequest("INVALID_CODE"));
        if (user.isActive()) {
            throw ApiException.conflict("EMAIL_ALREADY_VERIFIED");
        }
        codes.verify(CodePurpose.VERIFY_EMAIL, user.id(), request.code());
        var now = clock.instant();
        // The code is already consumed; if Redis keeps failing the user stays PENDING and can request a new one.
        try {
            Retry.withJitter("Activating user " + user.id(), ACTIVATION_ATTEMPTS, ACTIVATION_BASE_DELAY,
                    () -> userStore.activate(user, now));
        } catch (DataAccessException exception) {
            log.error("Could not activate user {}", user.id(), exception);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN");
        }
        log.info("Verified email for user {}", user.id());
        return tokensFor(user.withStatus(UserStatus.ACTIVE).withEmailVerifiedAt(now), refreshTokens.issue(user.id()));
    }

    public void resendVerification(String email) {
        userStore.findByEmail(normalize(email))
                .filter(user -> user.status() == UserStatus.PENDING)
                .ifPresent(user -> sendCode(user, CodePurpose.VERIFY_EMAIL, EmailType.VERIFY_EMAIL));
    }

    public TokenResponse login(LoginRequest request) {
        var identifier = normalize(request.identifier());
        rateLimiter.acquireOrThrow("login", identifier, properties.rateLimits().loginPerMinute(), Duration.ofMinutes(1));

        Optional<User> user = identifier.contains("@") ? userStore.findByEmail(identifier) : userStore.findByUsername(identifier);
        if (user.isEmpty()) {
            passwordHasher.simulateMatch(request.password());
            throw ApiException.unauthorized("INVALID_CREDENTIALS");
        }
        if (!passwordHasher.matches(request.password(), user.get().passwordHash())) {
            throw ApiException.unauthorized("INVALID_CREDENTIALS");
        }
        if (!user.get().isActive()) {
            throw ApiException.forbidden("EMAIL_NOT_VERIFIED");
        }
        return tokensFor(user.get(), refreshTokens.issue(user.get().id()));
    }

    public TokenResponse refresh(String refreshToken) {
        var rotation = refreshTokens.rotate(refreshToken);
        return tokensFor(rotation.user(), rotation.refreshToken());
    }

    public void logout(String refreshToken) {
        refreshTokens.revoke(refreshToken).ifPresent(userId -> events.publishEvent(new SessionsRevokedEvent(userId)));
    }

    public void forgotPassword(String email) {
        var normalized = normalize(email);
        if (!rateLimiter.tryAcquire("forgot-password", normalized, properties.rateLimits().forgotPasswordPerHour(),
                Duration.ofHours(1))) {
            return;
        }
        userStore.findByEmail(normalized)
                .filter(User::isActive)
                .ifPresent(user -> sendCode(user, CodePurpose.RESET_PASSWORD, EmailType.RESET_PASSWORD));
    }

    public void resetPassword(ResetPasswordRequest request) {
        var user = userStore.findByEmail(normalize(request.email()))
                .filter(User::isActive)
                .orElseThrow(() -> ApiException.badRequest("INVALID_CODE"));
        passwordPolicy.check(request.newPassword(), user.username(), user.email());
        codes.verify(CodePurpose.RESET_PASSWORD, user.id(), request.code());
        userStore.updatePassword(user.id(), passwordHasher.hash(request.newPassword()));
        userStore.revokeSessions(user.id(), clock.instant());
        events.publishEvent(new SessionsRevokedEvent(user.id()));
        log.info("Password reset for user {}; all sessions revoked", user.id());
    }

    private void sendCode(User user, CodePurpose purpose, EmailType type) {
        codes.issue(purpose, user.id()).ifPresentOrElse(
                code -> emailOutbox.enqueue(new OutboxEmail(type, user.email(), user.username(), code, user.locale(), 0)),
                () -> log.info("Skipped {} code for user {} (cooldown or hourly limit)", purpose, user.id()));
    }

    private TokenResponse tokensFor(User user, String refreshToken) {
        return new TokenResponse(
                "Bearer",
                accessTokens.issue(user),
                properties.jwt().accessTokenTtl().toSeconds(),
                refreshToken,
                properties.refreshTokenTtl().toSeconds());
    }

    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }
}
