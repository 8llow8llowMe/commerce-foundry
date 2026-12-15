package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.ValidatedImage;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageStageProcessor.StagedImage;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * #678 D5 한 상품의 승인 원본을 취득 검증({@link Cafe24ManagedImageFetchValidator})한 뒤 관리 키로 준비({@link Cafe24ManagedImageStageProcessor})한다.
 *
 * <p>같은 원본은 처음 나온 순서로 한 번만 처리한다. 한 원본의 거절은 그 원본만 실패로 남기고 다음 원본을 계속 처리한다.
 * 관리 키는 검증 바이트로 정해지므로 다시 실행해도 같은 키를 대조할 뿐 기존 객체를 덮어쓰지 않는다.
 * 결과는 원본별 객체 대조 근거다. 상품별 원본 → 키 승인, 본문 치환, 상품 저장과 실행 경로 연결은 이 단계가 하지 않는다.
 */
final class Cafe24ManagedImageTransferProcessor {

    private final Cafe24ManagedImageFetchValidator fetcher;
    private final Cafe24ManagedImageStageProcessor stager;

    Cafe24ManagedImageTransferProcessor(Cafe24ManagedImageFetchValidator fetcher, Cafe24ManagedImageStageProcessor stager) {
        this.fetcher = Objects.requireNonNull(fetcher);
        this.stager = Objects.requireNonNull(stager);
    }

    Transfer transfer(List<String> sources) {
        if (sources == null || sources.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("D5 원본 목록과 각 원본은 비어 있을 수 없습니다.");
        }
        var staged = new LinkedHashMap<String, StagedImage>();
        var failed = new LinkedHashMap<String, Failure>();
        for (String source : new LinkedHashSet<>(sources)) {
            ValidatedImage image;
            try {
                image = fetcher.fetch(source);
            } catch (Cafe24ManagedImageFetchValidator.Rejected rejection) {
                failed.put(source, new Failure(Step.FETCH, rejection.reason().name()));
                continue;
            }
            try {
                staged.put(source, stager.stage(image));
            } catch (Cafe24ManagedImageStageProcessor.Rejected rejection) {
                failed.put(source, new Failure(Step.STAGE, rejection.reason().name()));
            }
        }
        return new Transfer(staged, failed);
    }

    enum Step {
        FETCH, STAGE
    }

    /** 실패한 단계와 그 단계의 고정 사유 이름. 원본 주소나 원인 메시지는 담지 않는다. */
    record Failure(Step step, String reason) {
    }

    /** 원본 → 준비 결과와 원본 → 실패. 둘 다 입력에서 처음 나온 순서를 유지한다. */
    record Transfer(Map<String, StagedImage> staged, Map<String, Failure> failed) {

        Transfer {
            staged = Collections.unmodifiableMap(new LinkedHashMap<>(staged));
            failed = Collections.unmodifiableMap(new LinkedHashMap<>(failed));
        }

        @Override
        public String toString() {
            return "Transfer[staged=" + staged.size() + ", failed=" + failed.size() + "]";
        }
    }
}
