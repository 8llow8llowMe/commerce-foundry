set local lock_timeout = '3s';
alter table auth.member add column if not exists password_enabled boolean default true not null;
comment on column auth.member.password_enabled is '비밀번호를 인증 수단으로 쓰는 계정인지 (#1894). false 는 소셜로 가입한 고객이고 password_hash 는 난수 자리값이다';
alter table auth.member drop constraint if exists ck_member_password_disabled_customer;
alter table auth.member add constraint ck_member_password_disabled_customer check (password_enabled or role = 'CUSTOMER');
