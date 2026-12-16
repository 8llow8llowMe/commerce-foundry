package com.commercefoundry.domainlayer.withdrawal.application.service;

import com.commercefoundry.domainlayer.member.application.service.processor.MemberWithdrawalProcessor;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.presenter.WithdrawalWebPresenter;
import com.commercefoundry.domainlayer.withdrawal.application.port.in.WithdrawalWebUseCase;
import com.commercefoundry.domainlayer.withdrawal.application.service.processor.WithdrawalPreviewProcessor;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 고객 회원 탈퇴 (#884). 지금은 미리보기(BE-3a)만 있고 실행은 BE-3b 다.
 *
 * <p>회원 확인과 간편 로그인 제공자는 member 컨텍스트의 {@link MemberWithdrawalProcessor} 로만 받는다 — 다른 컨텍스트의 포트 · 리포지토리를 직접 부르지 않는다
 * ({@code architecture-guide.md} §3). 회원이 없거나 활성 고객이 아니면 그 Processor 의 {@code AUTH_003}(404)이 번역 없이 올라가고 order-service 를 부르지 않는다.
 */
@Service
@RequiredArgsConstructor
public class WithdrawalWebFacade implements WithdrawalWebUseCase {

    private final MemberWithdrawalProcessor memberWithdrawalProcessor;
    private final WithdrawalPreviewProcessor withdrawalPreviewProcessor;
    private final WithdrawalWebPresenter withdrawalWebPresenter;

    /**
     * 트랜잭션을 여기 걸지 않는다 — order-service Feign 호출이 섞여 있어, 걸면 DB 커넥션을 쥔 채 원격 응답(최대 read timeout)을 기다린다
     * ({@code architecture-guide.md} §3 Facade). 회원 읽기는 {@link MemberWithdrawalProcessor} 의 짧은 읽기 트랜잭션에서 끝나고, 원격 호출은 그 밖이다.
     */
    @Override
    public WithdrawalPreviewResponse getMyWithdrawalPreview(long memberId) {
        List<SocialProvider> socialProviders = memberWithdrawalProcessor.getActiveCustomerSocialProviders(memberId);
        return withdrawalWebPresenter.toPreviewResponse(withdrawalPreviewProcessor.preview(memberId, socialProviders));
    }
}
