package local.feedwatch;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@Service
class PhotoStage {
    private static final int PARALLELISM = 4;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    private final java.util.concurrent.ExecutorService workers = Executors.newFixedThreadPool(
        PARALLELISM, Thread.ofPlatform().daemon().name("photo-check-", 0).factory());
    private final ImageProbe probe;
    private final History history;

    PhotoStage(ImageProbe probe, History history) {
        this.probe = probe;
        this.history = history;
    }

    PhotoStatus run(long run, Map<String, Offer> offers, FeedInput.PhotoFetcher fetcher) throws InterruptedException {
        var urls = groups(offers).keySet().iterator();
        var queue = new ExecutorCompletionService<ImageCheck>(workers);
        var pending = new HashSet<Future<ImageCheck>>();
        boolean hasSkipped = false;
        try {
            while (urls.hasNext() || !pending.isEmpty()) {
                while (urls.hasNext() && pending.size() < PARALLELISM) {
                    String url = urls.next();
                    pending.add(queue.submit(() -> probe.test(url, address -> fetcher.get(address, REQUEST_TIMEOUT))));
                }
                var completed = queue.take();
                pending.remove(completed);
                var result = completed.get();
                history.photo(run, result);
                hasSkipped |= result.result() == PhotoResult.NOT_CHECKED;
            }
        } catch (ExecutionException ex) {
            throw new IllegalStateException("Image probe crashed", ex.getCause());
        } finally {
            pending.forEach(task -> task.cancel(true));
        }
        return hasSkipped ? PhotoStatus.COMPLETE_WITH_SKIPS : PhotoStatus.COMPLETE;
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

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }
}
