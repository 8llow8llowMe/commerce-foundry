-- #910 B1 실행 후 전체 엔티티 validate에 필요한 관측 전용 스키마. order-schema.sql의 PostgreSQL DDL과 같다.

create table orders.manual_refund_observation (
    claim_id bigint not null,
    first_observed_at timestamp(6) with time zone not null,
    last_observed_at timestamp(6) with time zone not null,
    order_id bigint,
    payment_id bigint not null,
    reason varchar(24) not null check ((reason in ('CORRELATION_ERROR','PERMANENT_DIVERGENCE','RESTORATION_FAILED','ORDER_CLEANUP_FAILED','PENDING'))),
    source_status varchar(24) not null check ((source_status in ('EXTERNAL_PG_REFUNDED','OFF_PG_REFUNDED'))),
    visible boolean not null,
    primary key (claim_id),
    constraint ck_manual_refund_observation_identifiers check (claim_id > 0 and payment_id > 0 and (order_id is null or order_id > 0)),
    constraint ck_manual_refund_observation_time check (first_observed_at <= last_observed_at)
);

comment on column orders.manual_refund_observation.claim_id is
    '결제 원장 클레임 아이디 (외부 FK: payment-service payment_cancel.claim_id)';

comment on column orders.manual_refund_observation.order_id is
    '연결이 확인된 주문 아이디 (FK: orders.id)';

comment on column orders.manual_refund_observation.payment_id is
    '결제 아이디 (외부 FK: payment-service payment.id)';

create table orders.manual_refund_scan_cursor (
    id smallint not null,
    after_claim_id bigint not null,
    generation bigint not null,
    upper_claim_id bigint,
    primary key (id),
    constraint ck_manual_refund_scan_cursor_singleton check (id = 1),
    constraint ck_manual_refund_scan_cursor_generation check (generation > 0),
    constraint ck_manual_refund_scan_cursor_position check ((after_claim_id = 0 and upper_claim_id is null) or (after_claim_id > 0 and upper_claim_id is not null and upper_claim_id > after_claim_id))
);

create index idx_manual_refund_observation_visible_claim_id
   on orders.manual_refund_observation (visible, claim_id);
