package local.feedwatch;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
class FeedInput {
    private final String configuredUrl;
    private final Set<String> photoHosts;
    private final BoundedHttp http;
    private final DemoFeed demoFeed;

    FeedInput(@Value("${FEED_URL:}") String configuredUrl, @Value("${PHOTO_ALLOWED_HOSTS:}") String hosts,
              BoundedHttp http, DemoFeed demoFeed) throws FeedProblem {
        this.configuredUrl = configuredUrl.strip();
        if (!this.configuredUrl.isEmpty()) {
            BoundedHttp.checkedUri(this.configuredUrl);
        }
        this.http = http;
        this.demoFeed = demoFeed;
        photoHosts = Arrays.stream(hosts.split(",")).map(String::strip).filter(name -> !name.isEmpty())
            .map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        if (photoHosts.stream().anyMatch(name -> !BoundedHttp.isDnsName(name))) {
            throw new IllegalArgumentException("PHOTO_ALLOWED_HOSTS requires comma-separated DNS hostnames.");
        }
    }

    String configuredUrl() { return configuredUrl; }

    byte[] xml(Source source, String demoScenario) throws FeedProblem {
        if (source.demo()) {
            return demoFeed.read(demoScenario);
        }
        try {
            var host = BoundedHttp.host(BoundedHttp.checkedUri(source.url()));
            var response = http.fetch(source.url(), Set.of(host), Duration.ofSeconds(20), 10 * 1024 * 1024, false);
            if (response.code() != 200) {
                throw new FeedProblem(FeedStatus.HTTP_ERROR, "Источник вернул HTTP " + response.code() + ".");
            }
            return response.bytes();
        } catch (IOException ex) {
            throw new FeedProblem(FeedStatus.NETWORK_ERROR, "Не удалось получить фид. Ошибка сети или истёк таймаут.");
        }
    }

    PhotoFetcher photos(Source source) throws FeedProblem {
        if (source.demo()) {
            return (url, timeout) -> demoFeed.photo(url);
        }
        if (source.publicPhotoHosts()) {
            return http::fetchPublicPhoto;
        }
        var allowed = new HashSet<>(photoHosts);
        allowed.add(BoundedHttp.host(BoundedHttp.checkedUri(source.url())));
        return (url, timeout) -> http.fetch(url, allowed, timeout, 512, true);
    }

    @FunctionalInterface
    interface PhotoFetcher {
        HttpSample get(String url, Duration timeout) throws IOException, FeedProblem;
    }
}
