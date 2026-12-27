package ua.obs.exchange.application;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import ua.obs.exchange.domain.OfficialRates;

/** Shared directories and National Bank rates. */
public interface ReferenceData {
    enum Status { FOUND, NOT_FOUND, UNAVAILABLE }
    record Code(String code, String name) { }

    /** Latest rates in force; an empty set asks for all. Throws UNAVAILABLE when there are none. */
    OfficialRates rates(Set<String> currencies);
    Status status(String directory, String code);
    List<Code> entries(String directory);
    /** Which of the days the bank declared non-working; empty when the bank has not loaded its calendar. */
    Optional<Set<LocalDate>> nonWorking(Collection<LocalDate> days);
}
