package local.feedwatch;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Service
class CheckService {
    private static final Logger log = LoggerFactory.getLogger(CheckService.class);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final History history;
    private final FeedParser parser;
    private final DemoFeed demoFeed;
    private long sourceId;
    private boolean active;
    private boolean closing;

    CheckService(History history, FeedParser parser, DemoFeed demoFeed) {
        this.history = history;
        this.parser = parser;
        this.demoFeed = demoFeed;
    }

    @PostConstruct
    void initialize() {
        sourceId = history.source("demo:fixture", true).id();
        history.interruptUnfinished();
    }

    long sourceId() { return sourceId; }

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
            var offers = parser.parse(demoFeed.read(source.scenario()));
            history.save(source.id(), run, offers);
            history.finish(run, FeedStatus.OK, null);
        } catch (FeedProblem ex) {
            history.finish(run, ex.status, ex.getMessage());
        } catch (RuntimeException ex) {
            log.error("Check {} failed unexpectedly", run, ex);
            history.finish(run, FeedStatus.INTERNAL_ERROR, "Внутренняя ошибка проверки.");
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
        }
    }
}
