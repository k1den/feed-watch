package local.feedwatch;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SnapshotDiffTest {
    @Test
    void handlesAddedMissingUrlAndPhotoMembership() {
        var before = snapshot(offer("002"), offer("001", "gone", "kept"));
        var after = snapshot(offer("001", "kept", "new"), offer("004"));
        assertThat(SnapshotDiff.between(null, before)).isEmpty();
        var changes = SnapshotDiff.between(before, after);
        assertThat(changes).extracting(Change::type).containsExactly(ChangeType.PHOTOS, ChangeType.ADDED, ChangeType.MISSING);
        assertThat(changes.getFirst().added()).containsExactly("new");
        assertThat(changes.getFirst().removed()).containsExactly("gone");
        assertThat(changes.getLast().offer().url()).endsWith("/002");
    }

    @Test
    void ignoresOfferOrderButReportsPhotoOrder() {
        var a = offer("001", "first", "second");
        var b = offer("002");
        assertThat(SnapshotDiff.between(snapshot(a, b), snapshot(b, a))).isEmpty();
        assertThat(SnapshotDiff.between(snapshot(a, b), snapshot(b, offer("001", "second", "first"))))
            .singleElement().satisfies(change -> {
                assertThat(change.reordered()).isTrue();
                assertThat(change.added()).isEmpty();
                assertThat(change.removed()).isEmpty();
            });
    }

    private static Snapshot snapshot(Offer... offers) {
        var rows = new LinkedHashMap<String, Offer>();
        for (var offer : offers) {
            rows.put(offer.id(), offer);
        }
        return new Snapshot(1, OffsetDateTime.now(), rows);
    }

    private static Offer offer(String id, String... photos) {
        return new Offer(id, "", "https://listings.example.org/" + id, List.of(photos));
    }
}
