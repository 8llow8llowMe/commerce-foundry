-- #839: complete the legacy upgrade fixtures for validation against the current entity model.
create table orders.cart_abandonment_state (
    member_id bigint not null,
    generation uuid not null,
    last_activity_at timestamp(6) with time zone not null,
    trigger_recorded_at timestamp(6) with time zone,
    primary key (member_id),
    constraint ck_cart_abandonment_state_member_id_trigger_recorded_at check (member_id > 0 and (trigger_recorded_at is null or trigger_recorded_at >= last_activity_at))
);

comment on table orders.cart_abandonment_state is
    '회원 장바구니 이탈 판정 회차';

comment on column orders.cart_abandonment_state.member_id is
    '회원 아이디 (외부 FK: auth-service member.id)';

comment on column orders.cart_abandonment_state.generation is
    '장바구니 변경 회차의 불투명 식별자';

comment on column orders.cart_abandonment_state.last_activity_at is
    '회차가 시작된 장바구니 변경 시각';

comment on column orders.cart_abandonment_state.trigger_recorded_at is
    '현재 회차의 outbox 기록 시각 (미기록이면 null)';
