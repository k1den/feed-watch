package local.feedwatch;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class PhotoStageTest {
    @Test
    void deduplicatesAcrossOffersAndKeepsBothIds() {
        var a = new Offer("001", "", "", List.of("shared", "private"));
        var b = new Offer("002", "", "", List.of("shared"));
        var groups = PhotoStage.groups(Map.of(a.id(), a, b.id(), b));
        assertThat(groups.keySet()).containsExactly("private", "shared");
        assertThat(groups.get("shared")).containsExactlyInAnyOrder("001", "002");
    }

    @Test
    void processesEveryUniqueLinkInAn881PhotoFeed() throws InterruptedException {
        var urls = IntStream.rangeClosed(1, 881).mapToObj("photo-%03d"::formatted).toList();
        var a = new Offer("001", "", "", urls);
        var b = new Offer("002", "", "", List.of(urls.getFirst()));
        var stored = new LinkedHashSet<String>();
        var history = new History(null, null) {
            @Override void photo(long run, ImageCheck result) {
                assertThat(stored.add(result.url())).isTrue();
            }
        };
        var photos = new PhotoStage(new ImageProbe(), history);
        try {
            var outcome = photos.run(1, Map.of(a.id(), a, b.id(), b),
                (url, timeout) -> new HttpSample(404, "text/plain", new byte[0]));
            assertThat(outcome).isEqualTo(PhotoStatus.COMPLETE);
            assertThat(stored).containsExactlyInAnyOrderElementsOf(urls);
        } finally {
            photos.stop();
        }
    }
}
