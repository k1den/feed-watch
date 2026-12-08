package local.feedwatch;

import java.util.ArrayList;
import java.util.List;

enum ChangeType {
    ADDED("Добавлено"), MISSING("Пропало из фида"), PHOTOS("Изменились фотографии");

    final String label;
    ChangeType(String label) { this.label = label; }
    public String label() { return label; }
}

record Change(ChangeType type, Offer offer, List<String> added, List<String> removed, boolean reordered) {}

final class SnapshotDiff {
    private SnapshotDiff() {}

    static List<Change> between(Snapshot before, Snapshot after) {
        if (before == null || after == null) {
            return List.of();
        }
        var changes = new ArrayList<Change>();
        for (var now : after.offers().values()) {
            var old = before.offers().get(now.id());
            if (old == null) {
                changes.add(new Change(ChangeType.ADDED, now, List.of(), List.of(), false));
            } else if (!old.photos().equals(now.photos())) {
                var oldUrls = new java.util.HashSet<>(old.photos());
                var newUrls = new java.util.HashSet<>(now.photos());
                var added = now.photos().stream().filter(url -> !oldUrls.contains(url)).toList();
                var removed = old.photos().stream().filter(url -> !newUrls.contains(url)).toList();
                changes.add(new Change(ChangeType.PHOTOS, now, added, removed, added.isEmpty() && removed.isEmpty()));
            }
        }
        for (var old : before.offers().values()) {
            if (!after.offers().containsKey(old.id())) {
                changes.add(new Change(ChangeType.MISSING, old, List.of(), List.of(), false));
            }
        }
        return List.copyOf(changes);
    }
}
