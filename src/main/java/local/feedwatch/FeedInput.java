package local.feedwatch;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
class FeedInput {
    private final String url;
    private final Set<String> feedHosts;
    private final Set<String> photoHosts;
    private final BoundedHttp http;
    private final DemoFeed demoFeed;

    FeedInput(@Value("${FEED_URL:}") String configuredUrl, @Value("${PHOTO_ALLOWED_HOSTS:}") String hosts,
              BoundedHttp http, DemoFeed demoFeed) throws FeedProblem {
        this.url = configuredUrl.strip();
        this.http = http;
        this.demoFeed = demoFeed;
        feedHosts = demo() ? Set.of() : Set.of(BoundedHttp.host(BoundedHttp.checkedUri(url)));
        var names = Arrays.stream(hosts.split(",")).map(String::strip).filter(name -> !name.isEmpty())
            .map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        if (names.stream().anyMatch(name -> !BoundedHttp.isDnsName(name))) {
            throw new IllegalArgumentException("PHOTO_ALLOWED_HOSTS requires comma-separated DNS hostnames.");
        }
        names.addAll(feedHosts);
        photoHosts = Set.copyOf(names);
    }

    boolean demo() { return url.isEmpty(); }
    String sourceUrl() { return demo() ? "demo:fixture" : url; }

    byte[] xml(Source source) throws FeedProblem {
        if (source.demo()) {
            return demoFeed.read(source.scenario());
        }
        try {
            var response = http.fetch(url, feedHosts, Duration.ofSeconds(20), 10 * 1024 * 1024, false);
            if (response.code() != 200) {
                throw new FeedProblem(FeedStatus.HTTP_ERROR, "Источник вернул HTTP " + response.code() + ".");
            }
            return response.bytes();
        } catch (IOException ex) {
            throw new FeedProblem(FeedStatus.NETWORK_ERROR, "Не удалось получить фид. Ошибка сети или истёк таймаут.");
        }
    }

    HttpSample photo(String photoUrl, Duration timeout) throws IOException, FeedProblem {
        return demo() ? demoFeed.photo(photoUrl)
            : http.fetch(photoUrl, photoHosts, timeout, 512, true);
    }
}
