package com.commercefoundry.domainlayer.product.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.product.adapter.out.storage.ProductDetailImageStorageAdapter;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort.Description;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort.Snapshot;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageDraftRewriteProcessor.Outcome;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageDraftRewriteProcessor.Reason;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageDraftRewriteProcessor.Rejected;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.sizechart.adapter.out.storage.SizeChartImageStorageAdapter;
import com.commercefoundry.domainlayer.sizechart.application.info.SizeChartImageInspectionInfo;
import com.commercefoundry.domainlayer.sizechart.application.info.SizeChartImageSourceInfo;
import com.commercefoundry.domainlayer.sizechart.application.model.SizeChartDraftTransportErrorCode;
import com.commercefoundry.domainlayer.sizechart.application.model.SizeChartDraftTransportException;
import com.commercefoundry.domainlayer.sizechart.application.model.SizeChartImageSourceRejection;
import com.commercefoundry.domainlayer.sizechart.application.service.processor.SizeChartImageSourceProcessor;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import com.commercefoundry.storage.client.StoredObject;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

class ProductDetailImageDraftRewriteProcessorTest {

    private static final String SOURCE = "https://catalog-images.test/item.png?ref=1&rev=2";
    private static final String SOURCE_HTML = "https://catalog-images.test/item.png?ref=1&amp;rev=2";
    private static final String SECOND_SOURCE = "https://catalog-images.test/detail.jpg";
    private static final String UNAPPROVED = "https://other.test/chart.png";
    private static final String MEDIA = "https://media.example.test";
    private static final String ETAG = "\"storage-1\"";
    private static final String PNG_HASH = "02a3e298f1533f62558c58e4c70edcab9af5a50d62d925fd5390942020fb0fb8";
    private static final String PNG_KEY = "products/migrated/" + PNG_HASH + ".png";
    private static final String JPEG_KEY = "products/migrated/ae0e381fa858d6782d6859eb9337b80e670dc0021361fdd55d49299f1b4c26fd.jpg";
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final byte[] JPEG = HexFormat.of().parseHex("ffd8ffe000104a464946000101");
    private static final StoredObject PNG_OBJECT = new StoredObject(PNG.length, "image/png", ETAG);
    private static final StoredObject JPEG_OBJECT = new StoredObject(JPEG.length, "image/jpeg", ETAG);
    private static final long CHECKPOINT = 9;

    private final UUID draftId = UUID.randomUUID();
    private final ObjectStorageClient objects = mock(ObjectStorageClient.class);
    private DraftFixture drafts;
    private ProductDetailImageDraftRewriteProcessor processor;

    @BeforeEach
    void setUp() {
        drafts = new DraftFixture();
        var rewriter = new ProductDetailImageReferenceRewriter(MediaUrlPolicy.of(MEDIA));
        processor = new ProductDetailImageDraftRewriteProcessor(drafts, new ProductDetailImageStorageAdapter(objects), rewriter);
    }

    @AfterEach
    void close() {
        drafts.close();
    }

