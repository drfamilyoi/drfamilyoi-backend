package com.dfoi.drfamilyoi.report;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TemporaryHealthReportRepository {
    String replace(String ownerId, String tokenHash, String objectPath, Instant expiresAt);
    Optional<ReportMetadata> findByTokenHash(String tokenHash);
    List<ReportMetadata> findExpired(Instant now, int limit);
    void deleteIfExpired(String objectPath, Instant now);

    record ReportMetadata(String objectPath, Instant expiresAt) {}
}
