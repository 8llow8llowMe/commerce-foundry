package com.commercefoundry.domainlayer.withdrawal.application.info;

import com.commercefoundry.domainlayer.withdrawal.domain.model.WithdrawalBlocker;
import java.util.List;

/**
 * 탈퇴 가능 여부 미리보기 (#884 BE-3a).
 *
 * @param withdrawable 막는 사유가 하나도 없을 때만 true
 * @param blockers 0 건이 아닌 막는 사유만, {@link WithdrawalBlocker} 선언 순서
 * @param socialProviders 연결된 간편 로그인 제공자 이름(소문자 — `/social-accounts` 의 providers 와 같은 표기), 제공자 선언 순서
 */
public record WithdrawalPreviewInfo(boolean withdrawable, List<Blocker> blockers, List<String> socialProviders) {

    public WithdrawalPreviewInfo {
        blockers = List.copyOf(blockers);
        socialProviders = List.copyOf(socialProviders);
    }

    /** 막는 사유 하나와 그 건수(1 이상). */
    public record Blocker(WithdrawalBlocker code, long count) {
    }
}
