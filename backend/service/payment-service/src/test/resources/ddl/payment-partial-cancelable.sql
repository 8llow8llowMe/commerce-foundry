-- #684 PR-3b 부분 취소 가능 여부. 운영자가 앱 배포 전에 psql -v ON_ERROR_STOP=1 -f 로 적용한다. 애플리케이션 자동 마이그레이션이 아니다.
-- nullable 칸 추가 1건이다. 기존 행은 null(모름 — order 는 불가로 본다)로 두고 백필하지 않는다. 다시 실행하면 칸이 이미 있어 실패하고 아무것도 바꾸지 않는다.
set client_encoding = 'UTF8';
begin;
set local lock_timeout = '2s';
alter table payment.payment add column partial_cancelable boolean;
comment on column payment.payment.partial_cancelable is
    '승인 때 PG 가 알려 준 부분 취소 가능 여부 (토스 isPartialCancelable). 승인 전 · PG 가 주지 않음 · 이 칸 추가 전 승인이면 null — order 는 null 을 불가로 본다';
commit;
