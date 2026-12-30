package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import java.util.Optional;
import org.springframework.data.domain.Page;

public interface ConversationRepositoryPort {
    Optional<Long> findLastSeqByIdAndMemberId(long id, long memberId);
    Optional<Long> findLastSeqByIdAndGuestSessionId(long id, long guestSessionId);
    /** 저장한다. 같은 소유자의 열린 대화가 이미 있어 유니크에 걸리면 SUPPORT_016 이다 (#470 B2b-2). */
    Conversation saveAndFlush(Conversation conversation);

    /** 회원의 열린(해결 · 종료 전) 대화 — 있으면 하나뿐이다(유니크 open_member_id). */
    Optional<Conversation> findOpenByMemberId(long memberId);

    /**
     * 회원 탈퇴 종료 전용(#1932) — 회원의 열린 대화를 PESSIMISTIC_WRITE 로 잠근다. 메시지 쓰기의 잠금과 달리 앞선 쓰기를 기다리며, 상한은 호출자 트랜잭션의 timeout 이다.
     * 기다리는 사이 닫혔으면 빈 값이다. 상한을 넘으면 SUPPORT_012 다.
     */
    Optional<Conversation> findOpenByMemberIdForUpdate(long memberId);

    /** 비회원 세션의 열린 대화 — 있으면 하나뿐이다(유니크 open_guest_session_id). */
    Optional<Conversation> findOpenByGuestSessionId(long guestSessionId);
    Optional<Conversation> findByIdAndMemberId(long id, long memberId);
    Optional<Conversation> findByIdAndGuestSessionId(long id, long guestSessionId);
    Optional<Conversation> findByIdAndMemberIdForUpdate(long id, long memberId);
    Optional<Conversation> findByIdAndGuestSessionIdForUpdate(long id, long guestSessionId);

    /** 어드민 전용 — 소유자 제한 없이 아이디로 읽는다. 잠그지 않는다(전이는 @Version 저장으로 경합을 가른다). */
    Optional<Conversation> findById(long id);

    /** 어드민 상담원 메시지 쓰기 전용 — 소유자 제한 없이 대화 행을 PESSIMISTIC_WRITE NOWAIT 로 잠근다(고객 메시지 쓰기와 같은 잠금). */
    Optional<Conversation> findByIdForUpdate(long id);

    /**
     * 보존 보류 · 해제 전용(#470) — 소유자 제한 없이 대화 행을 PESSIMISTIC_WRITE 로 잠근다. 보존 정리 · 메시지 쓰기가 쥔 행을 기다리며, 상한은 호출자 트랜잭션의
     * timeout 이고 넘으면 SUPPORT_012 다. 잠그기 전에 대화가 있는지 먼저 조회하므로, 잠근 뒤의 최신 값을 읽으려면 호출자가 READ_COMMITTED 여야 한다.
     */
    Optional<Conversation> findByIdForUpdateWaiting(long id);

    /** 어드민 전용(#1783) — 같은 회원의 대화 중 아이디가 {@code beforeId} 보다 작은 가장 최근 1건. 상태를 가리지 않는다. */
    Optional<Conversation> findPreviousByMemberId(long memberId, long beforeId);

    /** 어드민 전용(#1783) — 같은 비회원 세션의 대화 중 아이디가 {@code beforeId} 보다 작은 가장 최근 1건. 상태를 가리지 않는다. */
    Optional<Conversation> findPreviousByGuestSessionId(long guestSessionId, long beforeId);

    /** 어드민 상담 큐 — 상태별, 이관 요청 오래된 순 · 아이디 순. 담당자 · 요청 시각 범위 · 문의 분류 · 긴급도는 null 이면 해당 조건을 적용하지 않는다. */
    Page<Conversation> findAdminPage(ConversationStatus status, Long assigneeMemberId, int page, int size, HandoffRequestedWindow handoffWindow,
                                     InquiryCategory category, InquiryUrgency urgency);
}
