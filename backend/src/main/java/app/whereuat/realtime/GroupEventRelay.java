package app.whereuat.realtime;

import app.whereuat.group.GroupEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Sends group changes to every replica: cache invalidation, and the event to the group's watchers (§8.1, §8.4).
 * Best-effort: it runs inside the request that made the change, which has already succeeded, so a Redis error here
 * must not fail it. A missed invalidation is covered by the cache TTL, a missed event by the next snapshot.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class GroupEventRelay {
    private final MembershipCache membershipCache;
    private final GroupChannel groupChannel;

    @EventListener
    void relay(GroupEvent event) {
        if (event.type().changesMembership()) {
            try {
                membershipCache.invalidate(event.userId());
            } catch (RuntimeException exception) {
                log.warn("Could not invalidate memberships of {} after {}", event.userId(), event.type(), exception);
            }
        }
        if (event.type().wireName() != null) {
            try {
                groupChannel.publishEvent(event.groupId(), event.type().wireName(), event.userId());
            } catch (RuntimeException exception) {
                log.warn("Could not publish {} for group {}", event.type(), event.groupId(), exception);
            }
        }
    }
}