    @Test
    void replacesOnlyApprovedImgSourcesAcrossBothDescriptionsAndDoesNotResaveIdenticalContent() {
        String description = "<a href='" + SOURCE_HTML + "'>fixture</a><img src='" + SOURCE_HTML
            + "' data-src='" + UNAPPROVED + "'><img src='" + UNAPPROVED + "'>";
        String english = "<!-- <img src='" + SOURCE_HTML + "'> --><img src=\"" + SOURCE_HTML + "\" alt='fixture'>";
        seed(new Description(description, english), Map.of(SOURCE, PNG_KEY, SECOND_SOURCE, JPEG_KEY));
        stored(PNG_KEY, PNG_OBJECT, PNG, managedUrl(PNG_KEY));

        assertThat(processor.rewrite(draftId, CHECKPOINT)).isEqualTo(new Outcome(CHECKPOINT + 1, 2, 1));

        Snapshot result = drafts.current(draftId);
        assertThat(result.description().html()).isEqualTo(description.replace("src='" + SOURCE_HTML + "'", "src='" + managedUrl(PNG_KEY) + "'"));
        assertThat(result.description().htmlEn()).isEqualTo(english.replace("src=\"" + SOURCE_HTML + "\"", "src=\"" + managedUrl(PNG_KEY) + "\""));
        assertThat(result.approvedKeys()).containsEntry(SOURCE, PNG_KEY);
        verify(objects).read(PNG_KEY, PNG.length, ETAG);
        verify(objects, never()).head(JPEG_KEY);

        rejected(() -> processor.rewrite(draftId, CHECKPOINT), Reason.CHECKPOINT_CHANGED);
        assertThat(processor.rewrite(draftId, CHECKPOINT + 1)).isEqualTo(new Outcome(CHECKPOINT + 1, 0, 1));
        assertThat(drafts.current(draftId)).isEqualTo(result);
        assertThat(drafts.saveCalls).hasValue(1);
        verify(objects).read(PNG_KEY, PNG.length, ETAG);
    }

    @Test
    void committedDraftImagesBecomeCandidatesOnlyAfterHandoffToTheCurrentProduct() {
        String alreadyManaged = managedUrl(JPEG_KEY);
        String newlyManaged = managedUrl(PNG_KEY);
        String legacyKey = "uploads/not-yet-migrated.png";
        String legacyUrl = managedUrl(legacyKey);
        long productId = 19;
        var description = new Description(img(alreadyManaged) + img(UNAPPROVED) + img(legacyUrl),
            img(alreadyManaged) + img(SOURCE_HTML));
        Snapshot original = seed(description, Map.of(SOURCE, PNG_KEY));
        stored(PNG_KEY, PNG_OBJECT, PNG, newlyManaged);
        when(objects.publicUrlOf(JPEG_KEY)).thenReturn(alreadyManaged);
        when(objects.publicUrlOf(legacyKey)).thenReturn(legacyUrl);

        assertThat(processor.rewrite(draftId, CHECKPOINT)).isEqualTo(new Outcome(CHECKPOINT + 1, 1, 2));
        var committed = new Snapshot(CHECKPOINT + 1,
            new Description(description.html(), img(alreadyManaged) + img(newlyManaged)), original.approvedKeys());
        assertThat(drafts.current(draftId)).isEqualTo(committed);
        verify(objects).read(PNG_KEY, PNG.length, ETAG);
        verify(objects, never()).head(JPEG_KEY);
        verify(objects, never()).head(legacyKey);

        clearInvocations(objects);
        assertThat(processor.rewrite(draftId, committed.checkpoint())).isEqualTo(new Outcome(CHECKPOINT + 1, 0, 2));
        assertThat(drafts.current(draftId)).isEqualTo(committed);
        assertThat(drafts.saveCalls).hasValue(1);
        verifyNoInteractions(objects);

        var candidates = new SizeChartImageSourceProcessor(new SizeChartImageStorageAdapter(objects, MediaUrlPolicy.of(MEDIA)));
        var before = sanitizedProduct(productId, original.description());
        var after = sanitizedProduct(productId, drafts.current(draftId).description());
        var beforeSources = candidates.sources(productId, before, List.of());
        assertThat(beforeSources).hasSize(4);
        var afterSources = candidates.sources(productId, after, List.of());
        assertThat(afterSources).satisfiesExactly(
            source -> {
                assertThat(source).isEqualTo(beforeSources.getFirst());
                assertThat(source.eligible()).isTrue();
                assertThat(source.previewUrl()).isEqualTo(alreadyManaged);
            },
            source -> {
                assertThat(source).isEqualTo(beforeSources.get(1));
                assertThat(source.rejection()).isEqualTo(SizeChartImageSourceRejection.EXTERNAL_IMAGE);
                assertThat(source.previewUrl()).isNull();
            },
            source -> {
                assertThat(source).isEqualTo(beforeSources.get(2));
                assertThat(source.rejection()).isEqualTo(SizeChartImageSourceRejection.LEGACY_IMAGE);
                assertThat(source.previewUrl()).isEqualTo(legacyUrl);
            },
            source -> {
                assertThat(source.eligible()).isTrue();
                assertThat(source.previewUrl()).isEqualTo(newlyManaged);
            }
        );
        var newSource = afterSources.getLast();
        assertThat(beforeSources).extracting(SizeChartImageSourceInfo::sourceId).doesNotContain(newSource.sourceId());
        assertThatThrownBy(() -> candidates.inspect(productId, before, List.of(), newSource.sourceId()))
            .isInstanceOfSatisfying(SizeChartDraftTransportException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(SizeChartDraftTransportErrorCode.IMAGE_SOURCE_NOT_FOUND));
        assertThatThrownBy(() -> candidates.inspect(productId, after, List.of(), afterSources.get(2).sourceId()))
            .isInstanceOfSatisfying(SizeChartDraftTransportException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(SizeChartDraftTransportErrorCode.IMAGE_SOURCE_NOT_ELIGIBLE));
        verify(objects, never()).head(anyString());
        verify(objects, never()).read(anyString(), anyInt(), anyString());

        int limit = SizeChartImageSourceProcessor.MAX_IMAGE_BYTES;
        when(objects.read(PNG_KEY, limit, ETAG)).thenReturn(PNG);
        assertThat(candidates.inspect(productId, after, List.of(), newSource.sourceId()))
            .isEqualTo(new SizeChartImageInspectionInfo(newSource.sourceId(), PNG_HASH, "image/png", PNG.length));
        verify(objects).head(PNG_KEY);
        verify(objects).read(PNG_KEY, limit, ETAG);
    }

