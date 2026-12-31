package ua.obs.exchange.application;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalTime;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Bank-specific settings of the product. */
@ConfigurationProperties("exchange.orders")
public record ExchangeProperties(@DefaultValue("16:00") LocalTime cutOff, @DefaultValue("0.05") BigDecimal rateDeviationWarning,
        @DefaultValue("PT23H") Duration signingTime, @DefaultValue("PT2M") Duration dispatchLease,
        @DefaultValue("PT5S") Duration dispatchRetry, @DefaultValue("8") int dispatchAttempts,
        @DefaultValue("PT15M") Duration reconcileDelay) {
    public ExchangeProperties {
        if (rateDeviationWarning.signum() <= 0 || outside(signingTime, Duration.ofMinutes(1), Duration.ofMinutes(23 * 60 + 55))
                || outside(dispatchLease, Duration.ofSeconds(1), Duration.ofHours(1)) || outside(dispatchRetry, Duration.ofMillis(1), Duration.ofHours(1))
                || dispatchAttempts < 1 || dispatchAttempts > 100
                || outside(reconcileDelay, Duration.ofSeconds(10), Duration.ofHours(24))) throw new IllegalArgumentException("Invalid exchange.orders settings");
    }
    private static boolean outside(Duration value, Duration low, Duration high) { return value.compareTo(low) < 0 || value.compareTo(high) > 0; }
}
