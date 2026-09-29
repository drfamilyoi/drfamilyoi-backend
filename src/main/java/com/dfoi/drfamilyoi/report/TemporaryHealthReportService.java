package com.dfoi.drfamilyoi.report;

import com.dfoi.drfamilyoi.exception.HttpError;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

@Service
public class TemporaryHealthReportService {

    public static final Duration RETENTION = Duration.ofMinutes(10);
    public static final int MAX_PDF_BYTES = 5 * 1024 * 1024;
    // At 5 MB each this bounds retained PDF payloads to roughly 100 MB, leaving
    // headroom for the JVM inside Render's 512 MB free-tier instance.
    static final int DEFAULT_MAX_REPORTS = 20;

    private final Clock clock;
    private final SecureRandom random;
    private final int maxReports;
    private final Map<String, StoredReport> reportsByToken = new HashMap<>();
    private final Map<String, String> tokenByOwner = new HashMap<>();

    @Autowired
    public TemporaryHealthReportService(Clock clock) {
        this(clock, new SecureRandom(), DEFAULT_MAX_REPORTS);
    }

    TemporaryHealthReportService(Clock clock, SecureRandom random, int maxReports) {
        this.clock = clock;
        this.random = random;
        this.maxReports = maxReports;
    }

    public synchronized CreatedReport create(String ownerId, byte[] pdf) {
        validatePdf(pdf);
        Instant now = clock.instant();
        removeExpired(now);

        String previousToken = tokenByOwner.get(ownerId);
        if (previousToken == null && reportsByToken.size() >= maxReports) {
            throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "temporary report capacity reached");
        }

        String token = newToken();
        Instant expiresAt = now.plus(RETENTION);
        String filename = "health-report.pdf";
        StoredReport report = new StoredReport(pdf.clone(), ownerId, filename, now, expiresAt);

        reportsByToken.put(token, report);
        tokenByOwner.put(ownerId, token);
        if (previousToken != null) {
            reportsByToken.remove(previousToken);
        }
        return new CreatedReport(token, expiresAt, RETENTION.toSeconds());
    }

    public synchronized Optional<DownloadReport> find(String token) {
        Instant now = clock.instant();
        removeExpired(now);
        StoredReport report = reportsByToken.get(token);
        if (report == null) return Optional.empty();
        return Optional.of(new DownloadReport(report.bytes().clone(), report.filename()));
    }

    @Scheduled(fixedDelay = 60_000)
    public synchronized void cleanupExpired() {
        removeExpired(clock.instant());
    }

    synchronized int retainedCount() {
        return reportsByToken.size();
    }

    private void validatePdf(byte[] pdf) {
        if (pdf == null || pdf.length == 0) {
            throw HttpError.badRequest("PDF file is required");
        }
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
        if (!hasEof) {
            throw HttpError.badRequest("file must be a valid PDF");
        }
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        String token;
        do {
            random.nextBytes(bytes);
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } while (reportsByToken.containsKey(token));
        return token;
    }

    private void removeExpired(Instant now) {
        reportsByToken.entrySet().removeIf(entry -> {
            if (now.isBefore(entry.getValue().expiresAt())) return false;
            tokenByOwner.remove(entry.getValue().ownerId(), entry.getKey());
            return true;
        });
    }

    private record StoredReport(byte[] bytes, String ownerId, String filename,
                                Instant createdAt, Instant expiresAt) {}

    public record CreatedReport(String token, Instant expiresAt, long expiresInSeconds) {}

    public record DownloadReport(byte[] bytes, String filename) {}
}