    @Test
    void partialRewriteConvergesDistinctApprovedSourcesOnTheExistingCandidate() {
        String managed = managedUrl(PNG_KEY);
        String korean = "<img src='%1$s' alt='ko-current'>%2$s<img src='%3$s' alt='ko-approved'>";
        String english = "<img src=\"%2$s\" alt='en-approved'><img src='%1$s' alt='en-current'>";
        String unapproved = img(UNAPPROVED);
        var partial = new Description(korean.formatted(managed, unapproved, SOURCE_HTML), english.formatted(managed, SECOND_SOURCE));
        Snapshot original = seed(partial, Map.of(SOURCE, PNG_KEY, SECOND_SOURCE, PNG_KEY));
        stored(PNG_KEY, PNG_OBJECT, PNG, managed);

        long productId = 19;
        var candidates = new SizeChartImageSourceProcessor(new SizeChartImageStorageAdapter(objects, MediaUrlPolicy.of(MEDIA)));
        var before = candidates.sources(productId, sanitizedProduct(productId, original.description()), List.of());
        assertThat(before).hasSize(4);
        var existing = before.getFirst();
        assertThat(existing.sourceId()).startsWith("DESC-");
        assertThat(existing.eligible()).isTrue();
        assertThat(existing.previewUrl()).isEqualTo(managed);
        var unrelated = before.get(1);
        assertThat(unrelated.rejection()).isEqualTo(SizeChartImageSourceRejection.EXTERNAL_IMAGE);
        assertThat(unrelated.previewUrl()).isNull();
        verify(objects).publicUrlOf(PNG_KEY);
        verifyNoMoreInteractions(objects);

        clearInvocations(objects);
        long nextCheckpoint = CHECKPOINT + 1;
        assertThat(processor.rewrite(draftId, CHECKPOINT)).isEqualTo(new Outcome(nextCheckpoint, 2, 1));
        var complete = new Description(korean.formatted(managed, unapproved, managed), english.formatted(managed, managed));
        var committed = new Snapshot(nextCheckpoint, complete, original.approvedKeys());
        assertThat(drafts.current(draftId)).isEqualTo(committed);
        assertThat(drafts.saveCalls).hasValue(1);
        assertThat(drafts.draftWrites).hasValue(1);
        verify(objects, times(2)).head(PNG_KEY);
        verify(objects).read(PNG_KEY, PNG.length, ETAG);
        verify(objects).publicUrlOf(PNG_KEY);
        verifyNoMoreInteractions(objects);

        clearInvocations(objects);
        assertThat(processor.rewrite(draftId, nextCheckpoint)).isEqualTo(new Outcome(nextCheckpoint, 0, 1));
        assertThat(drafts.current(draftId)).isEqualTo(committed);
        assertThat(drafts.saveCalls).hasValue(1);
        assertThat(drafts.draftWrites).hasValue(1);
        verifyNoInteractions(objects);

        var currentProduct = sanitizedProduct(productId, drafts.current(draftId).description());
        assertThat(candidates.sources(productId, currentProduct, List.of())).containsExactly(existing, unrelated);
        verify(objects).publicUrlOf(PNG_KEY);
        verifyNoMoreInteractions(objects);

        clearInvocations(objects);
        int limit = SizeChartImageSourceProcessor.MAX_IMAGE_BYTES;
        when(objects.read(PNG_KEY, limit, ETAG)).thenReturn(PNG);
        assertThat(candidates.inspect(productId, currentProduct, List.of(), existing.sourceId()))
            .isEqualTo(new SizeChartImageInspectionInfo(existing.sourceId(), PNG_HASH, "image/png", PNG.length));
        verify(objects).publicUrlOf(PNG_KEY);
        verify(objects).head(PNG_KEY);
        verify(objects).read(PNG_KEY, limit, ETAG);
        verifyNoMoreInteractions(objects);
    }

