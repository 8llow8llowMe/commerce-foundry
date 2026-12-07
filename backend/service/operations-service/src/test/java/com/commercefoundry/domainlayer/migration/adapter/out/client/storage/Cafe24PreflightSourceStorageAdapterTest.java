package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import com.commercefoundry.storage.client.StoredObject;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Cafe24PreflightSourceStorageAdapterTest {

    private static final UUID ID = UUID.fromString("018f02ec-2f00-7000-8000-000000000001");
    private static final String PREFIX = "migration-inputs/cafe24";
    private static final String KEY = PREFIX + "/12/" + ID + ".csv";
    private static final String ETAG = "\"pinned\"";
    private final ObjectStorageClient storage = mock(ObjectStorageClient.class);

    @ParameterizedTest
    @ValueSource(strings = {"", "/migration", "migration/../jobs", "https://host", "migration//cafe24", "migration/cafe24/"})
    void refusesMissingOrInvalidPrefixWithoutTouchingStorage(String prefix) {
        var adapter = new Cafe24PreflightSourceStorageAdapter(storage, prefix);
        assertThatThrownBy(() -> adapter.head(12, ID))
            .isInstanceOfSatisfying(MigrationException.class, error -> assertThat(error.getErrorCode()).isEqualTo(MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE));
        assertThatThrownBy(() -> adapter.read(12, ID, 10, ETAG))
            .isInstanceOfSatisfying(MigrationException.class, error -> assertThat(error.getErrorCode()).isEqualTo(MigrationErrorCode.SOURCE_STORAGE_REJECTED));
        verifyNoInteractions(storage);
    }

    @ParameterizedTest
    @CsvSource({"UNAVAILABLE,SOURCE_STORAGE_UNAVAILABLE", "ACCESS_DENIED,SOURCE_STORAGE_REJECTED",
        "DISABLED,SOURCE_STORAGE_REJECTED", "REJECTED,SOURCE_STORAGE_REJECTED"})
    void distinguishesTransientAndPermanentReadFailures(StorageException.Reason reason, MigrationErrorCode expected) {
        var adapter = new Cafe24PreflightSourceStorageAdapter(storage, PREFIX);
        given(storage.read(KEY, 10, ETAG)).willThrow(new StorageException(reason, StorageException.Operation.READ_RANGE));

        assertThatThrownBy(() -> adapter.read(12, ID, 10, ETAG)).isInstanceOfSatisfying(MigrationException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(expected);
            assertThat(error.getCause()).isNull();
        });
    }

    @Test
    void readsOnlyTheMemberScopedSourceAndDropsStorageCause() {
        var adapter = new Cafe24PreflightSourceStorageAdapter(storage, PREFIX);
        given(storage.head(KEY)).willReturn(Optional.of(new StoredObject(10, "text/csv", ETAG)));
        given(storage.read(KEY, 10, ETAG)).willThrow(
            new StorageException(StorageException.Reason.CHANGED, StorageException.Operation.READ_RANGE, new IllegalStateException(KEY)));

        assertThat(adapter.head(12, ID)).hasValueSatisfying(metadata -> {
            assertThat(metadata.contentLength()).isEqualTo(10);
            assertThat(metadata.eTag()).isEqualTo(ETAG);
        });
        assertThatThrownBy(() -> adapter.read(12, ID, 10, ETAG)).isInstanceOfSatisfying(MigrationException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(MigrationErrorCode.SOURCE_CHANGED);
            assertThat(error.getCause()).isNull();
            assertThat(error.getMessage()).doesNotContain(KEY);
        });
        verify(storage).head(KEY);
        verify(storage).read(KEY, 10, ETAG);
        verifyNoMoreInteractions(storage);
    }
}
