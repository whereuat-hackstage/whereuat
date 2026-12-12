package app.whereuat.festival;

import app.whereuat.common.BaseResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class HeatmapController {
    private final FestivalStore store;
    private final FestivalArea area;

    /** A shown heatmap cell: its centre and how many people were in it during the window. */
    public record HeatCell(double lat, double lng, int people) {
    }

    @GetMapping("/festival/heatmap")
    public BaseResponse<List<HeatCell>> heatmap() {
        return BaseResponse.ok(store.heatmap().entrySet().stream()
                .map(entry -> {
                    var centre = area.centreOf(entry.getKey());
                    return new HeatCell(centre.lat(), centre.lng(), entry.getValue());
                })
                .toList());
    }
}
