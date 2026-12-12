package app.whereuat.festival;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Festival crowd heatmap (design §8.7).
 *
 * @param area      corners of the festival area, in order around it; positions outside are not counted
 * @param origin    grid origin: corner A of the 3D model, so heatmap cells line up with the map's metres
 * @param cellSize  side of a heatmap cell, in metres
 * @param minPeople people a cell needs before it is shown; fewer would reveal where individuals are
 * @param window    only positions newer than this are counted
 * @param interval  how often one replica recomputes the heatmap
 */
@ConfigurationProperties("whereuat.festival")
public record FestivalProperties(
        List<Point> area,
        Point origin,
        int cellSize,
        int minPeople,
        Duration window,
        Duration interval
) {
    public record Point(double lat, double lng) {
    }
}