    @Test
    void approvedKeyForAnotherDraftNeverAuthorizesThisDraft() {
        var description = new Description(img(SOURCE_HTML), null);
        drafts.seed(UUID.randomUUID(), new Snapshot(CHECKPOINT, description, Map.of(SOURCE, PNG_KEY)));
        Snapshot previous = seed(description, Map.of());

        assertThat(processor.rewrite(draftId, CHECKPOINT)).isEqualTo(new Outcome(CHECKPOINT, 0, 1));

        assertThat(drafts.current(draftId)).isEqualTo(previous);
        verifyNoInteractions(objects);
        assertThat(drafts.saveCalls).hasValue(0);
    }

    @Test
    void missingDraftOrFailedDraftLookupNeverReadsStorageOrSaves() {
        rejected(() -> processor.rewrite(draftId, CHECKPOINT), Reason.DRAFT_NOT_FOUND);
        Snapshot previous = seed(new Description(img(SOURCE_HTML), null), Map.of(SOURCE, PNG_KEY));
        drafts.failLookup = true;

        rejected(() -> processor.rewrite(draftId, CHECKPOINT), Reason.DRAFT_LOOKUP_FAILED);

        assertThat(drafts.current(draftId)).isEqualTo(previous);
        verifyNoInteractions(objects);
        assertThat(drafts.saveCalls).hasValue(0);
    }

