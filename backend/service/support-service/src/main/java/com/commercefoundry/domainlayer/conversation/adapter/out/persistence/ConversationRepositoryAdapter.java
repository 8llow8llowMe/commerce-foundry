package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationMapper;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ConversationRepositoryAdapter implements ConversationRepositoryPort {
    private final ConversationRepository repository;
    private final ConversationMapper mapper;
    private final EntityManager entityManager;
    /** uk_support_conversation_open_member_id · uk_support_conversation_open_guest_session_id 공통 접두. */
    private static final String OPEN_OWNER_CONSTRAINT = "uk_support_conversation_open_";

    @Override
    public Optional<Long> findLastSeqByIdAndMemberId(long id, long memberId) {
        return repository.findLastSeqByIdAndMemberId(id, memberId);
    }

    @Override
    public Optional<Long> findLastSeqByIdAndGuestSessionId(long id, long guestSessionId) {
        return repository.findLastSeqByIdAndGuestSessionId(id, guestSessionId);
    }

    @Override
    public Conversation saveAndFlush(Conversation conversation) {
        try {
            return mapper.toDomain(repository.saveAndFlush(mapper.toEntity(conversation)));
        } catch (org.springframework.dao.OptimisticLockingFailureException | jakarta.persistence.OptimisticLockException exception) {
            throw new ConversationException(ConversationErrorCode.CONCURRENTLY_CHANGED);
        } catch (DataIntegrityViolationException exception) {
            if (violatesOpenOwner(exception)) {
                throw new ConversationException(ConversationErrorCode.OPEN_CONVERSATION_CONFLICT);
            }
            throw exception;
        }
    }

    @Override
    public Optional<Conversation> findOpenByMemberId(long memberId) {
        return repository.findByOpenMemberId(memberId).map(mapper::toDomain);
    }

    @Override
    public Optional<Conversation> findOpenByGuestSessionId(long guestSessionId) {
        return repository.findByOpenGuestSessionId(guestSessionId).map(mapper::toDomain);
    }

    /** 열린 소유자 유니크 두 개 중 하나에 걸렸는지 — 드라이버마다 이름 대소문자 · 접두가 달라 원인 사슬의 제약 이름 · 메시지를 소문자로 본다. */
    private static boolean violatesOpenOwner(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            String name = cause instanceof org.hibernate.exception.ConstraintViolationException violation ? violation.getConstraintName() : null;
            String message = cause.getMessage();
            if (name != null && name.toLowerCase(Locale.ROOT).contains(OPEN_OWNER_CONSTRAINT)
                || message != null && message.toLowerCase(Locale.ROOT).contains(OPEN_OWNER_CONSTRAINT)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Optional<Conversation> findByIdAndMemberId(long id, long memberId) {
        return repository.findByIdAndMemberId(id, memberId).map(mapper::toDomain);
    }

    @Override
    public Optional<Conversation> findByIdAndGuestSessionId(long id, long guestSessionId) {
        return repository.findByIdAndGuestSessionId(id, guestSessionId).map(mapper::toDomain);
    }

    @Override
    public Optional<Conversation> findById(long id) {
        return repository.findById(id).map(mapper::toDomain);
    }

    @Override
    public Optional<Conversation> findPreviousByMemberId(long memberId, long beforeId) {
        return repository.findPreviousByMemberId(memberId, beforeId, Limit.of(1)).stream().findFirst().map(mapper::toDomain);
    }

    @Override
    public Optional<Conversation> findPreviousByGuestSessionId(long guestSessionId, long beforeId) {
        return repository.findPreviousByGuestSessionId(guestSessionId, beforeId, Limit.of(1)).stream().findFirst().map(mapper::toDomain);
    }

    @Override
    public Page<Conversation> findAdminPage(ConversationStatus status, Long assigneeMemberId, int page, int size, HandoffRequestedWindow handoffWindow,
                                            InquiryCategory category, InquiryUrgency urgency) {
        // 대기 큐 인덱스 (status, handoff_requested_at, id) 순서와 같다
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Order.asc("handoffRequestedAt"), Sort.Order.asc("id")));
        if (handoffWindow != null || category != null || urgency != null) {
            return repository.findFilteredAdminPage(status, assigneeMemberId, handoffWindow, category, urgency, pageable).map(mapper::toDomain);
        }
        Page<ConversationEntity> rows = assigneeMemberId == null ? repository.findByStatus(status, pageable)
            : repository.findByStatusAndAssigneeMemberId(status, assigneeMemberId, pageable);
        return rows.map(mapper::toDomain);
    }

    @Override
    public Optional<Conversation> findByIdAndMemberIdForUpdate(long id, long memberId) {
        return locked(id, memberId, true);
    }

    @Override
    public Optional<Conversation> findByIdAndGuestSessionIdForUpdate(long id, long guestSessionId) {
        return locked(id, guestSessionId, false);
    }

    @Override
    public Optional<Conversation> findByIdForUpdate(long id) {
        return locking(() -> repository.existsById(id) ? Optional.of(mapper.toDomain(lock(id))) : Optional.empty());
    }

    @Override
    public Optional<Conversation> findByIdForUpdateWaiting(long id) {
        return locking(() -> repository.existsById(id) ? Optional.of(mapper.toDomain(lockWaiting(id))) : Optional.empty());
    }

    /** 잠그기 전에 읽은 것은 아이디뿐이라, 기다리는 사이 바뀐 상태 · 소유자를 잠근 행에서 다시 본다. */
    @Override
    public Optional<Conversation> findOpenByMemberIdForUpdate(long memberId) {
        return locking(() -> repository.findIdByOpenMemberId(memberId).map(this::lockWaiting)
            .filter(entity -> entity.getStatus().isOpen() && Objects.equals(entity.getMemberId(), memberId)).map(mapper::toDomain));
    }

    private Optional<Conversation> locked(long id, long owner, boolean member) {
        return locking(() -> {
            Optional<Long> found = member ? repository.findIdByIdAndMemberId(id, owner) : repository.findIdByIdAndGuestSessionId(id, owner);
            return found.flatMap(key -> {
                ConversationEntity entity = lock(key);
                Long actual = member ? entity.getMemberId() : entity.getGuestSessionId();
                return Objects.equals(actual, owner) ? Optional.of(mapper.toDomain(entity)) : Optional.empty();
            });
        });
    }

    // ID projection avoids comparing a stale managed version before refresh acquires the lock.
    private ConversationEntity lock(long key) {
        ConversationEntity entity = entityManager.getReference(ConversationEntity.class, key);
        entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE, Map.of("jakarta.persistence.lock.timeout", 0));
        return entity;
    }

    /** lock.timeout 을 주지 않아 기다린다 — Hibernate 가 트랜잭션의 남은 시간을 문장 timeout 으로 넘겨 상한이 된다. */
    private ConversationEntity lockWaiting(long key) {
        ConversationEntity entity = entityManager.getReference(ConversationEntity.class, key);
        entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE);
        return entity;
    }

    private Optional<Conversation> locking(java.util.function.Supplier<Optional<Conversation>> work) {
        try {
            return work.get();
        } catch (EntityNotFoundException exception) {
            return Optional.empty();
        } catch (org.springframework.dao.PessimisticLockingFailureException | LockTimeoutException | PessimisticLockException
                 | jakarta.persistence.QueryTimeoutException | org.springframework.dao.QueryTimeoutException exception) {
            throw new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE);
        } catch (org.springframework.dao.OptimisticLockingFailureException | jakarta.persistence.OptimisticLockException exception) {
            throw new ConversationException(ConversationErrorCode.CONCURRENTLY_CHANGED);
        }
    }
}
