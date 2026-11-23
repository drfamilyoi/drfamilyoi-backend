package com.dfoi.drfamilyoi.storage;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Binary object storage for one logical bucket. Keys are relative to that bucket.
 * Any failure other than "not found" throws {@link ObjectStoreException}.
 */
public interface ObjectStore {

    /** Stores the bytes under the key. Overwriting an existing key is not required. */
    void put(String key, byte[] bytes, String contentType);

    /** The object's bytes, or empty when the object does not exist. */
    Optional<byte[]> get(String key);

    /** Deletes the keys. Missing keys are not an error; an empty collection is a no-op. */
    void delete(Collection<String> keys);

    /** Objects created before the cutoff, keys relative to the bucket, at most {@code limit}. */
    List<StoredObject> listCreatedBefore(Instant cutoff, int limit);

    record StoredObject(String key, Instant createdAt) {}
}
