package de.bsnsoft.megarepo.repository.proxy;

import java.io.IOException;

/** Sends requests to servers outside of MegaRepo. See {@link UpstreamHttpClient}. */
@FunctionalInterface
public interface UpstreamHttp {

    /**
     * Sends the request and follows redirects.
     *
     * @throws de.bsnsoft.megarepo.core.network.AddressNotAllowedException if this leads to an
     *     address MegaRepo does not connect to
     * @throws java.net.http.HttpTimeoutException if the answer does not start in time
     */
    UpstreamResponse send(UpstreamRequest request) throws IOException;
}
