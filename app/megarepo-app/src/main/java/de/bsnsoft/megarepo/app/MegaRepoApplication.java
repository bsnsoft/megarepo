package de.bsnsoft.megarepo.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "de.bsnsoft.megarepo")
public class MegaRepoApplication {

    private static final String TUNNELING_DISABLED_SCHEMES = "jdk.http.auth.tunneling.disabledSchemes";

    static {
        // The JDK refuses to send a password to a forward proxy for https:// connections unless
        // this is empty. It reads the property once, when the first HTTP client is built, and
        // that is before the proxy settings are known: they can come from the database or be
        // changed in the UI. An operator who has set the property keeps the last word.
        if (System.getProperty(TUNNELING_DISABLED_SCHEMES) == null) {
            System.setProperty(TUNNELING_DISABLED_SCHEMES, "");
        }
    }

    public static void main(String[] args) {
        SpringApplication.run(MegaRepoApplication.class, args);
    }
}
