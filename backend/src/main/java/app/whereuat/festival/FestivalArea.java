package app.whereuat.festival;

import app.whereuat.festival.FestivalProperties.Point;
import com.uber.h3core.H3Core;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * The festival area and its heatmap grid. Cells are Uber H3 hexagons ({@code whereuat.festival.resolution}),
 * identified by their H3 address, e.g. {@code 8b1e2c4d5a6bfff}.
 */
@Component
public class FestivalArea {
    private final H3Core h3;
    private final int resolution;
    private final double[] lats;
    private final double[] lngs;

    public FestivalArea(FestivalProperties properties) {
        if (properties.area() == null || properties.area().size() < 3) {
            throw new IllegalStateException("whereuat.festival.area needs at least 3 corners");
        }
        if (properties.minPeople() < 3) {
            // A privacy rule, not a tuning knob: a cell with 1 or 2 people shows where those people are.
            throw new IllegalStateException("whereuat.festival.min-people must be at least 3");
        }
        if (properties.resolution() < 0 || properties.resolution() > 15) {
            throw new IllegalStateException("whereuat.festival.resolution must be an H3 resolution, 0 to 15");
        }
        try {
            // Loads H3's native library; the instance is thread-safe.
            this.h3 = H3Core.newInstance();
        } catch (IOException exception) {
            throw new UncheckedIOException("Could not load the H3 native library", exception);
        }
        this.resolution = properties.resolution();
        var corners = properties.area();
        this.lats = new double[corners.size()];
        this.lngs = new double[corners.size()];
        for (int i = 0; i < corners.size(); i++) {
            lats[i] = corners.get(i).lat();
            lngs[i] = corners.get(i).lng();
        }
    }

    /** Even-odd ray casting on the corners. Degrees work as well as metres here: the area is a few hundred metres. */
    public boolean contains(double lat, double lng) {
        boolean inside = false;
        for (int i = 0, j = lats.length - 1; i < lats.length; j = i++) {
            if ((lats[i] > lat) != (lats[j] > lat)
                    && lng < (lngs[j] - lngs[i]) * (lat - lats[i]) / (lats[j] - lats[i]) + lngs[i]) {
                inside = !inside;
            }
        }
        return inside;
    }

    /** The H3 address of the cell that contains the position. */
    public String cellOf(double lat, double lng) {
        return h3.latLngToCellAddress(lat, lng, resolution);
    }

    public Point centreOf(String cell) {
        var centre = h3.cellToLatLng(cell);
        return new Point(round(centre.lat), round(centre.lng));
    }

    /** 6 decimals is about 10 cm, plenty for a cell with 29 m sides. */
    private static double round(double coordinate) {
        return Math.round(coordinate * 1_000_000) / 1_000_000.0;
    }
}
