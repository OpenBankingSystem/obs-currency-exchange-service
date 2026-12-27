package ua.obs.exchange.infrastructure.clients;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** Approvals without a cryptographic signature are possible only in dev and test. */
@Component
class TestSigningPolicy {
    private final boolean enabled;
    TestSigningPolicy(@Value("${exchange.test-signing.enabled:false}") boolean enabled, Environment environment) {
        if (enabled && (!environment.acceptsProfiles(Profiles.of("dev", "test")) || environment.acceptsProfiles(Profiles.of("prod", "production"))))
            throw new IllegalArgumentException("Test signing requires a dev or test environment");
        this.enabled = enabled;
    }
    boolean enabled() { return enabled; }
}
