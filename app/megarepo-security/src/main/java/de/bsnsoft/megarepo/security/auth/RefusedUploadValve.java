package de.bsnsoft.megarepo.security.auth;

import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.ActionCode;

import java.io.IOException;

/**
 * Hangs up on a client that is still sending when {@link ClientRefusal#drain} has given up. After an
 * answer, Tomcat reads up to 2 MB more of the request, for as long as the client takes for that, and an
 * application has no other way to stop it.
 */
public final class RefusedUploadValve extends ValveBase {

    public RefusedUploadValve() {
        super(true);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        getNext().invoke(request, response);
        if (request.getAttribute(ClientRefusal.STILL_SENDING) != null) {
            request.getCoyoteRequest().action(ActionCode.DISABLE_SWALLOW_INPUT, null);
        }
    }
}
