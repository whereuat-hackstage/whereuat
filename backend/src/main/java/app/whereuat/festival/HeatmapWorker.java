package app.whereuat.festival;

import app.whereuat.festival.FestivalArea.Cell;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Recomputes the festival heatmap every {@code interval} (design §8.7). Every replica asks for {@code lock:heatmap}
 * once per interval; the first one gets it and does the work. The lock isn't released, it expires a little before
 * the next interval, so the work happens once per interval however many replicas run.
 */
@Slf4j
@Component
public class HeatmapWorker implements SmartLifecycle {
    private final FestivalStore store;
    private final FestivalProperties properties;
    private final Clock clock;
    private final String token = "heatmap-" + UUID.randomUUID();

    private volatile boolean running;
    private Thread worker;

    public HeatmapWorker(FestivalStore store, FestivalProperties properties, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void start() {
        running = true;
        worker = Thread.ofVirtual().name("heatmap-worker").start(this::loop);
    }

    @Override
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(Duration.ofSeconds(5));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop() {
        while (running) {
            // Waits first: right after a deploy, the heatmap written by the previous replica is still valid.
            sleep(properties.interval());
            if (!running) {
                break;
            }
            try {
                runIfLeader();
            } catch (Exception exception) {
                log.warn("Heatmap update failed, retrying next interval: {}", exception.getMessage());
            }
        }
    }

    /** Recomputes the heatmap unless another replica already has this interval. */
    boolean runIfLeader() {
        // A little shorter than the interval, so this replica's next attempt finds the lock free.
        var lockTtl = properties.interval().multipliedBy(9).dividedBy(10);
        if (!store.tryLead(token, lockTtl)) {
            return false;
        }
        recompute();
        return true;
    }

    void recompute() {
        var counts = new HashMap<Cell, Integer>();
        for (var key : store.activeCells(clock.instant().minus(properties.window()))) {
            counts.merge(Cell.parse(key), 1, Integer::sum);
        }
        var shown = new LinkedHashMap<Cell, Integer>();
        counts.entrySet().stream()
                .filter(entry -> entry.getValue() >= properties.minPeople())
                .sorted(Map.Entry.comparingByKey(Comparator.comparingInt(Cell::y).thenComparingInt(Cell::x)))
                .forEach(entry -> shown.put(entry.getKey(), entry.getValue()));
        store.saveHeatmap(shown, properties.interval().multipliedBy(3));
    }

    private void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
