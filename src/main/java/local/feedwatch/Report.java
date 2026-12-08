package local.feedwatch;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

record ReportData(Source source, List<Run> runs, Snapshot snapshot, List<Change> changes) {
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
        return new ReportData(source, history.runs(sourceId), snapshot,
            SnapshotDiff.between(history.snapshot(source.baseline()), snapshot));
    }
}
