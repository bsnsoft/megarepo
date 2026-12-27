package de.bsnsoft.megarepo.rest.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.security.SecretAttributes;
import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import de.bsnsoft.megarepo.repository.AuditService;
import de.bsnsoft.megarepo.rest.dto.audit.AuditLogXO;
import de.bsnsoft.megarepo.rest.dto.common.PageResponse;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    private static final int PAGE_SIZE = 50;
    private static final int EXPORT_MAX_ROWS = 10_000;
    private static final Sort NEWEST_FIRST =
            Sort.by(Sort.Order.desc("timestamp"), Sort.Order.desc("id"));

    /**
     * The place in front of what begins a formula, where a cell can begin: at the start, and after a
     * semicolon, which separates cells in countries with a decimal comma whether it is quoted or not.
     */
    private static final Pattern FORMULA = Pattern.compile("(?<=^|;)(?=[=+\\-@\\t\\r])");

    private static final Pattern NEEDS_QUOTES = Pattern.compile("[,;\"\\r\\n]");

    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public AuditController(AuditService auditService, ObjectMapper objectMapper) {
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    public ResponseEntity<PageResponse<AuditLogXO>> list(
            @RequestParam(required = false) String repository,
            @RequestParam(required = false) String user,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String path,
            @RequestParam(required = false) String continuationToken) {

        int pageNumber = decodePage(continuationToken);
        Page<AuditLogEntity> pageResult = auditService.find(
                new AuditService.Filter(repository, user, action, path, from, to),
                PageRequest.of(pageNumber, PAGE_SIZE, NEWEST_FIRST));

        var items = pageResult.getContent().stream()
                .map(AuditController::toXO)
                .toList();

        String nextToken = pageResult.hasNext() ? encodePage(pageNumber + 1) : null;
        return ResponseEntity.ok(new PageResponse<>(items, nextToken, pageResult.getTotalElements()));
    }

    @GetMapping("/export")
    public void export(
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(required = false) String repository,
            @RequestParam(required = false) String user,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String path,
            HttpServletResponse response)
            throws IOException {

        Page<AuditLogEntity> pageResult = auditService.find(
                new AuditService.Filter(repository, user, action, path, from, to),
                PageRequest.of(0, EXPORT_MAX_ROWS, NEWEST_FIRST));
        List<AuditLogXO> items = pageResult.getContent().stream()
                .map(AuditController::toXO)
                .toList();

        if ("json".equalsIgnoreCase(format)) {
            response.setContentType("application/json");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-log.json\"");
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(response.getOutputStream(), items);
        } else {
            response.setContentType("text/csv");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-log.csv\"");
            writeCsv(response.getWriter(), items);
        }
    }

    private void writeCsv(PrintWriter writer, List<AuditLogXO> items) {
        writer.println("id,timestamp,userId,action,repository,path,sourceUrl,size,ipAddress,format,durationMs");
        for (AuditLogXO item : items) {
            writer.printf(
                    "%d,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s%n",
                    item.id(),
                    item.timestamp(),
                    escapeCsv(item.userId()),
                    escapeCsv(item.action()),
                    escapeCsv(item.repository()),
                    escapeCsv(item.path()),
                    escapeCsv(item.sourceUrl()),
                    item.size() != null ? item.size() : "",
                    escapeCsv(item.ipAddress()),
                    escapeCsv(item.format()),
                    item.durationMs() != null ? item.durationMs() : "");
        }
        writer.flush();
    }

    /**
     * Spreadsheets calculate cells that begin like a formula, also those of a file somebody else has
     * filled: account, path and address are what a client has sent. A single quote in front makes them
     * text, as <a href="https://owasp.org/www-community/attacks/CSV_Injection">OWASP</a> recommends.
     */
    private static String escapeCsv(String value) {
        if (value == null) {
            return "";
        }
        String text = FORMULA.matcher(value).replaceAll("'");
        return !text.equals(value) || NEEDS_QUOTES.matcher(text).find()
                ? "\"" + text.replace("\"", "\"\"") + "\""
                : text;
    }

    private static AuditLogXO toXO(AuditLogEntity entity) {
        return new AuditLogXO(
                entity.getId(),
                entity.getTimestamp(),
                entity.getUserId(),
                entity.getAction(),
                entity.getRepository(),
                entity.getPath(),
                SecretAttributes.withoutUserInfo(entity.getSourceUrl()),
                entity.getSize(),
                entity.getIpAddress(),
                entity.getFormat(),
                entity.getDurationMs());
    }

    private int decodePage(String continuationToken) {
        if (continuationToken == null || continuationToken.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(new String(Base64.getDecoder().decode(continuationToken)));
        } catch (Exception e) {
            return 0;
        }
    }

    private String encodePage(int page) {
        return Base64.getEncoder().encodeToString(String.valueOf(page).getBytes());
    }
}
