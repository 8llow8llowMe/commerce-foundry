-- #222 공개 상품 · 사이즈표 근거 답변의 출처 증거. support-message-shipment-answer.sql 이 반영된 환경에서 support-service 배포 전에 적용한다.
set client_encoding = 'UTF8';
begin;

alter table support.support_message
    add column catalog_source_id varchar(64),
    add column catalog_evidence_hash varchar(64),
    add constraint ck_support_message_catalog_evidence check ((catalog_source_id is null and catalog_evidence_hash is null) or (author_type = 'AI' and knowledge_document_id is null and knowledge_revision_number is null and shipment_answer = false and catalog_source_id is not null and catalog_evidence_hash is not null));

comment on column support.support_message.catalog_source_id is '공개 상품 답변의 출처 (public-product:<id> · public-size-chart:<id>, 외부 참조: product-service product.id)';
comment on column support.support_message.catalog_evidence_hash is '공개 상품 답변을 만든 근거 JSON 의 SHA-256 (소문자 hex)';

commit;
