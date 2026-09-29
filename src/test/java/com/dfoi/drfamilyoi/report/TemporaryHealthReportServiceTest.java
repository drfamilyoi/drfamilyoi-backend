package com.dfoi.drfamilyoi.report;

import com.dfoi.drfamilyoi.exception.HttpError;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TemporaryHealthReportServiceTest {

    private static final byte[] PDF = "%PDF-1.7\nreport\n%%EOF\n".getBytes();

    @Test
    void retainsForExactlyTenMinutesAndThenCleansUp() {
        MutableClock clock = new MutableClock(Instant.parse("2026-09-29T10:00:00Z"));
        TemporaryHealthReportService service = service(clock, 10);

        var created = service.create("user-a", PDF);
        assertEquals(600, created.expiresInSeconds());
        assertEquals(Instant.parse("2026-09-29T10:10:00Z"), created.expiresAt());
        assertTrue(created.token().matches("[A-Za-z0-9_-]{43}"));
        assertArrayEquals(PDF, service.find(created.token()).orElseThrow().bytes());

        clock.advance(Duration.ofSeconds(599));
        assertTrue(service.find(created.token()).isPresent());
        clock.advance(Duration.ofSeconds(1));
        assertFalse(service.find(created.token()).isPresent());
        assertEquals(0, service.retainedCount());
    }

    @Test
    void regenerationInvalidatesOnlyThatOwnersPreviousToken() {
        MutableClock clock = new MutableClock(Instant.parse("2026-09-29T10:00:00Z"));
        TemporaryHealthReportService service = service(clock, 10);
        var firstA = service.create("user-a", PDF);
        var firstB = service.create("user-b", PDF);
        var secondA = service.create("user-a", PDF);

        assertNotEquals(firstA.token(), secondA.token());
        assertFalse(service.find(firstA.token()).isPresent());
        assertTrue(service.find(firstB.token()).isPresent());
        assertTrue(service.find(secondA.token()).isPresent());
        assertEquals(2, service.retainedCount());
    }

    @Test
    void scheduledCleanupRemovesExpiredData() {
        MutableClock clock = new MutableClock(Instant.parse("2026-09-29T10:00:00Z"));
        TemporaryHealthReportService service = service(clock, 10);
        service.create("user-a", PDF);
        clock.advance(Duration.ofMinutes(10));

        service.cleanupExpired();

        assertEquals(0, service.retainedCount());
    }

    @Test
    void rejectsEmptyNonPdfMalformedAndOversizedInput() {
        MutableClock clock = new MutableClock(Instant.parse("2026-09-29T10:00:00Z"));
        TemporaryHealthReportService service = service(clock, 10);

        assertThrows(HttpError.class, () -> service.create("a", new byte[0]));
        assertThrows(HttpError.class, () -> service.create("a", "hello".getBytes()));
        assertThrows(HttpError.class, () -> service.create("a", "%PDF-no-eof".getBytes()));
        assertThrows(HttpError.class, () -> service.create(
                "a", new byte[TemporaryHealthReportService.MAX_PDF_BYTES + 1]));
    }

    @Test
    void capacityIsBoundedButAnExistingOwnerCanReplaceTheirReport() {
        MutableClock clock = new MutableClock(Instant.parse("2026-09-29T10:00:00Z"));
        TemporaryHealthReportService service = service(clock, 2);
        service.create("a", PDF);
        service.create("b", PDF);

        assertThrows(HttpError.class, () -> service.create("c", PDF));
        service.create("a", PDF);
        assertEquals(2, service.retainedCount());
    }

    private TemporaryHealthReportService service(Clock clock, int capacity) {
        return new TemporaryHealthReportService(clock, new SecureRandom(), capacity);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
