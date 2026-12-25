-- #879: 새 payment-service 기동 전에 1회 적용. 애플리케이션 롤백 시에도 기존 근거는 보존한다.
set client_encoding = 'UTF8';
begin;
set local lock_timeout = '5s';

    create table payment.payment_unreconciled_refund_evidence (
        claim_id bigint not null,
        actor_id bigint not null,
        payment_id bigint not null,
        reason varchar(200) not null,
        recorded_at timestamp(6) with time zone not null,
        refunded_on date not null,
        transfer_reference varchar(50) not null,
        primary key (claim_id),
        constraint ck_payment_unreconciled_refund_evidence_values check (claim_id > 0 and payment_id > 0 and actor_id > 0 and length(trim(reason)) > 0 and length(transfer_reference) > 0)
    );

    comment on table payment.payment_unreconciled_refund_evidence is
        '결제사 대조 없이 기록한 PG 밖 환불의 최초 근거';

    comment on column payment.payment_unreconciled_refund_evidence.claim_id is
        '클레임 아이디 (FK: payment_cancel.claim_id)';

    comment on column payment.payment_unreconciled_refund_evidence.actor_id is
        '확정 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column payment.payment_unreconciled_refund_evidence.payment_id is
        '결제 아이디 (FK: payment.id)';

    comment on column payment.payment_unreconciled_refund_evidence.reason is
        '환불 확정 사유. 개인정보 입력 금지';

    comment on column payment.payment_unreconciled_refund_evidence.recorded_at is
        'payment 근거 기록 시각';

    comment on column payment.payment_unreconciled_refund_evidence.refunded_on is
        '관리자가 신고한 환불일. 시간대 없는 날짜';

    comment on column payment.payment_unreconciled_refund_evidence.transfer_reference is
        '이체 확인번호. 계좌번호 입력 금지';

commit;
