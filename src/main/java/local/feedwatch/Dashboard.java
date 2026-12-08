package local.feedwatch;

import java.net.URI;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
class Dashboard {
    private static final Set<String> SCENARIOS = Set.of("first", "update", "failure");
    private static final Set<String> LOCAL_HOSTS = Set.of("127.0.0.1", "localhost", "::1", "[::1]");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss xxx");
    private final String formToken = UUID.randomUUID().toString();
    private final CheckService checks;
    private final Report report;

    Dashboard(CheckService checks, Report report) {
        this.checks = checks;
        this.report = report;
    }

    @GetMapping("/")
    String page(@RequestParam(required = false) ChangeType type, HttpServletRequest request, Model model) {
        local(request);
        var data = report.read(checks.sourceId());
        List<Change> changes = type == null ? data.changes()
            : data.changes().stream().filter(change -> change.type() == type).toList();
        model.addAttribute("data", data);
        model.addAttribute("changes", changes);
        model.addAttribute("filter", type);
        model.addAttribute("types", ChangeType.values());
        model.addAttribute("view", this);
        model.addAttribute("formToken", formToken);
        return "dashboard";
    }

    @PostMapping("/checks")
    String check(@RequestParam String token, @RequestParam(required = false) String scenario,
                 @RequestParam(required = false) String feedUrl,
                 @RequestParam(defaultValue = "false") boolean useDemo,
                 HttpServletRequest request, RedirectAttributes redirect) {
        authorize(request, token);
        if (scenario != null && !SCENARIOS.contains(scenario)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String target = feedUrl == null || feedUrl.isBlank() ? null : feedUrl.strip();
        if (useDemo) {
            target = "";
        } else if (target != null) {
            try {
                BoundedHttp.checkedUri(target);
            } catch (FeedProblem ex) {
                redirect.addFlashAttribute("feedback", ex.getMessage());
                return "redirect:/";
            }
        }
        if (!checks.start(target, scenario)) {
            redirect.addFlashAttribute("feedback", "Проверка уже выполняется. Дождитесь её завершения.");
        }
        return "redirect:/";
    }

    @PostMapping("/photos/domains")
    String photoDomains(@RequestParam String token, @RequestParam long sourceId, @RequestParam boolean enabled,
                        HttpServletRequest request, RedirectAttributes redirect) {
        authorize(request, token);
        if (checks.setPublicPhotoHosts(sourceId, enabled)) {
            redirect.addFlashAttribute("photoFeedback", "Настройка доменов применяется со следующей проверки.");
        } else {
            redirect.addFlashAttribute("photoFeedback", "Дождитесь окончания проверки и обновите страницу фида.");
        }
        return "redirect:/#photos";
    }

    private void authorize(HttpServletRequest request, String token) {
        local(request);
        if (!formToken.equals(token)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private static void local(HttpServletRequest request) {
        if (!LOCAL_HOSTS.contains(request.getServerName())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    public String date(OffsetDateTime date) {
        return date == null ? "—" : DATE.format(date);
    }

    public String link(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getHost() != null && uri.getRawUserInfo() == null
                && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return uri.toASCIIString();
            }
        } catch (IllegalArgumentException ignored) {
            // Отобразить неподдерживаемый URL обычным текстом.
        }
        return null;
    }

    public String photoStatus(String status) {
        return switch (status) {
            case "RUNNING" -> "Идёт проверка фотографий";
            case "COMPLETE" -> "Проверка завершена";
            case "COMPLETE_WITH_SKIPS" -> "Проверка завершена с пропусками";
            case "INTERRUPTED" -> "Проверка прервана";
            case "FAILED" -> "Ошибка проверки фото";
            case "PARTIAL" -> "Проверка завершена частично";
            default -> "Не запускалась";
        };
    }

    public String imageStatus(PhotoResult result) {
        return switch (result) {
            case AVAILABLE -> "Доступно";
            case HTTP_ERROR -> "Недоступно";
            case TIMEOUT -> "Таймаут";
            case NETWORK_ERROR -> "Ошибка сети";
            case UNEXPECTED -> "Неожиданный ответ";
            case FORMAT_UNCHECKED -> "Формат не проверен";
            case NOT_CHECKED -> "Не проверено";
        };
    }

    public String feedStatus(Run run) {
        return switch (run.status()) {
            case RUNNING -> "Проверяется";
            case OK -> "Фид проверен";
            case EMPTY -> "Пустая выгрузка";
            case INVALID_XML -> "Ошибка XML";
            case HTTP_ERROR -> "Ошибка HTTP";
            case NETWORK_ERROR -> "Ошибка сети";
            case LIMIT -> "Превышен лимит";
            case BLOCKED -> "Адрес отклонён";
            case INTERRUPTED -> "Прервано";
            case INTERNAL_ERROR -> "Внутренняя ошибка";
        };
    }
}
