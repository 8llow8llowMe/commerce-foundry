package com.commercefoundry.domainlayer.withdrawal.application.port.in;

import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;

/** 고객 회원 탈퇴 (#884). 회원은 access 토큰의 memberId 로만 정한다. */
public interface WithdrawalWebUseCase {

    /** 지금 탈퇴할 수 있는지와 막는 사유 · 연결된 간편 로그인 제공자. 아무것도 바꾸지 않는다. */
    WithdrawalPreviewResponse getMyWithdrawalPreview(long memberId);
}
