package com.commercefoundry.domainlayer.cart.application.port.in;

import com.commercefoundry.domainlayer.cart.application.command.MemberWithdrawnCommand;

/** 회원 탈퇴 이벤트 수신 (#1926). */
public interface MemberWithdrawnEventUseCase {

    /** 탈퇴한 회원의 장바구니와 이탈 상태를 지운다. 같은 이벤트가 다시 오거나 지울 것이 없어도 성공한다. */
    void clearCart(MemberWithdrawnCommand command);
}
