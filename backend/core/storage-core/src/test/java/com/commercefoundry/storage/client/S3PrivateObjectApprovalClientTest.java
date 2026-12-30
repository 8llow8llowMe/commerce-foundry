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
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetBucketVersioningRequest;
import software.amazon.awssdk.services.s3.model.GetBucketVersioningResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.GetObjectTaggingResponse;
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
    void versionedApprovalCopiesOnlyTheBoundSourceAndRecordsItsProvenance() {
        var source = new PrivateObjectApprovalClient.SourceVersion("source-version", "source-etag");
        var sourceHead = HeadObjectRequest.builder().bucket(BUCKET).key(SOURCE).versionId(source.versionId()).build();
        when(s3.headObject(sourceHead)).thenReturn(head(source.etag(), source.versionId()));
        when(s3.headObject(head(APPROVED))).thenThrow(missing()).thenReturn(head("approval-etag", "approval-version").toBuilder()
            .metadata(Map.of("quarantine-source-version-id", source.versionId())).build());
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(body("abc"));

        assertThat(client.approve(SOURCE, APPROVED, 3, MIME, SHA256, source))
            .contains(new PrivateObjectApprovalClient.VerifiedObject("approval-etag", "approval-version"));
        var request = ArgumentCaptor.forClass(CopyObjectRequest.class);
        verify(s3).copyObject(request.capture());
        assertThat(request.getValue().sourceVersionId()).isEqualTo(source.versionId());
        assertThat(request.getValue().copySourceIfMatch()).isEqualTo(source.etag());
        assertThat(request.getValue().metadata()).containsEntry("quarantine-source-version-id", source.versionId());
        verify(s3, never()).headObject(head(SOURCE));
    }

    @Test
    void versionedApprovalDoesNotReuseAnExistingDestinationFromAnotherVersion() {
        when(s3.headObject(head(APPROVED))).thenReturn(head("approval-etag", "approval-version").toBuilder()
            .metadata(Map.of("quarantine-source-version-id", "different-version")).build());
        var source = new PrivateObjectApprovalClient.SourceVersion("source-version", "source-etag");

        assertThatThrownBy(() -> client.approve(SOURCE, APPROVED, 3, MIME, SHA256, source)).isInstanceOf(StorageException.class);
        verify(s3, never()).getObject(any(GetObjectRequest.class));
        verify(s3, never()).copyObject(any(CopyObjectRequest.class));
    }

    @Test
    void versionedApprovalFailsRetryablyWhenThePinnedSourceIsMissingOrItsEtagChanged() {
        var source = new PrivateObjectApprovalClient.SourceVersion("source-version", "source-etag");
        var sourceHead = HeadObjectRequest.builder().bucket(BUCKET).key(SOURCE).versionId(source.versionId()).build();
        when(s3.headObject(head(APPROVED))).thenThrow(missing());
        when(s3.headObject(sourceHead)).thenThrow(missing()).thenReturn(head("different-etag", source.versionId()));

        assertThatThrownBy(() -> client.approve(SOURCE, APPROVED, 3, MIME, SHA256, source)).isInstanceOf(StorageException.class);
        assertThatThrownBy(() -> client.approve(SOURCE, APPROVED, 3, MIME, SHA256, source)).isInstanceOf(StorageException.class);
        verify(s3, never()).headObject(head(SOURCE));
        verify(s3, never()).copyObject(any(CopyObjectRequest.class));
    }

    @Test
    void missingBucketIsAnOperationalFailureAndDoesNotTriggerCopy() {
        when(s3.headObject(head(APPROVED))).thenThrow(S3Exception.builder().statusCode(404)
            .awsErrorDetails(AwsErrorDetails.builder().errorCode("NoSuchBucket").build()).build());

        assertThatThrownBy(() -> client.approve(SOURCE, APPROVED, 3, MIME, SHA256)).isInstanceOf(StorageException.class);
        verify(s3, never()).copyObject(any(CopyObjectRequest.class));
    }

    @Test
    void approvalReleaseVerifiesDataAndTheAbsenceOfTheOriginal() {
        unversionedBucket();
        var approved = new PrivateObjectApprovalClient.ApprovalEvidence(SHA256, "approval-etag", null);
        when(s3.headObject(head(APPROVED))).thenReturn(head("approval-etag", null));
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(body("abc", null));
        when(s3.getObjectTagging(tags(SOURCE))).thenThrow(missing());

        assertThat(client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.of(approved))).isTrue();
        verify(s3, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void releaseHoldsWhenTheApprovedCopyHasDifferentBytes() {
        unversionedBucket();
        when(s3.getObjectTagging(tags(SOURCE))).thenThrow(missing());
        var approved = new PrivateObjectApprovalClient.ApprovalEvidence(SHA256, "approval-etag", null);
        when(s3.headObject(head(APPROVED))).thenReturn(head("approval-etag", null));
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(body("xyz", null));

        assertThat(client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.of(approved))).isFalse();
        verify(s3, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void rejectedQuarantineWithAnApprovedCopyIsHeld() {
        unversionedBucket();
        when(s3.getObjectTagging(tags(SOURCE))).thenThrow(missing());
        when(s3.headObject(head(APPROVED))).thenReturn(head("approval-etag", null));

        assertThat(client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isFalse();
        verify(s3, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void permissionAndTransientFailuresKeepReleasePendingUntilConfirmed() {
        unversionedBucket();
        when(s3.headObject(head(APPROVED))).thenThrow(missing());
        when(s3.getObjectTagging(tags(SOURCE))).thenThrow(S3Exception.builder().statusCode(403).build())
            .thenThrow(S3Exception.builder().statusCode(503).build()).thenThrow(missing());

        assertThatThrownBy(() -> client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isInstanceOf(StorageException.class);
        assertThatThrownBy(() -> client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isInstanceOf(StorageException.class);
        assertThat(client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isTrue();
    }

    @Test
    void taggingDoesNotTreatAnUnqualified404OrMissingBucketAsMissingObject() {
        unversionedBucket();
        when(s3.getObjectTagging(tags(SOURCE))).thenThrow(S3Exception.builder().statusCode(404).build())
            .thenThrow(S3Exception.builder().statusCode(404)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("NoSuchBucket").build()).build());

        assertThatThrownBy(() -> client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isInstanceOf(StorageException.class);
        assertThatThrownBy(() -> client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isInstanceOf(StorageException.class);
        verify(s3, never()).headObject(any(HeadObjectRequest.class));
    }

    @Test
    void aSuspendedBucketCanStillContainOldVersionsAndIsHeld() {
        when(s3.getBucketVersioning(any(GetBucketVersioningRequest.class)))
            .thenReturn(GetBucketVersioningResponse.builder().status("Suspended").build());

        assertThat(client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isFalse();
        verify(s3, never()).getObjectTagging(any(GetObjectTaggingRequest.class));
        verify(s3, never()).headObject(any(HeadObjectRequest.class));
        verify(s3, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void aSuccessfulTagLookupKeepsTheReservationEvenWhenHeadWouldHideTheOriginal() {
        unversionedBucket();
        when(s3.headObject(head(SOURCE))).thenThrow(missing());
        when(s3.getObjectTagging(tags(SOURCE))).thenReturn(GetObjectTaggingResponse.builder().build()).thenThrow(missing());
        when(s3.headObject(head(APPROVED))).thenThrow(missing());

        assertThat(client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isFalse();
        assertThat(client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isTrue();
        verify(s3, never()).headObject(head(SOURCE));
        verify(s3, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void anOriginalRecreatedDuringReconciliationKeepsItsReservation() {
        unversionedBucket();
        when(s3.getObjectTagging(tags(SOURCE))).thenThrow(missing()).thenReturn(GetObjectTaggingResponse.builder().build());
        when(s3.headObject(head(APPROVED))).thenThrow(missing());

        assertThat(client.confirmQuarantineRelease(SOURCE, APPROVED, 3, MIME, Optional.empty())).isFalse();
    }

    private void unversionedBucket() {
        when(s3.getBucketVersioning(any(GetBucketVersioningRequest.class))).thenReturn(GetBucketVersioningResponse.builder().build());
    }

    private static S3Exception missing() {
        return NoSuchKeyException.builder().statusCode(404)
            .awsErrorDetails(AwsErrorDetails.builder().errorCode("NoSuchKey").build()).build();
    }

    private static GetObjectTaggingRequest tags(String key) {
        return GetObjectTaggingRequest.builder().bucket(BUCKET).key(key).build();
    }

    private static HeadObjectRequest head(String key) {
        return HeadObjectRequest.builder().bucket(BUCKET).key(key).build();
    }

    private static HeadObjectResponse head(String etag, String version) {
        return HeadObjectResponse.builder().contentLength(3L).contentType(MIME).eTag(etag).versionId(version).build();
    }

    private static ResponseInputStream<GetObjectResponse> body(String body) {
        return body(body, "approval-version");
    }

    private static ResponseInputStream<GetObjectResponse> body(String body, String version) {
        var response = GetObjectResponse.builder().contentLength(3L).contentType(MIME).eTag("approval-etag").versionId(version).build();
        return new ResponseInputStream<>(response, AbortableInputStream.create(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))));
    }
}
