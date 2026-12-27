package de.bsnsoft.megarepo.security.auth.ratelimit;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/** Forgets addresses nobody has logged in from for a long time. */
@Component
public class LoginRateLimitCleanupTask {

    private final KnownLogins knownLogins;

    public LoginRateLimitCleanupTask(KnownLogins knownLogins) {
        this.knownLogins = knownLogins;
    }

    @Scheduled(initialDelay = 1, fixedRate = 24, timeUnit = TimeUnit.HOURS)
    public void cleanup() {
        knownLogins.deleteOld();
    }
}
