package local.feedwatch;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class PostgresFlowIT {
    private static final Pattern TOKEN = Pattern.compile("name=\"token\" value=\"([^\"]+)\"");
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void savesReportsAcrossFailuresAndApplicationRestart() throws Exception {
        try (var postgres = new PostgreSQLContainer<>("postgres:17.7-alpine")) {
            postgres.start();
            long first;
            long updated;
            long firstRun;
            try (var app = open(postgres)) {
                String home = home(app);
                var checks = app.getBean(CheckService.class);
                var report = app.getBean(Report.class);
                var fixtures = app.getBean(ProbeFixtures.class);
                long source = checks.sourceId();
                assertThat(read(home)).contains("Данных пока нет.");
                assertThat(submit(home, "first", "invalid")).isEqualTo(403);

                // Keep the worker busy while two independent entry points try to start another run.
                fixtures.entered = new CountDownLatch(1);
                fixtures.release = new CountDownLatch(1);
                assertThat(submit(home, "first")).isEqualTo(302);
                try {
                    assertThat(fixtures.entered.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(read(home)).contains("Проверяется");
                    assertThat(submit(home, "update")).isEqualTo(302);
                    checks.scheduledCheck();
                    var running = report.read(source);
                    assertThat(running.runs()).hasSize(1);
                    assertThat(running.busy()).isTrue();
                    assertThat(running.source().scenario()).isEqualTo("first");
                } finally {
                    fixtures.release.countDown();
                }

                var initial = finished(report, source, 1);
                firstRun = initial.latest().id();
                first = initial.snapshot().id();
                assertThat(initial.changes()).isEmpty();
                assertThat(initial.photos().checked()).isEqualTo(3);
                assertThat(initial.photos().total()).isEqualTo(3);

                assertThat(submit(home, "failure")).isEqualTo(302);
                var failed = finished(report, source, 2);
                assertThat(failed.latest().status()).isEqualTo(FeedStatus.HTTP_ERROR);
                assertThat(failed.latest().snapshotId()).isNull();
                assertThat(failed.snapshot().id()).isEqualTo(first);
                assertThat(failed.changes()).isEmpty();
                assertThat(read(home)).contains("Демо-источник вернул HTTP 503", "Статистика и изменения по снимку от");

                assertThat(submit(home, "update")).isEqualTo(302);
                var next = finished(report, source, 3);
                updated = next.snapshot().id();
                assertThat(next.latest().baselineId()).isEqualTo(first);
                assertThat(next.changes()).extracting(Change::type).containsExactlyInAnyOrder(ChangeType.values());
                assertThat(next.photos().checked()).isEqualTo(2);
                assertThat(next.photos().missingIds()).containsExactly("004");
                assertThat(next.photos().issues()).singleElement().satisfies(issue -> {
                    assertThat(issue.check().code()).isEqualTo(404);
                    assertThat(issue.ids()).containsExactly("003");
                });
                assertThat(read(home)).contains("Пропало из фида</td>", "listings.example.org/002",
                    "Изменились фотографии</td>", "Проверено 2 из 2", "HTTP 404", "Объявлений без ссылок на фото");
                assertThat(read(home + "?type=MISSING")).contains("listings.example.org/002")
                    .doesNotContain("listings.example.org/004", "Изменились фотографии</td>");

                String[] invalid = {"<realty-feed><offer>", "<realty-feed/>",
                    "<realty-feed><offer internal-id='a'/><offer internal-id='a'/></realty-feed>"};
                var statuses = new FeedStatus[] {FeedStatus.INVALID_XML, FeedStatus.EMPTY, FeedStatus.INVALID_XML};
                for (int i = 0; i < invalid.length; i++) {
                    fixtures.override = invalid[i];
                    assertThat(submit(home, "update")).isEqualTo(302);
                    var unchanged = finished(report, source, i + 4);
                    assertThat(unchanged.latest().status()).isEqualTo(statuses[i]);
                    assertThat(unchanged.snapshot().id()).isEqualTo(updated);
                    assertThat(unchanged.source().baseline()).isEqualTo(first);
                }

                var history = app.getBean(History.class);
                // A long, poorly compressible query can exceed a btree index entry.
                String query = new java.util.Random(124).ints(6000, 'a', 'z' + 1)
                    .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
                String separateUrl = "https://separate.example.org/feed.xml?ref=" + query;
                var other = history.source(separateUrl, false);
                assertThat(history.source(separateUrl, false).id()).isEqualTo(other.id());
                long run = history.begin(other.id());
                long snapshot = history.save(other.id(), run, initial.snapshot().offers());
                history.finishPhotos(other.id(), run, new PhotoWork(null, true), null);
                assertThat(report.read(other.id()).source().baseline()).isNull();
                for (int i = 0; i < 32; i++) {
                    long failure = history.begin(other.id());
                    history.finish(failure, FeedStatus.HTTP_ERROR, "503");
                    history.prune(other.id());
                }
                assertThat(report.read(other.id()).runs()).hasSize(30);
                assertThat(report.read(other.id()).snapshot().id()).isEqualTo(snapshot);
            }
            try (var app = open(postgres)) {
                var history = app.getBean(History.class);
                var data = app.getBean(Report.class).read(app.getBean(CheckService.class).sourceId());
                assertThat(data.snapshot().id()).isEqualTo(updated);
                assertThat(data.source().baseline()).isEqualTo(first);
                assertThat(data.runs()).hasSize(6).last().extracting(Run::id).isEqualTo(firstRun);
                assertThat(history.photos(firstRun)).hasSize(3);
                assertThat(read(home(app))).contains("listings.example.org/002", "Проверено 2 из 2");
            }
        }
    }

    private static ServletWebServerApplicationContext open(PostgreSQLContainer<?> pg) {
        return (ServletWebServerApplicationContext) new SpringApplicationBuilder(FeedWatch.class, Fixtures.class).run(
            "--feed.startup=false", "--FEED_URL=", "--PHOTO_ALLOWED_HOSTS=", "--server.port=0",
            "--spring.datasource.url=" + pg.getJdbcUrl(), "--spring.datasource.username=" + pg.getUsername(),
            "--spring.datasource.password=" + pg.getPassword());
    }

    private static ReportData finished(Report reports, long source, int count) {
        await().atMost(Duration.ofSeconds(8)).untilAsserted(() -> {
            var data = reports.read(source);
            assertThat(data.runs()).hasSize(count);
            assertThat(data.busy()).isFalse();
        });
        return reports.read(source);
    }

    private static String home(ServletWebServerApplicationContext app) {
        return "http://127.0.0.1:" + app.getWebServer().getPort() + "/";
    }

    private String read(String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    private int submit(String home, String scenario) throws Exception {
        var matcher = TOKEN.matcher(read(home));
        assertThat(matcher.find()).isTrue();
        return submit(home, scenario, matcher.group(1));
    }

    private int submit(String home, String scenario, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(home + "checks")).timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString("token=" + token + "&scenario=" + scenario)).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean @Primary ProbeFixtures probeFixtures() { return new ProbeFixtures(); }
    }

    static class ProbeFixtures extends DemoFeed {
        volatile CountDownLatch entered;
        volatile CountDownLatch release;
        volatile String override;

        @Override byte[] read(String scenario) throws FeedProblem {
            if (entered != null) {
                entered.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Fixture release timed out");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }
            return override == null ? super.read(scenario) : override.getBytes(StandardCharsets.UTF_8);
        }
    }
}
