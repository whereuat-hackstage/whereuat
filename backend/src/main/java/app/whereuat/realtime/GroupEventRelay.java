package app.whereuat.realtime;

import app.whereuat.group.GroupEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Sends group changes to every replica: cache invalidation, and the event to the group's watchers (§8.1, §8.4). */
@Component
@RequiredArgsConstructor
class GroupEventRelay {
    private final MembershipCache membershipCache;
    private final GroupChannel groupChannel;

    @EventListener
    void relay(GroupEvent event) {
        if (event.type().changesMembership()) {
            membershipCache.invalidate(event.userId());
        }
        if (event.type().wireName() != null) {
            groupChannel.publishEvent(event.groupId(), event.type().wireName(), event.userId());
        }
    }
}
