package local.feedwatch;

import org.junit.jupiter.api.Test;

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
    void resumesAfterCursorAndWraps() {
        var urls = IntStream.rangeClosed(1, 120).mapToObj("photo-%03d"::formatted).toList();
        var first = PhotoStage.batch(urls, null);
        assertThat(first).hasSize(100).endsWith("photo-100");
        var second = PhotoStage.batch(urls, first.getLast());
        assertThat(second).hasSize(100).startsWith("photo-101").contains("photo-120", "photo-001");
        assertThat(PhotoStage.batch(List.of("a", "c"), "b")).containsExactly("c", "a");
    }
}
