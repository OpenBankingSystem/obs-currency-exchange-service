package ua.obs.exchange.interfaces.scheduling;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** The default scheduler for virtual threads runs every fixed-delay job on one thread, so one slow neighbour would stop all of them. */
@Configuration(proxyBeanMethods = false)
class SchedulingConfiguration {
    @Bean ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        // One thread for each job of this service, including the audit relay.
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("exchange-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(20);
        return scheduler;
    }
}
