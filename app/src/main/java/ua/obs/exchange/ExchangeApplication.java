package ua.obs.exchange;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import ua.obs.tls.HybridTls;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class ExchangeApplication {
    public static void main(String[] args) {
        HybridTls.require();
        SpringApplication.run(ExchangeApplication.class, args);
    }

    @Bean Clock clock() { return Clock.systemUTC(); }
}
