package app.whereuat.user;

import app.whereuat.common.ApiException;
import app.whereuat.common.BaseResponse;
import app.whereuat.auth.SessionsRevokedEvent;
import app.whereuat.beacon.BeaconStore;
import app.whereuat.festival.FestivalStore;
import app.whereuat.group.GroupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/me")
public class MeController {
    private final UserStore userStore;
    private final GroupService groupService;
    private final ApplicationEventPublisher events;
    private final FestivalStore festivalStore;
    private final BeaconStore beaconStore;

    public record UserProfile(String id, String username, String email, Instant createdAt, Instant emailVerifiedAt) {
    }

    @GetMapping
    public BaseResponse<UserProfile> me(@AuthenticationPrincipal Jwt jwt) {
        var user = currentUser(jwt);
        return BaseResponse.ok(new UserProfile(user.id(), user.username(), user.email(), user.createdAt(),
                user.emailVerifiedAt()));
    }

    @DeleteMapping
    public BaseResponse<Void> delete(@AuthenticationPrincipal Jwt jwt) {
        var user = currentUser(jwt);
        groupService.leaveAll(user.id());
        festivalStore.forget(user.id());
        beaconStore.forget(user.id());
        userStore.delete(user);
        events.publishEvent(SessionsRevokedEvent.all(user.id()));
        log.info("Deleted user {}", user.id());
        return BaseResponse.ok();
    }

    private User currentUser(Jwt jwt) {
        return userStore.findById(jwt.getSubject()).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND"));
    }
}
