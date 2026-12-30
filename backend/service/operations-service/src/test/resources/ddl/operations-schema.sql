
    create schema operations;

    create table operations.ai_usage_call (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        cache_creation_input_tokens bigint not null,
        cache_read_input_tokens bigint not null,
        called_at timestamp(6) with time zone not null,
        caller_ref varchar(100),
        cost_currency varchar(3) not null,
        cost_micros bigint,
        daily_budget_date date,
        elapsed_ms integer,
        estimate_cost_micros bigint not null,
        feature varchar(63) not null,
        http_status integer,
        image_count integer not null,
        input_chars integer not null,
        input_tokens bigint not null,
        message_id varchar(64),
        model varchar(64),
        output_tokens bigint not null,
        owner_service varchar(63),
        period varchar(7) not null,
        priced_by varchar(16) check ((priced_by in ('CONFIG','MAX_FALLBACK'))),
        pricing_version varchar(20),
        prompt_version integer,
        provider varchar(32),
        reason varchar(32),
        requested_model varchar(64) not null,
        settled_at timestamp(6) with time zone,
        status varchar(16) not null check ((status in ('PENDING','COMPLETED','UNUSABLE','FAILED','TIMEOUT','NOT_SENT','ABANDONED'))),
        structured boolean not null,
        primary key (id),
        constraint ck_ai_usage_call_non_negative check (image_count >= 0 and input_chars >= 0 and estimate_cost_micros >= 0 and input_tokens >= 0 and output_tokens >= 0 and cache_creation_input_tokens >= 0 and cache_read_input_tokens >= 0 and (cost_micros is null or cost_micros >= 0)),
        constraint ck_ai_usage_call_settled check ((status = 'PENDING' and cost_micros is null and settled_at is null) or (status <> 'PENDING' and cost_micros is not null and settled_at is not null)),
        constraint ck_ai_usage_call_period_format check (length(period) = 7 and substr(period, 5, 1) = '-' and ltrim(replace(period, '-', ''), '0123456789') = '')
    );

    comment on table operations.ai_usage_call is
        'AI 호출 사용량 · 비용 원장 (호출 단위)';

    comment on column operations.ai_usage_call.id is
        'AI 호출 아이디 (Snowflake)';

    comment on column operations.ai_usage_call.created_at is
        '생성 시각';

    comment on column operations.ai_usage_call.updated_at is
        '수정 시각';

    comment on column operations.ai_usage_call.cache_creation_input_tokens is
        '실측 캐시 쓰기 입력 토큰. 응답이 없으면 0';

    comment on column operations.ai_usage_call.cache_read_input_tokens is
        '실측 캐시 읽기 입력 토큰. 응답이 없으면 0';

    comment on column operations.ai_usage_call.called_at is
        '예약 시각 — 호출 직전';

    comment on column operations.ai_usage_call.caller_ref is
        '호출한 작업 식별자 (예 job:123, 내부 PK 만). 없으면 null';

    comment on column operations.ai_usage_call.cost_currency is
        '비용 통화 — 언제나 USD';

    comment on column operations.ai_usage_call.cost_micros is
        '확정 비용 (micro-USD, cost_currency, 합계 올림). PENDING 이면 null';

    comment on column operations.ai_usage_call.daily_budget_date is
        '일 한도를 적용한 최초 서울 예약일. 월 한도만 적용했으면 null';

    comment on column operations.ai_usage_call.elapsed_ms is
        '자리를 잡은 뒤 응답 · 실패까지 걸린 시간 (ms, SDK 재시도 포함). PENDING · ABANDONED 면 null';

    comment on column operations.ai_usage_call.estimate_cost_micros is
        '예약한 예상 비용 (micro-USD, cost_currency) — TIMEOUT · ABANDONED 는 이 값이 확정 비용이다';

    comment on column operations.ai_usage_call.feature is
        '기능 이름 (ai-core 요청의 feature)';

    comment on column operations.ai_usage_call.http_status is
        'API 오류 응답의 HTTP 상태 코드. 오류 응답이 아니면 null';

    comment on column operations.ai_usage_call.image_count is
        '이미지 장수';

    comment on column operations.ai_usage_call.input_chars is
        '마스킹 뒤 입력 글자 수 — 예상 비용의 입력 몫';

    comment on column operations.ai_usage_call.input_tokens is
        '실측 입력 토큰 (캐시 제외). 응답이 없으면 0';

    comment on column operations.ai_usage_call.message_id is
        'API 메시지 ID. 응답이 없으면 null';

    comment on column operations.ai_usage_call.model is
        '답한 모델 ID. 응답이 없으면 요청한 모델, PENDING · ABANDONED 면 null';

    comment on column operations.ai_usage_call.output_tokens is
        '실측 출력 토큰. 응답이 없으면 0';

    comment on column operations.ai_usage_call.owner_service is
        '예약을 소유한 서비스 ID. 기존 null 행은 로컬 계량만 정산 가능';

    comment on column operations.ai_usage_call.period is
        '비용을 매기는 월 YYYY-MM (예약 시각, operations.ai.budget.zone 기준). ai_usage_month.period 와 같다';

    comment on column operations.ai_usage_call.priced_by is
        '단가 출처 — CONFIG(설정 단가) / MAX_FALLBACK(설정 밖 모델, 항목별 최고 단가)';

    comment on column operations.ai_usage_call.pricing_version is
        '비용 계산에 쓴 단가표 버전 (operations.ai.pricing.version). PENDING 이면 예상치의 버전';

    comment on column operations.ai_usage_call.prompt_version is
        '프롬프트 템플릿 버전. 템플릿 없이 만든 요청이면 null';

    comment on column operations.ai_usage_call.provider is
        '예약 시 선택한 AI Provider (anthropic/openai). null은 미기록 — 모델 이름으로 추정하지 않음';

    comment on column operations.ai_usage_call.reason is
        '실패 원인 (ai-core AiException.Reason). 없으면 null';

    comment on column operations.ai_usage_call.requested_model is
        '요청한 모델 ID — 예상 비용의 단가';

    comment on column operations.ai_usage_call.settled_at is
        '닫은 시각 (정산 · 회수). PENDING 이면 null';

    comment on column operations.ai_usage_call.status is
        '상태 (PENDING / COMPLETED / UNUSABLE / FAILED / TIMEOUT / NOT_SENT / ABANDONED)';

    comment on column operations.ai_usage_call.structured is
        '구조화 출력 호출이다';

    create table operations.ai_usage_day (
        budget_date date not null,
        feature varchar(63) not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        cost_currency varchar(3) not null,
        limit_micros bigint not null,
        reserved_micros bigint not null,
        settled_micros bigint not null,
        version bigint not null,
        primary key (budget_date, feature),
        constraint ck_ai_usage_day_amounts check (limit_micros >= 0 and settled_micros >= 0 and reserved_micros >= settled_micros),
        constraint ck_ai_usage_day_currency check (cost_currency = 'USD')
    );

    comment on table operations.ai_usage_day is
        '서울 날짜와 기능별 AI 예산 카운터 (micro-USD)';

    comment on column operations.ai_usage_day.budget_date is
        '서울 기준 예약일';

    comment on column operations.ai_usage_day.feature is
        'AI 호출 기능';

    comment on column operations.ai_usage_day.created_at is
        '생성 시각';

    comment on column operations.ai_usage_day.updated_at is
        '수정 시각';

    comment on column operations.ai_usage_day.cost_currency is
        '금액 칸의 통화 — 언제나 USD';

    comment on column operations.ai_usage_day.limit_micros is
        '해당 일자 첫 승인에 적용한 한도 (micro-USD)';

    comment on column operations.ai_usage_day.reserved_micros is
        '확정 비용과 진행 중 예약의 합계 (micro-USD)';

    comment on column operations.ai_usage_day.settled_micros is
        '확정 비용 합계 (micro-USD)';

    comment on column operations.ai_usage_day.version is
        '조건부 갱신 버전';

    create table operations.ai_usage_month (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        call_count bigint not null,
        cost_currency varchar(3) not null,
        exceeded_at timestamp(6) with time zone,
        limit_micros_snapshot bigint not null,
        period varchar(7) not null,
        reserved_micros bigint not null,
        settled_micros bigint not null,
        version bigint not null,
        warned_at timestamp(6) with time zone,
        primary key (id),
        constraint uk_ai_usage_month_period unique (period),
        constraint ck_ai_usage_month_non_negative check (reserved_micros >= 0 and settled_micros >= 0 and call_count >= 0 and limit_micros_snapshot >= 0),
        constraint ck_ai_usage_month_reserved_covers_settled check (reserved_micros >= settled_micros),
        constraint ck_ai_usage_month_period_format check (length(period) = 7 and substr(period, 5, 1) = '-' and ltrim(replace(period, '-', ''), '0123456789') = '')
    );

    comment on table operations.ai_usage_month is
        'AI 사용 월 카운터 (월 한도 예약 · 정산 누계)';

    comment on column operations.ai_usage_month.id is
        '월 카운터 아이디 (Snowflake)';

    comment on column operations.ai_usage_month.created_at is
        '생성 시각';

    comment on column operations.ai_usage_month.updated_at is
        '수정 시각';

    comment on column operations.ai_usage_month.call_count is
        '닫힌 호출 수 (보내지 않은 NOT_SENT 제외)';

    comment on column operations.ai_usage_month.cost_currency is
        '금액 칸의 통화 — 언제나 USD';

    comment on column operations.ai_usage_month.exceeded_at is
        '한도를 처음 넘은 시각(첫 예약 거절 또는 정산 뒤 누계 ≥ 한도). 기간당 한 번. 아직이면 null';

    comment on column operations.ai_usage_month.limit_micros_snapshot is
        '마지막 예약 때의 월 한도 (micro-USD, cost_currency) — 설정을 바꾸면 다음 예약부터 바뀐다';

    comment on column operations.ai_usage_month.period is
        '월 YYYY-MM (operations.ai.budget.zone 기준)';

    comment on column operations.ai_usage_month.reserved_micros is
        '예약 누계 (micro-USD, cost_currency) — 확정 비용 + 진행 중 예약의 예상치. 한도 판정 대상';

    comment on column operations.ai_usage_month.settled_micros is
        '확정 비용 누계 (micro-USD, cost_currency)';

    comment on column operations.ai_usage_month.version is
        '낙관적 락 버전 — 조건부 UPDATE 마다 올린다';

    comment on column operations.ai_usage_month.warned_at is
        '경고 임계(한도 × warn-ratio)를 처음 넘은 시각. 기간당 한 번. 아직이면 null';

    create table operations.ai_usage_reservation_operation (
        owner_service varchar(63) not null,
        operation_hash varchar(64) not null,
        call_id bigint,
        cost_currency varchar(3) not null,
        created_at timestamp(6) with time zone not null,
        daily_budget_date date,
        decision varchar(16) check ((decision in ('APPROVED','MONTH_LIMIT','DAY_LIMIT'))),
        estimate_micros bigint,
        input_hash varchar(67) not null,
        period varchar(7),
        primary key (owner_service, operation_hash),
        constraint ck_ai_usage_reservation_operation_receipt check ((decision is not null and decision = 'APPROVED' and call_id is not null and period is not null and estimate_micros is not null and estimate_micros >= 0) or ((decision is null or decision in ('MONTH_LIMIT','DAY_LIMIT'))     and call_id is null and period is null and estimate_micros is null and daily_budget_date is null) ),
        constraint ck_ai_usage_reservation_operation_currency check (cost_currency = 'USD')
    );

    comment on table operations.ai_usage_reservation_operation is
        '호출 소유자와 작업 키로 식별하는 최초 AI 예약 판정';

    comment on column operations.ai_usage_reservation_operation.owner_service is
        '인증 또는 내부 진입으로 결정된 호출 소유 서비스';

    comment on column operations.ai_usage_reservation_operation.operation_hash is
        '작업 키 SHA-256, 원문 미저장';

    comment on column operations.ai_usage_reservation_operation.call_id is
        '최초 승인 호출 아이디, 호출 원장 정리 뒤에도 판정에 보존';

    comment on column operations.ai_usage_reservation_operation.cost_currency is
        '예약액의 통화, USD';

    comment on column operations.ai_usage_reservation_operation.created_at is
        '최초 예약 판정 시각';

    comment on column operations.ai_usage_reservation_operation.daily_budget_date is
        '일 한도를 적용한 최초 서울 예약일';

    comment on column operations.ai_usage_reservation_operation.decision is
        '최초 예약 승인 또는 월·일 한도 거절';

    comment on column operations.ai_usage_reservation_operation.estimate_micros is
        '최초 승인 예상 예약액, micro-USD';

    comment on column operations.ai_usage_reservation_operation.input_hash is
        '최초 예약 입력 SHA-256과 인코딩 버전';

    comment on column operations.ai_usage_reservation_operation.period is
        '최초 승인 예약 월';

    create table operations.assistant_finding (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        alerted_stage integer,
        first_detected_at timestamp(6) with time zone not null,
        last_seen_at timestamp(6) with time zone not null,
        observed_count integer not null,
        occurred_at timestamp(6) with time zone not null,
        resolved_at timestamp(6) with time zone,
        severity varchar(16) not null check ((severity in ('INFO','WARNING','CRITICAL'))),
        source_id bigint not null,
        stage integer not null,
        status varchar(16) not null check ((status in ('OPEN','RESOLVED','EXPIRED'))),
        type varchar(48) not null,
        version bigint not null,
        primary key (id),
        constraint uk_assistant_finding_type_source_id unique (type, source_id),
        constraint ck_assistant_finding_ids check (id > 0 and source_id > 0),
        constraint ck_assistant_finding_stage check (stage >= 1 and observed_count >= 1 and (alerted_stage is null or alerted_stage >= 1)),
        constraint ck_assistant_finding_resolved_at check ((status = 'OPEN' and resolved_at is null) or (status <> 'OPEN' and resolved_at is not null)),
        constraint ck_assistant_finding_chronology check (first_detected_at <= last_seen_at)
    );

    comment on table operations.assistant_finding is
        '운영 비서 탐지 결과 (종류 · 원천별 한 행)';

    comment on column operations.assistant_finding.id is
        '탐지 결과 아이디 (Snowflake)';

    comment on column operations.assistant_finding.created_at is
        '생성 시각';

    comment on column operations.assistant_finding.updated_at is
        '수정 시각';

    comment on column operations.assistant_finding.alerted_stage is
        '마지막으로 알린 단계. null 이면 알림 대기';

    comment on column operations.assistant_finding.first_detected_at is
        '이번 회차를 처음 탐지한 로컬 시각';

    comment on column operations.assistant_finding.last_seen_at is
        '마지막으로 본 로컬 시각';

    comment on column operations.assistant_finding.observed_count is
        '이번 회차에서 이 결과를 본 스캔 수';

    comment on column operations.assistant_finding.occurred_at is
        '원천 기준 시각 (예: 결제 승인 시각)';

    comment on column operations.assistant_finding.resolved_at is
        '닫은 로컬 시각 (RESOLVED · EXPIRED). OPEN 이면 null';

    comment on column operations.assistant_finding.severity is
        '심각도';

    comment on column operations.assistant_finding.source_id is
        '원천 아이디 (종류별 외부 FK: 미출고는 order-service orders.id)';

    comment on column operations.assistant_finding.stage is
        '원천 규칙이 정한 단계 (1 이상)';

    comment on column operations.assistant_finding.status is
        '처리 상태 (OPEN · RESOLVED · EXPIRED)';

    comment on column operations.assistant_finding.type is
        '탐지 종류 (예: OVERDUE_FULFILLMENT). CHECK 없음';

    comment on column operations.assistant_finding.version is
        '낙관적 락 버전';

    create table operations.assistant_finding_scan (
        type varchar(48) not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        incomplete_reason varchar(32),
        last_alert_at timestamp(6) with time zone,
        last_complete_scan_at timestamp(6) with time zone,
        last_scan_at timestamp(6) with time zone not null,
        version bigint not null,
        primary key (type),
        constraint ck_assistant_finding_scan_state check ((incomplete_reason is null and last_complete_scan_at is not null and last_complete_scan_at = last_scan_at) or (incomplete_reason is not null and (last_complete_scan_at is null or last_complete_scan_at < last_scan_at)))
    );

    comment on table operations.assistant_finding_scan is
        '운영 비서 탐지 종류별 스캔 상태 (종류마다 한 행)';

    comment on column operations.assistant_finding_scan.type is
        '탐지 종류. CHECK 없음';

    comment on column operations.assistant_finding_scan.created_at is
        '생성 시각';

    comment on column operations.assistant_finding_scan.updated_at is
        '수정 시각';

    comment on column operations.assistant_finding_scan.incomplete_reason is
        '마지막 스캔이 완전하지 않았던 사유 코드. 완전했으면 null';

    comment on column operations.assistant_finding_scan.last_alert_at is
        '이 종류로 마지막 알림을 저장한 로컬 시각';

    comment on column operations.assistant_finding_scan.last_complete_scan_at is
        '마지막 완전 스캔의 관측 시작 시각. 아직 없으면 null';

    comment on column operations.assistant_finding_scan.last_scan_at is
        '마지막으로 반영한 스캔(원천 실패 포함)의 관측 시작 시각. 다음 스캔은 이보다 뒤여야 한다';

    comment on column operations.assistant_finding_scan.version is
        '낙관적 락 버전';

    create table operations.contribution_margin_cohort_evidence (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        approval_count integer not null,
        body_bytes integer not null,
        body_json text,
        body_sha256 varchar(64) not null,
        currency varchar(3) check ((currency in ('KRW','USD'))),
        format_version integer not null,
        job_id bigint not null,
        job_type varchar(64) not null,
        order_read_started_at timestamp(6) with time zone not null,
        period_from timestamp(6) with time zone not null,
        period_to timestamp(6) with time zone not null,
        pinned_attempt integer not null,
        request_version integer not null,
        primary key (id),
        constraint uk_contribution_margin_cohort_evidence_job_id unique (job_id),
        constraint ck_contribution_margin_cohort_evidence_period check (period_from < period_to),
        constraint ck_contribution_margin_cohort_evidence_approval_count check (approval_count between 0 and 1000),
        constraint ck_contribution_margin_cohort_evidence_pinned_attempt check (pinned_attempt >= 1),
        constraint ck_contribution_margin_cohort_evidence_body_bytes check (body_bytes between 1 and 4194304),
        constraint ck_contribution_margin_cohort_evidence_body_sha256 check (length(body_sha256) = 64)
    );

    comment on table operations.contribution_margin_cohort_evidence is
        '공헌이익 작업별 승인·주문 관측의 고정 증거. 행은 고정 표식, 본문은 재시도 자료';

    comment on column operations.contribution_margin_cohort_evidence.id is
        '고정 증거 아이디 (Snowflake)';

    comment on column operations.contribution_margin_cohort_evidence.created_at is
        '생성 시각';

    comment on column operations.contribution_margin_cohort_evidence.updated_at is
        '수정 시각';

    comment on column operations.contribution_margin_cohort_evidence.approval_count is
        '고정한 승인 수 (주문 수와 같다)';

    comment on column operations.contribution_margin_cohort_evidence.body_bytes is
        '본문의 UTF-8 바이트 수 (4MiB 이하)';

    comment on column operations.contribution_margin_cohort_evidence.body_json is
        '승인·주문 증거 JSON (회원·주소·연락처·결제키·주문번호 없음). 소실됐으면 null';

    comment on column operations.contribution_margin_cohort_evidence.body_sha256 is
        '본문 UTF-8 SHA-256';

    comment on column operations.contribution_margin_cohort_evidence.currency is
        '요청 통화. 전체 통화면 null';

    comment on column operations.contribution_margin_cohort_evidence.format_version is
        '증거 본문 형식 버전';

    comment on column operations.contribution_margin_cohort_evidence.job_id is
        '증거를 고정한 작업 (FK: operations.job.id)';

    comment on column operations.contribution_margin_cohort_evidence.job_type is
        '작업 종류';

    comment on column operations.contribution_margin_cohort_evidence.order_read_started_at is
        '주문 스냅숏 조회를 시작한 시각';

    comment on column operations.contribution_margin_cohort_evidence.period_from is
        '승인 기간 시작 (포함, UTC)';

    comment on column operations.contribution_margin_cohort_evidence.period_to is
        '승인 기간 종료 (미포함, UTC)';

    comment on column operations.contribution_margin_cohort_evidence.pinned_attempt is
        '증거를 고정한 작업 시도 번호 (감사용)';

    comment on column operations.contribution_margin_cohort_evidence.request_version is
        '작업 payload 버전';

    create table operations.cs_handoff_alert (
        handoff_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        conversation_id bigint not null,
        notified boolean not null,
        requested_at timestamp(6) with time zone not null,
        primary key (handoff_id),
        constraint ck_cs_handoff_alert_ids check (handoff_id > 0 and conversation_id > 0)
    );

    comment on table operations.cs_handoff_alert is
        '받은 상담원 이관 회차 (알림 중복 방지)';

    comment on column operations.cs_handoff_alert.handoff_id is
        '이관 회차 아이디 (외부 FK: support-service support_conversation_event.id)';

    comment on column operations.cs_handoff_alert.created_at is
        '생성 시각';

    comment on column operations.cs_handoff_alert.updated_at is
        '수정 시각';

    comment on column operations.cs_handoff_alert.conversation_id is
        '대화 아이디 (외부 FK: support-service support_conversation.id)';

    comment on column operations.cs_handoff_alert.notified is
        '운영자 알림을 만들었는지 — 같은 대화의 억제 시간 안 재이관이면 false';

    comment on column operations.cs_handoff_alert.requested_at is
        '이관 요청 시각 (UTC, 이벤트 값)';

    create table operations.cs_handoff_alert_window (
        conversation_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        last_notified_at timestamp(6) with time zone not null,
        primary key (conversation_id),
        constraint ck_cs_handoff_alert_window_conversation_id check (conversation_id > 0)
    );

    comment on table operations.cs_handoff_alert_window is
        '대화별 마지막 상담원 이관 알림 시각 (재이관 알림 억제)';

    comment on column operations.cs_handoff_alert_window.conversation_id is
        '대화 아이디 (외부 FK: support-service support_conversation.id)';

    comment on column operations.cs_handoff_alert_window.created_at is
        '생성 시각';

    comment on column operations.cs_handoff_alert_window.updated_at is
        '수정 시각';

    comment on column operations.cs_handoff_alert_window.last_notified_at is
        '마지막으로 운영자 알림을 만든 시각 (UTC)';

    create table operations.customer_care_guide (
        id bigint not null,
        draft_delivery_period_text varchar(4000),
        draft_exchange_return_text varchar(4000),
        draft_revision bigint not null,
        locale varchar(2) not null,
        published_at timestamp(6) with time zone,
        published_by bigint,
        published_delivery_period_text varchar(4000),
        published_draft_revision bigint,
        published_exchange_return_text varchar(4000),
        version bigint not null,
        primary key (id),
        constraint uk_customer_care_guide_locale unique (locale),
        constraint ck_customer_care_guide_locale check (locale in ('ko', 'en')),
        constraint ck_customer_care_guide_draft_revision check (draft_revision > 0),
        constraint ck_customer_care_guide_published_snapshot check ((published_draft_revision is null and published_at is null and published_by is null and published_delivery_period_text is null and published_exchange_return_text is null) or (published_draft_revision is not null and published_draft_revision > 0 and published_draft_revision <= draft_revision and published_at is not null and published_by is not null and (published_delivery_period_text is not null or published_exchange_return_text is not null)))
    );

    comment on table operations.customer_care_guide is
        '언어별 고객 안내 초안과 게시본';

    comment on column operations.customer_care_guide.id is
        '고객 안내 아이디 (Snowflake)';

    comment on column operations.customer_care_guide.draft_delivery_period_text is
        '배송 기간 초안 평문';

    comment on column operations.customer_care_guide.draft_exchange_return_text is
        '교환·반품 초안 평문';

    comment on column operations.customer_care_guide.draft_revision is
        '초안 저장 순번';

    comment on column operations.customer_care_guide.locale is
        '고객 안내 언어 (ko/en)';

    comment on column operations.customer_care_guide.published_at is
        '현재 게시 시각';

    comment on column operations.customer_care_guide.published_by is
        '게시한 어드민 회원 아이디 (외부 FK: auth-service member.id)';

    comment on column operations.customer_care_guide.published_delivery_period_text is
        '배송 기간 게시본 평문';

    comment on column operations.customer_care_guide.published_draft_revision is
        '현재 게시본에 사용된 초안 순번 (미게시 null)';

    comment on column operations.customer_care_guide.published_exchange_return_text is
        '교환·반품 게시본 평문';

    comment on column operations.customer_care_guide.version is
        '낙관적 편집 버전';

    create table operations.dlt_alert_state (
        topic varchar(249) not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        last_notified_at timestamp(6) with time zone,
        version bigint not null,
        primary key (topic)
    );

    comment on table operations.dlt_alert_state is
        'DLT alert metadata';

    comment on column operations.dlt_alert_state.topic is
        'Qualified allowlisted DLT topic';

    comment on column operations.dlt_alert_state.created_at is
        '생성 시각';

    comment on column operations.dlt_alert_state.updated_at is
        '수정 시각';

    comment on column operations.dlt_alert_state.last_notified_at is
        'Last actual notification timestamp';

    comment on column operations.dlt_alert_state.version is
        'Optimistic lock version';

    create table operations.dlt_partition_checkpoint (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        partition_number integer not null,
        topic varchar(249) not null,
        version bigint not null,
        watermark bigint not null,
        primary key (id),
        constraint uk_dlt_partition_checkpoint_topic_partition_number unique (topic, partition_number)
    );

    comment on table operations.dlt_partition_checkpoint is
        'DLT alert metadata';

    comment on column operations.dlt_partition_checkpoint.id is
        'Checkpoint identifier (Snowflake)';

    comment on column operations.dlt_partition_checkpoint.created_at is
        '생성 시각';

    comment on column operations.dlt_partition_checkpoint.updated_at is
        '수정 시각';

    comment on column operations.dlt_partition_checkpoint.partition_number is
        'Kafka partition number';

    comment on column operations.dlt_partition_checkpoint.topic is
        'Qualified allowlisted DLT topic';

    comment on column operations.dlt_partition_checkpoint.version is
        'Optimistic lock version';

    comment on column operations.dlt_partition_checkpoint.watermark is
        'Highest processed Kafka offset';

    create table operations.job (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        active_dedup_key varchar(200),
        attempt integer not null,
        cancel_requested boolean not null,
        cancel_requested_by_member_id bigint,
        dedup_key varchar(200),
        error_code varchar(50),
        error_message varchar(500),
        finished_at timestamp(6) with time zone,
        lease_expires_at timestamp(6) with time zone,
        max_attempts integer not null,
        payload_json text not null,
        priority integer not null,
        progress_message varchar(200),
        progress_percent integer,
        requested_by_member_id bigint,
        result_json text,
        scheduled_at timestamp(6) with time zone not null,
        started_at timestamp(6) with time zone,
        status varchar(20) not null check ((status in ('QUEUED','RUNNING','SUCCEEDED','FAILED','CANCELLED'))),
        type varchar(64) not null,
        version bigint not null,
        worker_id varchar(100),
        primary key (id),
        constraint uk_job_type_active_dedup_key unique (type, active_dedup_key),
        constraint ck_job_attempt_range check (attempt >= 0 and attempt <= max_attempts),
        constraint ck_job_max_attempts_positive check (max_attempts > 0),
        constraint ck_job_progress_percent_range check (progress_percent is null or (progress_percent >= 0 and progress_percent <= 100))
    );

    comment on table operations.job is
        '백그라운드 작업';

    comment on column operations.job.id is
        '작업 아이디 (Snowflake)';

    comment on column operations.job.created_at is
        '생성 시각';

    comment on column operations.job.updated_at is
        '수정 시각';

    comment on column operations.job.active_dedup_key is
        '활성 작업의 멱등 키 — QUEUED · RUNNING 동안만 dedup_key 와 같고 끝나면 null (키당 활성 작업 1건)';

    comment on column operations.job.attempt is
        '가져간 시도 수 (0 부터). RUNNING 이면 실행 중인 시도 번호';

    comment on column operations.job.cancel_requested is
        '취소 요청을 받았다 — RUNNING 이면 다음 checkpoint 에서 멈춘다';

    comment on column operations.job.cancel_requested_by_member_id is
        '취소를 요청한 어드민 (외부 FK: auth-service member.id). 없으면 null';

    comment on column operations.job.dedup_key is
        '멱등 키. 없으면 null';

    comment on column operations.job.error_code is
        '마지막 실패 코드 — 재시도 대기 중에도 남고 성공하면 지운다';

    comment on column operations.job.error_message is
        '마지막 실패 설명 (개인정보 원문 없음)';

    comment on column operations.job.finished_at is
        '종료 시각 (SUCCEEDED / FAILED / CANCELLED 일 때만)';

    comment on column operations.job.lease_expires_at is
        'lease 만료 시각 (RUNNING 일 때만) — 지나면 만료 판정 트리거가 회수한다';

    comment on column operations.job.max_attempts is
        '시도 횟수 상한 (첫 실행 포함)';

    comment on column operations.job.payload_json is
        '핸들러 입력 JSON (16KiB 이하, 개인정보 원문 없음)';

    comment on column operations.job.priority is
        '우선순위 — 등록 기록용. 실행 순서는 Kafka 파티션 도착 순서다';

    comment on column operations.job.progress_message is
        '진행 문구 (개인정보 원문 없음)';

    comment on column operations.job.progress_percent is
        '진행률 0 ~ 100. 보고 전이면 null';

    comment on column operations.job.requested_by_member_id is
        '등록한 어드민 (외부 FK: auth-service member.id). 시스템 등록이면 null';

    comment on column operations.job.result_json is
        '작은 결과 JSON (기본 64KiB 이하, 개인정보 원문 없음)';

    comment on column operations.job.scheduled_at is
        '이 시각부터 실행할 수 있다 — 재시도면 백오프가 더해진 시각';

    comment on column operations.job.started_at is
        '이번 시도를 가져간 시각';

    comment on column operations.job.status is
        '작업 상태 (QUEUED / RUNNING / SUCCEEDED / FAILED / CANCELLED)';

    comment on column operations.job.type is
        '작업 종류 — 핸들러 이름 ([A-Z0-9_]{1,64})';

    comment on column operations.job.version is
        '낙관적 락 버전 — 상태 전이와 lease · 진행률 · 취소 요청 갱신이 모두 올린다';

    comment on column operations.job.worker_id is
        '작업을 쥔 워커 ({앱}:{호스트}:{pid}:{난수}). 끝난 작업은 마지막 워커, QUEUED 는 null';

    create table operations.job_result_file (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        attempt integer not null,
        content_type varchar(120) not null,
        delete_attempts integer not null,
        etag varchar(200),
        expires_at timestamp(6) with time zone not null,
        file_name varchar(120) not null,
        job_id bigint not null,
        last_deleted_at timestamp(6) with time zone,
        next_delete_at timestamp(6) with time zone not null,
        object_key varchar(200) not null,
        sensitive boolean not null,
        size_bytes bigint not null,
        staging_deadline timestamp(6) with time zone not null,
        state varchar(20) not null check ((state in ('STAGED','AVAILABLE','RETIRED'))),
        version bigint not null,
        worker_id varchar(100) not null,
        primary key (id),
        constraint uk_job_result_file_object_key unique (object_key),
        constraint ck_job_result_file_size_bytes_positive check (size_bytes > 0)
    );

    comment on table operations.job_result_file is
        '작업 결과 파일';

    comment on column operations.job_result_file.id is
        '결과 파일 원장 아이디 (Snowflake)';

    comment on column operations.job_result_file.created_at is
        '생성 시각';

    comment on column operations.job_result_file.updated_at is
        '수정 시각';

    comment on column operations.job_result_file.attempt is
        '파일을 만든 작업 시도 번호 — release 뒤 같은 번호의 원장이 여러 개일 수 있음';

    comment on column operations.job_result_file.content_type is
        'MIME';

    comment on column operations.job_result_file.delete_attempts is
        '삭제 시도 기록 수 — 실패 백오프 계산, 최대 1000000';

    comment on column operations.job_result_file.etag is
        '성공 확정 때 검증한 ETag — 미확정 원장은 null, 정리 후에도 보존';

    comment on column operations.job_result_file.expires_at is
        '예약 시점 기준 보관 만료 — 이후 새 다운로드 링크 발급 금지';

    comment on column operations.job_result_file.file_name is
        '다운로드 표시 파일명 — 경로와 개인정보 원문 없음';

    comment on column operations.job_result_file.job_id is
        '작업 아이디 (FK: job.id)';

    comment on column operations.job_result_file.last_deleted_at is
        '마지막 삭제 API 성공 시각 — 늦은 PUT 복구를 위해 원장은 계속 보존';

    comment on column operations.job_result_file.next_delete_at is
        '다음 삭제 후보 시각 — 기한 만료, 실패 재시도 또는 RETIRED 재삭제';

    comment on column operations.job_result_file.object_key is
        '서버가 만든 비공개 객체 키 — 원장마다 새 UUID, 재사용 금지';

    comment on column operations.job_result_file.sensitive is
        '짧은 보관 정책 선택 — 개인정보 원문 저장을 허용하지 않음';

    comment on column operations.job_result_file.size_bytes is
        '파일 바이트 수 — 업로드 뒤 HEAD와 대조';

    comment on column operations.job_result_file.staging_deadline is
        '미확정 업로드 회수 시각 — 이후 성공 확정 금지';

    comment on column operations.job_result_file.state is
        '원장 상태 (STAGED / AVAILABLE / RETIRED)';

    comment on column operations.job_result_file.version is
        '낙관적 락 버전 — 첨부 확정과 정리의 경합 제어';

    comment on column operations.job_result_file.worker_id is
        '파일을 예약한 워커 — 성공 확정 시 소유 확인';

    create table operations.legal_document (
        id bigint not null,
        latest_revision integer not null,
        locale varchar(2) not null,
        published_revision integer,
        type varchar(20) not null check ((type in ('TERMS','PRIVACY'))),
        version bigint not null,
        primary key (id),
        constraint uk_legal_document_type_locale unique (type, locale),
        constraint ck_legal_document_locale check (locale in ('ko', 'en')),
        constraint ck_legal_document_pointers check (latest_revision > 0 and (published_revision is null or (published_revision > 0 and published_revision <= latest_revision)))
    );

    comment on table operations.legal_document is
        '약관·개인정보처리방침 문서 루트';

    comment on column operations.legal_document.id is
        '문서 아이디 (Snowflake)';

    comment on column operations.legal_document.latest_revision is
        '최신 리비전 번호';

    comment on column operations.legal_document.locale is
        '문서 언어 (ko/en)';

    comment on column operations.legal_document.published_revision is
        '현재 게시 리비전 번호 (미게시 null)';

    comment on column operations.legal_document.type is
        '문서 유형';

    comment on column operations.legal_document.version is
        '낙관적 편집 버전';

    create table operations.legal_document_revision (
        id bigint not null,
        body varchar(50000) not null,
        created_at timestamp(6) with time zone not null,
        created_by bigint not null,
        document_id bigint not null,
        published_at timestamp(6) with time zone,
        published_by bigint,
        revision_number integer not null,
        title varchar(200) not null,
        primary key (id),
        constraint uk_legal_document_revision_document_id_revision_number unique (document_id, revision_number),
        constraint ck_legal_document_revision_number check (revision_number > 0),
        constraint ck_legal_document_revision_publication check ((published_by is null and published_at is null) or (published_by is not null and published_at is not null))
    );

    comment on table operations.legal_document_revision is
        '법적 문서의 불변 본문 리비전';

    comment on column operations.legal_document_revision.id is
        '리비전 아이디 (Snowflake)';

    comment on column operations.legal_document_revision.body is
        '불변 본문 (단순 텍스트)';

    comment on column operations.legal_document_revision.created_at is
        '작성 시각';

    comment on column operations.legal_document_revision.created_by is
        '작성 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column operations.legal_document_revision.document_id is
        '문서 아이디 (FK: legal_document.id)';

    comment on column operations.legal_document_revision.published_at is
        '최초 게시 시각';

    comment on column operations.legal_document_revision.published_by is
        '최초 게시 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column operations.legal_document_revision.revision_number is
        '문서 내 리비전 번호';

    comment on column operations.legal_document_revision.title is
        '불변 제목';

    create table operations.legal_draft_generation_receipt (
        key_hash varchar(64) not null,
        input_json text not null,
        job_id bigint not null,
        member_id bigint not null,
        reviewed_at timestamp(6) with time zone,
        primary key (key_hash),
        constraint uk_legal_draft_generation_receipt_job unique (job_id)
    );

    comment on table operations.legal_draft_generation_receipt is
        '법률 문서 AI 생성 등록과 검토 확인';

    comment on column operations.legal_draft_generation_receipt.job_id is
        '작업 식별자 (FK: operations.job.id)';

    comment on column operations.legal_draft_generation_receipt.member_id is
        '요청자 식별자 (FK: auth.member.id)';

    create table operations.low_stock_alert_sku (
        sku_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        missing_since timestamp(6) with time zone,
        version bigint not null,
        primary key (sku_id),
        constraint ck_low_stock_alert_sku_id check (sku_id > 0)
    );

    comment on table operations.low_stock_alert_sku is
        '품절 임박 알림을 보낸 SKU 추적';

    comment on column operations.low_stock_alert_sku.sku_id is
        'SKU (외부 FK: product-service sku.id)';

    comment on column operations.low_stock_alert_sku.created_at is
        '생성 시각';

    comment on column operations.low_stock_alert_sku.updated_at is
        '수정 시각';

    comment on column operations.low_stock_alert_sku.missing_since is
        '완전 스캔에서 처음 빠진 로컬 시각. 다시 보이면 비운다';

    comment on column operations.low_stock_alert_sku.version is
        '낙관적 락 버전';

    create table operations.low_stock_alert_state (
        source varchar(16) not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        last_accepted_local_at timestamp(6) with time zone not null,
        last_alert_at timestamp(6) with time zone,
        last_observed_at timestamp(6) with time zone not null,
        version bigint not null,
        primary key (source),
        constraint ck_low_stock_alert_state_source check (source = 'PRODUCT'),
        constraint ck_low_stock_alert_state_alert check (last_alert_at is null or last_alert_at <= last_accepted_local_at)
    );

    comment on table operations.low_stock_alert_state is
        '품절 임박 정기 점검 워터마크 (단일 행)';

    comment on column operations.low_stock_alert_state.source is
        '허용된 관측 원천';

    comment on column operations.low_stock_alert_state.created_at is
        '생성 시각';

    comment on column operations.low_stock_alert_state.updated_at is
        '수정 시각';

    comment on column operations.low_stock_alert_state.last_accepted_local_at is
        '마지막 수락 로컬 시각';

    comment on column operations.low_stock_alert_state.last_alert_at is
        '마지막 알림 로컬 시각';

    comment on column operations.low_stock_alert_state.last_observed_at is
        '마지막 수락 원천 시각 (첫 페이지 관측 시각)';

    comment on column operations.low_stock_alert_state.version is
        '낙관적 락 버전';

    create table operations.manual_refund_alert_state (
        id smallint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        cleanup_alert_at timestamp(6) with time zone,
        last_accepted_local_at timestamp(6) with time zone not null,
        last_generation bigint not null,
        last_observed_at timestamp(6) with time zone not null,
        permanent_alert_at timestamp(6) with time zone,
        restoration_alert_at timestamp(6) with time zone,
        version bigint not null,
        primary key (id),
        constraint ck_manual_refund_alert_state_singleton check (id = 1),
        constraint ck_manual_refund_alert_state_generation check (last_generation > 0),
        constraint ck_manual_refund_alert_state_chronology check (last_observed_at <= last_accepted_local_at and (permanent_alert_at is null or permanent_alert_at <= last_accepted_local_at) and (restoration_alert_at is null or restoration_alert_at <= last_accepted_local_at) and (cleanup_alert_at is null or cleanup_alert_at <= last_accepted_local_at))
    );

    comment on table operations.manual_refund_alert_state is
        '수동 환불 대사 알림의 수락 워터마크';

    comment on column operations.manual_refund_alert_state.id is
        '대사 알림 상태의 고정 키';

    comment on column operations.manual_refund_alert_state.created_at is
        '생성 시각';

    comment on column operations.manual_refund_alert_state.updated_at is
        '수정 시각';

    comment on column operations.manual_refund_alert_state.cleanup_alert_at is
        '주문 정리 실패의 마지막 알림 시각';

    comment on column operations.manual_refund_alert_state.last_accepted_local_at is
        '마지막 수락 로컬 시각';

    comment on column operations.manual_refund_alert_state.last_generation is
        '마지막 수락 원천 스캔 세대';

    comment on column operations.manual_refund_alert_state.last_observed_at is
        '마지막 수락 원천 조회 시각';

    comment on column operations.manual_refund_alert_state.permanent_alert_at is
        '영구 불일치의 마지막 알림 시각';

    comment on column operations.manual_refund_alert_state.restoration_alert_at is
        '재고 복원 실패의 마지막 알림 시각';

    comment on column operations.manual_refund_alert_state.version is
        '낙관적 락 버전';

    create table operations.marketing_campaign (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        active_scenario varchar(32),
        message_body varchar(2000) not null,
        message_subject varchar(200) not null,
        name varchar(100) not null,
        scenario varchar(32) not null check ((scenario in ('ABANDONED_CART','RESTOCK','NEW_PRODUCT','BIRTHDAY_COUPON','FIRST_PURCHASE_COUPON','REPURCHASE_COUPON'))),
        status varchar(16) not null check ((status in ('DRAFT','ACTIVE','PAUSED','ENDED'))),
        version bigint not null,
        primary key (id),
        constraint uk_marketing_campaign_active_scenario unique (active_scenario),
        constraint ck_marketing_campaign_active_scenario check ((status = 'ACTIVE' and active_scenario is not null and active_scenario = scenario) or (status <> 'ACTIVE' and active_scenario is null))
    );

    comment on table operations.marketing_campaign is
        '마케팅 캠페인';

    comment on column operations.marketing_campaign.id is
        '캠페인 아이디 (Snowflake)';

    comment on column operations.marketing_campaign.created_at is
        '생성 시각';

    comment on column operations.marketing_campaign.updated_at is
        '수정 시각';

    comment on column operations.marketing_campaign.active_scenario is
        '진행 중일 때만 시나리오 이름, 그 밖에는 null — 시나리오당 진행 중 하나를 유니크 키로 보장한다';

    comment on column operations.marketing_campaign.message_body is
        '메시지 본문 (단순 텍스트, 고객 개인정보 없음)';

    comment on column operations.marketing_campaign.message_subject is
        '메시지 제목 (단순 텍스트)';

    comment on column operations.marketing_campaign.name is
        '운영자가 구분하는 캠페인 이름';

    comment on column operations.marketing_campaign.scenario is
        '시나리오 (생성 뒤 바꾸지 않는다)';

    comment on column operations.marketing_campaign.status is
        '캠페인 상태 — 발송을 켜거나 끄지 않는다';

    comment on column operations.marketing_campaign.version is
        '낙관적 락 버전';

    create table operations.marketing_delivery (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        campaign_id bigint,
        finished_at timestamp(6) with time zone,
        member_id bigint not null,
        scenario varchar(32) not null check ((scenario in ('ABANDONED_CART','RESTOCK','NEW_PRODUCT','BIRTHDAY_COUPON','FIRST_PURCHASE_COUPON','REPURCHASE_COUPON'))),
        scheduled_at timestamp(6) with time zone not null,
        status varchar(32) not null check ((status in ('SCHEDULED','STUB_ACCEPTED','SKIPPED_NO_CONSENT','TEST_ACCEPTED','CHANNEL_REJECTED','OUTCOME_UNKNOWN','SKIPPED_CART_INACTIVE'))),
        subject_key varchar(100) not null,
        version bigint not null,
        primary key (id),
        constraint uk_marketing_delivery_scenario_member_id_subject_key unique (scenario, member_id, subject_key),
        constraint ck_marketing_delivery_finished check ((status = 'SCHEDULED') = (finished_at is null))
    );

    comment on table operations.marketing_delivery is
        '마케팅 발송 예약';

    comment on column operations.marketing_delivery.id is
        '발송 예약 아이디 (Snowflake)';

    comment on column operations.marketing_delivery.created_at is
        '생성 시각';

    comment on column operations.marketing_delivery.updated_at is
        '수정 시각';

    comment on column operations.marketing_delivery.campaign_id is
        '예약 시점에 진행 중이던 캠페인 (FK: marketing_campaign.id). 없으면 null';

    comment on column operations.marketing_delivery.finished_at is
        '자동 실행을 닫은 시각 또는 확정 응답 기록 시각. 예약 중이면 null';

    comment on column operations.marketing_delivery.member_id is
        '받는 회원 (외부 FK: auth-service member.id) — 연락처는 저장하지 않는다';

    comment on column operations.marketing_delivery.scenario is
        '시나리오';

    comment on column operations.marketing_delivery.scheduled_at is
        '실행 시각 (야간 발송 제한 창 밖)';

    comment on column operations.marketing_delivery.status is
        '자동 실행 상태와 채널 응답 분류 — 고객 도달 상태는 없다';

    comment on column operations.marketing_delivery.subject_key is
        '시나리오 안의 대상 키 (개인정보 없음)';

    comment on column operations.marketing_delivery.version is
        '낙관적 락 버전';

    create table operations.notification (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        kind varchar(32) not null check ((kind in ('JOB_SUCCEEDED','JOB_FAILED','JOB_CANCELLED','ANOMALY','LOW_STOCK','CS_HANDOFF','REPORT_READY'))),
        link_path varchar(200),
        read_at timestamp(6) with time zone,
        recipient_member_id bigint not null,
        severity varchar(16) not null check ((severity in ('INFO','WARNING','CRITICAL'))),
        source_id bigint not null,
        source_type varchar(32) not null,
        title varchar(120) not null,
        version bigint not null,
        primary key (id),
        constraint uk_notification_source_type_source_id_kind unique (source_type, source_id, kind)
    );

    comment on table operations.notification is
        '어드민 알림';

    comment on column operations.notification.id is
        '알림 아이디 (Snowflake)';

    comment on column operations.notification.created_at is
        '생성 시각';

    comment on column operations.notification.updated_at is
        '수정 시각';

    comment on column operations.notification.kind is
        '알림 종류';

    comment on column operations.notification.link_path is
        '어드민 화면 경로. 없으면 null';

    comment on column operations.notification.read_at is
        '읽은 시각. 아직이면 null';

    comment on column operations.notification.recipient_member_id is
        '받는 어드민 (외부 FK: auth-service member.id)';

    comment on column operations.notification.severity is
        '심각도';

    comment on column operations.notification.source_id is
        '출처 아이디. 작업이면 job.id';

    comment on column operations.notification.source_type is
        '출처 종류 (JOB 등)';

    comment on column operations.notification.title is
        '제목 (개인정보 원문 없음)';

    comment on column operations.notification.version is
        '낙관적 락 버전';

    create table operations.onboarding_tour_progress (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        current_step integer,
        finished_at timestamp(6) with time zone,
        guide_key varchar(64) not null,
        guide_version integer not null,
        member_id bigint not null,
        status varchar(16) not null check ((status in ('NOT_STARTED','IN_PROGRESS','COMPLETED','SKIPPED'))),
        version bigint not null,
        primary key (id),
        constraint uk_onboarding_tour_progress_member_id_guide_key unique (member_id, guide_key),
        constraint ck_onboarding_tour_progress_status check (status in ('IN_PROGRESS','COMPLETED','SKIPPED')),
        constraint ck_onboarding_tour_progress_current_step check (current_step is null or current_step >= 0)
    );

    comment on table operations.onboarding_tour_progress is
        '운영자별 안내 투어 진행 기록';

    comment on column operations.onboarding_tour_progress.id is
        '진행 기록 아이디 (Snowflake)';

    comment on column operations.onboarding_tour_progress.created_at is
        '생성 시각';

    comment on column operations.onboarding_tour_progress.updated_at is
        '수정 시각';

    comment on column operations.onboarding_tour_progress.current_step is
        '마지막으로 본 단계 (0부터). 모르면 null';

    comment on column operations.onboarding_tour_progress.finished_at is
        '완료 · 건너뜀이 된 시각. 끝나지 않았으면 null';

    comment on column operations.onboarding_tour_progress.guide_key is
        '안내 키 — 설정 허용 목록의 key ([a-z][a-z0-9-]{0,63})';

    comment on column operations.onboarding_tour_progress.guide_version is
        '기록한 안내 버전 (1부터). 설정 버전과 다르면 미시작으로 보인다';

    comment on column operations.onboarding_tour_progress.member_id is
        '운영자 (외부 FK: auth-service member.id)';

    comment on column operations.onboarding_tour_progress.status is
        '안내 상태 (IN_PROGRESS / COMPLETED / SKIPPED). 미시작은 행이 없다';

    comment on column operations.onboarding_tour_progress.version is
        '낙관적 락 버전';

    create table operations.outbox (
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

    comment on table operations.outbox is
        '이벤트 발행 대기열 (transactional outbox)';

    comment on column operations.outbox.id is
        'outbox 행 아이디 (Snowflake — 시간순, 같은 키의 발행 순서)';

    comment on column operations.outbox.created_at is
        '생성 시각';

    comment on column operations.outbox.updated_at is
        '수정 시각';

    comment on column operations.outbox.aggregate_id is
        '집합 아이디 — Kafka 키(같은 키는 같은 파티션 · 순서)';

    comment on column operations.outbox.aggregate_type is
        '집합 종류 (예: job)';

    comment on column operations.outbox.available_at is
        '이 시각부터 보낸다 — 예약 · 재시도 백오프 같은 지연 발행';

    comment on column operations.outbox.event_type is
        '이벤트 종류 — 토픽 끝 토막 (예: job-run)';

    comment on column operations.outbox.last_error_code is
        '마지막 발행 실패 코드 (예외 타입 · Kafka 오류 코드만, 메시지 원문 없음)';

    comment on column operations.outbox.payload is
        '이벤트 봉투 JSON (개인정보 원문 없음)';

    comment on column operations.outbox.publish_attempts is
        '실패한 발행 시도 수';

    comment on column operations.outbox.published_at is
        'Kafka 에 보낸 시각. 아직이면 null';

    comment on column operations.outbox.schema_version is
        '페이로드 계약 버전 (1부터)';

    comment on column operations.outbox.version is
        '낙관적 락 버전 — 발행 표시 · 실패 기록이 올린다';

    create table operations.outbox_alert_state (
        source varchar(16) not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        first_detected_at timestamp(6) with time zone,
        last_accepted_local_at timestamp(6) with time zone not null,
        last_alert_at timestamp(6) with time zone,
        last_observed_at timestamp(6) with time zone not null,
        status varchar(16) not null check ((status in ('NORMAL','ACTIVE'))),
        version bigint not null,
        primary key (source),
        constraint ck_outbox_alert_state_source check (source in ('PAYMENT','RESTORE_AGING','RESTORE_HELD','REFUND_RECORDING','ORDER')),
        constraint ck_outbox_alert_state_incident check ((status = 'NORMAL' and first_detected_at is null and last_alert_at is null) or (status = 'ACTIVE' and first_detected_at is not null and last_alert_at is not null))
    );

    comment on table operations.outbox_alert_state is
        'Payment outbox observation incident watermarks';

    comment on column operations.outbox_alert_state.source is
        'Allowlisted observation source';

    comment on column operations.outbox_alert_state.created_at is
        '생성 시각';

    comment on column operations.outbox_alert_state.updated_at is
        '수정 시각';

    comment on column operations.outbox_alert_state.first_detected_at is
        'First qualifying source observation timestamp';

    comment on column operations.outbox_alert_state.last_accepted_local_at is
        'Last accepted local timestamp';

    comment on column operations.outbox_alert_state.last_alert_at is
        'Last actual alert local timestamp';

    comment on column operations.outbox_alert_state.last_observed_at is
        'Last accepted source observation timestamp';

    comment on column operations.outbox_alert_state.status is
        'Observation incident status';

    comment on column operations.outbox_alert_state.version is
        'Optimistic lock version';

    create table operations.payment_anomaly_alert_state (
        family varchar(32) not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        first_detected_at timestamp(6) with time zone,
        last_accepted_local_at timestamp(6) with time zone not null,
        last_alert_at timestamp(6) with time zone,
        last_observed_at timestamp(6) with time zone not null,
        severity varchar(16) check ((severity in ('INFO','WARNING','CRITICAL'))),
        status varchar(16) not null check ((status in ('NORMAL','ACTIVE'))),
        version bigint not null,
        primary key (family),
        constraint ck_payment_anomaly_alert_state_family check (family in ('UNKNOWN','IN_PROGRESS','RETURNED_READY','LATE_APPROVED','DONE_ORDER_UNSYNCED','AUTO_CANCEL_MANUAL_REVIEW')),
        constraint ck_payment_anomaly_alert_state_incident check ((status = 'NORMAL' and severity is null and first_detected_at is null and last_alert_at is null) or (status = 'ACTIVE' and severity is not null and severity in ('WARNING','CRITICAL') and first_detected_at is not null and last_alert_at is not null)),
        constraint ck_payment_anomaly_alert_state_severity check (status = 'NORMAL' or family = 'UNKNOWN' or (family in ('IN_PROGRESS','RETURNED_READY') and severity = 'WARNING') or (family in ('LATE_APPROVED','DONE_ORDER_UNSYNCED','AUTO_CANCEL_MANUAL_REVIEW') and severity = 'CRITICAL')),
        constraint ck_payment_anomaly_alert_state_chronology check (last_observed_at <= last_accepted_local_at and (status = 'NORMAL' or (first_detected_at <= last_observed_at and first_detected_at <= last_alert_at and last_alert_at <= last_accepted_local_at)))
    );

    comment on table operations.payment_anomaly_alert_state is
        '결제 이상 여섯 사건의 수락 워터마크';

    comment on column operations.payment_anomaly_alert_state.family is
        '허용된 결제 이상 사건 키';

    comment on column operations.payment_anomaly_alert_state.created_at is
        '생성 시각';

    comment on column operations.payment_anomaly_alert_state.updated_at is
        '수정 시각';

    comment on column operations.payment_anomaly_alert_state.first_detected_at is
        '사건 개시 원천 시각';

    comment on column operations.payment_anomaly_alert_state.last_accepted_local_at is
        '마지막 수락 로컬 시각';

    comment on column operations.payment_anomaly_alert_state.last_alert_at is
        '마지막 알림 로컬 시각';

    comment on column operations.payment_anomaly_alert_state.last_observed_at is
        '마지막 수락 원천 시각';

    comment on column operations.payment_anomaly_alert_state.severity is
        '활성 사건의 최고 긴급도';

    comment on column operations.payment_anomaly_alert_state.status is
        '사건 상태';

    comment on column operations.payment_anomaly_alert_state.version is
        '낙관적 락 버전';

    create table operations.product_draft_generation_receipt (
        draft_id bigint not null,
        generation_no integer not null,
        expires_at timestamp(6) with time zone not null,
        input_hash varchar(64) not null,
        job_id bigint not null,
        requested_by_member_id bigint not null,
        primary key (draft_id, generation_no),
        constraint uk_product_draft_generation_receipt_job_id unique (job_id),
        constraint ck_product_draft_generation_receipt_generation_no check (generation_no between 1 and 3)
    );

    comment on table operations.product_draft_generation_receipt is
        '상품 초안 생성 등록 영수증';

    comment on column operations.product_draft_generation_receipt.draft_id is
        '초안 식별자 (외부 FK: product-service product_draft.id)';

    comment on column operations.product_draft_generation_receipt.generation_no is
        '생성 회차 (1~3)';

    comment on column operations.product_draft_generation_receipt.expires_at is
        '초안 만료 시각';

    comment on column operations.product_draft_generation_receipt.input_hash is
        '정규화한 입력 SHA-256';

    comment on column operations.product_draft_generation_receipt.job_id is
        '작업 식별자 (FK: operations.job.id)';

    comment on column operations.product_draft_generation_receipt.requested_by_member_id is
        '요청자 식별자 (외부 FK: auth-service member.id)';

    create table operations.reorder_explanation_execution (
        sku_id bigint not null,
        calculated_at timestamp(6) with time zone not null,
        recipe_version varchar(64) not null,
        dispatch_token uuid not null,
        explanation varchar(400),
        generated_at timestamp(6) with time zone,
        job_id bigint not null,
        primary key (sku_id, calculated_at, recipe_version),
        constraint ck_reorder_explanation_execution_ids check (sku_id > 0 and job_id > 0),
        constraint ck_reorder_explanation_execution_result check ((explanation is null and generated_at is null) or (explanation is not null and generated_at is not null))
    );

    comment on table operations.reorder_explanation_execution is
        '재주문 설명 입력별 전송 예약과 검증된 결과';

    comment on column operations.reorder_explanation_execution.sku_id is
        '상품 스냅숏의 SKU 식별자 (외부 FK: product-service sku.id)';

    comment on column operations.reorder_explanation_execution.calculated_at is
        '상품 추천 스냅숏의 계산 시각';

    comment on column operations.reorder_explanation_execution.recipe_version is
        '서버가 지정한 설명 레시피 버전';

    comment on column operations.reorder_explanation_execution.dispatch_token is
        '최초 실행자만 결과를 저장할 수 있는 예약 토큰';

    comment on column operations.reorder_explanation_execution.explanation is
        '검증된 재주문 설명 평문';

    comment on column operations.reorder_explanation_execution.generated_at is
        '설명 생성 시각';

    comment on column operations.reorder_explanation_execution.job_id is
        '예약한 작업 식별자 (FK: operations.job.id)';

    create table operations.reorder_explanation_input (
        sku_id bigint not null,
        calculated_at timestamp(6) with time zone not null,
        recipe_version varchar(64) not null,
        created_at timestamp(6) with time zone not null,
        facts_json text not null,
        input_hash varchar(64) not null,
        requested_by_member_id bigint not null,
        primary key (sku_id, calculated_at, recipe_version),
        constraint ck_reorder_explanation_input_ids check (sku_id > 0 and requested_by_member_id > 0)
    );

    comment on table operations.reorder_explanation_input is
        '세대·레시피별 최초 재주문 설명 입력';

    comment on column operations.reorder_explanation_input.sku_id is
        '상품 스냅숏의 SKU 식별자 (외부 FK: product-service sku.id)';

    comment on column operations.reorder_explanation_input.calculated_at is
        '상품 추천 스냅숏의 계산 시각';

    comment on column operations.reorder_explanation_input.recipe_version is
        '서버가 지정한 설명 레시피 버전';

    comment on column operations.reorder_explanation_input.created_at is
        '입력을 최초 저장한 시각';

    comment on column operations.reorder_explanation_input.facts_json is
        '정제한 설명 사실의 정규 JSON';

    comment on column operations.reorder_explanation_input.input_hash is
        '정규 JSON UTF-8 SHA-256';

    comment on column operations.reorder_explanation_input.requested_by_member_id is
        '최초 운영자 식별자 (외부 FK: auth-service member.id)';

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

    comment on table operations.reorder_explanation_registration is
        '세대·레시피별 재주문 설명 작업 등록 영수증';

    comment on column operations.reorder_explanation_registration.sku_id is
        '상품 스냅숏의 SKU 식별자 (외부 FK: product-service sku.id)';

    comment on column operations.reorder_explanation_registration.calculated_at is
        '상품 추천 스냅숏의 계산 시각';

    comment on column operations.reorder_explanation_registration.recipe_version is
        '서버가 지정한 설명 레시피 버전';

    comment on column operations.reorder_explanation_registration.job_id is
        '등록된 작업 식별자 (FK: operations.job.id)';

    comment on column operations.reorder_explanation_registration.requested_by_member_id is
        '최초 운영자 식별자 (외부 FK: auth-service member.id)';

    create table operations.sales_daily_payment_method (
        id bigint not null,
        aggregated_at timestamp(6) with time zone not null,
        approval_count bigint not null,
        currency varchar(3) not null,
        gross_approved_amount bigint not null,
        method varchar(30) not null,
        sales_date date not null,
        primary key (id),
        constraint uk_sales_daily_payment_method_sales_date_currency_method unique (sales_date, currency, method),
        constraint ck_sales_daily_payment_method_non_negative check (approval_count >= 0 and gross_approved_amount >= 0)
    );

    comment on table operations.sales_daily_payment_method is
        '일별 결제수단별 정상 승인 — 매장 시간대 날짜 · 통화 · 결제수단별 최초 승인 원금 (순매출 아님)';

    comment on column operations.sales_daily_payment_method.id is
        '일별 결제수단 승인 아이디 (Snowflake)';

    comment on column operations.sales_daily_payment_method.aggregated_at is
        '집계 시각 — 날짜 단위 교체 때 다시 쓴다';

    comment on column operations.sales_daily_payment_method.approval_count is
        '정상 승인된 결제 시도 건수';

    comment on column operations.sales_daily_payment_method.currency is
        '금액 칸의 통화 (ISO 4217) — 환산하지 않는다';

    comment on column operations.sales_daily_payment_method.gross_approved_amount is
        '최초 승인 원금 합 — 취소 뒤에도 줄지 않는다 (최소 화폐 단위, currency)';

    comment on column operations.sales_daily_payment_method.method is
        '결제수단 코드 (payment-service PaymentMethod, 예: CARD)';

    comment on column operations.sales_daily_payment_method.sales_date is
        '매장 시간대(operations.sales-report.zone) 기준 PG 승인일';

    create table operations.sales_daily_product (
        id bigint not null,
        aggregated_at timestamp(6) with time zone not null,
        category_id bigint,
        category_name varchar(100),
        currency varchar(3) not null,
        definition_version varchar(20) not null,
        line_amount bigint not null,
        order_count bigint not null,
        product_id bigint not null,
        product_name varchar(200) not null,
        products_truncated boolean not null,
        quantity bigint not null,
        root_category_id bigint,
        root_category_name varchar(100),
        sales_date date not null,
        primary key (id),
        constraint uk_sales_daily_product_sales_date_product_id_currency unique (sales_date, product_id, currency),
        constraint ck_sales_daily_product_non_negative check (product_id > 0 and quantity >= 0 and line_amount >= 0 and order_count >= 0)
    );

    comment on table operations.sales_daily_product is
        '일별 상품 매출 — 매장 시간대 날짜 · 상품 · 통화별 주문 항목 합';

    comment on column operations.sales_daily_product.id is
        '일별 상품 매출 아이디 (Snowflake)';

    comment on column operations.sales_daily_product.aggregated_at is
        '집계 시각 — 날짜 단위 교체 때 다시 쓴다';

    comment on column operations.sales_daily_product.category_id is
        '집계 시점의 대표 카테고리 (외부 FK: product-service category.id). null 이면 미분류';

    comment on column operations.sales_daily_product.category_name is
        '집계 시점의 대표 카테고리명. null 이면 미분류';

    comment on column operations.sales_daily_product.currency is
        '금액 칸의 통화 (ISO 4217) — 환산하지 않는다';

    comment on column operations.sales_daily_product.definition_version is
        '원천 주문 집계 정의 버전 (order-service sales-summary definitionVersion)';

    comment on column operations.sales_daily_product.line_amount is
        '줄 금액(판매가 x 수량) 합 (최소 화폐 단위, currency)';

    comment on column operations.sales_daily_product.order_count is
        '이 상품이 담긴 주문 수';

    comment on column operations.sales_daily_product.product_id is
        '상품 (외부 FK: product-service product.id)';

    comment on column operations.sales_daily_product.product_name is
        '집계 당시 가장 최근 주문 항목의 주문 시점 상품명 (스냅숏)';

    comment on column operations.sales_daily_product.products_truncated is
        '원천이 그날 상품 행을 통화별 1000행 상한에서 잘랐는가 — 날짜 단위 값을 행마다 싣는다';

    comment on column operations.sales_daily_product.quantity is
        '주문 수량 합';

    comment on column operations.sales_daily_product.root_category_id is
        '집계 시점의 최상위 카테고리 (외부 FK: product-service category.id). null 이면 미분류';

    comment on column operations.sales_daily_product.root_category_name is
        '집계 시점의 최상위 카테고리명. null 이면 미분류';

    comment on column operations.sales_daily_product.sales_date is
        '매장 시간대(operations.sales-report.zone) 기준 결제 승인일';

    create table operations.sales_daily_summary (
        id bigint not null,
        aggregated_at timestamp(6) with time zone not null,
        cancellation_order_count bigint not null,
        currency varchar(3) not null,
        definition_version varchar(20) not null,
        gross_amount bigint not null,
        items_amount bigint not null,
        net_amount bigint not null,
        paid_order_count bigint not null,
        refunded_amount bigint not null,
        return_order_count bigint not null,
        sales_date date not null,
        shipping_fee_amount bigint not null,
        shipping_scope varchar(20) not null,
        primary key (id),
        constraint uk_sales_daily_summary_sales_date_currency_shipping_scope unique (sales_date, currency, shipping_scope),
        constraint ck_sales_daily_summary_non_negative check (paid_order_count >= 0 and items_amount >= 0 and shipping_fee_amount >= 0 and gross_amount >= 0 and refunded_amount >= 0 and net_amount >= 0 and cancellation_order_count >= 0 and return_order_count >= 0)
    );

    comment on table operations.sales_daily_summary is
        '일별 매출 요약 — 매장 시간대 날짜 · 통화 · 배송 범위별 결제 승인 코호트';

    comment on column operations.sales_daily_summary.id is
        '일별 매출 요약 아이디 (Snowflake)';

    comment on column operations.sales_daily_summary.aggregated_at is
        '집계 시각 — 날짜 단위 교체 때 다시 쓴다';

    comment on column operations.sales_daily_summary.cancellation_order_count is
        '거절되지 않은 취소 클레임이 있는 주문 수';

    comment on column operations.sales_daily_summary.currency is
        '금액 칸의 통화 (ISO 4217) — 환산하지 않는다';

    comment on column operations.sales_daily_summary.definition_version is
        '원천 주문 집계 정의 버전 (order-service sales-summary definitionVersion)';

    comment on column operations.sales_daily_summary.gross_amount is
        '결제 금액 합 = 상품 합계 + 배송비 (최소 화폐 단위, currency)';

    comment on column operations.sales_daily_summary.items_amount is
        '상품 합계의 합 (주문 시점 스냅숏, 최소 화폐 단위, currency)';

    comment on column operations.sales_daily_summary.net_amount is
        '순매출 = 결제 금액 합 - 환불액 합 (최소 화폐 단위, currency)';

    comment on column operations.sales_daily_summary.paid_order_count is
        '결제 승인된 주문 수';

    comment on column operations.sales_daily_summary.refunded_amount is
        '이 주문들의 환불 기록 클레임 환불액 합 (최소 화폐 단위, currency)';

    comment on column operations.sales_daily_summary.return_order_count is
        '거절되지 않은 반품 클레임이 있는 주문 수';

    comment on column operations.sales_daily_summary.sales_date is
        '매장 시간대(operations.sales-report.zone) 기준 결제 승인일';

    comment on column operations.sales_daily_summary.shipping_fee_amount is
        '받은 배송비의 합 (주문 시점 스냅숏, 최소 화폐 단위, currency)';

    comment on column operations.sales_daily_summary.shipping_scope is
        '배송 범위 코드 (DOMESTIC / INTERNATIONAL)';

    create table operations.sales_report (
        id bigint not null,
        definition_version varchar(20) not null,
        end_date date not null,
        generated_at timestamp(6) with time zone not null,
        generation_source varchar(20) not null check ((generation_source in ('SCHEDULED','REQUESTED'))),
        job_id bigint,
        period_type varchar(20) not null check ((period_type in ('DAILY','WEEKLY','MONTHLY'))),
        recovery_receipt boolean,
        result_json varchar(262144) not null,
        start_date date not null,
        primary key (id),
        constraint uk_sales_report_job_id_recovery_receipt unique (job_id, recovery_receipt),
        constraint ck_sales_report_period_range check (start_date <= end_date and (job_id is null or job_id > 0)),
        constraint ck_sales_report_recovery_receipt check (recovery_receipt is null or (recovery_receipt = true and job_id is not null and generation_source = 'SCHEDULED'))
    );

    comment on table operations.sales_report is
        '매출 리포트 — 일별 매출 요약을 기간(일 · 주 · 월)으로 합산한 결과 (같은 기간도 새 행으로 쌓는 이력)';

    comment on column operations.sales_report.id is
        '매출 리포트 아이디 (Snowflake)';

    comment on column operations.sales_report.definition_version is
        '리포트 정의 버전 — 결과 칸 · 계산 규칙이 바뀌면 올린다';

    comment on column operations.sales_report.end_date is
        '기간 종료일 (포함, 매장 시간대 operations.sales-report.zone)';

    comment on column operations.sales_report.generated_at is
        '리포트를 만든 시각';

    comment on column operations.sales_report.generation_source is
        '생성 방식 (SCHEDULED 정기 / REQUESTED 운영자 요청)';

    comment on column operations.sales_report.job_id is
        '리포트를 만든 작업 (FK: operations.job.id). 작업 없이 만들었으면 null';

    comment on column operations.sales_report.period_type is
        '기간 단위 (DAILY / WEEKLY / MONTHLY)';

    comment on column operations.sales_report.recovery_receipt is
        '기간이 확정된 정기 작업의 결과 확정 표식 — 같은 작업에 true 한 행, 이전 결과와 요청 생성은 null';

    comment on column operations.sales_report.result_json is
        '리포트 내용 JSON (256KiB 이하) — 통화별 합계 · 상위 상품 · 카테고리 · 결제수단 합만 있고 주문번호 · 고객 정보는 없다';

    comment on column operations.sales_report.start_date is
        '기간 시작일 (포함, 매장 시간대 operations.sales-report.zone)';

    create table operations.shedlock (
        name varchar(64) not null,
        lock_until timestamp(6) with time zone not null,
        locked_at timestamp(6) with time zone not null,
        locked_by varchar(255) not null,
        primary key (name)
    );

    comment on table operations.shedlock is
        '단일 실행 락 (ShedLock — outbox 릴레이 · 정기 작업 플래너)';

    comment on column operations.shedlock.name is
        '락 이름';

    comment on column operations.shedlock.lock_until is
        '이 시각까지 락을 쥔다';

    comment on column operations.shedlock.locked_at is
        '락을 잡은 시각';

    comment on column operations.shedlock.locked_by is
        '락을 잡은 인스턴스 (호스트 이름)';

    create table operations.size_chart_generation_receipt (
        draft_id bigint not null,
        expires_at timestamp(6) with time zone not null,
        input_hash varchar(64) not null,
        job_id bigint not null,
        requested_by_member_id bigint not null,
        primary key (draft_id),
        constraint uk_size_chart_generation_receipt_job_id unique (job_id)
    );

    comment on table operations.size_chart_generation_receipt is
        '사이즈표 생성 등록 영수증';

    comment on column operations.size_chart_generation_receipt.draft_id is
        '초안 식별자 (FK: product.size_chart_draft.id)';

    comment on column operations.size_chart_generation_receipt.expires_at is
        '초안 만료 시각';

    comment on column operations.size_chart_generation_receipt.input_hash is
        '정규화한 입력 SHA-256';

    comment on column operations.size_chart_generation_receipt.job_id is
        '작업 식별자 (FK: operations.job.id)';

    comment on column operations.size_chart_generation_receipt.requested_by_member_id is
        '요청자 식별자 (FK: auth.member.id)';

    create table operations.store_brand_revision (
        version bigint not null,
        actor_member_id bigint not null,
        created_at timestamp(6) with time zone not null,
        dark_logo_alt_text varchar(160),
        dark_logo_id uuid,
        draft_version bigint not null,
        icon_alt_text varchar(160),
        icon_id uuid,
        logo_alt_text varchar(160),
        logo_id uuid,
        published_version bigint,
        restored_from_version bigint,
        primary key (version),
        constraint ck_store_brand_revision_pointers check (version > 0 and draft_version between 1 and version and (published_version is null or published_version between 1 and version) and (draft_version = version or (published_version is not null and published_version = version)) and (restored_from_version is null or     (published_version is not null and published_version = version and restored_from_version between 1 and version - 1)) ),
        constraint ck_store_brand_revision_asset_pairs check ((logo_id is null) = (logo_alt_text is null) and (dark_logo_id is null) = (dark_logo_alt_text is null) and (icon_id is null) = (icon_alt_text is null) )
    );

    comment on table operations.store_brand_revision is
        '스토어 브랜드 편집·게시·복구 이력';

    comment on column operations.store_brand_revision.actor_member_id is
        '작업 관리자 아이디 (외부 FK: auth-service member.id)';

    create table operations.store_footer (
        id bigint not null,
        latest_revision integer not null,
        published_revision integer,
        version bigint not null,
        primary key (id),
        constraint ck_store_footer_singleton check (id = 1),
        constraint ck_store_footer_pointers check (latest_revision > 0 and (published_revision is null or (published_revision > 0 and published_revision <= latest_revision))),
        constraint ck_store_footer_version check (version >= 0)
    );

    comment on table operations.store_footer is
        '스토어 푸터 단일 설정 루트';

    comment on column operations.store_footer.id is
        '고정 루트 아이디 (1)';

    comment on column operations.store_footer.latest_revision is
        '최신 리비전 번호';

    comment on column operations.store_footer.published_revision is
        '게시 리비전 번호 (미게시 null)';

    comment on column operations.store_footer.version is
        '낙관적 편집 버전';

    create table operations.store_footer_link (
        id bigint not null,
        display_order integer not null,
        label_en varchar(80) not null,
        label_ko varchar(80) not null,
        revision_id bigint not null,
        type varchar(20) not null,
        url varchar(2048) not null,
        visible boolean not null,
        primary key (id),
        constraint uk_store_footer_link_revision_id_display_order unique (revision_id, display_order),
        constraint ck_store_footer_link_type check (type in ('INSTAGRAM', 'KAKAO_CHANNEL', 'CUSTOM')),
        constraint ck_store_footer_link_order check (display_order between 0 and 999)
    );

    comment on table operations.store_footer_link is
        '푸터 리비전별 불변 링크';

    comment on column operations.store_footer_link.id is
        '링크 행 아이디 (Snowflake)';

    comment on column operations.store_footer_link.display_order is
        '표시 순서';

    comment on column operations.store_footer_link.label_en is
        '영문 표시명';

    comment on column operations.store_footer_link.label_ko is
        '국문 표시명';

    comment on column operations.store_footer_link.revision_id is
        '리비전 아이디 (FK: store_footer_revision.id)';

    comment on column operations.store_footer_link.type is
        '링크 유형 제어 코드';

    comment on column operations.store_footer_link.url is
        '검증한 외부 HTTPS 주소';

    comment on column operations.store_footer_link.visible is
        '공개 노출 여부';

    create table operations.store_footer_revision (
        id bigint not null,
        copyright_en varchar(200),
        copyright_ko varchar(200),
        created_at timestamp(6) with time zone not null,
        created_by bigint not null,
        footer_id bigint not null,
        published_at timestamp(6) with time zone,
        published_by bigint,
        revision_number integer not null,
        primary key (id),
        constraint uk_store_footer_revision_footer_id_revision_number unique (footer_id, revision_number),
        constraint ck_store_footer_revision_number check (revision_number > 0),
        constraint ck_store_footer_revision_root check (footer_id = 1),
        constraint ck_store_footer_revision_publication check ((published_by is null and published_at is null) or (published_by is not null and published_at is not null))
    );

    comment on table operations.store_footer_revision is
        '푸터 불변 이중 언어 리비전';

    comment on column operations.store_footer_revision.id is
        '리비전 아이디 (Snowflake)';

    comment on column operations.store_footer_revision.copyright_en is
        '영문 저작권 문구';

    comment on column operations.store_footer_revision.copyright_ko is
        '국문 저작권 문구';

    comment on column operations.store_footer_revision.created_at is
        '작성 시각 (UTC)';

    comment on column operations.store_footer_revision.created_by is
        '작성 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column operations.store_footer_revision.footer_id is
        '푸터 루트 아이디 (FK: store_footer.id)';

    comment on column operations.store_footer_revision.published_at is
        '최초 게시 시각 (UTC)';

    comment on column operations.store_footer_revision.published_by is
        '최초 게시 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column operations.store_footer_revision.revision_number is
        '리비전 번호';

    create table operations.store_navigation (
        id bigint not null,
        latest_revision integer not null,
        published_revision integer,
        version bigint not null,
        primary key (id),
        constraint ck_store_navigation_singleton check (id = 1),
        constraint ck_store_navigation_pointers check (latest_revision > 0 and (published_revision is null or (published_revision > 0 and published_revision <= latest_revision))),
        constraint ck_store_navigation_version check (version >= 0)
    );

    comment on table operations.store_navigation is
        '스토어 상단 메뉴 단일 설정 루트';

    comment on column operations.store_navigation.id is
        '고정 루트 아이디 (1)';

    comment on column operations.store_navigation.latest_revision is
        '최신 리비전 번호';

    comment on column operations.store_navigation.published_revision is
        '게시 리비전 번호 (미게시 null)';

    comment on column operations.store_navigation.version is
        '낙관적 편집 버전';

    create table operations.store_navigation_item (
        item_key varchar(40) not null,
        revision_id bigint not null,
        category_id bigint,
        description_en varchar(80),
        description_ko varchar(80),
        display_order integer not null,
        label_en varchar(40) not null,
        label_ko varchar(40) not null,
        parent_key varchar(40),
        primary_menu boolean default false not null,
        shortcut_menu boolean default false not null,
        type varchar(20) not null,
        url varchar(2048),
        visible boolean not null,
        primary key (item_key, revision_id),
        constraint ck_store_navigation_item_type check (type in ('INTERNAL', 'EXTERNAL', 'CATEGORY', 'NONE')),
        constraint ck_store_navigation_item_order check (display_order between 0 and 999),
        constraint ck_store_navigation_item_parent check (parent_key is null or parent_key <> item_key),
        constraint ck_store_navigation_item_target check ((type in ('INTERNAL', 'EXTERNAL') and url is not null and category_id is null) or (type = 'CATEGORY' and url is null and category_id > 0) or (type = 'NONE' and url is null and category_id is null)),
        constraint ck_store_navigation_item_description check ((description_ko is null and description_en is null) or (description_ko is not null and description_en is not null)),
        constraint ck_store_navigation_item_placement check (parent_key is null or (primary_menu = false and shortcut_menu = false))
    );

    comment on table operations.store_navigation_item is
        '상단 메뉴 리비전별 불변 항목';

    comment on column operations.store_navigation_item.item_key is
        '리비전 안 편집용 항목 key';

    comment on column operations.store_navigation_item.revision_id is
        '리비전 아이디 (FK: store_navigation_revision.id)';

    comment on column operations.store_navigation_item.category_id is
        '카테고리 아이디 (외부 FK: product-service category.id, CATEGORY 만)';

    comment on column operations.store_navigation_item.description_en is
        '영문 한 줄 설명 (없으면 국문과 함께 null)';

    comment on column operations.store_navigation_item.description_ko is
        '국문 한 줄 설명 (없으면 영문과 함께 null)';

    comment on column operations.store_navigation_item.display_order is
        '같은 상위 항목 안 표시 순서';

    comment on column operations.store_navigation_item.label_en is
        '영문 표시명';

    comment on column operations.store_navigation_item.label_ko is
        '국문 표시명';

    comment on column operations.store_navigation_item.parent_key is
        '같은 리비전의 상위 항목 key (최상위 null)';

    comment on column operations.store_navigation_item.primary_menu is
        'PC 헤더 1차 메뉴 노출 (최상위 항목만)';

    comment on column operations.store_navigation_item.shortcut_menu is
        '모바일 헤더 바로가기 노출 (최상위 항목만)';

    comment on column operations.store_navigation_item.type is
        '메뉴 유형 제어 코드';

    comment on column operations.store_navigation_item.url is
        '검증한 내부 경로 또는 외부 HTTPS 주소 (CATEGORY·NONE 은 null)';

    comment on column operations.store_navigation_item.visible is
        '공개 노출 여부';

    create table operations.store_navigation_revision (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        created_by bigint not null,
        navigation_id bigint not null,
        published_at timestamp(6) with time zone,
        published_by bigint,
        revision_number integer not null,
        primary key (id),
        constraint uk_store_navigation_revision_navigation_id_revision_number unique (navigation_id, revision_number),
        constraint ck_store_navigation_revision_number check (revision_number > 0),
        constraint ck_store_navigation_revision_root check (navigation_id = 1),
        constraint ck_store_navigation_revision_publication check ((published_by is null and published_at is null) or (published_by is not null and published_at is not null))
    );

    comment on table operations.store_navigation_revision is
        '상단 메뉴 불변 리비전';

    comment on column operations.store_navigation_revision.id is
        '리비전 아이디 (Snowflake)';

    comment on column operations.store_navigation_revision.created_at is
        '작성 시각 (UTC)';

    comment on column operations.store_navigation_revision.created_by is
        '작성 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column operations.store_navigation_revision.navigation_id is
        '상단 메뉴 루트 아이디 (FK: store_navigation.id)';

    comment on column operations.store_navigation_revision.published_at is
        '최초 게시 시각 (UTC)';

    comment on column operations.store_navigation_revision.published_by is
        '최초 게시 관리자 아이디 (외부 FK: auth-service member.id)';

    comment on column operations.store_navigation_revision.revision_number is
        '리비전 번호';

    create table operations.store_profile (
        id bigint not null,
        address varchar(500) not null,
        business_registration_number varchar(100) not null,
        company_name varchar(200) not null,
        country_code varchar(2) not null,
        customer_service_email varchar(254) not null,
        customer_service_hours varchar(500),
        customer_service_phone varchar(50),
        mail_order_registration_number varchar(100),
        representative_name varchar(100) not null,
        store_name varchar(100) not null,
        version bigint not null,
        primary key (id),
        constraint ck_store_profile_singleton check (id = 1)
    );

    comment on table operations.store_profile is
        '배포당 단일 쇼핑몰 공개 사업자·고객센터 정보';

    comment on column operations.store_profile.id is
        '배포당 단일 프로필 고정 키';

    comment on column operations.store_profile.address is
        '공개 사업장 주소';

    comment on column operations.store_profile.business_registration_number is
        '사업자 식별 번호';

    comment on column operations.store_profile.company_name is
        '상호';

    comment on column operations.store_profile.country_code is
        'ISO 3166-1 alpha-2 국가 코드';

    comment on column operations.store_profile.customer_service_email is
        '고객센터 이메일';

    comment on column operations.store_profile.customer_service_hours is
        '고객센터 운영 시간';

    comment on column operations.store_profile.customer_service_phone is
        '고객센터 전화';

    comment on column operations.store_profile.mail_order_registration_number is
        '통신판매 신고 번호';

    comment on column operations.store_profile.representative_name is
        '대표자';

    comment on column operations.store_profile.store_name is
        '쇼핑몰 이름';

    comment on column operations.store_profile.version is
        '낙관적 편집 버전';

    create table operations.store_theme (
        id bigint not null,
        draft_tokens jsonb not null,
        published_revision bigint,
        version bigint not null,
        primary key (id),
        constraint ck_store_theme_singleton check (id = 1)
    );

    comment on table operations.store_theme is
        '스토어 테마 단일 초안';

    comment on column operations.store_theme.id is
        '배포당 고정 아이디 (1)';

    comment on column operations.store_theme.draft_tokens is
        '검증된 초안 CSS 토큰';

    comment on column operations.store_theme.published_revision is
        '최신 게시 번호 (FK: store_theme_publication.revision, 미게시 null)';

    comment on column operations.store_theme.version is
        '낙관적 편집 버전';

    create table operations.store_theme_publication (
        revision bigint not null,
        published_at timestamp(6) with time zone not null,
        published_by bigint not null,
        tokens jsonb not null,
        primary key (revision)
    );

    comment on table operations.store_theme_publication is
        '불변 스토어 테마 게시 이력';

    comment on column operations.store_theme_publication.revision is
        '스토어 테마 게시 번호';

    comment on column operations.store_theme_publication.published_at is
        '게시 시각';

    comment on column operations.store_theme_publication.published_by is
        '게시한 운영자 아이디 (외부 FK: auth-service member.id)';

    comment on column operations.store_theme_publication.tokens is
        '게시 당시 검증된 CSS 토큰';

    create table operations.visit_country_daily (
        country_code varchar(2) not null,
        visit_day date not null,
        landing_count bigint not null,
        primary key (country_code, visit_day),
        constraint ck_visit_country_daily_code check (country_code = '' or (char_length(country_code) = 2 and ltrim(country_code, 'ABCDEFGHIJKLMNOPQRSTUVWXYZ') = '')),
        constraint ck_visit_country_daily_count check (landing_count >= 0)
    );

    comment on table operations.visit_country_daily is
        '국가별 일간 유입 수';

    comment on column operations.visit_country_daily.country_code is
        'ISO 3166-1 alpha-2 국가 코드, 미확인은 빈 문자열';

    comment on column operations.visit_country_daily.visit_day is
        '한국 시간 기준 유입일';

    comment on column operations.visit_country_daily.landing_count is
        '탭 세션의 첫 페이지 조회 수';

    create table operations.visit_dwell_daily (
        page varchar(20) not null check ((page in ('HOME','CATEGORY','PRODUCT_LIST','PRODUCT_DETAIL','SEARCH','CART','CHECKOUT','ORDER','MYPAGE','CONTENT','OTHER'))),
        visit_day date not null,
        dwell_seconds bigint not null,
        sample_count bigint not null,
        primary key (page, visit_day),
        constraint ck_visit_dwell_daily_counts check (dwell_seconds >= 0 and sample_count >= 0)
    );

    comment on table operations.visit_dwell_daily is
        '페이지 종류별 일간 체류 시간 합계 · 건수';

    comment on column operations.visit_dwell_daily.page is
        '페이지 종류 (VisitPage)';

    comment on column operations.visit_dwell_daily.visit_day is
        '한국 시간 기준 수집일';

    comment on column operations.visit_dwell_daily.dwell_seconds is
        '체류 시간 합계(초, 건당 최대 1800초로 자름)';

    comment on column operations.visit_dwell_daily.sample_count is
        '체류 시간 보고 건수';

    create table operations.visit_event_receipt (
        event_id uuid not null,
        visit_day date not null,
        primary key (event_id)
    );

    comment on table operations.visit_event_receipt is
        '방문 이벤트 중복 방지 영수증';

    comment on column operations.visit_event_receipt.event_id is
        '클라이언트가 생성한 무작위 이벤트 UUID';

    comment on column operations.visit_event_receipt.visit_day is
        '한국 시간 기준 수집일';

    create table operations.visit_page_daily (
        page varchar(20) not null check ((page in ('HOME','CATEGORY','PRODUCT_LIST','PRODUCT_DETAIL','SEARCH','CART','CHECKOUT','ORDER','MYPAGE','CONTENT','OTHER'))),
        visit_day date not null,
        landing_count bigint not null,
        view_count bigint not null,
        primary key (page, visit_day),
        constraint ck_visit_page_daily_counts check (view_count >= 0 and landing_count >= 0)
    );

    comment on table operations.visit_page_daily is
        '페이지 종류별 일간 조회 · 유입 수';

    comment on column operations.visit_page_daily.page is
        '페이지 종류 (VisitPage)';

    comment on column operations.visit_page_daily.visit_day is
        '한국 시간 기준 수집일';

    comment on column operations.visit_page_daily.landing_count is
        '탭 세션의 첫 페이지 조회 수(유입 수, 고유 방문자 아님)';

    comment on column operations.visit_page_daily.view_count is
        '동의 후 집계한 페이지 조회 수';

    create table operations.visit_product_daily (
        product_id bigint not null,
        visit_day date not null,
        view_count bigint not null,
        primary key (product_id, visit_day),
        constraint ck_visit_product_daily_counts check (product_id > 0 and view_count >= 0)
    );

    comment on table operations.visit_product_daily is
        '상품별 일간 조회수';

    comment on column operations.visit_product_daily.product_id is
        '상품 식별자 (외부 참조: product-service product.id)';

    comment on column operations.visit_product_daily.visit_day is
        '한국 시간 기준 수집일';

    comment on column operations.visit_product_daily.view_count is
        '동의 후 집계한 조회수';

    create table operations.visit_referrer_daily (
        referrer_host varchar(253) not null,
        visit_day date not null,
        landing_count bigint not null,
        primary key (referrer_host, visit_day),
        constraint ck_visit_referrer_daily_counts check (landing_count >= 0)
    );

    comment on table operations.visit_referrer_daily is
        '유입 출처 호스트별 일간 유입 수';

    comment on column operations.visit_referrer_daily.referrer_host is
        '외부 출처 호스트 이름(소문자), 직접 유입은 빈 문자열, 하루 상한을 넘은 출처는 *';

    comment on column operations.visit_referrer_daily.visit_day is
        '한국 시간 기준 수집일';

    comment on column operations.visit_referrer_daily.landing_count is
        '탭 세션의 첫 페이지 조회 수(유입 수)';

    create table operations.visit_utm_daily (
        utm_campaign varchar(50) not null,
        utm_medium varchar(50) not null,
        utm_source varchar(50) not null,
        visit_day date not null,
        landing_count bigint not null,
        primary key (utm_campaign, utm_medium, utm_source, visit_day),
        constraint ck_visit_utm_daily_counts check (landing_count >= 0)
    );

    comment on table operations.visit_utm_daily is
        'UTM 조합별 일간 유입 수';

    comment on column operations.visit_utm_daily.utm_campaign is
        'utm_campaign(소문자), 없으면 빈 문자열, 하루 상한을 넘은 조합은 *';

    comment on column operations.visit_utm_daily.utm_medium is
        'utm_medium(소문자), 없으면 빈 문자열, 하루 상한을 넘은 조합은 *';

    comment on column operations.visit_utm_daily.utm_source is
        'utm_source(소문자), 없으면 빈 문자열, 하루 상한을 넘은 조합은 *';

    comment on column operations.visit_utm_daily.visit_day is
        '한국 시간 기준 수집일';

    comment on column operations.visit_utm_daily.landing_count is
        '탭 세션의 첫 페이지 조회 수(유입 수)';

    create index idx_ai_usage_call_called_at_id
       on operations.ai_usage_call (called_at, id);

    create index idx_ai_usage_call_status_called_at
       on operations.ai_usage_call (status, called_at);

    create index idx_assistant_finding_status_type_id
       on operations.assistant_finding (status, type, id);

    create index idx_job_status_lease_expires_at
       on operations.job (status, lease_expires_at);

    create index idx_job_type_dedup_key
       on operations.job (type, dedup_key);

    create index idx_job_type_id
       on operations.job (type, id);

    create index idx_job_result_file_next_delete_at_id
       on operations.job_result_file (next_delete_at, id);

    create index idx_job_result_file_job_id_attempt
       on operations.job_result_file (job_id, attempt);

    create index idx_marketing_delivery_member_id_finished_at
       on operations.marketing_delivery (member_id, finished_at);

    create index idx_marketing_delivery_campaign_id_created_at_id
       on operations.marketing_delivery (campaign_id, created_at, id);

    create index idx_notification_recipient_member_id_id
       on operations.notification (recipient_member_id, id);

    create index idx_notification_recipient_member_id_read_at
       on operations.notification (recipient_member_id, read_at);

    create index idx_notification_created_at
       on operations.notification (created_at);

    create index idx_outbox_published_at_available_at
       on operations.outbox (published_at, available_at);

    create index idx_sales_report_period_type_id
       on operations.sales_report (period_type, id);

    create index idx_store_navigation_item_revision_id
       on operations.store_navigation_item (revision_id);

    create index idx_visit_country_daily_visit_day
       on operations.visit_country_daily (visit_day);

    create index idx_visit_dwell_daily_visit_day
       on operations.visit_dwell_daily (visit_day);

    create index idx_visit_event_receipt_visit_day
       on operations.visit_event_receipt (visit_day);

    create index idx_visit_page_daily_visit_day
       on operations.visit_page_daily (visit_day);

    create index idx_visit_product_daily_visit_day
       on operations.visit_product_daily (visit_day);

    create index idx_visit_referrer_daily_visit_day
       on operations.visit_referrer_daily (visit_day);

    create index idx_visit_utm_daily_visit_day
       on operations.visit_utm_daily (visit_day);
