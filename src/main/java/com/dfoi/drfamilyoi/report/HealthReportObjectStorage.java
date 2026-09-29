package com.dfoi.drfamilyoi.report;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HealthReportObjectStorage {
    void upload(String objectPath, byte[] pdf);
    Optional<byte[]> download(String objectPath);
    void delete(String objectPath);
    List<StoredObject> findCreatedBefore(Instant cutoff, int limit);

    record StoredObject(String objectPath, Instant createdAt) {}
}
