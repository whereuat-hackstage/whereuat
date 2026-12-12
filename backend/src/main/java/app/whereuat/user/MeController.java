package app.whereuat.user;

import app.whereuat.common.ApiException;
import app.whereuat.common.BaseResponse;
import app.whereuat.auth.SessionsRevokedEvent;
import app.whereuat.festival.FestivalStore;
import app.whereuat.group.GroupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.regex.Pattern;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/me")
public class MeController {
    /** E.164: a plus, a country code that doesn't start with 0, at most 15 digits in all. */
    private static final Pattern E164 = Pattern.compile("^\\+[1-9]\\d{7,14}$");
    /** Spaces, dashes, dots and brackets people type inside numbers ("+40 712-345 678"). */
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\-.()]");

    private final UserStore userStore;
    private final GroupService groupService;
    private final ApplicationEventPublisher events;
    private final FestivalStore festivalStore;

    public record UserProfile(String id, String username, String email, String phone, Instant createdAt,
                              Instant emailVerifiedAt) {
        static UserProfile of(User user) {
            return new UserProfile(user.id(), user.username(), user.email(), user.phone(), user.createdAt(),
                    user.emailVerifiedAt());
        }
    }

    public record PhoneRequest(String phone) {
    }

    @GetMapping
    public BaseResponse<UserProfile> me(@AuthenticationPrincipal Jwt jwt) {
        return BaseResponse.ok(UserProfile.of(currentUser(jwt)));
    }

    /** Sets the number group members see for location by SMS; stored as E.164. */
    @PutMapping("/phone")
    public BaseResponse<UserProfile> setPhone(@AuthenticationPrincipal Jwt jwt, @RequestBody PhoneRequest request) {
        var user = currentUser(jwt);
        var phone = normalizePhone(request.phone());
        userStore.updatePhone(user.id(), phone);
        return BaseResponse.ok(UserProfile.of(user.withPhone(phone)));
    }

    @DeleteMapping("/phone")
    public BaseResponse<UserProfile> deletePhone(@AuthenticationPrincipal Jwt jwt) {
        var user = currentUser(jwt);
        userStore.updatePhone(user.id(), null);
        return BaseResponse.ok(UserProfile.of(user.withPhone(null)));
    }

    @DeleteMapping
    public BaseResponse<Void> delete(@AuthenticationPrincipal Jwt jwt) {
        var user = currentUser(jwt);
        groupService.leaveAll(user.id());
        festivalStore.forget(user.id());
        userStore.delete(user);
        events.publishEvent(SessionsRevokedEvent.all(user.id()));
        log.info("Deleted user {}", user.id());
        return BaseResponse.ok();
    }

    static String normalizePhone(String input) {
        var phone = input == null ? "" : SEPARATORS.matcher(input.strip()).replaceAll("");
        if (phone.startsWith("00")) {
            phone = "+" + phone.substring(2);
        }
        if (!E164.matcher(phone).matches()) {
            throw ApiException.badRequest("INVALID_PHONE");
        }
        return phone;
    }

    private User currentUser(Jwt jwt) {
        return userStore.findById(jwt.getSubject()).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND"));
    }
}
