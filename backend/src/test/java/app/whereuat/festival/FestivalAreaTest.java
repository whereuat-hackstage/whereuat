package app.whereuat.festival;

import app.whereuat.festival.FestivalProperties.Point;
import com.uber.h3core.AreaUnit;
import com.uber.h3core.H3Core;
import com.uber.h3core.LengthUnit;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class FestivalAreaTest {
    private static final List<Point> CORNERS = List.of(new Point(43.963737, 28.639228),
            new Point(43.961928, 28.645679), new Point(43.965320, 28.647361), new Point(43.966989, 28.641154));
    private static final Point STAGE_A = new Point(43.963632, 28.641041);

    private final FestivalArea area = new FestivalArea(properties(CORNERS, 11, 3));

    @Test
    void theAreaTakesInBothMainStagesAndLeavesTheStreetsOutside() {
        assertThat(area.contains(STAGE_A.lat(), STAGE_A.lng())).as("Stage A").isTrue();
        assertThat(area.contains(43.963029, 28.642988)).as("Stage C").isTrue();
        assertThat(area.contains(43.964127, 28.637000)).as("west of the fence").isFalse();
        assertThat(area.contains(43.968500, 28.643000)).as("north of the fence").isFalse();
    }

    @Test
    void cellsAreResolution11HexagonsWithSidesOfAbout29Metres() throws IOException {
        var h3 = H3Core.newInstance();
        var cell = area.cellOf(STAGE_A.lat(), STAGE_A.lng());

        assertThat(h3.isValidCell(cell)).isTrue();
        assertThat(h3.getResolution(cell)).isEqualTo(11);
        assertThat(h3.cellArea(cell, AreaUnit.m2)).isBetween(1_800.0, 2_500.0);
        assertThat(h3.getHexagonEdgeLengthAvg(11, LengthUnit.m)).isBetween(20.0, 35.0);
    }

    @Test
    void nearbyPositionsShareACellAndDistantOnesDont() {
        var cell = area.cellOf(STAGE_A.lat(), STAGE_A.lng());
        var centre = area.centreOf(cell);

        assertThat(area.cellOf(centre.lat() + 5 / 111_132.0, centre.lng() - 5 / 80_140.0)).isEqualTo(cell);
        assertThat(area.cellOf(STAGE_A.lat(), STAGE_A.lng() + 100 / 80_140.0)).isNotEqualTo(cell);
    }

    @Test
    void aCellsCentreIsInsideTheCell() {
        var cell = area.cellOf(STAGE_A.lat(), STAGE_A.lng());
        var centre = area.centreOf(cell);

        assertThat(area.cellOf(centre.lat(), centre.lng())).isEqualTo(cell);
        // Within one cell of the position it came from
        assertThat(centre.lat()).isCloseTo(STAGE_A.lat(), within(30 / 111_132.0));
        assertThat(centre.lng()).isCloseTo(STAGE_A.lng(), within(30 / 80_140.0));
    }

    @Test
    void anAreaNeedsAtLeastThreeCornersAndAValidResolution() {
        assertThatThrownBy(() -> new FestivalArea(properties(CORNERS.subList(0, 2), 11, 3)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new FestivalArea(properties(CORNERS, 16, 3)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cellsWithFewerThanThreePeopleCantBeConfiguredToShow() {
        assertThatThrownBy(() -> new FestivalArea(properties(CORNERS, 11, 2)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("min-people");
    }

    private static FestivalProperties properties(List<Point> corners, int resolution, int minPeople) {
        return new FestivalProperties(corners, resolution, minPeople, Duration.ofMinutes(5), Duration.ofSeconds(30));
    }
}
