package app.whereuat.group;

import app.whereuat.common.BaseResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
@RequiredArgsConstructor
public class GroupController {
    private final GroupService groupService;

    public record CreateGroupRequest(@NotBlank @Size(max = 40) String name) {
    }

    public record GroupView(String id, String name, String joinCode, String ownerId, long memberCount,
                            Instant createdAt) {
        static GroupView of(Group group) {
            return new GroupView(group.id(), group.name(), group.joinCode(), group.ownerId(), group.memberCount(),
                    group.createdAt());
        }
    }

    public record GroupDetailsView(String id, String name, String joinCode, String ownerId, Instant createdAt,
                                   List<Member> members) {
    }

    @PostMapping("/groups")
    public ResponseEntity<BaseResponse<GroupView>> create(@AuthenticationPrincipal Jwt jwt,
                                                          @Valid @RequestBody CreateGroupRequest request) {
        var group = groupService.create(jwt.getSubject(), request.name());
        return ResponseEntity.status(HttpStatus.CREATED).body(BaseResponse.ok(GroupView.of(group)));
    }

    @GetMapping("/me/groups")
    public BaseResponse<List<GroupView>> myGroups(@AuthenticationPrincipal Jwt jwt) {
        return BaseResponse.ok(groupService.groupsOf(jwt.getSubject()).stream().map(GroupView::of).toList());
    }

    @GetMapping("/groups/{groupId}")
    public BaseResponse<GroupDetailsView> details(@AuthenticationPrincipal Jwt jwt, @PathVariable String groupId) {
        var details = groupService.details(groupId, jwt.getSubject());
        var group = details.group();
        return BaseResponse.ok(new GroupDetailsView(group.id(), group.name(), group.joinCode(), group.ownerId(),
                group.createdAt(), details.members()));
    }

    @PostMapping("/groups/join/{joinCode}")
    public BaseResponse<GroupView> join(@AuthenticationPrincipal Jwt jwt, @PathVariable String joinCode) {
        return BaseResponse.ok(GroupView.of(groupService.join(jwt.getSubject(), joinCode)));
    }

    @DeleteMapping("/groups/{groupId}/members/{userId}")
    public BaseResponse<Void> removeMember(@AuthenticationPrincipal Jwt jwt, @PathVariable String groupId,
                                           @PathVariable String userId) {
        groupService.removeMember(groupId, jwt.getSubject(), userId);
        return BaseResponse.ok();
    }

    @PostMapping("/groups/{groupId}/join-code")
    public BaseResponse<GroupView> rotateJoinCode(@AuthenticationPrincipal Jwt jwt, @PathVariable String groupId) {
        return BaseResponse.ok(GroupView.of(groupService.rotateJoinCode(groupId, jwt.getSubject())));
    }
}
