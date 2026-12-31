package ua.obs.exchange.infrastructure.clients;

import java.security.MessageDigest;
import java.util.Base64;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.infrastructure.json.JsonOrderCodec;

/** Checks that the bytes eSign shows and signs contain exactly this order and nothing else. */
@Component
class SigningEnvelope {
    static final String RESOURCE_TYPE = "CURRENCY_EXCHANGE";
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Set<String> FIELDS = Set.of("schema", "clientId", "resourceType", "resourceId", "resourceRevision", "contentHash", "payloadBase64");

    boolean covers(ExchangeOrder order, byte[] envelope, String signingHash, boolean testSigning) {
        if (envelope.length == 0 || !JsonOrderCodec.sha256(envelope).equals(signingHash)) return false;
        try {
            var node = JSON.readTree(envelope);
            return node.isObject() && node.size() == FIELDS.size() + (testSigning ? 1 : 0) && FIELDS.stream().allMatch(node::has)
                    && (!testSigning || "TEST".equals(text(node, "signingMode")))
                    && "obs-esign-envelope-v1".equals(text(node, "schema")) && order.clientId().toString().equals(text(node, "clientId"))
                    && RESOURCE_TYPE.equals(text(node, "resourceType")) && order.id().toString().equals(text(node, "resourceId"))
                    && node.path("resourceRevision").isIntegralNumber() && node.path("resourceRevision").canConvertToLong()
                    && node.path("resourceRevision").longValue() == order.revision()
                    && order.signed().hash().equals(text(node, "contentHash"))
                    && MessageDigest.isEqual(order.signed().content(), Base64.getDecoder().decode(text(node, "payloadBase64")));
        } catch (JacksonException | IllegalArgumentException malformed) { return false; }
    }
    /** The bytes one person signed must be the common envelope plus the matrix payload naming the session, the group and the person. */
    boolean coversGroup(ExchangeOrder order, byte[] envelope, byte[] signed, String session, long matrixRevision, String group, String user) {
        try {
            var common = JSON.readTree(envelope);
            var own = JSON.readTree(signed);
            if (!own.isObject() || own.size() != common.size() + 1 || !"obs-esign-envelope-v2".equals(text(own, "schema"))) return false;
            for (var field : common.properties())
                if (!field.getKey().equals("schema") && !field.getValue().equals(own.get(field.getKey()))) return false;
            var expected = String.join("\n", "obs-signature-matrix-v1", order.clientId().toString(), session, Long.toString(matrixRevision), RESOURCE_TYPE,
                    order.id().toString(), Long.toString(order.revision()), order.signed().hash(), group, user);
            return expected.equals(new String(Base64.getDecoder().decode(text(own, "matrixPayloadBase64")), java.nio.charset.StandardCharsets.UTF_8));
        } catch (JacksonException | IllegalArgumentException malformed) { return false; }
    }
    private static String text(JsonNode node, String field) { return node.path(field).isString() ? node.path(field).stringValue() : ""; }
}
