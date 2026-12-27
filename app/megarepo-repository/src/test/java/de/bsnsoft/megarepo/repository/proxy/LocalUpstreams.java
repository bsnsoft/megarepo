package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.network.AddressPolicy;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;

import java.util.Set;

/** For tests whose upstreams run on this machine, where MegaRepo does not connect to otherwise. */
public final class LocalUpstreams {

    private LocalUpstreams() {}

    public static OutboundNetwork allowed() {
        var network = new OutboundNetwork();
        network.useAddresses(AddressPolicy.unrestricted(), Set.of());
        return network;
    }
}
