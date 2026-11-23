package com.dfoi.drfamilyoi.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Talks to a real R2 bucket; runs only when R2_ACCESS_KEY_ID is set. */
@EnabledIfEnvironmentVariable(named = "R2_ACCESS_KEY_ID", matches = ".+")
class R2ObjectStoreLiveTest {

    @Test
    void roundTripsAnObject() {
        R2ObjectStore store = new R2ObjectStore(
                R2Clients.build(System.getenv("R2_ACCOUNT_ID"), System.getenv("R2_ACCESS_KEY_ID"),
                        System.getenv("R2_SECRET_ACCESS_KEY")),
                System.getenv("R2_BUCKET"),
                "live-test/" + UUID.randomUUID());
        byte[] bytes = {1, 2, 3, 4};

        store.put("probe.bin", bytes, "application/octet-stream");
        try {
            assertThat(store.get("probe.bin")).hasValue(bytes);
            assertThat(store.listCreatedBefore(Instant.now().plus(1, ChronoUnit.HOURS), 10))
                    .extracting(ObjectStore.StoredObject::key).contains("probe.bin");
        } finally {
            store.delete(List.of("probe.bin"));
        }
        assertThat(store.get("probe.bin")).isEmpty();
    }
}
