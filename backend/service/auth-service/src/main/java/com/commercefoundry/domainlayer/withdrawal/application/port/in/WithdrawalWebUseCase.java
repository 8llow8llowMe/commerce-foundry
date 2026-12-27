package com.commercefoundry.domainlayer.withdrawal.application.port.in;

import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalResponse;
import java.time.Instant;

/** 고객 회원 탈퇴 (#884). 회원은 access 토큰의 memberId 로만 정한다. */
public interface WithdrawalWebUseCase {

    /** 지금 탈퇴할 수 있는지와 막는 사유 · 연결된 간편 로그인 제공자. 아무것도 바꾸지 않는다. */
    WithdrawalPreviewResponse getMyWithdrawalPreview(long memberId);

    /**
     * 본인을 다시 확인하고 탈퇴시킨다. 되돌릴 수 없다.
     *
     * @param accessIssuedAt  이 요청의 access 토큰 {@code iat}
     * @param tokenId         이 요청의 access 토큰 {@code jti}
     * @param currentPassword 비밀번호를 쓰는 계정의 재확인 값. 없으면 null
     * @param refreshToken    간편 로그인 전용 계정의 재확인 값. 없으면 null
     */
    WithdrawalResponse withdraw(long memberId, Instant accessIssuedAt, String tokenId, String currentPassword, String refreshToken);
}
