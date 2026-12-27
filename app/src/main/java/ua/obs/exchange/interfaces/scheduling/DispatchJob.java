package ua.obs.exchange.interfaces.scheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.exchange.application.OrderDispatch;

@Component
@ConditionalOnProperty(name = "exchange.dispatch.enabled", havingValue = "true", matchIfMissing = true)
class DispatchJob {
    private static final int ORDERS_PER_RUN = 20;
    private final OrderDispatch dispatch;
    DispatchJob(OrderDispatch dispatch) { this.dispatch = dispatch; }

    @Scheduled(fixedDelayString = "${exchange.dispatch.interval:PT1S}")
    void run() { for (int i = 0; i < ORDERS_PER_RUN && dispatch.dispatchNext(); i++) { } }
}