    @Test
    void lookupFailureAfterFirstImageLeavesBothDescriptionsAndCheckpointUnchangedThenRetrySucceeds() {
        Snapshot previous = seed(new Description(img(SOURCE_HTML), img(SECOND_SOURCE)), Map.of(SOURCE, PNG_KEY, SECOND_SOURCE, JPEG_KEY));
        stored(PNG_KEY, PNG_OBJECT, PNG, managedUrl(PNG_KEY));
        when(objects.head(JPEG_KEY)).thenThrow(new StorageException(StorageException.Reason.UNAVAILABLE, StorageException.Operation.HEAD));

        rejected(() -> processor.rewrite(draftId, CHECKPOINT), Reason.IMAGE_UNCONFIRMED);

        assertThat(drafts.current(draftId)).isEqualTo(previous);
        assertThat(drafts.saveCalls).hasValue(0);
        verify(objects).read(PNG_KEY, PNG.length, ETAG);
        verify(objects, never()).publicUrlOf(JPEG_KEY);
        // 실패하도록 구성한 mock의 이후 응답을 정상 상태로 바꾼다.
        doReturn(Optional.of(JPEG_OBJECT)).when(objects).head(JPEG_KEY);
        when(objects.read(JPEG_KEY, JPEG.length, ETAG)).thenReturn(JPEG);
        when(objects.publicUrlOf(JPEG_KEY)).thenReturn(managedUrl(JPEG_KEY));

        assertThat(processor.rewrite(draftId, CHECKPOINT)).isEqualTo(new Outcome(CHECKPOINT + 1, 2, 0));
        assertThat(drafts.current(draftId).description()).isEqualTo(new Description(img(managedUrl(PNG_KEY)), img(managedUrl(JPEG_KEY))));
        assertThat(drafts.saveCalls).hasValue(1);
    }

    @ParameterizedTest
    @EnumSource(VerificationFailure.class)
    void unconfirmedManagedObjectCannotBeWritten(VerificationFailure failure) {
        // 실제 JPEG 해시와 잘못된 확장자를 조합해 해시 검사만으로는 통과하는 사례를 만든다.
        String approvedKey = failure == VerificationFailure.FORMAT_MISMATCH ? JPEG_KEY.replace(".jpg", ".png") : PNG_KEY;
        Snapshot previous = seed(new Description(img(SOURCE_HTML), null), Map.of(SOURCE, approvedKey));
        String url = managedUrl(PNG_KEY);
        switch (failure) {
            case MISSING -> when(objects.head(PNG_KEY)).thenReturn(Optional.empty());
            case OVERSIZE -> when(objects.head(PNG_KEY)).thenReturn(Optional.of(new StoredObject(10L * 1024 * 1024 + 1, "image/png", ETAG)));
            case WEAK_ETAG -> when(objects.head(PNG_KEY)).thenReturn(Optional.of(new StoredObject(PNG.length, "image/png", "W/" + ETAG)));
            case HASH_MISMATCH -> {
                byte[] changed = PNG.clone();
                changed[changed.length - 1] ^= 1;
                stored(PNG_KEY, PNG_OBJECT, changed, url);
            }
            case MIME_MISMATCH -> stored(PNG_KEY, new StoredObject(PNG.length, "image/jpeg", ETAG), PNG, url);
            case FORMAT_MISMATCH -> stored(approvedKey, new StoredObject(JPEG.length, "image/png", ETAG), JPEG, managedUrl(approvedKey));
            case ETAG_CHANGED -> {
                when(objects.head(PNG_KEY)).thenReturn(Optional.of(PNG_OBJECT))
                    .thenReturn(Optional.of(new StoredObject(PNG.length, "image/png", "\"storage-2\"")));
                when(objects.read(PNG_KEY, PNG.length, ETAG)).thenReturn(PNG);
            }
            case INSECURE_ADDRESS -> stored(PNG_KEY, PNG_OBJECT, PNG, url.replace("https://", "http://"));
            case DIFFERENT_MEDIA_BASE -> stored(PNG_KEY, PNG_OBJECT, PNG, "https://other.test/" + PNG_KEY);
            case ADDRESS_KEY_MISMATCH -> stored(PNG_KEY, PNG_OBJECT, PNG, managedUrl(JPEG_KEY));
        }
        Reason expected = switch (failure) {
            case DIFFERENT_MEDIA_BASE, ADDRESS_KEY_MISMATCH -> Reason.REWRITE_REJECTED;
            default -> Reason.IMAGE_UNCONFIRMED;
        };

        rejected(() -> processor.rewrite(draftId, CHECKPOINT), expected);

        assertThat(drafts.current(draftId)).isEqualTo(previous);
        assertThat(drafts.saveCalls).hasValue(0);
        if (failure == VerificationFailure.OVERSIZE || failure == VerificationFailure.WEAK_ETAG) {
            verify(objects, never()).read(anyString(), anyInt(), anyString());
        }
    }

