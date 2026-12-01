package com.commercefoundry.domainlayer.reorderexplanation.application.port.out;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import java.util.Optional;

public interface ReorderExplanationInputPort {

    Optional<ReorderExplanationInput> find(ReorderExplanationInput.Key key);

    /** 같은 기본키가 이미 저장된 경우 DuplicateKey를 던진다. */
    void insert(ReorderExplanationInput input);

    final class DuplicateKey extends RuntimeException {

        public DuplicateKey() {
            super("재주문 설명 입력 기본키 경합");
        }
    }
}
