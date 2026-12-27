package ua.obs.exchange.infrastructure.json;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.exchange.application.OrderCodec;
import ua.obs.exchange.domain.OrderTerms;
import ua.obs.exchange.domain.SettlementAccount;
import ua.obs.exchange.domain.SignedTerms;

@Component
public class JsonOrderCodec implements OrderCodec {
    static final String SCHEMA = "obs-currency-exchange-v1";
    private final JsonMapper json;
    public JsonOrderCodec(JsonMapper json) { this.json = json; }

    @Override public SignedTerms sign(UUID orderId, OrderTerms terms, SettlementAccount debit, SettlementAccount credit) {
        var content = new LinkedHashMap<String, Object>();
        content.put("schema", SCHEMA);
        content.put("orderId", orderId);
        content.put("companyName", debit.companyName());
        content.put("debitIban", debit.iban());
        content.put("creditIban", credit.iban());
        content.put("terms", terms);
        var bytes = json.writeValueAsBytes(content);
        return new SignedTerms(bytes, sha256(bytes), debit.iban(), credit.iban());
    }
    @Override public String fingerprint(Object... parts) { return sha256(json.writeValueAsBytes(Arrays.asList(parts))); }

    public static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
