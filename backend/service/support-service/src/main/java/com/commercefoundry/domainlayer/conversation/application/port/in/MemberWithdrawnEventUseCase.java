package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.application.command.MemberWithdrawnCommand;

/** 회원 탈퇴 이벤트 수신(#1932). */
public interface MemberWithdrawnEventUseCase {

    /** 탈퇴한 회원의 열린 상담을 종료하고 실시간 연결을 끊는다. 같은 이벤트가 다시 오거나 열린 상담이 없어도 성공한다. */
    void closeConversation(MemberWithdrawnCommand command);
}
