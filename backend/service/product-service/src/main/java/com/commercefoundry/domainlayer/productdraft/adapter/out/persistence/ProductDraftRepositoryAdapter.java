package com.commercefoundry.domainlayer.productdraft.adapter.out.persistence;

import com.commercefoundry.domainlayer.productdraft.adapter.out.persistence.entity.ProductDraftEntity;
import com.commercefoundry.domainlayer.productdraft.adapter.out.persistence.repository.ProductDraftGenerationGateRepository;
import com.commercefoundry.domainlayer.productdraft.adapter.out.persistence.repository.ProductDraftRepository;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 초안 저장. 운영자 입력은 {@code input_json} 한 칸에 이 클래스의 저장 모양({@link InputDocument})으로 둔다 — domain 이름을 바꿔도 저장된 JSON 이 깨지지 않게
 * 저장 모양을 따로 둔다. 매퍼는 서비스 Jackson 설정에 흔들리지 않게 자체 {@link JsonMapper}(Jackson 기본 — 모르는 필드 무시)를 쓴다.
 */
@Component
@RequiredArgsConstructor
public class ProductDraftRepositoryAdapter implements ProductDraftRepositoryPort {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** 단일 게이트 행 아이디 — 표 CHECK {@code id = 1} 과 같다. */
    private static final int GENERATION_GATE_ID = 1;
    /** 생성 자리를 차지하는 상태 — 회차를 시작한 생성 대기(등록 응답 반영 전) · 생성 중. */
    private static final List<ProductDraftStatus> GENERATION_SLOT_STATUSES = List.of(ProductDraftStatus.REQUESTED, ProductDraftStatus.GENERATING);

    private final ProductDraftRepository productDraftRepository;
    private final ProductDraftGenerationGateRepository productDraftGenerationGateRepository;

    @Override
    public Optional<ProductDraft> findById(long draftId) {
        return productDraftRepository.findById(draftId).map(ProductDraftRepositoryAdapter::toDomain);
    }

    @Override
    public ProductDraft insert(ProductDraft draft) {
        ProductDraftEntity entity = ProductDraftEntity.builder()
            .id(draft.id())
            .status(draft.status())
            .requestedByMemberId(draft.requestedByMemberId())
            .inputJson(writeInput(draft))
            .rejectedByMemberId(draft.rejectedByMemberId())
            .rejectedAt(draft.rejectedAt())
            .expiresAt(draft.expiresAt())
            .generationNo(draft.generation().generationNo())
            .generationRequestedByMemberId(draft.generation().requestedByMemberId())
            .generationRequestedAt(draft.generation().requestedAt())
            .inputHash(draft.generation().inputHash())
            .jobId(draft.generation().jobId())
            .build();
        return toDomain(productDraftRepository.save(entity));
    }

    @Override
    public void updateDecision(ProductDraft draft) {
        ProductDraftEntity entity = managed(draft.id());
        entity.decide(draft.status(), draft.rejectedByMemberId(), draft.rejectedAt());
        productDraftRepository.flush();
    }

    @Override
    public void updateGeneration(ProductDraft draft) {
        ProductDraftEntity entity = managed(draft.id());
        ProductDraftGeneration generation = draft.generation();
        entity.recordGeneration(draft.status(), generation.generationNo(), generation.requestedByMemberId(), generation.requestedAt(), generation.inputHash(),
            generation.jobId());
        productDraftRepository.flush();
    }

    @Override
    public void updateGenerationResult(ProductDraft draft) {
        String result = draft.candidate() == null ? null : JSON.writeValueAsString(draft.candidate());
        if (result != null && result.getBytes(StandardCharsets.UTF_8).length > 32 * 1024) {
            throw new IllegalStateException("초안 결과가 저장 상한을 넘었습니다.");
        }
        managed(draft.id()).recordGenerationResult(draft.status(), result, draft.failureCode());
        productDraftRepository.flush();
    }

    @Override
    public boolean lockGenerationGate() {
        return productDraftGenerationGateRepository.findByIdForUpdate(GENERATION_GATE_ID).isPresent();
    }

    @Override
    public long countGenerationSlots(Instant now, Instant since) {
        return productDraftRepository.countGenerationSlots(GENERATION_SLOT_STATUSES, now, since);
    }

    @Override
    public void updateApplication(ProductDraft draft) {
        ProductDraftApplication application = draft.application();
        if (application == null) {
            throw new IllegalStateException("적용 기록이 없는 초안입니다. draftId=" + draft.id());
        }
        managed(draft.id()).recordApplication(draft.status(), application.productId(), application.appliedByMemberId(), application.appliedAt(),
            application.requestHash());
        productDraftRepository.flush();
    }

    private ProductDraftEntity managed(long draftId) {
        return productDraftRepository.findById(draftId).orElseThrow(() -> new IllegalStateException("바꿀 초안이 없습니다. draftId=" + draftId));
    }

