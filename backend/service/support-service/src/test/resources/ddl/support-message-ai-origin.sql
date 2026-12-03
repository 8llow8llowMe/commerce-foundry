set client_encoding = 'UTF8';
begin;
alter table support.support_message
    add column source_customer_message_id bigint,
    alter column client_message_id drop not null,
    drop constraint support_message_author_type_check,
    drop constraint ck_support_message_state,
    add constraint support_message_author_type_check check ((author_type in ('CUSTOMER','AGENT','AI'))),
    add constraint ck_support_message_state check (id > 0 and conversation_id > 0 and seq > 0 and length(trim(content)) > 0 and ((author_type = 'AI' and author_member_id is null and author_guest_session_id is null and client_message_id is null and source_customer_message_id is not null and source_customer_message_id > 0) or (author_type in ('CUSTOMER', 'AGENT') and client_message_id is not null and source_customer_message_id is null and ((author_member_id is not null and author_member_id > 0 and author_guest_session_id is null) or (author_member_id is null and author_guest_session_id is not null and author_guest_session_id > 0))))),
    add constraint uk_support_message_conversation_id_source_customer_message_id unique (conversation_id, source_customer_message_id);
comment on column support.support_message.source_customer_message_id is
        'AI 답변을 생성한 같은 대화의 고객 메시지 아이디';
commit;
