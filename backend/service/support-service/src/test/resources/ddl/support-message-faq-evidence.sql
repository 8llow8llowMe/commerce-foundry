-- #222 게시 FAQ 응답의 문서·리비전 증거. #999가 반영된 환경에서 support-service 기동 전에 적용한다.
set client_encoding = 'UTF8';
begin;

alter table support.support_message
    add column knowledge_document_id bigint,
    add column knowledge_revision_number integer,
    add constraint ck_support_message_faq_evidence check ((knowledge_document_id is null and knowledge_revision_number is null) or (author_type = 'AI' and knowledge_document_id is not null and knowledge_document_id > 0 and knowledge_revision_number is not null and knowledge_revision_number > 0));

comment on column support.support_message.knowledge_document_id is 'FAQ 답변 근거 문서 아이디 (knowledge_document.id 참조값)';
comment on column support.support_message.knowledge_revision_number is 'FAQ 답변 근거 문서 리비전 번호';

commit;
