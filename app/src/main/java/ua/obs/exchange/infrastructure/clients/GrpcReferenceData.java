package ua.obs.exchange.infrastructure.clients;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import ua.obs.exchange.application.ReferenceData;
import ua.obs.exchange.domain.Currencies;
import ua.obs.exchange.domain.ExchangeProblem;
import ua.obs.exchange.domain.OfficialRates;
import ua.obs.exchange.infrastructure.referencewire.*;

/** A missing directory lowers a check to a warning; missing rates stop the operation. */
@Component
class GrpcReferenceData implements ReferenceData, DisposableBean {
    private static final Logger LOG = LoggerFactory.getLogger(GrpcReferenceData.class);
    private static final String CALENDAR = "non_working_days";
    private final ManagedChannel channel;
    private final long deadlineMs;

    GrpcReferenceData(DependencyProperties config) {
        channel = Channels.open(config.reference(), config.certificate(), config.privateKey(), config.ca(), 4 * 1024 * 1024);
        deadlineMs = config.deadlineMs();
    }

    @Override public OfficialRates rates(Set<String> currencies) {
        var foreign = new HashSet<>(currencies);
        foreign.remove(Currencies.UAH);
        try {
            var response = client().getOfficialRates(GetOfficialRatesRequest.newBuilder().addAllCurrencies(foreign).build());
            var rates = new HashMap<String, BigDecimal>();
            for (var rate : response.getRatesList()) {
                var value = new BigDecimal(rate.getUahPerUnit());
                if (value.signum() <= 0) throw ExchangeProblem.unavailable("INVALID_RATES_RESPONSE");
                rates.put(rate.getCurrency(), value);
            }
            return new OfficialRates(LocalDate.parse(response.getDate()), rates);
        } catch (StatusRuntimeException error) {
            // Unknown currencies are absent from a successful answer, so any failure means there are no usable rates.
            LOG.warn("Official rates unavailable: {}", error.getStatus().getCode());
            throw ExchangeProblem.unavailable("RATES_UNAVAILABLE");
        } catch (java.time.format.DateTimeParseException | NumberFormatException malformed) { throw ExchangeProblem.unavailable("INVALID_RATES_RESPONSE"); }
    }

    @Override public Status status(String directory, String code) {
        var found = lookup(directory, List.of(code));
        if (found == null) return Status.UNAVAILABLE;
        return switch (found.getFirst().getStatus()) {
            case LOOKUP_STATUS_FOUND -> found.getFirst().getEntry().getActive() ? Status.FOUND : Status.NOT_FOUND;
            case LOOKUP_STATUS_NOT_FOUND -> Status.NOT_FOUND;
            default -> Status.UNAVAILABLE;
        };
    }

    @Override public List<Code> entries(String directory) {
        try {
            var entries = new ArrayList<Code>();
            var token = "";
            do {
                var page = client().listEntries(ListEntriesRequest.newBuilder().setDirectory(directory).setPageSize(500).setPageToken(token).build());
                for (var entry : page.getEntriesList()) entries.add(new Code(entry.getCode(), entry.getName().strip()));
                token = page.getNextPageToken();
            } while (!token.isEmpty());
            return entries;
        } catch (StatusRuntimeException error) { throw ExchangeProblem.unavailable("DIRECTORY_UNAVAILABLE"); }
    }

    @Override public Optional<Set<LocalDate>> nonWorking(Collection<LocalDate> days) {
        var found = lookup(CALENDAR, days.stream().map(LocalDate::toString).toList());
        if (found == null) return Optional.empty();
        var result = new HashSet<LocalDate>();
        for (var day : found) switch (day.getStatus()) {
            case LOOKUP_STATUS_FOUND -> { if (day.getEntry().getActive()) result.add(LocalDate.parse(day.getKey().getCode())); }
            case LOOKUP_STATUS_NOT_FOUND -> { }
            default -> { return Optional.empty(); }
        }
        return Optional.of(result);
    }

    private List<LookupResult> lookup(String directory, List<String> codes) {
        var request = LookupEntriesRequest.newBuilder();
        for (var code : codes) request.addKeys(EntryKey.newBuilder().setDirectory(directory).setCode(code));
        try {
            var results = client().lookupEntries(request.build()).getResultsList();
            return results.size() == codes.size() ? results : null;
        } catch (StatusRuntimeException error) {
            LOG.warn("Reference data unavailable: {}", error.getStatus().getCode());
            return null;
        }
    }
    private ReferenceDataServiceGrpc.ReferenceDataServiceBlockingStub client() {
        return ReferenceDataServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS);
    }
    @Override public void destroy() { channel.shutdownNow(); }
}
