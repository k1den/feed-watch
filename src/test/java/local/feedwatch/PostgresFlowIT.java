package local.feedwatch;

import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.CookieManager;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class PostgresFlowIT {
    private static final Pattern TOKEN = Pattern.compile("name=\"token\" value=\"([^\"]+)\"");
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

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
                history.finishPhotos(run, PhotoStatus.COMPLETE, null);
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
                assertThat(history.photoCounts(firstRun).checked()).isEqualTo(3);
                assertThat(read(home(app))).contains("listings.example.org/002", "Проверено 2 из 2");
            }
        }
    }

    @Test
    void switchesToUrlAndFetchesFreshXmlAcrossRestarts() throws Exception {
        var requests = new AtomicInteger();
        var photoRequests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        String url = "http://feed.example.org:" + server.getAddress().getPort() + "/feed.xml";
        server.createContext("/feed.xml", exchange -> {
            try (exchange) {
                int count = requests.incrementAndGet();
                String id = exchange.getRequestURI().getQuery() == null ? (count == 1 ? "001" : "002") : "003";
                String cdn = count == 1 ? "cdn.example.org" : "another-cdn.example.org";
                String photo = url.replace("feed.example.org", cdn).replace("/feed.xml", "/photo.jpg");
                String blockedPhoto = photo.replace(cdn, "127.0.0.1");
                int size = count == 2 ? 128 : 1;
                String images = java.util.stream.IntStream.rangeClosed(1, size)
                    .mapToObj(index -> "<image>" + photo + "?id=" + index + "</image>")
                    .collect(java.util.stream.Collectors.joining());
                var body = ("""
                    <realty-feed><offer internal-id="%s">%s<image>%s</image></offer></realty-feed>
                    """.formatted(id, images, blockedPhoto)).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        var jpeg = new DemoFeed().photo("https://images.example.org/front.jpg").bytes();
        server.createContext("/photo.jpg", exchange -> {
            try (exchange) {
                photoRequests.incrementAndGet();
                exchange.sendResponseHeaders(200, jpeg.length);
                exchange.getResponseBody().write(jpeg);
            }
        });
        server.start();
        try (var postgres = new PostgreSQLContainer<>("postgres:17.7-alpine")) {
            postgres.start();
            long chosen;
            long firstSource;
            String secondUrl = url + "?source=other";
            try (var app = open(postgres)) {
                var home = home(app);
                var checks = app.getBean(CheckService.class);
                var reports = app.getBean(Report.class);
                long demo = checks.sourceId();
                assertThat(read(home)).contains("name=\"feedUrl\"");
                assertThat(submitForm(home, "feedUrl=" + encoded("http://127.0.0.1/feed.xml"))).isEqualTo(302);
                assertThat(read(home)).contains("Разрешены HTTP/HTTPS-адреса доменов");
                assertThat(checks.sourceId()).isEqualTo(demo);
                assertThat(requests).hasValue(0);

                assertThat(submitForm(home, "scenario=first&feedUrl=" + encoded(url))).isEqualTo(302);
                firstSource = checks.sourceId();
                assertThat(firstSource).isNotEqualTo(demo);
                var initial = finished(reports, firstSource, 1);
                assertThat(initial.source().url()).isEqualTo(url);
                assertThat(initial.snapshot().offers()).containsOnlyKeys("001");
                assertThat(initial.photos().checked()).isZero();
                assertThat(initial.photos().skipped()).isEqualTo(2);
                assertThat(initial.photos().pending()).isZero();
                assertThat(initial.photos().status()).isEqualTo("COMPLETE_WITH_SKIPS");
                assertThat(initial.photos().issues()).hasSize(2)
                    .allSatisfy(issue -> assertThat(issue.check().result()).isEqualTo(PhotoResult.NOT_CHECKED));
                assertThat(initial.changes()).isEmpty();
                assertThat(photoRequests).hasValue(0);
                assertThat(read(home)).contains("Разрешить публичные домены этого фида");
                assertThat(post(home, "photos/domains", "token=invalid&sourceId=" + firstSource + "&enabled=true"))
                    .isEqualTo(403);
                assertThat(submitForm(home, "photos/domains", "sourceId=" + firstSource + "&enabled=true")).isEqualTo(302);
                assertThat(read(home)).contains("Настройка доменов применяется", "Вернуть список доменов");

                assertThat(submitForm(home, "feedUrl=" + encoded(url))).isEqualTo(302);
                var next = finished(reports, firstSource, 2);
                assertThat(next.latest().baselineId()).isEqualTo(initial.snapshot().id());
                assertThat(next.snapshot().offers()).containsOnlyKeys("002");
                assertThat(next.photos().checked()).isEqualTo(128);
                assertThat(next.photos().skipped()).isEqualTo(1);
                assertThat(next.photos().pending()).isZero();
                assertThat(read(home)).contains("Проверено 128 из 129", "Пропущено 1", "Проверка завершена с пропусками");
                assertThat(next.photos().issues()).singleElement().satisfies(issue ->
                    assertThat(issue.check().url()).startsWith("http://127.0.0.1:"));
                assertThat(photoRequests).hasValue(128);
                assertThat(next.changes()).extracting(Change::type).containsExactly(ChangeType.ADDED, ChangeType.MISSING);

                assertThat(submitForm(home, "feedUrl=" + encoded(secondUrl))).isEqualTo(302);
                chosen = checks.sourceId();
                assertThat(chosen).isNotEqualTo(firstSource);
                var different = finished(reports, chosen, 1);
                assertThat(different.snapshot().offers()).containsOnlyKeys("003");
                assertThat(different.changes()).isEmpty();
                assertThat(different.source().publicPhotoHosts()).isFalse();
                assertThat(different.photos().checked()).isZero();
                assertThat(reports.read(firstSource).runs()).hasSize(2);
                assertThat(requests).hasValue(3);
            }
            try (var app = open(postgres)) {
                var checks = app.getBean(CheckService.class);
                var reports = app.getBean(Report.class);
                assertThat(checks.sourceId()).isEqualTo(chosen);
                assertThat(reports.read(chosen).source().url()).isEqualTo(secondUrl);
                assertThat(reports.read(firstSource).source().publicPhotoHosts()).isTrue();
                assertThat(reports.read(chosen).source().publicPhotoHosts()).isFalse();
                checks.scheduledCheck();
                assertThat(finished(reports, chosen, 2).latest().status()).isEqualTo(FeedStatus.OK);
                assertThat(requests).hasValue(4);
                assertThat(submitForm(home(app), "useDemo=true&feedUrl=" + encoded(secondUrl))).isEqualTo(302);
                assertThat(finished(reports, checks.sourceId(), 1).source().demo()).isTrue();
            }
        } finally {
            server.stop(0);
        }
    }

    private static String encoded(String url) {
        return URLEncoder.encode(url, StandardCharsets.UTF_8);
    }

    private int submitForm(String home, String fields) throws Exception {
        return submitForm(home, "checks", fields);
    }

    private int submitForm(String home, String route, String fields) throws Exception {
        var matcher = TOKEN.matcher(read(home));
        assertThat(matcher.find()).isTrue();
        return post(home, route, "token=" + matcher.group(1) + "&" + fields);
    }

    private static ServletWebServerApplicationContext open(PostgreSQLContainer<?> pg) {
        return (ServletWebServerApplicationContext) new SpringApplicationBuilder(FeedWatch.class, Fixtures.class).run(
            "--feed.startup=false", "--FEED_URL=", "--PHOTO_ALLOWED_HOSTS=", "--server.port=0",
            "--spring.datasource.url=" + pg.getJdbcUrl(), "--spring.datasource.username=" + pg.getUsername(),
            "--spring.datasource.password=" + pg.getPassword());
    }

    private static ReportData finished(Report reports, long source, int count) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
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
        return post(home, "checks", "token=" + token + "&scenario=" + scenario);
    }

    private int post(String home, String route, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(home + route)).timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean @Primary ProbeFixtures probeFixtures() { return new ProbeFixtures(); }

        @Bean @Primary BoundedHttp mockedFeedHttp() {
            return new BoundedHttp(new DnsResolver() {
                @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                    if (!java.util.Set.of("feed.example.org", "cdn.example.org", "another-cdn.example.org").contains(host)) {
                        throw new UnknownHostException(host);
                    }
                    return new InetAddress[] {InetAddress.getLoopbackAddress()};
                }

                @Override public String resolveCanonicalHostname(String host) {
                    return host;
                }
            });
        }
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
