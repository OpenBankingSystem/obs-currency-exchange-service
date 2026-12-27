package ua.obs.exchange.infrastructure.clients;

import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Either the whole connector is configured or none of it. */
@ConfigurationProperties("exchange.bank")
public record BankProperties(String address, String certificate, String privateKey, String ca, @DefaultValue("10000") long deadlineMs) {
    public BankProperties {
        long present = Stream.of(address, certificate, privateKey, ca).filter(value -> value != null && !value.isBlank()).count();
        if (present != 0 && present != 4) throw new IllegalArgumentException("Configure the exchange.bank address and all TLS files together");
        if (deadlineMs < 100 || deadlineMs > 60_000) throw new IllegalArgumentException("exchange.bank.deadline-ms must be 100..60000");
    }
    boolean configured() { return address != null && !address.isBlank(); }
}
