package app.whereuat.realtime;

import app.whereuat.auth.AccessTokenRevocation;
import app.whereuat.group.GroupStore;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.security.Principal;

/**
 * Checks the access token on CONNECT (including that its session hasn't ended), lets members subscribe only to their own groups' topics (design §8.3) and
 * allows clients to SEND only to {@code /app/location} and {@code /app/sightings}. Everything else is denied.
 */
@Component
@RequiredArgsConstructor
public class StompGuard implements ChannelInterceptor {
    public static final String LOCATION_DESTINATION = "/app/location";
    public static final String SIGHTINGS_DESTINATION = "/app/sightings";
    private static final String GROUP_TOPIC = "/topic/group.";
    private static final String BEARER = "Bearer ";

    private final JwtDecoder jwtDecoder;
    private final GroupStore groupStore;
    private final AccessTokenRevocation revocation;

    /** Group id of a {@code /topic/group.{id}} destination, or {@code null} for any other destination. */
    public static String groupIdOf(String destination) {
        return destination != null && destination.startsWith(GROUP_TOPIC) && destination.length() > GROUP_TOPIC.length()
                ? destination.substring(GROUP_TOPIC.length())
                : null;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        var accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }
        switch (accessor.getCommand()) {
            case CONNECT, STOMP -> accessor.setUser(authenticate(accessor.getFirstNativeHeader("Authorization")));
            case SUBSCRIBE -> checkSubscribe(userId(accessor.getUser()), accessor.getDestination());
            case SEND -> {
                userId(accessor.getUser());
                var destination = accessor.getDestination();
                if (!LOCATION_DESTINATION.equals(destination) && !SIGHTINGS_DESTINATION.equals(destination)) {
                    throw new MessagingException("FORBIDDEN");
                }
            }
            case UNSUBSCRIBE, DISCONNECT -> { }
            // MESSAGE etc. would reach the broker as if the server sent them.
            default -> throw new MessagingException("FORBIDDEN");
        }
        return message;
    }

    private Principal authenticate(String header) {
        if (header == null || !header.startsWith(BEARER)) {
            throw new MessagingException("UNAUTHORIZED");
        }
        Jwt jwt;
        try {
            jwt = jwtDecoder.decode(header.substring(BEARER.length()));
        } catch (JwtException exception) {
            throw new MessagingException("UNAUTHORIZED");
        }
        if (revocation.isRevoked(jwt)) {
            throw new MessagingException("UNAUTHORIZED");
        }
        return new JwtAuthenticationToken(jwt);
    }

    private void checkSubscribe(String userId, String destination) {
        if (destination != null && destination.startsWith("/user/queue/")) {
            return;
        }
        var groupId = groupIdOf(destination);
        // The member set itself, not the cached index: subscribes are rare and this is the privacy boundary.
        if (groupId == null || !groupStore.isMember(groupId, userId)) {
            throw new MessagingException("FORBIDDEN");
        }
    }

    private static String userId(Principal user) {
        if (user == null) {
            throw new MessagingException("UNAUTHORIZED");
        }
        return user.getName();
    }
}
