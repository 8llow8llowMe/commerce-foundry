set client_encoding = 'UTF8';
begin;

alter table support.support_message
    add column shipment_answer boolean default false not null,
    add constraint ck_support_message_shipment_answer check
        (shipment_answer = false or (author_type = 'AI' and knowledge_document_id is null and knowledge_revision_number is null));
comment on column support.support_message.shipment_answer is '회원 대화에 공개하는 배송 상태 자동 답변 여부';

commit;
