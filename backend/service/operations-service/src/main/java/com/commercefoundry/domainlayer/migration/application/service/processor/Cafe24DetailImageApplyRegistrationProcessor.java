package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class Cafe24DetailImageApplyRegistrationProcessor {

    public static final String AUDIT_ACTION = "CAFE24_DETAIL_IMAGE_APPLY_REGISTER";

    private final Cafe24DetailImageProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;

    public void requireAcceptable(Cafe24DetailImageApplyRegisterCommand command) {
        if (command.memberId() < 1 || command.transferJobId() < 1 || command.requestKey() == null || !isSelection(command.sourceSha256s())) {
            throw new MigrationException(MigrationErrorCode.INVALID_REQUEST);
        }
        if (!properties.enabled()) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_DISABLED);
        }
    }

    /** 빈 목록을 "전부"로 읽지 않는다. */
    private static boolean isSelection(List<String> sourceSha256s) {
        return sourceSha256s != null && !sourceSha256s.isEmpty() && new HashSet<>(sourceSha256s).size() == sourceSha256s.size();
    }

    /**
     * 취득 결과의 (원본 해시, 관리 키) 중 고른 것만 승인으로 고정한다. 순서는 보낸 순서가 아니라 취득 결과의 순서라 같은 선택은 늘 같은 입력이 된다.
     * 멱등 키는 상품이다. 같은 상품의 활성 반영 작업은 하나뿐이다.
     *
     * @param transfer 성공한 취득 작업의 결과. 없는 작업 · 다른 종류 · 끝나지 않았거나 실패한 작업은 모두 비어 있다
     */
    public JobRequest prepare(Cafe24DetailImageApplyRegisterCommand command, Optional<JobSucceededResult> transfer) {
        var result = Cafe24DetailImageTransferResult.read(mapper,
            transfer.orElseThrow(() -> new MigrationException(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_NOT_FOUND)).resultJson());
        if (result.staged().isEmpty()) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_NOTHING_TO_APPLY);
        }
        Set<String> selected = new HashSet<>(command.sourceSha256s());
        var approvals = result.approvals().stream().filter(approval -> selected.contains(approval.sourceSha256())).toList();
        if (approvals.size() != selected.size()) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_SELECTION_NOT_STAGED);
        }
        // 취득 뒤 설정을 줄인 경우다. 반영 실행 상한은 max-sources 건을 기준으로 계산했다.
        if (approvals.size() > properties.maxSources()) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_RESULT_INVALID);
        }
        if (properties.stagingExpired(result.stagedAt(), clock.instant())) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED);
        }
        long productId = Long.parseLong(result.productId());
        var payload = new Cafe24DetailImageApplyJobPayload(command.memberId(), productId, command.transferJobId(),
            Cafe24DetailImageTransferRegistrationProcessor.sha256(command.requestKey()), result.stagedAt(), approvals);
        return new JobRequest(Cafe24DetailImageApplyJobProcessor.TYPE, mapper.writeValueAsString(payload),
            "cafe24-detail-image-apply:" + productId, command.memberId(), 0, null);
    }

    /** 돌려받은 활성 작업이 이 요청의 재전송이 아니면 거절한다. 같은 요청자 · 같은 키로 내용만 바꾼 요청은 따로 알린다. */
    public void requireSameRequest(Job job, JobRequest prepared) {
        var existing = Cafe24DetailImageApplyJobPayload.read(mapper, job.payloadJson());
        var requested = Cafe24DetailImageApplyJobPayload.read(mapper, prepared.payloadJson());
        if (existing.equals(requested)) {
            return;
        }
        boolean sameKey = existing.memberId() == requested.memberId() && existing.requestKeySha256().equals(requested.requestKeySha256());
        throw new MigrationException(sameKey ? MigrationErrorCode.DETAIL_IMAGE_APPLY_REQUEST_CHANGED : MigrationErrorCode.DETAIL_IMAGE_APPLY_IN_PROGRESS);
    }

    /** @param jobId 등록하거나 돌려준 반영 작업. 거절이면 null 이고 대상에는 요청한 취득 작업을 남긴다 */
    public void registered(Cafe24DetailImageApplyRegisterCommand command, Long jobId) {
        String target = jobId == null ? AdminAuditLog.target("transfer-job", command.transferJobId()) : AdminAuditLog.target("job", jobId);
        AdminAuditLog.write(AUDIT_ACTION, command.memberId(), target, jobId != null);
    }
}
