package local.feedwatch;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HttpPhotoTest {
    @Test
    void classifiesLocalHttpResponsesAndHonorsRangeAndDeadline() throws Exception {
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        var threads = Executors.newCachedThreadPool();
        server.setExecutor(threads);
        var range = new AtomicReference<String>();
        var requests = new AtomicInteger();
        var jpeg = new DemoFeed().photo("https://images.example.org/front.jpg").bytes();
        server.createContext("/jpeg", handler -> {
            range.set(handler.getRequestHeaders().getFirst("Range"));
            requests.incrementAndGet();
            reply(handler, 200, "image/jpeg", Arrays.copyOf(jpeg, 20_000));
        });
        server.createContext("/html", handler -> reply(handler, 200, "image/jpeg",
            "<!doctype html><html>ошибка</html>".getBytes(StandardCharsets.UTF_8)));
        server.createContext("/gone", handler -> reply(handler, 404, "text/plain", new byte[0]));
        server.createContext("/rate", handler -> reply(handler, 429, "text/plain", new byte[0]));
        server.createContext("/redirect", handler -> {
            handler.getResponseHeaders().set("Location", "/jpeg");
            reply(handler, 302, "text/plain", new byte[0]);
        });
        server.createContext("/svg", handler -> reply(handler, 200, "image/svg+xml",
            "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(StandardCharsets.UTF_8)));
        server.createContext("/slow", handler -> {
            try (handler) {
                Thread.sleep(1500);
                reply(handler, 200, "image/jpeg", jpeg);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (var http = new BoundedHttp(new DnsResolver() {
            @Override public InetAddress[] resolve(String host) throws java.net.UnknownHostException {
                return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
            }
            @Override public String resolveCanonicalHostname(String host) { return host; }
        })) {
            var allowed = Set.of("photos.example.org");
            String base = "http://photos.example.org:" + server.getAddress().getPort();
            var probe = new ImageProbe();
            ImageProbe.PhotoFetcher fetch = url -> http.fetch(url, allowed,
                url.endsWith("/slow") ? Duration.ofMillis(120) : Duration.ofSeconds(2), 512, true);
            assertThat(fetch.get(base + "/jpeg").bytes()).hasSize(512);
            assertThat(probe.test(base + "/jpeg", fetch).result()).isEqualTo(PhotoResult.AVAILABLE);
            assertThat(range.get()).isEqualTo("bytes=0-511");
            assertThat(probe.test(base + "/html", fetch).result()).isEqualTo(PhotoResult.UNEXPECTED);
            assertThat(probe.test(base + "/svg", fetch).result()).isEqualTo(PhotoResult.FORMAT_UNCHECKED);
            var gone = probe.test(base + "/gone", fetch);
            var rate = probe.test(base + "/rate", fetch);
            assertThat(gone.result()).isEqualTo(PhotoResult.HTTP_ERROR);
            assertThat(gone.code()).isEqualTo(404);
            assertThat(rate.code()).isEqualTo(429);
            assertThat(rate.detail()).isNotEqualTo(gone.detail());
            assertThat(probe.test(base + "/redirect", fetch).code()).isEqualTo(302);
            assertThat(requests).hasValue(2);
            assertThat(probe.test(base + "/slow", fetch).result()).isEqualTo(PhotoResult.TIMEOUT);
            assertThat(probe.test("http://not-allowed.example.org", fetch).result()).isEqualTo(PhotoResult.NOT_CHECKED);
            var limit = assertThrows(FeedProblem.class,
                () -> http.fetch(base + "/jpeg", allowed, Duration.ofSeconds(2), 512, false));
            assertThat(limit.status).isEqualTo(FeedStatus.LIMIT);
        } finally {
            server.stop(0);
            threads.shutdownNow();
        }
    }

    @Test
    void restrictsSchemesCredentialsAndSpecialAddressRanges() throws Exception {
        for (String literal : new String[] {"127.0.0.1", "10.0.0.1", "169.254.169.254", "100.64.1.1",
            "::1", "fe80::1", "fc00::1", "::ffff:127.0.0.1", "2001:db8::1", "2002:7f00:1::1"}) {
            assertThat(AllowedAddresses.isPublic(InetAddress.getByName(literal))).as(literal).isFalse();
        }
        for (String literal : new String[] {"8.8.8.8", "2606:4700::1111"}) {
            assertThat(AllowedAddresses.isPublic(InetAddress.getByName(literal))).as(literal).isTrue();
        }
        for (String url : new String[] {"file:///test", "http://user:pass@feed.example.org/", "http://127.0.0.1/feed",
            "http://[::1]/feed", "ftp://feed.example.org/"}) {
            assertThrows(FeedProblem.class, () -> BoundedHttp.checkedUri(url));
        }
    }

    private static void reply(HttpExchange exchange, int status, String mediaType, byte[] body) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", mediaType);
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
