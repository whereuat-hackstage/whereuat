package app.whereuat.realtime;

import app.whereuat.group.Member;
import app.whereuat.location.LocationUpdate;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * The Redis channel {@code grp:{groupId}} of each group (design §8.2). Publishing is skipped for groups nobody
 * watches; received locations go to the coalescer and group events straight to {@code /topic/group.{groupId}}.
 *
 * <p>Messages are tab-separated: {@code L userId lat lng acc bat ts} or {@code E type userId}.
 */
@Component
@RequiredArgsConstructor
public class GroupChannel {
    private static final String PREFIX = "grp:";

    private final Backplane backplane;
    private final WatchRegistry watchRegistry;
    private final LocationCoalescer coalescer;
    private final SimpMessagingTemplate messaging;
    private final MeterRegistry meters;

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
        if (parts[0].equals("L") && parts.length == 7) {
            var location = new Member.Location(Double.parseDouble(parts[2]), Double.parseDouble(parts[3]),
                    parts[4].isEmpty() ? null : Double.valueOf(parts[4]),
                    parts[5].isEmpty() ? null : Integer.valueOf(parts[5]),
                    Instant.ofEpochSecond(Long.parseLong(parts[6])));
            coalescer.add(LocationUpdate.of(List.of(groupId), parts[1], location));
        } else if (parts[0].equals("E") && parts.length == 3) {
            messaging.convertAndSend("/topic/group." + groupId, new GroupEventMessage(parts[1], groupId, parts[2]));
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }
}
