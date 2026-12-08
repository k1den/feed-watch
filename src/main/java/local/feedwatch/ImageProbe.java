package local.feedwatch;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Locale;

@Component
class ImageProbe {
    ImageCheck test(String url, PhotoFetcher fetcher) {
        try {
            var response = fetcher.get(url);
            int status = response.code();
            if (status != 200 && status != 206) {
                return result(url, PhotoResult.HTTP_ERROR, status, switch (status) {
                    case 403 -> "Доступ запрещён.";
                    case 404 -> "Файл не найден.";
                    case 429 -> "Сервер ограничил частоту запросов.";
                    default -> "Сервер вернул HTTP " + status + ".";
                });
            }
            var body = response.bytes();
            if (startsWith(body, 0, (byte) 0xff, (byte) 0xd8, (byte) 0xff)
                || startsWith(body, 0, (byte) 0x89, (byte) 0x50, (byte) 0x4e, (byte) 0x47,
                    (byte) 0x0d, (byte) 0x0a, (byte) 0x1a, (byte) 0x0a)
                || ascii(body, 0, "GIF87a") || ascii(body, 0, "GIF89a")
                || ascii(body, 0, "RIFF") && ascii(body, 8, "WEBP")) {
                return result(url, PhotoResult.AVAILABLE, status, null);
            }
            String text = new String(body, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "")
                .stripLeading().toLowerCase(Locale.ROOT);
            String type = response.contentType().toLowerCase(Locale.ROOT);
            if (body.length == 0 || type.contains("text/html") || type.contains("application/json") ||
                text.startsWith("<!doctype html") || text.startsWith("<html") || text.startsWith("<head")
                || text.startsWith("<body") || text.startsWith("<script") || text.startsWith("<!--")) {
                return result(url, PhotoResult.UNEXPECTED, status, "Сервер вернул пустой ответ, HTML или JSON.");
            }
            return result(url, PhotoResult.FORMAT_UNCHECKED, status, "Сигнатура JPEG, PNG, GIF или WebP не распознана.");
        } catch (FeedProblem ex) {
            return result(url, PhotoResult.NOT_CHECKED, null, ex.getMessage());
        } catch (BoundedHttp.HttpBodyFailure ex) {
            return ex.getCause() instanceof InterruptedIOException
                ? result(url, PhotoResult.TIMEOUT, ex.code, "Тело ответа не получено вовремя.")
                : result(url, PhotoResult.NETWORK_ERROR, ex.code, "Не удалось прочитать тело ответа.");
        } catch (InterruptedIOException ex) {
            return result(url, PhotoResult.TIMEOUT, null, "Ответ не получен вовремя.");
        } catch (IOException ex) {
            return result(url, PhotoResult.NETWORK_ERROR, null, "Не удалось получить ответ от сервера.");
        }
    }

    private static boolean ascii(byte[] bytes, int offset, String signature) {
        return startsWith(bytes, offset, signature.getBytes(StandardCharsets.US_ASCII));
    }

    private static boolean startsWith(byte[] bytes, int offset, byte... signature) {
        return bytes.length >= offset + signature.length
            && Arrays.equals(bytes, offset, offset + signature.length, signature, 0, signature.length);
    }

    private static ImageCheck result(String url, PhotoResult status, Integer code, String detail) {
        return new ImageCheck(url, status, code, OffsetDateTime.now(), detail);
    }

    @FunctionalInterface
    interface PhotoFetcher {
        HttpSample get(String url) throws IOException, FeedProblem;
    }
}
