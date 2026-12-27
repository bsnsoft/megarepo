package de.bsnsoft.megarepo.core.network;

import java.io.IOException;

/**
 * MegaRepo refuses to connect to an address, see {@link AddressPolicy}.
 *
 * <p>The message names the host as the caller knows it and is fit for a response. The address
 * behind it is only in {@link #address()}, for the log: whoever asks for an artifact does not
 * have to learn how the internal network is numbered.
 */
public class AddressNotAllowedException extends IOException {

    private final String address;
    private final boolean canBeAllowed;

    AddressNotAllowedException(String host, String address, boolean canBeAllowed) {
        super(canBeAllowed
                ? ("'%s' is in a private network. An administrator can allow it under System → HTTP "
                        + "(allowed private networks).").formatted(host)
                : ("'%s' is an address of this machine, its local link or a cloud metadata service. "
                        + "MegaRepo never connects to those.").formatted(host));
        this.address = address;
        this.canBeAllowed = canBeAllowed;
    }

    public String address() {
        return address;
    }

    /** Whether an entry in the list of allowed private networks would change the answer. */
    public boolean canBeAllowed() {
        return canBeAllowed;
    }
}
