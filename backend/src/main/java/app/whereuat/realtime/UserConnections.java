package app.whereuat.realtime;

import app.whereuat.auth.SessionsRevokedEvent;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Closes a user's WebSockets on every replica when their sessions end (logout, password reset, account deletion;
 * design §10, §11.2). The access token is only checked at CONNECT, so without this an open socket would keep
 * receiving locations until the app closed it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserConnections {
    static final String CHANNEL = "user.revoked";
    static final CloseStatus REVOKED = new CloseStatus(4001, "SESSION_REVOKED");

    private final Backplane backplane;
    /** WebSocket session id (= STOMP session id) -> session. */
    private final Map<String, WebSocketSession> sockets = new ConcurrentHashMap<>();
    /** userId -> STOMP session ids on this replica. */
    private final Map<String, Set<String>> sessionsByUser = new ConcurrentHashMap<>();

    @PostConstruct
    void start() throws Exception {
        backplane.onMessage(CHANNEL, (channel, userId) -> closeAll(userId));
        backplane.subscribe(CHANNEL).get(5, TimeUnit.SECONDS);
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
                super.afterConnectionClosed(session, status);
            }
        };
    }

    @EventListener
    void onConnected(SessionConnectedEvent event) {
        var sessionId = SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders());
        if (event.getUser() != null && sessionId != null) {
            sessionsByUser.computeIfAbsent(event.getUser().getName(), id -> ConcurrentHashMap.newKeySet()).add(sessionId);
        }
    }

    @EventListener
    void onDisconnect(SessionDisconnectEvent event) {
        if (event.getUser() != null) {
            sessionsByUser.computeIfPresent(event.getUser().getName(), (id, ids) -> {
                ids.remove(event.getSessionId());
                return ids.isEmpty() ? null : ids;
            });
        }
    }

    /** Closes here at once and asks the other replicas to do the same. */
    @EventListener
    void onSessionsRevoked(SessionsRevokedEvent event) {
        closeAll(event.userId());
        try {
            backplane.publish(CHANNEL, event.userId());
        } catch (RuntimeException exception) {
            // Best-effort: the request that ended the sessions has succeeded; other replicas keep the socket until
            // the client reconnects (its access token expires within 15 min).
            log.warn("Could not ask other replicas to close the sockets of {}", event.userId(), exception);
        }
    }

    private void closeAll(String userId) {
        var ids = sessionsByUser.remove(userId);
        if (ids == null) {
            return;
        }
        for (var id : ids) {
            var socket = sockets.get(id);
            if (socket != null && socket.isOpen()) {
                try {
                    socket.close(REVOKED);
                } catch (IOException exception) {
                    log.debug("Closing a revoked socket failed: {}", exception.getMessage());
                }
            }
        }
    }
}
