package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24DetailImageApplyJobInfo;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24DetailImageTransferJobInfo;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24DetailImageApplyOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.MissingNode;

/** 저장된 작업 행에서 운영자가 볼 값만 꺼낸다. 읽지 못한 칸은 비우고 실패로 만들지 않는다. 형식 검사는 작업의 등록 · 실행이 한다. */
@Component
@RequiredArgsConstructor
public class Cafe24DetailImageJobSummaryProcessor {

    private final ObjectMapper mapper;

    public Cafe24DetailImageTransferJobInfo summarizeTransfer(Job job) {
        return new Cafe24DetailImageTransferJobInfo(job.id(), idOf(read(job.payloadJson()).path("productId")));
    }

    public Cafe24DetailImageApplyJobInfo summarizeApply(Job job) {
        JsonNode payload = read(job.payloadJson());
        JsonNode approvals = payload.path("approvals");
        JsonNode result = read(job.resultJson());
        Cafe24DetailImageApplyOutcome outcome = job.status() == JobStatus.SUCCEEDED ? outcomeOf(result) : null;
        return new Cafe24DetailImageApplyJobInfo(job.id(), idOf(payload.path("productId")), idOf(payload.path("transferJobId")),
            approvals.isArray() ? approvals.size() : null, outcome, replacedImagesOf(outcome, result));
    }

    /** 2 는 {@code replacedImages} 가 없던 형식이다. 바뀐 참조 수로 구분하는 것은 같다. */
    private static Cafe24DetailImageApplyOutcome outcomeOf(JsonNode result) {
        Long schemaVersion = countOf(result.path("schemaVersion"));
        Long replaced = countOf(result.path("replaced"));
        if (schemaVersion == null || schemaVersion < 2 || schemaVersion > Cafe24DetailImageApplyResult.SCHEMA_VERSION || replaced == null) {
            return Cafe24DetailImageApplyOutcome.UNKNOWN;
        }
        return replaced == 0 ? Cafe24DetailImageApplyOutcome.NO_NEW_REPLACEMENT : Cafe24DetailImageApplyOutcome.REPLACED;
    }

    private static Long replacedImagesOf(Cafe24DetailImageApplyOutcome outcome, JsonNode result) {
        return switch (outcome) {
            case REPLACED -> countOf(result.path("replacedImages"));
            // 바뀐 참조가 없으면 바뀐 이미지도 없다.
            case NO_NEW_REPLACEMENT -> 0L;
            case UNKNOWN -> null;
            case null -> null;
        };
    }

    private JsonNode read(String json) {
        if (json == null) {
            return MissingNode.getInstance();
        }
        try {
            return mapper.readTree(json);
        } catch (JacksonException unreadable) {
            return MissingNode.getInstance();
        }
    }

    private static Long idOf(JsonNode value) {
        Long id = countOf(value);
        return id == null || id == 0 ? null : id;
    }

    private static Long countOf(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0 ? value.longValue() : null;
    }
}
