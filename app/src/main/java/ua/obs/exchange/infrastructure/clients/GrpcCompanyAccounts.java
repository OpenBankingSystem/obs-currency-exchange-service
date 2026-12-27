package ua.obs.exchange.infrastructure.clients;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import ua.obs.exchange.application.CompanyAccounts;
import ua.obs.exchange.domain.Actor;
import ua.obs.exchange.domain.Currencies;
import ua.obs.exchange.domain.ExchangeProblem;
import ua.obs.exchange.domain.SettlementAccount;
import ua.obs.exchange.infrastructure.accountwire.*;

@Component
class GrpcCompanyAccounts implements CompanyAccounts, DisposableBean {
    private static final int MAX_PAGES = 100;
    private final ManagedChannel channel;
    private final long deadlineMs;

    GrpcCompanyAccounts(DependencyProperties config) {
        channel = Channels.open(config.account(), config.certificate(), config.privateKey(), config.ca(), 1024 * 1024);
        deadlineMs = config.deadlineMs();
    }

    @Override public SettlementAccount read(Actor actor, UUID accountId) {
        try {
            var account = client().readAccountForUser(ReadAccountForUserRequest.newBuilder().setCorporateContextToken(actor.token()).setAccountId(accountId.toString()).build());
            if (!accountId.toString().equals(account.getId())) throw invalid();
            return account(actor, account);
        } catch (StatusRuntimeException error) { throw Channels.failure(error, "ACCOUNT_DENIED", "ACCOUNT_SERVICE_UNAVAILABLE"); }
    }

    @Override public List<SettlementAccount> visible(Actor actor) {
        try {
            var accounts = new ArrayList<SettlementAccount>();
            var token = "";
            for (int page = 0; page < MAX_PAGES; page++) {
                var response = client().listAccountsForUser(ListAccountsForUserRequest.newBuilder().setCorporateContextToken(actor.token()).setPageSize(100).setPageToken(token).build());
                for (var account : response.getAccountsList()) accounts.add(account(actor, account));
                token = response.getNextPageToken();
                if (token.isEmpty()) return accounts;
            }
            throw invalid();
        } catch (StatusRuntimeException error) { throw Channels.failure(error, "ACCOUNT_DENIED", "ACCOUNT_SERVICE_UNAVAILABLE"); }
    }

    @Override public boolean debitAllowed(Actor actor, UUID accountId, long amountMinor, String currency) {
        try {
            return client().checkPaymentForUser(CheckPaymentForUserRequest.newBuilder().setCorporateContextToken(actor.token()).setAccountId(accountId.toString())
                    .setAmountMinor(amountMinor).setCurrencyCode(currency).build()).getAllowed();
        } catch (StatusRuntimeException error) { throw Channels.failure(error, "ACCOUNT_DENIED", "ACCOUNT_SERVICE_UNAVAILABLE"); }
    }

    private static SettlementAccount account(Actor actor, Account account) {
        var id = Channels.identifier(account.getId());
        var data = account.getData();
        if (id == null || !account.hasData() || data.getAccountNumber().isBlank() || !Currencies.known(data.getCurrencyCode())) throw invalid();
        if (!actor.clientId().toString().equals(data.getClientId())) throw ExchangeProblem.forbidden("ACCOUNT_DENIED");
        return new SettlementAccount(id, data.getAccountNumber(), data.getCompanyName(), data.getCurrencyCode(), data.getStatus() == AccountStatus.ACCOUNT_STATUS_ACTIVE,
                data.hasBalance() ? data.getBalance() : null, data.getBlockedAmount(), data.getOverdraftLimit());
    }
    private AccountServiceGrpc.AccountServiceBlockingStub client() { return AccountServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS); }
    private static ExchangeProblem invalid() { return ExchangeProblem.unavailable("INVALID_ACCOUNT_RESPONSE"); }
    @Override public void destroy() { channel.shutdownNow(); }
}
