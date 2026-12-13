package com.dfoi.drfamilyoi.consultation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Internal metadata only; never returned as API data. */
public interface ConsultationCoverageReader {
    Snapshot read(UUID actor, Instant now);
    record Package(String code, int sort, boolean includesConsultation) {}
    record Period(UUID id, UUID owner, String code, Instant start, Instant end) {}
    record Snapshot(List<Package> packages, List<UUID> hosts, List<Period> periods) {}
}
