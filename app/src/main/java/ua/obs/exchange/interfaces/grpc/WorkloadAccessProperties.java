package ua.obs.exchange.interfaces.grpc;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Exact SPIFFE URI SAN of every bank connector. An empty list denies everyone. */
@ConfigurationProperties("exchange.grpc")
public record WorkloadAccessProperties(Set<String> bankConnectors) {
    public WorkloadAccessProperties { bankConnectors = bankConnectors == null ? Set.of() : Set.copyOf(bankConnectors); }
}
