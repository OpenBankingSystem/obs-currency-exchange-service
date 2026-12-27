package ua.obs.exchange.interfaces.http;

import java.util.List;
import java.util.Set;
import org.springframework.web.bind.annotation.*;
import ua.obs.exchange.application.Quotes;
import ua.obs.exchange.domain.*;

/** Public National Bank figures; any authenticated company user may read them. */
@RestController
@RequestMapping("/api/v1/currency-exchange")
class QuoteController {
    private final Quotes quotes;
    QuoteController(Quotes quotes) { this.quotes = quotes; }

    @GetMapping("/rates") OfficialRates rates(@RequestParam(defaultValue = "") Set<String> currencies) { return quotes.rates(currencies); }
    @GetMapping("/quote") Indication quote(@RequestParam String debitCurrency, @RequestParam String creditCurrency, @RequestParam AmountSide amountSide, @RequestParam long amountMinor) {
        return quotes.quote(debitCurrency, creditCurrency, amountSide, amountMinor);
    }
    @GetMapping("/grounds") List<Quotes.Ground> grounds(@RequestParam DealType dealType) { return quotes.grounds(dealType); }
}
