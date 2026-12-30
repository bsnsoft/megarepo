package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.core.format.RefusedUpload;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.IOException;

/**
 * The 401 for build tools. The challenge makes Maven, pip and others send the login they are
 * configured with. The body tells apart the two reasons for a 401, which look the same to a client:
 * its login is wrong, or it has not sent any. A token can also be that of a guest: Docker gets one
 * where guests may pull, and then tries to push with it.
 */
public class LoginRequiredEntryPoint implements AuthenticationEntryPoint {

    static final String WRONG_LOGIN =
            "The user name or password is wrong, or the account is locked";
    static final String WRONG_TOKEN =
            "The token is no longer valid, or it is that of a guest, who may only download: log in again";
    static final String NO_LOGIN = "This needs a login, and the request contains none";

    @Override
    public void commence(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
            throws IOException {
        String reason = reason(request);
        // Without a login this is a question. NuGet always waits for it and sends the package again then,
        // so there is no point in receiving all of it now.
        if (!reason.equals(NO_LOGIN)) {
            RefusedUpload.drain(request, response);
        }
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"MegaRepo\"");
        ClientRefusal.write(request, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", reason);
    }

    private static String reason(HttpServletRequest request) {
        String login = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (login == null && request.getHeader(JwtAuthenticationFilter.NUGET_API_KEY_HEADER) == null) {
            return NO_LOGIN;
        }
        return login != null && login.regionMatches(true, 0, "Basic ", 0, 6) ? WRONG_LOGIN : WRONG_TOKEN;
    }
}
