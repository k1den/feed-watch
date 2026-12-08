package local.feedwatch;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Service
class CheckService {
    private static final Logger log = LoggerFactory.getLogger(CheckService.class);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final History history;
    private final FeedParser parser;
    private final FeedInput input;
    private final PhotoStage photos;
    private final boolean startup;
    private long sourceId;
    private boolean active;
    private boolean closing;

    CheckService(History history, FeedParser parser, FeedInput input, PhotoStage photos,
                 @Value("${feed.startup:true}") boolean startup,
                 @Value("${CHECK_INTERVAL_MINUTES:60}") long intervalMinutes) {
        if (intervalMinutes < 1) {
            throw new IllegalArgumentException("CHECK_INTERVAL_MINUTES must be a positive integer.");
        }
        this.history = history;
        this.parser = parser;
        this.input = input;
        this.photos = photos;
        this.startup = startup;
    }

    @PostConstruct
    void initialize() {
        sourceId = history.source(input.sourceUrl(), input.demo()).id();
        history.interruptUnfinished();
    }

    @EventListener(ApplicationReadyEvent.class)
    void startupCheck() {
        if (startup) {
            start(null);
        }
    }

    @Scheduled(fixedDelayString = "${CHECK_INTERVAL_MINUTES:60}", initialDelayString = "${CHECK_INTERVAL_MINUTES:60}",
        timeUnit = TimeUnit.MINUTES)
    void scheduledCheck() {
        start(null);
    }

    long sourceId() { return sourceId; }
    boolean demo() { return input.demo(); }

    synchronized boolean start(String scenario) {
        if (active || closing) {
            return false;
        }
        if (scenario != null) {
            history.scenario(sourceId, scenario);
        }
        var source = history.source(sourceId);
        long run = history.begin(sourceId);
        active = true;
        worker.execute(() -> check(source, run));
        return true;
    }

    private void check(Source source, long run) {
        try {
            Map<String, Offer> offers;
            try {
                offers = parser.parse(input.xml(source));
                history.save(source.id(), run, offers);
            } catch (FeedProblem ex) {
                history.finish(run, ex.status, ex.getMessage());
                return;
            } catch (RuntimeException ex) {
                log.error("Feed check {} failed unexpectedly", run, ex);
                history.finish(run, FeedStatus.INTERNAL_ERROR, "Внутренняя ошибка проверки фида.");
                return;
            }

            try {
                var outcome = photos.run(source.id(), run, offers);
                history.finishPhotos(source.id(), run, outcome, null);
            } catch (InterruptedException ex) {
                history.finishPhotos(source.id(), run, new PhotoWork(null, false), "Проверка фото прервана.");
                Thread.currentThread().interrupt();
            } catch (RuntimeException ex) {
                log.error("Photo stage {} failed unexpectedly", run, ex);
                history.finishPhotos(source.id(), run, new PhotoWork(null, false), "Внутренняя ошибка проверки фото.");
            }
        } finally {
            try {
                history.prune(source.id());
            } finally {
                synchronized (this) {
                    active = false;
                }
            }
        }
    }

    @PreDestroy
    void stop() throws InterruptedException {
        synchronized (this) {
            closing = true;
            worker.shutdown();
        }
        if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
            worker.shutdownNow();
            worker.awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
