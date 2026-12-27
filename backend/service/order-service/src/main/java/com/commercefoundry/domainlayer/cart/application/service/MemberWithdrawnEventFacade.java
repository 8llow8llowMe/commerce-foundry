package com.commercefoundry.domainlayer.cart.application.service;

import com.commercefoundry.domainlayer.cart.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.cart.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.domainlayer.cart.application.service.processor.MemberWithdrawalCartProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 삭제와 처리 기록을 한 트랜잭션으로 묶는다. 실패하면 모두 되돌아가고 컨슈머가 같은 이벤트를 다시 처리한다. */
@Service
@RequiredArgsConstructor
public class MemberWithdrawnEventFacade implements MemberWithdrawnEventUseCase {

    /** 장바구니를 고치는 다른 요청을 기다리는 상한(초). 넘으면 롤백하고 컨슈머가 다시 시도한다. */
    private static final int TIMEOUT_SECONDS = 5;

    private final MemberWithdrawalCartProcessor memberWithdrawalCartProcessor;

    @Override
    @Transactional(timeout = TIMEOUT_SECONDS)
    public void clearCart(MemberWithdrawnCommand command) {
        memberWithdrawalCartProcessor.clear(command);
    }
}
