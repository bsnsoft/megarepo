package de.bsnsoft.megarepo.security.auth;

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
 * its login is wrong, or it has not sent any.
 */
public class LoginRequiredEntryPoint implements AuthenticationEntryPoint {

    static final String WRONG_LOGIN =
            "The user name or password is wrong, the token is no longer valid, or the account is locked";
    static final String NO_LOGIN = "This needs a login, and the request contains none";

    @Override
    public void commence(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
            throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"MegaRepo\"");
        ClientRefusal.write(request, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                hasLogin(request) ? WRONG_LOGIN : NO_LOGIN);
    }

    private static boolean hasLogin(HttpServletRequest request) {
        return request.getHeader(HttpHeaders.AUTHORIZATION) != null
                || request.getHeader(JwtAuthenticationFilter.NUGET_API_KEY_HEADER) != null;
    }
}