    @Test
    void treatingAnExternalUrlAsAnApprovedKeyNeverQueriesStorage() {
        Snapshot previous = seed(new Description(img(SOURCE_HTML), null), Map.of(SOURCE, SOURCE));

        rejected(() -> processor.rewrite(draftId, CHECKPOINT), Reason.IMAGE_UNCONFIRMED);

        assertThat(drafts.current(draftId)).isEqualTo(previous);
        assertThat(drafts.saveCalls).hasValue(0);
        verifyNoInteractions(objects);
    }

    @Test
    void checkpointSqlFailureRollsBackAnAlreadyWrittenDraftAndRetryCommitsBoth() {
        Snapshot previous = seed(new Description(img(SOURCE_HTML), img(SOURCE_HTML)), Map.of(SOURCE, PNG_KEY));
        stored(PNG_KEY, PNG_OBJECT, PNG, managedUrl(PNG_KEY));
        drafts.failCheckpointWrite = true;

        rejected(() -> processor.rewrite(draftId, CHECKPOINT), Reason.SAVE_FAILED);

        assertThat(drafts.draftWrites).hasValue(1);
        assertThat(drafts.current(draftId)).isEqualTo(previous);

        drafts.failCheckpointWrite = false;
        assertThat(processor.rewrite(draftId, CHECKPOINT)).isEqualTo(new Outcome(CHECKPOINT + 1, 2, 0));
        assertThat(drafts.current(draftId)).isEqualTo(new Snapshot(CHECKPOINT + 1,
            new Description(img(managedUrl(PNG_KEY)), img(managedUrl(PNG_KEY))), previous.approvedKeys()));
        assertThat(drafts.saveCalls).hasValue(2);
    }

    @Test
    void approvalChangeWhileReadingPreventsStaleDraftAndCheckpointFromBeingSaved() {
        var description = new Description(img(SOURCE_HTML), null);
        seed(description, Map.of(SOURCE, PNG_KEY));
        when(objects.head(PNG_KEY)).thenReturn(Optional.of(PNG_OBJECT));
        when(objects.read(PNG_KEY, PNG.length, ETAG)).thenAnswer(invocation -> {
            drafts.revoke(draftId, SOURCE);
            return PNG;
        });
        when(objects.publicUrlOf(PNG_KEY)).thenReturn(managedUrl(PNG_KEY));

        rejected(() -> processor.rewrite(draftId, CHECKPOINT), Reason.CHECKPOINT_CHANGED);

        assertThat(drafts.current(draftId)).isEqualTo(new Snapshot(CHECKPOINT, description, Map.of()));
        assertThat(drafts.saveCalls).hasValue(1);
        assertThat(drafts.draftWrites).hasValue(0);
    }

    private Snapshot seed(Description description, Map<String, String> approvedKeys) {
        var snapshot = new Snapshot(CHECKPOINT, description, approvedKeys);
        drafts.seed(draftId, snapshot);
        return snapshot;
    }

    private void stored(String key, StoredObject metadata, byte[] bytes, String url) {
        when(objects.head(key)).thenReturn(Optional.of(metadata));
        when(objects.read(key, (int) metadata.contentLength(), metadata.eTag())).thenReturn(bytes);
        when(objects.publicUrlOf(key)).thenReturn(url);
    }

    private static Product sanitizedProduct(long productId, Description description) {
        var sanitizer = new ProductDescriptionSanitizer();
        var product = mock(Product.class);
        when(product.id()).thenReturn(productId);
        when(product.descriptionHtml()).thenReturn(sanitizer.sanitize(description.html()).html());
        when(product.descriptionHtmlEn()).thenReturn(sanitizer.sanitize(description.htmlEn()).html());
        return product;
    }

    private static String managedUrl(String key) {
        return MEDIA + "/" + key;
    }

