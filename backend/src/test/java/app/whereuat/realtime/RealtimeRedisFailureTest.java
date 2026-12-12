package app.whereuat.realtime;

import app.whereuat.group.GroupEvent;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Redis errors in the real-time layer must not leave state behind or fail the request that caused them. */
class RealtimeRedisFailureTest {

    @Test
    void aUserIsForgottenEvenWhenRemovingTheirPresenceFails() {
        // The first script call (connect: add the field) works, the second (disconnect: remove it) fails.
        var scriptCalls = new AtomicInteger();
        var redis = mock(StringRedisTemplate.class, invocation -> {
            if (!invocation.getMethod().getName().equals("execute")) {
                return null;
            }
            if (scriptCalls.incrementAndGet() == 2) {
                throw new RedisSystemException("connection lost", null);
            }
            return 1L;
        });
        var cache = mock(MembershipCache.class);
        when(cache.groupsOf("bob")).thenReturn(Set.of());
        var presence = new Presence(redis, cache, mock(GroupChannel.class), mock(RealtimeScheduler.class));
        Principal bob = () -> "bob";

        presence.onConnected(new SessionConnectedEvent(this, message("s1"), bob));
        presence.onDisconnect(new SessionDisconnectEvent(this, message("s1"), "s1", CloseStatus.NORMAL, bob));
        presence.refresh();

        assertThat(scriptCalls).as("the failing remove ran").hasValue(2);

        verify(redis, never()).executePipelined(any(org.springframework.data.redis.core.RedisCallback.class));
    }

    @Test
    void aFailedInvalidationNeitherFailsTheChangeNorSkipsTheEvent() {
        var cache = mock(MembershipCache.class);
        var channel = mock(GroupChannel.class);
        doThrow(new RedisSystemException("connection lost", null)).when(cache).invalidate("bob");
        var relay = new GroupEventRelay(cache, channel);

        assertThatNoException().isThrownBy(() ->
                relay.relay(new GroupEvent(GroupEvent.Type.MEMBER_JOINED, "g1", "bob")));
        verify(channel).publishEvent("g1", "member.joined", "bob");

        doThrow(new RedisSystemException("connection lost", null)).when(channel).publishEvent("g1", "member.left", "bob");
        assertThatNoException().isThrownBy(() ->
                relay.relay(new GroupEvent(GroupEvent.Type.MEMBER_LEFT, "g1", "bob")));
    }

    private static Message<byte[]> message(String sessionId) {
        var accessor = SimpMessageHeaderAccessor.create();
        accessor.setSessionId(sessionId);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
