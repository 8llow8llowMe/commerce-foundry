package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.RestockAlertProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 외부 I/O 가 없어 Facade 에 트랜잭션을 건다. 리스너의 멱등 처리기 트랜잭션에 합류해(REQUIRED) 처리 기록과 신청 삭제가 같은 커밋이다. */
@Service
@RequiredArgsConstructor
public class MemberWithdrawnEventFacade implements MemberWithdrawnEventUseCase {

    private final RestockAlertProcessor restockAlertProcessor;

    @Override
    @Transactional
    public int deleteRestockAlerts(long memberId) {
        return restockAlertProcessor.deleteAllByMember(memberId);
    }
}
