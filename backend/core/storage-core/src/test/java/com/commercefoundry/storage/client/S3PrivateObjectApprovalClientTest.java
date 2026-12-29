package com.commercefoundry.storage.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

class S3PrivateObjectApprovalClientTest {
    private static final String BUCKET = "private-media";
    private static final String SOURCE = "quarantine/session";
    private static final String APPROVED = "approved/v1/session";
    private static final String MIME = "image/png";
    private static final String SHA256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private final S3Client s3 = mock(S3Client.class);
    private final S3PrivateObjectApprovalClient client = new S3PrivateObjectApprovalClient(s3, BUCKET, Duration.ofSeconds(10));

    @Test
    void conditionallyCopiesTheSourceAndVerifiesTheActualDestinationVersion() {
        when(s3.headObject(head(APPROVED))).thenThrow(NoSuchKeyException.builder().statusCode(404).build())
            .thenReturn(head("approval-etag", "approval-version"));
        when(s3.headObject(head(SOURCE))).thenReturn(head("source-etag", "source-version"));
        when(s3.copyObject(any(CopyObjectRequest.class))).thenReturn(CopyObjectResponse.builder().build());
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(body("abc"));

        assertThat(client.approve(SOURCE, APPROVED, 3, MIME, SHA256))
            .contains(new PrivateObjectApprovalClient.VerifiedObject("approval-etag", "approval-version"));

        var copy = ArgumentCaptor.forClass(CopyObjectRequest.class);
        verify(s3).copyObject(copy.capture());
        assertThat(copy.getValue().sourceBucket()).isEqualTo(BUCKET);
        assertThat(copy.getValue().sourceKey()).isEqualTo(SOURCE);
        assertThat(copy.getValue().sourceVersionId()).isEqualTo("source-version");
        assertThat(copy.getValue().copySourceIfMatch()).isEqualTo("source-etag");
        assertThat(copy.getValue().destinationBucket()).isEqualTo(BUCKET);
        assertThat(copy.getValue().destinationKey()).isEqualTo(APPROVED);
        assertThat(copy.getValue().ifNoneMatch()).isEqualTo("*");
        verify(s3).getObject(GetObjectRequest.builder().bucket(BUCKET).key(APPROVED).ifMatch("approval-etag").versionId("approval-version").build());
    }

    @Test
    void matchingMetadataDoesNotApproveTamperedBytesOrOverwriteTheExistingCopy() {
        when(s3.headObject(head(APPROVED))).thenReturn(head("approval-etag", "approval-version"));
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(body("xyz"));

        assertThat(client.approve(SOURCE, APPROVED, 3, MIME, SHA256)).isEmpty();
        verify(s3, never()).headObject(head(SOURCE));
        verify(s3, never()).copyObject(any(CopyObjectRequest.class));
    }

    @Test
    void missingBucketIsAnOperationalFailureAndDoesNotTriggerCopy() {
        when(s3.headObject(head(APPROVED))).thenThrow(S3Exception.builder().statusCode(404)
            .awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("NoSuchBucket").build()).build());

        assertThatThrownBy(() -> client.approve(SOURCE, APPROVED, 3, MIME, SHA256)).isInstanceOf(StorageException.class);
        verify(s3, never()).copyObject(any(CopyObjectRequest.class));
    }

    private static HeadObjectRequest head(String key) {
        return HeadObjectRequest.builder().bucket(BUCKET).key(key).build();
    }

    private static HeadObjectResponse head(String etag, String version) {
        return HeadObjectResponse.builder().contentLength(3L).contentType(MIME).eTag(etag).versionId(version).build();
    }

    private static ResponseInputStream<GetObjectResponse> body(String body) {
        var response = GetObjectResponse.builder().contentLength(3L).contentType(MIME).eTag("approval-etag").versionId("approval-version").build();
        return new ResponseInputStream<>(response, AbortableInputStream.create(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))));
    }
}
