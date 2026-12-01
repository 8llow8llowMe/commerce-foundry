package com.commercefoundry.domainlayer.productdraft.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.productdraft.application.exception.ProductDraftErrorCode;
import com.commercefoundry.domainlayer.productdraft.application.exception.ProductDraftException;
import com.commercefoundry.domainlayer.productdraft.application.port.out.ProductDraftRepositoryPort;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraft;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftApplication;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftCandidate;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftFacts;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftGeneration;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftImage;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftImageSource;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftImageType;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus;
import com.commercefoundry.global.properties.ProductDraftProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 상품 적용의 초안 쪽 판정 · 기록 (#359 C2). */
class ProductDraftApplyProcessorTest {

    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00.123456789Z");
    private static final String HASH = "a".repeat(64);
    private static final ProductDraftFacts FACTS = new ProductDraftFacts(null, null, null, null, null, null, null, null, null, null);
    private static final ProductDraftImage IMAGE = new ProductDraftImage("https://cdn.example.com/media/a.png", ProductDraftImageType.THUMBNAIL, null, null,
        new ProductDraftImageSource("products/media/7/0f8fad5b-d9cb-469f-a165-70867728950e/" + "a".repeat(64) + ".png", "\"e\"", 12L, "image/png"));

    private final ProductDraftRepositoryPort port = mock(ProductDraftRepositoryPort.class);

    private ProductDraftApplyProcessor processor(boolean enabled) {
        return new ProductDraftApplyProcessor(port, new ProductDraftProperties(Duration.ofDays(7), enabled), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static ProductDraft draft(ProductDraftStatus status, Instant expiresAt, List<ProductDraftCandidate.UnconfirmedFact> facts,
        ProductDraftApplication application) {
        var candidate = new ProductDraftCandidate(new ProductDraftCandidate.Suggestion("저고리", "설명", List.of(), "제목", "소개", List.of()), facts, List.of());
        return new ProductDraft(5L, status, 100L, FACTS, List.of(IMAGE), null, null, expiresAt, NOW.minusSeconds(600),
            new ProductDraftGeneration(1, 100L, NOW.minusSeconds(300), HASH, 9L), candidate, null, application);
    }

    private static ProductDraft ready() {
        return draft(ProductDraftStatus.READY, NOW.plusSeconds(60), List.of(ProductDraftCandidate.UnconfirmedFact.MATERIALS), null);
    }

    private void stored(ProductDraft draft) {
        given(port.findById(5L)).willReturn(Optional.of(draft));
    }

    private static void assertCode(ThrowingCallable call, ProductDraftErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ProductDraftException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    @Test
    @DisplayName("판정 — 검토 대기 · 미확인 속성을 모두 확인 · 대체 텍스트가 이미지 수만큼이면 초안을 돌려준다")
    void prepares() {
        stored(ready());
        assertThat(processor(true).prepare(5L, 1, Set.of("MATERIALS"), 1).id()).isEqualTo(5L);
    }

    @Test
    @DisplayName("다른 회차의 초안은 확인 속성이 충족되어도 064 로 거절하고 적용 기록을 저장하지 않는다")
    void staleReviewIsRejected() {
        stored(ready());

        assertCode(() -> processor(true).prepare(5L, 2, Set.of("MATERIALS"), 1), ProductDraftErrorCode.APPLY_GENERATION_MISMATCH);
        verify(port, never()).updateApplication(any());
    }

    @Test
    @DisplayName("판정 거절 — 기능 닫힘 050 · 없음 001 · 만료 022 · 미확인 속성 062 · 대체 텍스트 수 063")
    void prepareRefusals() {
        assertCode(() -> processor(false).prepare(5L, 1, Set.of("MATERIALS"), 1), ProductDraftErrorCode.GENERATION_START_DISABLED);
        given(port.findById(5L)).willReturn(Optional.empty());
        assertCode(() -> processor(true).prepare(5L, 1, Set.of("MATERIALS"), 1), ProductDraftErrorCode.NOT_FOUND_DRAFT);

        stored(draft(ProductDraftStatus.READY, NOW, List.of(), null));
        assertCode(() -> processor(true).prepare(5L, 1, Set.of(), 1), ProductDraftErrorCode.DRAFT_EXPIRED);

        stored(ready());
        assertCode(() -> processor(true).prepare(5L, 1, Set.of("ORIGIN"), 1), ProductDraftErrorCode.APPLY_FACTS_UNCONFIRMED);
        assertCode(() -> processor(true).prepare(5L, 1, Set.of("MATERIALS"), 0), ProductDraftErrorCode.APPLY_IMAGE_ALT_MISMATCH);
    }

    @ParameterizedTest
    @EnumSource(value = ProductDraftStatus.class, names = {"REQUESTED", "GENERATING", "FAILED", "REJECTED"})
    @DisplayName("검토 대기가 아니면 060 이다")
    void notReady(ProductDraftStatus status) {
        stored(new ProductDraft(5L, status, 100L, FACTS, List.of(IMAGE), status == ProductDraftStatus.REJECTED ? 300L : null,
            status == ProductDraftStatus.REJECTED ? NOW : null, NOW.plusSeconds(60), NOW.minusSeconds(600),
            new ProductDraftGeneration(1, 100L, NOW.minusSeconds(300), HASH, 9L)));
        assertCode(() -> processor(true).prepare(5L, 1, Set.of(), 1), ProductDraftErrorCode.APPLY_NOT_READY);
    }

    @Test
    @DisplayName("이미 적용한 초안은 판정 없이 그대로 돌려준다 — 기간이 지났어도 재생할 수 있다. 같은 hash 만 통과하고 다르면 061")
    void appliedIsReturnedForReplay() {
        ProductDraft applied = draft(ProductDraftStatus.APPLIED, NOW.minusSeconds(1), List.of(ProductDraftCandidate.UnconfirmedFact.MATERIALS),
            new ProductDraftApplication(77L, 300L, NOW.minusSeconds(100), "b".repeat(64)));
        stored(applied);

        assertThat(processor(true).prepare(5L, 1, Set.of(), 0)).isEqualTo(applied);
        assertThat(processor(true).current(5L, 1)).isEqualTo(applied);
        assertCode(() -> processor(true).prepare(5L, 2, Set.of(), 0), ProductDraftErrorCode.APPLY_GENERATION_MISMATCH);
        assertCode(() -> processor(true).current(5L, 2), ProductDraftErrorCode.APPLY_GENERATION_MISMATCH);
        processor(true).requireSameRequest(applied, "b".repeat(64));
        assertCode(() -> processor(true).requireSameRequest(applied, "c".repeat(64)), ProductDraftErrorCode.APPLY_CONFLICT);
    }

    @Test
    @DisplayName("기존 상품 적용 판정(#797) — 문구만 옮기므로 이미지 고정 · 대체 텍스트 수는 보지 않고, 미확인 속성 · 만료 · 기능 닫힘 · 적용됨 재생은 같다")
    void prepareForProduct() {
        var candidate = new ProductDraftCandidate(new ProductDraftCandidate.Suggestion("저고리", "설명", List.of(), "제목", "소개", List.of()),
            List.of(ProductDraftCandidate.UnconfirmedFact.MATERIALS), List.of());
        ProductDraftImage unpinned = new ProductDraftImage("https://cdn.example.com/media/a.png", ProductDraftImageType.THUMBNAIL, null, null, null);
        ProductDraft unpinnedReady = new ProductDraft(5L, ProductDraftStatus.READY, 100L, FACTS, List.of(unpinned), null, null, NOW.plusSeconds(60),
            NOW.minusSeconds(600), new ProductDraftGeneration(1, 100L, NOW.minusSeconds(300), HASH, 9L), candidate, null, null);
        stored(unpinnedReady);
        assertThat(processor(true).prepareForProduct(5L, Set.of("MATERIALS"))).isEqualTo(unpinnedReady);
        assertCode(() -> processor(true).prepare(5L, 1, Set.of("MATERIALS"), 1), ProductDraftErrorCode.GENERATION_SOURCE_MISSING);

        assertCode(() -> processor(true).prepareForProduct(5L, Set.of()), ProductDraftErrorCode.APPLY_FACTS_UNCONFIRMED);
        assertCode(() -> processor(false).prepareForProduct(5L, Set.of("MATERIALS")), ProductDraftErrorCode.GENERATION_START_DISABLED);

        stored(draft(ProductDraftStatus.READY, NOW, List.of(), null));
        assertCode(() -> processor(true).prepareForProduct(5L, Set.of()), ProductDraftErrorCode.DRAFT_EXPIRED);

        ProductDraft applied = draft(ProductDraftStatus.APPLIED, NOW.minusSeconds(1), List.of(ProductDraftCandidate.UnconfirmedFact.MATERIALS),
            new ProductDraftApplication(77L, 300L, NOW.minusSeconds(100), "b".repeat(64)));
        stored(applied);
        assertThat(processor(true).prepareForProduct(5L, Set.of())).isEqualTo(applied);
    }

    @Test
    @DisplayName("적용 기록 — DB 에서 다시 읽어 검토 대기 → 적용으로 저장한다(마이크로초 시각)")
    void marksApplied() {
        stored(ready());

        ProductDraft applied = processor(true).markApplied(5L, 1, 77L, 300L, "b".repeat(64));

        verify(port).updateApplication(applied);
        assertThat(applied.status()).isEqualTo(ProductDraftStatus.APPLIED);
        assertThat(applied.application()).isEqualTo(new ProductDraftApplication(77L, 300L, Instant.parse("2026-11-29T03:00:00.123456Z"), "b".repeat(64)));
    }

    @Test
    @DisplayName("사전 판정 뒤 다음 회차가 검토 대기가 되었으면 적용 기록을 쓰기 전에 064 로 거절한다")
    void generationChangedBeforeWrite() {
        ProductDraft first = ready();
        ProductDraft second = new ProductDraft(first.id(), first.status(), first.requestedByMemberId(), first.facts(), first.images(), null, null,
            first.expiresAt(), first.createdAt(), new ProductDraftGeneration(2, 300L, NOW.minusSeconds(100), HASH, 10L), first.candidate(), null, null);
        var subject = processor(true);
        stored(first);
        assertThat(subject.prepare(5L, 1, Set.of("MATERIALS"), 1)).isEqualTo(first);

        stored(second);
        assertCode(() -> subject.markApplied(5L, 1, 77L, 300L, HASH), ProductDraftErrorCode.APPLY_GENERATION_MISMATCH);
        verify(port, never()).updateApplication(any());
    }

    @Test
    @DisplayName("적용 기록 거절 — 그 사이 적용됨 · 낙관적 락 025, 거절됨 060, 만료 022 이고 저장하지 않거나 예외를 바꾼다")
    void markRefusals() {
        stored(draft(ProductDraftStatus.APPLIED, NOW.plusSeconds(60), List.of(), new ProductDraftApplication(78L, 301L, NOW, HASH)));
        assertCode(() -> processor(true).markApplied(5L, 77L, 300L, HASH), ProductDraftErrorCode.DRAFT_BUSY);

        stored(new ProductDraft(5L, ProductDraftStatus.REJECTED, 100L, FACTS, List.of(IMAGE), 300L, NOW, NOW.plusSeconds(60), NOW.minusSeconds(600)));
        assertCode(() -> processor(true).markApplied(5L, 77L, 300L, HASH), ProductDraftErrorCode.APPLY_NOT_READY);

        // 적용 기록은 마이크로초로 자른 시각으로 판정한다 — 그 시각에 끝나는 초안은 이미 만료다.
        stored(draft(ProductDraftStatus.READY, NOW.truncatedTo(ChronoUnit.MICROS), List.of(), null));
        assertCode(() -> processor(true).markApplied(5L, 77L, 300L, HASH), ProductDraftErrorCode.DRAFT_EXPIRED);
        verify(port, never()).updateApplication(any());

        stored(ready());
        doThrow(new ObjectOptimisticLockingFailureException("ProductDraftEntity", 5L)).when(port).updateApplication(any());
        assertCode(() -> processor(true).markApplied(5L, 77L, 300L, HASH), ProductDraftErrorCode.DRAFT_BUSY);
    }

    @Test
    @DisplayName("적용 기록은 상품 등록 트랜잭션 안에서만 부른다(MANDATORY), 판정 · 다시 읽기는 읽기 전용이다")
    void transactions() throws NoSuchMethodException {
        assertThat(ProductDraftApplyProcessor.class.getMethod("markApplied", long.class, long.class, long.class, String.class)
            .getAnnotation(Transactional.class).propagation()).isEqualTo(Propagation.MANDATORY);
        assertThat(ProductDraftApplyProcessor.class.getMethod("prepare", long.class, int.class, Set.class, int.class)
            .getAnnotation(Transactional.class).readOnly()).isTrue();
        assertThat(ProductDraftApplyProcessor.class.getMethod("markApplied", long.class, int.class, long.class, long.class, String.class)
            .getAnnotation(Transactional.class).propagation()).isEqualTo(Propagation.MANDATORY);
        assertThat(ProductDraftApplyProcessor.class.getMethod("current", long.class, int.class).getAnnotation(Transactional.class).readOnly()).isTrue();
    }
}
