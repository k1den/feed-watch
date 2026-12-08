package local.feedwatch;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

record Offer(String id, String title, String url, List<String> photos) {}
record Source(long id, String url, boolean demo, String scenario, Long latest, Long baseline,
              boolean publicPhotoHosts) {}
record Snapshot(long id, OffsetDateTime capturedAt, Map<String, Offer> offers) {}

enum FeedStatus { RUNNING, OK, EMPTY, INVALID_XML, HTTP_ERROR, NETWORK_ERROR, LIMIT, BLOCKED, INTERRUPTED, INTERNAL_ERROR }

record Run(long id, OffsetDateTime started, OffsetDateTime finished, FeedStatus status,
           String reason, Long snapshotId, Long baselineId, String photoStatus) {}

final class FeedProblem extends Exception {
    final FeedStatus status;

    FeedProblem(FeedStatus status, String message) {
        super(message);
        this.status = status;
    }
}
