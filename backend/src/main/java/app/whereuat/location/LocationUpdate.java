package app.whereuat.location;

import app.whereuat.group.Member;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * One entry of a {@code /user/queue/locations} frame (design §8.1). Null fields are left out to keep frames small;
 * {@code online} is only set in the snapshot (live updates come from connected users).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LocationUpdate(List<String> groupIds, String userId, double lat, double lng, Double acc, Integer bat,
                             long ts, Boolean online) {

    public static LocationUpdate of(Collection<String> groupIds, String userId, Member.Location location) {
        return new LocationUpdate(List.copyOf(groupIds), userId, location.lat(), location.lng(), location.accuracy(),
                location.battery(), location.timestamp().getEpochSecond(), null);
    }

    LocationUpdate withOnline(boolean online) {
        return new LocationUpdate(groupIds, userId, lat, lng, acc, bat, ts, online);
    }

    /** The same member seen through several groups: one entry with all the groups and the newer position. */
    public LocationUpdate merge(LocationUpdate other) {
        var groups = new LinkedHashSet<>(groupIds);
        groups.addAll(other.groupIds);
        var newer = other.ts >= ts ? other : this;
        return new LocationUpdate(List.copyOf(groups), userId, newer.lat, newer.lng, newer.acc, newer.bat, newer.ts,
                newer.online);
    }
}
