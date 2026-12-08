package local.feedwatch;

import java.time.OffsetDateTime;

enum PhotoResult {
    AVAILABLE, HTTP_ERROR, TIMEOUT, NETWORK_ERROR, UNEXPECTED, FORMAT_UNCHECKED, NOT_CHECKED
}

record ImageCheck(String url, PhotoResult result, Integer code, OffsetDateTime checkedAt, String detail) {}
