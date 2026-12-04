-- #795: 새 payment-service 기동 전에 1회 적용. 애플리케이션 롤백 시에도 기존 근거는 보존한다.
set client_encoding = 'UTF8';
begin;
set local lock_timeout = '5s';

    create table payment.payment_manual_no_refund_evidence (
        claim_id bigint not null,
        actor_id bigint not null,
        memo varchar(200) not null,
        payment_id bigint not null,
        recorded_at timestamp(6) with time zone not null,
        source varchar(20) not null check ((source in ('PG_CONSOLE'))),
        primary key (claim_id),
        constraint ck_payment_manual_no_refund_evidence_values check (claim_id > 0 and payment_id > 0 and actor_id > 0 and length(trim(memo)) > 0)
    );

    comment on table payment.payment_manual_no_refund_evidence is
        '수동 무환불 봉인 최초 확인 근거';

    comment on column payment.payment_manual_no_refund_evidence.claim_id is
        '클레임 아이디 (FK: payment_cancel.claim_id)';

    comment on column payment.payment_manual_no_refund_evidence.actor_id is
        '확인 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column payment.payment_manual_no_refund_evidence.memo is
        '확인 메모. 개인정보 입력 금지';

    comment on column payment.payment_manual_no_refund_evidence.payment_id is
        '결제 아이디 (FK: payment.id)';

    comment on column payment.payment_manual_no_refund_evidence.recorded_at is
        'payment 근거 기록 시각';

    comment on column payment.payment_manual_no_refund_evidence.source is
        '확인 출처';

commit;
