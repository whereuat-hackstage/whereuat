package app.whereuat.festival;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Festival crowd heatmap (design §8.7).
 *
 * @param area       corners of the festival area, in order around it; positions outside are not counted
 * @param resolution H3 resolution of the heatmap cells; 11 is a hexagon with about 29 m sides
 * @param minPeople  people a cell needs before it is shown; fewer would reveal where individuals are
 * @param window     only positions newer than this are counted
 * @param interval   how often one replica recomputes the heatmap
 */
@ConfigurationProperties("whereuat.festival")
public record FestivalProperties(
        List<Point> area,
        int resolution,
        int minPeople,
        Duration window,
        Duration interval
) {
    public record Point(double lat, double lng) {
    }
}
