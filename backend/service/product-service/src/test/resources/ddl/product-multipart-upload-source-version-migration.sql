-- #1960 상품 서비스 배포 전에 환경의 기존 product 스키마에 적용한다.
set client_encoding = 'UTF8';
begin;

alter table product.multipart_upload_session
    add column versioned_source_required boolean default false not null,
    add column source_version_id uuid,
    add column source_etag varchar(1024);

comment on column product.multipart_upload_session.versioned_source_required is
    '원본 스토리지 버전의 고정이 필요한 세션 여부';
comment on column product.multipart_upload_session.source_version_id is
    '조립 응답에서 확인한 격리 원본 스토리지 버전 ID';
comment on column product.multipart_upload_session.source_etag is
    '조립 응답에서 확인한 격리 원본 ETag';

commit;
