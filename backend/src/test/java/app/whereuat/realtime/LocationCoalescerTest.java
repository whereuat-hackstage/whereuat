package app.whereuat.realtime;

import app.whereuat.group.Member;
import app.whereuat.location.LocationUpdate;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class LocationCoalescerTest {
    private final Watchers watchers = mock(Watchers.class);
    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final LocationCoalescer coalescer = new LocationCoalescer(watchers, messaging, null);

    @Test
    void aWatcherGetsOneEntryPerMemberPerTickWithAllSharedGroupsAndTheNewestPosition() {
        when(watchers.watchingUsers("g1")).thenReturn(Set.of("alice"));
        when(watchers.watchingUsers("g2")).thenReturn(Set.of("alice", "bob"));

        coalescer.add(update("g1", "bob", 10, 100));
        coalescer.add(update("g2", "bob", 20, 105));
        coalescer.add(update("g1", "bob", 30, 104));
        coalescer.flush();

        verify(messaging).convertAndSendToUser("alice", LocationCoalescer.QUEUE, List.of(new LocationUpdate(
                List.of("g1", "g2"), "bob", 20, 20, null, null, 105, null, null)));
        verify(messaging, never()).convertAndSendToUser(eq("bob"), anyString(), any());

        coalescer.flush();
        verifyNoMoreInteractions(messaging);
    }

    private static LocationUpdate update(String groupId, String userId, double lat, long ts) {
        return LocationUpdate.of(List.of(groupId), userId,
                new Member.Location(lat, lat, null, null, Instant.ofEpochSecond(ts)));
    }
}
