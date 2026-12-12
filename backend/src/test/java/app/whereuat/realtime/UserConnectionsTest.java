package app.whereuat.realtime;

import app.whereuat.auth.SessionsRevokedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.messaging.SessionConnectedEvent;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserConnectionsTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private final UserConnections connections = new UserConnections(
            mock(Backplane.class), mock(RealtimeScheduler.class), Clock.fixed(NOW, ZoneOffset.UTC));
    private final WebSocketHandler handler = connections.decorate(mock(WebSocketHandler.class));

    @Test
    void aFailedCloseKeepsTheSocketTrackedAndIsRetried() throws Exception {
        var socket = connect("ws-1", "alice", NOW.plusSeconds(600));
        doThrow(new IOException("broken pipe")).doNothing().when(socket).close(UserConnections.REVOKED);

        connections.onSessionsRevoked(SessionsRevokedEvent.all("alice"));
        connections.sweep();
        verify(socket, times(2)).close(UserConnections.REVOKED);

        handler.afterConnectionClosed(socket, UserConnections.REVOKED);
        connections.sweep();
        verify(socket, times(2)).close(UserConnections.REVOKED);
    }

    @Test
    void theSweepClosesSocketsWithExpiredTokens() throws Exception {
        var expired = connect("ws-1", "alice", NOW);
        var valid = connect("ws-2", "bob", NOW.plusSeconds(1));
        doNothing().when(expired).close(UserConnections.EXPIRED);

        connections.sweep();

        verify(expired).close(UserConnections.EXPIRED);
        verify(valid, never()).close(any(CloseStatus.class));
    }

    private WebSocketSession connect(String id, String userId, Instant expiresAt) throws Exception {
        var socket = mock(WebSocketSession.class);
        when(socket.getId()).thenReturn(id);
        when(socket.isOpen()).thenReturn(true);
        handler.afterConnectionEstablished(socket);

        var jwt = Jwt.withTokenValue("t").header("alg", "ES256").subject(userId).claim("sid", "s-" + id)
                .issuedAt(NOW.minusSeconds(60)).expiresAt(expiresAt).build();
        var headers = SimpMessageHeaderAccessor.create();
        headers.setSessionId(id);
        var message = MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
        connections.onConnected(new SessionConnectedEvent(this, message, new JwtAuthenticationToken(jwt)));
        return socket;
    }
}
