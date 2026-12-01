package com.commercefoundry.domainlayer.conversation.application.port.out;

/** auth-service가 소유하는 운영자 상담 배정 자격 조회. */
public interface SupportAssignmentEligibilityPort {

    boolean isEligible(long memberId);
}
