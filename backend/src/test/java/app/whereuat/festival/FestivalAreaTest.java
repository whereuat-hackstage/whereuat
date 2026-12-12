package app.whereuat.festival;

import app.whereuat.festival.FestivalArea.Cell;
import app.whereuat.festival.FestivalProperties.Point;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class FestivalAreaTest {
    private static final Point ORIGIN = new Point(43.964127, 28.639494);
    private static final List<Point> CORNERS = List.of(new Point(43.963737, 28.639228),
            new Point(43.961928, 28.645679), new Point(43.965320, 28.647361), new Point(43.966989, 28.641154));

    private final FestivalArea area = new FestivalArea(
            new FestivalProperties(CORNERS, ORIGIN, 30, 3, Duration.ofMinutes(5), Duration.ofSeconds(30)));

    @Test
    void theAreaTakesInBothMainStagesAndLeavesTheStreetsOutside() {
        assertThat(area.contains(43.963632, 28.641041)).as("Stage A").isTrue();
        assertThat(area.contains(43.963029, 28.642988)).as("Stage C").isTrue();
        assertThat(area.contains(43.964127, 28.637000)).as("west of the fence").isFalse();
        assertThat(area.contains(43.968500, 28.643000)).as("north of the fence").isFalse();
    }

    @Test
    void cellsCountFromCornerAOfTheModel() {
        assertThat(area.cellOf(ORIGIN.lat(), ORIGIN.lng())).isEqualTo(new Cell(0, 0));
        assertThat(area.cellOf(ORIGIN.lat() - 0.00001, ORIGIN.lng() - 0.00001)).isEqualTo(new Cell(-1, -1));
        // 124 m east and 55 m south of corner A
        assertThat(area.cellOf(43.963632, 28.641041)).isEqualTo(new Cell(4, -2));
    }

    @Test
    void aCellsCentreIsHalfACellFromItsCorner() {
        var centre = area.centreOf(new Cell(0, 0));
        assertThat(centre.lat()).isCloseTo(ORIGIN.lat() + 15 / 111_132.0, within(1e-6));
        assertThat(centre.lng()).isCloseTo(ORIGIN.lng() + 15 / 80_140.0, within(1e-6));
        assertThat(area.cellOf(centre.lat(), centre.lng())).isEqualTo(new Cell(0, 0));
    }

    @Test
    void anAreaNeedsAtLeastThreeCorners() {
        var properties = new FestivalProperties(CORNERS.subList(0, 2), ORIGIN, 30, 3, Duration.ofMinutes(5),
                Duration.ofSeconds(30));
        assertThatThrownBy(() -> new FestivalArea(properties)).isInstanceOf(IllegalStateException.class);
    }
}
