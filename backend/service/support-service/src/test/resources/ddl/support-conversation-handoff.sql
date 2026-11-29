-- #471 A1 상담원 이관 상태 머신 — 운영 · dev 수동 적용 DDL (UTF-8, psql -v ON_ERROR_STOP=1 -f)
-- 정본은 ConversationEntity · ConversationEventEntity 와 스냅숏 ddl/support-schema.sql 이다.
-- 앱 배포 전에 적용한다. 기존 대화 행은 새 칸이 모두 null 이라 새 check 를 통과한다.
-- dev 의 ddl-auto=update 는 칸 · 테이블은 만들지만 check 이름 · 인덱스를 스냅숏과 같게 만들지 않으므로 dev 도 이 스크립트를 쓴다.

begin;
set local lock_timeout = '5s';

alter table support.support_conversation
    add column assignee_member_id bigint,
    add column handoff_reason varchar(20) check ((handoff_reason in ('CUSTOMER_REQUEST','AI_DECISION','AI_FAILURE'))),
    add column handoff_requested_at timestamp(6) with time zone,
    add constraint ck_support_conversation_handoff check ((assignee_member_id is null or assignee_member_id > 0) and ((handoff_reason is null and handoff_requested_at is null) or (handoff_reason is not null and handoff_requested_at is not null)));

comment on column support.support_conversation.assignee_member_id is
    '담당 상담원 아이디 (외부 FK: auth-service member.id), 수락 전 null';

comment on column support.support_conversation.handoff_reason is
    '상담원 이관 진입 경로, 이관 전 · 취소 후 null';

comment on column support.support_conversation.handoff_requested_at is
    '상담원 이관 요청 시각 (UTC), 이관 사유와 함께 채운다';

create index idx_support_conversation_status_handoff_requested_at_id
    on support.support_conversation (status, handoff_requested_at, id);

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
    to_status varchar(20) not null check ((to_status in ('AI_ACTIVE','WAITING_AGENT','HUMAN_ACTIVE','RESOLVED','CLOSED'))),
    primary key (id),
    constraint ck_support_conversation_event_state check (id > 0 and conversation_id > 0 and from_status <> to_status and ((actor_type in ('CUSTOMER', 'ADMIN') and actor_member_id is not null and actor_member_id > 0) or (actor_type in ('GUEST', 'SYSTEM') and actor_member_id is null)) and ((kind = 'HANDOFF_REQUESTED' and reason is not null) or (kind <> 'HANDOFF_REQUESTED' and reason is null)) and ((kind = 'ASSIGNED' and assignee_member_id is not null and assignee_member_id > 0) or (kind <> 'ASSIGNED' and assignee_member_id is null)))
);

comment on table support.support_conversation_event is
    '상담 대화 상태 전이 기록 (추가만 한다)';
comment on column support.support_conversation_event.id is '기록 아이디 (Snowflake)';
comment on column support.support_conversation_event.created_at is '생성 시각';
comment on column support.support_conversation_event.updated_at is '수정 시각';
comment on column support.support_conversation_event.actor_member_id is
    '바꾼 회원 · 운영자 아이디 (외부 FK: auth-service member.id), 비회원 · 시스템이면 null';
comment on column support.support_conversation_event.actor_type is '바꾼 주체 유형';
comment on column support.support_conversation_event.assignee_member_id is
    '수락으로 정해진 담당 상담원 아이디 (외부 FK: auth-service member.id), 수락 기록에만 있다';
comment on column support.support_conversation_event.conversation_id is '대화 아이디 (FK: support_conversation.id)';
comment on column support.support_conversation_event.from_status is '이전 상태';
comment on column support.support_conversation_event.kind is '전이 종류';
comment on column support.support_conversation_event.occurred_at is '전이 시각 (UTC)';
comment on column support.support_conversation_event.reason is '상담원 이관 진입 경로, 이관 요청 기록에만 있다';
comment on column support.support_conversation_event.to_status is '바뀐 상태';

create index idx_support_conversation_event_conversation_id_id
    on support.support_conversation_event (conversation_id, id);

commit;
