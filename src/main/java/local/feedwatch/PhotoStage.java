package local.feedwatch;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

record PhotoWork(String cursor, boolean complete) {}

@Service
class PhotoStage {
    static final int LIMIT = 100;
    private static final Duration BUDGET = Duration.ofMinutes(3);
    private static final long REQUEST_NANOS = Duration.ofSeconds(8).toNanos();
    private final java.util.concurrent.ExecutorService workers = Executors.newFixedThreadPool(
        4, Thread.ofPlatform().daemon().name("photo-check-", 0).factory());
    private final ImageProbe probe;
    private final FeedInput input;
    private final History history;

    PhotoStage(ImageProbe probe, FeedInput input, History history) {
        this.probe = probe;
        this.input = input;
        this.history = history;
    }

    PhotoWork run(long sourceId, long run, Map<String, Offer> offers) throws InterruptedException {
        long deadline = System.nanoTime() + BUDGET.toNanos();
        var urls = List.copyOf(groups(offers).keySet());
        var selected = batch(urls, history.photoCursor(sourceId));
        var queue = new ExecutorCompletionService<ImageCheck>(workers);
        var tasks = selected.stream().map(url -> queue.submit(() -> {
            long remaining = deadline - System.nanoTime();
            return remaining <= 0 ? null : probe.test(url, address ->
                input.photo(address, Duration.ofNanos(Math.min(remaining, REQUEST_NANOS))));
        })).toList();
        var finished = new HashSet<String>();
        int checked = 0;
        try {
            for (int i = 0; i < tasks.size(); i++) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                var ready = queue.poll(remaining, TimeUnit.NANOSECONDS);
                if (ready == null) {
                    break;
                }
                var item = ready.get();
                if (item == null) {
                    break;
                }
                history.photo(run, item);
                finished.add(item.url());
                if (item.result() != PhotoResult.NOT_CHECKED) {
                    checked++;
                }
            }
        } catch (java.util.concurrent.ExecutionException ex) {
            throw new IllegalStateException("Image probe crashed", ex.getCause());
        } finally {
            tasks.forEach(task -> task.cancel(true));
        }
        // Advance over the completed prefix so late tasks are eligible on the next run.
        String cursor = null;
        for (String url : selected) {
            if (!finished.contains(url)) {
                break;
            }
            cursor = url;
        }
        return new PhotoWork(cursor, checked == urls.size());
    }

    static Map<String, List<String>> groups(Map<String, Offer> offers) {
        var groups = new TreeMap<String, List<String>>();
        for (var offer : offers.values()) {
            for (String url : offer.photos()) {
                groups.computeIfAbsent(url, key -> new ArrayList<>()).add(offer.id());
            }
        }
        return groups;
    }

    static List<String> batch(List<String> sorted, String cursor) {
        if (sorted.isEmpty()) {
            return List.of();
        }
        int start = 0;
        if (cursor != null) {
            int position = java.util.Collections.binarySearch(sorted, cursor);
            start = (position >= 0 ? position + 1 : -position - 1) % sorted.size();
        }
        var batch = new ArrayList<String>();
        for (int i = 0; i < Math.min(sorted.size(), LIMIT); i++) {
            batch.add(sorted.get((start + i) % sorted.size()));
        }
        return batch;
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }
}
