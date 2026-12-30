package de.bsnsoft.megarepo.app.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.web.ErrorProperties;
import org.springframework.boot.webmvc.autoconfigure.error.BasicErrorController;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorViewResolver;
import org.springframework.boot.webmvc.error.ErrorAttributes;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

/**
 * The error page of Spring Boot, except that it always calls its JSON {@code application/json}.
 *
 * <p>Maven accepts {@code application/problem+json} besides everything else (3.10.3 and 4.0.0-rc-7
 * do, recorded), and Spring took that as the type to answer with. A 404 of that type is no 404 to
 * Maven: it takes it for a failed transfer instead of a file that is not there. Before it deploys
 * an artifact it asks for its {@code maven-metadata.xml}, which the first version of an artifact
 * does not have yet, so {@code mvn deploy} failed with it.
 */
public class ErrorPage extends BasicErrorController {

    public ErrorPage(ErrorAttributes attributes, ErrorProperties properties, List<ErrorViewResolver> views) {
        super(attributes, properties, views);
    }

    @Override
    public ResponseEntity<Map<String, Object>> error(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> answer = super.error(request);
        return ResponseEntity.status(answer.getStatusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .body(answer.getBody());
    }
}
