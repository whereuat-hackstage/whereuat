package app.whereuat.realtime;

import app.whereuat.group.Member;
import app.whereuat.location.LocationUpdate;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * The Redis channel {@code grp:{groupId}} of each group (design §8.2). Publishing is skipped for groups nobody
 * watches; received locations go to the coalescer and group events straight to {@code /topic/group.{groupId}}.
 *
 * <p>Messages are tab-separated: {@code L userId lat lng acc bat ts [src]} or {@code E type userId}. {@code src} is
 * only there for a relayed position ({@code ble}, design §8.8), so the phone's own positions keep the format that
 * replicas of the previous version read during a rolling deploy.
 */
@Component
@RequiredArgsConstructor
public class GroupChannel {
    private static final String PREFIX = "grp:";
    public static final String EVENTS_QUEUE = "/queue/events";

    private final Backplane backplane;
    private final WatchRegistry watchRegistry;
    private final LocationCoalescer coalescer;
    private final SimpMessagingTemplate messaging;
    private final MeterRegistry meters;
    private final Watchers watchers;
    private final ObjectProvider<SimpleBrokerMessageHandler> brokerHandler;

    /** The braces are a hash tag: with sharded pub/sub the channel lives on the group's slot. */
    static String of(String groupId) {
        return PREFIX + "{" + groupId + "}";
    }

    /** A group event as sent to {@code /topic/group.{groupId}}. */
    public record GroupEventMessage(String type, String groupId, String userId) {
    }

    @PostConstruct
    void start() {
        backplane.onMessage(PREFIX, this::receive);
    }

    public void publishLocation(Collection<String> groupIds, String userId, Member.Location location) {
        String message = null;
        for (var groupId : groupIds) {
            if (watchRegistry.isWatched(groupId)) {
                if (message == null) {
                    message = String.join("\t", "L", userId, Double.toString(location.lat()),
                            Double.toString(location.lng()), text(location.accuracy()), text(location.battery()),
                            Long.toString(location.timestamp().getEpochSecond()));
                    if (location.source() != null) {
                        // Only relayed positions get the 8th field: replicas of the previous version drop it.
                        message += "\t" + location.source();
                    }
                }
                backplane.publish(of(groupId), message);
                meters.counter("whereuat.location.published").increment();
            } else {
                meters.counter("whereuat.location.unwatched").increment();
            }
        }
    }

    public void publishEvent(String groupId, String type, String userId) {
        if (watchRegistry.isWatched(groupId)) {
            backplane.publish(of(groupId), String.join("\t", "E", type, userId));
        }
    }

    private void receive(String channel, String message) {
        var groupId = channel.substring(PREFIX.length() + 1, channel.length() - 1);
        var parts = message.split("\t", -1);
        if (parts[0].equals("L") && (parts.length == 7 || parts.length == 8)) {
            var location = new Member.Location(Double.parseDouble(parts[2]), Double.parseDouble(parts[3]),
                    parts[4].isEmpty() ? null : Double.valueOf(parts[4]),
                    parts[5].isEmpty() ? null : Integer.valueOf(parts[5]),
                    Instant.ofEpochSecond(Long.parseLong(parts[6])),
                    parts.length == 8 && !parts[7].isEmpty() ? parts[7] : null);
            coalescer.add(LocationUpdate.of(List.of(groupId), parts[1], location));
        } else if (parts[0].equals("E") && parts.length == 3) {
            messaging.convertAndSend("/topic/group." + groupId, new GroupEventMessage(parts[1], groupId, parts[2]));
            switch (parts[1]) {
                case "member.left" -> revoke(groupId, parts[2]);
                case "group.deleted" -> revoke(groupId, null);
                default -> { }
            }
        }
    }

    /**
     * A member who left or was removed (or everyone, when the group is deleted) stops watching the group on this
     * replica: their topic subscription is dropped in the broker, so no more events or locations reach them, and
     * they're told on {@code /user/queue/events} (design §8.4, #23).
     */
    private void revoke(String groupId, String userId) {
        var broker = brokerHandler.getIfAvailable();
        for (var revoked : watchers.revoke(groupId, userId)) {
            if (broker != null) {
                var unsubscribe = SimpMessageHeaderAccessor.create(SimpMessageType.UNSUBSCRIBE);
                unsubscribe.setSessionId(revoked.sessionId());
                unsubscribe.setSubscriptionId(revoked.subscriptionId());
                broker.getSubscriptionRegistry().unregisterSubscription(
                        MessageBuilder.createMessage(new byte[0], unsubscribe.getMessageHeaders()));
            }
            messaging.convertAndSendToUser(revoked.userId(), EVENTS_QUEUE,
                    new GroupEventMessage("group.removed", groupId, revoked.userId()));
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }
}
