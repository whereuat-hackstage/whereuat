package app.whereuat.location;

import app.whereuat.group.Member;

import java.util.Collection;
import java.util.List;

/** One entry of a {@code /user/queue/locations} frame (design §8.1). */
public record LocationUpdate(List<String> groupIds, String userId, double lat, double lng, Double acc, Integer bat,
                             long ts) {

    static LocationUpdate of(Collection<String> groupIds, String userId, Member.Location location) {
        return new LocationUpdate(List.copyOf(groupIds), userId, location.lat(), location.lng(), location.accuracy(),
                location.battery(), location.timestamp().getEpochSecond());
    }
}
