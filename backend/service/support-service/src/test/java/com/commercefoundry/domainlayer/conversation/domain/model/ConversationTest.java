package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ConversationTest {
    @Test
    void exactlyOnePositiveOwnerAndPositiveIdAreRequired() {
        for (Long[] owners : new Long[][] {{null, null}, {1L, 2L}, {0L, null}, {-1L, null}, {null, 0L}, {null, -1L}}) {
            assertThatThrownBy(() -> Conversation.create(1, owners[0], owners[1], ConversationLocale.KO)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> Conversation.create(0, 1L, null, ConversationLocale.KO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Conversation(1, 1L, null, ConversationLocale.KO, ConversationChannel.WEB,
            ConversationStatus.AI_ACTIVE, -1, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void newConversationHasOnlyInitialStateAndNoMessageSequence() {
        for (var conversation : new Conversation[] {Conversation.create(1, 2L, null, ConversationLocale.KO),
            Conversation.create(2, null, 3L, ConversationLocale.EN)}) {
            assertThat(conversation.channel()).isEqualTo(ConversationChannel.WEB);
            assertThat(conversation.status()).isEqualTo(ConversationStatus.AI_ACTIVE);
            assertThat(conversation.lastSeq()).isZero();
            assertThat(conversation.version()).isNull();
        }
        assertThatThrownBy(() -> Conversation.create(1, 1L, null, null)).isInstanceOf(NullPointerException.class);
        assertThat(Conversation.create(3, 2L, null, ConversationLocale.KO).assigneeMemberId()).isNull();
        assertThat(Conversation.create(3, 2L, null, ConversationLocale.KO).handoffReason()).isNull();
    }

    private static final Instant NOW = Instant.parse("2026-11-27T01:00:00Z");
    private static final long ADMIN = 77L;

    private enum Action {
        HANDOFF_CUSTOMER, HANDOFF_GUEST, HANDOFF_SYSTEM, HANDOFF_ADMIN, CANCEL_CUSTOMER, CANCEL_GUEST, CANCEL_ADMIN, ASSIGN, RESOLVE, CLOSE,
        SYSTEM_CLOSE, CONFIRM_CUSTOMER, CONFIRM_GUEST;

        boolean guest() {
            return this == HANDOFF_GUEST || this == CANCEL_GUEST || this == CONFIRM_GUEST;
        }
    }

    private static Conversation inStatus(ConversationStatus status, boolean guest) {
        return new Conversation(10, guest ? null : 5L, guest ? 6L : null, ConversationLocale.KO, ConversationChannel.WEB, status, 3, 4L);
    }

    private static Conversation.Transition apply(Conversation conversation, Action action) {
        return switch (action) {
            case HANDOFF_CUSTOMER -> conversation.requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.CUSTOMER_REQUEST, null, NOW);
            case HANDOFF_GUEST -> conversation.requestHandoff(ConversationActorType.GUEST, HandoffReason.CUSTOMER_REQUEST, null, NOW);
            case HANDOFF_SYSTEM -> conversation.requestHandoff(ConversationActorType.SYSTEM, HandoffReason.AI_FAILURE, null, NOW);
            case HANDOFF_ADMIN -> conversation.requestHandoff(ConversationActorType.ADMIN, HandoffReason.AI_DECISION, HandoffReasonDetail.SENSITIVE_INFO, NOW);
            case CANCEL_CUSTOMER -> conversation.cancelHandoff(ConversationActorType.CUSTOMER, NOW);
            case CANCEL_GUEST -> conversation.cancelHandoff(ConversationActorType.GUEST, NOW);
            case CANCEL_ADMIN -> conversation.cancelHandoff(ConversationActorType.ADMIN, NOW);
            case ASSIGN -> conversation.assign(ADMIN, NOW);
            case RESOLVE -> conversation.resolve(ADMIN, NOW);
            case CLOSE -> conversation.close(ADMIN, NOW);
            case SYSTEM_CLOSE -> conversation.systemClose(NOW);
            case CONFIRM_CUSTOMER -> conversation.confirmResolved(ConversationActorType.CUSTOMER, NOW);
            case CONFIRM_GUEST -> conversation.confirmResolved(ConversationActorType.GUEST, NOW);
        };
    }

    private static ConversationStatus expectedTarget(ConversationStatus from, Action action) {
        return switch (from) {
            case AI_ACTIVE -> switch (action) {
                case HANDOFF_CUSTOMER, HANDOFF_GUEST, HANDOFF_SYSTEM -> ConversationStatus.WAITING_AGENT;
                case CONFIRM_CUSTOMER, CONFIRM_GUEST -> ConversationStatus.RESOLVED;
                case SYSTEM_CLOSE -> ConversationStatus.CLOSED;
                default -> null;
            };
            case WAITING_AGENT -> switch (action) {
                case ASSIGN -> ConversationStatus.HUMAN_ACTIVE;
                case CLOSE, SYSTEM_CLOSE -> ConversationStatus.CLOSED;
                case CANCEL_CUSTOMER, CANCEL_GUEST -> ConversationStatus.AI_ACTIVE;
                default -> null;
            };
            case HUMAN_ACTIVE -> switch (action) {
                case RESOLVE -> ConversationStatus.RESOLVED;
                case CLOSE, SYSTEM_CLOSE -> ConversationStatus.CLOSED;
                default -> null;
            };
            case RESOLVED -> action == Action.SYSTEM_CLOSE ? ConversationStatus.CLOSED : null;
            case CLOSED -> null;
        };
    }

    @Test
    void everyStatusAndActionFollowsTheTransitionTable() {
        // 같은 상태 재요청(예: WAITING_AGENT 에서 다시 이관)도 도메인은 거절한다. 멱등(200 무변경) 판정은 Processor 몫이다.
        for (ConversationStatus from : ConversationStatus.values()) {
            for (Action action : Action.values()) {
                Conversation conversation = inStatus(from, action.guest());
                ConversationStatus target = expectedTarget(from, action);
                if (target == null) {
                    assertThatThrownBy(() -> apply(conversation, action)).as("%s by %s", from, action)
                        .isInstanceOf(ConversationTransitionException.class)
                        .satisfies(e -> assertThat(((ConversationTransitionException) e).from()).isEqualTo(from));
                    continue;
                }
                Conversation.Transition transition = apply(conversation, action);
                assertThat(transition.conversation().status()).as("%s by %s", from, action).isEqualTo(target);
                assertThat(transition.conversation().version()).isEqualTo(4L);
                assertThat(transition.conversation().lastSeq()).isEqualTo(3L);
                assertThat(transition.event().conversationId()).isEqualTo(10L);
                assertThat(transition.event().fromStatus()).isEqualTo(from);
                assertThat(transition.event().toStatus()).isEqualTo(target);
                assertThat(transition.event().occurredAt()).isEqualTo(NOW);
            }
        }
    }

    /** 전이 표는 소유자를 가리지 않는다 — 회원 대화만 닫는 것은 탈퇴 종료가 회원 아이디로 찾기 때문이다(#1932). */
    @Test
    void systemCloseTransitionDoesNotDependOnTheOwnerType() {
        for (boolean guest : new boolean[]{false, true}) {
            for (ConversationStatus from : ConversationStatus.values()) {
                Conversation conversation = inStatus(from, guest);
                if (from == ConversationStatus.CLOSED) {
                    assertThatThrownBy(() -> conversation.systemClose(NOW)).isInstanceOf(ConversationTransitionException.class);
                } else {
                    assertThat(conversation.systemClose(NOW).conversation().status()).isEqualTo(ConversationStatus.CLOSED);
                }
            }
        }
    }

    /** 탈퇴 종료(#1932) — 누가 맡았고 왜 이관됐는지는 닫은 뒤에도 남는다. */
    @Test
    void systemCloseOfAnOpenConversationKeepsAssigneeAndHandoff() {
        Conversation human = inStatus(ConversationStatus.AI_ACTIVE, false)
            .requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.CUSTOMER_REQUEST, null, NOW).conversation().assign(ADMIN, NOW).conversation();

        Conversation.Transition closed = human.systemClose(NOW.plusSeconds(60));

        assertThat(closed.conversation()).usingRecursiveComparison().ignoringFields("status").isEqualTo(human);
        assertThat(closed.conversation().status()).isEqualTo(ConversationStatus.CLOSED);
        assertThat(closed.event().kind()).isEqualTo(ConversationEventKind.STATUS_CHANGED);
        assertThat(closed.event().actorType()).isEqualTo(ConversationActorType.SYSTEM);
        assertThat(closed.event().actorMemberId()).isNull();
    }

    @Test
    void handoffRecordsReasonTimeAndActor() {
        Conversation.Transition member = inStatus(ConversationStatus.AI_ACTIVE, false)
            .requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.CUSTOMER_REQUEST, null, NOW);
        assertThat(member.conversation().handoffReason()).isEqualTo(HandoffReason.CUSTOMER_REQUEST);
        assertThat(member.conversation().handoffRequestedAt()).isEqualTo(NOW);
        assertThat(member.conversation().assigneeMemberId()).isNull();
        assertThat(member.event().kind()).isEqualTo(ConversationEventKind.HANDOFF_REQUESTED);
        assertThat(member.event().actorType()).isEqualTo(ConversationActorType.CUSTOMER);
        assertThat(member.event().actorMemberId()).isEqualTo(5L);
        assertThat(member.event().reason()).isEqualTo(HandoffReason.CUSTOMER_REQUEST);
        assertThat(member.event().assigneeMemberId()).isNull();

        Conversation.Transition guest = inStatus(ConversationStatus.AI_ACTIVE, true)
            .requestHandoff(ConversationActorType.GUEST, HandoffReason.CUSTOMER_REQUEST, null, NOW);
        assertThat(guest.event().actorType()).isEqualTo(ConversationActorType.GUEST);
        assertThat(guest.event().actorMemberId()).isNull();

        Conversation.Transition system = inStatus(ConversationStatus.AI_ACTIVE, false)
            .requestHandoff(ConversationActorType.SYSTEM, HandoffReason.AI_DECISION, HandoffReasonDetail.SENSITIVE_INFO, NOW);
        assertThat(system.event().actorType()).isEqualTo(ConversationActorType.SYSTEM);
        assertThat(system.event().actorMemberId()).isNull();
        assertThat(system.conversation().handoffReason()).isEqualTo(HandoffReason.AI_DECISION);
        assertThat(system.event().reasonDetail()).isEqualTo(HandoffReasonDetail.SENSITIVE_INFO);
        assertThat(guest.event().reasonDetail()).isNull();
    }

    /** 세부 사유는 새 AI_DECISION 이관에 반드시 있고, 다른 사유에는 없다(#1783). */
    @Test
    void handoffRequiresADetailExactlyForAiDecisions() {
        Conversation member = inStatus(ConversationStatus.AI_ACTIVE, false);
        assertThatThrownBy(() -> member.requestHandoff(ConversationActorType.SYSTEM, HandoffReason.AI_DECISION, null, NOW))
            .isInstanceOf(IllegalArgumentException.class);
        for (HandoffReasonDetail detail : HandoffReasonDetail.values()) {
            assertThatThrownBy(() -> member.requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.CUSTOMER_REQUEST, detail, NOW))
                .as("%s", detail).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> member.requestHandoff(ConversationActorType.SYSTEM, HandoffReason.AI_FAILURE, detail, NOW))
                .as("%s", detail).isInstanceOf(IllegalArgumentException.class);
            assertThat(member.requestHandoff(ConversationActorType.SYSTEM, HandoffReason.AI_DECISION, detail, NOW).event().reasonDetail())
                .isEqualTo(detail);
        }
    }

    /** 기록 레코드는 세부 사유를 저장하기 전 AI_DECISION 행도 읽는다. 다른 종류 · 사유에 세부 사유가 붙은 기록은 거절한다. */
    @Test
    void eventAcceptsAMissingDetailButRejectsItOutsideAiDecisions() {
        assertThat(systemEvent(ConversationEventKind.HANDOFF_REQUESTED, HandoffReason.AI_DECISION, null).reasonDetail()).isNull();
        assertThatThrownBy(() -> systemEvent(ConversationEventKind.HANDOFF_REQUESTED, HandoffReason.AI_FAILURE, HandoffReasonDetail.INCIDENT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> systemEvent(ConversationEventKind.STATUS_CHANGED, null, HandoffReasonDetail.INCIDENT))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static ConversationEvent systemEvent(ConversationEventKind kind, HandoffReason reason, HandoffReasonDetail detail) {
        return new ConversationEvent(10, kind, ConversationStatus.AI_ACTIVE, ConversationStatus.WAITING_AGENT, ConversationActorType.SYSTEM, null,
            null, reason, detail, NOW);
    }

    @Test
    void customerConfirmationResolvesWithoutAssigneeOrHandoffFields() {
        Conversation member = inStatus(ConversationStatus.AI_ACTIVE, false);
        Conversation guest = inStatus(ConversationStatus.AI_ACTIVE, true);

        Conversation.Transition confirmed = member.confirmResolved(ConversationActorType.CUSTOMER, NOW);
        assertThat(confirmed.conversation().assigneeMemberId()).isNull();
        assertThat(confirmed.conversation().handoffReason()).isNull();
        assertThat(confirmed.conversation().handoffRequestedAt()).isNull();
        assertThat(confirmed.conversation().resolvedByCustomer()).isTrue();
        assertThat(confirmed.event()).isEqualTo(new ConversationEvent(10, ConversationEventKind.STATUS_CHANGED, ConversationStatus.AI_ACTIVE,
            ConversationStatus.RESOLVED, ConversationActorType.CUSTOMER, 5L, null, null, null, NOW));
        assertThat(guest.confirmResolved(ConversationActorType.GUEST, NOW).event()).isEqualTo(new ConversationEvent(10,
            ConversationEventKind.STATUS_CHANGED, ConversationStatus.AI_ACTIVE, ConversationStatus.RESOLVED, ConversationActorType.GUEST, null, null,
            null, null, NOW));

        for (ConversationActorType actor : new ConversationActorType[] {ConversationActorType.GUEST, ConversationActorType.ADMIN,
            ConversationActorType.SYSTEM}) {
            assertThatThrownBy(() -> member.confirmResolved(actor, NOW)).as("%s", actor).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> guest.confirmResolved(ConversationActorType.CUSTOMER, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Conversation.isAllowed(ConversationStatus.AI_ACTIVE, ConversationStatus.RESOLVED, ConversationActorType.ADMIN)).isFalse();
        assertThat(Conversation.isAllowed(ConversationStatus.AI_ACTIVE, ConversationStatus.RESOLVED, ConversationActorType.SYSTEM)).isFalse();
    }

    @Test
    void onlyAResolutionWithoutAnAssigneeWasConfirmedByTheCustomer() {
        Conversation operatorResolved = inStatus(ConversationStatus.WAITING_AGENT, false).assign(ADMIN, NOW).conversation()
            .resolve(ADMIN, NOW).conversation();
        assertThat(operatorResolved.resolvedByCustomer()).isFalse();
        assertThat(inStatus(ConversationStatus.AI_ACTIVE, false).resolvedByCustomer()).isFalse();
        assertThat(inStatus(ConversationStatus.CLOSED, false).resolvedByCustomer()).isFalse();
    }

    @Test
    void handoffRejectsMismatchedActorAndReason() {
        Conversation member = inStatus(ConversationStatus.AI_ACTIVE, false);
        Conversation guest = inStatus(ConversationStatus.AI_ACTIVE, true);
        assertThatThrownBy(() -> member.requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.AI_FAILURE, null, NOW))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> member.requestHandoff(ConversationActorType.SYSTEM, HandoffReason.CUSTOMER_REQUEST, null, NOW))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> member.requestHandoff(ConversationActorType.GUEST, HandoffReason.CUSTOMER_REQUEST, null, NOW))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guest.requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.CUSTOMER_REQUEST, null, NOW))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void assignSetsAcceptingAdminAndLaterTransitionsKeepHandoffFields() {
        Conversation waiting = inStatus(ConversationStatus.AI_ACTIVE, false)
            .requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.CUSTOMER_REQUEST, null, NOW).conversation();
        Conversation.Transition assigned = waiting.assign(ADMIN, NOW.plusSeconds(60));
        assertThat(assigned.conversation().assigneeMemberId()).isEqualTo(ADMIN);
        assertThat(assigned.conversation().handoffRequestedAt()).isEqualTo(NOW);
        assertThat(assigned.event().kind()).isEqualTo(ConversationEventKind.ASSIGNED);
        assertThat(assigned.event().actorType()).isEqualTo(ConversationActorType.ADMIN);
        assertThat(assigned.event().actorMemberId()).isEqualTo(ADMIN);
        assertThat(assigned.event().assigneeMemberId()).isEqualTo(ADMIN);
        assertThat(assigned.event().reason()).isNull();

        Conversation.Transition resolved = assigned.conversation().resolve(88L, NOW.plusSeconds(120));
        assertThat(resolved.conversation().assigneeMemberId()).isEqualTo(ADMIN);
        assertThat(resolved.conversation().handoffReason()).isEqualTo(HandoffReason.CUSTOMER_REQUEST);
        assertThat(resolved.event().kind()).isEqualTo(ConversationEventKind.STATUS_CHANGED);
        assertThat(resolved.event().actorMemberId()).isEqualTo(88L);
        assertThat(resolved.event().assigneeMemberId()).isNull();

        Conversation.Transition systemClosed = resolved.conversation().systemClose(NOW.plusSeconds(180));
        assertThat(systemClosed.conversation().status()).isEqualTo(ConversationStatus.CLOSED);
        assertThat(systemClosed.event().actorType()).isEqualTo(ConversationActorType.SYSTEM);
        assertThat(systemClosed.event().actorMemberId()).isNull();

        assertThat(assigned.conversation().advanceSequence().assigneeMemberId()).isEqualTo(ADMIN);
    }

    @Test
    void cancelHandoffReturnsToAiAndClearsHandoffFields() {
        Conversation waiting = inStatus(ConversationStatus.AI_ACTIVE, false)
            .requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.CUSTOMER_REQUEST, null, NOW).conversation();
        Conversation.Transition cancelled = waiting.cancelHandoff(ConversationActorType.CUSTOMER, NOW.plusSeconds(30));
        assertThat(cancelled.conversation().status()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(cancelled.conversation().handoffReason()).isNull();
        assertThat(cancelled.conversation().handoffRequestedAt()).isNull();
        assertThat(cancelled.conversation().assigneeMemberId()).isNull();
        assertThat(cancelled.event().kind()).isEqualTo(ConversationEventKind.HANDOFF_CANCELLED);
        assertThat(cancelled.event().actorType()).isEqualTo(ConversationActorType.CUSTOMER);
        assertThat(cancelled.event().actorMemberId()).isEqualTo(5L);
        assertThat(cancelled.event().reason()).isNull();

        Conversation guestWaiting = inStatus(ConversationStatus.WAITING_AGENT, true);
        assertThat(guestWaiting.cancelHandoff(ConversationActorType.GUEST, NOW).event().actorMemberId()).isNull();
        assertThatThrownBy(() -> guestWaiting.cancelHandoff(ConversationActorType.CUSTOMER, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> waiting.cancelHandoff(ConversationActorType.GUEST, NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void handoffFieldsMustComeTogetherAndAssigneeMustBePositive() {
        assertThatThrownBy(() -> new Conversation(1, 1L, null, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.WAITING_AGENT,
            0, null, null, HandoffReason.CUSTOMER_REQUEST, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Conversation(1, 1L, null, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.HUMAN_ACTIVE,
            0, null, 0L, null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inquiryFieldsMustComeTogether() {
        assertThatThrownBy(() -> new Conversation(1, 1L, null, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.AI_ACTIVE,
            0, null, null, null, null, InquiryCategory.ORDER, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Conversation(1, 1L, null, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.AI_ACTIVE,
            0, null, null, null, null, null, InquiryUrgency.NORMAL)).isInstanceOf(IllegalArgumentException.class);
    }

    /** 누적 규칙(#222) — 긴급도는 가장 높은 값, 구체적인 분류는 OTHER 로 덮지 않는다. */
    @ParameterizedTest
    @CsvSource({
        "DELIVERY, NORMAL, OTHER, NORMAL, DELIVERY, NORMAL",
        "DELIVERY, NORMAL, SIZE, NORMAL, SIZE, NORMAL",
        "OTHER, NORMAL, ORDER, NORMAL, ORDER, NORMAL",
        "DELIVERY, NORMAL, OTHER, ELEVATED, DELIVERY, ELEVATED",
        "OTHER, ELEVATED, DELIVERY, NORMAL, DELIVERY, ELEVATED",
        "OTHER, NORMAL, OTHER, URGENT, OTHER, URGENT",
        "ORDER, ELEVATED, DELIVERY, URGENT, DELIVERY, URGENT",
        "ORDER, ELEVATED, OTHER, ELEVATED, ORDER, ELEVATED",
        "ORDER, ELEVATED, EXCHANGE_RETURN, ELEVATED, EXCHANGE_RETURN, ELEVATED",
        "ORDER, ELEVATED, SIZE, NORMAL, ORDER, ELEVATED",
        "DELIVERY, URGENT, ORDER, ELEVATED, DELIVERY, URGENT"
    })
    void inquiryUrgencyNeverFallsAndCategoryFollowsTheRule(InquiryCategory storedCategory, InquiryUrgency storedUrgency, InquiryCategory nextCategory,
                                                           InquiryUrgency nextUrgency, InquiryCategory category, InquiryUrgency urgency) {
        Conversation stored = inStatus(ConversationStatus.AI_ACTIVE, false).recordInquiry(storedCategory, storedUrgency);
        assertThat(stored.inquiryCategory()).isEqualTo(storedCategory);
        assertThat(stored.inquiryUrgency()).isEqualTo(storedUrgency);

        Conversation next = stored.recordInquiry(nextCategory, nextUrgency);

        assertThat(next.inquiryCategory()).isEqualTo(category);
        assertThat(next.inquiryUrgency()).isEqualTo(urgency);
        assertThat(next.lastSeq()).isEqualTo(stored.lastSeq());
        assertThat(next.version()).isEqualTo(stored.version());
    }

    @Test
    void firstInquiryIsRecordedEvenWhenItIsOther() {
        Conversation empty = inStatus(ConversationStatus.AI_ACTIVE, false);
        assertThat(empty.inquiryCategory()).isNull();
        Conversation recorded = empty.recordInquiry(InquiryCategory.OTHER, InquiryUrgency.NORMAL);
        assertThat(recorded.inquiryCategory()).isEqualTo(InquiryCategory.OTHER);
        assertThat(recorded.inquiryUrgency()).isEqualTo(InquiryUrgency.NORMAL);
    }

    @Test
    void inquirySurvivesSequenceAndEveryTransition() {
        Conversation active = inStatus(ConversationStatus.AI_ACTIVE, false).recordInquiry(InquiryCategory.DELIVERY, InquiryUrgency.URGENT);
        Conversation waiting = active.requestHandoff(ConversationActorType.CUSTOMER, HandoffReason.CUSTOMER_REQUEST, null, NOW).conversation();
        Conversation assigned = waiting.assign(9, NOW).conversation();
        assertThat(List.of(active.advanceSequence(), waiting, waiting.cancelHandoff(ConversationActorType.CUSTOMER, NOW).conversation(),
            active.confirmResolved(ConversationActorType.CUSTOMER, NOW).conversation(), assigned, assigned.resolve(9, NOW).conversation(),
            waiting.close(9, NOW).conversation())).allSatisfy(next -> {
                assertThat(next.inquiryCategory()).isEqualTo(InquiryCategory.DELIVERY);
                assertThat(next.inquiryUrgency()).isEqualTo(InquiryUrgency.URGENT);
            });
    }
}
