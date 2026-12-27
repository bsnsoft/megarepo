package de.bsnsoft.megarepo.security.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.io.IOException;
import java.util.Map;

/**
 * The 401 that sends a Docker client to the token endpoint of a repository.
 *
 * <p>A Docker client asks for {@code /v2/} first and takes its whole authentication
 * from the answer: a 401 with this challenge makes it fetch a token, with its
 * credentials if it has any, and a 200 makes it send no credentials at all, not even
 * for a push.
 *
 * <p>As an entry point it answers for {@link #REGISTRY_ROOT}, the same request
 * addressed to a single repository, where the filter chain turns the client away
 * before the format handler sees it.
 */
public class DockerTokenChallenge implements AuthenticationEntryPoint {

    public static final String BODY =
            "{\"errors\":[{\"code\":\"UNAUTHORIZED\",\"message\":\"authentication required\"}]}";

    private static final String REPOSITORY = "repository";

    public static final RequestMatcher REGISTRY_ROOT =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/repository/{" + REPOSITORY + "}/v2/");

    @Override
    public void commence(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
            throws IOException {
        String repositoryName = REGISTRY_ROOT.matcher(request).getVariables().get(REPOSITORY);
        headers(request, repositoryName).forEach(response::setHeader);
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(BODY);
    }

    /** The response headers, with a token URL that is reachable the way this request came in. */
    public static Map<String, String> headers(HttpServletRequest request, String repositoryName) {
        String scheme = request.getHeader("X-Forwarded-Proto");
        if (scheme == null) {
            scheme = request.getScheme();
        }
        String host = request.getHeader("X-Forwarded-Host");
        if (host == null) {
            host = request.getHeader("Host");
        }
        if (host == null) {
            host = request.getServerName() + ":" + request.getServerPort();
        }
        String realm = scheme + "://" + host + "/repository/" + repositoryName + "/v2/token";
        return Map.of(
                HttpHeaders.WWW_AUTHENTICATE,
                "Bearer realm=\"%s\",service=\"megarepo\",scope=\"repository:%s:pull,push\""
                        .formatted(realm, repositoryName),
                "Docker-Distribution-API-Version",
                "registry/2.0");
    }
}
