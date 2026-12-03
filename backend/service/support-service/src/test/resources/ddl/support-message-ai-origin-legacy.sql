create schema support;

create table support.support_message (
    id bigint not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone not null,
    author_guest_session_id bigint,
    author_member_id bigint,
    author_type varchar(20) not null check ((author_type in ('CUSTOMER','AGENT'))),
    client_message_id varchar(36) not null,
    content varchar(2000) not null,
    conversation_id bigint not null,
    seq bigint not null,
    status varchar(20) not null check ((status in ('COMPLETED'))),
    primary key (id),
    constraint uk_support_message_conversation_id_seq unique (conversation_id, seq),
    constraint uk_support_message_conversation_id_client_message_id unique (conversation_id, client_message_id),
    constraint ck_support_message_state check (id > 0 and conversation_id > 0 and seq > 0 and length(trim(content)) > 0 and ((author_member_id is not null and author_member_id > 0 and author_guest_session_id is null) or (author_member_id is null and author_guest_session_id is not null and author_guest_session_id > 0))),
    constraint ck_support_message_agent_author check (author_type <> 'AGENT' or author_member_id is not null)
);
