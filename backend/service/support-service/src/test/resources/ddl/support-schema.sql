
    create schema support;

    create table support.knowledge_document (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        latest_revision integer not null,
        locale varchar(2) not null check ((locale in ('KO','EN'))),
        published_revision integer,
        type varchar(20) not null check ((type in ('FAQ','POLICY','TEMPLATE'))),
        version bigint not null,
        primary key (id),
        constraint ck_knowledge_document_revision check (latest_revision > 0 and (published_revision is null or (published_revision > 0 and published_revision <= latest_revision)))
    );

    comment on table support.knowledge_document is
        '상담 지식 문서';

    comment on column support.knowledge_document.id is
        '문서 아이디 (Snowflake)';

    comment on column support.knowledge_document.created_at is
        '생성 시각';

    comment on column support.knowledge_document.updated_at is
        '수정 시각';

    comment on column support.knowledge_document.latest_revision is
        '최신 리비전 번호';

    comment on column support.knowledge_document.locale is
        '정확한 게시 언어';

    comment on column support.knowledge_document.published_revision is
        '현재 게시 리비전 번호 (FK: knowledge_revision.document_id + revision_number)';

    comment on column support.knowledge_document.type is
        '지식 유형';

    comment on column support.knowledge_document.version is
        '문서 낙관적 락 버전';

    create table support.knowledge_revision (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        approved_at timestamp(6) with time zone,
        approved_by bigint,
        body varchar(8000) not null,
        category varchar(30) not null check ((category in ('SHIPPING','SHIPPING_FEE','INTERNATIONAL_SHIPPING','EXCHANGE_REFUND','SIZE','MATERIAL','PRODUCTION_TIME','CUSTOMIZATION','OTHER'))),
        document_id bigint not null,
        published_at timestamp(6) with time zone,
        revision_number integer not null,
        status varchar(20) not null check ((status in ('DRAFT','APPROVED','PUBLISHED','ARCHIVED'))),
        title varchar(200) not null,
        valid_from timestamp(6) with time zone not null,
        valid_to timestamp(6) with time zone,
        version bigint not null,
        primary key (id),
        constraint uk_knowledge_revision_document_id_revision_number unique (document_id, revision_number),
        constraint ck_knowledge_revision_number check (revision_number > 0 and document_id > 0),
        constraint ck_knowledge_revision_content check (length(trim(title)) > 0 and length(trim(body)) > 0),
        constraint ck_knowledge_revision_period check (valid_to is null or valid_to > valid_from),
        constraint ck_knowledge_revision_approval check ((approved_by is null and approved_at is null) or (approved_by is not null and approved_by > 0 and approved_at is not null)),
        constraint ck_knowledge_revision_status_metadata check ((status <> 'DRAFT' or approved_by is null) and (status not in ('APPROVED','PUBLISHED') or (approved_by is not null and approved_at is not null)) and (status <> 'PUBLISHED' or published_at is not null) and (status not in ('DRAFT','APPROVED') or published_at is null) and (published_at is null or approved_at is not null))
    );

    comment on table support.knowledge_revision is
        '상담 지식 리비전';

    comment on column support.knowledge_revision.id is
        '리비전 아이디 (Snowflake)';

    comment on column support.knowledge_revision.created_at is
        '생성 시각';

    comment on column support.knowledge_revision.updated_at is
        '수정 시각';

    comment on column support.knowledge_revision.approved_at is
        '승인 시각';

    comment on column support.knowledge_revision.approved_by is
        '승인 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column support.knowledge_revision.body is
        '승인 대상 본문';

    comment on column support.knowledge_revision.category is
        '지식 카테고리';

    comment on column support.knowledge_revision.document_id is
        '문서 아이디 (FK: knowledge_document.id)';

    comment on column support.knowledge_revision.published_at is
        '게시 시각';

    comment on column support.knowledge_revision.revision_number is
        '문서 내 리비전 번호';

    comment on column support.knowledge_revision.status is
        '리비전 상태';

    comment on column support.knowledge_revision.title is
        '승인 대상 제목';

    comment on column support.knowledge_revision.valid_from is
        '유효 시작 시각 (포함)';

    comment on column support.knowledge_revision.valid_to is
        '유효 종료 시각 (제외), null이면 무기한';

    comment on column support.knowledge_revision.version is
        '리비전 낙관적 락 버전';

    create table support.outbox (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        aggregate_id varchar(100) not null,
        aggregate_type varchar(50) not null,
        available_at timestamp(6) with time zone not null,
        event_type varchar(100) not null,
        last_error_code varchar(100),
        payload text not null,
        publish_attempts integer not null,
        published_at timestamp(6) with time zone,
        schema_version integer not null,
        version bigint not null,
        primary key (id)
    );

    comment on table support.outbox is
        '이벤트 발행 대기열 (transactional outbox)';

    comment on column support.outbox.id is
        'outbox 행 아이디 (Snowflake — 시간순, 같은 키의 발행 순서)';

    comment on column support.outbox.created_at is
        '생성 시각';

    comment on column support.outbox.updated_at is
        '수정 시각';

    comment on column support.outbox.aggregate_id is
        '집합 아이디 — Kafka 키(같은 키는 같은 파티션 · 순서)';

    comment on column support.outbox.aggregate_type is
        '집합 종류 (예: conversation)';

    comment on column support.outbox.available_at is
        '이 시각부터 보낸다 — 예약 · 재시도 백오프 같은 지연 발행';

    comment on column support.outbox.event_type is
        '이벤트 종류 — 토픽 끝 토막 (예: conversation-handoff-requested)';

    comment on column support.outbox.last_error_code is
        '마지막 발행 실패 코드 (예외 타입 · Kafka 오류 코드만, 메시지 원문 없음)';

    comment on column support.outbox.payload is
        '이벤트 봉투 JSON (고객 메시지 · 개인정보 없음)';

    comment on column support.outbox.publish_attempts is
        '실패한 발행 시도 수';

    comment on column support.outbox.published_at is
        'Kafka 에 보낸 시각. 아직이면 null';

    comment on column support.outbox.schema_version is
        '페이로드 계약 버전 (1부터)';

    comment on column support.outbox.version is
        '낙관적 락 버전 — 발행 표시 · 실패 기록이 올린다';

    create table support.shedlock (
        name varchar(64) not null,
        lock_until timestamp(6) with time zone not null,
        locked_at timestamp(6) with time zone not null,
        locked_by varchar(255) not null,
        primary key (name)
    );

    comment on table support.shedlock is
        '단일 실행 락 (ShedLock — outbox 릴레이 · 정리)';

    comment on column support.shedlock.name is
        '락 이름';

    comment on column support.shedlock.lock_until is
        '이 시각까지 락을 쥔다';

    comment on column support.shedlock.locked_at is
        '락을 잡은 시각';

    comment on column support.shedlock.locked_by is
        '락을 잡은 인스턴스 (호스트 이름)';

    create table support.support_conversation (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        assignee_member_id bigint,
        channel varchar(20) not null check ((channel in ('WEB'))),
        guest_session_id bigint,
        handoff_reason varchar(20) check ((handoff_reason in ('CUSTOMER_REQUEST','AI_DECISION','AI_FAILURE'))),
        handoff_requested_at timestamp(6) with time zone,
        inquiry_category varchar(20) check ((inquiry_category in ('ORDER','DELIVERY','EXCHANGE_RETURN','SIZE','OTHER'))),
        inquiry_urgency varchar(20) check ((inquiry_urgency in ('NORMAL','ELEVATED','URGENT'))),
        last_seq bigint not null,
        locale varchar(2) not null check ((locale in ('KO','EN'))),
        member_id bigint,
        open_guest_session_id bigint,
        open_member_id bigint,
        status varchar(20) not null check ((status in ('AI_ACTIVE','WAITING_AGENT','HUMAN_ACTIVE','RESOLVED','CLOSED'))),
        version bigint not null,
        primary key (id),
        constraint uk_support_conversation_open_member_id unique (open_member_id),
        constraint uk_support_conversation_open_guest_session_id unique (open_guest_session_id),
        constraint ck_support_conversation_state check (id > 0 and last_seq >= 0 and ((member_id is not null and member_id > 0 and guest_session_id is null) or (member_id is null and guest_session_id is not null and guest_session_id > 0))),
        constraint ck_support_conversation_handoff check ((assignee_member_id is null or assignee_member_id > 0) and ((handoff_reason is null and handoff_requested_at is null) or (handoff_reason is not null and handoff_requested_at is not null))),
        constraint ck_support_conversation_inquiry check ((inquiry_category is null and inquiry_urgency is null) or (inquiry_category is not null and inquiry_urgency is not null)),
        constraint ck_support_conversation_open check ((status in ('RESOLVED','CLOSED') and open_member_id is null and open_guest_session_id is null) or (status not in ('RESOLVED','CLOSED') and ((member_id is not null and open_member_id = member_id and open_guest_session_id is null) or (guest_session_id is not null and open_guest_session_id = guest_session_id and open_member_id is null))))
    );

    comment on table support.support_conversation is
        '고객 상담 대화';

    comment on column support.support_conversation.id is
        '대화 아이디 (Snowflake)';

    comment on column support.support_conversation.created_at is
        '생성 시각';

    comment on column support.support_conversation.updated_at is
        '수정 시각';

    comment on column support.support_conversation.assignee_member_id is
        '담당 상담원 아이디 (외부 FK: auth-service member.id), 수락 전 null';

    comment on column support.support_conversation.channel is
        '상담 채널';

    comment on column support.support_conversation.guest_session_id is
        '비회원 세션 아이디 (FK: support_guest_session.id)';

    comment on column support.support_conversation.handoff_reason is
        '상담원 이관 진입 경로, 이관 전 · 취소 후 null';

    comment on column support.support_conversation.handoff_requested_at is
        '상담원 이관 요청 시각 (UTC), 이관 사유와 함께 채운다';

    comment on column support.support_conversation.inquiry_category is
        '고객 메시지의 문의 분류, 고객 메시지가 없거나 분류를 남기기 전 대화는 null';

    comment on column support.support_conversation.inquiry_urgency is
        '대화의 가장 높은 문의 긴급도, 문의 분류와 함께 채운다';

    comment on column support.support_conversation.last_seq is
        '마지막 메시지 순번, 신규 대화는 0';

    comment on column support.support_conversation.locale is
        '상담 언어';

    comment on column support.support_conversation.member_id is
        '회원 아이디 (외부 FK: auth-service member.id)';

    comment on column support.support_conversation.open_guest_session_id is
        '열린 대화의 비회원 세션 아이디 — 해결 · 종료면 null (세션당 열린 대화 1개 유니크)';

    comment on column support.support_conversation.open_member_id is
        '열린 대화의 회원 아이디 — 해결 · 종료면 null (회원당 열린 대화 1개 유니크)';

    comment on column support.support_conversation.status is
        '상담 상태';

    comment on column support.support_conversation.version is
        '낙관적 락 버전';

    create table support.support_conversation_event (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        actor_member_id bigint,
        actor_type varchar(20) not null check ((actor_type in ('CUSTOMER','GUEST','ADMIN','SYSTEM'))),
        assignee_member_id bigint,
        conversation_id bigint not null,
        from_status varchar(20) not null check ((from_status in ('AI_ACTIVE','WAITING_AGENT','HUMAN_ACTIVE','RESOLVED','CLOSED'))),
        kind varchar(30) not null check ((kind in ('HANDOFF_REQUESTED','HANDOFF_CANCELLED','ASSIGNED','STATUS_CHANGED'))),
        occurred_at timestamp(6) with time zone not null,
        reason varchar(20) check ((reason in ('CUSTOMER_REQUEST','AI_DECISION','AI_FAILURE'))),
        reason_detail varchar(30) check ((reason_detail in ('INCIDENT','SENSITIVE_INFO','MONETARY','APPROVAL','ORDER_CHANGE','RETURN_EXCHANGE','COMPLAINT'))),
        to_status varchar(20) not null check ((to_status in ('AI_ACTIVE','WAITING_AGENT','HUMAN_ACTIVE','RESOLVED','CLOSED'))),
        primary key (id),
        constraint ck_support_conversation_event_state check (id > 0 and conversation_id > 0 and (from_status <> to_status or (kind = 'ASSIGNED' and actor_type = 'ADMIN' and from_status = 'HUMAN_ACTIVE' and to_status = 'HUMAN_ACTIVE')) and ((actor_type in ('CUSTOMER', 'ADMIN') and actor_member_id is not null and actor_member_id > 0) or (actor_type in ('GUEST', 'SYSTEM') and actor_member_id is null)) and ((kind = 'HANDOFF_REQUESTED' and reason is not null) or (kind <> 'HANDOFF_REQUESTED' and reason is null)) and ((kind = 'ASSIGNED' and assignee_member_id is not null and assignee_member_id > 0) or (kind <> 'ASSIGNED' and assignee_member_id is null))),
        constraint ck_support_conversation_event_reason_detail check (reason_detail is null or (kind = 'HANDOFF_REQUESTED' and reason = 'AI_DECISION'))
    );

    comment on table support.support_conversation_event is
        '상담 대화 상태 전이 기록 (추가만 한다)';

    comment on column support.support_conversation_event.id is
        '기록 아이디 (Snowflake)';

    comment on column support.support_conversation_event.created_at is
        '생성 시각';

    comment on column support.support_conversation_event.updated_at is
        '수정 시각';

    comment on column support.support_conversation_event.actor_member_id is
        '바꾼 회원 · 운영자 아이디 (외부 FK: auth-service member.id), 비회원 · 시스템이면 null';

    comment on column support.support_conversation_event.actor_type is
        '바꾼 주체 유형';

    comment on column support.support_conversation_event.assignee_member_id is
        '수락으로 정해진 담당 상담원 아이디 (외부 FK: auth-service member.id), 수락 기록에만 있다';

    comment on column support.support_conversation_event.conversation_id is
        '대화 아이디 (FK: support_conversation.id)';

    comment on column support.support_conversation_event.from_status is
        '이전 상태';

    comment on column support.support_conversation_event.kind is
        '전이 종류';

    comment on column support.support_conversation_event.occurred_at is
        '전이 시각 (UTC)';

    comment on column support.support_conversation_event.reason is
        '상담원 이관 진입 경로, 이관 요청 기록에만 있다';

    comment on column support.support_conversation_event.reason_detail is
        'AI 판단 이관의 세부 사유, AI_DECISION 이관 기록에만 있다 (세부 사유 저장 전 기록은 null)';

    comment on column support.support_conversation_event.to_status is
        '바뀐 상태';

    create table support.support_conversation_retention_hold (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        active_conversation_id bigint,
        conversation_id bigint not null,
        placed_at timestamp(6) with time zone not null,
        placed_by_member_id bigint not null,
        reason varchar(32) not null check ((reason in ('CUSTOMER_DISPUTE','PAYMENT_DISPUTE','LEGAL_REQUEST','INCIDENT_INVESTIGATION'))),
        release_reason varchar(32) check ((release_reason in ('REASON_ENDED','PLACED_BY_MISTAKE'))),
        released_at timestamp(6) with time zone,
        released_by_member_id bigint,
        version bigint not null,
        primary key (id),
        constraint uk_support_conversation_retention_hold_active_conversation_id unique (active_conversation_id),
        constraint ck_support_conversation_retention_hold_state check (id > 0 and conversation_id > 0 and placed_by_member_id > 0 and ((active_conversation_id is not null and active_conversation_id = conversation_id and release_reason is null and released_by_member_id is null and released_at is null) or (active_conversation_id is null and release_reason is not null and released_by_member_id is not null and released_by_member_id > 0 and released_at is not null and released_at >= placed_at)))
    );

    comment on table support.support_conversation_retention_hold is
        '상담 본문 보존 정리 보류 (한 행이 보류 한 번)';

    comment on column support.support_conversation_retention_hold.id is
        '보류 아이디 (Snowflake)';

    comment on column support.support_conversation_retention_hold.created_at is
        '생성 시각';

    comment on column support.support_conversation_retention_hold.updated_at is
        '수정 시각';

    comment on column support.support_conversation_retention_hold.active_conversation_id is
        '걸려 있는 보류의 대화 아이디 — 풀면 null (대화당 걸린 보류 1개 유니크)';

    comment on column support.support_conversation_retention_hold.conversation_id is
        '대화 아이디 (FK: support_conversation.id)';

    comment on column support.support_conversation_retention_hold.placed_at is
        '보류한 시각 (UTC)';

    comment on column support.support_conversation_retention_hold.placed_by_member_id is
        '보류한 운영자 아이디 (외부 FK: auth-service member.id)';

    comment on column support.support_conversation_retention_hold.reason is
        '보류 사유';

    comment on column support.support_conversation_retention_hold.release_reason is
        '해제 사유, 걸려 있으면 null';

    comment on column support.support_conversation_retention_hold.released_at is
        '해제한 시각 (UTC), 걸려 있으면 null';

    comment on column support.support_conversation_retention_hold.released_by_member_id is
        '해제한 운영자 아이디 (외부 FK: auth-service member.id), 걸려 있으면 null';

    comment on column support.support_conversation_retention_hold.version is
        '낙관적 락 버전';

    create table support.support_cs_daily_metrics (
        metric_date date not null,
        ai_usage_captured_at timestamp(6) with time zone,
        ai_usage_groups jsonb,
        as_of timestamp(6) with time zone not null,
        closed_count bigint not null,
        handoff_requested_count bigint not null,
        received_count bigint not null,
        resolved_count bigint not null,
        unconfirmed_ai_closure_candidate_count bigint not null,
        primary key (metric_date),
        constraint ck_support_cs_daily_metrics_counts check (received_count >= 0 and handoff_requested_count between 0 and received_count and resolved_count >= 0 and closed_count >= 0 and unconfirmed_ai_closure_candidate_count between 0 and resolved_count),
        constraint ck_support_cs_daily_metrics_ai_usage_observation check ((ai_usage_captured_at is null) = (ai_usage_groups is null))
    );

    comment on table support.support_cs_daily_metrics is
        '상담 이벤트 일별 집계';

    comment on column support.support_cs_daily_metrics.metric_date is
        '일별 집계 기준일 (Asia/Seoul)';

    comment on column support.support_cs_daily_metrics.ai_usage_captured_at is
        '같은 집계 컷오프로 보존된 AI 사용량 원장을 실제 확인한 UTC 시각';

    comment on column support.support_cs_daily_metrics.ai_usage_groups is
        '확인한 기능 공급자 모델 통화별 AI 토큰과 비용 그룹, 빈 배열은 미관측';

    comment on column support.support_cs_daily_metrics.as_of is
        '제외 경계인 관측 기준 시각 (UTC, 마이크로초)';

    comment on column support.support_cs_daily_metrics.closed_count is
        '첫 종료 전이가 CLOSED인 대화 수';

    comment on column support.support_cs_daily_metrics.handoff_requested_count is
        '접수 대화 중 이관 요청이 관측된 대화 수';

    comment on column support.support_cs_daily_metrics.received_count is
        '최초 고객 메시지 기준 상담 접수 건수 및 이관률 분모';

    comment on column support.support_cs_daily_metrics.resolved_count is
        '첫 종료 전이가 RESOLVED인 대화 수';

    comment on column support.support_cs_daily_metrics.unconfirmed_ai_closure_candidate_count is
        'AI 미확인 종료 후보 수';

    create table support.support_cs_message_feedback (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        conversation_id bigint not null,
        masked_memo varchar(500),
        message_id bigint not null,
        reason varchar(24) not null check ((reason in ('WRONG_ANSWER','NO_EVIDENCE','POLICY_VIOLATION'))),
        reviewer_member_id bigint not null,
        primary key (id),
        constraint uk_support_cs_message_feedback_message_id_reviewer_member_id unique (message_id, reviewer_member_id),
        constraint ck_support_cs_message_feedback_state check (id > 0 and conversation_id > 0 and message_id > 0 and reviewer_member_id > 0 and (masked_memo is null or length(trim(masked_memo)) > 0))
    );

    comment on table support.support_cs_message_feedback is
        '상담 AI 메시지의 운영자 피드백 (추가만 한다)';

    comment on column support.support_cs_message_feedback.id is
        '피드백 아이디 (Snowflake)';

    comment on column support.support_cs_message_feedback.created_at is
        '생성 시각';

    comment on column support.support_cs_message_feedback.updated_at is
        '수정 시각';

    comment on column support.support_cs_message_feedback.conversation_id is
        '대화 아이디 (FK: support_conversation.id)';

    comment on column support.support_cs_message_feedback.masked_memo is
        '저장 전에 마스킹한 선택 메모';

    comment on column support.support_cs_message_feedback.message_id is
        '피드백 대상 AI 메시지 아이디 (FK: support_message.id)';

    comment on column support.support_cs_message_feedback.reason is
        '운영자 피드백 사유';

    comment on column support.support_cs_message_feedback.reviewer_member_id is
        '피드백 작성 운영자 아이디 (외부 FK: auth-service member.id)';

    create table support.support_guest_session (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        expires_at timestamp(6) with time zone not null,
        revoked_at timestamp(6) with time zone,
        token_hash varchar(43) not null,
        version bigint not null,
        primary key (id),
        constraint uk_support_guest_session_token_hash unique (token_hash),
        constraint ck_support_guest_session_state check (id > 0 and length(token_hash) = 43)
    );

    comment on table support.support_guest_session is
        '비회원 상담 자격 증명';

    comment on column support.support_guest_session.id is
        '비회원 세션 아이디 (Snowflake)';

    comment on column support.support_guest_session.created_at is
        '생성 시각';

    comment on column support.support_guest_session.updated_at is
        '수정 시각';

    comment on column support.support_guest_session.expires_at is
        '자격 증명 절대 만료 시각 (UTC)';

    comment on column support.support_guest_session.revoked_at is
        '자격 증명 폐기 시각 (UTC)';

    comment on column support.support_guest_session.token_hash is
        'SHA-256 자격 증명 지문, 토큰 원문 미저장';

    comment on column support.support_guest_session.version is
        '낙관적 락 버전';

    create table support.support_message (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        author_guest_session_id bigint,
        author_member_id bigint,
        author_type varchar(20) not null check ((author_type in ('CUSTOMER','AGENT','AI'))),
        catalog_evidence_hash varchar(64),
        catalog_source_id varchar(64),
        client_message_id varchar(36),
        content varchar(2000) not null,
        conversation_id bigint not null,
        knowledge_document_id bigint,
        knowledge_revision_number integer,
        seq bigint not null,
        shipment_answer boolean default false not null,
        source_customer_message_id bigint,
        status varchar(20) not null check ((status in ('COMPLETED'))),
        primary key (id),
        constraint uk_support_message_conversation_id_seq unique (conversation_id, seq),
        constraint uk_support_message_conversation_id_client_message_id unique (conversation_id, client_message_id),
        constraint uk_support_message_conversation_id_source_customer_message_id unique (conversation_id, source_customer_message_id),
        constraint ck_support_message_state check (id > 0 and conversation_id > 0 and seq > 0 and length(trim(content)) > 0 and ((author_type = 'AI' and author_member_id is null and author_guest_session_id is null and client_message_id is null and source_customer_message_id is not null and source_customer_message_id > 0) or (author_type in ('CUSTOMER', 'AGENT') and client_message_id is not null and source_customer_message_id is null and ((author_member_id is not null and author_member_id > 0 and author_guest_session_id is null) or (author_member_id is null and author_guest_session_id is not null and author_guest_session_id > 0))))),
        constraint ck_support_message_agent_author check (author_type <> 'AGENT' or author_member_id is not null),
        constraint ck_support_message_faq_evidence check ((knowledge_document_id is null and knowledge_revision_number is null) or (author_type = 'AI' and knowledge_document_id is not null and knowledge_document_id > 0 and knowledge_revision_number is not null and knowledge_revision_number > 0)),
        constraint ck_support_message_shipment_answer check (shipment_answer = false or (author_type = 'AI' and knowledge_document_id is null and knowledge_revision_number is null)),
        constraint ck_support_message_catalog_evidence check ((catalog_source_id is null and catalog_evidence_hash is null) or (author_type = 'AI' and knowledge_document_id is null and knowledge_revision_number is null and shipment_answer = false and catalog_source_id is not null and catalog_evidence_hash is not null and length(catalog_evidence_hash) = 64))
    );

    comment on table support.support_message is
        '고객 상담 메시지';

    comment on column support.support_message.id is
        '메시지 아이디 (Snowflake)';

    comment on column support.support_message.created_at is
        '생성 시각';

    comment on column support.support_message.updated_at is
        '수정 시각';

    comment on column support.support_message.author_guest_session_id is
        '원 작성 비회원 세션 아이디 (FK: support_guest_session.id)';

    comment on column support.support_message.author_member_id is
        '원 작성 회원 아이디 (외부 FK: auth-service member.id)';

    comment on column support.support_message.author_type is
        '원 작성자 유형';

    comment on column support.support_message.catalog_evidence_hash is
        '공개 상품 답변을 만든 근거 JSON 의 SHA-256 (소문자 hex)';

    comment on column support.support_message.catalog_source_id is
        '공개 상품 답변의 출처 (public-product:<id> · public-size-chart:<id>, 외부 참조: product-service product.id)';

    comment on column support.support_message.client_message_id is
        '대화별 멱등 요청 키 (canonical lowercase UUID)';

    comment on column support.support_message.content is
        'NFKC 정규화 및 개인정보 마스킹된 본문';

    comment on column support.support_message.conversation_id is
        '대화 아이디 (FK: support_conversation.id)';

    comment on column support.support_message.knowledge_document_id is
        'FAQ 답변 근거 문서 아이디 (knowledge_document.id 참조값)';

    comment on column support.support_message.knowledge_revision_number is
        'FAQ 답변 근거 문서 리비전 번호';

    comment on column support.support_message.seq is
        '대화별 단조 증가 순번';

    comment on column support.support_message.shipment_answer is
        '회원 대화에 공개하는 배송 상태 자동 답변 여부';

    comment on column support.support_message.source_customer_message_id is
        'AI 답변을 생성한 같은 대화의 고객 메시지 아이디';

    comment on column support.support_message.status is
        '메시지 완료 상태';

    create index idx_knowledge_document_locale_published_revision_id
       on support.knowledge_document (locale, published_revision, id);

    create index idx_knowledge_revision_status_valid_from_valid_to_id
       on support.knowledge_revision (status, valid_from, valid_to, id);

    create index idx_outbox_published_at_available_at
       on support.outbox (published_at, available_at);

    create index idx_support_conversation_status_handoff_requested_at_id
       on support.support_conversation (status, handoff_requested_at, id);

    create index idx_support_conversation_member_id_id
       on support.support_conversation (member_id, id);

    create index idx_support_conversation_guest_session_id_id
       on support.support_conversation (guest_session_id, id);

    create index idx_support_conversation_event_conversation_id_id
       on support.support_conversation_event (conversation_id, id);

    create index idx_support_conversation_retention_hold_conversation_id_id
       on support.support_conversation_retention_hold (conversation_id, id);

    create index idx_support_cs_message_feedback_created_at_id
       on support.support_cs_message_feedback (created_at, id);
