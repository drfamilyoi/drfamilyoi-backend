package com.dfoi.drfamilyoi.storage;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** {@link ObjectStore} over a Cloudflare R2 bucket; every key lives under {@code prefix/}. */
public class R2ObjectStore implements ObjectStore {

    private static final int DELETE_CHUNK = 1000;

    private final S3Client s3;
    private final String bucket;
    private final String prefix;

    public R2ObjectStore(S3Client s3, String bucket, String prefix) {
        this.s3 = s3;
        this.bucket = bucket;
        this.prefix = prefix;
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        try {
            s3.putObject(PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(fullKey(key))
                            .contentType(contentType)
                            .build(),
                    RequestBody.fromBytes(bytes));
        } catch (SdkException error) {
            throw new ObjectStoreException("put " + key + " failed", error);
        }
    }

    @Override
    public Optional<byte[]> get(String key) {
        try {
            return Optional.of(s3.getObjectAsBytes(GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(fullKey(key))
                    .build()).asByteArray());
        } catch (NoSuchKeyException missing) {
            return Optional.empty();
        } catch (S3Exception error) {
            if (error.statusCode() == 404) return Optional.empty();
            throw new ObjectStoreException("get " + key + " failed", error);
        } catch (SdkException error) {
            throw new ObjectStoreException("get " + key + " failed", error);
        }
    }

    @Override
    public void delete(Collection<String> keys) {
        if (keys.isEmpty()) return;
        List<String> all = new ArrayList<>(keys);
        for (int from = 0; from < all.size(); from += DELETE_CHUNK) {
            List<String> chunk = all.subList(from, Math.min(from + DELETE_CHUNK, all.size()));
            String label = "delete " + chunk.get(0) + " (+" + (chunk.size() - 1) + " more) failed";
            DeleteObjectsResponse response;
            try {
                List<ObjectIdentifier> ids = chunk.stream()
                        .map(k -> ObjectIdentifier.builder().key(fullKey(k)).build())
                        .toList();
                response = s3.deleteObjects(DeleteObjectsRequest.builder()
                        .bucket(bucket)
                        .delete(Delete.builder().objects(ids).quiet(true).build())
                        .build());
            } catch (SdkException error) {
                throw new ObjectStoreException(label, error);
            }
            if (response.hasErrors() && !response.errors().isEmpty()) {
                var first = response.errors().get(0);
                throw new ObjectStoreException(label + ": " + response.errors().size()
                        + " errors, first " + first.key() + " " + first.code(), null);
            }
        }
    }

    @Override
    public List<StoredObject> listCreatedBefore(Instant cutoff, int limit) {
        List<StoredObject> found = new ArrayList<>();
        String listPrefix = prefix + "/";
        String token = null;
        try {
            do {
                ListObjectsV2Response page = s3.listObjectsV2(ListObjectsV2Request.builder()
                        .bucket(bucket)
                        .prefix(listPrefix)
                        .continuationToken(token)
                        .build());
                for (S3Object object : page.contents()) {
                    if (object.lastModified().isBefore(cutoff)) {
                        found.add(new StoredObject(object.key().substring(listPrefix.length()),
                                object.lastModified()));
                        if (found.size() >= limit) return found;
                    }
                }
                token = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
            } while (token != null);
        } catch (SdkException error) {
            throw new ObjectStoreException("list " + listPrefix + " failed", error);
        }
        return found;
    }

    private String fullKey(String key) {
        return prefix + "/" + key;
    }
}
