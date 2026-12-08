package local.feedwatch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class FeedWatch {
    public static void main(String[] args) {
        SpringApplication.run(FeedWatch.class, args);
    }
}
