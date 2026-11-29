package com.commercefoundry.domainlayer.settlement.application.service.processor;

import com.commercefoundry.security.audit.AdminAuditLog;
import org.springframework.stereotype.Component;

/**
 * 어드민 정산 행위 감사 ({@code security-guide.md} §11-4). DB 싱크가 없어 공통 로그 유틸을 직접 쓴다 — order-service 의 {@code OrderAdminAuditProcessor} 와 같은 방식이다.
 * Facade 가 업무 결과가 정해진 뒤(트랜잭션 밖) 부른다. 해소 사유(자유 입력) · 금액 · 결제키 · 실패 원인은 받지도 싣지도 않는다 — 대상은 불일치 아이디뿐이다.
 */
@Component
public class SettlementAdminAuditProcessor {

    /** 컨트롤러 {@code @AdminAudited(action)} 과 같은 값이다 (시험이 맞춘다). */
    public static final String MISMATCH_RESOLVE = "SETTLEMENT_MISMATCH_RESOLVE";

    /** 불일치 직접 해소 — 실패(404 · 409)도 {@code false} 로 남긴다. 대상 종류는 {@code AdminAuditLog} 규칙(소문자 · 숫자 · 하이픈)대로 {@code settlement-mismatch} 다. */
    public void mismatchResolved(long adminMemberId, long mismatchId, boolean succeeded) {
        AdminAuditLog.write(MISMATCH_RESOLVE, adminMemberId, AdminAuditLog.target("settlement-mismatch", mismatchId), succeeded);
    }
}
