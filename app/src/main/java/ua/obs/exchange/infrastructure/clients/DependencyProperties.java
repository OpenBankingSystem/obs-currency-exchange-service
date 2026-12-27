package ua.obs.exchange.infrastructure.clients;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("exchange.dependencies")
public record DependencyProperties(String auth, String access, String account, String reference, String esign, String certificate, String privateKey, String ca,
        String evidenceCertificate, String evidencePrivateKey, @DefaultValue("3000") long deadlineMs) {
    public DependencyProperties {
        for (var value : new String[] {auth, access, account, reference, esign, certificate, privateKey, ca, evidenceCertificate, evidencePrivateKey})
            if (value == null || value.isBlank()) throw new IllegalArgumentException("Every exchange.dependencies address and TLS file is required");
        if (deadlineMs < 100 || deadlineMs > 30_000) throw new IllegalArgumentException("exchange.dependencies.deadline-ms must be 100..30000");
    }
}
