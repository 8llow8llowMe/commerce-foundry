-- #815 재주문 설명 작업 영수증 운영 적용 DDL.
-- 내부 요청은 기능이 꺼져 있어도 기존 영수증을 읽으므로 애플리케이션 배포 전에 적용한다.
-- 종료 작업도 같은 영수증으로 재생한다. 기존 작업 영수증과 같이 job_id는 논리 참조로 저장한다.
-- 적용: psql -v ON_ERROR_STOP=1 -f reorder-explanation-registration.sql
set client_encoding = 'UTF8';

begin;
set local lock_timeout = '5s';

create table operations.reorder_explanation_registration (
    sku_id bigint not null,
    calculated_at timestamp(6) with time zone not null,
    recipe_version varchar(64) not null,
    job_id bigint not null,
    requested_by_member_id bigint not null,
    primary key (sku_id, calculated_at, recipe_version),
    constraint uk_reorder_explanation_registration_job_id unique (job_id),
    constraint ck_reorder_explanation_registration_ids check (sku_id > 0 and requested_by_member_id > 0 and job_id > 0)
);

comment on table operations.reorder_explanation_registration is '세대·레시피별 재주문 설명 작업 등록 영수증';
comment on column operations.reorder_explanation_registration.sku_id is '상품 스냅숏의 SKU 식별자 (외부 FK: product-service sku.id)';
comment on column operations.reorder_explanation_registration.calculated_at is '상품 추천 스냅숏의 계산 시각';
comment on column operations.reorder_explanation_registration.recipe_version is '서버가 지정한 설명 레시피 버전';
comment on column operations.reorder_explanation_registration.job_id is '등록된 작업 식별자 (FK: operations.job.id)';
comment on column operations.reorder_explanation_registration.requested_by_member_id is '최초 운영자 식별자 (외부 FK: auth-service member.id)';

commit;
