-- #839: #962 회차 테이블에 주문 생성으로 중단된 시각을 추가한다.
alter table orders.cart_abandonment_state
    add column checkout_invalidated_at timestamp(6) with time zone;

comment on column orders.cart_abandonment_state.checkout_invalidated_at is
    '현재 회차의 주문 생성에 따른 중단 시각';
