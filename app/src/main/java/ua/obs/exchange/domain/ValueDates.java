package ua.obs.exchange.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

/** Bank calendar for one order: weekends plus the days the bank declared non-working. */
public record ValueDates(Set<LocalDate> nonWorking) {
    public static final int HORIZON_DAYS = 30;
    public static final int MAX_FORWARD_DAYS = 365;
    public ValueDates { nonWorking = Set.copyOf(nonWorking); }

    public boolean working(LocalDate day) {
        return day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY && !nonWorking.contains(day);
    }
    /** An order sent after the cut-off or on a day off is traded on the next bank day. */
    public LocalDate tradeDate(LocalDate today, LocalTime now, LocalTime cutOff) {
        return working(today) && now.isBefore(cutOff) ? today : next(today);
    }
    public LocalDate expected(Settlement settlement, LocalDate agreed, LocalDate tradeDate) {
        return switch (settlement) {
            case TOD -> tradeDate;
            case TOM -> next(tradeDate);
            case SPOT -> next(next(tradeDate));
            case FORWARD -> {
                if (!agreed.isAfter(next(next(tradeDate)))) throw rejected("FORWARD_DATE_TOO_EARLY");
                if (agreed.isAfter(tradeDate.plusDays(MAX_FORWARD_DAYS))) throw rejected("FORWARD_DATE_TOO_LATE");
                if (!working(agreed)) throw rejected("NOT_A_BANK_DAY");
                yield agreed;
            }
        };
    }
    private LocalDate next(LocalDate day) {
        for (int i = 1; i <= HORIZON_DAYS; i++) if (working(day.plusDays(i))) return day.plusDays(i);
        throw ExchangeProblem.unavailable("BANK_CALENDAR_INVALID");
    }
    private static ExchangeProblem rejected(String code) { return ExchangeProblem.rejected(java.util.List.of(Issue.error("settlementDate", code))); }
}
