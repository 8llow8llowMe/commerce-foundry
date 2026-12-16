-- #472 상담 AI 메시지 운영자 피드백 — 운영 · dev 수동 적용 DDL (1회).
-- 정본은 CsMessageFeedbackEntity 와 스냅숏 ddl/support-schema.sql 이다. 새 테이블 하나만 만들고 기존 support 테이블의 행 · 제약은 바꾸지 않는다.
-- 운영(ddl-auto=none)은 피드백 어드민 API 플래그(support.ai-feedback.enabled, 기본 false)를 켜기 전에 적용한다 — 플래그가 꺼져 있으면 이 테이블을 읽고 쓰는 경로가 없어 테이블이 없어도 기동 · 기존 기능은 그대로다.
-- dev(ddl-auto=update)는 새 앱이 기동하면서 같은 테이블을 만든다. 앱 배포 전에 적용하고, 이미 만들어졌으면 적용하지 않는다(preflight 로 확인).
-- 적용: psql -v ON_ERROR_STOP=1 -f support-cs-message-feedback.sql. 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다. 성공 뒤 재실행하지 않는다(테이블이 있어 실패한다).
set client_encoding = 'UTF8';

-- preflight (읽기 전용): 같은 이름의 테이블이 아직 없어야 한다. 기대 결과: 1행 null. null 이 아니면 적용을 멈춘다.
select to_regclass('support.support_cs_message_feedback');

begin;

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

create index idx_support_cs_message_feedback_created_at_id
   on support.support_cs_message_feedback (created_at, id);

commit;
