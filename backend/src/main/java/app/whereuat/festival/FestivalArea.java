package app.whereuat.festival;

import app.whereuat.festival.FestivalProperties.Point;
import org.springframework.stereotype.Component;

/**
 * The festival area and its heatmap grid, in metres east ({@code x}) and north ({@code y}) of the origin. Uses the
 * same flat conversion as the 3D export ({@code COORDONATE.md}), so cells line up with the model on the map.
 */
@Component
public class FestivalArea {
    // Metres per degree at the festival's latitude (44° N), as in the 3D export.
    private static final double METRES_PER_DEGREE_LNG = 80_140;
    private static final double METRES_PER_DEGREE_LAT = 111_132;

    /** A heatmap cell: column {@code x} east and row {@code y} north of the origin. */
    public record Cell(int x, int y) {
        String key() {
            return x + ":" + y;
        }

        static Cell parse(String key) {
            var parts = key.split(":");
            return new Cell(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        }
    }

    private final Point origin;
    private final int cellSize;
    private final double[] xs;
    private final double[] ys;

    public FestivalArea(FestivalProperties properties) {
        if (properties.area() == null || properties.area().size() < 3) {
            throw new IllegalStateException("whereuat.festival.area needs at least 3 corners");
        }
        if (properties.cellSize() <= 0) {
            throw new IllegalStateException("whereuat.festival.cell-size must be positive");
        }
        this.origin = properties.origin();
        this.cellSize = properties.cellSize();
        var corners = properties.area();
        this.xs = new double[corners.size()];
        this.ys = new double[corners.size()];
        for (int i = 0; i < corners.size(); i++) {
            xs[i] = x(corners.get(i).lng());
            ys[i] = y(corners.get(i).lat());
        }
    }

    /** Even-odd ray casting on the corners, in metres. */
    public boolean contains(double lat, double lng) {
        double x = x(lng);
        double y = y(lat);
        boolean inside = false;
        for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
            if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) {
                inside = !inside;
            }
        }
        return inside;
    }

    public Cell cellOf(double lat, double lng) {
        return new Cell((int) Math.floor(x(lng) / cellSize), (int) Math.floor(y(lat) / cellSize));
    }

    public Point centreOf(Cell cell) {
        double x = (cell.x() + 0.5) * cellSize;
        double y = (cell.y() + 0.5) * cellSize;
        return new Point(round(origin.lat() + y / METRES_PER_DEGREE_LAT),
                round(origin.lng() + x / METRES_PER_DEGREE_LNG));
    }

    private double x(double lng) {
        return (lng - origin.lng()) * METRES_PER_DEGREE_LNG;
    }

    private double y(double lat) {
        return (lat - origin.lat()) * METRES_PER_DEGREE_LAT;
    }

    /** 6 decimals is about 10 cm, plenty for a 30 m cell. */
    private static double round(double coordinate) {
        return Math.round(coordinate * 1_000_000) / 1_000_000.0;
    }
}
