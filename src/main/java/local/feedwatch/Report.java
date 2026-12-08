package local.feedwatch;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

record ImageIssue(ImageCheck check, List<String> ids) {}
record PhotoReport(String status, int checked, int total, int missing, List<String> missingIds,
                   List<ImageIssue> issues) {}
record ReportData(Source source, List<Run> runs, Snapshot snapshot, List<Change> changes, PhotoReport photos) {
    public Run latest() { return runs.isEmpty() ? null : runs.getFirst(); }
    public boolean busy() { return latest() != null && latest().finished() == null; }
    public long count(ChangeType type) {
        return changes.stream().filter(change -> change.type() == type).count();
    }
}

@Service
class Report {
    private final History history;

    Report(History history) {
        this.history = history;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    ReportData read(long sourceId) {
        var source = history.source(sourceId);
        var snapshot = history.snapshot(source.latest());
        var runs = history.runs(sourceId);
        var current = runs.stream().filter(run -> run.snapshotId() != null && run.snapshotId().equals(source.latest()))
            .findFirst().orElse(null);
        return new ReportData(source, runs, snapshot, SnapshotDiff.between(history.snapshot(source.baseline()), snapshot),
            snapshot == null ? null : photos(snapshot, current));
    }

    private PhotoReport photos(Snapshot snapshot, Run current) {
        var groups = PhotoStage.groups(snapshot.offers());
        var missing = snapshot.offers().values().stream().filter(offer -> offer.photos().isEmpty()).map(Offer::id).toList();
        var checks = current == null ? List.<ImageCheck>of() : history.photos(current.id());
        int checked = (int) checks.stream().filter(item -> item.result() != PhotoResult.NOT_CHECKED).count();
        var issues = checks.stream().filter(item -> item.result() != PhotoResult.AVAILABLE).limit(15)
            .map(item -> new ImageIssue(item, groups.get(item.url()))).toList();
        return new PhotoReport(current == null ? "NOT_STARTED" : current.photoStatus(), checked, groups.size(),
            missing.size(), missing.stream().limit(15).toList(), issues);
    }
}
