
    create schema payment;

    create table payment.auto_cancel_cursor (
        lane varchar(16) not null check ((lane in ('REJECTED','LATE_APPROVED','PENDING'))),
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        cycle_upper_id bigint not null,
        due_before timestamp(6) with time zone not null,
        last_id bigint not null,
        version bigint not null,
        primary key (lane),
        constraint ck_auto_cancel_cursor_lane check (lane in ('REJECTED','LATE_APPROVED','PENDING')),
        constraint ck_auto_cancel_cursor_bounds check (last_id >= 0 and cycle_upper_id >= last_id)
    );

    comment on table payment.auto_cancel_cursor is
        'Automatic cancellation discovery and execution cursors';

    comment on column payment.auto_cancel_cursor.created_at is
        '생성 시각';

    comment on column payment.auto_cancel_cursor.updated_at is
        '수정 시각';

    create table payment.order_reconciliation_cursor (
        lane varchar(16) not null check ((lane in ('RECONCILE','REJECTED'))),
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        approved_before timestamp(6) with time zone not null,
        cycle_upper_id bigint not null,
        last_id bigint not null,
        version bigint not null,
        primary key (lane),
        constraint ck_order_reconciliation_cursor_lane check (lane in ('RECONCILE','REJECTED')),
        constraint ck_order_reconciliation_cursor_bounds check (last_id >= 0 and cycle_upper_id >= last_id)
    );

    comment on table payment.order_reconciliation_cursor is
        '주문 회신 복구 lane별 영속 순회 커서';

    comment on column payment.order_reconciliation_cursor.lane is
        '독립 처리 lane (RECONCILE 또는 REJECTED)';

    comment on column payment.order_reconciliation_cursor.created_at is
        '생성 시각';

    comment on column payment.order_reconciliation_cursor.updated_at is
        '수정 시각';

    comment on column payment.order_reconciliation_cursor.approved_before is
        'cycle 시작 시 strict 승인 시각 cutoff (REJECTED는 사용 안 함)';

    comment on column payment.order_reconciliation_cursor.cycle_upper_id is
        'cycle 시작 시 결제 아이디 상한 (0이면 새 cycle)';

    comment on column payment.order_reconciliation_cursor.last_id is
        '예약을 커밋한 마지막 결제 아이디';

    comment on column payment.order_reconciliation_cursor.version is
        '커서 예약 낙관적 락 버전';

    create table payment.outbox (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        aggregate_id varchar(100) not null,
        aggregate_type varchar(50) not null,
        available_at timestamp(6) with time zone not null,
        event_type varchar(100) not null,
        last_error_code varchar(100),
        payload text not null,
        publish_attempts integer not null,
        published_at timestamp(6) with time zone,
        schema_version integer not null,
        version bigint not null,
        primary key (id)
    );

    comment on table payment.outbox is
        '이벤트 발행 대기열 (transactional outbox)';

    comment on column payment.outbox.id is
        'outbox 행 아이디 (Snowflake — 시간순, 같은 키의 발행 순서)';

    comment on column payment.outbox.created_at is
        '생성 시각';

    comment on column payment.outbox.updated_at is
        '수정 시각';

    comment on column payment.outbox.aggregate_id is
        '집합 아이디 — Kafka 키(같은 키는 같은 파티션 · 순서)';

    comment on column payment.outbox.aggregate_type is
        '집합 종류 (예: payment)';

    comment on column payment.outbox.available_at is
        '이 시각부터 보낸다 — 예약 · 재시도 백오프 같은 지연 발행';

    comment on column payment.outbox.event_type is
        '이벤트 종류 — 토픽 끝 토막 (예: payment-approved)';

    comment on column payment.outbox.last_error_code is
        '마지막 발행 실패 코드 (예외 타입 · Kafka 오류 코드만, 메시지 원문 없음)';

    comment on column payment.outbox.payload is
        '이벤트 봉투 JSON (개인정보 원문 없음)';

    comment on column payment.outbox.publish_attempts is
        '실패한 발행 시도 수';

    comment on column payment.outbox.published_at is
        'Kafka 에 보낸 시각. 아직이면 null';

    comment on column payment.outbox.schema_version is
        '페이로드 계약 버전 (1부터)';

    comment on column payment.outbox.version is
        '낙관적 락 버전 — 발행 표시 · 실패 기록이 올린다';

    create table payment.payment (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        abort_reason varchar(30) check ((abort_reason in ('REPREPARED','AMOUNT_CHANGED','ORDER_EXPIRED','ADMIN','RECOVERY_NOT_APPROVED'))),
        active_order_id bigint,
        approval_idempotency_key varchar(36),
        approval_started_at timestamp(6) with time zone,
        approved_at timestamp(6) with time zone,
        easy_pay_provider varchar(50),
        failure_code varchar(100),
        failure_message varchar(510),
        gateway varchar(20) not null check ((gateway in ('TOSS'))),
        member_id bigint not null,
        method varchar(30) check ((method in ('CARD','EASY_PAY','TRANSFER','VIRTUAL_ACCOUNT','MOBILE_PHONE','GIFT_CERTIFICATE','OTHER'))),
        order_id bigint not null,
        order_name varchar(100) not null,
        order_sync_failure_code varchar(30),
        order_synced boolean not null,
        partial_cancelable boolean,
        payment_key varchar(200),
        pg_order_id varchar(64) not null,
        pg_status varchar(30),
        status varchar(20) not null check ((status in ('READY','IN_PROGRESS','DONE','FAILED','UNKNOWN','ABORTED','LATE_APPROVED','PARTIAL_CANCELED','CANCELED','WAITING_FOR_DEPOSIT'))),
        total_amount bigint not null,
        total_currency varchar(3) not null check ((total_currency in ('KRW','USD'))),
        unknown_reason varchar(40) check ((unknown_reason in ('TIMEOUT','SERVER_ERROR','ALREADY_PROCESSED','CONTRACT','APPROVAL_MISMATCH','STALE_IN_PROGRESS','MANUAL_REVIEW'))),
        version bigint not null,
        primary key (id),
        constraint uk_payment_pg_order_id unique (pg_order_id),
        constraint uk_payment_payment_key unique (payment_key),
        constraint uk_payment_active_order_id unique (active_order_id),
        constraint uk_payment_member_approval_key unique (member_id, approval_idempotency_key),
        constraint ck_payment_total_amount_positive check (total_amount > 0),
        constraint ck_payment_pg_order_id_length check (length(pg_order_id) >= 6),
        constraint ck_payment_active_order_id_status check ((status in ('FAILED','ABORTED','LATE_APPROVED') and active_order_id is null) or (status = 'CANCELED' and (failure_code is not null or abort_reason is not null) and active_order_id is null) or (status not in ('FAILED','ABORTED','LATE_APPROVED') and not (status = 'CANCELED' and (failure_code is not null or abort_reason is not null)) and active_order_id is not null and active_order_id = order_id)),
        constraint ck_payment_approval_started_at_key check (approval_started_at is null or payment_key is not null),
        constraint ck_payment_approval_key_payment_key check (approval_idempotency_key is null or payment_key is not null),
        constraint ck_payment_in_progress_fields check (status not in ('IN_PROGRESS','UNKNOWN') or (payment_key is not null and approval_started_at is not null)),
        constraint ck_payment_approved_fields check ((status in ('DONE','LATE_APPROVED','PARTIAL_CANCELED','CANCELED') and payment_key is not null and method is not null and approved_at is not null) or (status not in ('DONE','LATE_APPROVED','PARTIAL_CANCELED','CANCELED') and method is null and approved_at is null and easy_pay_provider is null and pg_status is null)),
        constraint ck_payment_failed_fields check ((failure_message is null or failure_code is not null) and ((status = 'FAILED' and failure_code is not null) or status in ('LATE_APPROVED','CANCELED') or (status not in ('FAILED','LATE_APPROVED','CANCELED') and failure_code is null))),
        constraint ck_payment_unknown_fields check ((status = 'UNKNOWN' and unknown_reason is not null) or (status in ('READY','IN_PROGRESS','ABORTED','WAITING_FOR_DEPOSIT') and unknown_reason is null) or status in ('DONE','FAILED','LATE_APPROVED','PARTIAL_CANCELED','CANCELED')),
        constraint ck_payment_abort_reason_status check ((status = 'ABORTED' and abort_reason is not null) or status in ('LATE_APPROVED','CANCELED') or (status not in ('ABORTED','LATE_APPROVED','CANCELED') and abort_reason is null)),
        constraint ck_payment_late_approved_origin check (status <> 'LATE_APPROVED' or (failure_code is not null and abort_reason is null) or (failure_code is null and abort_reason is not null)),
        constraint ck_payment_order_synced_status check (order_synced = false or status in ('DONE','PARTIAL_CANCELED','CANCELED')),
        constraint ck_payment_order_sync_failure_code_status check (order_sync_failure_code is null or (order_synced = false and status in ('DONE','PARTIAL_CANCELED','CANCELED')))
    );

    comment on table payment.payment is
        '결제 시도 (시도 하나에 한 행, 실패 뒤 재시도는 새 행)';

    comment on column payment.payment.id is
        '결제 시도 아이디 (Snowflake)';

    comment on column payment.payment.created_at is
        '생성 시각';

    comment on column payment.payment.updated_at is
        '수정 시각';

    comment on column payment.payment.abort_reason is
        '결제 시도 중단 사유 (ABORTED 와 ABORTED 에서 온 LATE_APPROVED 만)';

    comment on column payment.payment.active_order_id is
        '활성 결제 시도의 주문 아이디 — FAILED · ABORTED · LATE_APPROVED 면 null, 그 밖은 order_id (주문당 활성 결제 시도 1건)';

    comment on column payment.payment.approval_idempotency_key is
        '마지막 승인 요청의 고객 Idempotency-Key (UUID). 승인 시작 전이면 null — (member_id, 이 값) 유니크로 같은 키의 재요청을 알아본다';

    comment on column payment.payment.approval_started_at is
        '마지막 승인 요청 시작 시각 — IN_PROGRESS 로 남은 행을 복구하는 단서. 되돌린 READY 에도 흔적으로 남는다';

    comment on column payment.payment.approved_at is
        'PG 승인 시각';

    comment on column payment.payment.easy_pay_provider is
        '간편결제 제공자 (예: 카카오페이). 간편결제가 아니면 null';

    comment on column payment.payment.failure_code is
        'PG 거절 코드 (FAILED 와 FAILED 에서 온 LATE_APPROVED 만)';

    comment on column payment.payment.failure_message is
        'PG 거절 메시지 (거절 코드가 있을 때만, 510자에서 자른다)';

    comment on column payment.payment.gateway is
        'PG (TOSS)';

    comment on column payment.payment.member_id is
        '결제한 회원 아이디 (외부 FK: auth-service member.id)';

    comment on column payment.payment.method is
        '승인된 결제수단. 승인 전이면 null';

    comment on column payment.payment.order_id is
        '주문 아이디 (외부 FK: order-service orders.id)';

    comment on column payment.payment.order_name is
        'PG 결제창 주문명 (1~100자)';

    comment on column payment.payment.order_sync_failure_code is
        'order 거절 회신(order-payment-rejected) 사유 코드. 회신 전 · order-paid 수신이면 null';

    comment on column payment.payment.order_synced is
        'order 회신(order-paid)을 받았는가. DONE 계열만 true — false 는 회신 대기 또는 거절 회신(order_sync_failure_code) (LATE_APPROVED 는 회신 대상 아님)';

    comment on column payment.payment.partial_cancelable is
        '승인 때 PG 가 알려 준 부분 취소 가능 여부 (토스 isPartialCancelable). 승인 전 · PG 가 주지 않음 · 이 칸 추가 전 승인이면 null — order 는 null 을 불가로 본다';

    comment on column payment.payment.payment_key is
        'PG 결제키 (승인 시작부터). 승인 시작 전이면 null';

    comment on column payment.payment.pg_order_id is
        'PG 에 보낸 주문번호 (6~64자, 영문 · 숫자 · - · _). 결제 시도 아이디 문자열이다 — 승인 · 취소된 번호는 PG 가 재사용을 거절한다';

    comment on column payment.payment.pg_status is
        '승인 때 PG 가 준 원본 상태 문자열 (대사 · 장애 분석용)';

    comment on column payment.payment.status is
        '결제 상태 (READY / IN_PROGRESS / DONE / FAILED / UNKNOWN / ABORTED / LATE_APPROVED / PARTIAL_CANCELED / CANCELED / WAITING_FOR_DEPOSIT)';

    comment on column payment.payment.total_amount is
        '결제 금액 (0 초과, 최소 화폐 단위). order-service 가 계산한 주문 금액';

    comment on column payment.payment.total_currency is
        '결제 금액 통화';

    comment on column payment.payment.unknown_reason is
        '결과 미확정(UNKNOWN)으로 둔 이유. 재조회로 확정한 뒤(DONE · FAILED 계열)에도 이력으로 남는다';

    comment on column payment.payment.version is
        '낙관적 락 버전';

    create table payment.payment_auto_cancel (
        payment_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        amount bigint,
        attempts integer not null,
        claim_id bigint,
        currency varchar(3) check ((currency in ('KRW','USD'))),
        first_attempt_at timestamp(6) with time zone,
        lease_token varchar(36),
        lease_until timestamp(6) with time zone,
        manual_reason varchar(40),
        next_attempt_at timestamp(6) with time zone not null,
        pg_key varchar(64) not null,
        state varchar(20) not null check ((state in ('PENDING','SUCCEEDED','MANUAL_REVIEW'))),
        transaction_key varchar(64),
        version bigint,
        primary key (payment_id),
        constraint uk_payment_auto_cancel_claim_id unique (claim_id),
        constraint ck_payment_auto_cancel_amount check ((amount is null and currency is null) or (amount is not null and amount > 0 and currency is not null)),
        constraint ck_payment_auto_cancel_claim check ((claim_id is null and amount is null) or (claim_id is not null and claim_id > 0 and amount is not null)),
        constraint ck_payment_auto_cancel_attempts check (attempts >= 0),
        constraint ck_payment_auto_cancel_lease check ((lease_until is null and lease_token is null) or (lease_until is not null and lease_token is not null))
    );

    comment on column payment.payment_auto_cancel.payment_id is
        'Payment ID reference to payment.id (no database FK constraint)';

    comment on column payment.payment_auto_cancel.created_at is
        '생성 시각';

    comment on column payment.payment_auto_cancel.updated_at is
        '수정 시각';

    create table payment.payment_cancel (
        claim_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        amount bigint not null,
        currency varchar(3) not null check ((currency in ('KRW','USD'))),
        payment_id bigint not null,
        status varchar(20) not null check ((status in ('PENDING','SUCCEEDED','REJECTED','VOIDED','EXTERNAL_PG_REFUNDED','OFF_PG_REFUNDED'))),
        version bigint,
        primary key (claim_id),
        constraint ck_payment_cancel_amount_positive check (amount > 0)
    );

    comment on column payment.payment_cancel.created_at is
        '생성 시각';

    comment on column payment.payment_cancel.updated_at is
        '수정 시각';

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

    create table payment.payment_webhook_inbox (
        id bigint not null,
        attempts integer not null,
        available_at timestamp(6) with time zone not null,
        claim_token varchar(36),
        fingerprint varchar(64) not null,
        payment_id bigint not null,
        reason varchar(30) not null check ((reason in ('NONE','SNAPSHOT_CHANGED','PG_RETRY','PG_CONTRACT','PAYMENT_MISSING','UNSUPPORTED_STATE','LATE_APPROVAL','EXHAUSTED'))),
        received_at timestamp(6) with time zone not null,
        state varchar(20) not null check ((state in ('PENDING','PROCESSING','RETRY','COMPLETED','MANUAL_REVIEW'))),
        updated_at timestamp(6) with time zone not null,
        version bigint not null,
        primary key (id),
        constraint uk_payment_webhook_inbox_fingerprint unique (fingerprint),
        constraint ck_payment_webhook_inbox_attempts check (attempts >= 0),
        constraint ck_payment_webhook_inbox_claim check ((state = 'PROCESSING' and claim_token is not null) or (state <> 'PROCESSING' and claim_token is null))
    );

    comment on table payment.payment_webhook_inbox is
        '검증된 로컬 결제 바인딩의 웹훅 조회 작업. 원문 미보관';

    comment on column payment.payment_webhook_inbox.id is
        '수신 작업 아이디 (Snowflake)';

    comment on column payment.payment_webhook_inbox.available_at is
        '다음 시도 시각. 처리 중이면 lease 만료 시각';

    comment on column payment.payment_webhook_inbox.fingerprint is
        '정규화된 이벤트 SHA-256. 로그 출력 금지';

    comment on column payment.payment_webhook_inbox.payment_id is
        '로컬 결제 아이디 (FK: payment.id)';

    create table payment.pg_settlement_item (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        amount bigint not null,
        approved_at timestamp(6) with time zone,
        canceled boolean not null,
        collected_at timestamp(6) with time zone not null,
        currency varchar(3) not null check ((currency in ('KRW','USD'))),
        fee_amount bigint not null,
        method varchar(30) check ((method in ('CARD','EASY_PAY','TRANSFER','VIRTUAL_ACCOUNT','MOBILE_PHONE','GIFT_CERTIFICATE','OTHER'))),
        paid_out_date date,
        pay_out_amount bigint not null,
        payment_key varchar(200) not null,
        pg_order_id varchar(64),
        sold_date date not null,
        transaction_key varchar(64) not null,
        primary key (id),
        constraint uk_pg_settlement_item_transaction_key unique (transaction_key),
        constraint ck_pg_settlement_item_amount_sign check ((canceled = true and amount <= 0) or (canceled = false and amount >= 0))
    );

    comment on table payment.pg_settlement_item is
        'PG 정산 거래 (거래 1건 = 1행, 같은 거래키 재수집은 갱신)';

    comment on column payment.pg_settlement_item.id is
        '정산 거래 아이디 (Snowflake)';

    comment on column payment.pg_settlement_item.created_at is
        '생성 시각';

    comment on column payment.pg_settlement_item.updated_at is
        '수정 시각';

    comment on column payment.pg_settlement_item.amount is
        '거래 금액 (최소 화폐 단위) — 승인 양수, 취소 음수로 정규화';

    comment on column payment.pg_settlement_item.approved_at is
        'PG 승인 시각. 없으면 null';

    comment on column payment.pg_settlement_item.canceled is
        '취소 거래인가';

    comment on column payment.pg_settlement_item.collected_at is
        '처음 수집했거나 내용이 마지막으로 바뀐 수집 시각 (같은 내용 재수집은 바꾸지 않는다)';

    comment on column payment.pg_settlement_item.currency is
        '거래 · 수수료 · 지급 금액 통화';

    comment on column payment.pg_settlement_item.fee_amount is
        '수수료 합계 (fees 공급가 합, 최소 화폐 단위). 저장 · 합계만 한다';

    comment on column payment.pg_settlement_item.method is
        '결제수단. 모르는 값은 OTHER, 없으면 null';

    comment on column payment.pg_settlement_item.paid_out_date is
        '지급 예정일. 없으면 null';

    comment on column payment.pg_settlement_item.pay_out_amount is
        '지급 금액 (최소 화폐 단위). 저장 · 합계만 한다';

    comment on column payment.pg_settlement_item.payment_key is
        'PG 결제키 (결제 기록 payment.payment_key 와 맞춘다 — FK 아님)';

    comment on column payment.pg_settlement_item.pg_order_id is
        'PG 주문번호 (결제 시도 아이디 문자열). 없으면 null';

    comment on column payment.pg_settlement_item.sold_date is
        'PG 매출일 (KST 날짜)';

    comment on column payment.pg_settlement_item.transaction_key is
        'PG 거래키';

    create table payment.processed_event (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        consumer_group varchar(200) not null,
        event_id uuid not null,
        event_type varchar(100) not null,
        processed_at timestamp(6) with time zone not null,
        primary key (id),
        constraint uk_processed_event_consumer_group_event_id unique (consumer_group, event_id)
    );

    comment on table payment.processed_event is
        '처리한 이벤트 기록 (멱등 컨슈머 inbox)';

    comment on column payment.processed_event.id is
        '처리 기록 아이디 (Snowflake)';

    comment on column payment.processed_event.created_at is
        '생성 시각';

    comment on column payment.processed_event.updated_at is
        '수정 시각';

    comment on column payment.processed_event.consumer_group is
        '컨슈머 그룹 (예: commerce-foundry.prod.payment.order-payment-result)';

    comment on column payment.processed_event.event_id is
        '이벤트 아이디 (봉투 eventId)';

    comment on column payment.processed_event.event_type is
        '이벤트 종류 (예: order-paid)';

    comment on column payment.processed_event.processed_at is
        '처리 시각 — 보존 기간 정리 기준';

    create table payment.settlement_day (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        collected_at timestamp(6) with time zone,
        currency varchar(3) not null check ((currency in ('KRW','USD'))),
        fee_total bigint not null,
        item_count integer not null,
        mismatch_count integer not null,
        pay_out_total bigint not null,
        pg_amount_total bigint not null,
        reconciled_at timestamp(6) with time zone,
        run_id bigint,
        run_started_at timestamp(6) with time zone,
        sold_date date not null,
        status varchar(20) not null check ((status in ('COLLECTING','COLLECTED','RECONCILED','FAILED'))),
        version bigint not null,
        primary key (id),
        constraint uk_settlement_day_sold_date_currency unique (sold_date, currency),
        constraint ck_settlement_day_counts_non_negative check (item_count >= 0 and mismatch_count >= 0),
        constraint ck_settlement_day_run_pair check ((run_id is null and run_started_at is null) or (run_id is not null and run_started_at is not null)),
        constraint ck_settlement_day_status_times check ((status <> 'COLLECTING' or run_id is not null) and (status <> 'COLLECTED' or collected_at is not null) and (status <> 'RECONCILED' or (collected_at is not null and reconciled_at is not null)))
    );

    comment on table payment.settlement_day is
        'PG 매출일 하루 · 통화별 정산 요약 (수집 · 대사 상태)';

    comment on column payment.settlement_day.id is
        '매출일 요약 아이디 (Snowflake)';

    comment on column payment.settlement_day.created_at is
        '생성 시각';

    comment on column payment.settlement_day.updated_at is
        '수정 시각';

    comment on column payment.settlement_day.collected_at is
        '마지막 수집 성공 시각. 한 번도 수집하지 못했으면 null';

    comment on column payment.settlement_day.currency is
        '요약 통화 (지금은 KRW 만)';

    comment on column payment.settlement_day.fee_total is
        '마지막 수집의 수수료 합 (최소 화폐 단위)';

    comment on column payment.settlement_day.item_count is
        '마지막 수집의 거래 수 (요약 통화 거래만)';

    comment on column payment.settlement_day.mismatch_count is
        '마지막 대사가 본 결제들의 미해결(OPEN) 불일치 수';

    comment on column payment.settlement_day.pay_out_total is
        '마지막 수집의 지급 금액 합 (최소 화폐 단위)';

    comment on column payment.settlement_day.pg_amount_total is
        '마지막 수집의 거래 금액 합 (최소 화폐 단위, 승인 + 취소 -)';

    comment on column payment.settlement_day.reconciled_at is
        '마지막 대사 시각. 한 번도 대사하지 않았으면 null';

    comment on column payment.settlement_day.run_id is
        '이 행을 마지막으로 잡은 실행 아이디 (Snowflake). COLLECTING 이면 필수';

    comment on column payment.settlement_day.run_started_at is
        '그 실행이 잡은 시각 (리스 기준). run_id 와 함께 있거나 함께 없다';

    comment on column payment.settlement_day.sold_date is
        'PG 매출일 (KST 날짜)';

    comment on column payment.settlement_day.status is
        '정산 상태 (COLLECTING / COLLECTED / RECONCILED / FAILED)';

    comment on column payment.settlement_day.version is
        '낙관적 락 버전';

    create table payment.settlement_mismatch (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        actual_amount bigint not null,
        currency varchar(3) not null check ((currency in ('KRW','USD'))),
        detected_at timestamp(6) with time zone not null,
        expected_amount bigint not null,
        type varchar(30) not null check ((type in ('AMOUNT','STATUS','MISSING_IN_PG','MISSING_IN_LEDGER','CANCEL_TOTAL'))),
        payment_id bigint,
        payment_key varchar(200) not null,
        resolution varchar(30) check ((resolution in ('AUTO_CLEARED','MANUAL'))),
        resolution_note varchar(500),
        resolved_at timestamp(6) with time zone,
        resolved_by bigint,
        sold_date date not null,
        status varchar(20) not null check ((status in ('OPEN','RESOLVED'))),
        version bigint not null,
        primary key (id),
        constraint uk_settlement_mismatch_payment_key_type unique (payment_key, type),
        constraint ck_settlement_mismatch_resolution_status check ((status = 'OPEN' and resolution is null and resolved_at is null) or (status = 'RESOLVED' and resolution is not null and resolved_at is not null)),
        constraint ck_settlement_mismatch_payment_id_type check ((type = 'MISSING_IN_LEDGER' and payment_id is null) or (type <> 'MISSING_IN_LEDGER' and payment_id is not null)),
        constraint ck_settlement_mismatch_manual_fields check ((resolution = 'MANUAL' and resolved_by is not null and resolution_note is not null) or ((resolution is null or resolution <> 'MANUAL') and resolved_by is null and resolution_note is null))
    );

    comment on table payment.settlement_mismatch is
        '정산 대사 불일치 (결제키 · 종류마다 한 행)';

    comment on column payment.settlement_mismatch.id is
        '불일치 아이디 (Snowflake)';

    comment on column payment.settlement_mismatch.created_at is
        '생성 시각';

    comment on column payment.settlement_mismatch.updated_at is
        '수정 시각';

    comment on column payment.settlement_mismatch.actual_amount is
        'PG 쪽 금액 (최소 화폐 단위, 음수일 수 있다)';

    comment on column payment.settlement_mismatch.currency is
        '금액 통화';

    comment on column payment.settlement_mismatch.detected_at is
        '마지막으로 발견한 시각';

    comment on column payment.settlement_mismatch.expected_amount is
        '우리 기록 쪽 금액 (최소 화폐 단위)';

    comment on column payment.settlement_mismatch.type is
        '불일치 종류 (AMOUNT / STATUS / MISSING_IN_PG / MISSING_IN_LEDGER / CANCEL_TOTAL)';

    comment on column payment.settlement_mismatch.payment_id is
        '결제 시도 아이디 (FK: payment.id). 결제 기록 누락(MISSING_IN_LEDGER)이면 null';

    comment on column payment.settlement_mismatch.payment_key is
        'PG 결제키';

    comment on column payment.settlement_mismatch.resolution is
        '닫은 방법 (AUTO_CLEARED / MANUAL). OPEN 이면 null';

    comment on column payment.settlement_mismatch.resolution_note is
        '직접 닫은(MANUAL) 운영자의 해소 사유 (자유 입력 — 로그 출력 금지). 그 밖에는 null';

    comment on column payment.settlement_mismatch.resolved_at is
        '닫은 시각. OPEN 이면 null';

    comment on column payment.settlement_mismatch.resolved_by is
        '직접 닫은(MANUAL) 관리자 회원 아이디 (FK: member.id). 그 밖에는 null';

    comment on column payment.settlement_mismatch.sold_date is
        '처음 발견한 대사의 PG 매출일 (KST 날짜)';

    comment on column payment.settlement_mismatch.status is
        '처리 상태 (OPEN / RESOLVED)';

    comment on column payment.settlement_mismatch.version is
        '낙관적 락 버전';

    create table payment.settlement_mismatch_resolution (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        actual_amount bigint not null,
        currency varchar(3) not null check ((currency in ('KRW','USD'))),
        expected_amount bigint not null,
        mismatch_id bigint not null,
        note varchar(500) not null,
        resolved_at timestamp(6) with time zone not null,
        resolved_by bigint not null,
        primary key (id)
    );

    comment on table payment.settlement_mismatch_resolution is
        '정산 불일치 수동 해소 이력 (해소할 때마다 한 행, 수정 · 삭제하지 않는다)';

    comment on column payment.settlement_mismatch_resolution.id is
        '해소 이력 아이디 (Snowflake)';

    comment on column payment.settlement_mismatch_resolution.created_at is
        '생성 시각';

    comment on column payment.settlement_mismatch_resolution.updated_at is
        '수정 시각';

    comment on column payment.settlement_mismatch_resolution.actual_amount is
        '해소할 때 운영자가 본 PG 쪽 금액 (최소 화폐 단위, 음수일 수 있다)';

    comment on column payment.settlement_mismatch_resolution.currency is
        '금액 통화';

    comment on column payment.settlement_mismatch_resolution.expected_amount is
        '해소할 때 운영자가 본 우리 기록 쪽 금액 (최소 화폐 단위)';

    comment on column payment.settlement_mismatch_resolution.mismatch_id is
        '해소한 불일치 아이디 (FK: settlement_mismatch.id)';

    comment on column payment.settlement_mismatch_resolution.note is
        '운영자가 적은 해소 사유 (자유 입력 — 로그 출력 금지)';

    comment on column payment.settlement_mismatch_resolution.resolved_at is
        '해소한 시각';

    comment on column payment.settlement_mismatch_resolution.resolved_by is
        '해소한 관리자 회원 아이디 (FK: member.id)';

    create table payment.shedlock (
        name varchar(64) not null,
        lock_until timestamp(6) with time zone not null,
        locked_at timestamp(6) with time zone not null,
        locked_by varchar(255) not null,
        primary key (name)
    );

    comment on table payment.shedlock is
        '단일 실행 락 (ShedLock — outbox 릴레이 · 정리)';

    comment on column payment.shedlock.name is
        '락 이름';

    comment on column payment.shedlock.lock_until is
        '이 시각까지 락을 쥔다';

    comment on column payment.shedlock.locked_at is
        '락을 잡은 시각';

    comment on column payment.shedlock.locked_by is
        '락을 잡은 인스턴스 (호스트 이름)';

    create index idx_outbox_published_at_available_at
       on payment.outbox (published_at, available_at);

    create index idx_payment_status_approval_started_at_id
       on payment.payment (status, approval_started_at, id);

    create index idx_payment_status_id
       on payment.payment (status, id);

    create index idx_payment_order_id
       on payment.payment (order_id);

    create index idx_payment_member_id_id
       on payment.payment (member_id, id);

    create index idx_payment_status_order_synced_id
       on payment.payment (status, order_synced, id);

    create index idx_payment_status_order_synced_order_sync_failure_code_id
       on payment.payment (status, order_synced, order_sync_failure_code, id);

    create index idx_payment_auto_cancel_state_next_attempt_at_payment_id
       on payment.payment_auto_cancel (state, next_attempt_at, payment_id);

    create index idx_payment_auto_cancel_state_lease_until_payment_id
       on payment.payment_auto_cancel (state, lease_until, payment_id);

    create index idx_payment_cancel_payment_id
       on payment.payment_cancel (payment_id);

    create index idx_payment_webhook_inbox_state_available_at_id
       on payment.payment_webhook_inbox (state, available_at, id);

    create index idx_pg_settlement_item_payment_key
       on payment.pg_settlement_item (payment_key);

    create index idx_pg_settlement_item_sold_date
       on payment.pg_settlement_item (sold_date);

    create index idx_processed_event_processed_at
       on payment.processed_event (processed_at);

    create index idx_settlement_mismatch_status_detected_at
       on payment.settlement_mismatch (status, detected_at);

    create index idx_settlement_mismatch_resolution_mismatch_id
       on payment.settlement_mismatch_resolution (mismatch_id);
