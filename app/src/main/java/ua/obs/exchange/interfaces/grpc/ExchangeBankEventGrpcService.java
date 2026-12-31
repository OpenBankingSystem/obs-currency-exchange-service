package ua.obs.exchange.interfaces.grpc;

import com.google.protobuf.util.Timestamps;
import io.grpc.stub.StreamObserver;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.springframework.grpc.server.service.GrpcService;
import ua.obs.exchange.api.v1.*;
import ua.obs.exchange.application.BankResults;
import ua.obs.exchange.domain.ExchangeProblem;

@GrpcService
public class ExchangeBankEventGrpcService extends ExchangeBankEventServiceGrpc.ExchangeBankEventServiceImplBase {
    private final BankResults results;
    public ExchangeBankEventGrpcService(BankResults results) { this.results = results; }

    @Override public void reportExchangeResult(ReportExchangeResultRequest request, StreamObserver<ReportExchangeResultResponse> observer) {
        Calls.respond(observer, () -> {
            var order = results.report(WorkloadAuthorizationInterceptor.CALLER.get(), request.getEventId(), uuid(request.getClientId()), uuid(request.getOrderId()),
                    request.getBankOrderId(), request.hasContentHash() ? request.getContentHash() : null, request.hasExecution() ? execution(request.getExecution()) : null,
                    request.hasRejection() ? request.getRejection().getCode() : null);
            return ReportExchangeResultResponse.newBuilder().setOrderId(order.id().toString()).setRevision(order.revision()).build();
        });
    }

    private static BankResults.Executed execution(ExchangeExecution value) {
        if (!value.hasExecutedAt() || !Timestamps.isValid(value.getExecutedAt()) || !value.getRate().matches("[0-9]{1,10}(\\.[0-9]{1,8})?")) throw ExchangeProblem.invalid("INVALID_EXECUTION");
        try {
            return new BankResults.Executed(new BigDecimal(value.getRate()), value.getDebitedMinor(), value.getCreditedMinor(),
                    value.hasCommissionMinor() ? value.getCommissionMinor() : null, value.hasCommissionCurrency() ? value.getCommissionCurrency() : null,
                    LocalDate.parse(value.getValueDate()), Instant.ofEpochSecond(value.getExecutedAt().getSeconds(), value.getExecutedAt().getNanos()));
        } catch (DateTimeParseException malformed) { throw ExchangeProblem.invalid("INVALID_EXECUTION"); }
    }
    private static UUID uuid(String value) {
        try {
            var id = UUID.fromString(value);
            if (id.toString().equals(value)) return id;
        } catch (IllegalArgumentException malformed) { /* reported below */ }
        throw ExchangeProblem.invalid("INVALID_IDENTIFIER");
    }
}
