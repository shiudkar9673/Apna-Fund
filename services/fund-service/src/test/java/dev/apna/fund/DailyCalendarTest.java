package dev.apna.fund;

import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class DailyCalendarTest {
    @Test
    void monthStartsAtFivePastMidnightInIndia() {
        assertThat(DailyCalendar.through(Instant.parse("2026-12-31T18:34:59Z"))).isEqualTo(LocalDate.of(2026,12,31));
        assertThat(DailyCalendar.through(Instant.parse("2026-12-31T18:35:00Z"))).isEqualTo(LocalDate.of(2027,1,1));
        assertThat(DailyCalendar.through(Instant.parse("2027-01-01T18:30:00Z"))).isEqualTo(LocalDate.of(2027,1,2));
    }

    @Test
    void neverScheduleBeforeActivationOrThroughOpeningCutoff() {
        var live = LocalDate.of(2026,12,10);
        assertThat(DailyCalendar.first(live, live)).isEqualTo(live.plusDays(1));
        assertThat(DailyCalendar.first(live, live.minusDays(5))).isEqualTo(live);
    }

    @Test
    void receiptMustMatchTheDispatchedFundDayAndVersion() {
        var id = UUID.randomUUID();
        var date = LocalDate.of(2026,12,10);
        var receipt = new DailyCalendar.Receipt(id, date, UUID.randomUUID(), 2);
        assertThat(receipt.matches(id, date, 2)).isTrue();
        assertThat(receipt.matches(UUID.randomUUID(), date, 2)).isFalse();
        assertThat(receipt.matches(id, date.minusDays(1), 2)).isFalse();
        assertThat(receipt.matches(id, date, 3)).isFalse();
        assertThat(new DailyCalendar.Receipt(id, date, null, 2).matches(id, date, 2)).isFalse();
    }
}
