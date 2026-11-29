package com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileErrorCode;
import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.settlementreconcile")
public class SettlementReconcileExceptionHandler {
    @ExceptionHandler(SettlementReconcileException.class)
    public ResponseEntity<Response<Void>> handle(SettlementReconcileException exception) {
        var code = exception.getErrorCode();
        return ResponseEntity.status(code.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(code.getCode(), code.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Response<Void>> handleValidation(MethodArgumentNotValidException exception) {
        return ValidationErrorSupport.toResponse(exception, SettlementReconcileErrorCode.INVALID_REQUEST.getCode());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> handleUnreadable(HttpMessageNotReadableException exception) {
        return ValidationErrorSupport.toResponse(exception, SettlementReconcileErrorCode.INVALID_REQUEST.getCode());
    }

    /**
     * 작업 엔진 예외는 여기서만 번역한다(H8). 같은 묶음이 동시에 등록되면 PostgreSQL 이 트랜잭션을 중단시켜 같은 요청 안에서 기존 작업을 다시 읽을 수 없다 —
     * 409 로 알리고 다시 누르면 먼저 만든 작업을 받는다. 그 밖의 등록 오류(핸들러 없음 · 입력 크기)는 이 기능에서 정상 입력으로는 나오지 않아 일시 장애로 본다.
     */
    @ExceptionHandler(JobException.class)
    public ResponseEntity<Response<Void>> handleJob(JobException exception) {
        var code = switch (exception.getErrorCode()) {
            case JOB_DEDUP_CONFLICT -> SettlementReconcileErrorCode.REQUEST_CONFLICT;
            default -> SettlementReconcileErrorCode.REGISTRATION_UNAVAILABLE;
        };
        return handle(new SettlementReconcileException(code));
    }
}