    private static ProductDraft toDomain(ProductDraftEntity entity) {
        InputDocument input = readInput(entity);
        ProductDraftGeneration generation = new ProductDraftGeneration(entity.getGenerationNo(), entity.getGenerationRequestedByMemberId(),
            entity.getGenerationRequestedAt(), entity.getInputHash(), entity.getJobId());
        return new ProductDraft(
            entity.getId(), entity.getStatus(), entity.getRequestedByMemberId(), input.facts().toDomain(),
            input.images().stream().map(ImageDocument::toDomain).toList(),
            entity.getRejectedByMemberId(), entity.getRejectedAt(), entity.getExpiresAt(), toDbPrecision(entity.getCreatedAt()), generation,
            readResult(entity), entity.getFailureCode(), readApplication(entity)
        );
    }

    private static ProductDraftApplication readApplication(ProductDraftEntity entity) {
        if (entity.getAppliedProductId() == null) {
            return null;
        }
        return new ProductDraftApplication(entity.getAppliedProductId(), entity.getAppliedByMemberId(), entity.getAppliedAt(), entity.getApplyRequestHash());
    }

    private static ProductDraftCandidate readResult(ProductDraftEntity entity) {
        if (entity.getResultJson() == null) {
            return null;
        }
        try {
            return JSON.readValue(entity.getResultJson(), ProductDraftCandidate.class);
        } catch (JacksonException exception) {
            throw new IllegalStateException("초안 결과를 읽을 수 없습니다. draftId=" + entity.getId());
        }
    }

    /**
     * 방금 INSERT 한 행의 생성 시각은 감사 리스너가 채운 나노초 값이다 — 조회 응답(DB timestamp(6))과 같게 마이크로초로 맞춘다.
     * PostgreSQL JDBC 드라이버는 나노초를 버리지 않고 마이크로초로 반올림(half-up)해 보내므로 같은 방식으로 맞춘다. 버리면 반올림된 행과 1µs 어긋난다.
     */
    private static Instant toDbPrecision(Instant instant) {
        return instant == null ? null : instant.plusNanos(500).truncatedTo(ChronoUnit.MICROS);
    }

    private static String writeInput(ProductDraft draft) {
        return JSON.writeValueAsString(new InputDocument(
            FactsDocument.of(draft.facts()), draft.images().stream().map(ImageDocument::of).toList()
        ));
    }

    /** 읽지 못하거나 사실 칸이 없으면 저장 데이터 오류다 — 원문을 메시지에 싣지 않는다. */
    private static InputDocument readInput(ProductDraftEntity entity) {
        InputDocument input;
        try {
            input = JSON.readValue(entity.getInputJson(), InputDocument.class);
        } catch (JacksonException exception) {
            throw new IllegalStateException("초안 입력을 읽을 수 없습니다. draftId=" + entity.getId() + ", cause=" + exception.getClass().getSimpleName());
        }
        if (input == null || input.facts() == null) {
            throw new IllegalStateException("초안 입력에 사실 칸이 없습니다. draftId=" + entity.getId());
        }
        return input;
    }

    /** {@code input_json} 의 저장 모양. 칸은 더하기만 한다 — 이름을 바꾸면 저장된 초안을 읽지 못한다. */
    record InputDocument(FactsDocument facts, List<ImageDocument> images) {

        InputDocument {
            images = images == null ? List.of() : images;
        }
    }

    record FactsDocument(
        String nameHint, Long categoryId, List<String> materials, List<String> careNotes, String measurementsNote, String origin,
        List<String> certifications, String tone, List<String> mustInclude, List<String> mustAvoid
    ) {

        static FactsDocument of(ProductDraftFacts facts) {
            return new FactsDocument(facts.nameHint(), facts.categoryId(), facts.materials(), facts.careNotes(), facts.measurementsNote(), facts.origin(),
                facts.certifications(), facts.tone(), facts.mustInclude(), facts.mustAvoid());
        }

        ProductDraftFacts toDomain() {
            return new ProductDraftFacts(nameHint, categoryId, materials, careNotes, measurementsNote, origin, certifications, tone, mustInclude, mustAvoid);
        }
    }

    /** @param source 고정한 원본(#359 PR-2a). 그 전에 저장한 초안에는 칸이 없어 null 이다 — 생성 internal 이 "입력 불가"({@code 043})로 거절한다 */
    record ImageDocument(String url, ProductDraftImageType imageType, Integer width, Integer height, SourceDocument source) {

        static ImageDocument of(ProductDraftImage image) {
            return new ImageDocument(image.url(), image.imageType(), image.width(), image.height(), SourceDocument.of(image.source()));
        }

        ProductDraftImage toDomain() {
            return new ProductDraftImage(url, imageType, width, height, source == null ? null : source.toDomain());
        }
    }

    /** 고정한 원본의 저장 모양. 이름은 Jackson 접근자 규칙에 흔들리지 않게 소문자 한 단어로 쓴다({@code etag}). */
    record SourceDocument(String key, String etag, long length, String contentType) {

        static SourceDocument of(ProductDraftImageSource source) {
            return source == null ? null : new SourceDocument(source.key(), source.eTag(), source.length(), source.contentType());
        }

        ProductDraftImageSource toDomain() {
            return new ProductDraftImageSource(key, etag, length, contentType);
        }

        @Override
        public String toString() {
            return "SourceDocument[redacted]";
        }
    }
}
