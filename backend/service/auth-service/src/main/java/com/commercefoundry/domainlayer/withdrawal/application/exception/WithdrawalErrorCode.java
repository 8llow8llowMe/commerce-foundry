package com.commercefoundry.domainlayer.withdrawal.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 회원 탈퇴 오류 코드 ({@code coding-conventions.md} §8, #884). 접두어는 서비스 단위 {@code AUTH_} 다.
 *
 * <p>회원이 없거나 활성 고객이 아니면 member 컨텍스트의 {@code AUTH_003}(404)이 그대로 올라간다 — 같은 서비스 · 같은 코드 공간이라 번역하지 않는다
 * ({@code architecture-guide.md} §3 컨텍스트 간 의존).
 */
@Getter
@RequiredArgsConstructor
public enum WithdrawalErrorCode {

    /**
     * 탈퇴 가능 여부를 정할 주문 · 클레임 사실을 order-service 에서 받지 못했다 — 타임아웃 · 연결 실패 · 서킷 오픈 · 5xx · 모든 4xx · 실패 봉투 · 응답 계약 위반.
     * 관측 불가를 0 건 · 탈퇴 가능으로 바꾸지 않는다.
     */
    WITHDRAWAL_CHECK_UNAVAILABLE("AUTH_065", "지금은 탈퇴 가능 여부를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 탈퇴 실행이 꺼져 있다({@code auth.withdrawal.enabled=false}). 아무것도 읽거나 쓰지 않았다. */
    WITHDRAWAL_DISABLED("AUTH_071", "지금은 회원 탈퇴를 사용할 수 없습니다. 고객센터로 문의해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 끝나지 않은 주문 · 클레임 · 환불이 있다. 오류 응답은 본문을 싣지 않으므로 사유는 미리보기를 다시 불러 보여 준다. */
    WITHDRAWAL_BLOCKED("AUTH_072", "아직 끝나지 않은 주문이나 취소 · 반품 · 환불이 있어 탈퇴할 수 없습니다. 주문 내역을 확인해 주세요.", HttpStatus.CONFLICT),
    /** 간편 로그인 전용 회원이 최근 로그인을 증명하지 못했다 — 오래됨 · 없음 · 남의 토큰 · 이미 회전한 토큰. 어느 쪽인지 나누지 않는다. */
    RECENT_LOGIN_REQUIRED("AUTH_073", "본인 확인이 필요합니다. 간편 로그인으로 다시 로그인한 뒤 바로 시도해 주세요.", HttpStatus.BAD_REQUEST),
    /** 같은 회원의 다른 변경과 겹쳐 잠금 대기 · 교착 · 시간 초과로 되돌렸다. 롤백이 확실할 때만 쓴다 — 커밋 결과를 모르면 이 코드로 답하지 않는다. */
    WITHDRAWAL_BUSY("AUTH_074", "회원님의 다른 변경을 처리하고 있습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.CONFLICT),
    /** 커밋하는 중에 실패해 탈퇴했는지 알 수 없다. 공통 500 문구("다시 시도")로 답하면 이미 탈퇴한 회원을 헤매게 하므로 따로 둔다. */
    WITHDRAWAL_RESULT_UNKNOWN("AUTH_075", "탈퇴가 처리됐는지 확인하지 못했습니다. 다시 로그인해 확인해 주세요.", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
