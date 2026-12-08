package local.feedwatch;

import jakarta.annotation.PreDestroy;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

record HttpSample(int code, String contentType, byte[] bytes) {}

@Component
class BoundedHttp implements AutoCloseable {
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(
        1, Thread.ofPlatform().daemon().name("http-deadline").factory());
    private final ThreadPoolExecutor dnsPool = new ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS,
        new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("feed-dns-", 0).factory());
    private final CloseableHttpClient client;

    BoundedHttp() {
        this(null);
    }

    BoundedHttp(DnsResolver resolver) {
        if (resolver == null) {
            resolver = new DnsResolver() {
                @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                    return publicAddresses(host);
                }
                @Override public String resolveCanonicalHostname(String host) {
                    return host;
                }
            };
        }
        deadlines.setRemoveOnCancelPolicy(true);
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
            .setDnsResolver(resolver)
            .setMaxConnTotal(4)
            .setMaxConnPerRoute(4)
            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(5)).build())
            .build();
        client = HttpClients.custom()
            .setConnectionManager(connections)
            .setDefaultRequestConfig(RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofSeconds(2))
                .setResponseTimeout(Timeout.ofSeconds(8))
                .setHardCancellationEnabled(true).build())
            .setUserAgent("FeedWatch/1.0")
            .disableRedirectHandling().disableAutomaticRetries().disableCookieManagement()
            .disableContentCompression()
            .setConnectionReuseStrategy((request, response, context) -> false)
            .build();
    }

    HttpSample fetch(String url, Set<String> allowedHosts, Duration timeout, int limit, boolean prefix)
            throws IOException, FeedProblem {
        return fetch(url, allowedHosts::contains, timeout, limit, prefix);
    }

    HttpSample fetchPublicPhoto(String url, Duration timeout) throws IOException, FeedProblem {
        return fetch(url, host -> true, timeout, 512, true);
    }

    private HttpSample fetch(String url, Predicate<String> allowedHost, Duration timeout, int limit, boolean prefix)
            throws IOException, FeedProblem {
        URI uri = checkedUri(url);
        if (!allowedHost.test(host(uri))) {
            throw new FeedProblem(FeedStatus.BLOCKED, "Домен отсутствует в списке разрешённых.");
        }

        var get = new HttpGet(uri);
        get.setHeader("Accept-Encoding", "identity");
        if (prefix) {
            get.setHeader("Range", "bytes=0-" + (limit - 1));
        }
        var expired = new java.util.concurrent.atomic.AtomicBoolean();
        var cancel = deadlines.schedule(() -> {
            expired.set(true);
            get.cancel();
        }, timeout.toNanos(), TimeUnit.NANOSECONDS);
        Integer code = null;
        try {
            var response = CloseableHttpResponse.adapt(client.executeOpen(null, get, null));
            try {
                code = response.getCode();
                var contentType = response.getFirstHeader("Content-Type");
                String type = contentType == null ? "" : contentType.getValue();
                var body = response.getEntity();
                byte[] bytes = new byte[0];
                if ((code == 200 || prefix && code == 206) && body != null) {
                    if (!prefix && body.getContentLength() > limit) {
                        throw tooLarge();
                    }
                    bytes = body.getContent().readNBytes(prefix ? limit : limit + 1);
                    if (!prefix && bytes.length > limit) {
                        throw tooLarge();
                    }
                }
                return new HttpSample(code, type, bytes);
            } finally {
                // Release the socket without draining an image or an error response.
                response.close(CloseMode.IMMEDIATE);
            }
        } catch (IOException ex) {
            for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
                if (cause instanceof BlockedAddress) {
                    throw new FeedProblem(FeedStatus.BLOCKED, "Домен разрешается в запрещённый IP-адрес.");
                }
            }
            IOException reason = expired.get() && !(ex instanceof InterruptedIOException)
                ? new SocketTimeoutException("Request deadline exceeded") : ex;
            throw code == null ? reason : new HttpBodyFailure(code, reason);
        } finally {
            cancel.cancel(false);
        }
    }

    static URI checkedUri(String url) throws FeedProblem {
        if (url.length() > 8192) {
            throw new FeedProblem(FeedStatus.BLOCKED, "URL длиннее 8192 символов.");
        }
        try {
            var uri = URI.create(url);
            String scheme = uri.getScheme();
            if (("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                && uri.getPort() != 0 && uri.getPort() <= 65535 && isDnsName(uri.getHost())) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // The input is displayed as data only.
        }
        throw new FeedProblem(FeedStatus.BLOCKED, "Разрешены HTTP/HTTPS-адреса доменов без логина, пароля и фрагмента.");
    }

    static boolean isDnsName(String host) {
        return host != null && host.contains(".") && !host.endsWith(".") && host.matches("[A-Za-z0-9.-]+")
            && host.substring(host.lastIndexOf('.') + 1).matches("[A-Za-z][A-Za-z0-9-]*");
    }

    static String host(URI uri) {
        return uri.getHost().toLowerCase(Locale.ROOT);
    }

    private InetAddress[] publicAddresses(String host) throws UnknownHostException {
        try {
            var lookup = dnsPool.submit(() -> InetAddress.getAllByName(host));
            try {
                var addresses = lookup.get(2, TimeUnit.SECONDS);
                if (addresses.length == 0 || Arrays.stream(addresses).anyMatch(address -> !AllowedAddresses.isPublic(address))) {
                    throw new BlockedAddress();
                }
                return addresses;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new UnknownHostException("DNS lookup interrupted");
            } catch (TimeoutException | ExecutionException ex) {
                throw new UnknownHostException("DNS lookup failed or timed out");
            } finally {
                lookup.cancel(true);
            }
        } catch (RejectedExecutionException ex) {
            throw new UnknownHostException("DNS lookup capacity exhausted");
        }
    }

    private static FeedProblem tooLarge() {
        return new FeedProblem(FeedStatus.LIMIT, "Размер XML превышает 10 МБ.");
    }

    @Override @PreDestroy
    public void close() throws IOException {
        deadlines.shutdownNow();
        dnsPool.shutdownNow();
        client.close();
    }

    static class HttpBodyFailure extends IOException {
        final int code;

        HttpBodyFailure(int code, IOException cause) {
            super(cause);
            this.code = code;
        }
    }

    private static class BlockedAddress extends UnknownHostException {}
}
