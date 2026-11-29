package com.commercefoundry.domainlayer.settlement.application.command;

/**
 * 어드민 불일치 직접 해소 입력 (#219 PR3b).
 *
 * @param mismatchId 닫을 불일치 아이디
 * @param adminMemberId 닫는 관리자 회원 아이디 — 토큰에서만 온다(본문으로 받지 않는다)
 * @param reason 운영자가 적은 사유(앞뒤 공백 제거 · 1~500자). 자유 입력이라 주문번호 · 개인정보가 섞일 수 있어 로그 · {@link #toString()} 에 쓰지 않는다
 */
public record SettlementMismatchResolveCommand(long mismatchId, long adminMemberId, String reason) {

    /** 사유 원문을 로그에 남기지 않는다. */
    @Override
    public String toString() {
        return "SettlementMismatchResolveCommand[mismatchId=%d, adminMemberId=%d]".formatted(mismatchId, adminMemberId);
    }
}
