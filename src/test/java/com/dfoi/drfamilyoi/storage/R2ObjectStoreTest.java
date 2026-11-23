package com.dfoi.drfamilyoi.storage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class R2ObjectStoreTest {

    private final S3Client s3 = mock(S3Client.class);
    private final R2ObjectStore store = new R2ObjectStore(s3, "bucket", "pre");

    @Test
    void putAddsPrefixAndContentType() {
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        store.put("a/b.png", new byte[] {1}, "image/png");

        ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3).putObject(captor.capture(), any(RequestBody.class));
        assertThat(captor.getValue().bucket()).isEqualTo("bucket");
        assertThat(captor.getValue().key()).isEqualTo("pre/a/b.png");
        assertThat(captor.getValue().contentType()).isEqualTo("image/png");
    }

    @Test
    void getAddsPrefixAndReturnsBytes() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenReturn(
                ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), new byte[] {7, 8}));

        Optional<byte[]> result = store.get("k");

        ArgumentCaptor<GetObjectRequest> captor = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3).getObjectAsBytes(captor.capture());
        assertThat(captor.getValue().key()).isEqualTo("pre/k");
        assertThat(result).hasValue(new byte[] {7, 8});
    }

    @Test
    void getReturnsEmptyOnNoSuchKey() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("gone").build());

        assertThat(store.get("k")).isEmpty();
    }

    @Test
    void getReturnsEmptyOnStatus404() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).message("nf").build());

        assertThat(store.get("k")).isEmpty();
    }

    @Test
    void getWrapsOtherServiceErrors() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(500).message("boom").build());

        assertThatThrownBy(() -> store.get("k"))
                .isInstanceOf(ObjectStoreException.class)
                .hasMessageContaining("get")
                .hasMessageContaining("k");
    }

    @Test
    void putWrapsClientErrors() {
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(SdkClientException.create("offline"));

        assertThatThrownBy(() -> store.put("k", new byte[0], "text/plain"))
                .isInstanceOf(ObjectStoreException.class)
                .hasMessageContaining("put")
                .hasMessageContaining("k");
    }

    @Test
    void deleteOfNothingMakesNoCall() {
        store.delete(List.of());

        verify(s3, never()).deleteObjects(any(DeleteObjectsRequest.class));
    }

    @Test
    void deleteAddsPrefix() {
        when(s3.deleteObjects(any(DeleteObjectsRequest.class)))
                .thenReturn(DeleteObjectsResponse.builder().build());

        store.delete(List.of("x", "y"));

        ArgumentCaptor<DeleteObjectsRequest> captor = ArgumentCaptor.forClass(DeleteObjectsRequest.class);
        verify(s3).deleteObjects(captor.capture());
        assertThat(captor.getValue().delete().objects())
                .extracting(o -> o.key()).containsExactly("pre/x", "pre/y");
    }

    @Test
    void deleteOf1001KeysMakesTwoCalls() {
        when(s3.deleteObjects(any(DeleteObjectsRequest.class)))
                .thenReturn(DeleteObjectsResponse.builder().build());
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < 1001; i++) keys.add("k" + i);

        store.delete(keys);

        ArgumentCaptor<DeleteObjectsRequest> captor = ArgumentCaptor.forClass(DeleteObjectsRequest.class);
        verify(s3, times(2)).deleteObjects(captor.capture());
        assertThat(captor.getAllValues().get(0).delete().objects()).hasSize(1000);
        assertThat(captor.getAllValues().get(1).delete().objects()).hasSize(1);
    }

    @Test
    void deleteThrowsWhenResponseHasErrors() {
        when(s3.deleteObjects(any(DeleteObjectsRequest.class))).thenReturn(DeleteObjectsResponse.builder()
                .errors(S3Error.builder().key("pre/x").code("InternalError").build()).build());

        assertThatThrownBy(() -> store.delete(List.of("x")))
                .isInstanceOf(ObjectStoreException.class)
                .hasMessageContaining("delete");
    }

    @Test
    void deleteWrapsSdkErrors() {
        when(s3.deleteObjects(any(DeleteObjectsRequest.class)))
                .thenThrow(AwsServiceException.builder().message("denied").build());

        assertThatThrownBy(() -> store.delete(List.of("x")))
                .isInstanceOf(ObjectStoreException.class);
    }

    private static S3Object object(String key, Instant modified) {
        return S3Object.builder().key(key).lastModified(modified).build();
    }

    @Test
    void listStripsPrefixPagesAndFiltersByLastModified() {
        Instant cutoff = Instant.parse("2026-01-10T00:00:00Z");
        Instant old = Instant.parse("2026-01-01T00:00:00Z");
        Instant fresh = Instant.parse("2026-01-20T00:00:00Z");
        when(s3.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(
                ListObjectsV2Response.builder().isTruncated(true).nextContinuationToken("t1")
                        .contents(object("pre/a", old), object("pre/b", fresh)).build(),
                ListObjectsV2Response.builder().isTruncated(false)
                        .contents(object("pre/c/d", old)).build());

        List<ObjectStore.StoredObject> result = store.listCreatedBefore(cutoff, 10);

        assertThat(result).extracting(ObjectStore.StoredObject::key).containsExactly("a", "c/d");
        ArgumentCaptor<ListObjectsV2Request> captor = ArgumentCaptor.forClass(ListObjectsV2Request.class);
        verify(s3, times(2)).listObjectsV2(captor.capture());
        assertThat(captor.getAllValues().get(0).prefix()).isEqualTo("pre/");
        assertThat(captor.getAllValues().get(0).continuationToken()).isNull();
        assertThat(captor.getAllValues().get(1).continuationToken()).isEqualTo("t1");
    }

    @Test
    void listStopsAtLimitWithoutFetchingMorePages() {
        Instant old = Instant.parse("2026-01-01T00:00:00Z");
        when(s3.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(
                ListObjectsV2Response.builder().isTruncated(true).nextContinuationToken("t1")
                        .contents(object("pre/a", old), object("pre/b", old), object("pre/c", old)).build());

        List<ObjectStore.StoredObject> result =
                store.listCreatedBefore(Instant.parse("2026-02-01T00:00:00Z"), 2);

        assertThat(result).extracting(ObjectStore.StoredObject::key).containsExactly("a", "b");
        verify(s3, times(1)).listObjectsV2(any(ListObjectsV2Request.class));
    }

    @Test
    void listWrapsSdkErrors() {
        when(s3.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenThrow(SdkClientException.create("offline"));

        assertThatThrownBy(() -> store.listCreatedBefore(Instant.now(), 5))
                .isInstanceOf(ObjectStoreException.class)
                .hasMessageContaining("list");
    }
}
