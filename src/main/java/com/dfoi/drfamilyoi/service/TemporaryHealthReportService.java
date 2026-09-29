package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.report.HealthReportObjectStorage;
import com.dfoi.drfamilyoi.report.TemporaryHealthReportRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

@Service
public class TemporaryHealthReportService {

    public static final Duration RETENTION = Duration.ofMinutes(10);
    public static final int MAX_PDF_BYTES = 5 * 1024 * 1024;
    private static final int CLEANUP_BATCH_SIZE = 100;
    private static final Logger log = LoggerFactory.getLogger(TemporaryHealthReportService.class);

    private final Clock clock;
    private final SecureRandom random;
    private final TemporaryHealthReportRepository reports;
    private final HealthReportObjectStorage storage;

    @Autowired
    public TemporaryHealthReportService(
            Clock clock,
            TemporaryHealthReportRepository reports,
            HealthReportObjectStorage storage) {
        this(clock, new SecureRandom(), reports, storage);
    }

    TemporaryHealthReportService(
            Clock clock,
            SecureRandom random,
            TemporaryHealthReportRepository reports,
            HealthReportObjectStorage storage) {
        this.clock = clock;
        this.random = random;
        this.reports = reports;
        this.storage = storage;
    }

    public CreatedReport create(String ownerId, byte[] pdf) {
        validatePdf(pdf);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(RETENTION);
        String token = newToken();
        String objectPath = newObjectPath();

        storage.upload(objectPath, pdf);
        String previousObjectPath;
        try {
            previousObjectPath = reports.replace(
                    ownerId, tokenHash(token), objectPath, expiresAt);
        } catch (RuntimeException error) {
            deleteQuietly(objectPath, "rolling back failed metadata write");
            throw error;
        }

        if (previousObjectPath != null && !previousObjectPath.equals(objectPath)) {
            deleteQuietly(previousObjectPath, "removing regenerated report");
        }
        return new CreatedReport(token, expiresAt, RETENTION.toSeconds());
    }

    public Optional<DownloadReport> find(String token) {
        if (!validTokenShape(token)) return Optional.empty();
        Optional<TemporaryHealthReportRepository.ReportMetadata> match =
                reports.findByTokenHash(tokenHash(token));
        if (match.isEmpty()) return Optional.empty();

        TemporaryHealthReportRepository.ReportMetadata metadata = match.get();
        Instant now = clock.instant();
        if (!now.isBefore(metadata.expiresAt())) {
            removeExpired(metadata, now);
            return Optional.empty();
        }

        return storage.download(metadata.objectPath())
                .map(bytes -> new DownloadReport(bytes, "health-report.pdf"));
    }

    @Scheduled(fixedDelay = 60_000)
    public void cleanupExpired() {
        Instant now = clock.instant();
        for (TemporaryHealthReportRepository.ReportMetadata report
                : reports.findExpired(now, CLEANUP_BATCH_SIZE)) {
            removeExpired(report, now);
        }
        try {
            // Storage is swept independently so an upload whose metadata write and
            // immediate rollback both failed cannot retain a sensitive PDF forever.
            for (HealthReportObjectStorage.StoredObject object
                    : storage.findCreatedBefore(now.minus(RETENTION), CLEANUP_BATCH_SIZE)) {
                deleteQuietly(object.objectPath(), "removing expired or orphaned report");
            }
        } catch (RuntimeException error) {
            log.warn("[health-report] object-store cleanup will retry: {}",
                    error.getClass().getSimpleName());
        }
    }

    private void removeExpired(TemporaryHealthReportRepository.ReportMetadata report, Instant now) {
        try {
            storage.delete(report.objectPath());
            reports.deleteIfExpired(report.objectPath(), now);
        } catch (RuntimeException error) {
            log.warn("[health-report] expired object cleanup will retry: {}", error.getClass().getSimpleName());
        }
    }

    private void deleteQuietly(String objectPath, String action) {
        try {
            storage.delete(objectPath);
        } catch (RuntimeException error) {
            log.warn("[health-report] {} failed; scheduled storage cleanup will retry: {}",
                    action, error.getClass().getSimpleName());
        }
    }

    private void validatePdf(byte[] pdf) {
        if (pdf == null || pdf.length == 0) throw HttpError.badRequest("PDF file is required");
        if (pdf.length > MAX_PDF_BYTES) {
            throw new HttpError(HttpStatus.PAYLOAD_TOO_LARGE, "PDF file exceeds 5 MB");
        }
        byte[] signature = {'%', 'P', 'D', 'F', '-'};
        for (int i = 0; i < signature.length; i++) {
            if (pdf.length <= i || pdf[i] != signature[i]) {
                throw HttpError.badRequest("file must be a valid PDF");
            }
        }
        int eofStart = Math.max(0, pdf.length - 1_024);
        boolean hasEof = false;
        for (int i = eofStart; i <= pdf.length - 5; i++) {
            if (pdf[i] == '%' && pdf[i + 1] == '%' && pdf[i + 2] == 'E'
                    && pdf[i + 3] == 'O' && pdf[i + 4] == 'F') {
                hasEof = true;
                break;
            }
        }
        if (!hasEof) throw HttpError.badRequest("file must be a valid PDF");
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String newObjectPath() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + ".pdf";
    }

    private boolean validTokenShape(String token) {
        return token != null && token.matches("[A-Za-z0-9_-]{43}");
    }

    private String tokenHash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public record CreatedReport(String token, Instant expiresAt, long expiresInSeconds) {}

    public record DownloadReport(byte[] bytes, String filename) {}
}
