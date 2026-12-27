package de.bsnsoft.megarepo.app;

import de.bsnsoft.megarepo.core.network.AddressPolicy;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.Set;

/**
 * For tests whose upstreams run on this machine, where MegaRepo never connects to otherwise. To
 * be imported; without an annotation of its own, no other test gets it by component scan.
 */
public class LocalUpstreams {

    @Bean
    @Primary
    OutboundNetwork networkWithLocalUpstreams() {
        var network = new OutboundNetwork() {
            @Override
            public synchronized void useAddresses(AddressPolicy addresses, Set<String> approvedProxies) {
                super.useAddresses(AddressPolicy.unrestricted(), approvedProxies);
            }
        };
        network.useAddresses(AddressPolicy.unrestricted(), Set.of());
        return network;
    }
}
