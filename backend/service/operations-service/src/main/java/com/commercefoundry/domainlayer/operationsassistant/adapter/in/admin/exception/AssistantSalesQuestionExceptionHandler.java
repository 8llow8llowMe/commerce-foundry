package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller.AssistantSalesQuestionAdminController;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 운영 비서 어드민 오류. 모든 응답은 고정 문구와 {@code no-store} 이고 예외 원문 · 작업 종류 같은 내부 정보를 싣지 않는다. 권한 거부는 보안 advice 가 답한다. */
@RestControllerAdvice(assignableTypes = AssistantSalesQuestionAdminController.class)
public class AssistantSalesQuestionExceptionHandler {

    @ExceptionHandler(AssistantSalesQuestionException.class)
    public ResponseEntity<Response<Void>> handleQuestion(AssistantSalesQuestionException exception) {
        return failure(exception.getErrorCode());
    }

    /** 저장소 · 트랜잭션 실패. 접수(POST)는 503 {@code OPERATIONS_ASSISTANT_503}(같은 요청 키로 재시도 안내), 조회(GET)는 기존 503 {@code OPERATIONS_ASSISTANT_501} 이다. */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<Response<Void>> handleStorageFailure(HttpServletRequest request) {
        return failure(HttpMethod.POST.matches(request.getMethod())
            ? AssistantSalesQuestionErrorCode.SUBMISSION_STORAGE_UNAVAILABLE : AssistantSalesQuestionErrorCode.READ_UNAVAILABLE);
    }

    /**
     * 접수 중 작업 엔진 거절. 처리기 미등록({@code UNKNOWN_JOB_TYPE}) · 입력 크기 초과 등은 503 {@code OPERATIONS_ASSISTANT_502} 다.
     * 동시 등록 유니크 충돌은 Facade 가 이긴 활성 작업을 다시 읽어 재요청 · 409 로 답하고, 그 사이 승자가 끝나 남은 충돌만 503 {@code OPERATIONS_ASSISTANT_503} 이다.
     * 작업 종류 이름이 담긴 원문을 내보내지 않는다.
     */
    @ExceptionHandler(JobException.class)
    public ResponseEntity<Response<Void>> handleJob(JobException exception) {
        return failure(exception.getErrorCode() == JobErrorCode.JOB_DEDUP_CONFLICT
            ? AssistantSalesQuestionErrorCode.SUBMISSION_STORAGE_UNAVAILABLE : AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE);
    }

    /** 깨진 JSON · 문자열이 아닌 칸. 본문 형식 오류와 같은 코드로 답한다. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> handleUnreadableBody() {
        return failure(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT);
    }

    private static ResponseEntity<Response<Void>> failure(AssistantSalesQuestionErrorCode error) {
        return ResponseEntity.status(error.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }
}
