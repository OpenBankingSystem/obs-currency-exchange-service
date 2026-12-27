package ua.obs.exchange.interfaces.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import ua.obs.exchange.application.OrderCommands;
import ua.obs.exchange.application.OrderQueries;
import ua.obs.exchange.domain.*;

@RestController
@RequestMapping("/api/v1/currency-exchange/orders")
class OrderController {
    private static final String KEY = "Idempotency-Key";
    record Revision(long expectedRevision) { }
    record Replacement(long expectedRevision, OrderTerms terms) { }
    record PageView(List<OrderView> orders, @JsonInclude(JsonInclude.Include.NON_NULL) UUID nextPageToken) { }
    record CheckView(boolean valid, List<Issue> issues, Indication indication, @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate expectedValueDate) { }
    private final OrderCommands commands;
    private final OrderQueries queries;
    OrderController(OrderCommands commands, OrderQueries queries) { this.commands = commands; this.queries = queries; }

    @GetMapping PageView list(@CurrentUser Actor actor, @RequestParam(required = false) OrderState state, @RequestParam(required = false) DealType dealType,
            @RequestParam(required = false) UUID pageToken, @RequestParam(defaultValue = "50") int size) {
        var page = queries.list(actor, state, dealType, pageToken, size);
        return new PageView(page.orders().stream().map(OrderView::of).toList(), page.next());
    }
    @GetMapping("/{id}") OrderView get(@CurrentUser Actor actor, @PathVariable UUID id) { return OrderView.of(queries.get(actor, id)); }
    @GetMapping("/{id}/history") List<HistoryEntry> history(@CurrentUser Actor actor, @PathVariable UUID id) { return queries.history(actor, id); }
    @GetMapping("/{id}/check") CheckView check(@CurrentUser Actor actor, @PathVariable UUID id) {
        var result = queries.check(actor, id);
        return new CheckView(result.valid(), result.issues(), result.indication(), result.expectedValueDate());
    }

    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    OrderView create(@CurrentUser Actor actor, @RequestHeader(KEY) String key, @RequestBody OrderTerms terms) { return OrderView.of(commands.create(actor, key, terms)); }
    @PutMapping("/{id}")
    OrderView replace(@CurrentUser Actor actor, @RequestHeader(KEY) String key, @PathVariable UUID id, @RequestBody Replacement body) {
        return OrderView.of(commands.replace(actor, key, id, body.expectedRevision(), body.terms()));
    }
    @PostMapping("/{id}/ready")
    OrderView ready(@CurrentUser Actor actor, @RequestHeader(KEY) String key, @PathVariable UUID id, @RequestBody Revision body) {
        return OrderView.of(commands.ready(actor, key, id, body.expectedRevision()));
    }
    @PostMapping("/{id}/signing")
    OrderView signing(@CurrentUser Actor actor, @RequestHeader(KEY) String key, @PathVariable UUID id, @RequestBody Revision body) {
        return OrderView.of(commands.requestSigning(actor, key, id, body.expectedRevision()));
    }
    @PostMapping("/{id}/authorize")
    OrderView authorize(@CurrentUser Actor actor, @RequestHeader(KEY) String key, @PathVariable UUID id, @RequestBody Revision body) {
        return OrderView.of(commands.authorize(actor, key, id, body.expectedRevision()));
    }
    @PostMapping("/{id}/submit")
    OrderView submit(@CurrentUser Actor actor, @RequestHeader(KEY) String key, @PathVariable UUID id, @RequestBody Revision body) {
        return OrderView.of(commands.submit(actor, key, id, body.expectedRevision()));
    }
    @PostMapping("/{id}/retry")
    OrderView retry(@CurrentUser Actor actor, @RequestHeader(KEY) String key, @PathVariable UUID id, @RequestBody Revision body) {
        return OrderView.of(commands.retry(actor, key, id, body.expectedRevision()));
    }
    @PostMapping("/{id}/cancel")
    OrderView cancel(@CurrentUser Actor actor, @RequestHeader(KEY) String key, @PathVariable UUID id, @RequestBody Revision body) {
        return OrderView.of(commands.cancel(actor, key, id, body.expectedRevision()));
    }
}
