package de.bsnsoft.megarepo.repository.proxy;

import java.io.IOException;

/**
 * The upstream was not asked, because it did not answer a moment ago. The message
 * says so in words that can go to the client.
 */
public class UpstreamUnavailableException extends IOException {

    public UpstreamUnavailableException(String message) {
        super(message);
    }
}
