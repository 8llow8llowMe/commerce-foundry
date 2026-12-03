-- #472 상담 AI 메시지 운영자 피드백 추가. 기존 support 스키마의 증분이다.
set client_encoding = 'UTF8';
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
    '대화 아이디 (support_conversation.id 참조값)';

comment on column support.support_cs_message_feedback.masked_memo is
    '저장 전에 마스킹한 선택 메모';

comment on column support.support_cs_message_feedback.message_id is
    '피드백 대상 AI 메시지 아이디 (support_message.id 참조값)';

comment on column support.support_cs_message_feedback.reason is
    '운영자 피드백 사유';

comment on column support.support_cs_message_feedback.reviewer_member_id is
    '피드백 작성 운영자 아이디 (auth-service member.id 참조값)';

commit;
