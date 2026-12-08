package local.feedwatch;

import java.time.OffsetDateTime;

enum PhotoResult {
    AVAILABLE, HTTP_ERROR, TIMEOUT, NETWORK_ERROR, UNEXPECTED, FORMAT_UNCHECKED, NOT_CHECKED
}

enum PhotoStatus { COMPLETE, COMPLETE_WITH_SKIPS, INTERRUPTED, FAILED }

record PhotoCounts(int checked, int skipped) {}

record ImageCheck(String url, PhotoResult result, Integer code, OffsetDateTime checkedAt, String detail) {}
