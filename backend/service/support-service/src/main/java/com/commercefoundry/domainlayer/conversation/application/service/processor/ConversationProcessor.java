package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ConversationProcessor {
    private final ConversationRepositoryPort repository;
    private final SnowflakeIdGenerator ids;

    public ConversationInfo createForMember(long memberId, ConversationLocale locale) {
        validateMember(memberId);
        return create(memberId, null, locale);
    }

    public ConversationInfo createForGuest(GuestSessionIdentity guest, ConversationLocale locale) {
        return create(null, guest.id(), locale);
    }

    /**
     * 열린 대화 가져오기 또는 만들기 (#470 B2b-2) — 해결 · 종료 전 대화가 있으면 그것(요청 언어와 달라도 기존 언어 그대로), 없으면 새로 만든다.
     * 동시에 만든 두 요청 중 패자는 유니크에 걸려 SUPPORT_016 이고, 다시 요청하면 승자의 대화를 받는다.
     */
    public ConversationInfo openForMember(long memberId, ConversationLocale locale) {
        validateMember(memberId);
        requireLocale(locale);
        return repository.findOpenByMemberId(memberId).map(ConversationInfo::from).orElseGet(() -> create(memberId, null, locale));
    }

    /** 비회원판 — 호출한 쪽이 비회원 세션 행을 잠그고(resolveForUpdate) 부르므로 같은 세션의 생성은 줄을 선다. 유니크는 마지막 방어선이다. */
    public ConversationInfo openForGuest(GuestSessionIdentity guest, ConversationLocale locale) {
        requireLocale(locale);
        return repository.findOpenByGuestSessionId(guest.id()).map(ConversationInfo::from).orElseGet(() -> create(null, guest.id(), locale));
    }

    private static void requireLocale(ConversationLocale locale) {
        if (locale == null) {
            throw new ConversationException(ConversationErrorCode.INVALID_LOCALE);
        }
    }

    private ConversationInfo create(Long memberId, Long guestSessionId, ConversationLocale locale) {
        if (locale == null) {
            throw new ConversationException(ConversationErrorCode.INVALID_LOCALE);
        }
        return ConversationInfo.from(repository.saveAndFlush(Conversation.create(ids.generateId(), memberId, guestSessionId, locale)));
    }

    public ConversationInfo getForMember(long id, long memberId) {
        validateMember(memberId);
        return ConversationInfo.from(repository.findByIdAndMemberId(id, memberId).orElseThrow(ConversationProcessor::missing));
    }

    public ConversationInfo getForGuest(long id, GuestSessionIdentity guest) {
        return ConversationInfo.from(repository.findByIdAndGuestSessionId(id, guest.id()).orElseThrow(ConversationProcessor::missing));
    }

    private static void validateMember(long memberId) {
        if (memberId <= 0) {
            throw new ConversationException(ConversationErrorCode.INVALID_OWNER);
        }
    }

    private static ConversationException missing() {
        return new ConversationException(ConversationErrorCode.NOT_FOUND);
    }
}
