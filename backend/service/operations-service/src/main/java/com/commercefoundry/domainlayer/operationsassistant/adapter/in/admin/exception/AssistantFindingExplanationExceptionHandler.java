package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller.AssistantFindingExplanationAdminController;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 탐지 결과 설명 어드민 오류. 모든 응답은 고정 문구와 {@code no-store} 이고 예외 원문을 싣지 않는다. 권한 거부는 보안 advice 가 답한다.
 * 조회 장애 코드가 목록과 달라 {@link AssistantFindingExceptionHandler} 와 따로 둔다.
 */
@RestControllerAdvice(assignableTypes = AssistantFindingExplanationAdminController.class)
public class AssistantFindingExplanationExceptionHandler {

    @ExceptionHandler(AssistantFindingException.class)
    public ResponseEntity<Response<Void>> handleExplanation(AssistantFindingException exception) {
        return failure(exception.getErrorCode());
    }

    /** 저장소 · 트랜잭션 실패. 접수(POST)는 같은 요청 키로 다시 시도할 수 있는 503 {@code ASSISTANT_FINDING_503}, 조회는 503 {@code ASSISTANT_FINDING_504} 다. */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<Response<Void>> handleStorageFailure(HttpServletRequest request) {
        return failure(HttpMethod.POST.matches(request.getMethod())
            ? AssistantFindingErrorCode.EXPLANATION_STORAGE_UNAVAILABLE : AssistantFindingErrorCode.EXPLANATION_READ_UNAVAILABLE);
    }

    /** 접수 중 작업 엔진 거절. 동시 등록에서 이긴 작업이 그 사이 끝나 남은 충돌만 같은 키로 다시 시도하게 하고, 그 밖은 접수 불가다. */
    @ExceptionHandler(JobException.class)
    public ResponseEntity<Response<Void>> handleJob(JobException exception) {
        return failure(exception.getErrorCode() == JobErrorCode.JOB_DEDUP_CONFLICT
            ? AssistantFindingErrorCode.EXPLANATION_STORAGE_UNAVAILABLE : AssistantFindingErrorCode.EXPLANATION_UNAVAILABLE);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> handleUnreadableBody() {
        return failure(AssistantFindingErrorCode.INVALID_EXPLANATION_TYPE);
    }

    private static ResponseEntity<Response<Void>> failure(AssistantFindingErrorCode error) {
        return ResponseEntity.status(error.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }
}
