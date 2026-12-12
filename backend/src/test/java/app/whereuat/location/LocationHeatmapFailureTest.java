package app.whereuat.location;

import app.whereuat.festival.FestivalStore;
import app.whereuat.group.GroupStore;
import app.whereuat.realtime.GroupChannel;
import app.whereuat.realtime.MembershipCache;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The festival heatmap is secondary: a Redis error there must not stop a location reaching the user's groups. */
class LocationHeatmapFailureTest {

    @Test
    void aFailingHeatmapWriteStillDeliversTheLocationToTheGroups() {
        var membershipCache = mock(MembershipCache.class);
        when(membershipCache.groupsOf("bob")).thenReturn(Set.of("g1"));
        var groupChannel = mock(GroupChannel.class);
        var festivalStore = mock(FestivalStore.class);
        doThrow(new RedisSystemException("connection lost", null)).when(festivalStore).record(eq("bob"), any());
        var meters = new SimpleMeterRegistry();
        var locations = new LocationService(mock(StringRedisTemplate.class), mock(GroupStore.class), membershipCache,
                groupChannel, mock(SimpMessagingTemplate.class),
                Clock.fixed(Instant.parse("2026-12-12T18:00:00Z"), ZoneOffset.UTC), meters, festivalStore);

        // The first location of a user is always saved, so it goes through the heatmap write.
        assertThatNoException().isThrownBy(() ->
                locations.ingest("bob", new LocationMessage(43.963632, 28.641041, 5.0, 80)));

        verify(festivalStore).record(eq("bob"), any());
        verify(groupChannel).publishLocation(eq(Set.of("g1")), eq("bob"), any());
        assertThat(meters.counter("whereuat.festival.record.failed").count()).isEqualTo(1);
    }
}
