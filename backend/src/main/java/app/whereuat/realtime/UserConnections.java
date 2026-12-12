package app.whereuat.realtime;

import app.whereuat.auth.AccessTokenService;
import app.whereuat.auth.SessionsRevokedEvent;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Closes WebSockets whose session ended (logout, password reset, account deletion; design §10, §11.2) on every
 * replica, and those whose access token expired. The token is only checked at CONNECT, so without this an open
 * socket would keep receiving locations. Expiry also bounds a revocation this replica missed (pub/sub is
 * at-most-once) to one access-token lifetime. A socket stays tracked until it has actually closed, and closing is
 * retried on every sweep.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserConnections {
    static final String CHANNEL = "user.revoked";
    static final CloseStatus REVOKED = new CloseStatus(4001, "SESSION_REVOKED");
    static final CloseStatus EXPIRED = new CloseStatus(4002, "TOKEN_EXPIRED");
    private static final Duration SWEEP_PERIOD = Duration.ofSeconds(15);
    private static final char SEPARATOR = ' ';

    private final Backplane backplane;
    private final RealtimeScheduler scheduler;
    private final Clock clock;
    /** WebSocket session id (= STOMP session id) -> session. */
    private final Map<String, WebSocketSession> sockets = new ConcurrentHashMap<>();
    /** STOMP session id -> who connected, until the socket has closed. */
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();

    private static final class Connection {
        final String userId;
        final String sessionId;
        final Instant expiresAt;
        /** Set once the socket must close; kept so a failed close is retried. */
        volatile CloseStatus closing;

        Connection(String userId, String sessionId, Instant expiresAt) {
            this.userId = userId;
            this.sessionId = sessionId;
            this.expiresAt = expiresAt;
        }
    }

    @PostConstruct
    void start() throws Exception {
        backplane.onMessage(CHANNEL, (channel, payload) -> closeAll(decode(payload)));
        backplane.subscribe(CHANNEL).get(5, TimeUnit.SECONDS);
        scheduler.every(SWEEP_PERIOD, this::sweep);
    }

    /** Wraps the STOMP handler so the raw sessions can be closed (registered in WebSocketConfig). */
    WebSocketHandler decorate(WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                sockets.put(session.getId(), session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                sockets.remove(session.getId());
                connections.remove(session.getId());
                super.afterConnectionClosed(session, status);
            }
        };
    }

    @EventListener
    void onConnected(SessionConnectedEvent event) {
        var id = SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders());
        if (event.getUser() instanceof JwtAuthenticationToken auth && id != null) {
            var jwt = auth.getToken();
            connections.put(id, new Connection(auth.getName(),
                    jwt.getClaimAsString(AccessTokenService.SESSION_CLAIM), jwt.getExpiresAt()));
        }
    }

    @EventListener
    void onDisconnect(SessionDisconnectEvent event) {
        connections.remove(event.getSessionId());
    }

    /** Closes here at once and asks the other replicas to do the same. */
    @EventListener
    void onSessionsRevoked(SessionsRevokedEvent event) {
        closeAll(event);
        try {
            backplane.publish(CHANNEL, encode(event));
        } catch (RuntimeException exception) {
            // Best-effort: the request that ended the sessions has succeeded; other replicas close the socket when
            // its access token expires, and its session can't open a new one.
            log.warn("Could not ask other replicas to close the sockets of {}", event.userId(), exception);
        }
    }

    /** Closes expired sockets and retries closes that failed. */
    void sweep() {
        var now = clock.instant();
        connections.forEach((id, connection) -> {
            if (connection.closing == null && connection.expiresAt != null && !now.isBefore(connection.expiresAt)) {
                connection.closing = EXPIRED;
            }
            if (connection.closing != null) {
                close(id, connection.closing);
            }
        });
    }

    private void closeAll(SessionsRevokedEvent event) {
        connections.forEach((id, connection) -> {
            if (event.covers(connection.userId, connection.sessionId)) {
                connection.closing = REVOKED;
                close(id, REVOKED);
            }
        });
    }

    private void close(String id, CloseStatus status) {
        var socket = sockets.get(id);
        if (socket == null || !socket.isOpen()) {
            // Already closed: afterConnectionClosed may not have run (or never will, if the transport died).
            connections.remove(id);
            return;
        }
        try {
            socket.close(status);
        } catch (IOException | RuntimeException exception) {
            log.warn("Closing socket {} ({}) failed, retrying in {}: {}", id, status.getReason(), SWEEP_PERIOD,
                    exception.getMessage());
        }
    }

    private static String encode(SessionsRevokedEvent event) {
        return event.sessionId() == null ? event.userId() : event.userId() + SEPARATOR + event.sessionId();
    }

    private static SessionsRevokedEvent decode(String payload) {
        var at = payload.indexOf(SEPARATOR);
        return at < 0 ? SessionsRevokedEvent.all(payload)
                : new SessionsRevokedEvent(payload.substring(0, at), payload.substring(at + 1));
    }
}
