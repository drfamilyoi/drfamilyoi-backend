package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.report.HealthReportObjectStorage;
import com.dfoi.drfamilyoi.report.TemporaryHealthReportRepository;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TemporaryHealthReportServiceTest {

    private static final byte[] PDF = "%PDF-1.7\nreport\n%%EOF\n".getBytes();

    @Test
    void storesForExactlyTenMinutesAndThenDeletesTheObject() {
        Fixture fixture = fixture();

        var created = fixture.service.create("user-a", PDF);
        assertEquals(600, created.expiresInSeconds());
        assertEquals(Instant.parse("2026-09-29T10:10:00Z"), created.expiresAt());
        assertTrue(created.token().matches("[A-Za-z0-9_-]{43}"));
        assertArrayEquals(PDF, fixture.service.find(created.token()).orElseThrow().bytes());

        fixture.clock.advance(Duration.ofSeconds(599));
        assertTrue(fixture.service.find(created.token()).isPresent());
        fixture.clock.advance(Duration.ofSeconds(1));
        assertFalse(fixture.service.find(created.token()).isPresent());
        assertEquals(0, fixture.repository.count());
        assertEquals(0, fixture.storage.count());
    }

    @Test
    void regenerationInvalidatesThePreviousTokenAndDeletesItsObject() {
        Fixture fixture = fixture();
        var firstA = fixture.service.create("user-a", PDF);
        var firstB = fixture.service.create("user-b", PDF);
        var secondA = fixture.service.create("user-a", PDF);

        assertNotEquals(firstA.token(), secondA.token());
        assertFalse(fixture.service.find(firstA.token()).isPresent());
        assertTrue(fixture.service.find(firstB.token()).isPresent());
        assertTrue(fixture.service.find(secondA.token()).isPresent());
        assertEquals(2, fixture.repository.count());
        assertEquals(2, fixture.storage.count());
    }

    @Test
    void scheduledCleanupRemovesExpiredMetadataAndObjects() {
        Fixture fixture = fixture();
        fixture.service.create("user-a", PDF);
        fixture.clock.advance(Duration.ofMinutes(10));

        fixture.service.cleanupExpired();

        assertEquals(0, fixture.repository.count());
        assertEquals(0, fixture.storage.count());
    }

    @Test
    void doesNotHaveTheOldTwentyReportJvmCapacityLimit() {
        Fixture fixture = fixture();
        for (int i = 0; i < 100; i++) fixture.service.create("user-" + i, PDF);

        assertEquals(100, fixture.repository.count());
        assertEquals(100, fixture.storage.count());
    }

    @Test
    void rollsBackTheUploadedObjectWhenMetadataReplacementFails() {
        MutableClock clock = new MutableClock(Instant.parse("2026-09-29T10:00:00Z"));
        FakeStorage storage = new FakeStorage();
        TemporaryHealthReportRepository failing = new FakeRepository() {
            @Override
            public String replace(String ownerId, String tokenHash, String objectPath, Instant expiresAt) {
                throw new IllegalStateException("database unavailable");
            }
        };
        var service = new TemporaryHealthReportService(clock, new SecureRandom(), failing, storage);

        assertThrows(IllegalStateException.class, () -> service.create("user-a", PDF));
        assertEquals(0, storage.count());
    }

    @Test
    void rejectsEmptyNonPdfMalformedAndOversizedInput() {
        TemporaryHealthReportService service = fixture().service;

        assertThrows(HttpError.class, () -> service.create("a", new byte[0]));
        assertThrows(HttpError.class, () -> service.create("a", "hello".getBytes()));
        assertThrows(HttpError.class, () -> service.create("a", "%PDF-no-eof".getBytes()));
        assertThrows(HttpError.class, () -> service.create(
                "a", new byte[TemporaryHealthReportService.MAX_PDF_BYTES + 1]));
    }

    private Fixture fixture() {
        MutableClock clock = new MutableClock(Instant.parse("2026-09-29T10:00:00Z"));
        FakeRepository repository = new FakeRepository();
        FakeStorage storage = new FakeStorage();
        TemporaryHealthReportService service =
                new TemporaryHealthReportService(clock, new SecureRandom(), repository, storage);
        return new Fixture(clock, repository, storage, service);
    }

    private record Fixture(
            MutableClock clock,
            FakeRepository repository,
            FakeStorage storage,
            TemporaryHealthReportService service) {}

    private static class FakeRepository implements TemporaryHealthReportRepository {
        private final Map<String, Entry> byOwner = new HashMap<>();
        private final Map<String, Entry> byHash = new HashMap<>();

        @Override
        public synchronized String replace(
                String ownerId, String tokenHash, String objectPath, Instant expiresAt) {
            Entry previous = byOwner.remove(ownerId);
            if (previous != null) byHash.remove(previous.tokenHash());
            Entry next = new Entry(ownerId, tokenHash, objectPath, expiresAt);
            byOwner.put(ownerId, next);
            byHash.put(tokenHash, next);
            return previous == null ? null : previous.objectPath();
        }

        @Override
        public synchronized Optional<ReportMetadata> findByTokenHash(String tokenHash) {
            Entry entry = byHash.get(tokenHash);
            return entry == null
                    ? Optional.empty()
                    : Optional.of(new ReportMetadata(entry.objectPath(), entry.expiresAt()));
        }

        @Override
        public synchronized List<ReportMetadata> findExpired(Instant now, int limit) {
            List<ReportMetadata> expired = new ArrayList<>();
            for (Entry entry : byHash.values()) {
                if (!entry.expiresAt().isAfter(now)) {
                    expired.add(new ReportMetadata(entry.objectPath(), entry.expiresAt()));
                    if (expired.size() == limit) break;
                }
            }
            return expired;
        }

        @Override
        public synchronized void deleteIfExpired(String objectPath, Instant now) {
            Entry match = byHash.values().stream()
                    .filter(entry -> entry.objectPath().equals(objectPath))
                    .findFirst().orElse(null);
            if (match != null && !match.expiresAt().isAfter(now)) {
                byHash.remove(match.tokenHash());
                byOwner.remove(match.ownerId());
            }
        }

        synchronized int count() {
            return byHash.size();
        }

        private record Entry(String ownerId, String tokenHash, String objectPath, Instant expiresAt) {}
    }

    private static class FakeStorage implements HealthReportObjectStorage {
        private final Map<String, byte[]> objects = new HashMap<>();

        @Override
        public synchronized void upload(String objectPath, byte[] pdf) {
            objects.put(objectPath, pdf.clone());
        }

        @Override
        public synchronized Optional<byte[]> download(String objectPath) {
            byte[] bytes = objects.get(objectPath);
            return bytes == null ? Optional.empty() : Optional.of(bytes.clone());
        }

        @Override
        public synchronized void delete(String objectPath) {
            objects.remove(objectPath);
        }

        @Override
        public synchronized List<StoredObject> findCreatedBefore(Instant cutoff, int limit) {
            return List.of();
        }

        synchronized int count() {
            return objects.size();
        }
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
