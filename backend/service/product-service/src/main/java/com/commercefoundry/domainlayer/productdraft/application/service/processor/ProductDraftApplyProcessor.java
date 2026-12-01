package com.commercefoundry.domainlayer.productdraft.application.service.processor;

import com.commercefoundry.domainlayer.productdraft.application.exception.ProductDraftErrorCode;
import com.commercefoundry.domainlayer.productdraft.application.exception.ProductDraftException;
import com.commercefoundry.domainlayer.productdraft.application.port.out.ProductDraftRepositoryPort;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraft;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus;
import com.commercefoundry.global.properties.ProductDraftProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * AI 상품 초안의 상품 적용 판정 · 기록 (#359 C2). 상품 등록은 product 컨텍스트가 하고, 이 Processor 는 그 Facade 가 불러 초안 쪽 판정과 상태 전이만 맡는다
 * ({@code architecture-guide.md} §3 컨텍스트 간 의존 — product → productdraft 한 방향).
 *
 * <p>적용 기록({@link #markApplied})은 상품 등록 트랜잭션의 <b>첫 쓰기</b>다 — 검토 대기({@code READY}) → 적용({@code APPLIED}) 전이와 상품 INSERT 가 함께 커밋되거나
 * 함께 롤백된다. 같은 초안의 동시 적용은 행의 {@code @Version} 이 하나만 통과시킨다(늦은 쪽은 앞 트랜잭션의 행 잠금을 기다린 뒤 낙관적 락으로 진다).
 */
@Component
@RequiredArgsConstructor
public class ProductDraftApplyProcessor {

    private final ProductDraftRepositoryPort productDraftRepositoryPort;
    private final ProductDraftProperties productDraftProperties;
    private final Clock clock;

    /**
     * 적용 전 판정 — 외부 복사 전에 끝낸다. 이미 적용한 초안은 그대로 돌려준다(호출한 쪽이 {@link #requireSameRequest} 로 재생 · 409 를 가른다).
     * 기능 닫힘 {@code 050}(400) · 없음 {@code 001}(404) · 만료 {@code 022} · 검토 대기 아님 {@code 060}(409) · 미확인 속성 {@code 062} · 대체 텍스트 수 {@code 063}(400).
     *
     * @param expectedGenerationNo 운영자가 검토한 회차. 현재 회차와 다르면 064(409)
     * @param confirmedFacts 운영자가 확인했다고 체크한 속성 코드
     * @param altTextCount 보낸 대체 텍스트 수 — 초안 이미지 수와 같아야 한다
     */
    @Transactional(readOnly = true)
    public ProductDraft prepare(long draftId, int expectedGenerationNo, Set<String> confirmedFacts, int altTextCount) {
        ProductDraft draft = judge(requireGeneration(findForApply(draftId), expectedGenerationNo), confirmedFacts);
        if (draft.status() == ProductDraftStatus.APPLIED) {
            return draft;
        }
        if (altTextCount != draft.images().size()) {
            throw new ProductDraftException(ProductDraftErrorCode.APPLY_IMAGE_ALT_MISMATCH);
        }
        if (!draft.imagesPinned()) {
            throw new ProductDraftException(ProductDraftErrorCode.GENERATION_SOURCE_MISSING);
        }
        return draft;
    }

    /**
     * 기존 상품 적용 전 판정 (#797) — 상태와 확인 속성을 검사한다. 회차 · 이미지 조건은 새 상품 적용에서만 검사한다.
     *
     * @param confirmedFacts 운영자가 확인했다고 체크한 속성 코드
     */
    @Transactional(readOnly = true)
    public ProductDraft prepareForProduct(long draftId, Set<String> confirmedFacts) {
        return judge(findForApply(draftId), confirmedFacts);
    }

    private ProductDraft findForApply(long draftId) {
        if (!productDraftProperties.generationEnabled()) {
            throw new ProductDraftException(ProductDraftErrorCode.GENERATION_START_DISABLED);
        }
        return find(draftId);
    }

    /** 이미 적용(그대로 반환) → 만료 022 → 검토 대기 아님 060 → 미확인 속성 062. */
    private ProductDraft judge(ProductDraft draft, Set<String> confirmedFacts) {
        Instant now = clock.instant();
        ProductDraftStatus status = draft.statusAt(now);
        if (status == ProductDraftStatus.APPLIED) {
            return draft;
        }
        if (status == ProductDraftStatus.EXPIRED) {
            throw new ProductDraftException(ProductDraftErrorCode.DRAFT_EXPIRED);
        }
        if (status != ProductDraftStatus.READY || draft.candidate() == null) {
            throw new ProductDraftException(ProductDraftErrorCode.APPLY_NOT_READY);
        }
        if (!draft.unconfirmedFactsExcept(confirmedFacts).isEmpty()) {
            throw new ProductDraftException(ProductDraftErrorCode.APPLY_FACTS_UNCONFIRMED);
        }
        return draft;
    }

    /**
     * 적용 기록 — 상품 등록 트랜잭션 안에서 첫 쓰기로 부른다. DB 에서 다시 읽어 회차가 다르면 {@code 064}다. 같은 회차가 그 사이 적용 · 동시 변경이면
     * {@code 025}, 거절 등 검토 대기가 아니면
     * {@code 060}, 만료는 {@code 022}(409)이고 트랜잭션은 롤백된다(상품도 생기지 않는다).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProductDraft markApplied(long draftId, int expectedGenerationNo, long productId, long memberId, String requestHash) {
        return markApplied(requireGeneration(find(draftId), expectedGenerationNo), productId, memberId, requestHash);
    }

    /** 기존 상품 적용의 첫 쓰기 (#797). */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProductDraft markApplied(long draftId, long productId, long memberId, String requestHash) {
        return markApplied(find(draftId), productId, memberId, requestHash);
    }

    private ProductDraft markApplied(ProductDraft draft, long productId, long memberId, String requestHash) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        ProductDraftStatus status = draft.statusAt(now);
        if (status == ProductDraftStatus.APPLIED) {
            throw new ProductDraftException(ProductDraftErrorCode.DRAFT_BUSY);
        }
        if (status == ProductDraftStatus.EXPIRED) {
            throw new ProductDraftException(ProductDraftErrorCode.DRAFT_EXPIRED);
        }
        if (status != ProductDraftStatus.READY || draft.candidate() == null) {
            throw new ProductDraftException(ProductDraftErrorCode.APPLY_NOT_READY);
        }
        ProductDraft applied = draft.apply(productId, memberId, requestHash, now);
        try {
            productDraftRepositoryPort.updateApplication(applied);
        } catch (OptimisticLockingFailureException exception) {
            throw new ProductDraftException(ProductDraftErrorCode.DRAFT_BUSY, exception);
        }
        return applied;
    }

    /** 실패 뒤 다시 읽기 — 동시 적용이 먼저 커밋했는지 본다. 없으면 {@code 001}(404). */
    @Transactional(readOnly = true)
    public ProductDraft current(long draftId) {
        return find(draftId);
    }

    /** 새 상품 적용 경합 후 재조회 — 다른 회차의 적용 결과를 재생하지 않는다. */
    @Transactional(readOnly = true)
    public ProductDraft current(long draftId, int expectedGenerationNo) {
        return requireGeneration(find(draftId), expectedGenerationNo);
    }

    private static ProductDraft requireGeneration(ProductDraft draft, int expectedGenerationNo) {
        if (draft.generation().generationNo() != expectedGenerationNo) {
            throw new ProductDraftException(ProductDraftErrorCode.APPLY_GENERATION_MISMATCH);
        }
        return draft;
    }

    /** 적용한 초안의 재시도 판정 — 같은 검토 값이면 그대로 두고, 다르면 {@code 061}(409)이다. */
    public void requireSameRequest(ProductDraft applied, String requestHash) {
        if (applied.application() == null || !applied.application().sameRequest(requestHash)) {
            throw new ProductDraftException(ProductDraftErrorCode.APPLY_CONFLICT);
        }
    }

    private ProductDraft find(long draftId) {
        return productDraftRepositoryPort.findById(draftId).orElseThrow(() -> new ProductDraftException(ProductDraftErrorCode.NOT_FOUND_DRAFT));
    }
}
