package ua.obs.exchange.domain;

public enum OrderState {
    DRAFT, READY, AUTHORIZED, QUEUED, SENDING, IN_BANK, EXECUTED, REJECTED, FAILED, CANCELLED
}
