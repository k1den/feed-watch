package local.feedwatch;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
class DemoFeed {
    byte[] read(String scenario) throws FeedProblem {
        String file = switch (scenario) {
            case "first" -> "first.xml";
            case "update" -> "update.xml";
            case "failure" -> throw new FeedProblem(FeedStatus.HTTP_ERROR, "Демо-источник вернул HTTP 503.");
            default -> throw new IllegalArgumentException("Unknown demo scenario");
        };
        try (var stream = new ClassPathResource("demo/" + file).getInputStream()) {
            return stream.readAllBytes();
        } catch (IOException ex) {
            throw new IllegalStateException("Demo fixture is missing", ex);
        }
    }
}