    private static String img(String src) {
        return "<img src='" + src + "'>";
    }

    private static void rejected(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(Rejected.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.getMessage()).isEqualTo(reason.name());
            assertThat(failure.getCause()).isNull();
        });
    }

    private enum VerificationFailure {
        MISSING, OVERSIZE, WEAK_ETAG, HASH_MISMATCH, MIME_MISMATCH, FORMAT_MISMATCH, ETAG_CHANGED,
        INSECURE_ADDRESS, DIFFERENT_MEDIA_BASE, ADDRESS_KEY_MISMATCH
    }

    /** 운영 스키마와 무관하게 초안 쓰기 뒤 체크포인트 SQL이 실패하는 트랜잭션을 재현한다. */
    private static final class DraftFixture implements ProductDetailImageDraftPort, AutoCloseable {

        private final EmbeddedDatabase db = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        private final JdbcTemplate jdbc = new JdbcTemplate(db);
        private final TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(db));
        private final AtomicInteger saveCalls = new AtomicInteger();
        private final AtomicInteger draftWrites = new AtomicInteger();
        private boolean failLookup;
        private boolean failCheckpointWrite;

        private DraftFixture() {
            jdbc.execute("create table draft (id uuid primary key, html varchar, html_en varchar)");
            jdbc.execute("create table checkpoint (id uuid primary key, seq bigint not null check (seq >= 0))");
            jdbc.execute("create table approval (id uuid, source varchar, managed_key varchar, primary key (id, source))");
        }

        private void seed(UUID id, Snapshot snapshot) {
            jdbc.update("insert into draft values (?, ?, ?)", id, snapshot.description().html(), snapshot.description().htmlEn());
            jdbc.update("insert into checkpoint values (?, ?)", id, snapshot.checkpoint());
            snapshot.approvedKeys().forEach((source, key) -> jdbc.update("insert into approval values (?, ?, ?)", id, source, key));
        }

        @Override
        public Optional<Snapshot> find(UUID draftId) {
            if (failLookup) {
                throw new IllegalStateException("synthetic lookup details");
            }
            return Optional.ofNullable(current(draftId));
        }

        private Snapshot current(UUID id) {
            return jdbc.query("""
                select c.seq, d.html, d.html_en, a.source, a.managed_key
                from checkpoint c join draft d on d.id = c.id
                left join approval a on a.id = c.id where c.id = ?
                """, rows -> {
                    if (!rows.next()) {
                        return null;
                    }
                    long checkpoint = rows.getLong("seq");
                    var description = new Description(rows.getString("html"), rows.getString("html_en"));
                    Map<String, String> approvals = new HashMap<>();
                    do {
                        String source = rows.getString("source");
                        if (source != null) {
                            approvals.put(source, rows.getString("managed_key"));
                        }
                    } while (rows.next());
                    return new Snapshot(checkpoint, description, approvals);
                }, id);
        }

        private void revoke(UUID id, String source) {
            transaction.executeWithoutResult(status -> {
                jdbc.queryForObject("select seq from checkpoint where id = ? for update", Long.class, id);
                jdbc.update("delete from approval where id = ? and source = ?", id, source);
            });
        }

        @Override
        public boolean saveIfCurrent(UUID draftId, Snapshot expected, Description updated, long nextCheckpoint) {
            saveCalls.incrementAndGet();
            return transaction.execute(status -> {
                jdbc.queryForObject("select seq from checkpoint where id = ? for update", Long.class, draftId);
                if (!expected.equals(current(draftId))) {
                    return false;
                }
                draftWrites.addAndGet(jdbc.update("update draft set html = ?, html_en = ? where id = ?",
                    updated.html(), updated.htmlEn(), draftId));
                jdbc.update("update checkpoint set seq = ? where id = ?", failCheckpointWrite ? -1 : nextCheckpoint, draftId);
                return true;
            });
        }

        @Override
        public void close() {
            db.shutdown();
        }
    }
}
