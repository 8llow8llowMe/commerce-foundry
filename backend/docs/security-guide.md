# Security Guide

> 인증·인가(JWT 발급·검증, Resource Server, 오류 코드, 키 배포·교체, 서비스 간 internal API 인증)의 정본이다. 구현은 `core/security-core` 다.
> 보안 구조의 요지는 `architecture-guide.md` §6, 시크릿 보관 규칙은 `secret-management.md` 를 따른다.

## 1. 구성

| 역할 | 누가 | 무엇으로 |
|------|------|----------|
| 발급 | auth-service 만 | 개인키(`JWT_PRIVATE_KEY`) · `JwtIssuer` · `OpaqueTokenGenerator` |
| 검증 | 서비스 전부 · auth · api-gateway | 공개키(`JWT_PUBLIC_KEY`, 교체 중 `JWT_PUBLIC_KEY_PREVIOUS`) |
| 서비스 토큰 (internal API) | 서비스 전부가 서로 — 게이트웨이 제외 | 공용 HS256 비밀(`INTERNAL_JWT_SECRET`, 교체 중 `INTERNAL_JWT_SECRET_PREVIOUS`) · `InternalTokenIssuer` · internal 체인 (§9) |

- 서명은 **RS256**(RSA 2048비트 이상)이다. 공개키가 새도 토큰을 만들 수 없다 — 검증하는 곳마다 서명 키를 나눠 줄 필요가 없다.
- 라이브러리는 Spring Security JOSE(Nimbus `JwtEncoder` / `JwtDecoder`)만 쓴다. jjwt 를 쓰지 않는다.
- **서비스는 게이트웨이가 넘긴 헤더를 믿지 않고 JWT 를 직접 검증한다.** 게이트웨이가 검증 결과를 `X-Member-Id` 같은 헤더로 넘기면,
  게이트웨이를 거치지 않은 요청(사설망 내부, 설정 실수)이 그 헤더를 위조해 아무 회원이 될 수 있다.

## 2. access 토큰

### 2-1. 헤더

| 필드 | 값 | 비고 |
|------|----|------|
| `alg` | `RS256` | 다른 값(`none`, `HS256` 포함)은 003 |
| `typ` | `at+jwt` | RFC 9068. `application/at+jwt` 도 같은 값으로 본다. 없거나 `JWT` 면 003 — 다른 용도의 JWT 가 access 토큰으로 쓰이지 않게 |
| `kid` | 공개키의 JWK 썸프린트(RFC 7638) | 같은 키면 어디서 계산해도 같다. `kid` 가 없는 토큰은 등록된 키를 모두 시도한다 |

### 2-2. claim

| claim | 값 | 검증 |
|-------|----|------|
| `iss` | `security.jwt.issuer` (기본 `commerce-foundry-auth`) | 일치 |
| `aud` | `security.jwt.audience` (기본 `commerce-foundry-api`) | 포함 |
| `sub` | memberId **문자열** (`"4611686018427387904"`) | 양의 정수, `String.valueOf(long)` 모양만 (`007` · `+1` 거부) |
| `role` | `CUSTOMER` · 기존 `ADMIN` · `OWNER` · `MANAGER` · `STAFF` 중 문자열 하나 (#236 PR-A) | `MemberRole` 이름과 대소문자까지 같아야 한다. PR-A는 새 역할을 해석만 하고 발급하지 않는다 |
| `iat` | 발급 시각(초) | — |
| `exp` | 발급 시각 + access TTL | 없으면 003, 지났으면 002 (시계 오차 허용 적용) |
| `jti` | UUID | 있어야 한다. 로그아웃 블랙리스트(#4)의 키 |

- `nbf` 는 넣지 않는다. iss 가 URL 이 아니므로 `Jwt#getIssuer()`(URL 변환)를 쓰지 않는다.
- TTL 기본 30분, **최대 1시간**(`security.jwt.issuance.access-token-ttl`). access 토큰은 발급 뒤 거둘 수 없어 길수록 탈취 시 악용 창과
  로그아웃 블랙리스트(#4) 보관 기간이 늘어난다. 긴 로그인 유지는 refresh 토큰으로 한다. 관리자 토큰도 같은 TTL 이고 refresh 가 없다(§11-1).
- 시계 오차 허용 기본 60초(`security.jwt.clock-skew`, 0 이상 5분 이하).
- 위반은 한 번에 모두 모아 판정한다 (§4-1).

### 2-3. refresh 토큰은 JWT 가 아니다

- `OpaqueTokenGenerator#generate()` — `SecureRandom` 32바이트를 base64url 무패딩(43자)으로. 뜻 없는 난수다.
- 서버 저장소에 있어야만 유효하므로 서명·claim 이 필요 없고, 탈취돼도 내용이 드러나지 않는다.
- 저장소에는 원문이 아니라 `OpaqueTokenGenerator#fingerprint(token)`(SHA-256, base64url 43자)을 키로 둔다.
  `RedisKey.of("auth", "refresh-token", fingerprint)` 처럼 그대로 쓸 수 있다.
- TTL 기본 14일(`security.jwt.issuance.refresh-token-ttl`).
- **전달은 응답 본문이다**(#4 결정 1) — 로그인 · 재발급 응답 `{accessToken, accessTokenExpiresIn, refreshToken, refreshTokenExpiresIn}`(수명은 초),
  `Cache-Control: no-store`. 쿠키는 BFF 가 만든다(게이트웨이 CORS `allowCredentials(false)` 유지).

#### 저장 구조 (auth-service `adapter/out/redis`, `StringRedisTemplate` + Lua)

| 키 | 타입 · 값 | TTL |
|----|-----------|-----|
| `auth:refresh-token:{fingerprint}` | HASH `{memberId, familyId, rotatedAt?, siblings?}` — `rotatedAt` 은 회전한 시각(epoch ms), `siblings` 는 유예 안 형제 발급 수 | `min(refresh TTL, 상한까지 남은 시간)` |
| `auth:refresh-family:{familyId}` | STRING **최초 로그인 시각(epoch ms)** — 있으면 그 family 의 토큰이 살아 있다. 회전해도 값을 다시 쓰지 않는다 | `min(refresh TTL, 상한까지 남은 시간)`, 회전마다 다시 건다 |
| `auth:refresh-member-cutoff:{memberId}` | STRING **회원 전체 폐기 시각(epoch ms)** (#1879) — 로그인 시각이 이 값 이하인 family 는 회전하지 못한다. 뒤로 돌아가지 않는다 | 절대 수명 + 허용 시계 오차 |

- family 는 로그인 한 번에서 회전으로 이어진 토큰 묶음이다(`familyId` = UUID). **폐기 = family 키 DEL** 하나로 그 family 의 토큰이 모두 무효가 된다
  (토큰 HASH 는 TTL 까지 남지만 family 가 없으면 읽기 · 회전 모두 무효다).
- 키는 auth 안에서만 쓰므로 auth 의 키 함수(`RefreshTokenRedisKeys`) 하나로 만든다. HASH 와 TTL 은 같은 Lua 스크립트에서 쓴다 (`coding-conventions.md` §9-7).
- 로그인은 새 family 와 첫 토큰을 한 스크립트로 저장한다. family 값은 로그인 시각(애플리케이션 `Clock`)이고 TTL 은 refresh TTL 그대로다
  (절대 수명 ≥ refresh TTL 이라 로그인 시점에는 줄어들 일이 없다).
- **회전은 family 의 최초 로그인 시각을 새로 쓰면 안 된다.** 절대 수명의 기준일 뿐 아니라 본인 확인의 근거다(#884) — 간편 로그인 전용 회원의 탈퇴가 이 시각으로 최근 로그인을 확인한다(§13-3).
  회전이 값을 갱신하면 refresh 만 가진 사람이 재발급 한 번으로 그 확인을 통과한다.

#### 재발급 (`POST /api/v1/auth/token/reissue`)

1. **모양 검사가 먼저다** — base64url 43자가 아니면(없음 · 빈 값 포함 — 필드 검증 400 을 두지 않는다) 지문을 계산하거나 저장소를 부르지 않고 401 `AUTH_010`.
2. 지문으로 HMGET(`memberId` · `familyId`) → family 키 존재 확인. 없으면 401 `AUTH_011`(만료 · 로그아웃 · 폐기 · 절대 수명 초과를 구분하지 않는다).
3. DB 에서 회원(역할)을 읽는다. 없거나 고객이 아니면 family 를 폐기하고 401 `AUTH_011`. **회원 조회를 회전보다 먼저 한다** —
   회전 뒤 DB 가 실패하면 "옛 토큰은 회전됐는데 새 토큰을 못 받은" 상태가 남기 때문이다.
4. Lua 회전(원자, 지금 시각은 애플리케이션 `Clock` 을 ARGV 로 넘긴다):

| 옛 토큰 상태 | 처리 | 결과 |
|--------------|------|------|
| 없음 · 읽은 memberId/familyId 와 다름 · family 없음 | 아무것도 쓰지 않는다 | 401 `AUTH_011` |
| family 값(로그인 시각)이 손상 — 정수 문자열(`^%d+$`)이 아님 · 무한대로 읽힘(숫자 309자리 이상) · **지금 + 허용 시계 오차(60초)보다 미래** (#143). **재사용 판정보다 먼저 본다** | 회전하지 않고 family DEL | 401 `AUTH_011` + warn 로그 |
| 로그인 시각이 회원 전체 폐기 시각 이하, 또는 그 폐기 시각이 손상 (#1879, 고객 비밀번호 재설정) | 회전하지 않고 family DEL | 401 `AUTH_011` + info 로그 |
| 절대 수명(기본 30일)까지 남은 시간(경과 음수는 0) < 1초 — **재사용 판정보다 먼저 본다** | 회전하지 않고 family DEL | 401 `AUTH_011` + info 로그 |
| `rotatedAt` 없음 (처음 쓰임) | `rotatedAt`=지금, 새 토큰 저장(HSET + PEXPIRE), family TTL 다시 걸기 | 200 새 쌍 |
| `rotatedAt` 있고 지금 − `rotatedAt` ≤ 유예(기본 30초, 음수는 0) · 형제 상한 안 | `siblings` 를 HINCRBY 하고 새 토큰(형제) 저장, family TTL 다시 걸기. **옛 토큰의 `rotatedAt` 은 그대로** — 유예는 첫 회전부터 재는 창이라 재시도가 창을 늘리지 못한다 | 200 새 쌍 + info 로그 |
| 유예 밖 재사용 · 형제 상한(기본 3) 초과 · `rotatedAt` 이 손상(family 값과 같은 규칙 — 정수 문자열 아님 · 무한대 · 지금 + 60초보다 미래) | family DEL — 형제 · 새 토큰까지 모두 무효 | 401 `AUTH_012` + warn 로그 |

- 새 토큰 · family 의 TTL 은 `min(refresh TTL, 로그인 시각 + 절대 수명 − 지금)` 이다(정상 회전 · 형제 발급 모두).
  **남은 시간이 1초 미만이면 회전하지 않고 만료로 본다**(`RefreshTokenRotationPolicy.MIN_REMAINING_LIFETIME`, Lua `1000`) — 응답 `refreshTokenExpiresIn` 이
  0초로 버려져 BFF 쿠키가 바로 지워지는 토큰을 내주지 않는다.
- 저장된 시각(family 값 · `rotatedAt`)은 Lua `epochMillis` 하나로 읽고 세 가지를 모두 통과해야 받는다 (#143).
  1. `^%d+$` 정수 문자열 — Lua `tonumber` 는 strtod 라 `"nan"` · `"inf"` · `"0x10"` · `"1e3"` 도 숫자로 읽는다. 이 검사가 막는 것은 이런 **문자**뿐이다.
  2. 유한 — 숫자만으로 된 값도 309자리를 넘으면 `tonumber` 가 무한대(`math.huge`)로 읽는다. 무한대는 3번(미래 판정)에서도 걸리므로
     이 검사는 **방어용 중복**이다 — 실제로 긴 숫자열을 막는 것은 3번이다. NaN 은 1번을 통과한 숫자열에서 나올 수 없으므로 **1번 패턴 검사가 `tonumber` 보다 먼저여야 한다**.
  3. 지금 + 허용 시계 오차 이하 — 미래 값을 받으면 경과가 0 으로 눌려 절대 수명 상한이 사실상 사라진다(아래 판정 시각).
- 스크립트가 판정과 같은 자리에서 한 번만 계산해 `{결과, TTL ms}` 로 돌려주고, **재발급 응답의 `refreshTokenExpiresIn` 은 이 값(초, 버림)이다** —
  BFF 쿠키 만료가 서버 키 TTL 과 맞는다. 로그인 응답은 refresh TTL 그대로다.
- 옛 토큰 HASH 의 TTL 은 회전해도 그대로다 — 남은 수명 동안 재사용 감지에 쓰인다.
- 키 타입이 어긋나 스크립트가 실패하면(WRONGTYPE 등) 저장소 장애와 같이 503 `AUTH_013` 이다.

5. access 토큰을 발급해 로그인과 같은 모양으로 답한다.

- 유예는 `auth.token.refresh-reuse-grace`(기본 30초, 0 이상 2분 이하 — #4 결정 6, FE `REISSUE_GRACE_MS` 와 같다)다. BFF 의 동시 재발급 · 응답 유실 재시도를 받아 준다.
  유예 안에서는 회전한 토큰을 훔친 쪽도 형제 토큰을 받는다 — 유예를 길게 두지 않고, 형제 수도 토큰당 `auth.token.refresh-reuse-grace-max-siblings`
  (기본 3, 0 이상 10 이하)로 묶는다. 넘으면 재사용 감지와 같이 family 를 폐기한다.
- 형제 발급(info) · 재사용 감지(warn) 로그는 memberId · familyId · 지문 앞 8자만 남긴다. 토큰 원문 · 지문 전체를 남기지 않는다.
  family 만료(info) · family 손상(warn) 로그는 memberId · familyId 만 남긴다 — family 의 일이라 토큰을 가리킬 필요가 없다.
- **family 절대 수명은 최초 로그인 기준 30일이다 (#67).** `auth.token.refresh-family-max-lifetime`(기본 `30d`) — refresh TTL 14일의 약 두 배로,
  자주 쓰는 사용자도 한 달에 한 번은 다시 로그인한다. 회전마다 TTL 이 다시 걸려도(슬라이딩) 이 시각을 넘겨 이어지지 않고, 가까워지면 TTL 을 남은 시간으로 줄인다.
  넘기면 재발급이 401 `AUTH_011` 이고 BFF 는 다른 4xx 와 같이 쿠키를 지우고 로그인 화면으로 보낸다(FE 변경 없음).
  - 0 이하 · **90일 초과**(`AuthTokenProperties.MAX_REFRESH_FAMILY_MAX_LIFETIME`, #143)이거나 `security.jwt.issuance.refresh-token-ttl` 보다 짧으면 기동하지 않는다.
    짧으면 로그인 직후부터 TTL 이 줄어 refresh TTL 설정이 뜻을 잃는다. 두 설정을 함께 보는 검사는 회전 정책 빈(`AuthTokenBeansConfig#refreshTokenRotationPolicy`)을 만들 때 한다.
  - 90일 상한 — 이 값이 탈취한 refresh 토큰을 회전으로 이어 쓸 수 있는 가장 긴 시간이라 재로그인 주기를 한 분기보다 늘리지 않는다. refresh TTL 은 이 값 이하여야 하므로
    함께 묶인다. 회전마다 밀리초로 바꿔 Lua 에 넘기는 값이라 터무니없이 큰 값(`Duration.toMillis()` 오버플로)이 재발급마다 500 이 되지 않고 기동에서 드러나게 하는 목적도 있다.
  - 응답 코드는 새로 만들지 않고 `AUTH_011`("로그인이 만료되었습니다") 을 쓴다 — 사용자에게는 만료와 같은 일이고, `AUTH_012`(재사용 · 탈취 신호, warn)와는
    로그 수준(info, memberId · familyId 만)으로 나눈다.
  - family 값 손상도 응답은 `AUTH_011` 이지만 결과는 따로 낸다(`RefreshTokenRotation.FAMILY_CORRUPTED`, #143) — 정상 흐름에는 없고 저장소를 직접 고쳤거나
    시계가 크게 앞선 인스턴스가 로그인을 받은 신호라 **warn**(memberId · familyId 만)으로 드러낸다. 그냥 `INVALID` 로 답하면 로그가 남지 않는다.
  - family 손상과 이미 회전한 토큰의 재사용이 겹치면 **손상만 남는다**(손상 판정이 먼저다). 어느 쪽이든 family 를 지우므로 보호 효과는 같고,
    family 값은 서버 `Clock` 으로만 쓰여 공격자가 손상을 일으켜 재사용을 숨길 수는 없다.
- 판정 시각은 애플리케이션 `Clock` 이다(Redis `TIME` 이 아니다). **인스턴스 간 시계는 NTP 로 맞춘다는 전제다** — 어긋나 지금이 `rotatedAt` · 로그인 시각보다 이르면
  경과를 0 으로 본다. 단 **허용 시계 오차 60초**(`RefreshTokenRotationPolicy.CLOCK_SKEW`, Lua `now + 60000` — `RefreshTokenRedisAdapterArgumentsTest` 가 묶는다, #143)를
  넘게 미래면 손상으로 보고 거절한다(로그인 시각은 `FAMILY_CORRUPTED`, `rotatedAt` 은 재사용 감지).
  - 60초는 access 토큰 만료 판정의 기본 시계 오차(`security.jwt.clock-skew`)와 같은 폭이다 — 같은 인스턴스들의 시계를 같은 크기로 본다.
    상한을 늘려 주는 폭이 많아야 60초라 절대 수명(일 단위)에 비해 무시할 만하다.
  - 받아 주면 시계가 앞선 인스턴스가 쓴 로그인 시각이나 `^%d+$` 를 통과하는 먼 미래 값(309자리 이상이면 무한대)이 상한을 사실상 없앤다.
    반대로 시계가 60초 넘게 앞선 인스턴스가 받은 로그인은 (앞선 폭 − 60초) 안에 정상 인스턴스에서 재발급하면 끝난다(재로그인). 재발급은 보통 access 수명
    (기본 30분)이 지나야 하므로 시계가 30분 넘게 어긋나야 사용자에게 보인다 — 상한을 지키고 시계 고장을 warn 으로 드러내는 쪽을 택했다.
  - **`rotatedAt` 은 60초만 넘어도 드러난다.** 회전을 기록한 인스턴스의 시계가 다른 인스턴스보다 60초 넘게 앞서면, 같은 refresh 로 온 동시 재발급
    (BFF 가 병렬 401 마다 재발급을 부른다)이 다른 인스턴스에서 `AUTH_012`(재사용 감지 · family 폐기 · "reuse detected" warn)가 된다 — 정상 사용자가 로그아웃되고
    시계 고장이 탈취 경보와 같은 문구로 보인다. 반대 방향(기록한 쪽이 뒤처짐)은 #143 이전과 같이 유예(30초) 안에서만 형제로 받는다.
    앞선 인스턴스가 유예를 무한히 늘리던 구멍을 60초로 막는 대가이며, NTP 동기화가 깨지면 `AUTH_012` warn 이 늘어나는 것으로 먼저 보인다.
- 스크립트는 standalone 전제다. **Redis Cluster 로 바꾸면** 한 스크립트의 네 키(옛 토큰 · family · 새 토큰 · 회원 전체 폐기 시각)가 같은 슬롯에 있어야 해(CROSSSLOT)
  키에 같은 hash tag(예: `{memberId}`)를 넣어야 한다.
- 저장소(Redis) 장애 · 타임아웃은 503 `AUTH_013` 이다. BFF 는 재발급 401(4xx)이면 쿠키를 지우고, 503 이면 쿠키를 둔다.
- Redis 헬스는 끈다(`management.health.redis.enabled: false`) — 인스턴스가 모두 같이 쓰는 의존이라 DOWN 이면 모든 인스턴스가 함께 빠지고
  Redis 와 무관한 회원가입 · 내 정보까지 끊긴다. 재시작으로 낫는 장애도 아니다. 장애는 503 `AUTH_013` 응답과 어댑터의 warn 로그(예외 타입만, 1분에 한 번 — §8)로 드러난다.

#### 로그아웃 (`POST /api/v1/auth/logout`, `isAuthenticated()`)

1. 본문의 refresh 토큰이 모양이 맞고 · 저장소에 있고 · **이 회원의 것**이면 그 family 를 DEL 한다. 본문 없음 · 토큰 없음 · 모양 오류 · 모르는 토큰 · 남의 토큰은
   건드리지 않고 넘어간다(200 멱등) — 남의 refresh 를 손에 넣은 사람이 자기 로그아웃으로 남의 세션을 끊지 못하게.
2. access 토큰의 jti 를 차단 목록에 SET(값 `"1"`, TTL `RevokedAccessTokenKeys.ttl(clockSkew)` — 같은 명령) (§7-1). 쓰기는 `AccessTokenRevocationPort` 뒤
   `AccessTokenRevocationRedisAdapter` 가 하고 키 · TTL 도 어댑터가 정한다.

- **순서는 family 폐기 → 차단 등록이다. 사용자 확정 결정 7 은 차단 → family 순서였다.** 이 PR 은 둘째 단계가 실패했을 때 남는 것을
  14일짜리 refresh 대신 ≤61분짜리 access 로 줄이려고 순서를 바꿨고, PR 에서 사용자 확인을 받는다.
  확인을 받지 못해 되돌리면 `AuthTokenProcessor#logout` 안의 두 줄(`revokeOwnFamily` · `accessTokenRevocationPort.revoke`)의 순서만 바꾸면 된다.
- 어느 쪽이든 Redis 장애면 503 `AUTH_013` 이고, 다시 부르면 같은 결과가 된다.
- **FE 후속 메모** — BFF 는 로그아웃이 401 이면(access 만료) 재발급한 뒤 한 번 재시도한다. 그러지 않으면 access 가 만료된 뒤 로그아웃할 때
  refresh family 가 지워지지 않고 남는다.
- auth-service 도 차단 목록을 보지 않는다 — 서비스는 서명 · 만료만 본다(#4 결정 3, §7-1).

## 3. 인증 주체

검증을 통과한 토큰은 `MemberPrincipal(long memberId, MemberRole role, String tokenId, Instant issuedAt)` 이 된다.
역할 권한은 `ROLE_CUSTOMER` · 기존 `ROLE_ADMIN` 등 `ROLE_<role>` 한 개다. `hasRole('ADMIN')` 식은 런타임에 여전히 동작하지만,
어드민 핸들러에는 쓰지 않는다 — 정적 규칙 · 인가 스모크가 #588 부터 거부한다(§3-1).

### 3-1. 운영자 권한 모델 준비 (#236 PR-A)

`role` claim은 계속 단일 값이다. `ADMIN`은 기존 계정·발급 토큰을 위한 호환 역할로, 기능 권한은 `OWNER`와 같다.
인증 변환기는 토큰의 역할 권한(`ROLE_<role>`) 하나와 아래 기능 권한(`ADMIN_<기능>_<READ|MANAGE>`)을 함께 만든다.
`ADMIN` 토큰에는 `ROLE_OWNER`를, `OWNER`·`MANAGER`·`STAFF` 토큰에는 `ROLE_ADMIN`을 추가하지 않는다.
모르는 역할은 권한을 추측하지 않고 401 `SECURITY_003`으로 거절한다. 개인별 추가 권한은 이 단계에서 두지 않는다.

| 역할 | 기능 권한 |
|------|-----------|
| `ADMIN`(기존) · `OWNER` | 모든 기능의 조회·관리 |
| `MANAGER` | 상품·재고 조회, 주문·출고·CS 조회·관리, 리포트 조회. 상품·재고 쓰기와 정산·원가·직원·보안·설정 제외 |
| `STAFF` | 상품·주문·출고·CS 조회만. 쓰기와 재고·리포트·정산·원가·직원·보안·설정 제외 |
| `CUSTOMER` | 운영자 기능 권한 없음 |

기능 이름은 `CATALOG`, `INVENTORY`, `ORDER`, `FULFILLMENT`, `CS`, `REPORT`, `SETTLEMENT`, `COST`, `STAFF`, `SECURITY`, `SETTINGS`이고,
각각 `READ`와 `MANAGE` 권한을 따로 둔다. 예를 들어 `ADMIN_ORDER_READ`는 조회, `ADMIN_ORDER_MANAGE`는 상태 변경이다.
`MANAGE`가 `READ`를 자동으로 뜻하지 않으므로 역할표에 둘 다 명시한다.

PR-A는 권한 이름과 역할표를 도입하고 `auth.member.role`의 check 제약을 새 enum 값까지 확장한다. 기존 `ADMIN` 계정·JWT 발급과
저장된 DB 역할 값은 그대로다. 새 역할 행은 아직 만들지 않는다. check 제약은 `coding-conventions.md` §9-8에 따라 배포 전에 dev·운영에 적용한다.
기존 `ADMIN` 행을 `OWNER`로 옮길 때는 컷오프·구 토큰 수명까지의 호환을 별도로 검증한다.

**URL 층은 운영자 역할 전체다.** `MemberRole`에 운영자 역할 `OPERATOR_ROLES`(`ADMIN`·`OWNER`·`MANAGER`·`STAFF`)와 소유자 역할
`OWNER_ROLES`(`ADMIN`·`OWNER`), `isOperator()`·`isOwner()`·`operatorRoleNames()`를 둔다. 게이트웨이(`GatewaySecurityConfig`)와 서비스 체인
(`ResourceServerSecurityConfigurer`)의 `/api/v1/admin/**` 규칙은 둘 다 `hasAnyRole(MemberRole.operatorRoleNames())`로 이 상수를 참조한다 —
역할 목록을 문자열로 따로 적지 않는다. URL 층은 고객·익명을 끊는 1차 방어이고, 기능 단위 판정은 컨트롤러 메서드의 `@PreAuthorize`가 한다.
게이트웨이의 관리자 컷오프(로그아웃·비활성화, #193)도 `role.isOperator()`인 토큰 전체에 적용한다 — `ADMIN`만 보면 새 역할 토큰이 컷오프를 우회한다.
시스템 알림 수신자(#477 `AdminNotificationRecipientQueryAdapter`)·"마지막 관리자" 가드(`AdminAccountProcessor#deactivate`)는 `OWNER_ROLES`만 센다
(#236 PR-A2). 시스템 경보(DLT · 결제 아웃박스 등)는 매니저·스태프에게 넓히지 않고, 대표 관리자(`ADMIN`·`OWNER`)가 한 명 남으면 그 사람은 끌 수 없다 — 매니저·스태프만 남으면
운영자 계정을 관리할 사람이 없다. 매니저·스태프는 대표 관리자 수와 무관하게 끌 수 있다. 비활성화는 활성 운영자 전체를 한 번에 잠가 읽어 동시 요청도 줄을 세운다.
판정은 도메인(`Member.isLastActiveOwner` · `Member#canBeManagedBy` · `Member.canAssignRole`)에 있고, 대표 관리자 계정의 역할 · 상태는 활성 대표 관리자만 바꾼다
(403 `AUTH_046`, 메서드 보안 뒤의 이중 방어). 마지막 활성 대표 관리자를 매니저 · 스태프로 내리는 것도 같은 잠금 안에서 막는다(409 `AUTH_048`, PR-B1 — 판정 순서는 아래).
알림 수신자 · 잠금 조회는 `role in (...)` 다값 조건이라 `(role, deactivated_at, id)` 인덱스로 정렬까지 끝나지 않고 아이디 정렬(Sort)이 붙는다 — 대표 관리자 · 운영자 수가 작아 비용은 무시할 만하다.
업무 할 일 알림(#224 운영 비서 탐지 요약)은 시스템 경보와 별개인 internal GET(`/internal/v1/operator-notification-recipients`)으로
그 조회 권한(`AdminPermission.grantedTo`)을 가진 활성 운영자 전체(매니저·스태프 포함)에게 보낸다. `authority`는 업무 조회 허용 목록
(`FULFILLMENT_READ` · `ORDER_READ` · `CS_READ` · `INVENTORY_READ` · `CATALOG_READ` · `REPORT_READ`)만 받고 그 밖의 권한(정산 · 원가 · 보안 · 설정 · 직원 · `*_MANAGE`)은
400 `AUTH_198`이며 DB 를 읽지 않는다 — 대표 전용 범위가 이 GET 으로 넓어지지 않게 한다. 시스템 경보 · 대표 전용 알림은 대표 전용 GET(`admin-notification-recipients`)만 쓴다.

**auth-service 계정 경로 (#236 PR-A2).** 관리자 로그인(`MemberLoginProcessor#authenticateAdmin`)과 관리자 access 발급(`AuthTokenProcessor#issueAdminAccessToken`)은
운영자 역할 전체(`Member#isActiveOperator`)를 받는다. 비밀번호 변경·비활성화·OTP 대상 판정도 운영자 전체다. 고객 로그인 발급(`issueForLogin`)은 고객만 받는다 —
운영자 계정에 refresh family 를 붙이지 않는 규칙을 호출 실수로도 깨지 않게 `IllegalArgumentException` 으로 막는다(§11-1).
**새 역할 발급 플래그 (PR-B1 · PR-2).** `auth.operator-roles.issuance-enabled`(`OperatorRoleProperties`, 기본 `true` — 어드민 화면 전환 #237 완료,
환경변수 `AUTH_OPERATOR_ROLES_ISSUANCE_ENABLED`)가 켜져 있으면 역할을 지정한 추가(`Member.operator()`, `role` = `OWNER`·`MANAGER`·`STAFF`)와
역할 변경(`PATCH /admins/{memberId}/role`)을 받고, **초기 시드 · 역할 없는 운영자 추가도 대표(`OWNER`)로 만든다.** 끄면(되돌리기) 역할 지정 · 변경은 409 `AUTH_049`,
시드 · 역할 없는 추가는 이행 전과 같은 `ADMIN`(`Member.admin()`)이다. 목록 · 상태 변경은 플래그와 무관하다. 시드의 "이미 있는 관리자" 판정은 운영자 전체(`isOperator`)다.
**기존 `ADMIN` 계정은 `OWNER` 와 같은 권한으로 계속 인정한다**(`MemberRole.OWNER_ROLES`) — 기존 행의 `OWNER` 이행은 운영 데이터 작업이라 사용자 승인 뒤 적용하고
(문장은 #236 PR-2 본문), 이행 뒤에도 기존 access 토큰은 만료(최대 1시간)까지 `role=ADMIN` 으로 통과한다. `ADMIN` 삭제 · 플래그 제거는 이행 확인 뒤 별도 이슈다.

**운영자 계정 관리 규칙 (PR-B1).** 줄 수 있는 역할은 `OWNER`·`MANAGER`·`STAFF` 이고(`ADMIN` 은 이행용이라 새로 주지 않는다, 400 `AUTH_159`),
대표 관리자 역할은 활성 대표 관리자만 주며 대표 관리자가 아닌 행위자는 자기보다 높은 역할을 주지 못한다(스태프 < 매니저 < 대표 관리자, 403 `AUTH_046`).
역할 · 상태 변경의 대상이 행위자 본인이면 400 `AUTH_047` 이다 — 스스로 강등 · 정지해 대표 관리자가 사라지는 실수를 막는다(본문 없는 이전 `PATCH /admins/{memberId}` 는
#193 동작 그대로 본인도 끈다). 역할 변경 · 정지는 저장 → 컷오프(§11-3) → 감사 순서이고, 같은 역할 · 같은 상태여도 200 이며 컷오프를 다시 쓴다 —
컷오프 쓰기가 실패한 503 `AUTH_013` 을 같은 요청 재시도로 복구한다. 재활성화는 컷오프를 쓰지 않고, 끄기 전 비밀번호 · OTP 자격을 그대로 되살린다(의도 —
OTP 를 잃었으면 동료 OTP 복구 #238 PR-C 를 쓴다).
**운영 주의: 끈 이유가 계정 유출(비밀번호 · OTP 기기 분실 · 퇴사자 공유 의심)이면 재활성화하지 말고 새 계정을 만든다** — 재활성화하면 옛 비밀번호 · OTP 가 그대로 살아난다.

**판정 순서 (PR-B1).** 역할 변경: 발급 플래그(409 `AUTH_049`) → 본인(400 `AUTH_047`) → 대상 없음 · 고객 · 꺼짐(404 `AUTH_033`) → 관리 권한 · 줄 수 있는 역할
(403 `AUTH_046`) → 마지막 대표 관리자 강등(409 `AUTH_048`). 사용 여부 변경: 본인(047) → 대상 없음 · 고객(033) → 관리 권한(046) → 마지막 대표 관리자 정지(409 `AUTH_031`).
관리 권한(403)을 마지막 대표 관리자 판정(409)보다 먼저 본다 — 대표 관리자가 아닌 행위자에게 대상이 "마지막 대표 관리자"인지 새지 않게. 그 결과 지금 규칙에서
048 · 031 은 정상 경로로 닿지 않는 방어다(대표 관리자 대상은 다른 활성 대표 관리자만 바꾸므로 대표 관리자가 둘 이상이다). 본문 없는 이전 PATCH 는 #193 순서
(046 → 031, 본인 허용) 그대로다. 대표 두 명이 서로를 동시에 강등 · 정지해도 활성 운영자 전체 잠금이 줄을 세워 뒤 요청은 403 이다(`AdminAccountConcurrencyTest`, PostgreSQL).
**운영자 추가도 행위자를 DB 로 다시 판정한다** — 행위자 행을 잠가 읽고, 역할 없는 추가(플래그에 따라 OWNER 또는 ADMIN)는 활성 대표 관리자만, 역할을 준 추가는 그 역할을 줄 수 있는
행위자만 받는다(403 `AUTH_046`). 강등 · 정지 뒤 컷오프가 실패해 옛 대표 관리자 토큰이 살아 있어도 운영자를 만들지 못한다. 도메인도 `Member.operator()` ·
`changeRole` 에 `ADMIN` · `CUSTOMER` 를 받지 않는다(`Member.ASSIGNABLE_ROLES`) — `ADMIN` 은 `Member.admin()`(플래그를 끈 상태의 시드 · 역할 없는 추가)으로만 만든다.

**ADMIN → OWNER 이행 경로.** 본인 역할은 바꿀 수 없으므로(`AUTH_047`) 대표 관리자가 기존 `ADMIN` 한 명뿐인 가게는, 플래그를 켠 뒤 그 `ADMIN` 이 먼저
`OWNER` 계정을 하나 만들고(`POST /admins {role: OWNER}`), 그 `OWNER` 가 기존 `ADMIN` 을 `OWNER` 로 바꾼다. 일괄 이행 · 플래그 제거는 #237 뒤 후속이다.

auth-service 어드민 엔드포인트 → 권한:

| 엔드포인트 | 식 (`AdminAuthority`) | ADMIN · OWNER | MANAGER | STAFF |
|------------|----------------------|---------------|---------|-------|
| `GET /api/v1/admin/members` | `CS_READ` | 200 | 200 | 200 |
| `GET /api/v1/admin/audit-logs` | `SECURITY_READ` | 200 | 403 | 403 |
| `GET /api/v1/admin/admins` (운영자 목록, PR-B1) | `STAFF_READ` | 200 | 403 | 403 |
| `POST /api/v1/admin/admins` · `PATCH /api/v1/admin/admins/{memberId}/role` · `PATCH /api/v1/admin/admins/{memberId}/status` | `STAFF_MANAGE` | 200 | 403 | 403 |
| `PATCH /api/v1/admin/admins/{memberId}` (본문 없는 비활성화, deprecated — #237 뒤 제거) | `STAFF_MANAGE` | 200 | 403 | 403 |
| `POST /api/v1/admin/admins/{memberId}/otp/recovery` (동료 OTP 복구) | `SECURITY_MANAGE` | 200 | 403 | 403 |
| `PATCH /api/v1/admin/me/password` · `/api/v1/admin/me/otp` 5개 | `OPERATOR` | 200 | 200 | 200 |

403 은 `SECURITY_005` 이고 컨트롤러 슬라이스 테스트(`*AdminControllerTest`)가 역할별로 고정한다.
회원 목록은 `CS_READ` 라 매니저·스태프도 열지만 **운영자 명단은 직원 조회 권한(`ADMIN_STAFF_READ`)이 있어야 본다** — 컨트롤러는 그 권한 여부만 넘기고
(`AdminPermission.grantedTo(role)`), `MemberAdminProcessor` 가 권한이 없으면 고객 행만 조회한다. 운영자 역할(`role=ADMIN` 등)로 거르면 질의 없이 빈 페이지다 —
오류로 답하지 않아 운영자 계정이 있는지도 드러나지 않는다.

product-service 어드민 엔드포인트 → 권한 (#586). 조회(GET)는 `*_READ`, 변경은 `*_MANAGE` 다:

| 기능 묶음 | 식 (`AdminAuthority`) | ADMIN · OWNER | MANAGER | STAFF |
|-----------|----------------------|---------------|---------|-------|
| 상품 · 카테고리 · 사이즈표 · AI 초안(사이즈표 초안 이미지 후보 포함) · 전시 · 룩 조회 | `CATALOG_READ` | 200 | 200 | 200 |
| 위의 쓰기 · SKU 구조(`/skus` · `/option-retirements`) · 이미지 업로드 발급 · 확정 · 전시 미리보기 · 사이즈표 초안 이미지 확인(`GET …/image-sources/{sourceId}/inspection` — 승인 흐름이고 요청마다 최대 5MiB 를 읽어 GET 이지만 관리 권한, #217) | `CATALOG_MANAGE` | 200 | 403 | 403 |
| 전시 멀티파트 업로드의 세션 생성·조회·part 조회·발급·완료·취소 | `CATALOG_MANAGE` | 200 / 201 | 403 | 403 |
| 재고 · 조정 이력 · 품절 임박 기준 · 품절 임박 조회 · 재주문 설정 조회 · 재주문 추천 목록 | `INVENTORY_READ` | 200 | 200 | 403 |
| 재고 조정(PATCH) · 품절 임박 기준 설정 · 해제 · 재주문 설정 저장 · 삭제 | `INVENTORY_MANAGE` | 200 | 403 | 403 |
| SKU 원가 현재 · 이력 조회 | `COST_READ` | 200 | 403 | 403 |
| SKU 원가 추가 | `COST_MANAGE` | 200 | 403 | 403 |

- SKU 교체 · 추가 · 옵션 은퇴는 상품 구조(옵션 · SKU 조합)를 바꾸고 편집용 상품 상세를 돌려주므로 `CATALOG_MANAGE` 다. 기존 SKU 의 재고 수량 변경은 `/stocks` 의 `INVENTORY_MANAGE` 다.
  단 상품 등록 · SKU 추가의 초기 재고(`initialStock`, 신규 SKU 한정)는 `CATALOG_MANAGE` 로 받는다. 지금은 두 권한이 같은 역할(ADMIN · OWNER)에만 있어 차이가 없다 —
  `CATALOG_MANAGE` 만 가진 역할을 만들 때 이 경로를 다시 본다.
- 전시 미리보기(`POST /displays/preview`)는 저장하지 않지만 편집 흐름의 일부라 `CATALOG_MANAGE` 다.
- 전시 대용량 업로드(`/displays/multipart-uploads`, #1820)는 세션·기존 조각 조회를 포함해 모든 작업에 `CATALOG_MANAGE`를 요구한다. JWT의 `memberId`가 소유자와 일치해야 하며 타인 세션은 404다. 서명 주소·저장소 키는 감사 로그에 저장하지 않고, 완료된 객체는 비공개 격리에 둔다. [멀티파트 보안·설정](display-media-upload-guide.md#대용량-멀티파트-업로드-1820)
- 상품 추가 통화 가격(`/products/{productId}/currency-prices`, #20 B2)은 조회 GET 이 `CATALOG_READ`, 편집 PATCH 가 `CATALOG_MANAGE` 다.
  기능 플래그(`additional-currency-pricing.admin-edit-enabled`, 기본 꺼짐)는 인가 뒤에 본다 — 꺼져 있어도 익명 401 · 권한 부족 403 은 그대로고,
  권한이 있을 때만 409 `PRODUCT_PRICE_001` 이다(`ProductServiceSecuritySmokeTest`).
- 상품 초안 조회는 작성자와 무관하게 `CATALOG_READ` 전원이 본다(상품 사실 · 공개 미디어 URL). 상품 상세 · 초안의 등록자 memberId, 재고 조정 이력의 운영자 memberId · 메모도
  각 조회 권한자에게 보인다 — 조정 메모에 고객 개인정보를 적지 않는다.
- 본문 · 경로 값 형식 오류는 MVC 메서드 검증이 `@PreAuthorize` 보다 먼저 돌아 기능 권한이 없어도 400 이다(URL 층이 운영자 역할을 먼저 요구하므로 고객 · 익명은 닿지 않는다).
  유효한 요청이면 기능 권한이 없을 때 403 `SECURITY_005` 다.
- 핸들러 전체 표는 `ProductAdminAuthorizationMappingTest` 가 실제 MVC 매핑과 양방향으로 대조한다. 표에 없는 새 어드민 핸들러가 생기면 실패한다.
  역할 → 권한 펼침은 `AdminPermission` 테스트가, 대표 핸들러(상품 · 카테고리 · 재고 · 품절 임박 · 원가 · 전시 · 룩 · 이미지 업로드)의 역할별 200 · 403 은 `*AdminControllerTest` 슬라이스가 고정한다.
- 이미지 업로드는 presigned PUT 이다. 서비스는 `{contentType, contentLength}` JSON 만 받고 파일 본문을 받지 않는다(product-service 에 `MultipartFile` 핸들러가 없다).
  multipart 요청이 오더라도 Boot 기본 한도(10MB) 안에서만 인가 전에 파싱된다.

order-service · payment-service 어드민 엔드포인트 → 권한 (#587):

| 엔드포인트 | 식 (`AdminAuthority`) | ADMIN · OWNER | MANAGER | STAFF |
|------------|----------------------|---------------|---------|-------|
| `GET /api/v1/admin/orders` · `GET /api/v1/admin/orders/{orderId}` | `ORDER_READ` | 200 | 200 | 200 |
| `PATCH /api/v1/admin/orders/{orderId}/status` · `POST /api/v1/admin/orders/status-changes` | `ORDER_MANAGE` | 200 | 200 | 403 |
| `GET /api/v1/admin/claims` · `GET /api/v1/admin/claims/{claimId}` | `ORDER_READ` | 200 | 200 | 200 |
| `POST /api/v1/admin/claims/{claimId}/retries` (#17 A2b) | `ORDER_MANAGE` | 200 | 200 | 403 |
| `POST /api/v1/admin/claims/{claimId}/return-approval` · `POST /api/v1/admin/claims/{claimId}/return-rejection` (#17 B2c-2) | `ORDER_MANAGE` | 200 | 200 | 403 |
| `POST /api/v1/admin/claims/{claimId}/refund-confirmation` · `POST /api/v1/admin/claims/{claimId}/completion` (#17 A3) | `SETTLEMENT_MANAGE` | 200 | 403 | 403 |
| `POST /api/v1/admin/claims/{claimId}/cancellation-rejection` (#17 A4) | `SETTLEMENT_MANAGE` | 200 | 403 | 403 |
| `POST /api/v1/admin/claims/{claimId}/no-refund-confirmation` (#795, '환불 없음' 수동 확정) | `SETTLEMENT_MANAGE` | 200 | 403 | 403 |
| `GET /api/v1/admin/claims/{claimId}/order-settlement` (#695 PR-3, 주문 정리 미리보기) | `SETTLEMENT_READ` | 200 | 403 | 403 |
| `POST /api/v1/admin/claims/{claimId}/order-settlement` (#695 PR-3, 주문 정리) | `SETTLEMENT_MANAGE` | 200 | 403 | 403 |
| `GET /api/v1/admin/claims/manual-refund-reconciliations` (#910 B) | `SETTLEMENT_READ` | 200 | 403 | 403 |
| `GET /api/v1/admin/payments` | `SETTLEMENT_READ` | 200 | 403 | 403 |
| `GET /api/v1/admin/settlements` (#219 PR3a) | `SETTLEMENT_READ` | 200 | 403 | 403 |
| `GET /api/v1/admin/settlements/mismatches` (#219 PR3a) | `SETTLEMENT_READ` | 200 | 403 | 403 |
| `POST /api/v1/admin/settlements/mismatches/{mismatchId}/resolve` (#219 PR3b) | `SETTLEMENT_MANAGE` | 200 | 403 | 403 |
| `POST /api/v1/admin/settlement-reconcile-jobs` (#219 PR3c, operations) | `SETTLEMENT_MANAGE` | 202 | 403 | 403 |

- 클레임(반품 접수) 조회는 주문 업무라 `ORDER_READ` 다. 결제 목록은 금액 · 결제 수단 · PG 회신을 보는 정산 업무라 `SETTLEMENT_READ` 다.
  정산 매출일 요약 · 불일치 목록(#219 PR3a)도 PG 거래 금액 · 수수료 · 어긋난 결제를 보는 같은 정산 업무라 `SETTLEMENT_READ` 이고, 응답에 주문번호 · 고객 정보가 없고 결제키는 앞 8자만 보인다.
  **불일치 직접 해소(#219 PR3b)는 `SETTLEMENT_MANAGE`(ADMIN · OWNER — 대표만)** 다 — PG 를 부르지 않고 운영자 판단으로 정산 기록을 닫는 변경이라 조회 권한(`SETTLEMENT_READ`)에 얹지 않는다.
  MANAGER · STAFF 는 403 이다. 사유(자유 입력)는 저장 · 응답에만 있고 로그 · 감사 줄에는 넣지 않는다. 감사는 `SETTLEMENT_MISMATCH_RESOLVE`(§11-4)다.
  **정산 재대사 등록(#219 PR3c, operations)도 `SETTLEMENT_MANAGE`(대표만)** 다 — PG 정산 수집 · 대사를 최대 90일치 한꺼번에 일으키는 변경(PG 호출 · 불일치 기록 · 알림)이라 조회 권한에 얹지 않는다.
  등록된 작업의 진행 · 결과는 작업 API 가 작업 종류의 조회 권한(`SETTLEMENT_READ`)으로 거른다. 감사는 `SETTLEMENT_RECONCILE_REQUEST`(§11-4)다.
- `ORDER_MANAGE` 의 수동 상태 변경은 `AdminStatusChangePolicy` 의 세 전이(결제 완료 → 제작 중 · 상품 준비중, 제작 중 → 상품 준비중, 배송 중 → 배송 완료)뿐이다.
  취소 · 환불 · 반품 전이는 들어 있지 않다. MANAGER 의 배송 완료 확정은 구매 확정 대기 시작을 앞당긴다 — 감사 기록(`@AdminAudited`)으로 남는다.
  클레임 조회와 처리 권한은 갈라진다. **결제 후 취소 다시 시도(#17 A2b)는 `ORDER_MANAGE`** 다(사용자 결정 2026-11-06) — 새 금액 · 새 결정을 만들지 않고
  저장된 클레임 아이디 · 결제 · 금액으로 자동 처리(고객 요청 · 재시도 스케줄러와 같은 경로)를 한 번 더 돌릴 뿐이라 MANAGER 에게 연다. 감사는 `CLAIM_RETRY` 다.
  **수동 환불 확정 · 복원 생략 종결(#17 A3)은 `SETTLEMENT_MANAGE`(ADMIN · OWNER — 대표만)** 다 — 결제사에 환불을 요청하지 않고 운영자 판단으로 돈(환불 완료) · 재고(복원 생략)
  기록을 닫으므로 `ORDER_MANAGE` 에 얹지 않는다. 확정은 운영자가 신고한 환불 경로(`channel`)로 payment 원장에 되돌릴 수 없는 외부 확인 환불을 먼저 쓴다(#693,
  기존 order → payment internal 클라이언트의 경로 하나를 더 부를 뿐 새 서비스 간 권한은 없다 — §9-4 그대로). MANAGER 는 다시 시도는 되지만 확정 · 종결은 403 이다.
  감사는 `CLAIM_REFUND_CONFIRM` · `CLAIM_COMPLETE` 이고 대상은 `claim:{id}` 그대로다 — 경로는 감사가 아니라 order 로그에만 남는다.
  상세의 `refundConfirmable` · `completable` · `cancellationRejectable` 은 보는 사람 권한과 무관한 클레임 판정이라 FE 가 역할로 버튼을 한 번 더 거른다.
  **결제 후 취소 거절(#17 A4)도 `SETTLEMENT_MANAGE`(대표만)** 다(사용자 결정 2026-11-28) — 결제사가 환불을 거절한 취소를 끝내고 주문을 다시 출고로 돌리는
  돈 기록을 닫는 새 결정이고, payment 원장에 되돌릴 수 없는 무환불 봉인(`VOIDED`, `payment-guide.md` §8-1)을 쓴다. 같은 클레임의 다른 출구인 수동 환불 확정도
  대표 전용이라 같은 권한에 둔다. 반품 거절(`ORDER_MANAGE`)과 권한이 달라 경로를 `return-rejection` 과 나눴다. MANAGER 는 403 이다. 감사는 `CLAIM_CANCELLATION_REJECT`
  (성공 · 실패, 사유 원문 · payment 판정 결과 제외)다.
  **'환불 없음' 수동 확정(#795)도 `SETTLEMENT_MANAGE`(대표만)** 다 — 결제사 조회로 무환불을 확인할 수 없는 결제를 대표의 화면 확인만으로 payment 에 되돌릴 수 없게
  봉인하고 취소를 거절한다. 실행자(`actorId`)는 JWT 관리자만 쓰고 본문에 칸이 없다 — payment 근거 행의 행위자가 위조되지 않는다. 메모는 payment 근거 · 클레임 결정
  사유 · 주문 이력에 남아 `ORDER_READ`(스태프 포함)에 보이므로 고객 개인정보 · 계좌번호 · 결제키를 적지 않는다(입력 안내). 메모 원문은 로그 · 감사 · 요청 DTO
  `toString` 에 남기지 않는다. 기능 플래그 `order.claim.manual-no-refund.enabled`(기본 꺼짐)가 꺼져 있으면 503 `ORDER_081` 이고 payment 를 부르지 않는다. 기존
  order → payment internal 클라이언트의 경로 하나를 더 부를 뿐 새 서비스 간 권한은 없다. 감사는 `CLAIM_NO_REFUND_CONFIRM`(성공 · 실패, 메모 · payment 판정 결과 제외)이다.
  **대조 불가 결제의 환불 근거(#879)도 수동 환불 확정과 같은 `SETTLEMENT_MANAGE`(대표만)** 다 — 같은 API 에 선택 칸(환불일 · 이체 확인번호)만 더했고 권한 · 감사
  (`CLAIM_REFUND_CONFIRM`)는 그대로다. 실행자(`actorId`)는 JWT 관리자만 쓰고 본문에 칸이 없다. 환불일 · 이체 확인번호는 payment 근거 행에만 저장하고 order 는 저장하지 않으며,
  어느 응답 · 로그 · 감사에도 싣지 않는다. 사유는 payment 근거 · 클레임 결정 이력(주문 상태가 바뀌면 주문 이력도)에 남고, 두 이력은 어드민 상세 조회로
  `ORDER_READ`(스태프 포함)에 보이므로 고객 개인정보 · 계좌번호를 적지 않는다(입력 안내). 사유 원문은 로그 · 감사 · 요청 DTO `toString` 에 남기지 않는다. 기능 플래그
  `order.claim.unreconciled-refund.enabled`(기본 꺼짐)는 order 가 근거를 싣는 것만 막는다 — payment 내부 API 는 플래그와 무관하게 받고, 그 경계는 order-service 만 부를 수 있는
  서비스 간 인증(§9-4)이다.
  **반품 승인 · 거절(#17 B2c-2)은 `ORDER_MANAGE`** 다 — 검수 결과(귀책 · 재고 되돌림 · 차감액)를 정하는 주문 처리 업무이고, 환불액은 서버가 주문 스냅숏 ·
  결제 기록으로 다시 계산해 화면 금액과 대조하며(다르면 409 `ORDER_046`) 실제 환불은 저장된 결제 · 금액으로 자동 처리 경로가 보낸다. 승인 뒤 막힌 환불의
  수동 확정 · 종결은 여전히 대표만이다. 감사는 `CLAIM_RETURN_APPROVE` · `CLAIM_RETURN_REJECT` 이고 귀책 · 차감액 · 금액 · 사유 원문은 감사 줄에 넣지 않는다
  (승인 칸 · 결정 칸 · 주문 이력에 남는다). 상세의 `returnDecision.approvable` · `rejectable` 도 권한과 무관한 판정이라 FE 가 역할로 버튼을 거른다.
  **차감액은 운영자 재량이며 상한 · 사유를 받지 않는다**(현재 결정) — 0 이상 · 주문 통화만 검증하고(환불액이 0 이하가 되면 409 `ORDER_044`), 누가 얼마를 뺐는지는
  승인 칸(귀책 · 차감액 · 승인자 · 승인 시각)으로 추적한다. 상한이나 사유 입력이 필요해지면 별도 결정으로 더한다.
  **주문 정리(#695 PR-3)는 실행 `SETTLEMENT_MANAGE`(대표만) · 미리보기 `SETTLEMENT_READ`(대표만)** 다 — 실행은 결제사를 부르지 않고 운영자 판단으로 주문 · 클레임 기록을 닫고
  재고를 되돌리는(또는 출고된 주문이면 되돌리지 않고 닫는) 새 결정이라 같은 클레임의 다른 출구(수동 환불 확정 · 복원 생략 종결)와 같은 권한이다. 미리보기는 아무것도 바꾸지
  않지만 결제 총액 · 기록된 환불 합 · 기대 환불 합(돈 대조)을 보이는 정산 조회라 `ORDER_READ` 가 아니라 `SETTLEMENT_READ` 이고, 실행할 수 없는 MANAGER 에게 열 이유도 없다.
  MANAGER · STAFF 는 둘 다 403 이다. 감사는 `CLAIM_ORDER_SETTLEMENT_VIEW`(미리보기) · `CLAIM_ORDER_SETTLE`(실행), 둘 다 성공 · 실패이고 사유 원문 · 정리 방법 · 금액은 넣지 않는다.
  미리보기의 `settleable` 은 보는 사람 권한과 무관한 판정이다.
  클레임 결정 사유(`recovery.lastDecision.reason` · `decisionHistory[].reason`)는 클레임 상세를 보는 `ORDER_READ`(STAFF 포함) 전원에게 보인다.
  수동 환불 확정 · 복원 생략 종결 · 취소 거절 · 주문 정리는 `SETTLEMENT_MANAGE`, 반품 거절은 `ORDER_MANAGE`를 요구한다.
  결정 사유에 고객 개인정보 · 계좌번호를 적지 않는다(재고 조정 메모와 같다). 결정자 아이디는 응답에 싣지 않는다.
- 게이트웨이 URL 층은 의도적으로 운영자 역할 전체만 본다 — MANAGER 토큰도 `/api/v1/admin/payments` 를 하류까지 통과하고(`GatewaySecurityTest`), 정산 403 은
  payment-service 의 메서드 `@PreAuthorize` 가 낸다. 게이트웨이에 기능별 경로 규칙을 두지 않는다.
- 핸들러 전체 표는 `OrderAdminAuthorizationMappingTest` · `PaymentAdminAuthorizationMappingTest` 가, 역할별 200 · 403 은 `OrderAdminControllerTest` ·
  `ClaimAdminControllerTest` · `PaymentAdminControllerTest` 슬라이스가 고정한다.

delivery-service · operations-service · support-service 어드민 엔드포인트 → 권한 (#588):

| 엔드포인트 | 식 (`AdminAuthority`) | ADMIN · OWNER | MANAGER | STAFF |
|------------|----------------------|---------------|---------|-------|
| `GET /api/v1/admin/deliveries` · `GET /api/v1/admin/deliveries/{deliveryId}` | `FULFILLMENT_READ` | 200 | 200 | 200 |
| `POST /api/v1/admin/deliveries`(송장 등록) · `PATCH /api/v1/admin/deliveries/{deliveryId}/status` | `FULFILLMENT_MANAGE` | 200 | 200 | 403 |
| `GET /api/v1/admin/shipping-policies/domestic` · `.../domestic/histories` · `GET .../international` | `FULFILLMENT_READ` | 200 | 200 | 200 |
| `PUT /api/v1/admin/shipping-policies/domestic` · `PUT .../international` | `SETTINGS_MANAGE` | 200 | 403 | 403 |
| `POST /api/v1/admin/campaigns/recipient-previews` | `CS_READ` | 200 | 200 | 200 |
| `GET /api/v1/admin/campaigns` · `GET .../{campaignId}` · `GET .../{campaignId}/deliveries`(발송 이력) (#230) | `CS_READ` | 200 | 200 | 200 |
| `POST /api/v1/admin/campaigns` · `PUT .../{campaignId}` (등록 · 내용 수정, #230) | `CS_MANAGE` | 201 · 200 | 201 · 200 | 403 |
| `POST /api/v1/admin/campaigns/{campaignId}/activation` · `.../suspension` · `.../termination` (#230) | `SETTINGS_MANAGE` | 200 | 403 | 403 |
| `GET /api/v1/admin/jobs` · `GET /api/v1/admin/jobs/{jobId}` · `POST .../{jobId}/result-download` | `REPORT_READ` | 200 | 200 | 403 |
| `POST /api/v1/admin/jobs/cafe24-detail-image-transfers/{transferJobId}/image-views` (저장된 이관 이미지 확인 주소, #678) | `REPORT_READ` + `CATALOG_READ` | 200 | 200 | 403 |
| `GET /api/v1/admin/jobs/cafe24-detail-image-transfers/{transferJobId}` · `GET /api/v1/admin/jobs/cafe24-detail-image-applications/{applyJobId}` (상세 이미지 작업의 상품 · 결과, #678) | `REPORT_READ` + `CATALOG_READ` | 200 | 200 | 403 |
| `POST /api/v1/admin/assistant/questions` (질문 접수, #224) | `REPORT_READ` | 202 | 202 | 403 |
| `GET /api/v1/admin/assistant/questions/{questionId}` (#224) | `REPORT_READ` 및 본인 질문 | 200 | 200 | 403 |
| `POST /api/v1/admin/assistant/sales-inquiries` (매출 문장 문의 접수, #224) | `REPORT_READ` | 202 | 202 | 403 |
| `GET /api/v1/admin/assistant/sales-inquiries/{inquiryId}` (#224) | `REPORT_READ` 및 본인 문의 | 200 | 200 | 403 |
| `GET /api/v1/admin/assistant/findings` (탐지 결과 목록, #224 P3-1) | `OPERATOR` + (`FULFILLMENT_READ` 또는 `ORDER_READ` 또는 `SETTLEMENT_READ`), 종류별 조회 권한으로 다시 거름(Processor) — 결제 결과 미확정 · 결제 실패 급증(`SETTLEMENT_READ`)은 ADMIN · OWNER 만 보인다. 반복 취소 회원(#224 P3-2) · 고액 주문(#224) · 같은 배송지 여러 계정(#224)은 `ORDER_READ` | 200 | 200 | 200 |
| `POST /api/v1/admin/assistant/finding-explanations` (탐지 결과 설명 접수, #224) | `REPORT_READ` + 탐지 결과 목록과 같은 식. 목록에 보이지 않는 종류는 404(MANAGER 는 결제 두 종류) | 202 | 202 | 403 |
| `GET /api/v1/admin/assistant/finding-explanations/{explanationId}` (#224) | 위와 같음 및 본인 설명. 종류별 조회 권한을 다시 본다 | 200 | 200 | 403 |
| `GET /api/v1/admin/analytics/products/top` · `GET /api/v1/admin/analytics/products/{productId}/daily` | `REPORT_READ` + ADMIN·OWNER | 200 | 403 | 403 |
| `GET /api/v1/admin/analytics/summary` · `GET /api/v1/admin/analytics/referrers` · `GET /api/v1/admin/analytics/utm` | `REPORT_READ` + ADMIN·OWNER | 200 | 403 | 403 |
| `POST /api/v1/admin/jobs/{jobId}/cancel` | `REPORT_MANAGE` | 200 | 403 | 403 |
| `GET /api/v1/admin/store/legal-documents` · `.../{type}/{locale}` · `.../revisions` · `GET /api/v1/admin/store/legal-document-templates/{type}` | `SETTINGS_READ` | 200 | 403 | 403 |
| `PUT /api/v1/admin/store/legal-documents/{type}/{locale}/draft` · `POST .../publish` | `SETTINGS_MANAGE` | 200 | 403 | 403 |
| `GET /api/v1/admin/store/profile` | `SETTINGS_READ` | 200 | 403 | 403 |
| `PUT /api/v1/admin/store/profile` | `SETTINGS_MANAGE` | 200 | 403 | 403 |
| `GET /api/v1/admin/store/navigation` · `GET /api/v1/admin/store/navigation/revisions` | `SETTINGS_READ` | 200 | 403 | 403 |
| `PUT /api/v1/admin/store/navigation` | `SETTINGS_MANAGE` | 200 | 403 | 403 |
| `POST /api/v1/admin/store/navigation/publication` | `SETTINGS_MANAGE` | 200 | 403 | 403 |
| `GET /api/v1/admin/store/brand-assets` · `GET .../publications` · `GET .../uploads/{kind}/{assetId}` | `SETTINGS_READ` | 200 | 403 | 403 |
| `PUT /api/v1/admin/store/brand-assets` · `POST .../publication` · `POST .../uploads/{kind}` | `SETTINGS_MANAGE` | 200 | 403 | 403 |
| `/api/v1/admin/notifications/**` 5개 · `/api/v1/admin/onboarding/me/**` 3개 | `OPERATOR` | 200 | 200 | 200 |
| `GET /api/v1/admin/support/knowledge` · `GET .../{documentId}` | `CS_READ` | 200 | 200 | 200 |
| `POST /api/v1/admin/support/knowledge` · `PUT .../{documentId}` · `POST .../{documentId}/revisions` | `CS_MANAGE` | 200 | 200 | 403 |
| `POST .../{documentId}/approve` · `POST .../{documentId}/publish` · `DELETE .../{documentId}`(보관) | `SETTINGS_MANAGE` | 200 | 403 | 403 |
| `GET /api/v1/admin/support/conversations` · `GET .../{conversationId}` (상담 큐 · 상세, #471) | `CS_READ` | 200 | 200 | 200 |
| `POST .../{conversationId}/assign` · `PATCH .../{conversationId}/status` (본인 수락 · 지정 배정 · 재배정 · 해결 · 종료) | `CS_MANAGE` | 200 | 200 | 403 |
| `GET .../{conversationId}/messages` (상담 메시지 읽기, #471 A3) | `CS_READ` | 200 | 200 | 200 |
| `GET /api/v1/admin/support/metrics` (상담 일별 지표, #472) | `CS_READ` | 200 | 200 | 200 |
| `POST .../{conversationId}/messages` (상담원 답장 — 담당 본인만, 그 밖 409) | `CS_MANAGE` | 200 | 200 | 403 |
| `POST .../{conversationId}/messages/{messageId}/feedback` (AI 답변 피드백 등록, #472 — `support.ai-feedback.enabled` 일 때만) | `CS_MANAGE` | 201 · 200 | 201 · 200 | 403 |
| `GET /api/v1/admin/support/message-feedbacks` · `GET /api/v1/admin/support/feedback/summary` (AI 답변 개선 목록 · 사유별 집계, #472 — 같은 플래그. 개선 목록은 피드백된 AI 답변의 저장(마스킹) 본문 포함) | `CS_READ` | 200 | 200 | 200 |
| `GET /api/v1/admin/support/conversations/{conversationId}/ai-answers` (대화의 AI 답변 목록, #472 — 같은 플래그. 대화의 모든 AI 답변 저장(마스킹) 본문과 요청 운영자 본인의 피드백만 포함, 감사 없음) | `CS_READ` | 200 | 200 | 200 |
| `GET /api/v1/admin/support/conversations/{conversationId}/retention-holds` (본문 보존 보류 조회, #470) | `CS_READ` | 200 | 200 | 200 |
| `POST .../{conversationId}/retention-holds` · `POST .../{conversationId}/retention-holds/{holdId}/release` (보류 걸기 · 풀기 — 새로 걸 때만 201) | `CS_MANAGE` | 201 · 200 | 201 · 200 | 403 |

- **배송비 정책 교체는 대표만(`SETTINGS_MANAGE`)** 이다 — 배송비는 고객 결제 금액을 바꾸는 상점 설정이다. 조회는 출고 업무에 필요해 `FULFILLMENT_READ` 로 연다.
- **지식 승인 · 게시 · 보관은 대표만(`SETTINGS_MANAGE`)** 이다 — 게시본이 고객 AI 응답에 그대로 나간다. 매니저가 초안을 쓰고(`CS_MANAGE`) 대표가 승인 · 게시한다.
- **알림 · 온보딩은 `OPERATOR`(본인)** 다. 수신자 · 운영자는 언제나 access 토큰의 memberId 이고 저장소가 그 아이디로 거른다 — 남의 알림 아이디는 404(`NOTIFICATION_001`).
  시스템 경보(DLT · 결제 아웃박스)는 발행 쪽이 대표 관리자(ADMIN · OWNER)에게만 만든다(auth `GET /internal/v1/admin-notification-recipients`). 작업 완료 알림은 요청자에게 간다.
  업무 할 일 알림(#224)은 auth `GET /internal/v1/operator-notification-recipients?authority=` 로 그 조회 권한을 가진 활성 운영자(매니저 · 스태프 포함)에게 만든다 —
  알림 링크는 그 권한으로 열 수 있는 목록 화면이다. 예외로 결제 실패 급증(#224)은 권한이 `SETTLEMENT_READ` 라 대표 전용 GET
  (`admin-notification-recipients?authority=SETTLEMENT_READ`)으로 ADMIN · OWNER 에게만 만든다 — 운영자 GET 의 허용 목록은 넓히지 않는다.
  알림은 받은 시점의 역할로 만들어진다 — 대표가 매니저 · 스태프로 바뀌어도 이미 받은 경보는 본인 수신함에 남는다(읽을 때 현재 역할로 다시 거르지 않는다).
  업무 할 일 알림도 강등 뒤 수신함에 남고 링크는 403 일 수 있어 제목에는 건수만 넣는다.
- **운영 비서 탐지 결과 목록(#224 P3-1)은 `OPERATOR and (FULFILLMENT_READ or ORDER_READ or SETTLEMENT_READ)`** 다 — 탐지 종류마다 조회 권한이 달라(출고 지연 `FULFILLMENT_READ` ·
  미처리 반품 `ORDER_READ`, 그 종류의 알림 수신자 권한과 같다. 결제 결과 미확정 `SETTLEMENT_READ` — 콘솔 `/payments` 와 같은 권한이고, 알림이 없어 auth 수신자 조회에 쓰지 않는다.
  반복 취소 회원 `ORDER_READ`(#224 P3-2) — 콘솔 취소 클레임 목록 권한 · 알림 수신자 권한과 같고 식에 이미 있어 식은 그대로다. `sourceId` 가 회원 아이디라
  `ORDER_READ` 운영자에게만 보이고, 로그 · 알림 제목 · 본문 · 외부 AI 입력에는 싣지 않는다.
  고액 주문 `ORDER_READ`(#224) — 콘솔 주문 상세 권한 · 알림 수신자 권한과 같고 식은 그대로다. 금액은 목록 · 알림 · 로그 어디에도 싣지 않는다.
  같은 배송지 여러 계정 `ORDER_READ`(#224) — 고액 주문과 같은 까닭이고 식은 그대로다. 배송지 · 회원 아이디는 order-service 밖으로 나오지 않는다 — 운영자가 여는 대표 주문 상세에서도 이름 · 연락처 · 상세 주소 · 배송 메모는
  가려진 채 보인다. 묶음 기준에 상세 주소가 들어가 결과가 "상세 주소까지 같다"를 알려 주므로, 본인 계정 하나로 다른 고객의 상세 주소를 맞혀 보지 못하게 회원 수 하한을 3 이상으로 둔다.
  결제 실패 급증 `SETTLEMENT_READ`(#224) — 콘솔 `/payments` 권한이고 식에 이미 있어 식은 그대로다. `sourceId` 는 통화 고정 값이라 결제 · 주문을 가리키지 않는다)
  URL 단계는 종류별 조회 권한 중 하나를 요구하고(괄호 안 `or` 라 정적 식 규칙의 머리 `OPERATOR` 가 필요조건),
  `AssistantFindingQueryProcessor` 가 토큰 역할의 `AdminPermission.grantedTo(role)` 로 보이는 종류를 다시 거른다(작업 목록이 종류별 READ 권한을 거르는 모양과 같다).
  권한 밖 · 모르는 · (OPEN 에서) 꺼진 종류는 숨기고, 거른 뒤 볼 종류가 없으면 403 이 아니라 빈 목록이다. 종류별 조회 권한은 `AssistantFindingTypePolicy` 의 switch 가
  컴파일로 요구하고, 컨트롤러 식이 그 전체를 `or` 로 담는지 `AssistantFindingAdminControllerTest` 가 대조한다.
  **종류의 조회 권한은 그 `linkPath` 화면의 권한을 포함해야 한다** — 출고 지연 → 주문 상세(`/orders/{id}`)는 `ORDER_READ` 도 필요하다(지금 `FULFILLMENT_READ` 를 가진
  역할은 모두 `ORDER_READ` 도 가진다). 포함하지 않는 종류를 더하면 목록에는 보이는데 링크가 403 이 되므로 조회 권한이나 링크를 맞춘다.
- **캠페인 수신 대상 미리보기는 `CS_READ`** — 회원 아이디별 마케팅 동의 여부만 보이고(회원 목록과 같은 노출 수준) 저장 · 발송하지 않는다.
  응답 차이(없는 아이디가 섞이면 503 `CAMPAIGN_001`)로 아이디 존재 여부를 알 수 있고 운영자 아이디도 거르지 않는다 — 동의 여부만 보이고 호출은 감사에 남아 받아들인다.
  발송 · 예약을 바꾸는 API 를 만들 때 권한을 따로 정한다(발송 이력 조회는 아래 캠페인 관리 항목).
- **캠페인 관리(#230)는 등록 · 수정 `CS_MANAGE`, 활성화 · 일시중지 · 종료 `SETTINGS_MANAGE`(대표만)** 다 — 고객에게 나갈 내용을 확정하는 결정이라 지식 승인 · 게시와 같은 선으로 나눴다.
  매니저가 초안을 쓰고 대표가 활성화한다. 조회는 `CS_READ` 이고 응답에 수신자 정보가 없다. 캠페인 상태는 발송을 켜거나 끄지 않는다 — 발송 기능 설정은 서버 환경 변수다.
  발송 이력(`/deliveries`)도 `CS_READ` 이고 운영자별 범위는 없다. 페이지마다 권한 · 캠페인 존재(404) · `campaign_id` 조건을 다시 적용하므로 커서는 접근 근거가 아니다.
  회원 아이디 · 대상 키 · 메시지를 싣지 않아 조회를 감사하지 않는다 — 받는 사람을 알 수 있는 칸을 더하면 감사와 권한을 다시 정한다.
- **백그라운드 작업은 `REPORT_READ` / `REPORT_MANAGE`** 로 진입을 제한한다. 목록·상세·결과 다운로드는 `JobHandler.permission()`에 선언한
  종류별 READ 권한을 추가로 확인한다(#639). 미등록 종류와 권한 없는 종류는 목록에서 숨기고 상세·다운로드는 404다. 아래 종류별 조회 규칙을 따른다.
  취소는 기존 `REPORT_MANAGE` 계약을 유지한다. `REORDER_EXPLANATION`은 목록·총건수·상세·취소·다운로드가 모두 요청자 본인 범위다(#815 P2b).
  운영자 식별자는 access 토큰에서 읽는다. 다른 요청자의 작업과 요청자가 없는 작업은 상세·취소·다운로드에서 404 `JOB_001`이다.
- 법적 문서 · 상점 공개 정보는 공개 사업자 정보와 약관이라 조회도 `SETTINGS_READ`(대표만)다.
- **상단 메뉴(#599)** 도 같은 `SETTINGS_*` 다. 공개 `GET /api/v1/store/navigation?locale=ko|en` 은 `@PreAuthorize("permitAll()")`(익명 · 고객 토큰 모두 200)이며
  **게시본만** 내린다 — 초안 · 숨김 항목과 그 하위 · 편집용 key · 버전 · 작성자는 공개 응답에 없다. 미등록 · 미게시는 404 `STORE_NAV_001` 이다.
- **브랜드 이미지(#598)** 는 `SETTINGS_*` 권한을 사용한다. 공개 설정과 이미지 GET은 익명으로 열며 현재 게시본에 연결된 PNG만 제공한다.
  업로드는 PNG 본문을 크기 제한과 함께 읽고 비공개 스토리지에 저장한다. [스토어 브랜드 이미지 가이드](store-brand-assets-guide.md)
- 이 세 서비스에 `MultipartFile` 핸들러는 없다(`spring.servlet.multipart.*` 설정도 없음 — Boot 기본 한도).
- 핸들러 전체 표는 `DeliveryAdminAuthorizationMappingTest` · `OperationsAdminAuthorizationMappingTest` · `SupportAdminAuthorizationMappingTest` 가,
  역할별 200 · 403 은 각 `*AdminControllerTest`(송장 · 배송비 정책 · 작업 · 결과 다운로드 · 법적 문서 · 상점 정보 · 알림 · 온보딩 · 캠페인 · 지식 · 운영 비서 탐지 결과) 슬라이스가 고정한다.
  캠페인별 발송 이력의 캠페인 간 결과 · 커서 격리와 역할별 접근은 `MarketingCampaignDeliveryHistoryPostgresTest` 가 HTTP 부터 PostgreSQL 까지 본다.

**메서드 식은 `AdminAuthority` 상수로 쓴다.** `com.commercefoundry.security.principal.AdminAuthority`에 기능별 상수 22개
(`ORDER_MANAGE = "hasAuthority('ADMIN_ORDER_MANAGE')"` 등, `AdminPermission`과 1:1)와 운영자 본인 API용 `OPERATOR`
(`"hasAnyRole('ADMIN','OWNER','MANAGER','STAFF')"`)를 둔다. 조회 핸들러는 `*_READ`, 변경 핸들러는 `*_MANAGE`를 쓰고 식 문자열을 직접 적지 않는다.

```java
@PreAuthorize(AdminAuthority.ORDER_MANAGE)
@PatchMapping("/api/v1/admin/orders/{orderId}/status")
```

**어드민 식 가드(R2 · 인가 스모크)는 머리 2종만 받는다** — testFixtures `AuthorizationExpressions.requiresOperatorAuthority`.

| 머리 | 뜻 |
|------|----|
| `hasAuthority('ADMIN_<기능>_READ' \| '..._MANAGE')` | `AdminPermission`에 있는 기능만. `AdminAuthority` 기능 상수 |
| `hasAnyRole('ADMIN','OWNER','MANAGER','STAFF')` | `AdminAuthority.OPERATOR`와 정확히 같은 문자열만 |

머리 뒤에는 `and`·`&&`로 좁히는 조건만 붙일 수 있고, 괄호 밖 `or`·`||`·`?`는 실패다(§5). `hasAnyAuthority(...)`·정의되지 않은 기능
(`hasAuthority('ADMIN_FOO_READ')`)·`hasAuthority('ROLE_ADMIN')`·순서나 공백이 다른 `hasAnyRole(...)`도 실패다.
#236 이전 표기 `hasRole('ADMIN')` 도 #588 부터 실패다 — 런타임에는 ADMIN 만 통과시켜 fail-closed 지만 새 역할에 기능을 열 수 없어 다시 들어오지 않게 막는다.

모든 서비스(auth · product · order · payment · delivery · operations · support)의 어드민 핸들러를 위 표대로 전환했다(#586 · #587 · #588).
서비스 main 코드에 `hasRole('ADMIN')` 선언은 남아 있지 않다 — "컨트롤러를 전환 · 테스트한 뒤에만 새 역할 계정을 발급한다" 는 선행 조건이 서비스 메서드 층에서는 채워졌다.
발급 자체(운영자 추가 · 시드가 새 역할로 만드는 것)는 어드민 화면 전환(#237) 범위다(`api-design-guide.md` 회원 · 관리자 절).
어드민 회원 목록의 `role` 필터는 enum 바인딩이라 새 역할 이름도 수락하지만, 발급 전에는 해당 역할 행이 없어 빈 결과다.

```java
@PreAuthorize("isAuthenticated()")
@GetMapping("/api/v1/orders/{orderId}")
public ResponseEntity<Response<OrderDetailResponse>> getOrder(
    @AuthenticationPrincipal MemberPrincipal member, @PathVariable long orderId
) {
    return ResponseEntity.ok().body(Response.success(orderWebUseCase.getOrder(member.memberId(), orderId)));
}
```

- 컨트롤러는 `member.memberId()` 만 UseCase 로 넘긴다. `MemberPrincipal` 을 application 계층으로 넘기지 않는다.
- 소유자 판정은 JWT 의 memberId 로만 한다. 요청 본문·파라미터의 memberId 를 믿지 않는다 (`api-design-guide.md` §5).
  internal API 는 예외다 — 사용자 JWT 가 오지 않으므로 호출 서비스가 검증한 memberId 를 본문 · 파라미터로 받는다 (§9-4).

## 4. 오류 코드

| 코드 | enum | HTTP | 언제 | `WWW-Authenticate` |
|------|------|------|------|--------------------|
| `SECURITY_001` | `UNAUTHORIZED` | 401 | 토큰 없이 인증 필요 API · 어드민 경로에 왔다 (access 쿠키가 만료로 사라져 Authorization 없이 온 요청도 여기다) | `Bearer` |
| `SECURITY_002` | `TOKEN_EXPIRED` | 401 | 보낸 access 토큰이 만료됐다 | `Bearer error="invalid_token", error_description="The access token expired"` |
| `SECURITY_003` | `TOKEN_INVALID` | 401 | 서명 · 형식 · alg · typ · iss · aud · claim 위반 | `Bearer error="invalid_token"` |
| `SECURITY_004` | `TOKEN_REVOKED` | 401 | 로그아웃된 토큰 (#4) | `Bearer error="invalid_token"` |
| `SECURITY_005` | `FORBIDDEN` | 403 | 로그인했지만 역할이 모자란다 | 없음 |
| `SECURITY_006` | `TOKEN_VERIFICATION_UNAVAILABLE` | 503 | 토큰 검증 저장소 장애 (#4) · 검증 중 시스템 오류(`AuthenticationServiceException`) | 없음 |
| `SECURITY_007` | `SERVICE_UNAUTHORIZED` | 401 | internal API(`/internal/**`)의 서비스 인증 실패 — 토큰 없음 · 서명 · 만료 · `typ` · `aud` 불일치 · 사용자 access 토큰 (§9). 프론트는 보지 않는다 | `Bearer` |

- 본문은 `Response.fail(code, message)` 봉투다 (`api-design-guide.md` §2-1). 서비스와 게이트웨이가 `SecurityErrorEnvelope` 로 같은 바이트를 쓴다.
- `SECURITY_*` 는 access 토큰 판정뿐이다. refresh 토큰 거절(재발급)은 auth 도메인 코드 401 `AUTH_010` · `AUTH_011` · `AUTH_012`, 토큰 저장소 장애는 503 `AUTH_013` 이다 (§2-3).
  로그인 실패는 401 이 아니라 400 `AUTH_001` 이다 — 401 은 토큰 거절에만 쓴다 (#4 결정 5).
- **프론트(BFF)는 재발급 여부를 코드로 가르지 않는다.** 401 이면 refresh 쿠키로 한 번 재발급하고 원 요청을 한 번 재시도한다.
  재발급이 명시적으로 거절되면 로그인, 일시 장애면 쿠키를 둔 채 `BFF_002` 503 이다. 006(503)으로는 로그아웃시키지 않는다
  ([frontend/docs/architecture.md](../../frontend/docs/architecture.md) §2 · §3, `api-design-guide.md` §2-1). 코드는 원인을 알리는 용도다(로그 · 모니터링 · 화면 문구).

#### 백그라운드 작업 종류별 조회 권한 (#639)

- `JobHandler.permission()`은 해당 종류의 조회에 필요한 `AdminPermission` READ 권한을 명시한다. 기본 권한은 없다.
  null·READ 이외의 권한을 선언한 핸들러는 레지스트리 구성 시 기동에 실패한다.
- 작업 목록·상세·결과 다운로드의 `REPORT_READ` 기본 진입 권한은 유지한다. Controller는 인증된 `MemberPrincipal.role()`을
  `AdminPermission.grantedTo(...)`로 펼쳐 UseCase에 전달한다. 요청 파라미터로 역할·권한을 받지 않는다.
- 목록은 등록된 핸들러의 조회 권한과 호출자 권한을 비교해 허용 종류를 구하고, 요청한 종류 조건과 교집합을 만든다.
  DB 쿼리에 이 종류 집합을 적용한 뒤 페이지·전체 건수를 계산한다. 허용 종류가 없으면 빈 페이지다.
- 상세·결과 다운로드는 권한이 없거나 핸들러가 등록되지 않은 과거 종류면 없는 작업과 같은 404 `JOB_001`(`NOT_FOUND_JOB`)이다.
  다운로드는 파일 조회·서명 전에 확인한다. 과거의 미등록 종류는 OWNER에게도 노출하지 않는다.
- 취소는 기존 `REPORT_MANAGE`, 상태 전이·재시도·감사 처리 계약을 유지한다. 엔티티·스키마 변경은 없다.


### 4-1. 판정 규칙 (`SecurityErrorResolver`)

- 예외 타입과 `OAuth2Error` 의 오류 코드로만 판정한다. **예외 메시지 문자열을 비교하지 않는다.**
- 검증 위반이 **만료 하나뿐일 때만 002** 다. 만료에 다른 위반(aud 불일치 등)이 섞이면 003 — 단순 만료가 아니라 잘못된 토큰이라는 원인을 가리지 않는다.
- 만료 판정은 security-core 의 validator 가 오류 코드 `SECURITY_002` 로 남긴다. Nimbus 의 기본 claim 검증은 꺼 두었다
  (켜 두면 Nimbus 가 먼저 "Expired JWT" 문구의 예외를 던져 만료를 문자열로 가려내야 한다).
- **#4 가 004 · 006 을 내는 방법** — 디코더 래퍼(서블릿 `JwtDecoder` · 리액티브 `ReactiveJwtDecoder`)나 `AuthenticationManager` 에서
  `new OAuth2AuthenticationException(new OAuth2Error(SecurityErrorCode.TOKEN_REVOKED.getCode()))` 를 던진다.
  리졸버는 원인 사슬에 실려 온 코드 중 **004 · 006 만** 따르고 001 · 002 · 003 · 005 는 무시한다 — 만료가 아닌 토큰이 002 로 보고되어 원인이 가려지지 않게.
  **실제로 내는 곳은 게이트웨이뿐이다**(서비스는 차단 목록을 보지 않는다, §7). 게이트웨이의 `RevocationCheckingAuthenticationManager` 가
  서명 · 만료 검증(`JwtReactiveAuthenticationManager`)을 **통과한 뒤에만** jti 로 차단 목록을 조회해, 차단이면 004 를, 조회 실패 · 타임아웃이면
  어드민 경로에서만 `new OAuth2AuthenticationException(new OAuth2Error("SECURITY_006"), cause)` 를 던진다. 틀린 토큰은 조회 전에 003 · 002 로 끝난다.
  jti 가 키 규칙에 맞지 않으면 저장소 장애가 아니라 003 이다 — fail-open 경로에서도 통과시키지 않는다.
- **validator 에 넣지 않는다.** validator 의 오류는 `JwtValidationException` 안에 들어가 003 이 된다.
- 저장소 장애를 `JwtException`(Bad 아님)이나 `AuthenticationServiceException` 으로 던져도 006 이다. Spring 의 기본 실패 처리기는 이 예외를
  다시 던져 필터 밖 500(지금은 `/error` 의 `COMMON_000`, #81 — 원인 · 재인증 분기를 잃는다)을 만들기 때문에, 서블릿 Resource Server 는 다시 던지지 않는 처리기로 바꿔 두었다(`ResourceServerSecurityConfigurer`).
- 권한 거부는 익명이면 001, 로그인했으면 005 다. 인증된 서비스가 허용 목록(§9-4) 밖이어도 005 다.
- **internal 체인은 `resolveServiceAuthentication` 을 쓴다** — 인증 실패는 원인과 무관하게 007, 검증 중 시스템 오류만 006 이다.
  호출자는 다른 서비스라 원인별로 다르게 처리할 것이 없고, 어느 검증에서 걸렸는지 응답으로 알리지 않는다(원인은 수신 쪽 로그의 예외 타입).

## 5. Resource Server (서블릿 서비스)

### 5-1. 정책

| 경로 | 규칙 |
|------|------|
| `/api/v1/admin/**` | URL 규칙으로 운영자 역할(`MemberRole.OPERATOR_ROLES`)을 요구한다(§3-1). 기능 판정은 컨트롤러의 `@PreAuthorize`(`AdminAuthority` 상수)와 이중이다. 토큰 없으면 401(001), CUSTOMER 면 403(005) |
| `/internal/**` | 이 체인에서는 **`denyAll`**(익명 001 · 로그인 005)이다. 앞 순서의 서비스 인증 체인(§9-3)만 서비스 토큰으로 연다 — 서비스가 그 Configurer 를 빠뜨려도 internal API 가 열리지 않는다(fail-closed). **internal 컨트롤러 메서드마다 허용 호출자를 `@PreAuthorize("hasAuthority('SERVICE_<service-id>')")` 로 선언한다**(§9-4). 사설망 전제(게이트웨이가 라우팅하지 않고 서비스 포트를 외부에 열지 않는다, 아래 강제 수단)는 그대로 둔다 — 1단계 서비스 토큰은 그 위의 두 번째 방어다 |
| 그 밖의 `/api/v1/**` | URL 단계에서는 열어 두고(default-allow) 메서드의 `@PreAuthorize` 가 정한다. 비로그인 상품 조회 같은 API 가 있다 (아래 보완 규칙) |
| `/actuator/**` | `health`(하위 경로 포함)만 `permitAll` 이다. 웹에 노출된 다른 엔드포인트와 링크(`/actuator`)는 `denyAll` — 토큰 없으면 401(001), 로그인했으면 403(005). 노출하지 않은 엔드포인트는 이 규칙에 걸리지 않고 404 다 — **노출 설정(`exposure.include: health`)이 1차, URL 규칙이 2차** 방어다. 경로는 Boot 의 `EndpointRequest` 로 잡아 management base-path 를 바꿔도 따라간다. **어느 서비스도 `heapdump` 를 노출하지 않는다** — 서비스 전부의 힙에 `INTERNAL_JWT_SECRET` 이 있고, auth 의 힙에는 개인키도 있다 |
| Swagger (`/v3/api-docs/**` · `/swagger-ui/**`) | 명시 `permitAll` 을 두지 않는다. URL 단계는 default-allow 로 열려 있고, springdoc 스위치(기본 닫힘, local · dev 만 켬 — `bootstrap-conventions.md`)가 닫는다 |

- health 는 익명에 열려 있으므로 `management.endpoint.health.show-details` · `show-components` 는 기본값 `never` 를 유지한다.
  상세가 필요하면 management 포트를 분리하고 roles 로 좁힌다. **management 포트 분리는 검증하지 않았다** — 분리할 때 security-core 에
  RANDOM_PORT + `management.server.port=0` 통합 테스트를 더해 actuator 규칙이 분리된 포트에서도 걸리는지 확인한다.
- **토큰을 보냈는데 틀리면 공개 API 여도 401 이다.** 틀린 토큰을 익명으로 취급하지 않는다. BFF 는 401 이면 재발급 후 한 번 재시도한다(§4).
- 세션을 만들지 않는다(STATELESS). CSRF · 폼 로그인 · Basic · 로그아웃을 끈다. CORS 는 게이트웨이가 처리하므로 서비스에서 끈다.
- 정규화되면 다른 경로가 되는 원문 경로(`..` · `%2e` · `;` · `//`)는 Spring Security 방화벽이 필터 체인 앞에서 **400** 으로 끊는다(`%2f` 는 그보다 앞의 Tomcat 이 끊는다 — 아래).
  게이트웨이도 같은 경로를 먼저 거절한다(`GATEWAY_004`). 서비스의 400 은 게이트웨이를 거치지 않은 요청에 대한 이중 방어다.
  방화벽은 기본 처리기대로 `sendError(400)` 만 하고(`RequestRejectedHandler` 를 두지 않는다), 실제 컨테이너에서는 `/error` ERROR 디스패치를 거쳐
  common-core `FallbackErrorController` 가 `COMMON_004` 봉투를 쓴다(#81, `api-design-guide.md` §2-1). MockMvc 는 재전송하지 않아 본문이 비어 있다.
  사용자 체인의 `anyRequest().permitAll()` 이 `/error` 디스패치를 열고, Bearer 필터는 ERROR 디스패치에서 돌지 않는다(`OncePerRequestFilter` 기본값) —
  **`/error` 의 ERROR 디스패치를 인증 · 거부하는 어떤 규칙도 두지 않는다**(URL 규칙 · `dispatcherTypeMatchers(ERROR)` · 컨트롤러 메서드 보안 · Bearer 필터를 ERROR 에도 돌리기).
  두면 MVC 밖 오류가 401(익명) · 403 `SECURITY_005`(인증)로 덮인다. 서비스 `*ErrorPageEnvelopeSmokeTest` 가 무토큰 · 고객 토큰 · 틀린 토큰으로 이것을 본다.
  `/internal/**` 원 요청의 방화벽 거부도 400 `COMMON_004` 다 — `/error` 는 internal 체인(`securityMatcher` `/internal/**`)이 아니라 사용자 체인을 탄다.
  핸들러를 실행하지 않고 봉투만 쓰므로 internal 의 "인증 전 단계 `SECURITY_007`" 보다 앞서는 것이 위험은 아니다.
  `%2f` 는 Tomcat 이 Spring 전에 400 HTML 로 끊는다.
- 대소문자가 다른 경로(`/API/v1/admin/x`)는 어느 컨트롤러에도 매핑되지 않아 404 다. 비예약 문자를 인코딩한 경로(`/api/v1/%61dmin/x`)는
  URL 규칙과 MVC 가 같은 디코딩으로 보므로 어드민 규칙에 그대로 걸린다(CUSTOMER 403 · 무토큰 401). 둘 다 컨트롤러가 있는 security-core 통합 테스트로 고정했다.
  서비스 인가 스모크(§5-3)는 인코딩 경로가 규칙에 걸리는지와, 서비스 MVC 의 경로 매칭이 URL 규칙과 같은 대소문자 규칙(`PathPatternParser`, 대소문자 구분)인지 본다.

**default-allow 보완 규칙** — URL 단계가 열려 있으니 메서드 애노테이션이 빠지면 그대로 공개 API 가 된다.

- `adapter/in/web` · `adapter/in/admin` 의 **모든 핸들러 메서드에 `@PreAuthorize` 를 단다.** 공개 API 도 `@PreAuthorize("permitAll()")` 로 적어
  빠뜨린 메서드가 리뷰에서 보이게 한다. 로그인 필요는 `isAuthenticated()`, 어드민은 `AdminAuthority` 상수다(§3-1, `hasRole('ADMIN')` 은 #588 부터 실패).
  빠뜨리면 **빌드가 실패한다** — 경로 기준 런타임 가드(§9-10 스모크)와 패키지 기준 정적 가드(§9-11 ArchUnit)가 둘 다 본다.

**`/internal/**` 사설망 전제의 강제 수단**

- 서비스 포트를 외부에 publish 하지 않는다. 운영은 네트워크 정책(보안 그룹 · NetworkPolicy)으로 서비스 간 통신만 허용한다.
- 게이트웨이(#3)가 막는 방식 — 정규화되지 않은 경로(`..` · `%2e` · `;` · `//` 등)는 `GatewayRequestGuardFilter` 가 라우팅 전에 `GATEWAY_004`(400)로 끊는다.
  그 뒤로는 원문 경로와 정규화 경로가 같다. `/internal` 과 그 아래는 **같은 필터가 명시적으로 404 `GATEWAY_001`** 로 끊는다(#65) —
  매핑 없는 경로와 같은 응답이라 존재를 드러내지 않고, 토큰 검증 · 차단 목록 조회 전에 끝나며, 대소문자 · 비예약 문자 인코딩(`/%69nternal`)도 같은 경로로 본다.
  라우트(`ServiceRoute`)에도 `/internal` 은 없다 — 라우트 부재가 두 번째 방어다.
  가드는 CORS 필터보다 앞이라 **가드가 거절한 응답(400 · 405 · 이 404)에는 CORS 헤더가 없다** — preflight 도 같다. 정상 프론트는 이런 요청을 만들지 않는다.
- 그래서 규칙은 둘이다. 게이트웨이 라우트 predicate 는 `/internal` 을 포함할 수 있는 패턴(`/**` 같은 catch-all)을 쓰지 않는다.
  경로를 바꾸는 필터(`StripPrefix` · `RewritePath` · `SetPath`)는 **와일드카드 없는 고정 경로 라우트에만** 쓴다 — 바뀐 경로도 고정값이라
  `/internal` · `/api/v1/admin` 이 만들어질 수 없다. 예: local · dev 전용 `GatewayDevRouteConfig`(`/health/{service-id}` · `/docs/{service-id}/v3/api-docs/{group}`).
  접두어만 떼는 라우트(`/docs/{service-id}/**` + `StripPrefix`)는 만들지 않는다.
- 서비스 간 인증은 §9 다(결정 #43, 구현 #51). 1단계는 공용 키라 호출자가 "선언" 이므로 사설망 전제를 걷어 내지 않는다.
- **게이트웨이가 만드는 하류 헤더(`X-Client-Subject` · `X-Visit-Country`, §7-3)도 이 전제 위에 있다.** 게이트웨이는 클라이언트가 보낸 같은 이름 헤더를 늘 지우고 자기 값을 싣지만,
  게이트웨이를 거치지 않은 요청(사설망 직접 호출)은 누구든 그 헤더를 붙일 수 있다. 서비스는 출처를 구별할 수 없으므로 그 값을 인증 · 인가 · 차단의 근거로 쓰지 않고 남용 완화(시도 계수)의 차원으로만 쓴다.
  서비스 간 호출(internal)은 게이트웨이를 거치지 않으므로 이 헤더를 Feign 으로 전파하지 않고 internal 핸들러에서 읽지 않는다.

### 5-2. 도메인 advice 와의 관계

- `@PreAuthorize` 거부(`AuthorizationDeniedException`)는 필터가 아니라 **MVC 예외 처리**로 먼저 간다.
  security-core 의 `SecurityExceptionAdvice` 가 가장 높은 우선순위(`@Order(HIGHEST_PRECEDENCE)`)로 잡아 001 · 005 로 답한다.
- 도메인 `*ExceptionHandler` 는 `Exception` · `RuntimeException` 을 통째로 잡지 않는다 (`coding-conventions.md` §8-1). 잡으면 보안 예외를 가로챌 수 있다.
- 남는 오류는 common-core 의 `FallbackErrorResolver` 가 `COMMON_00x` 로 받는다. advice 가 아니라 MVC 예외 처리 사슬에서 모든 advice **뒤**에 선
  처리기라 `SecurityExceptionAdvice` · 도메인 advice 보다 늦다 — 보안 오류 응답은 바뀌지 않는다 (`api-design-guide.md` §2-1 공통 오류 코드).

### 5-3. 서비스 구성

```groovy
// service/<svc>/build.gradle
implementation project(':core:security-core')
implementation 'org.springframework.boot:spring-boot-starter-security'
implementation 'org.springframework.boot:spring-boot-starter-webmvc'
testImplementation testFixtures(project(':core:security-core'))   // 테스트 키 · 토큰 · 인가 스모크 (아래 "테스트 키")
```

- security-core 는 서블릿 · Boot 보안 자동설정을 `compileOnly` 로만 둔다. 리액티브 게이트웨이에 서블릿 스택이 새지 않게 하려는 것이고,
  security-core 의 `verifyNoServletLeak` 태스크가 `check` 에서 이를 확인한다. 그래서 서블릿 서비스가 위 두 스타터를 직접 선언한다.
- **구성 실패 모드** — `spring-boot-starter-security` 와 `ResourceServerSecurityConfigurer` import 를 **둘 다** 빠뜨리면 오류 없이 기동하고,
  `@PreAuthorize` 가 무시되어 모든 API 가 열린다(스타터만 있으면 Boot 기본 체인이 모든 요청을 막고, Configurer 만 있으면 spring-security-config 클래스가 없어 기동이 실패한다).
  그래서 서비스마다 **인가 스모크 `*SecuritySmokeTest extends ResourceServerSmokeTestSupport {}`**(security-core 테스트 픽스처)를 둔다.
  서비스 컨트롤러에 기대지 않고 매핑 없는 경로(`/api/v1/admin/smoke` · `/api/v1/smoke`)로 URL 규칙과 토큰 필터를 본다 —
  무토큰 어드민 401(001, `WWW-Authenticate: Bearer`) · CUSTOMER 403(005) · ADMIN 통과(404) · `%61` 인코딩 경로 401 · 403 · 정규화 우회 400 ·
  MVC 경로 매칭의 대소문자 구분 · 공개 경로의 틀린 토큰 003 · 만료 002 · 세션 없음. 구성도 본다 — actuator 웹 노출이 정확히 `health` 하나(바인딩된 최종 값),
  `application.yml` 원문의 `${JWT_PUBLIC_KEY}` · `${JWT_PUBLIC_KEY_PREVIOUS:}`(테스트 키가 실제 값을 가리므로 원문을 본다), 발급기(`JwtIssuer`) 빈은
  발급하는 서비스에만(`issuerExpected()` — #4 에서 auth 만 `true`). 004 · 006 은 디코더 장애를 흉내 내야 해 security-core 통합 테스트에만 둔다.
  서비스 간 인증(§9-10)도 같은 스모크가 본다 — 서비스 토큰 없음 · 사용자 access 토큰 · `aud` 불일치 401 · 007, 허용 목록 밖 호출자 403 · 005, 허용된 호출자 200,
  `application.yml` 원문의 `${INTERNAL_JWT_SECRET}` · `${INTERNAL_JWT_SECRET_PREVIOUS:}` · `${spring.application.name}`.
  인가 선언 누락 가드(§9-10)도 같은 스모크에 있다 — 서비스의 모든 `/api/` · `/internal/` 핸들러가 `@PreAuthorize` 를 선언했는지 본다.
  **`@PreAuthorize("isAuthenticated()")` 익명 401 · `SECURITY_001` 케이스는 #4 또는 서비스에 첫 `isAuthenticated()` 핸들러가 생기는 이슈에서 서비스의 `*SecuritySmokeTest` 에
  메서드로 더한다** — `perform` · `bearer` · `SecurityEnvelopeAssertions.assertEnvelope` 를 쓰고 같은 컨텍스트를 공유한다.
  `@WebMvcTest` 같은 슬라이스로 쓸 때는 `*BeansConfig` 가 빠지므로 `ResourceServerSecurityConfigurer` · `JwtVerificationPropertiesConfig` 를 `@Import` 한다
  (안 하면 Boot 기본 체인이 Basic 401 을 내서 우리 봉투를 보지 못한다). internal 컨트롤러 슬라이스는 `InternalResourceServerConfigurer` ·
  `InternalTokenPropertiesConfig` 도 더한다.

| 파일 | import |
|------|--------|
| `*BeansConfig` | `ResourceServerSecurityConfigurer` · `InternalResourceServerConfigurer` (전 서비스), `JwtIssuerConfigurer` (auth 만), `InternalTokenIssuerConfigurer` (internal Feign 클라이언트가 있는 서비스, §9-5) |
| `*PropertiesConfig` | `JwtVerificationPropertiesConfig` · `InternalTokenPropertiesConfig` (전 서비스), `JwtIssuerPropertiesConfig` (auth 만) |

```yaml
security:
  jwt:
    issuer: commerce-foundry-auth          # 기본값과 같으면 생략해도 된다
    audience: commerce-foundry-api
    clock-skew: 60s                        # 0 이상 5분 이하
    public-key: ${JWT_PUBLIC_KEY}
    previous-public-key: ${JWT_PUBLIC_KEY_PREVIOUS:}
    issuance:                              # auth-service 만
      private-key: ${JWT_PRIVATE_KEY}
      access-token-ttl: 30m
      refresh-token-ttl: 14d
  internal:                                # 서비스 간 인증 (§9-6) — 서비스 전부
    service-id: ${spring.application.name}
    secret: ${INTERNAL_JWT_SECRET}
    previous-secret: ${INTERNAL_JWT_SECRET_PREVIOUS:}
```

기동을 멈추는 조건 — 메시지에는 프로퍼티·환경변수 이름만 있고 키 내용은 없다.

| 조건 | 메시지가 가리키는 것 |
|------|----------------------|
| 공개키가 비었거나 `${JWT_PUBLIC_KEY}` 가 풀리지 않았다 | `JWT_PUBLIC_KEY` |
| 키가 PEM 으로 읽히지 않는다 · 2048비트 미만이다 · PKCS#1 이다 · 공개키 자리에 개인키가 왔다 | 해당 환경변수 · 변환 명령 |
| `issuer` · `audience` 가 비었다, `clock-skew` 가 범위 밖이다, TTL 이 0 이하다 | 해당 프로퍼티 |
| (auth) `access-token-ttl` 이 1시간을 넘는다 | `security.jwt.issuance.access-token-ttl` · 이유(탈취 창 · 블랙리스트) |
| (auth) 개인키가 `JWT_PUBLIC_KEY` 와 한 쌍이 아니다 | `JWT_PRIVATE_KEY` · `JWT_PUBLIC_KEY` (§6-3) |
| 서비스 토큰 비밀 · 서비스 ID · 수명이 어긋났다 | `INTERNAL_JWT_SECRET` · `security.internal.*` (§9-6) |

#### 테스트 키

- 키를 커밋하지 않는다. security-core 테스트 픽스처(`src/testFixtures`)의 `TestKeys` 가 실행 중 RSA 2048 쌍을 만들고,
  `SecurityTestPropertiesInitializer` 가 `@SpringBootTest` 컨텍스트에 `security.jwt.public-key`(현재 공개키) · `previous-public-key`(빈 값) ·
  `issuance.private-key`(현재 개인키 — auth 가 발급기를 붙이는 #4 대비, 발급기를 import 하지 않으면 무해)를 넣는다. `application-test.yml` 에 키를 적지 않는다.
  서비스 토큰 비밀도 같다 — `TestServiceTokens` 가 실행 중 32바이트 난수를 만들고 초기화기가 `security.internal.secret`(현재) · `previous-secret`(빈 값)을 넣는다.
- 초기화기는 픽스처의 `META-INF/spring.factories` 로 등록돼 픽스처를 받은 모듈의 `SpringApplication` 마다 돈다(Boot 4 에는 `context.initializer.classes` 프로퍼티가 없다).
  속성 소스를 맨 앞에 두어 개발 PC 의 OS 환경변수 `JWT_PUBLIC_KEY` 보다 우선한다. 그래서 `@TestPropertySource` 로도 바꿀 수 없다 —
  다른 키로 기동 실패를 보는 테스트는 `ApplicationContextRunner` 로 쓴다(이 초기화기가 돌지 않는다).
- 테스트 클래스패스로 앱을 띄우는 `bootTestRun` 에서도 이 초기화기가 돌아 `.env` 의 키를 테스트 키로 덮는다. 로컬 실행은 `bootRun` 만 쓴다 (`local-run-guide.md` §6).
- 토큰은 `TestTokens.issuer(Instant.now()).issueAccessToken(...)` 로 만든다 — 컨텍스트의 공개키와 한 쌍이다. 봉투 단언은 `SecurityEnvelopeAssertions` 다.
- 픽스처는 `testImplementation testFixtures(...)` 로만 받는다 — `runtimeClasspath` 와 `bootJar` 에 들어가지 않는다. 픽스처의 서블릿 · MockMvc 의존은
  `compileOnly` 라 리액티브 게이트웨이(#4)도 키 · 토큰 픽스처를 받을 수 있고, `verifyNoServletLeak` 가 `testFixturesRuntimeClasspath` 도 본다.

### 5-4. 알려진 예외 — 우리 봉투가 아닌 응답

Spring Security 7 이 Resource Server 설정에 자동으로 더하는 것과 방화벽 거절이다. 정상 클라이언트는 만나지 않는다.

| 요청 | 응답 | 비고 |
|------|------|------|
| `GET /.well-known/oauth-protected-resource` | 200 + 메타데이터(무인증) | 비밀은 아니다. 게이트웨이가 라우팅하지 않는다 |
| `Authorization: DPoP ...` | 봉투 없는 401 + `WWW-Authenticate: DPoP ...` | 우리 토큰은 DPoP 바인딩이 없어 항상 거부된다. 프론트는 `Bearer` 만 쓴다 |
| 인코딩된 슬래시 `%2f` 경로 (§5-1) | Tomcat 의 400 HTML (서버 버전 없음) | 애플리케이션 전에 끊긴다. 게이트웨이가 먼저 `GATEWAY_004` 로 거절한다. 그 밖의 비정규 경로는 `COMMON_004` 봉투다(#81). 서버 버전이 나가지 않게 운영 프로필에서 Tomcat 오류 페이지(`ErrorReportValve` showServerInfo · showReport)와 `server.server-header` 를 바꾸지 않는다 |

## 6. 키

### 6-1. 만들기

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out jwt-private.pem   # PKCS#8 (BEGIN PRIVATE KEY)
openssl pkey -in jwt-private.pem -pubout -out jwt-public.pem                         # X.509 (BEGIN PUBLIC KEY)
```

- PKCS#1(`BEGIN RSA PRIVATE KEY`)은 받지 않는다. 있다면 `openssl pkcs8 -topk8 -nocrypt -in old.pem -out jwt-private.pem` 으로 바꾼다.
- 키 파일은 저장소 밖에서 만든다. `*.pem` 은 `.gitignore` 가 막지만, 값을 Vault(로컬은 `.env`)에 넣은 뒤 개인키 파일은 지운다.

### 6-2. 환경변수 값 — PEM 본문 한 줄

```bash
grep -v '^-----' jwt-private.pem | tr -d '\r\n'   # JWT_PRIVATE_KEY (auth 만)
grep -v '^-----' jwt-public.pem  | tr -d '\r\n'   # JWT_PUBLIC_KEY  (전원)
```

- 정본은 아머(`-----BEGIN ...-----`) 없는 본문 한 줄이다. 아머가 붙어 있거나, 개행이 섞이거나, 개행이 리터럴 `\n` 두 글자로 들어와도 읽는다.
- 공개키는 비밀이 아니지만 교체를 Vault 한 곳에서 하려고 환경변수로 받는다. 개인키는 auth-service 에만 둔다.

### 6-3. 교체 런북

auth 는 기동할 때 자기 `JWT_PRIVATE_KEY` 와 `JWT_PUBLIC_KEY` 가 한 쌍인지 확인한다(`JWT_PUBLIC_KEY_PREVIOUS` 는 보지 않는다).
아래 순서를 지키면 auth 가 여러 인스턴스여도 교체 중에 401 이 나지 않는다.

| 단계 | auth 를 뺀 서비스 · 게이트웨이 | auth | 결과 |
|------|------------------------------|------|------|
| ① 검증 키 추가 | `PREVIOUS` ← 옛 공개키, `PUBLIC` ← 새 공개키 | `PREVIOUS` ← **새** 공개키만. 개인키 · `PUBLIC` 은 그대로라 쌍 검사를 통과한다 | 모두 롤링 재기동. 어디서나 옛 키 · 새 키 토큰을 받는다 |
| ② 서명 키 교체 | 그대로 | `PRIVATE` ← 새 개인키, `PUBLIC` ← 새 공개키, `PREVIOUS` ← 옛 공개키 | auth 롤링 재기동. 옛 · 새 인스턴스가 서로의 토큰을 받는다 |
| ③ 정리 | `PREVIOUS` 비움 | `PREVIOUS` 비움 | ② 완료 후 access TTL + 시계 오차(기본 31분, 최대 61분)가 지나면 롤링 재기동 |

- ②를 ①보다 먼저 하면 아직 새 공개키가 없는 서비스가 새 토큰을 003 으로 거부한다. ①에서 auth 의 `PUBLIC` 까지 바꾸거나 ②에서 개인키만 바꾸면
  쌍 검사가 `JWT_PRIVATE_KEY 와 JWT_PUBLIC_KEY 가 한 쌍이 아닙니다` 로 기동을 막는다. 이미 떠 있는 인스턴스는 옛 설정으로 계속 동작한다.
- `PREVIOUS` 가 채워져 있는 동안 기동 로그에 `jwt previous public key slot is in use. previousKid=... currentKid=...` WARN 이 한 줄 남는다.
  ③을 잊은 곳을 찾는 신호다.
- ①에서 auth 와 다른 서비스의 `PUBLIC` · `PREVIOUS` 값이 다르다. Vault 경로는 서비스별로 두어 따로 바꿀 수 있어야 한다 (#32).
- 개인키가 유출됐으면 ③을 기다리지 않는다 — `JWT_PUBLIC_KEY_PREVIOUS` 를 바로 비워 옛 키로 서명한 토큰을 모두 무효로 한다 (`secret-management.md` §6).
- JWKS 엔드포인트는 두지 않는다. 키는 환경변수로만 배포한다.

## 7. 게이트웨이 (#4)

구현은 `cloud/api-gateway` 의 `security` 패키지다. 라우트 필터가 아니라 **전역 `SecurityWebFilterChain`**(`GatewaySecurityConfig`) 이다 —
한 라우트(`ServiceRoute`)가 고객 · 어드민 패턴을 섞어 갖고, dev 라우트(`/health/**` · `/docs/**`)도 덮어야 한다.

**필터 순서** — `GatewayCorrelationIdFilter`(가장 앞, 상관 id, #284) → `GatewayRequestGuardFilter`(비정규 경로 거절) → `GatewayRequestBodySizeFilter`(본문 크기 상한, §7-4) →
보안 체인(`WebFilterChainProxy`, -100: CORS → Bearer 인증 → 인가) → 라우트 전역 필터(`GatewayRateLimitFilter` HIGHEST+100 요청 제한 →
`ClientSubjectHeaderFilter` HIGHEST+200 하류 `X-Client-Subject` → `VisitCountryHeaderFilter` HIGHEST+210 하류 `X-Visit-Country`, §7-3) → 라우팅.
정규화되지 않은 경로로 인가 판정을 하지 않는다.

| 요청 | 게이트웨이 판정 |
|------|-----------------|
| 토큰 없음 · 공개 경로 | 그대로 하류로 간다. 인증 필요 여부는 서비스가 판정한다 (`architecture-guide.md` §6) |
| 토큰 없음 · `/api/v1/admin/**` | 401 `SECURITY_001` |
| 토큰 있음 (경로 무관) | 서명 · 만료 · claim 검증 → 차단 목록 조회. 틀리면 공개 경로여도 401(002 · 003 · 004) — 틀린 토큰을 익명으로 취급하지 않는다 |
| CUSTOMER · `/api/v1/admin/**` | 403 `SECURITY_005` |
| 토큰 없는 preflight(`OPTIONS`) | 보안 체인 안의 CORS 필터가 인증보다 먼저 답한다 — 어드민 경로도 401 이 되지 않는다 |

- 어드민 패턴(`GatewaySecurityConfig.ADMIN_PATH_PATTERN`)은 서비스 체인(§5-1)과 같은 `/api/v1/admin/**` 다. 경로 판정은 `PathPattern` 이라
  비예약 문자 인코딩(`/api/v1/%61dmin/x`)도 같은 경로로 본다.
- **`Authorization` 헤더는 그대로 하류로 넘긴다.** 서비스가 같은 토큰을 다시 검증한다. 검증 결과를 `X-Member-Id` 같은 헤더로 만들지 않는다 (§1).
  **`Authorization` 이 둘 이상인 요청은 `GatewayRequestGuardFilter` 가 보안 체인 전에 400 `GATEWAY_004` 로 끊는다**(#65) — 게이트웨이가 검증한 토큰과
  서비스가 쓰는 토큰이 하류 구성에 따라 갈라질 수 있어서다. 어느 토큰도 검증하지 않고, 헤더 값은 로그에 남기지 않는다.
- 매니저는 `oauth2ResourceServer().authenticationManagerResolver(...)` 로 경로마다 고른다(`GatewayAuthenticationManagerResolver`).
  Spring Security 7 은 resolver 와 `jwt()` DSL 을 같이 쓸 수 없어(`validateConfiguration`) 디코더 · 변환기를 resolver 안에서 조합한다.
  두 매니저(fail-open · fail-closed)는 기동 때 한 번 만들고 디코더를 나눠 쓴다. resolver 를 빈으로 내보내 Boot 가 생성 비밀번호 사용자를 만들지 않는다.
- 토큰 없는 어드민 요청(001)은 `exceptionHandling` 의 진입점이, 토큰이 붙은 요청의 실패는 resource server 의 실패 처리기가 같은
  `GatewaySecurityErrorResponder` 로 답한다.
- CORS 는 `GatewayCorsConfig` 의 `CorsConfigurationSource` 빈을 보안 체인의 `cors(...)` 에 **직접** 넘긴다. 따로 둔 `CorsWebFilter` 빈은 보안 체인 뒤에 돌아
  토큰 없는 어드민 preflight 가 401 이 된다. `withDefaults()` 는 `CorsConfigurationSource` 빈이 둘 이상이면 조용히 CORS 를 빼므로 쓰지 않는다.
- 세션 · CSRF · Basic · 폼 로그인 · 로그아웃 · request cache 를 끄고 `NoOpServerSecurityContextRepository` 를 쓴다(SESSION 쿠키 없음).
  **보안 헤더(`headers`)도 끈다** — 프록시한 서비스 응답에는 서비스 체인의 헤더가 이미 있고, 게이트웨이가 HSTS(includeSubDomains) · `Cache-Control` 을
  덧붙이면 서비스가 정한 값과 겹치거나 바뀐다. 게이트웨이가 직접 만드는 응답은 오류 봉투뿐이고, 그중 보안 오류(401 · 403 · 503)에만
  `Cache-Control: no-store` 를 붙인다(`GatewaySecurityErrorResponder`).

### 7-1. 로그아웃 차단 목록

- 키 `auth:revoked-access-token:{jti}` — `security-core` 의 `RevokedAccessTokenKeys` 하나로만 만든다. auth 가 로그아웃 때 쓰고(TTL = access 수명 상한 1시간 + 시계 오차),
  게이트웨이가 존재 여부만 읽는다 (`coding-conventions.md` §9-7).
- **차단 목록은 게이트웨이만 본다.** 서비스 전부는 서명 · 만료만 본다(#4 결정 3). 사설망 안에서 서비스에 직접 붙는 요청은 로그아웃한 토큰도
  만료까지(`access-token-ttl` + `clock-skew` — 기본 31분, 상한 61분) 통과한다 — 서비스 포트를 외부에 열지 않는 사설망 전제(§5-1)가 이 잔여 위험을 막는 수단이다.
- 조회 상한은 Redis 명령 타임아웃(`spring.data.redis.timeout`, 1s)이고, 게이트웨이 쪽 뒤쪽 방어로 2초 상한(`RevocationCheckingAuthenticationManager.CHECK_TIMEOUT`)이 하나 더 있다.
- **Redis 에 닿지 못하는 동안은 토큰이 붙은 요청마다 최대 약 2초 지연된다.** 연결 거부(포트 닫힘)는 바로 실패하지만, 응답 없는 호스트는 연결 타임아웃
  (`connect-timeout`, 2s)까지 기다리고, 끊긴 연결에서는 Lettuce 가 재연결을 기다리며 명령을 쌓아 둔다. 어느 쪽이든 `CHECK_TIMEOUT`(2s)이 먼저 끊어
  fail-open(통과) · fail-closed(503)로 넘긴다. 토큰 없는 요청은 조회하지 않으므로 지연이 없다. 두 값을 바꿀 때는 `CHECK_TIMEOUT` ≥ `timeout` 을 지킨다.

| 차단 목록 저장소 장애 · 타임아웃 시 | 동작 | 근거 |
|------------------------------------|------|------|
| 그 밖의 경로 | **통과(fail-open)** + warn 로그(§8) | 저장소 장애가 쇼핑 전체 장애가 되지 않게 (#4 결정 2) |
| `/api/v1/admin/**` | **503 `SECURITY_006`** (fail-closed) | 로그아웃한 관리자 토큰이 통과하면 피해가 크다 |

- fail-open 의 대가 — **장애 동안 로그아웃한 access 토큰은 만료까지 유효하다 — `access-token-ttl` + `clock-skew` (기본 31분 = 30분 + 1분, 상한 61분 = 1시간 + 1분).**
- 게이트웨이 헬스에 Redis 를 넣지 않는다(`management.health.redis.enabled: false`). 넣으면 Redis 장애에 LB 가 게이트웨이를 빼 fail-open 이 무의미해진다.

### 7-1-1. 고객 접속 차단 (#1939, 기본 꺼짐)

탈퇴 · 비밀번호 재설정 · 소셜 연결 해제로 모든 로그인을 폐기하면, 그 전에 발급한 고객 access 도 게이트웨이에서 막는다. `GATEWAY_CUSTOMER_ACCESS_CUTOFF_ENABLED` 가 켜져 있을 때만 동작한다.

- 읽는 값은 auth 가 이미 쓰는 회원 폐기 시각 `auth:refresh-member-cutoff:{memberId}`(epoch ms, §2-3)다. 키는 `security-core` 의 `RefreshMemberCutoffKeys` 하나로만 만든다. 게이트웨이는 읽기만 한다.
- 고객 토큰만 본다. 운영자 토큰은 지금처럼 관리자 컷오프(§11-1)를 본다. 꺼져 있으면 Redis 명령까지 지금과 같다.
- 켜면 고객 요청의 Redis 명령이 하나 늘어난다. 로그아웃 차단 목록 조회와 **동시에** 보내므로 장애 때 지연 상한은 §7-1 과 같은 약 2초다.
  예외로 게이트웨이가 뜬 뒤 Redis 에 한 번도 붙지 못했고 Redis 가 응답도 거절도 하지 않으면, 첫 연결을 기다리는 동안 두 조회가 차례로 막혀 지연이 두 배까지 는다. 한 번 붙은 뒤에는 해당하지 않는다.
- **`iat` 가 폐기 시각 이하이면 막는다.** auth 의 판정(`MemberSessionRevocationProcessor.requireIssuedAfterRevocation`)과 같은 식이다. `iat` 는 초 단위로 버린 값이라 폐기와 같은 초에 발급한 토큰은 앞뒤를 가릴 수 없어 함께 막는다.
  폐기한 그 초에 다시 로그인한 고객은 다음 초에 재발급하면 통과한다. 관리자 컷오프는 같은 시각을 통과시키므로 두 판정을 합치지 않는다.

| 고객 토큰 (켰을 때) | 동작 |
|---------------------|------|
| 로그아웃 차단 목록에 있음 | 401 `SECURITY_004` — 폐기 시각이 없거나 손상돼도 같다 |
| 폐기 시각 없음 · `iat` 가 폐기 시각보다 늦음 | 통과 |
| `iat` 가 폐기 시각 이하 · 폐기 시각이 있는데 `iat` 없음 | 401 `SECURITY_004` |
| 폐기 시각 손상 · 저장소 장애 · 타임아웃 | §7-1 의 장애 정책과 같다 — 그 밖의 경로는 통과 + warn, `/api/v1/admin/**` 는 503 `SECURITY_006` |

- 숫자 1~18자리가 아니면 손상이다(auth 와 같은 기준). 손상된 값은 스스로 낫는다고 보지 않는다. 숫자가 아니면 다음 폐기가 실패하고, 19자리 이상 숫자면 폐기가 성공으로 끝나도 값이 그대로일 수 있다. warn 로그의 회원 아이디로 키를 찾아 바로잡는다. warn 은 저장소 장애와 합쳐 1분에 한 건만 남고 나머지는 debug 다.
- 폐기 시각의 TTL 은 family 절대 수명(기본 30일) + 60초다. access 의 최대 수명(1시간 + 시계 오차)보다 길어야 하는데 **기동 때 검사하지 않는다.** `auth.token.refresh-family-max-lifetime` 을 그보다 짧게 두지 않는다.
- 판정은 auth 가 쓴 두 시각을 비교한다. 게이트웨이 시계는 쓰지 않는다. auth 인스턴스의 시계가 어긋나면 그 차이만큼 새 로그인이 늦게 통과하거나 폐기 직전 토큰이 남을 수 있다.
- 이미 열린 상담 WebSocket 은 게이트웨이가 다시 확인하지 않는다. 폐기 전에 받은 1회용 티켓(기본 60초)으로 새로 여는 연결도 같다. 연결은 수명 상한(기본 30분)까지 남을 수 있고 읽기만 된다. 탈퇴는 support 의 상담 종료 컨슈머(#1932)가 켜져 있으면 끊는다. 서비스에 직접 붙는 요청도 막지 못한다(§7-1 과 같은 사설망 전제).
- 켜면 **비밀번호 재설정과 소셜 연결 해제에서도 다른 기기가 바로 로그아웃된다.** 공개 경로에서도 막힌 토큰은 401 이다. 켜는 순서와 화면 조건은 `deploy-guide.md` "게이트웨이 고객 접속 차단 켜기" 를 따른다.

### 7-2. 재사용하는 security-core 클래스

security-core 의 아래 클래스는 서블릿 의존이 없다. 게이트웨이는 `spring-boot-starter-security`(WebFlux 변형)를 직접 선언하고 이것들을 조합한다.

| 클래스 | 쓰임 |
|--------|------|
| `token.JwtVerificationPropertiesConfig` · `JwtVerificationProperties` | `security.jwt.*` 바인딩 |
| `token.reactive.ReactiveAccessTokenDecoderFactory` | `ReactiveJwtDecoder` — 서블릿과 같은 키 묶음 · validator |
| `principal.MemberJwtAuthenticationConverter` | `ReactiveJwtAuthenticationConverterAdapter` 로 감싸 쓴다 |
| `error.SecurityErrorResolver` · `SecurityErrorEnvelope` · `SecurityErrorCode` | JWT 거부 응답 — 서비스와 같은 코드 · 같은 바이트 · 같은 `WWW-Authenticate` |
| `token.revocation.RevokedAccessTokenKeys` | 차단 목록 키 · TTL (auth 와 공유). redis-core 는 security-core 에서 `compileOnly` 다 |
| `token.revocation.RefreshMemberCutoffKeys` | 회원 폐기 시각의 키 · 값 읽기 · 발급 시각 판정 (키는 auth 와 공유, §7-1-1) |

- 게이트웨이의 JWT 거부도 `SECURITY_*` 를 쓴다 (`api-design-guide.md` §2-1). `GATEWAY_*` 는 라우팅 오류에만 쓴다.
- 인증 실패 처리기는 `ServerAuthenticationEntryPointFailureHandler` 를 `setRethrowAuthenticationServiceException(false)` 로 설정해 쓴다.
  기본(true)이면 006 이 될 `AuthenticationServiceException` 이 봉투 없는 500 이 된다 — 서블릿 쪽과 같은 이유다 (§4-1).

### 7-3. 쓰기 API 요청 제한 (#79)

로그인한 회원 한 명이 쓰기 요청을 몰아 보내 DB 를 키우는 남용을 게이트웨이에서 줄인다(장바구니 병합 1회에 맞춤 제작 입력 약 50만 자, #12 보안 검토).
구현은 `cloud/api-gateway` 의 `ratelimit` 패키지다 — 라우트 전역 필터(`GatewayRateLimitFilter`)가 보안 체인 **뒤**, 하류 전송 **앞**에서 센다.

| 정책 (`RateLimitPolicy`) | 대상 | 기본 한도 (`gateway.rate-limit.*`) |
|--------------------------|------|-------------------------------------|
| `support-guest-session` (필수) | `POST /api/v1/support/guest-sessions` (비회원 상담 자격 발급, #470 B2b-1) | 분당 6회 · 순간 3회 |
| `support-write` (필수) | 그 밖의 `/api/v1/support/**` POST (메시지 저장 · 이후 상담 POST, #470) | 분당 20회 · 순간 5회 |
| `cart-merge` | `POST /api/v1/carts/*/merge` | 분당 6회 · 순간 3회 |
| `cart-write` | 그 밖의 `/api/v1/carts/**` 쓰기 (POST · PUT · PATCH · DELETE) | 분당 60회 · 순간 20회 |
| `order-quote` | `POST /api/v1/orders/quotes` (주문서 미리보기) | 분당 60회 · 순간 20회 |
| `order-write` | 그 밖의 `/api/v1/orders/**` 쓰기 (POST · PUT · PATCH · DELETE) | 분당 12회 · 순간 5회 |
| `payment-write` | `/api/v1/payments/**` 쓰기 (POST · PUT · PATCH · DELETE), 아래 웹훅 제외 | 분당 6회 · 순간 3회 |
| `admin-page-image-upload` | 페이지 이미지 업로드 발급 `POST /api/v1/admin/pages/{pageId}/image-uploads`·확정 `POST …/image-uploads/{uploadKey}/confirm` (#75). 회원(운영자) 단위 | 분당 60회 · 순간 20회 |
| `admin-page-draft-write` | `POST /api/v1/admin/pages`, `PUT /api/v1/admin/pages/{pageId}`, 페이지 `POST …/publication`·`POST …/publications/{version}/restoration` (#74). 이미지 업로드 발급·확정은 세지 않는다(위 정책) | 분당 12회 · 순간 5회 |

- **(필수) 정책은 fail-open 이 아니다** — `RateLimitPolicy.mandatory()` 가 참인 상담 두 정책과 방문 분석(`analytics-events`, #226)은 세지 못하면 하류로 보내지 않고 503 `GATEWAY_002` 다(§15).
  아래 fail-open 항목은 그 밖의 정책(장바구니 · 주문 · 결제 · 어드민 페이지 초안 · 이미지 업로드)에만 해당한다.
- **표 순서가 곧 우선순위다** — 위에서 처음 맞는 정책 하나만 센다. 그래서 병합은 `cart-write` 앞, 미리보기는 `order-write` 앞, 비회원 발급은 `support-write` 앞,
  페이지 이미지 업로드는 `admin-page-draft-write` 앞이다.
  미리보기는 주문서에서 수량 · 배송지를 바꿀 때마다 나가므로 주문 생성과 한도를 나눈다 — 나누지 않으면 몇 번 바꾼 뒤 "주문하기" 가 429 를 받는다(#158).
  미리보기 한도는 `POST /api/v1/orders/quotes` 에만 쓴다. 같은 경로의 다른 메서드 · 끝 슬래시는 `order-write` 로 센다(더 엄격한 `order-write` 로 세므로 우회가 아니다).
  **전제: 미리보기 핸들러(#13)는 로그인한 회원(`CUSTOMER`)만 받는다** — 토큰 없는 요청은 IP 계수(`gateway.client-ip.enabled`)가 꺼진 기본값에서 세지 않으므로,
  미리보기를 비로그인으로 열면 하류 product · delivery 호출이 한도 없이 나간다. 비로그인으로 열 때는 IP 계수를 먼저 켠다(아래 항목).

- **결제 쓰기(#440)** — 준비(`POST /api/v1/payments`)와 승인(`POST /api/v1/payments/confirm`)은 같은 회원의 `payment-write` 버킷을 쓴다.
  `gateway.rate-limit.payment-write`의 분당 횟수 · 순간 횟수는 각각 `order-write` 이하로 설정해야 하며, 기본값을 적용한 뒤에도 넘으면 기동을 거부한다.
  기존 배포에서 주문 한도를 6/3보다 낮췄다면 결제 한도도 함께 낮춰야 한다. 회원별 버킷 분리 · 저장소 장애 fail-open · 429 봉투는 기존 정책과 같다.
  `GET` 결제 상태 폴링은 세지 않는다. **`/api/v1/payments/webhooks`와 그 하위 경로는 이 정책에서 제외한다** — 토큰이 있거나 IP 계수가 켜져도 세지 않는다.
  웹훅 인증·재조회·별도 남용 방어는 #15에서 정하며, 이 예외가 서비스의 익명 접근을 허용하거나 웹훅 핸들러를 구현하지는 않는다.

- **주체는 둘이다** — 로그인한 요청은 검증된 회원 id, 토큰 없는 요청은 클라이언트 IP 의 HMAC(#89). 같은 정책 한도를 쓰되 버킷이 따로다.
  **토큰 없는 요청은 `gateway.client-ip.enabled` 를 켰을 때만 센다 — 기본은 꺼짐이다**(바로 아래 항목).
  키는 `request_rate_limiter.{<정책>.<정책>:member:<memberId>}` · `request_rate_limiter.{<정책>.<정책>:ip:<HMAC>}` 의 `.tokens` · `.timestamp`(Spring Cloud Gateway `RedisRateLimiter` 의 토큰 버킷 —
  프레임워크 키 `{<routeId>.<id>}` 의 routeId 자리에 정책 id 를 넘긴다, `coding-conventions.md` §9-7). 내부 Snowflake id 또는 IP 의 HMAC 만 들어가고 **이메일 · IP 원문 같은 개인정보는 넣지 않는다.** 요청 하나는 처음 맞는 정책 하나에만 걸린다.
  조회(GET) · preflight는 세지 않는다. 어드민 경로에서는 페이지 초안 생성·편집과 게시·복원은 검증된 운영자 ID의 같은 버킷으로 센다.
  `gateway.rate-limit.admin-page-draft-write`로 한도를 조정하며, IP 계수 설정과 무관하다. 기능 권한은 product-service가 판정한다.
  페이지 이미지 업로드 발급·확정(#75)은 운영자 ID의 `admin-page-image-upload` 버킷으로 따로 센다 — 이미지 한 장이 발급 + 확정 쓰기 2회라
  초안 버킷(분당 12회 · 순간 5회)을 같이 쓰면 연달아 세 장만 올려도 429 가 나고 초안 저장 · 게시까지 막힌다. 한도는 `gateway.rate-limit.admin-page-image-upload`로 조정한다.
  이미지 미리보기 `GET /api/v1/admin/pages/{pageId}/assets/{assetId}`는 조회라 세지 않는다 — 동시 미리보기 상한은 product-service 가 정한다.
  게시 이미지의 익명 조회 `GET /api/v1/pages/{slug}/assets/{assetId}`(#75)도 세지 않는다 — 동시 읽기 · 메모리 상한(바이트 가중 80 MiB, 대기·보유 요청 합 32)은 product-service 가 정하고, 정책 밖 전역 익명 폭주는 #135 결정대로 LB 몫이다(§7-4).
- **비로그인 IP 계수는 `gateway.client-ip.enabled` 로 켜고, 기본은 꺼짐이다.** 끄면 토큰 없는 요청은 세지 않는다(IP 해석 · 해시도 하지 않는다 — #89 이전과 같다).
  - **꺼 둔 이유는 BFF 송신 주소를 신뢰 프록시로 등록하기 전에는 공용 버킷이 생기기 때문이다.** 브라우저는 게이트웨이를 직접 부르지 않고 Next BFF 를 거친다.
    BFF 는 앞단이 정한 클라이언트 IP 한 값을 게이트웨이행 `X-Forwarded-For` 로 덮어쓴다(#134, `frontend/packages/api-client/src/server/proxy.ts`).
    그러나 `GATEWAY_TRUSTED_PROXIES` 가 비어 있으면 게이트웨이는 그 헤더를 무시하고 BFF 의 소켓 주소를 쓰므로 **비로그인 요청 전체가 버킷 하나**가 된다.
    #134 이전에는 access 쿠키가 없고 refresh 쿠키만 있는 회원의 첫 요청도 토큰 없이 나가 공용 버킷에서 401 대신 429 `GATEWAY_006` 을 받을 수 있었다.
    지금 BFF 는 그 경우 먼저 재발급하지만, 신뢰 프록시 설정 전에는 익명 요청이 여전히 공용 버킷을 쓰므로 기본을 끈다.
  - **켜는 전제는 둘이다 (#134).** (1) BFF 는 브라우저가 보낸 `X-Forwarded-For` 를 버리고, 앞단(LB · 호스팅 플랫폼)이 정한 클라이언트 IP
    **한 값으로 게이트웨이행 `X-Forwarded-For` 를 덮어쓴다** — 게이트웨이를 부르는 BFF 의 모든 경로(중계 · 로그인 · 회원가입 · 재발급 · 로그아웃).
    그다음 BFF 의 송신 주소를 `GATEWAY_TRUSTED_PROXIES` 에 넣는다. 브라우저 값을 그대로 넘기면 누구나 버킷을 고르거나 남의 버킷을 소진시킨다.
    (2) BFF 가 access 쿠키는 없고 refresh 쿠키만 있으면 요청 전에 먼저 재발급한다 — 로그인한 회원의 요청이 토큰 없이 와 IP 버킷을 쓰지 않게.
    **켜는 스위치는 `GATEWAY_CLIENT_IP_ENABLED`(기본 `false`)다(#135).** 순서는 dev 먼저 — `GATEWAY_TRUSTED_PROXIES` · `GATEWAY_CLIENT_IP_HASH_KEY`(Vault)를 채운 뒤 켠다.
    운영은 BFF · LB 송신 주소가 정해진 뒤 켠다(배포 환경 결정). 불리언이 아니거나 빈 값이면 기동하지 않는다.
    켰는데 `trusted-proxies` 가 비면 기동 때 WARN 을 한 줄 남긴다(`ClientIpResolver`) — 프록시 없이 직접 받는 배포도 있을 수 있어 기동은 막지 않는다.
  - 켜도 정책은 최소다. 지금은 비로그인 쓰기 API 가 없어 새 경로를 열지 않고, 위 정책을 토큰 없는 요청에도 IP 로 적용하는 것만 한다 —
    대상 API 가 모두 `isAuthenticated()` 라 401 을 노리는 익명 폭주가 서비스에 닿는 양만 줄인다.
    **비로그인으로 쓰는 API(비회원 주문 등)를 만들면 그 경로 · 한도를 `RateLimitPolicy` 에 더한다.** 한 IP 뒤 여러 사용자(회사 · 통신사 NAT)를 고려해 한도를 정한다.
- **클라이언트 IP 는 클라이언트가 바꿀 수 없는 값으로만 정한다** (`ClientIpResolver`).
  - 신뢰 프록시(`gateway.client-ip.trusted-proxies` — `GATEWAY_TRUSTED_PROXIES`, 주소 · CIDR 콤마 목록)가 **비면(기본) `X-Forwarded-For` 를 무시하고 소켓의 원격 주소**를 쓴다.
    BFF · LB 뒤에서 비워 두면 비로그인 요청 전체가 버킷 하나다(위 항목).
  - BFF · LB · CDN 구성(`service-inventory.md` §5)이 정해지면 **우리가 운영하는 BFF · LB 의 송신 주소 대역만** 넣는다. 넣을 수 있는 것은
    **접속 주소를 `X-Forwarded-For` 에 덧붙이는(append) L7 프록시**와 **위 (1) 처럼 브라우저 값을 버리고 한 값으로 덮어쓰는 BFF** 뿐이다. `X-Forwarded-For` 를 덧붙이지 않는 L4 패스스루 LB(맨 오른쪽이 클라이언트가 쓴 값이 된다)나
    `ip:port` 로 붙이는 프록시(주소가 아니라 프록시 주소로 떨어져 한 버킷이 된다)는 넣지 않는다.
  - 공용 CDN 처럼 남도 쓰는 대역을 넣으면 그 안의 누구나 `X-Forwarded-For` 를 정해 버킷을 바꾸거나 남의 버킷을 소진시킨다.
    IPv4 /8 · IPv6 /32 보다 넓은 대역은 기동에서 거부하지만 **이 하한은 오타 · 실수 방지용**이다 — 공용 CDN 대역(예: /13 · /32)을 넣는 위험은 막지 못하므로 우리 프록시 대역만 넣는다.
  - 원격 주소가 신뢰 프록시면 `X-Forwarded-For` 를 **오른쪽부터** 읽어 신뢰 프록시를 건너뛴 첫 주소를 쓴다. 맨 왼쪽은 클라이언트가 마음대로 넣는 값이라 쓰지 않는다.
    헤더가 없거나 · 전부 신뢰 프록시이거나 · 주소가 아닌 값(호스트 이름 · 포트 · 대괄호)을 만나면 프록시 주소를 쓴다(그 프록시 뒤가 한 버킷 — 닫힌 쪽). 이름은 DNS 로 찾지 않는다.
  - 프레임워크가 전달 헤더로 원격 주소를 바꾸지 않게 `server.forward-headers-strategy: none` 을 명시한다(클라우드 플랫폼을 감지하면 Boot 기본값이 바뀐다). `Forwarded`(RFC 7239)는 보지 않는다.
- **IP 는 HMAC-SHA256 으로 바꿔 키에 넣는다** (`ClientIpHasher`, 앞 16바이트 base64url 22자). 키는 `GATEWAY_CLIENT_IP_HASH_KEY`(Vault, base64 32바이트 이상,
  게이트웨이 인스턴스 전부 같은 값) — 키 없는 해시는 IPv4 공간을 전수 대입하면 되돌릴 수 있다. **켤 때만 필수**이고, 켰는데 비었거나 짧거나 풀리지 않으면 기동하지 않는다
  (끈 기본값에서는 비워도 뜬다).
  키를 바꾸면 진행 중인 비로그인 버킷이 새로 시작될 뿐 다른 영향은 없다 — 롤링 배포 중에는 인스턴스마다 키가 달라 한도가 잠시 최대 두 배가 될 수 있다.
  로그에도 IP 원문 대신 HMAC 을 남긴다. **IPv6 는 /64 로 묶어** 센다 — 한 가입자가 보통 /64 를 받아 그 안에서 주소를 바꿔 가며 새 버킷을 얻을 수 있어서다.
  다만 /56 · /48 을 위임받는 가입자는 /64 를 바꿔 가며 버킷을 늘릴 수 있다. 완화 수단일 뿐이며, 익명 쓰기 API 가 생기면 더 넓은 묶음을 검토한다.
- **로그인 · 회원가입 시도 제한은 auth-service 가 맡는다(#66, §12)** — 계정 잠금처럼 회원 상태와 묶여 있어 게이트웨이가 아니라 소유 서비스가 판정한다.
  게이트웨이 정책에 `/api/v1/auth/**` 를 넣지 않는다. 그 시도 제한이 IP 를 쓰게 되면 같은 신뢰 프록시 규칙(이 절)을 따르고, **신뢰 설정을 두 곳으로 가르지 않는다.**
  - Spring Cloud Gateway 의 `spring.cloud.gateway.server.webflux.trusted-proxies` 는 설정하지 않는다. 미설정이면 SCG 가 하류로 가는 `X-Forwarded-*` · `Forwarded` 를 지운다
    (`RemoveXForwardedHeadersFilter` · `RemoveForwardedHeadersFilter`) — 클라이언트가 보낸 값이 서비스에 닿지 않는다.
    **SCG 는 지운 뒤 다시 쓰지도 않는다** — `XForwardedHeadersFilter` 는 소켓 피어가 SCG 신뢰 프록시가 아니면 지우고 끝난다(5.0.3, 게이트웨이 신뢰 프록시
    `gateway.client-ip.trusted-proxies` 와 무관). 그래서 지금 하류 요청에는 `X-Forwarded-*` · `Forwarded` 가 없다 — 실제 Netty 테스트(`ClientSubject*Test`)가 고정한다.
    SCG `x-forwarded` 설정은 건드리지 않는다. 하류가 전달 헤더를 받더라도(설정이 바뀌어 생기더라도) **신뢰하지 않는 정보성 값**이고, 클라이언트 식별은 아래 `X-Client-Subject` 로만 한다.
  - 하류에 넘기는 것은 **IP 원문이 아니라 게이트웨이가 만든 HMAC** 이다(#135) — 하류 서비스에 IP 원문이 들어오지 않아 로그 · Redis 키 규칙(원문 금지, `coding-conventions.md` §9-7)이 단순해지고,
    해시 키를 서비스마다 둘 필요가 없으며, 신뢰 프록시 해석 · IPv6 묶음이 게이트웨이 한 곳에서 끝난다. 원문 IP 를 감사 로그에 넣을지는 #286 에서 정했다 — 넣지 않는다(§11-4 접속기록 범위).

**하류 헤더 계약 — `X-Client-Subject` (#135, `ClientSubjectHeaderFilter`)**

| 항목 | 값 |
|------|----|
| 이름 | `X-Client-Subject` (`ClientSubjectHeaderFilter.HEADER`) |
| 값 | 게이트웨이 HMAC-SHA256 앞 16바이트 base64url(패딩 없음, 22자). IPv6 는 /64 로 묶은 뒤 해시. **비로그인 버킷 키(`ip:<HMAC>`)와 같은 값**(`ClientSubjectResolver`). 불투명 id — 하류는 해석하지 않는다 |
| 언제 | `gateway.client-ip.enabled=true` 이고 클라이언트 IP 를 정할 수 있을 때, 게이트웨이를 지나는 모든 라우트 요청(로그인 요청 포함). 한 개만 싣는다 |
| 위조 | 클라이언트가 보낸 같은 이름 헤더는 게이트웨이가 **늘 지운다** — 꺼져 있어도, 토큰이 있어도, 대소문자가 달라도, 여러 개여도 |
| 하류의 신뢰 | 하류는 값의 출처(게이트웨이 · 사설망 직접 호출)를 구별할 수 없다. 그래서 **인증 · 인가 · 차단의 근거로 쓰지 않고** 남용 완화(시도 계수)에만 쓴다 |
| 직접 호출 | 사설망 직접 호출자는 헤더를 빼 IP 차원을 건너뛰거나, 남의 값을 넣어 그 버킷을 소진시킬 수 있다 — 사설망 전제(§5-1), 호출자 증명은 §9 2단계(§9-9) |
| 로그 | 하류도 값을 로그에 그대로 남기지 않는다(필요하면 앞 8자). Redis 키 id 로는 그대로 쓴다 — 원문이 아니고 id 문자 집합 안이다(`coding-conventions.md` §9-7) |
| 없을 때 | 기존 #66·고객 비밀번호 재설정은 IP 차원을 건너뛴다. 가입 이메일 인증 두 API는 503 `AUTH_081`이다(§10-1) |

- **이 표를 #66(auth 로그인 · 가입 시도 제한의 IP 차원)이 읽는다.** 행을 바꾸면 #66 쪽 구현 · 문서도 같이 본다.

- 라우트 전역 필터(`GlobalFilter`, HIGHEST+200)다 — 요청 제한(HIGHEST+100) 뒤라 제한에 걸린 요청은 꾸미지 않고, SCG 라우팅이 읽는 요청을 바꾼다. 이 필터는 헤더 값 · IP 원문을 로그에 남기지 않는다.
- 계수를 켜도 신뢰 프록시가 비어 있으면 BFF · LB 뒤의 모든 요청이 같은 값이다(위 "켜는 전제"). 하류는 이 값으로 회원을 막을 때 그 경우를 고려한다(#66).
- 한도를 넘으면 하류로 보내지 않고 **429 `GATEWAY_006`** + `Retry-After`(초, 요청 한 번만큼 버킷이 다시 차는 시간의 근사)로 답한다. CORS 헤더는 실린다(보안 체인 뒤라서).
  프레임워크의 `X-RateLimit-*` 헤더는 내보내지 않는다.
- **Redis 장애 · 응답 없음이면 통과(fail-open)** 한다 — 제한은 남용 완화 수단이라 장애가 쇼핑 장애가 되지 않게 한다(차단 목록 일반 경로와 같은 판단, §7-1).
  `RedisRateLimiter` 는 명령 오류를 스스로 허용으로 바꾸고 남은 토큰을 `-1` 로 알린다 — `RedisBucketRateLimiter` 가 그 신호를 장애로 바꾸고, 응답 없는 명령은
  2초 상한(`GatewayRateLimitFilter.CHECK_TIMEOUT`)이 끊는다. warn 은 1분에 한 번만 남기고, 프레임워크의 요청마다 쌓이는 error 로그는 yml 에서 끈다.
  응답 없는 Redis 에서는 대상 요청마다 최대 약 1~2초 늦어진다(차단 목록 조회와 같다). 장애 동안은 회원 한 명의 쓰기가 제한 없이 서비스에 닿는다.
- 한도는 yml 로만 바꾼다(`requests-per-minute` 는 60 의 약수 또는 배수, `burst` ≥ 1 — 어긋나면 기동하지 않는다). 대상 경로를 바꾸려면 `RateLimitPolicy` 를 고친다.
- **JSON 본문 크기 상한은 이 제한에 없다.** 게이트웨이는 본문을 스트리밍으로 넘기고 Tomcat 의 폼 상한은 JSON 에 걸리지 않는다 — §7-4 (#90) 가 맡는다.
- **회원별 활성 재고 선점 상한은 order-service 가 따로 센다 (#231).** `order-write` 한도만으로는 키를 바꿔 가며 30분(선점 TTL) 동안 약 365건의 선점을 유지할 수 있고,
  게이트웨이 한도는 Redis 장애 때 통과(fail-open)다 — 재고가 적은 상품(맞춤 · 핸드메이드)을 계정 하나로 상시 품절로 만들 수 있다(Denial of Inventory).
  - 주문 생성마다 `order_request` 에서 그 회원이 창(`order.creation.active-request-window`, 기본 30분 — product `stock.reservation.ttl` 과 같게) 안에 움직인
    **다른** 기록 수(이 시도의 기록은 뺀다)를 센다. 상한(`order.creation.max-active-requests-per-member`, 기본 5) 이상이면 **409 `ORDER_022`** 다.
    두 번 센다 — 원격 호출(SKU 조회 · 배송비 견적) 전에 한 번(빠른 거절), 기록을 잡은 뒤 · 재고 선점 전에 한 번(확정 판정, 거절하면 lease 를 끝낸다).
  - 주문이 아니라 요청 기록으로 센다 — 저장 실패로 주문 없이 남은 선점까지 들어간다. 상태(처리 중 · 완료)와 무관하다.
  - 429 가 아니라 409 다 — FE 는 429 를 "반영됐을 수 있으니 같은 키로 재시도" 로 다루는데(`frontend/apps/storefront/src/lib/checkout/order.ts`), 이 거절은 아무것도 쓰지 않은 종결이다. 다른 업무 거절과 같이 409 로 두어 FE 가 "이 시도는 끝" 으로 읽게 한다.
  - **같은 키 재시도는 자기 기록을 빼고 센다** — 창 안의 재시도(인수)는 이미 센 시도라 막히지 않는다. 완료 재생은 선점을 만들지 않아 세지 않는다.
    창 밖의 휴면 기록(실패로 lease 만 끝난 처리 중 기록)을 이어받으면 새 시도와 똑같이 센다 — 실패한 키를 모아 두었다가 한꺼번에 이어받아 상한을 넘는 경로를 막는다.
  - **창은 만든 시각이 아니라 마지막 활동 시각(`updated_at`)이다** — 삽입 · 이어받기 · lease 종료 · 완료가 모두 갱신한다. 만든 시각으로 세면 이어받은 휴면 기록이
    창에 다시 들어오지 않아, 휴면 기록 K 개를 한꺼번에 이어받으면 서로를 보지 못하고 모두 통과한다(#426 보안 검토). 인덱스는 `idx_order_request_member_id_updated_at`.
  - **동시 요청으로 넘치지 않는다** — 기록은 짧은 트랜잭션으로 먼저 커밋되고, 잡은 뒤의 확정 판정은 그 뒤에 센다. 그래서 동시에 들어온 새 키(또는 이어받은 휴면 기록)
    둘 중 늦게 센 쪽은 반드시 먼저 넣거나 이어받은 쪽을 본다. 게이트웨이 한도가 fail-open 이어도 시도 수는 상한을 넘지 않는다.
    대신 한꺼번에 몰린 시도들은 서로를 세어 함께 거절될 수 있다(남용 패턴에서만 생긴다).
  - **재고를 실제로 묶지 않은 시도도 창 안이면 센다** — 기록을 넣은 뒤 재고 부족 등으로 거절된 시도, 이미 결제해 선점이 확정된 주문도 들어간다(주문 상태를 보지 않고 요청 기록만 센다).
    짧은 시간에 여러 번 따로 결제하거나 재고 부족을 거듭 받은 고객은 창이 지나야 새로 주문할 수 있다. 그래서 문구는 "주문 시도가 너무 많습니다" 로 상태에 중립이고,
    기본값 5 는 이를 고려한 값이다. 결제 대기만 정확히 세려면 주문 상태를 함께 봐야 해 인덱스 설계가 달라진다 — 운영에서 오탐이 보이면 그때 정한다.
  - **수량 축은 상품 수량 상한이 묶는다 (#426 · #436, `order-flow-guide.md` §2-3).** 시도 수만 묶으면 시도 하나로 재고를 다 잡을 수 있다 — 상품 상한이 비어 있으면
    엔진 기본값(10)을 쓰고, 주문 생성은 그 회원의 진행 중 시도(요청 기록의 상품별 수량, lease 가 살아 있는 것) · 결제 대기 주문 수량을 더한다.
    시도 수와 같은 "기록 먼저 커밋 → 그 뒤 세기" 순서로 기록을 잡은 뒤 · 선점 전에 다시 판정하므로, 새 키로 동시에 몰아도 한 회원이 한 상품에 쥐는 선점은 상품 상한을 넘지 않는다.
    남는 넘침은 **선점 뒤 실패 잔여** — 저장 실패 · 선점 결과 불명(UNKNOWN) · lease 를 넘긴 선점 — 뿐이다. 실패한 시도는 lease 를 끝내 세지 않지만 그 선점은 TTL 까지 남는다.
    #231 시도 상한으로 유계다. 전제는 "원격 호출 타임아웃 합 + 저장 timeout < `order.creation.processing-lease`" 이고, 완료는 lease 가
    `order.creation.completion-margin`(기본 10초) 넘게 남았을 때만 해 완료 커밋이 lease 끝 뒤로 밀려 계수에서 빠지는 틈을 막는다.
    저장 실패를 일부러 만드는 제어 문자 입력은 400 `ORDER_143` 으로 막는다. 계정을 여러 개 만드는 것은 막지 못한다(계정당 상한).

**하류 헤더 계약 — `X-Visit-Country` (#226, `VisitCountryHeaderFilter`)**

| 항목 | 값 |
|------|----|
| 이름 | `X-Visit-Country` (`VisitCountryHeaderFilter.HEADER`) |
| 값 | ISO 3166-1 alpha-2 대문자 코드(`Locale.getISOCountries()` 안). 목록 밖 조회 결과는 싣지 않는다 |
| 언제 | `gateway.visit-country.enabled=true` 이고 `POST /api/v1/analytics/events` 의 **동의한 유입**(`PAGE_VIEW` · `landing=true` · `consent=true`)이며 신뢰 프록시 뒤에서 **확인한 공인 방문자 주소**의 국가를 찾았을 때. 한 개만 싣는다 |
| 위조 | 외부가 보낸 같은 이름 헤더는 게이트웨이가 **늘 지운다** — 모든 라우트에서, 꺼져 있어도, 대소문자가 달라도, 여러 개여도 |
| 하류의 신뢰 | **통계 전용**이다. 출처를 요청마다 증명하지 않고 배포 단위로 확인하므로 사설망 직접 호출 값은 구별할 수 없다(§5-1). **인증 · 인가 · 차단 · 가격 · 배송 판단의 근거로 쓰지 않는다**. operations-service 는 기본적으로 읽지 않으며, 읽는 조건의 정본은 [visit-analytics.md](visit-analytics.md#국가-집계-쓰기-경로) 다 |
| 전파 | internal 호출로 넘기지 않는다 — Feign 에 싣지 않고 internal 핸들러에서 읽지 않는다 (`X-Client-Subject` 와 같다, §5-1) |
| 로그 | 남기지 않는다. 게이트웨이는 방문자 주소와 국가 코드를 로그 · exchange 속성 · MDC · 메트릭에 넣지 않고, 하류도 헤더 값을 로그에 쓰지 않는다. 조회 라이브러리의 예외 메시지에 주소가 들어 있어 예외는 클래스 이름만 남긴다 |
| 없을 때 | 하류는 국가 미확인으로 센다 (꺼짐 · 주소 미확인 · 데이터 없음 · 조회 실패) |

- **방문자 주소는 버킷 주소와 다르게 정한다.** 버킷은 소켓 피어 · 프록시 대체값도 쓰지만, 국가는 `X-Forwarded-For` 에서 신뢰 프록시가 아닌 첫 주소로 확인한 값만 쓴다
  (`ClientIpResolver.resolveVerifiedVisitor`). 그래서 `gateway.client-ip.enabled` 와 `trusted-proxies` 를 먼저 채운다 — 빠뜨리고 켜면 기동 때 WARN 한 줄을 남기고 모두 국가 미확인이다.
- 라우트 전역 필터(HIGHEST+210)다 — 요청 제한(HIGHEST+100)과 `X-Client-Subject`(HIGHEST+200) 뒤라 429 · 503 으로 끊긴 요청은 본문을 읽지도 조회하지도 않는다.
  조건이 맞을 때만 본문(§7-4 가 1KiB 로 묶은 것)을 읽고 같은 바이트를 다시 보낸다. 받는 시간은 `gateway.request-body.body-read-timeout` 을 넘으면 §7-4 와 같은 408 이다 —
  이 기능을 켜면 수집 API 는 `Content-Length` 본문에도 이 상한이 걸린다.
- **설정 형식이 틀리면 기동하지 않고, 파일 상태가 나쁘면 기동한다.** 켰는데 `database-path` 가 비었거나 풀리지 않았거나 상대 경로이거나, 기간 · 크기가 0 이하면 기동을 거부한다.
  파일 없음 · 읽기 불가 · 손상 · 32MB 초과 · 만료(빌드 후 45일) · 미래 빌드 시각 · 조회 예외는 국가 미확인일 뿐이고 헬스에도 넣지 않는다. 상태가 바뀔 때 한 줄, 나쁜 상태가 이어지면 1시간마다 WARN 한 줄로 알린다.
- MMDB 파일을 메모리로 읽어 조회하고 주소를 밖으로 보내지 않는다. 5분마다 파일이 바뀌었는지 보고 검증을 통과한 새 파일로 바꾼다 — 불량이면 이전 파일을 만료까지 쓴다.
  검증은 고르게 퍼진 고정 주소 1,024개(IPv4 768 · IPv6 `2000::/3` 256, IPv4 전용 파일은 768개)를 조회해 본다. 파일의 네트워크를 순회하지 않는 것은 1KB 가 안 되는
  조작된 트리로도 순회가 끝나지 않기 때문이다. 표본에서 예외가 나거나, 레코드는 있는데 국가 자리(`record-path`, 기본 `country.iso_code`)에 ISO 코드가 하나도 없거나,
  빌드 시각이 지금보다 1일 넘게 앞서면 불량이다. 표본에 레코드가 아예 없는 좁은 대역 파일은 쓰되 `no sampled address has a record` WARN 한 줄로 알린다.
  파일 교체 · 마운트는 `deploy-guide.md` §4-1 이다.

### 7-4. 요청 본문 크기 상한 (#90)

서비스(Tomcat)의 `server.tomcat.max-http-form-post-size` 는 폼에만 걸리고 JSON 에는 걸리지 않는다. 요청 수 제한만으로는 한 요청에 큰 본문을 싣는 남용을 막지 못해
게이트웨이가 하류로 넘기기 전에 끊는다(`GatewayRequestBodySizeFilter`). 서비스 쪽 상한은 두지 않는다 — 게이트웨이를 거치지 않는 요청은 사설망 전제(§5-1)가 막는다.

| 설정 (`gateway.request-body.*`) | 기본 | 넘으면 | 근거 |
|--------------------------------|------|--------|------|
| `max-size` | 2MB | 413 `GATEWAY_007` | 가장 큰 정상 요청인 장바구니 병합(50줄 × 입력 20개 × 500자)이 한글 UTF-8 로 약 1.5MB 다. 이 검증 한도를 키우면 상한도 같이 본다 |
| `buffering-budget` | 32MB | 411 `GATEWAY_004` | chunked 본문을 동시에 모으는 총량 — 상한 2MB 면 동시 16개 |
| `body-read-timeout` | 10초 | 408 `GATEWAY_004` | chunked 본문을 다 받기까지의 시간. 방문 국가 판정을 켠 수집 API 는 모든 본문에 걸린다(§7-3) |
| `discard-max-size` | 4MB (`max-size` 이상 100MB 이하) | 배출하지 않고 바로 끊음 | 상한을 넘은 본문을 413 전에 읽어 버리는 전체 크기 상한 (#145) — Tomcat `maxSwallowSize` 와 같은 역할 |
| `discard-timeout` | 5초 (0 초과 60초 이하) | 그때 413 을 쓰고 끊음 | 배출에 쓰는 시간 상한 (chunked 는 상한을 넘은 때부터 세되 `body-read-timeout` 을 넘지 않는다) |

- **판정 순서** — chunked 인지 먼저 본다. `Content-Length` 와 chunked 가 함께 오면 chunked 가 경계를 정하므로(RFC 9112 §6.3) 길이를 믿지 않고 실제 바이트를 센다
  (하위 계층이 이때 `Content-Length` 를 지우는지에 기대지 않는다). chunked 가 아닐 때만 `Content-Length` 로 정한다.
- **`Content-Length` 가 있으면** 그 값만 보고 정한다. 넘으면 **413 `GATEWAY_007`** 로 끊는다 — 하류에는 넘기지 않고, 413 전에 본문을 버리는 방식은 아래 "큰 본문 거절 시 클라이언트가 받는 것" 이다.
- **chunked 면** 상한까지만 메모리에 모은다. 넘으면 버리고 413, 넘지 않으면 모은 본문을 `Content-Length` 와 함께 넘긴다(`Transfer-Encoding` 은 지운다).
  스트리밍으로 세면서 넘기지 않는다 — 그러면 상한을 넘기 전까지의 앞부분이 이미 서비스에 닿는다. **두 경우 모두 하류에는 한 바이트도 가지 않는다.**
- **둘 다 없으면** HTTP/1.1 에서 본문이 없는 요청이다(RFC 9112 §6.3). 모으지 않고 헤더도 바꾸지 않는다. **HTTP/2 를 켜면 길이 없는 본문이 생기므로 이 판단을 다시 본다**(지금은 켜지 않았다).
- **천천히 보내는 공격(slowloris)** — 인증 없는 연결 여러 개가 chunked 본문을 상한 직전까지 천천히 보내 메모리를 채우지 못하게, 동시에 모으는 총량(넘으면 411 — `Content-Length` 를 붙여 다시 보내라)과
  수신 시간(넘으면 408)을 함께 건다. chunked 본문은 조각마다 배열을 두지 않고 하나의 연속 배열에 이어 쓴다(두 배씩 늘리되 상한에서 멈춘다) —
  1바이트 청크로 보내도 요청당 상주 메모리는 상한 이하이고 늘리는 순간에만 상한의 2배 미만이다. 그래서 chunked 로 쓸 수 있는 메모리는 총량 × 2배 미만이 상한이다.
  하류로 넘길 때 다시 복사하지 않는다.
  정상 클라이언트(브라우저 fetch · BFF)는 `Content-Length` 를 보내 이 경로를 타지 않는다.
- **업로드 특례를 전역으로 두지 않는다.** `Content-Type: multipart/form-data` 만 바꿔 상한을 올릴 수 없게 한다.
  상품 이미지는 presigned PUT 으로 브라우저가 스토리지에 직접 올린다(#9 D1) — 게이트웨이를 지나지 않아 라우트 예외가 없다.
  교차 출처 허용은 버킷 CORS 가 맡는다(`bootstrap-conventions.md` Storage).
- 요청 가드 바로 뒤, CORS · 보안 체인보다 앞이다 — 큰 본문은 토큰 검증 전에 끊는다. 그래서 이 거절에는 CORS 헤더가 없다(요청 가드의 400 · 405 와 같다). BFF 는 서버에서 부르므로 영향이 없다.
- **큰 본문 거절 시 클라이언트가 받는 것 (#145).** 거절 응답은 `Connection: close` 로 닫는다. Reactor Netty 는 응답을 다 쓰자마자 채널을 닫는데,
  아직 들어오는 본문이 수신 버퍼에 남아 있으면 커널이 FIN 대신 RST 를 보내 클라이언트는 413 대신 연결 리셋(`PrematureCloseException` 등)을 본다 — BFF 는 이것을 `BFF_002` 503 으로 바꾼다.
  - 그래서 전체 본문이 `discard-max-size` 이하면 `discard-timeout` 안에서 끝까지 읽어 버린 뒤(받는 즉시 해제 — 메모리를 잡지 않는다) 413 을 쓴다.
    **이 범위의 클라이언트는 항상 413 `GATEWAY_007` 을 받는다.** 응답을 먼저 쓰고 배출하는 방식은 Reactor Netty 가 응답 직후 채널을 닫아 효과가 없다.
  - chunked 는 상한을 넘는 순간 모은 본문을 버리고 동시 수신 총량(`buffering-budget`) 자리를 바로 돌려준 뒤 같은 상한까지 세기만 한다 — 배출 중인 연결이 총량을 잡아 다른 요청을 411 로 막지 않게.
    배출 시간은 상한을 넘은 때부터 세지만, 요청 전체에 걸린 `body-read-timeout` 이 먼저 끝나면 배출도 거기서 잘린다 — 이미 상한을 넘었으므로 그때도 408 이 아니라 413 이다.
  - `discard-max-size` 를 넘거나 배출 시간이 지나면 바로 끊는다 — 남용 쪽이므로 **클라이언트는 413 을 읽거나 연결 오류를 본다(타이밍에 달렸다).** 하류에는 어느 쪽이든 닿지 않는다.
  - `Expect: 100-continue` 요청은 배출하지 않는다(본문을 구독하면 100 이 나간다) — 본문이 오기 전에 413 으로 끝난다.
    `Expect` 값 중 하나라도 100-continue 면(대소문자 무시) 그렇게 본다 — Reactor Netty 가 100 을 보낼지 정하는 판정과 맞춘다.
  - 배출 중 클라이언트가 끊어 읽기가 실패하면 413 을 쓰지 못해도 오류로 올리지 않는다(debug 로그만).
  - 배출 중인 연결은 최대 `discard-timeout` · `discard-max-size` 만큼 대역폭을 쓰지만 메모리는 잡지 않는다. 느린 연결 수 자체의 상한은 LB 의 몫이다(아래).
  - 상한(`max-size`)을 올리면 `discard-max-size` 도 함께 본다.
- 413 · 408 · 411 처리는 본문을 모으는 단계에만 건다 — 하류(코덱 등)에서 난 같은 종류의 오류를 이 코드로 바꾸지 않는다.
- 상한과 배출 상한은 100MB 이하, 총량과 배출 상한은 상한 이상, 수신 시간은 0 초과, 배출 시간은 0 초과 60초 이하여야 한다(어긋나면 기동하지 않는다).
- **정책 밖 전역 익명 요청 폭주는 LB 에서 막는다(#135 결정).** 게이트웨이 IP 단위 제한은 기본 꺼짐이고, 켜도 `RateLimitPolicy` 의 쓰기 경로만 센다(§7-3).
  조회 · `/api/v1/auth/**` 를 포함한 경로 전체의 익명 폭주와 느린 연결 수는 앞단 LB(L7 rate limit · WAF · 연결 수 상한)가 맡고, 게이트웨이 정책은 더하지 않는다.
  로그인 · 회원가입 시도는 auth 의 이메일 카운터와 `X-Client-Subject` IP 차원(#66, §7-3 하류 헤더 계약)이 맡는다.
  LB 설정은 배포 환경(`service-inventory.md` §5)이 정해질 때 함께 정한다.

## 8. 로그

- JWT 원문 · 키 · 예외 메시지(토큰 조각이 섞일 수 있다)를 남기지 않는다. 남기는 것은 코드 · 경로 · 예외 타입, 로그인한 요청이면 memberId · jti 다.
- `IssuedAccessToken` 과 `JwtIssuanceProperties` 의 `toString()` 은 토큰 · 개인키를 가린다. `InternalTokenProperties` 의 `toString()` 은 비밀을 가린다.
- 서비스 인증 실패(007)와 서비스의 허용 목록 거부(005)는 **warn** 이다 — 정상 배포에서는 일어나지 않고 키 · 설정 실수나 사설망 안의 위조를 드러낸다.
  거부 로그에는 호출 서비스 · jti 를 남긴다. 서비스 토큰 원문 · 비밀 · 비밀에서 계산한 값(지문)은 남기지 않는다.
- internal 체인의 006 은 **error** 다 — 서비스 토큰 검증은 메모리의 비밀만 써서 저장소 장애가 있을 수 없다. 나면 서버 결함 신호다(사용자 체인의 006 은 warn).
- 보안 거부 로그의 경로는 **앞 세 구간만** 남기고 나머지를 가린다 — `/internal/v1/orders/4611686018427387904` → `/internal/v1/orders/…`.
  internal · 고객 경로에 주문번호 같은 식별자가 들어가기 때문이다. 구현은 common-core `LogPathMask` 이고 `SecurityErrorResponder#maskPath` · 게이트웨이가 같이 쓴다 — 남기는 구간의 `;` 도 `;…` 다(#291).
- 게이트웨이의 거부 로그 수준은 서비스와 같다 — 001 · 002 · 003 · 004 는 debug, 006 은 warn, 로그인한 회원의 005 는 info(memberId · jti).
- **차단 목록 fail-open 통과 로그**(§7-1)는 warn 이지만 **1분에 한 번만** warn 이고 나머지는 debug 다 — 장애 동안 토큰 붙은 요청마다 warn 을 쓰면 로그가 폭주한다.
  jti · 메서드 · 마스킹 경로 · 예외 타입만 남긴다(`revocation list unavailable, token passed (fail-open)`). 어드민 경로의 006 은 응답 로그(warn)로 남는다.
- **auth 토큰 저장소(Redis) 장애 로그**(§2-3 · 503 `AUTH_013`)도 **1분에 한 번만** warn 이고 나머지는 debug 다(#234) — 로그인 · 가입 · 재발급 · 로그아웃이 모두
  Redis 를 불러 장애 동안 요청 하나가 warn 한 줄이 되기 때문이다. refresh 토큰 · 차단 목록 쓰기 · 시도 계수 세 어댑터가 `TokenStoreRedisSupport` 빈 하나를
  같이 써서 간격을 공유한다(같은 Redis 의 공통 장애라 어댑터별로 세지 않는다). 간격은 CAS 로 잡아 동시에 실패해도 간격당 warn 은 한 건이다.
  예외 타입만 남긴다 — warn `token store unavailable: <예외 타입>, nextWarnIn=PT1M`, debug `token store unavailable: <예외 타입>`.
  예외 메시지 · 키 · 이메일 · 지문은 어느 레벨에도 남기지 않는다(메시지에 키가 섞일 수 있다).

## 9. 서비스 간 인증 (internal API, 1단계)

결정은 #43(2026-10-16), 구현은 #51 이다. internal API(`/internal/v1/**`)는 **서비스 토큰**이 있어야 열리고, 엔드포인트마다 허용 호출자를 403 으로 강제한다.

### 9-1. 방식

- 서비스 전부가 **같은 HS256 비밀**(`INTERNAL_JWT_SECRET`)로 짧은 서비스 토큰에 서명하고, 받는 쪽이 같은 비밀로 검증한다. Nimbus(security-core)를 그대로 쓴다.
- auth-service 가 서비스 토큰을 발급하는 방식은 쓰지 않는다 — auth 가 멈추면 주문까지 막힌다. mTLS 를 직접 운영하는 방식도 쓰지 않는다 — 인증서 만료 관리 부담.
- 게이트웨이는 internal API 를 부르지도 받지도 않으므로 비밀을 갖지 않는다.

### 9-2. 토큰 형식

| 자리 | 값 | 받는 쪽 검증 (`InternalTokenDecoderFactory`) |
|------|----|------------------------------------------|
| `alg` | `HS256` | HS256 만. RS256 사용자 access 토큰 · `alg=none` · 같은 비밀의 HS384/HS512 는 서명 단계에서 거부 |
| `typ` | `svc+jwt` | 같은 값(또는 `application/svc+jwt`)만. 없거나 `JWT` · `at+jwt` 면 거부 — access 토큰과 서로 섞이지 않는다 |
| `kid` | 없음 | 현재 · 이전 비밀을 모두 시도한다. 비밀에서 계산한 값을 헤더에 싣지 않는다 |
| `iss` | 호출 서비스 ID (`order-service`) | 있어야 하고 서비스 ID 모양(소문자 kebab)이어야 한다. 권한 `SERVICE_<iss>` 가 된다 |
| `aud` | 대상 서비스 ID (`product-service`) | **받는 서비스의 ID 가 들어 있어야 한다.** 다른 서비스로 가는 토큰을 쓸 수 없다 |
| `iat` · `exp` | 발급 시각 · +60초 (`security.internal.token-ttl`) | 둘 다 있어야 한다. 만료 · `iat` 가 미래인지는 시계 오차 **30초**로 판정, 수명(`exp − iat`)은 **5분 이하** |
| `jti` | 요청마다 새 UUID | 있어야 한다. 재사용 검사는 하지 않는다 (§9-8) |

- 서비스 ID 는 Eureka 서비스 ID = `spring.application.name` 이다. 호출 쪽 `aud` 는 Feign 대상 이름에서 오므로 받는 쪽의 `spring.application.name` 과 같아야 한다.
- 수명 상한은 발급 설정과 무관하게 받는 쪽이 건다 — 비밀을 가진 쪽이 `exp` 를 멀리 잡아 서명해도 받지 않는다.

### 9-3. 받는 쪽 — internal 체인

`InternalResourceServerConfigurer`(서비스 `*BeansConfig` 가 import)가 `securityMatcher("/internal/**")` 전용 체인을 만든다.

- 사용자 체인보다 **앞 순서**(`@Order(HIGHEST_PRECEDENCE)`)다. 사용자 체인은 모든 요청에 걸리므로 마지막이어야 한다 — 뒤집히면 Spring Security 가 기동을 멈춘다.
- 모든 요청이 인증을 요구한다(`anyRequest().authenticated()`). 매핑 없는 internal 경로도 인증부터 한다.
- 인증 실패는 전부 **401 · `SECURITY_007`**, 허용 목록 거부는 **403 · `SECURITY_005`**, 검증 중 시스템 오류만 503 · 006 이다. 봉투는 사용자 체인과 같다(`SecurityErrorEnvelope`).
  006 은 메모리 비밀만 쓰는 검증에서 나므로 서버 결함 신호로 보고 error 로그를 남긴다(§8). Bearer 필터의 실패 처리기는 다시 던지지 않는다 — 봉투 없는 500 이 되지 않게.
- STATELESS. CSRF · 폼 로그인 · Basic · 로그아웃 · CORS · 요청 캐시를 끈다.
- 디코더는 체인 안에서만 만든다. **두 번째 `JwtDecoder` 빈을 두지 않는다** — 사용자 체인의 `accessTokenDecoder` 주입과 Boot 자동설정이 빈 하나를 전제로 한다.
- 사용자 체인은 `/internal/**` 을 `denyAll` 한다(§5-1). 이 Configurer 를 빠뜨려도 internal 이 열리지 않고 001 · 005 로 닫힌다. 거꾸로 이 Configurer 만 import 하면
  `ResourceServerSecurityConfigurer` 를 함께 가져온다 — internal 밖의 경로가 체인 없이 열리지 않게.
- 서비스 토큰은 사용자 체인의 RS256 디코더를 통과하지 못한다 — `/api/**` 에 서비스 토큰을 보내면 003 이다.

### 9-4. 호출자 허용 목록 (필수)

internal 컨트롤러의 **모든 핸들러 메서드**에 허용 호출자를 선언한다. 체인은 "서비스 토큰이 있다" 까지만 보므로, 선언이 없으면 어느 서비스나 부를 수 있다.

```java
@PreAuthorize("hasAuthority('SERVICE_order-service')")
@PostMapping("/internal/v1/stock-reservations")
public ResponseEntity<Response<StockReservationResponse>> reserve(@RequestBody @Valid StockReservationRequest request) {
    return ResponseEntity.ok().body(Response.success(stockInternalUseCase.reserve(request.toCommand())));
}
```

- 여럿이면 `hasAnyAuthority('SERVICE_order-service', 'SERVICE_payment-service')`. `isAuthenticated()` · `permitAll()` 은 쓰지 않는다.
- 호출 서비스가 필요하면 `@AuthenticationPrincipal ServicePrincipal caller` 로 받는다(`caller.serviceId()`). application 계층으로 넘기지 않는다.
- 사용자 식별이 필요하면 memberId 를 요청 본문 · 파라미터로 받는다 — 호출 서비스가 사용자 JWT 로 이미 검증한 값이다. 사용자 토큰은 internal 로 오지 않는다.
- **빠뜨린 메서드는 서비스 인가 스모크가 잡는다**(§9-10) — 서비스의 실제 MVC 매핑을 모두 돌며, `/internal/` 핸들러의 `@PreAuthorize`(메서드, 없으면 클래스) 식이
  서비스 권한만 나열한 `hasAuthority('SERVICE_…')` · `hasAnyAuthority('SERVICE_…', ...)` 그 자체인지 본다. `or isAuthenticated()` 처럼 넓힌 식도 실패다.
  ArchUnit(§9-11)은 패키지 기준으로 같은 식을 보고, 정적 규칙(전역 `RequestInterceptor` · `Capability` 빈, `RequestContextHolder` 로 사용자 토큰 꺼내기)을 맡는다.
- **1단계에서 호출자는 "선언" 이다.** 비밀이 하나라 비밀을 가진 서비스는 어느 `iss` 로도 서명할 수 있다. 허용 목록은 설정 실수 · 버그로 엉뚱한 서비스가
  부르는 것을 막고, 2단계(§9-9)에서 같은 선언이 "증명" 이 된다.
- **상태를 바꾸는 internal 은 호출자를 하나로 좁힌다.** order-service 의 허용 호출자 목록 (호출 관계의 정본은 `service-inventory.md` §2):

  | 엔드포인트 | 허용 호출자 | 비고 |
  |------------|-------------|------|
  | `GET /internal/v1/orders/{orderId}/payment-summary` | `SERVICE_payment-service` | 읽기, memberId 로 소유 확인 (#14) |
  | `GET /internal/v1/outbox-observations/ready` | `SERVICE_operations-service` | 읽기, 주문 서비스의 발행 가능 미발행 건수·최소시각·관측시각만 반환, `no-store` (#477) |
  | `GET /internal/v1/order-payments/{paymentId}` | `SERVICE_payment-service` | 저장된 최초 반영 결과 읽기, 회원 필터 없음 (#308 C1a). 현재 주문 상태 · 복원 진행 정보는 내리지 않는다 |
  | `POST /internal/v1/orders/{orderId}/shipment` | `SERVICE_delivery-service` | 주문 상태 `SHIPPING` 전이 (#18) |
  | `POST /internal/v1/orders/{orderId}/delivery-completion` | `SERVICE_delivery-service` | 주문 상태 `DELIVERED` 전이 (#18) |
  | `GET /internal/v1/payment-restorations/observation` | `SERVICE_operations-service` | 읽기, 재고 복원 대기 · HELD 건수 · 최소 등록시각 · 관측시각만 반환. 주문 · 결제 아이디 없음, `no-store` (#808) |
  | `GET /internal/v1/claim-refund-recordings/observation` | `SERVICE_operations-service` | 읽기, 환불 기록 연속 실패 클레임 수 · 최소 첫 실패 시각 · 관측시각 · 기준 횟수만 반환. 클레임 · 주문 아이디 없음, `no-store` (#727) |
  | `GET /internal/v1/manual-refund-reconciliations/observation` | `SERVICE_operations-service` | 읽기, 확정된 수동 환불 대사 세 분류별 건수 · 최초 관측 최소시각, 조회 시각 · 커서 세대. 개별 식별자 없음, `no-store` (#910 C1) |
  | `GET /internal/v1/orders/sales-summary` | `SERVICE_operations-service` | 읽기, 최대 31일 결제 승인 코호트의 통화 · 배송 범위별 매출 · 환불 · 클레임 주문 수와 상품별 항목 합만 반환. 주문 · 회원 아이디 · 고객 정보 없음, `no-store` (#220) |
  | `GET /internal/v1/orders/sales-lines` | `SERVICE_operations-service` | 읽기, 승인 주문·라인·확정 환불 원자료 및 재입고 근거 상태. 회원·주소·결제키·관리자 원문 제외, `no-store` (#362 B) |
  | `POST /internal/v1/orders/contribution-cohort-observations/query` | `SERVICE_operations-service` | 읽기, 단일 주문 관측으로 PAID 주문·라인·기록 환불과 결제별 최초 판정 제공. 각각 최대 1,000건, 고객 정보·결제키 제외, `no-store` (#362) |
  | `GET /internal/v1/claims/unresolved-return-review-candidates` | `SERVICE_operations-service` | 읽기, 최대 31일 접수 범위의 미처리 반품 클레임 · 주문 아이디(문자열) · 상태 · 접수 · 승인 시각 · 시도 횟수 · 다음 시각 최대 50건과 잘림 여부. 고객 정보 · 금액 · 실패 원문 없음, `no-store` (#224) |
  | `GET /internal/v1/claims/repeated-cancellation-members` | `SERVICE_operations-service` | 읽기, 최대 31일 접수 범위에서 서로 다른 주문을 하한 이상 결제 후 취소 접수한 회원 아이디(문자열) · 취소 주문 수 · 마지막 접수 시각 최대 50명과 잘림 여부. 고객 정보 · 주문 아이디 · 금액 · 사유 원문 없음, `no-store` (#224) |
  | `GET /internal/v1/orders/high-value-review-candidates` | `SERVICE_operations-service` | 읽기, 최대 31일 주문 생성 범위에서 결제 금액이 통화별 하한 이상인 출고 전 주문 아이디(문자열) · 주문 생성 시각 최대 50건과 잘림 여부. 금액 · 통화 · 회원 · 고객 정보 없음, `no-store` (#224) |
  | `GET /internal/v1/orders/shared-shipping-address-groups` | `SERVICE_operations-service` | 읽기, 최대 31일 주문 생성 범위에서 서로 다른 회원이 하한(3~100) 이상 함께 쓴 배송지의 대표 주문 아이디(문자열) · 회원 수 · 마지막 주문 시각 최대 500건과 잘림 여부. 배송지 · 받는 분 · 회원 아이디와 그 파생값 없음(비교는 DB 질의 안에서만), `no-store` (#224) |
  | `GET /internal/v1/members/{memberId}/order-observation` | `SERVICE_auth-service` | 읽기, 한 회원의 주문 상태별 · 클레임 유형 · 상태 · 환불 실패 분류별 건수와 관측시각만 반환. 아이디 · 금액 · 고객 정보 · 실패 코드 원문 없음, 판정 없음, `no-store` (#884 BE-2) — 호출 연결은 §9-9c (BE-3a) |
  | `GET /internal/v1/orders/picking-snapshots?orderIds=` | `SERVICE_delivery-service` | 읽기, 피킹용 주문 스냅숏(상태 · 국가 코드 · 항목 SKU · 수량 · 제작 여부) 최대 20건. 받는 분 · 연락처 · 주소는 SELECT 하지 않는다 (#363) |

  출고 · 배송 완료는 회원 소유를 보지 않는 운영 흐름 명령이라 delivery-service 외 서비스(payment 포함)는 403 이다. 컨트롤러 테스트가 경로마다 허용 · 거부 호출자를 본다.

  auth-service의 운영자 알림 수신자 조회:

  | 엔드포인트 | 허용 호출자 | 비고 |
  |------------|-------------|------|
  | `GET /internal/v1/admin-notification-recipients` | `SERVICE_operations-service` | 읽기, 활성 대표 관리자 ID만 반환. 선택 `authority`는 `AdminPermission` 이름으로 같은 계정 집합을 필터링한다 (#860). |
  | `GET /internal/v1/operator-notification-recipients` | `SERVICE_operations-service` | 읽기, 필수 `authority`(업무 조회 허용 목록의 `AdminPermission` 이름, 목록 밖은 400 `AUTH_198`)를 역할표에서 가진 활성 운영자(ADMIN · OWNER · MANAGER · STAFF 중) ID만 반환. 역할 · 개인정보 없음 (#224) |

  `authority`는 수신자 조건이다. 요청의 호출 권한은 서비스 토큰과 메서드 허용 목록에서 확인한다.
  계정의 활성 여부는 `deactivatedAt`으로 판단한다. 이슈의 잠금 표현과 달리 현재 계정 모델에 별도 잠금 상태는 없으며, 일시적인 Redis 로그인 시도 제한은 수신자 조건에 포함하지 않는다.

  payment-service 의 허용 호출자 목록:

  | 엔드포인트 | 허용 호출자 | 비고 |
  |------------|-------------|------|
  | `GET /internal/v1/payments/{paymentId}` | `SERVICE_order-service` | 읽기, 회원 필터 없음 — `payment-approved` 진위 재조회 (#308). 결제키 · 멱등 키 · 주문명은 내리지 않는다 |
  | `POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/void` | `SERVICE_order-service` | 쓰기(무환불 봉인), 회원 필터 없음 — 환불 실패 클레임 거절 전 판정 (#691). 결제키 · PG 원문은 내리지 않는다 |
  | `POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/external-refund` | `SERVICE_order-service` | 쓰기(외부 확인 환불 기록 · PG 채널이면 결제 상태 전이), 회원 필터 없음 — 수동 환불 확정 전 PG 검증 (#693). 운영자 · 사유는 받지 않고, 결제키 · PG 원문 · 관측 잔액은 내리지 않는다 |
  | `POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/manual-no-refund` | `SERVICE_order-service` | 쓰기(대조 불가 결제의 수동 무환불 봉인 · 근거 저장), 회원 필터 없음 (#795 — order 호출부는 대표의 '환불 없음' 수동 확정 `ClaimManualNoRefundProcessor` 하나). 운영자 `actorId`(order 가 JWT 로 인증하고 `SETTLEMENT_MANAGE` 로 인가한 값)와 메모(최대 200자)를 받아 근거로 저장한다. 메모 · 행위자는 로그 · 응답 · `toString` 에 남기지 않는다 |
  | `GET /internal/v1/manual-refund-reconciliations/candidates` | `SERVICE_order-service` | 읽기, 클레임·결제 ID와 외부 확인 상태만 반환. `no-store` (#910) |
  | `GET /internal/v1/payments/approved-cohort` | `SERVICE_operations-service` | 읽기, 최대 31일의 정상 승인 참조(주문 · 결제 아이디, 승인 시각, 통화)를 500건씩 커서로 제공. 금액 · 결제키 · 회원 정보 없음, `no-store` (#362) |
  | `GET /internal/v1/payments/approval-summary` | `SERVICE_operations-service` | 읽기, 최대 31일의 정상 승인 건수 · 원금 집계만 반환. 식별자 · 결제키 없음, `no-store` (#550) |
  | `POST /internal/v1/settlements/reconcile` | `SERVICE_operations-service` | 쓰기(정산 거래 · 매출일 · 불일치), 회원 필터 없음, 응답에 결제키 · 식별자 없음, `no-store`, 플래그 `payment.settlement.enabled` 기본 OFF (#219) |
  | `GET /internal/v1/settlements/payment-fees` | `SERVICE_operations-service` | 읽기, 결제 아이디 1~100개의 PG 수수료 · 확정 여부만 반환. 결제키 · PG 주문번호 · 거래키 · 회원 정보 · 정산 금액 원문 없음, `no-store`, 플래그 OFF 면 정산 표를 읽지 않음 (#362) |
  | `GET /internal/v1/outbox-observations/ready` | `SERVICE_operations-service` | 읽기, 발행 가능한 미발행 건수·최소시각·조회 기준시각만 반환. 결제 정보·outbox 본문 없음 (#477 A3a) |
  | `GET /internal/v1/payment-observations/anomalies` | `SERVICE_operations-service` | 읽기, 고정 여섯 후보 건수·최소시각·관측시각만 반환. 원문 결제 정보 없음, DB 실패는 원인 없는 고정 503 (#477 A4a, [계약](payment-observation-guide.md)) |
  | `GET /internal/v1/payment-observations/unknown-candidates` | `SERVICE_operations-service` | 읽기, UNKNOWN 결제의 결제 아이디 · 승인 요청 시작 시각 · 고정 사유 코드만 반환(최대 50건 + 잘림 여부). 결제키 · 금액 · 주문/회원 아이디 · 사유 원문 없음, `no-store`, DB 실패는 원인 없는 고정 503 (#224, [계약](payment-observation-guide.md#결과-미확정-결제-후보-224-p3-1)) |
  | `GET /internal/v1/payment-observations/approval-outcomes` | `SERVICE_operations-service` | 읽기, 최대 24시간의 통화별 실패 · 승인 주문 수와 마지막 실패 시도 시각만 반환. 결제키 · 금액 · 결제/주문/회원 아이디 · 실패 코드 · PG 메시지 없음, `no-store`, DB 실패는 원인 없는 고정 503 (#224, [계약](payment-observation-guide.md#결제-승인-결과-집계-224)) |

  결제 단건 정보는 order-service만, 비식별 승인 집계와 결제별 PG 수수료(결제 아이디 · 수수료 · 확정 여부만, 결제키 없음, #362), 결과 미확정(UNKNOWN) 결제의 아이디 · 승인 요청 시작 시각 · 사유 코드 목록(#224 — 결제 아이디는 PG 주문번호와 같은 값이라 소비자가 로그 · 알림 · 외부 전송에 싣지 않는다)은 operations-service만 읽는다.
  각 허용 호출자 외 서비스는 403이다(`PaymentInternalControllerTest`, `PaymentApprovalSummaryInternalControllerTest`, `SettlementReconcileInternalControllerTest`,
  `SettlementPaymentFeeInternalControllerTest`, `PaymentUnknownCandidateWebTest`).
  정산 대사(#219) · 결제별 수수료(#362)는 operations-service만 부르고, 그 밖의 서비스 토큰은 403, 토큰 없음 · 사용자 토큰은 401 이다 — 컨트롤러 슬라이스 테스트와 `PaymentServiceSecuritySmokeTest` 가 같이 고정한다.

  product-service의 카테고리 · 상세 이미지 내부 API 허용 호출자 목록 (#220, #599, #678):

  | 엔드포인트 | 허용 호출자 | 비고 |
  |------------|-------------|------|
  | `GET /internal/v1/products/categories?ids=` | `SERVICE_operations-service` | 읽기, 상품별 대표 · 최상위 카테고리 아이디 · 이름만(숨김 · 삭제 상품 포함). 가격 · 재고 · 회원 정보 없음, `no-store` (#220 PR2) |
  | `GET /internal/v1/products/categories/existing?ids=` | `SERVICE_operations-service` | 상단 메뉴 게시 검증용. 숨김을 포함해 존재하는 카테고리 ID만 응답, `no-store` (#599) |
  | `GET /internal/v1/products/{productId}/detail-image-sources` | `SERVICE_operations-service` | 읽기, 상품 버전과 본문의 외부 https 이미지 주소 · 해시(최대 100건, 숨긴 상품 포함), `no-store`. 본문 원문 없음. 플래그 `product-detail-image-migration.enabled` 기본 OFF (#678) |
  | `POST /internal/v1/products/{productId}/detail-image-replacement` | `SERVICE_operations-service` | 쓰기(국문 · 영문 본문의 `img[src]`), 버전 불일치 409. 관리 키 `products/migrated/` 만 받고 URL 은 받지 않는다. 응답은 개수와 버전만, `no-store`. 같은 플래그 (#678) |

  그 밖의 서비스 토큰은 403이다. 토큰이 없거나 실제 회원 access 토큰을 보내면 서비스 인증에서 401이다
  (`StoreNavigationCategoryInternalIntegrationTest`). 상품 대표 카테고리 컨트롤러 슬라이스는 이미 인증된 회원 권한의 403도 확인한다
  (`ProductCategoryInternalControllerTest`).
  상세 이미지 두 API 의 원본 주소는 출처 조회의 `source` 필드에만 있다 — 로그 · 오류 메시지 · `toString` · 교체 응답에 원본 주소 · 본문 · 관리 키를 싣지 않는다.
  교체는 행위자가 없는 서비스 호출이라 어드민 감사 대신 상품 아이디 · 버전 · 건수 한 줄을 로그로 남긴다(`ProductDetailImageInternalControllerTest` · `ProductDetailImageReplacementIntegrationTest`).
  승인한 운영자는 operations-service 의 반영 작업 등록 감사(`CAFE24_DETAIL_IMAGE_APPLY_REGISTER`)와 작업 요청자로 남는다. 성공 줄의 대상 `job:{아이디}` 는 등록한 반영 작업이고,
  거절 줄의 대상 `transfer-job:{아이디}` 는 요청에 적힌 취득 작업 아이디다(있는 작업인지는 확인하지 않은 값).

  support-service 의 허용 호출자 목록:

  | 엔드포인트 | 허용 호출자 | 비고 |
  |------------|-------------|------|
  | `GET /internal/v1/support/metrics` | `SERVICE_operations-service` | 읽기, 기간 안 상담 접수 · 이관 · 종료 집계만. 대화 · 회원 아이디 · 메시지 없음, `no-store` (#472) |
  | `GET /internal/v1/support/handoff-observations` | `SERVICE_operations-service` | 읽기, 장기 미수락 대기 대화 아이디(문자열) · 이관 요청 시각 · 대기 시작점과 영업시간 판정만. 회원 · 비회원 · 메시지 · 이관 사유 없음, `no-store` (#471) |

  그 밖의 서비스 토큰은 403, 토큰 없음 · 사용자 토큰은 401 이다(`ConversationMetricsInternalControllerTest`, `ConversationHandoffObservationInternalControllerTest`).
  파라미터 검증(400)이 권한 판정보다 먼저다(metrics 와 같은 순서) — 인자 바인딩 · 메서드 검증은 `@PreAuthorize` 프록시 호출 앞이라 허용되지 않은 서비스 토큰도
  잘못된 파라미터면 403 이 아니라 400 을 받는다. 관측 API 는 누락 · 형식 · 범위 · 커서 쌍(`SUPPORT_130`~`132`)이 모두 이 단계다
  (`ConversationHandoffObservationInternalControllerTest#validatesParametersBeforeTheCallerAuthority`).

  AI 사이즈표 초안(#217)은 기능 전용 internal 계약만 추가한다([ai-size-chart-guide.md](ai-size-chart-guide.md)).

  | 엔드포인트 | 허용 호출자 | 비고 |
  |------------|-------------|------|
  | `GET /internal/v1/stocks/reorder-suggestions/{skuId}/explanation-input` (product) | `SERVICE_operations-service` | 계산 시각 일치 시 SKU 단건의 저장 추천 수치와 현재 상품명, `no-store`. 고객·주문 원본·옵션·금액 없음 (#815 P1) |
  | `GET /internal/v1/size-chart-drafts/{draftId}/generation-input` (product) | `SERVICE_operations-service` | 만료 전 안전한 TEXT·템플릿 불변 스냅숏과 IMAGE 이미지별 해시·형식만, `no-store`. 원문 이미지·스토리지 키·서명 URL 없음 |
  | `GET /internal/v1/size-chart-drafts/{draftId}/generation-images/{index}` (product) | `SERVICE_operations-service` | 승인한 관리 키 이미지 바이트(`application/octet-stream`, `no-store`, `nosniff`). 읽는 시점 SHA-256 재검증, 불일치 410 `SIZE_CHART_DRAFT_016` |
  | `POST /internal/v1/size-chart-generation-jobs` (operations) | `SERVICE_product-service` | draft ID·입력 해시·요청자·만료만 등록. 완료 뒤에도 같은 영수증 재생 |
  | `GET /internal/v1/size-chart-generation-jobs/{jobId}/result` (operations) | `SERVICE_product-service` | 확정 상태·검증 결과만, 원래 job payload·Provider 오류 원문 없음 |

  product와 operations의 outbound Feign은 각각 `InternalFeignClientConfiguration`으로 서비스 토큰만 보낸다.
  ADMIN 초안 생성·refresh·apply는 `CATALOG_MANAGE`, 상세·목록은 `CATALOG_READ`다.

  AI 상품 초안(#359 PR-2a)도 같은 경계의 operations 전용 internal 만 둔다([api-design-guide.md](api-design-guide.md) §2-14). 플래그
  `product-draft.generation-enabled`(기본 닫힘)가 닫혀 있으면 400 `PRODUCT_DRAFT_040` 이다. 그 밖의 서비스 토큰 · 사용자는 403 이다(`ProductDraftInternalControllerTest`).

  | 엔드포인트 | 허용 호출자 | 비고 |
  |------------|-------------|------|
  | `GET /internal/v1/product-drafts/{draftId}/generation-input` (product) | `SERVICE_operations-service` | 생성 대기 · 생성 중 초안의 운영자 사실과 이미지 순번 · 유형 · 형식 · 크기만, `no-store`. 스토리지 키 · ETag · 공개 주소 · 만든 어드민 없음 |
  | `GET /internal/v1/product-drafts/{draftId}/generation-images/{index}` (product) | `SERVICE_operations-service` | 생성 요청 때 고정한 관리 키 바이트(`application/octet-stream`, `no-store`, `nosniff`). 고정 ETag 조건 읽기 · magic bytes 재판별, 바뀌면 410 `PRODUCT_DRAFT_044` |
  | `POST /internal/v1/product-draft-generation-jobs` (operations, #359 PR-2b-2) | `SERVICE_product-service` | draft ID · 회차(1~3) · 입력 해시 · 요청자 · 만료만 등록. 완료 · 만료 뒤에도 같은 영수증 재생, 다르면 409 |
  | `GET /internal/v1/product-draft-generation-jobs/{jobId}/result` (operations, #359 PR-2b-2) | `SERVICE_product-service` | 확정 상태 · 검증 결과 JSON · 허용 목록 실패 코드만. 원래 payload · 프롬프트 · AI 원문 · 토큰 · 비용 없음 |

  operations 의 두 등록 · 결과 internal 은 그 밖의 서비스 토큰 403, 토큰 없음 · 사용자 토큰 401 이다(`ProductDraftGenerationInternalControllerTest`).

  **키 패턴 허용 목록 (D11)** — 초안 이미지는 미디어 업로드 확정이 만든 `products/media/{actorId}/{UUID}/{SHA-256}.{jpg|png|webp}` 키만 받는다. 업로드 확정 전 원본
  (`uploads/...`, 공개 403) · 상품별 키(`products/{id}/...`, 초안은 상품이 없어 소속을 확인할 수 없다) · 이관 이미지 · 퍼센트 인코딩 주소는 400 `PRODUCT_DRAFT_031` 이다.
  공개 주소를 키로 바꿀 때 저장소가 만드는 공개 주소와 정확히 같아야 한다. 초안의 외부 주소를 HTTP 로 내려받는 서비스는 없다.
  본문의 외부 이미지를 내려받는 곳은 operations-service 의 카페24 상세 이미지 취득 작업(#678, 기본 OFF) 하나다. https 443 · 설정한 정확한 호스트 · 공인 주소만 허용하고
  검사한 주소로 고정 접속하며 리다이렉트 · 프록시 · 자격 증명 전달이 없다(`migration-guide.md` D5).
  `products/media` 객체는 이미 공개 확정된 미디어라 업로더(actorId) 소속을 보지 않는다 — 다른 운영자가 올린 공개 미디어도 초안 근거로 쓸 수 있다(수용한 위험, 사이즈표와 같다).
  상품 사진 초안은 개인정보 제거 확인을 요구하지 않는다(D12) — 대신 사진에 고객 정보를 넣지 않는다는 안내를 둔다.

재주문 설명 등록(`POST /internal/v1/reorder-explanations`, #815)과 결과 벌크 조회(`POST /internal/v1/reorder-explanations/results`)는 `SERVICE_product-service`만 허용한다. 공개 POST는 `INVENTORY_MANAGE`와 `INVENTORY_READ`를 모두 요구하며 소유자는 인증 토큰에서 결정한다.
공개 추천 목록은 `INVENTORY_READ`로 읽고, 설명 조회에는 JWT의 운영자 ID만 넘긴다. Operations는 같은 운영자의 영수증과 성공 작업으로 다시 제한한다.

### 9-5. 호출 쪽 — Feign Capability

```java
@FeignClient(
    name = "${feign-client.target-services.product-service:product-service}",
    contextId = "productStockClient",
    configuration = InternalFeignClientConfiguration.class)
public interface ProductStockClient { ... }
```

- `InternalFeignClientConfiguration`(security-core `internal.client`)이 그 클라이언트의 자식 컨텍스트에 Feign `Capability`(`InternalServiceTokenCapability`)
  빈을 둔다. Spring Cloud OpenFeign 의 `FeignClientFactoryBean#configureUsingConfiguration` 이 클라이언트 컨텍스트의 `Capability` 빈을 정렬해
  `Feign.Builder#addCapability` 한다. 서비스 `*BeansConfig` 는 `InternalTokenIssuerConfigurer` 를 import 한다(발급기 빈 — 빠뜨리면 클라이언트를 만들 때 기동이 멈춘다).
- **정규화는 최종 요청 단계에서 한다.** Capability 가 감싼 `Client` 는 인터셉터 · 대상 URL 적용이 모두 끝난 `Request` 를 받아 `Authorization` 을
  대소문자와 무관하게 **전부 지우고** `Bearer <서비스 토큰>` 하나만 싣는다. 요청 인터셉터로 하면 자기보다 뒤에 붙은 인터셉터가 넣은 값을 지우지 못해
  헤더가 둘이 되고, 받는 쪽은 첫 헤더만 읽어 사용자 토큰 · 외부 키가 internal 로 새고도 조용히 성공할 수 있다.
  Capability 는 `HIGHEST_PRECEDENCE` 라 가장 먼저 더해져 실제 Client(로드밸런서)를 바로 감싼다 — 다른 Capability 가 Client 단계에서 더한 값까지 정리한다.
- `aud` 는 Feign 대상 이름(`request.requestTemplate().feignTarget().name()`)이다. 비면 요청을 보내지 않고 실패하고, 서비스 ID 모양(소문자 kebab)이 아니면 발급기가 거부한다.
  **kebab 이름의 외부 클라이언트(`name = "toss-payments", url = ...`)에 붙이면 막지 못한다** — URL 검사는 로컬 url override 를 막으므로 두지 않는다. 리뷰가 본다.
- **모든 클라이언트에 붙는 설정을 쓰지 않는다** — 전역 `RequestInterceptor` · `Capability` 빈, `@EnableFeignClients(defaultConfiguration = ...)`,
  `spring.cloud.openfeign.client.config.default.request-interceptors`. 외부 API(토스 등)에 사용자 토큰 · 서비스 토큰이 실리거나 그쪽 `Authorization` 을 덮어쓴다.
  internal 클라이언트에 붙은 값은 위 정규화가 지우지만 외부 클라이언트에는 정규화가 없다. 외부 클라이언트에 `InternalFeignClientConfiguration` 을 붙이지 않는다.
- **요청마다 새로 서명한다.** 캐시하지 않고 401 을 받아도 다시 발급해 재시도하지 않는다 — HS256 서명은 마이크로초 단위라 캐시 이득이 없고,
  캐시가 없으면 만료 경계 · 키 교체 직후의 낡은 토큰 문제가 사라진다. 받는 쪽 401 · 007 은 설정 · 키 문제이므로 재시도로 풀리지 않는다.
- 사용자 토큰을 `RequestContextHolder` 로 꺼내 internal 요청에 싣지 않는다 (`coding-conventions.md` §10).
- 같은 최종 요청에서 `X-Correlation-Id` 도 갈아 끼운다 (#284). 요청에 있던 값은 지우고, 호출 스레드 MDC 의 검증된 상관 id 만 하나 싣는다. MDC 가 없으면 헤더를 만들지 않는다.
  사용자 토큰 · 외부 키를 이 헤더에 담지 않는다. 받는 서비스는 형식이 틀린 헤더를 버리고 새로 만든다 (`coding-conventions.md` §8).
- Feign 은 security-core 가 `compileOnly` 로만 둔다. Feign 클라이언트가 생기는 서비스가 openfeign 스타터를 직접 선언한다(#12 · #13).

### 9-6. 설정 · 비밀 만들기

```yaml
security:
  internal:
    service-id: ${spring.application.name}            # 보내는 토큰의 iss, 받는 토큰의 aud
    secret: ${INTERNAL_JWT_SECRET}                    # 기본값 없음 — 비면 기동하지 않는다
    previous-secret: ${INTERNAL_JWT_SECRET_PREVIOUS:} # 교체 중에만
    # token-ttl: 60s                                  # 기본 60초, 0 초과 5분 이하
```

```bash
openssl rand -base64 32    # INTERNAL_JWT_SECRET — 표준 base64, 디코드하면 32바이트
```

- 값은 Vault 에 두고 서비스 전부가 **같은 값**을 받는다. 저장소 밖에서 만들고 터미널 기록에 남기지 않는다 (`secret-management.md`).

| 기동을 멈추는 조건 | 메시지가 가리키는 것 |
|--------------------|----------------------|
| 비밀이 비었거나 `${INTERNAL_JWT_SECRET}` 가 풀리지 않았다 | `INTERNAL_JWT_SECRET` |
| 비밀이 base64 가 아니다 · 디코드하면 32바이트 미만이다 | 해당 환경변수 · `openssl rand -base64 32` |
| `previous-secret` 을 채웠는데 위 규칙에 어긋난다 | `INTERNAL_JWT_SECRET_PREVIOUS` |
| `service-id` 가 비었다 · 플레이스홀더가 풀리지 않았다 · 소문자 kebab 이 아니다 | `security.internal.service-id` |
| `token-ttl` 이 0 이하이거나 5분을 넘는다 | `security.internal.token-ttl` |

메시지에는 프로퍼티 · 환경변수 이름만 있고 비밀 내용은 없다(바인딩 실패 진단의 `Value` 에도 비밀이 실리지 않는 것을 테스트가 본다).

### 9-7. 비밀 교체 런북

받는 쪽이 새 비밀을 **먼저** 받아들인 뒤 서명 비밀을 바꾼다. 서비스 전부가 같은 값을 쓴다.

| 단계 | 서비스 전부 | 결과 |
|------|-----------|------|
| ① 새 비밀 수락 | `PREVIOUS` ← **새** 비밀. `SECRET` 은 그대로(옛 비밀로 계속 서명) | 롤링 재기동. 모두가 옛 · 새 비밀 토큰을 받는다 |
| ② 서명 비밀 교체 | `SECRET` ← 새 비밀, `PREVIOUS` ← 옛 비밀 | 롤링 재기동. 옛 · 새 인스턴스가 서로의 토큰을 받는다 |
| ③ 정리 | `PREVIOUS` 비움 | ② 완료 후 토큰 수명 + 시계 오차(기본 90초)가 지나면 롤링 재기동 |

- 롤링 중 401 이 나지 않는 이유: 어느 단계에서든 서명에 쓰이는 비밀(①은 옛 것, ②는 새 것)을 그 시점에 떠 있는 모든 인스턴스가 이미 받아들이고 있다.
- ①을 건너뛰고 ②를 하면, 아직 새 비밀이 없는 인스턴스가 새 비밀 토큰을 007 로 거부한다.
- `PREVIOUS` 가 채워져 있는 동안 기동 로그에 `internal service token previous secret slot is in use` WARN 이 한 줄 남는다. ③을 잊은 곳을 찾는 신호다.
- 비밀이 유출됐으면 단계를 기다리지 않는다 — 새 비밀로 `SECRET` 을 바꾸고 `PREVIOUS` 를 비운 채 전 서비스를 바로 재기동한다(교체 중 잠시 007 을 감수한다).

### 9-8. 1단계의 한계

- **호출자는 선언이다** (§9-4). 비밀 하나가 새면 어느 서비스로든 위장할 수 있다 — 비밀은 Vault 에만 두고, 사설망 전제(§5-1)를 유지한다.
- **`jti` 재사용 검사를 하지 않는다.** 수명(60초 + 오차) 안에서 가로챈 토큰을 다시 보낼 수 있다. 사설망 전제와, 상태를 바꾸는 internal API 의
  멱등 처리(재고 선점 키 · 선점 확정 · 출고 반영)로 막는다. 결제 완료 반영은 internal 호출이 아니라 이벤트 + 재조회다(#308, inbox · `order_payment` 유니크). 필요해지면 Redis 에 `jti` 를 수명만큼 두는 방식을 2단계와 함께 본다.
- 토큰은 요청 본문에 묶이지 않는다(서명 범위는 헤더 · claim 뿐).

### 9-9. 2단계 (예정)

- 배포 환경이 정해지면(`service-inventory.md` §5) **서비스별 RS256 키** 또는 **플랫폼 mTLS** 로 바꾼다. 그때 호출자가 "증명" 된다.
  Eureka 레지스트리 인증(§12, 공유 비밀번호 Basic)도 이때 서비스별 신원 · mTLS 로 함께 본다.
- 바꾸는 것은 검증기 · 발급기뿐이다. 주체(`ServicePrincipal`) · 권한 이름(`SERVICE_<service-id>`) · 허용 목록 선언 · Feign Capability 경계 · 오류 코드는 그대로 둔다.

### 9-9a. 상담 배정 자격 조회 (#790)

support-service 는 지정 배정과 재배정에서만 auth-service 의 `GET /internal/v1/support-assignment-eligibility/{memberId}` 를 호출한다.
Feign 클라이언트가 서비스 토큰을 발급해 보내고, auth 는 `SERVICE_support-service` 만 허용한다. auth 는 현재 활성 운영자 여부와 역할의
`AdminPermission.CS_MANAGE` 를 판정하고 불리언 하나를 반환한다. 이 권한은 상담 수락·답장에 쓰는 권한과 같다.
상담원 답장은 기존처럼 상담 중인 대화의 현재 담당자만 보낼 수 있다.

### 9-9b. 순매출 질문 실행 권한 조회 (#224)

operations-service가 질문을 실행할 때 auth-service의 `GET /internal/v1/assistant-sales-question-execution-access/{memberId}`를 서비스 토큰으로 호출한다.
auth-service는 `SERVICE_operations-service`만 허용하고, 현재 회원 행의 활성 운영자 여부와 역할에 부여된 `AdminPermission.REPORT_READ`를 대조한다.
성공 본문에는 `allowed` 불리언만 담는다. 요청자 ID·역할·권한 목록은 응답에 포함하지 않는다.
operations-service는 기대한 200 성공 봉투의 명시적 불리언만 권한 판정으로 사용하고, 권한 원천 확인 불가는 기존 작업 재시도 경계에 전달한다.

### 9-9c. 회원 탈퇴의 주문 관측 (#884 BE-3a · BE-3b)

auth-service 는 고객 탈퇴 미리보기(`GET /api/v1/members/me/withdrawal`)와 실행(`POST` 같은 경로, 기본 꺼짐)에서만 order-service 의 `GET /internal/v1/members/{memberId}/order-observation` 을 호출한다 —
auth 의 첫 internal 호출이다. `MemberOrderObservationClient` 는 `InternalFeignClientConfiguration` 으로 서비스 토큰(`iss=auth-service`, `aud=order-service`) 하나만 싣고,
사용자 access 토큰은 넘기지 않는다. 회원 ID 는 auth 가 access 토큰과 DB(활성 고객)로 확인한 값을 경로에 싣는다. 실행은 본인 재확인(§13-3)까지 마친 뒤에 부른다. order 는 `SERVICE_auth-service` 만 허용한다.
서비스 토큰 발급기(`InternalTokenIssuerConfigurer`, HS256 공용 비밀)는 `AuthServiceFeignConfig` 가 import 하고, 사용자 access 토큰 발급기(`JwtIssuer`, RS256 개인키)와는 별개 빈이다.
401 `SECURITY_007` · 403 `SECURITY_005` 를 포함한 모든 실패는 고객에게 503 `AUTH_065` 이고 재발급 · 재시도하지 않는다 — 서버 warn 로그의 status · resultCode 로 설정 문제를 가린다.

### 9-10. 테스트

- 비밀은 커밋하지 않는다. `TestServiceTokens`(테스트 픽스처)가 실행 중 32바이트 난수를 만들고, `SecurityTestPropertiesInitializer` 가 컨텍스트에 넣는다(§5-3 테스트 키).
  `TestServiceTokens.bearer(caller, audience)` 로 서비스 토큰을 만든다.
- 서비스 스모크(`ResourceServerSmokeTestSupport`)는 테스트 전용 핸들러 `/internal/v1/__security-smoke`(허용 호출자 `smoke-allowed-caller` 고정)로 본다.
  이 핸들러는 픽스처의 `InternalSecuritySmokeContextCustomizerFactory`(spring.factories)가 **모든 서블릿 테스트 컨텍스트**에 등록한다 —
  모든 테스트에 같은 커스터마이저라 `*ApplicationTests` 와 스모크가 컨텍스트를 계속 같이 쓴다. 리액티브 컨텍스트에는 등록하지 않는다.
- **인가 선언 누락 가드** — 같은 스모크의 `handlersDeclareAuthorization` 이 서비스 컨텍스트의 `RequestMappingHandlerMapping` 을 모두 돈다.
  `/internal/` 핸들러는 서비스 권한만 나열한 `hasAuthority` · `hasAnyAuthority` 식, `/api/v1/admin` 과 그 아래 핸들러는 운영자 권한 필요조건(§3-1 머리 3종), 그 밖의 `/api/` 핸들러는 `@PreAuthorize` 존재(식은 자유)를 요구하고 위반 핸들러를 고치는 법과 함께 목록으로 알린다.
  스모크 핸들러가 검사 대상에 들어 있는지도 단언해, 실제 핸들러가 없는 지금도 빈 목록으로 통과하지 않는다. 허용 호출자 식 판정은 `AuthorizationExpressions` 하나를 ArchUnit(§9-11)과 같이 쓴다.
- **관리자 감사 선언 누락 가드 (#163)** — 같은 스모크의 `adminWriteHandlersDeclareAudit` 가 `/api/v1/admin` 쓰기 핸들러의 `@AdminAudited` · `@AdminAuditExempt` 선언을 본다.
  대기 목록(`auditDeclarationPending()`) 규칙은 §11-4 다.
- 호출 쪽은 `InternalServiceTokenCapabilityTest` 가 실제 Feign 파이프라인(`Feign.builder()` + 앞 · 뒤 인터셉터 + 다른 Capability + 요청을 붙잡는 Client)을
  왕복해 최종 요청의 `Authorization` 이 서비스 토큰 하나인지 본다.
- internal 컨트롤러가 생기면 그 서비스의 `*SecuritySmokeTest` 나 컨트롤러 테스트에서 실제 경로의 허용 · 거부 호출자를 하나씩 본다.

### 9-11. 정적 규칙 (ArchUnit, #42)

서비스마다 `src/test/java/com/commercefoundry/<Svc>ArchitectureTest.java` 한 파일이 security-core 테스트 픽스처의
`ControllerAuthorizationArchTestSupport` 를 상속하고, common-core 테스트 픽스처의 계층 규칙 `HexagonalArchitectureRules`(`architecture-guide.md` §3)를 implements 하며,
`applicationClass()` 하나를 **public** 으로 구현한다(인터페이스 메서드라 public 이어야 한다 — `implements` 를 빠뜨리면 계층 규칙만 조용히 꺼진다). 서비스의 **main 클래스 위치만** 읽어 검사하고(core jar · 테스트 클래스 제외),
Spring 컨텍스트를 띄우지 않는다. `./gradlew check` 에서 돈다. 새 서비스를 만들면 이 한 파일을 더한다. api-gateway 는 MVC 컨트롤러가 없는 리액티브라 적용하지 않는다.

| 규칙 | 대상 | 위반하면 이렇게 고친다 |
|------|------|------------------------|
| R0 컨트롤러 위치 | `@Controller`(메타 포함, `@RestController` 포함 · `@(Rest)ControllerAdvice` 제외) 클래스 | `adapter.in.web`(고객) · `adapter.in.admin`(어드민) · `adapter.in.internal`(서비스 간) · `adapter.in.webhook`(외부 콜백) 중 하나로 옮긴다 |
| R7 매핑은 컨트롤러에 직접 | web · admin · internal 컨트롤러의 상위 클래스 · 인터페이스 | springdoc `XxxApi` 인터페이스나 추상 기반 컨트롤러에 매핑을 두지 않는다. 매핑 · `@PreAuthorize` · Swagger 애노테이션을 컨트롤러 메서드에 직접 둔다 (상속받은 핸들러는 R1~R3 이 보지 못한다) |
| R1 핸들러 인가 선언 | `..adapter.in.web..` · `..adapter.in.admin..` 의 `@Controller`(·`@RestController`) 매핑 메서드 | 보고된 `클래스#메서드` **메서드에** `@PreAuthorize` 를 단다 — 공개 `permitAll()`, 로그인 `isAuthenticated()`, 어드민 `AdminAuthority` 상수(§3-1). 클래스 선언은 대신하지 않는다 |
| R2 어드민은 운영자 권한 필요 | `..adapter.in.admin..` 핸들러 | §3-1 의 머리 2종(`AdminAuthority` 기능 상수 · `OPERATOR`) 단독 또는 `<머리> and <추가 조건>`. `permitAll()` · `isAuthenticated()` · 괄호 밖 `or` · `\|\|` · 삼항 · #236 이전 표기 `hasRole('ADMIN')`(#588) 은 실패다. 고객도 부르는 API 면 admin 이 아니라 web 패키지에 따로 만든다(DTO 공유 금지) |
| R3 internal 허용 호출자 | `..adapter.in.internal..` 핸들러(메서드, 없으면 클래스) | `hasAuthority('SERVICE_<호출 서비스>')` 또는 `hasAnyAuthority('SERVICE_a', 'SERVICE_b')` **그 자체**. `isAuthenticated()` · `or` 금지 (§9-4) |
| R4 `RequestContextHolder` 금지 | 서비스 main 전체 | 사용자 토큰 · 헤더를 꺼내 넘기지 않는다. memberId 를 본문 · 파라미터로 넘긴다 (§9-4, `coding-conventions.md` §10) |
| R5 Feign 전역 빈 금지 | `feign.RequestInterceptor` · `feign.Capability`(구현 포함)를 반환하는 `@Bean`, 그리고 그 둘을 구현한 `@Component`(메타 포함 — `@Configuration` · `@Service` 등) 클래스 | 전역 빈 · 스캔되는 구현을 지운다(OpenFeign 은 컨텍스트의 인터셉터를 모든 클라이언트에 붙인다). internal 클라이언트는 `@FeignClient(configuration = InternalFeignClientConfiguration.class)` 로 붙이고, 그 configuration 클래스에도 `@Configuration` 을 달지 않는다 (§9-5) |
| R6 기본 설정 금지 | `@EnableFeignClients(defaultConfiguration = ...)` — 메타(합성) 애노테이션 포함 | 지우고 클라이언트마다 `configuration` 으로 붙인다 |

- 런타임 가드(§9-10 스모크, **경로 기준**)와 정적 가드(ArchUnit, **패키지 기준**)는 서로를 대신하지 않는다.
  스모크는 실제 매핑(상속 · 인터페이스로 받은 것 포함)을 보고 `/internal/` 은 허용 호출자 식 그 자체, **`/api/v1/admin` 과 그 아래는 운영자 권한 필요조건(§3-1 머리 3종, R2 와 같은 판정)**,
  그 밖의 `/api/` 는 선언 존재를 요구한다 — `adapter.in.web.admin` 처럼 패키지로는 R2 를 비켜 간 어드민 핸들러를 여기서 잡는다.
  ArchUnit 은 `/internal/` 이 아닌 경로로 매핑된 internal 패키지 컨트롤러, 어드민 경로가 아닌 admin 패키지 핸들러를 잡는다.
- 식은 SpEL 을 파싱하지 않고 문자열 모양으로 본다. 애매한 모양은 실패 쪽으로 판정한다 — **식에 큰따옴표 문자열과 `{...}` 템플릿 자리표시자를 쓰지 않는다**(문자열은 작은따옴표).
  막히면 식을 위 표의 표준 형태로 고친다.
- `adapter.in.webhook` 은 R1~R3 · R7 대상이 아니다. 경로가 `/api/` 면 런타임 가드가 `@PreAuthorize` 를 요구하므로 공개 수신은 `permitAll()` 을 적는다.
- 알려진 한계
  - R4 는 `RequestContextHolder` 만 막는다. `SecurityContextHolder` 의 토큰 값 · `@RequestHeader(AUTHORIZATION)` 를 Feign 파라미터로 넘기는 경로는 리뷰로 본다(§9-4).
  - yml 의 `spring.cloud.openfeign.client.config.default.*` 는 보지 않는다(리뷰로 본다).
  - 외부 API(PG 등) 클라이언트 전용 인터셉터도 서비스에 `@Bean` 으로 두면 R5 에 걸린다 — 외부 클라이언트 이슈에서 예외 방식을 정한다.
  - 정적 규칙은 서비스 모듈만 읽는다. 컨트롤러는 core 모듈에 두지 않는다.
- 헥사고날 계층 의존 규칙은 #77 에서 다룬다 — 같은 지원 클래스에 더할지, 이름에 맞게 별도 클래스로 나눌지는 그 이슈에서 정한다.

## 10. 계정 존재 노출 (회원가입 · 로그인, #4)

| 경로 | 응답 | 판단 |
|------|------|------|
| 회원가입 `POST /api/v1/auth/sign-up` | 인증 활성화 후에는 증표를 확인한 요청에만 이미 가입된 이메일의 409 `AUTH_002`를 반환한다 | 확인된 주소 소유자에게만 가입 여부를 알린다. 인증 도입 전의 호환 기간에는 기존 409 동작을 사용한다 |
| 가입 코드 발송 요청 `POST /api/v1/auth/sign-up/email-verification-requests` (#1957) | 계정 상태·발송 결과와 관계없이 같은 202 빈 봉투 | 요청 중 계정을 조회하지 않는다. SMTP 발송은 전용 실행기가 한다 |
| 로그인 `POST /api/v1/auth/login` (#4 A3) | 이메일 없음 · 비밀번호 틀림 · 관리자 계정 모두 400 `AUTH_001` 같은 문구 | 숨긴다. 이메일이 없을 때도 더미 해시(기동 때 같은 인코더로 만든 BCrypt)로 비교하고, 관리자 계정도 비교한 뒤 거절해 응답 시간 차이를 없앤다 (`MemberLoginProcessor`) |
| 고객 비밀번호 재설정 요청 `POST /api/v1/auth/password-reset-requests` (#1879) | 가입됨 · 소셜 전용 · 미가입 · 운영자 · 탈퇴 · 메일 실패 모두 같은 200 빈 봉투 | 숨긴다. 요청 스레드는 횟수 제한까지만 하고 회원 조회 · 메일 발송은 전용 실행기가 해 응답 시간도 갈리지 않는다. 대기열이 차도 같은 200 이다 |
| 관리자 로그인 `POST /api/v1/auth/admin/login` (#6) | 이메일 없음 · 비밀번호 틀림 · 고객 계정 모두 400 `AUTH_030` 같은 문구 | 숨긴다. 고객 로그인의 거울이다 — 더미 해시로 비교하고 고객 계정도 비교한 뒤 거절한다(`MemberLoginProcessor#authenticateAdmin`) |

- 회원가입은 비밀번호 해시를 중복 확인보다 **먼저** 한다(`MemberWebFacade#signUp`) — 409 응답이 해시를 건너뛰어 빨리 끝나면 응답 시간으로도 존재가 드러나기 때문이다.
  409 자체가 존재를 알리므로 이것은 시간 차이를 더하지 않게 하는 것뿐이다.
- 열거 · 무차별 대입 완화는 §14(#66)다 — 같은 이메일의 로그인 · 관리자 로그인 · 가입 시도를 고정 창으로 세고 넘으면 429 다.
  잠금 판정은 계정 존재와 무관하게 이메일 해시로만 해서 **단일 응답 기준으로** 429 의 본문 · 헤더 · 시간은 계정 존재를 드러내지 않는다.
  카운터는 요청 사이에 이어지므로 여러 요청에 걸친 관측(성공 시 창 지우기로 드러나는 로그인 시점)은 따로 감수한다(§14-5).
  게이트웨이의 유효한 `X-Client-Subject`가 있으면 회원가입은 이메일과 별도로 IP 차원도 먼저 센다(§14). 헤더가 없는 배포에서는 이메일 교체를 통한 가입 시도를 막지 못한다.
- 타인 리소스는 반대로 **존재를 숨긴다** — 배송지(#7)는 (주소 아이디, JWT memberId) 로만 찾고, 없거나 남의 주소면 GET · PUT · DELETE · 기본 지정 모두 같은 404 `AUTH_020` 이다.
  배송지의 받는 사람 · 연락처 · 주소는 `toString` · 로그 · 예외 메시지에 싣지 않는다 (§8).

### 10-1. 회원가입 이메일 인증 (#1957)

- 이메일·비밀번호 가입의 주소 소유 확인이다. 기존 공개 가입과 같은 이메일 검증과 정규화를 발송·확인·증표 소비에 적용한다. 소셜 신규 회원 등록과 로그인, 비밀번호 재설정은 별도 흐름이다.
- 발송과 확인의 한도는 주소 HMAC·게이트웨이 주체·전체에 대해 10분 고정 창으로 관리한다. 한도는 발송 3/12/200회, 확인 15/50/1000회다. `X-Client-Subject`는 기존 게이트웨이에서 외부 값을 제거하고 산출한다(§7-3). 두 API는 유효한 주체가 필요하며, 이는 시도 제한에만 사용한다. Redis 장애는 `503 AUTH_013`, 주체 준비 실패나 기능 비활성은 `503 AUTH_081`이다. `429 AUTH_041`에는 남은 대기를 초로 올림한 `Retry-After`를 싣는다. 같은 주소의 재발송 대기는 60초이며, 대기 중 재요청도 발송 시도 창에 포함된다.
- 6자리 코드는 예약부터 10분, 오입력 허용은 코드당 5회다. Redis에는 가입 용도와 주소에 묶인 코드 HMAC을 저장한다. 고객 재설정과 같은 SMTP 설정을 사용하되 가입용 실행기는 별도로 제한한다. 발송 성공 뒤 현재 발급 ID만 활성화하고, 발송·대기열 실패 시 코드는 대기 상태로 만료된다. 재발송은 이전 코드를 즉시 교체하며, 원래 유효기간이 남은 코드의 지문을 보관해 같은 번호를 다시 발급하지 않는다. 늦게 끝난 발송은 새 코드 상태를 바꾸지 못한다.
- 확인은 Redis에서 코드 소비와 5분짜리 불투명 증표 발급을 함께 수행한다. 가입은 같은 주소의 증표 지문을 Redis에서 비교하고 삭제한다. 주소가 다르면 원래 증표를 소비하지 않는다. 증표를 소비한 뒤 DB나 응답이 실패하면 새 인증을 요청한다. 코드·증표·이메일 원문은 로그에 싣지 않는다.
- **같은 릴리스에서 강제** — 초기 `AUTH_SIGNUP_EMAIL_VERIFICATION_ENABLED=false`는 호환 배포를 위한 상태다. #1958 BFF·양 언어 화면이 증표를 전달하고 `Retry-After`를 중계할 준비를 하고, 모든 auth 인스턴스에 이 코드를 배치한다. 기존 SMTP 발신 설정, `AUTH_LOGIN_GUARD_HASH_KEY`, Redis 쓰기와 신뢰 BFF를 통한 게이트웨이 주체 생성을 격리 환경에서 확인한다. 전환 때 모든 공개 이메일 가입 경로를 잠시 중단하고, 전체 auth 인스턴스에 `true`를 적용한다. 가상 주소로 코드 발송·증표 포함 가입·증표 없는 가입 거절을 확인한 뒤 가입을 다시 연다. 되돌릴 때도 이메일 가입을 먼저 중단해 활성화 이전 계약이 우회 경로가 되지 않게 한다. 운영 Redis 연결 관리는 #1901에서 다룬다.

- **가입 계약 검증 범위 (#1957)** — auth-service 통합 시험은 SMTP 어댑터가 테스트 더블로 보낸 메일에서 코드를 읽어 격리 Redis·H2로 가입을 확인한다. 증표 생략·다른 주소·만료·재사용·동시 제출, 발송·저장소 장애, 비활성 상태의 기존 가입 호환성을 포함한다. 실제 개발 환경의 BFF·게이트웨이·SMTP 수신부터 가입까지 확인하는 전환 검증은 #1957의 미실행 항목으로 남긴다.

## 11. 관리자 계정 (#6)

### 11-1. 로그인 · 토큰

- 경로는 `POST /api/v1/auth/admin/login`(`permitAll()`, `adapter/in/web` 의 `AdminAuthWebController`)이다. `/api/v1/admin/**` 아래에 두지 않는다 —
  게이트웨이(§7) · 서비스(§5-1) URL 규칙이 그 경로에 ADMIN 토큰을 요구해 토큰을 받으러 오는 익명 요청이 닿지 못한다 (`api-design-guide.md` §1-2).
  소셜 로그인은 없다. 실패는 §10 과 같은 규칙으로 400 `AUTH_030` 하나다. 64자를 넘는 비밀번호도 필드 검증이 아니라 같은 `AUTH_030` 이다
  (비교는 자리값으로 한 번 해 시간도 같다 — `MemberLoginProcessor#authenticateAdmin`).
- **시도 제한 — 같은 이메일의 관리자 로그인이 창(기본 15분)의 허용 횟수(기본 5회)를 넘으면 비밀번호가 맞아도 429 `AUTH_040` + `Retry-After` 다** (§14, #66).
  고객 로그인과 **창을 따로 센다**(`auth:admin-login-attempt:*`) — 한 창이면 고객 로그인 경로에 관리자 이메일을 거듭 보내는 것만으로 관리자를 잠글 수 있다.
  **성공해도 창을 지우지 않는다**(고객 로그인과 다르다, 사용자 결정 2026-10-22) — 성공 시 지우면 그 이메일이 관리자 계정인지와 로그인 시점이 드러난다(§14-2).
  계수기 장애면 503 `AUTH_013`(fail-closed)이다. 잠금으로 거절한 시도도 감사 로그에 `target=- result=FAILURE` 로 남긴다 — 거절은 DB 를 보지 않아
  노린 계정을 모르고, 그 계정은 잠기기 전의 실패 줄들(`target=member:<id>`)이 이미 가리킨다(§11-4). 운영은 그 줄의 빈도를 경보로 건다.
  **남은 위험** — 이메일만 알면 허용 횟수(기본 5)만큼의 요청으로 그 이메일의 다음 관리자 로그인 시도를 429 로 만들 수 있고, 창마다 되풀이할 수 있다
  (피해자 잠금, §14-5 D3′). 관리자 이메일을 공개하지 않는 것(§11-3)이 완화다.
- **access 토큰만 낸다(refresh 없음).** 관리자 세션은 access 수명까지이고, 만료되면 다시 로그인한다 — 재발급 경로(`/token/reissue`)는 고객만 받으므로
  refresh family 를 만들어도 쓰지 못할 키만 남는다. 로그아웃은 고객과 같은 `POST /api/v1/auth/logout` 을 본문 없이 부른다(jti 차단, §7-1).
- **TTL 은 고객과 같은 `security.jwt.issuance.access-token-ttl`(기본 30분, 최대 1시간)이다 — 관리자 전용으로 줄이지 않았다.** 발급기(security-core
  `JwtIssuer`)가 역할별 TTL 을 받지 않아 줄이려면 core 를 바꿔야 하고, refresh 가 없어 30분이 곧 관리자 세션 상한이라 이미 고객(14일 refresh)보다 짧다.
  더 줄이려면(예: 15분) 발급기에 역할별 TTL 을 더하는 후속 이슈로 한다.
- 고객 로그인(`/api/v1/auth/login`)은 관리자 계정을 `AUTH_001` 로, 관리자 로그인은 고객 계정을 `AUTH_030` 으로 거절한다 — 한 계정이 두 종류 토큰을 받지 않는다.
  관리자 로그인은 운영자 역할 전체(`ADMIN`·`OWNER`·`MANAGER`·`STAFF`, 비활성 제외)를 받고 토큰 `role` claim 은 그 행의 역할 그대로다(§3-1).
  고객 토큰 발급(`AuthTokenProcessor#issueForLogin`)은 고객이 아닌 회원을 `IllegalArgumentException` 으로 거절한다 — 운영자에게 refresh family 를 만들지 않는다.
- **OTP 2단계 (#238 PR-B).** OTP 를 등록한 관리자는 비밀번호만으로 토큰을 받지 못한다 — 1단계(`…/admin/login`)가 비밀번호를 확인하면 access 대신 1회용 챌린지
  (`otpRequired=true` · `challengeToken`)만 주고, 2단계(`POST /api/v1/auth/admin/login/otp`, `permitAll()`)가 TOTP 또는 복구 코드를 확인한 뒤 access 를 준다.
  미등록 관리자는 지금과 같이 1단계에서 토큰을 받는다(등록은 관리자별 선택, 강제는 #236). 등록 여부는 비밀번호 확인 **뒤**에 본다 — 틀린 비밀번호의 응답이 등록 여부로 갈리지 않는다.
  - 챌린지 발급 시각은 1단계의 회원 조회·비밀번호 확인 **전**에 잡는다. OTP 미등록 access와 2단계 access의 `iat`도 그 로그인 시작 시각을 초 단위로 내린 값이다.
    `exp = iat + accessTokenTtl`이며 서명 지연은 수명을 늘리지 않는다. `JwtIssuer`의 3인자 발급 계약이며, 기본 2인자는 현재 시각에서 기존 TTL을 유지한다.
    컷오프 보관 TTL(최대 access TTL + 검증 시계 오차) 뒤에 지연 서명한 옛 자격 토큰도 이미 만료돼 다시 살아나지 않는다.
  - BCrypt 비교는 트랜잭션 밖에서 하고, 통과한 회원은 짧은 쓰기 트랜잭션으로 동일 회원 행을 잠가 활성 운영자·버전을 재검사한다.
    재설정·정지·역할 변경이 먼저 커밋되면 같은 `AUTH_030`으로 실패한다. 로그인 재검사가 먼저 끝났어도 이후 재설정 컷오프가 시작 시각에 묶인 토큰·챌린지를 끊는다.
  - 챌린지는 32바이트 `SecureRandom` 의 base64url(43자)이다. Redis 에는 원문이 아니라 SHA-256 지문을 키로(`auth:admin-otp-challenge:{지문}`, 값 memberId + 발급 시각, TTL
    `auth.admin-otp.challenge-ttl` 기본 5분) 둔다 — 키를 읽어도 2단계 요청을 만들 수 없다. 원문 · 지문은 로그 · `toString` 에 싣지 않는다. Redis 장애는 503 `AUTH_013`(fail-closed).
  - 2단계 순서: 챌린지 조회(소비하지 않음) → 시도 1회(`ADMIN_OTP_LOGIN`, §14-1) → 활성 관리자 재확인 → 비밀번호 변경 · 비활성화 컷오프 확인 → 코드 확인(트랜잭션 밖, 복구 코드 BCrypt) →
    챌린지 GETDEL → 자격 행 잠금 + 코드 소비(조건부 UPDATE, 한 트랜잭션 — 재인증과 같은 잠금) → access 발급. 컷오프 이전에 받은 챌린지 · 그 사이 OTP 해제는 무효 `AUTH_034` 로 답한다.
  - 코드가 틀려도 챌린지는 TTL 까지 다시 쓸 수 있다(오타마다 비밀번호를 다시 받지 않는다). 만료 · Redis 장애 · 동시 요청 패자로 GETDEL 에 실패하면 코드는 소비하지 않는다. GETDEL 뒤 코드 소비가 잠금 대기 초과(`AUTH_044`)로 실패하면 챌린지가 이미 없어 1단계부터 다시 한다.
  - 6자리 대입은 2단계 시도 제한이 막는다(창당 5회 — 창당 맞힐 확률 약 5 × 3/10^6). 다만 창이 끝나면 다시 5회 시도할 수 있어 1년 연속 시도의 성공 확률 상한은 약 40%다. 점증 잠금 또는 `ADMIN_OTP_LOGIN` 시도 초과 경보를 후속으로 둔다.
  - 같은 챌린지의 동시 2단계는 GETDEL 이 한쪽만 통과시킨다. 진 쪽이 낸 복구 코드는 소비되지 않고 남는다.
  - TOTP 로 로그인할 때 저장된 비밀이 이전 키의 암호문이면 같은 UPDATE 에서 현재 키로 다시 암호화한다(키 회전, `secret-management.md`). 복구 코드 로그인은 다시 암호화하지 않는다.
- **동료 OTP 복구 (#238 PR-C).** 보안 관리 권한(`AdminAuthority.SECURITY_MANAGE` — `ADMIN`·`OWNER`)이 있는 다른 활성 운영자가 자기 비밀번호와 OTP 또는 복구 코드로 재인증한 뒤 대상의 자격을 교체한다. 본인 대상은 거절한다. 요청마다 행위자 전용 `ADMIN_OTP_PEER_RECOVERY` 창을 먼저 세고 성공해도 지우지 않는다. 두 회원과 OTP 자격을 ID 순으로 잠그고, 행위자 증명 소비·대상 옛 자격/코드 삭제·새 ID/무작위 비밀/코드 저장을 한 DB 트랜잭션으로 묶는다. 새 자격도 `enrolled=true` 라 대상은 비밀번호만으로 로그인할 수 없다. 옛 자격 ID의 TOTP 증명과 옛 복구 코드 ID는 모두 무효다.
  새 복구 코드 원문은 `no-store` 응답 한 번만 내린다. 대상은 최소 두 코드를 검증된 별도 채널로 받아 하나로 로그인하고 다른 하나로 본인 OTP를 해제한 뒤 새 기기에 재등록한다. 대상의 기존 access·챌린지는 DB 교체 뒤 컷오프로 끊는다. Redis 장애면 503이어도 DB 교체와 행위자 코드 소비는 끝났을 수 있어, 새 TOTP step 또는 미사용 복구 코드로 재시도하고 마지막 성공 응답 코드만 전달한다.

#### 운영자 비밀번호 재설정 (#589)

대표의 `STAFF_MANAGE` 권한으로 일회용 메일 링크를 보내고 공개 API에서 사용한다. 상세 설정·FE 계약은
[auth-service 재설정 문서](../service/auth-service/docs/admin-password-reset.md)를 따른다.
발송 시도 제한 Redis 장애는 대상 조회 **전**에 모든 대상에 503 `AUTH_013`으로 응답한다. 대상 조회 뒤 토큰 저장·
SMTP 발송·실패 링크 폐기가 실패하면 활성 대상의 존재를 드러내지 않도록 대상 없음과 같은 200 빈 성공 봉투를 내고
`ADMIN_PASSWORD_RESET_LINK_SEND` 실패 감사만 남긴다. 폐기 실패 때 지문 grant가 TTL까지 남을 수 있으므로 즉시 폐기됐다고 단정하지 않는다.
429 `AUTH_062`는 대상 존재와 무관하게 발송 전체·행위자·대상 창을 센 결과다. 200은 메일 도착 증거가 아니다.
사용 순서는 **GETDEL 소비 → BCrypt(트랜잭션 밖) → 회원 행 잠금 → 활성·버전 검사 → 비밀번호 저장·flush → Redis 컷오프 → DB 커밋 → 감사**다.
컷오프는 잠금 취득 이후 현재 시각을 초로 내린 값 + 1초다. Redis 호출을 DB 트랜잭션 안에 두는 명시적 보안 예외이며, 명령 타임아웃 1초 동안 잠금을 유지할 수 있다.
재설정·로그인 재검사는 전용 회원 행 `NOWAIT` 잠금(`jakarta.persistence.lock.timeout=0`)을 사용한다. PostgreSQL에서 실제 대기 없이 경합을 거절하고,
조회 문장 상한은 2초·각 Processor 트랜잭션 상한은 5초다. 다른 유스케이스의 기존 공유 잠금 계약은 바꾸지 않는다.
로그인 잠금·문장·트랜잭션 시간 초과는 `AUTH_030`이다. 계정 존재 여부를 드러내지 않기 위한 `coding-conventions.md` §9-1의 도메인 409 변환 예외다.
재설정 경합·시간 초과는 409 `AUTH_064`로 실패 감사한다. GETDEL로 링크는 이미 소진됐으므로 같은 링크를 재시도하지 않고 새 링크를 요청한다.

| 실패 위치 | 비밀번호 DB | 컷오프 | 소비한 링크·감사 |
|---|---|---|---|
| 활성·버전 검사 또는 저장·flush | 변경 없음·롤백 | 쓰지 않음 | 복구하지 않음·FAILURE |
| Redis 컷오프 쓰기 (`AUTH_013`) | 롤백, 옛 비밀번호 유지 | 미기록 또는 응답 유실로 이미 기록 가능 | 복구하지 않음·FAILURE |
| 컷오프 성공 후 DB 커밋 | 롤백 또는 커밋 결과 불명 | 유지, 보상 삭제 금지 | 복구하지 않음·FAILURE |
| 모두 완료 | 새 비밀번호 커밋 | 기존 access·챌린지 거절 | 복구하지 않음·SUCCESS |

실패 후 새 링크가 필요하다. DB와 Redis의 분산 원자성은 보장하지 않으며 컷오프를 유지해 기존 세션을 보수적으로 차단한다.
재설정 SUCCESS는 DB 커밋과 필수 컷오프가 모두 완료됐다는 뜻이다. 다른 기존 계정 변경의 post-commit 컷오프·감사 규칙은 그대로다.
만료·위조·재사용·회원 상태/버전 변경은 모두 400 `AUTH_061`의 같은 안내 문구다. 빈 토큰의 필드 검증 오류와
Redis 장애·시도 초과는 각각 다른 입력/서비스 상태이며 `AUTH_061`로 숨기지 않는다. SMTP 자격·발신 주소의
Vault 등록과 실제 메일 도착 확인은 배포 전 외부 운영 작업이다(`secret-management.md`).

### 11-2. 식별자 공간 (`sub`)

- 관리자와 고객은 **같은 `auth.member` 테이블 · 같은 Snowflake 아이디 공간**이고 `role` 칸(`CUSTOMER` · `ADMIN`)으로만 나뉜다 (#4 결정 4).
  access 토큰의 `sub` 은 어느 쪽이든 `member.id` 이고 `role` claim 이 같은 행의 값이다 — 관리자 테이블을 따로 두지 않으므로 `sub` 이 겹칠 일이 없다.
- 이메일 유니크(`uk_member_email`)도 공유한다. 한 이메일은 고객이거나 관리자이고 둘 다일 수 없다. 역할을 바꾸는 API 는 없다.
- 감사 · 이력에 남는 "조정한 관리자"(재고 조정 `adminMemberId` 등)도 같은 `member.id` 다.

### 11-3. 초기 관리자 시드

| 설정 (`auth.admin-seed.*`) | 환경변수 | 규칙 |
|-----------------------------|----------|------|
| `email` | `ADMIN_SEED_EMAIL` | 비면 시드하지 않는다. 254자 이하 · 도메인에 점이 있는 형식, 소문자로 저장 |
| `password` | `ADMIN_SEED_PASSWORD` | 10~64자, 영문 · 숫자를 1자 이상씩 포함한 공백 없는 ASCII(가입은 8자 — 관리자는 탈취 비용이 커 길게) |
| `name` | `ADMIN_SEED_NAME` | 비면 `관리자`, 앞뒤 공백 제거 후 50자 이하 |

- 값은 Vault 에서 받는다(`secret-management.md`). yml 은 `${ADMIN_SEED_EMAIL:}` 플레이스홀더뿐이고 실제 값을 저장소에 쓰지 않는다.
- 기동 직후 `adapter/in/bootstrap/AdminSeedRunner`(ApplicationRunner)가 한 번 부른다. **멱등이다** — 같은 이메일의 관리자가 있으면 아무것도 바꾸지 않는다(비밀번호를
  덮어쓰지 않는다). 그래서 첫 배포 뒤 값을 지워도 되고, 남겨 둬도 매 기동이 같은 결과다. 동시에 뜬 다른 인스턴스가 먼저 넣었으면(유니크 키) 건너뛴다.
- **설정이 틀리면 기동을 멈춘다** — 이메일 · 비밀번호 중 하나만 있음, 비밀번호 · 이메일 · 이름 규칙 위반. 예외 메시지에 값을 싣지 않는다.
- **같은 이메일의 고객이 있으면 승격하지 않고 warn 만 남긴 채 기동한다(`CUSTOMER_EXISTS`).** 기동을 멈추지 않는 이유 — 이것은 설정이 아니라 데이터 상태이고,
  관리자 이메일을 아는 누군가 먼저 고객 가입을 해 두는 것만으로 auth-service(고객 로그인 포함) 기동을 막을 수 있게 되기 때문이다. 다른 이메일로 다시 시드한다.
- 로그는 진입점(`AdminSeedRunner`)이 남기는 결과 한 줄뿐이다 — `admin seed result=CREATED email=ad***@e***.com`(`CUSTOMER_EXISTS` 만 warn).
  이메일은 마스킹(`MemberMasking`, `api-design-guide.md` §2-4)하고 비밀번호 · 이름은 남기지 않는다. `AdminSeedProcessor` 는 memberId 를 debug 로만 남긴다.
- 규칙 판정은 `AdminSeedProcessor#validate`, 순서(판정 → 트랜잭션 밖 BCrypt → 저장 트랜잭션)는 `AdminSeedFacade` 다.
- **운영 주의**
  - 시드 이메일은 외부에 알려지지 않은 주소로 한다 — 대표 메일 · CS 주소처럼 공개된 주소는 남이 먼저 고객으로 가입해 시드를 막거나(`CUSTOMER_EXISTS`) 대입 대상이 된다.
  - **`CUSTOMER_EXISTS` warn 은 경보로 받는다.** 정상 배포에서는 나지 않고, 나면 관리자 계정이 만들어지지 않은 채 기동한 것이다(누군가 그 이메일을 선점했을 수 있다).
- 관리자 추가 · 비활성화 · 본인 비밀번호 변경은 #193 이다 (`POST /api/v1/admin/admins`, `PATCH /api/v1/admin/admins/{memberId}`, `PATCH /api/v1/admin/me/password`).
  어드민은 상품을 파는 사업자의 직원 계정이다. 고객 이메일은 관리자로 승격하지 않는다. 마지막 활성 대표 관리자(`ADMIN`·`OWNER`)는 끄지 못한다(409 `AUTH_031`,
문구는 #237 전까지 "마지막 관리자는 …" 그대로). 매니저·스태프는 대표 관리자 수와 무관하게 끌 수 있다(§3-1). 대표 관리자 계정은 활성 대표 관리자만 끈다(403 `AUTH_046`).
추가·비활성화는 `STAFF_MANAGE`, 본인 비밀번호는 `OPERATOR` 다.
  운영자 목록 · 역할 변경 · 사용 여부 변경(`GET /admins` · `PATCH /admins/{memberId}/role` · `PATCH /admins/{memberId}/status`)은 #236 PR-B1 이다(§3-1).
  역할 변경과 정지(`active=false`)도 같은 컷오프를 쓴다 — 바뀐 역할은 다시 로그인한 새 토큰부터 적용되고, 옛 토큰은 게이트웨이에서 끊긴다.
  **컷오프 쓰기가 실패하면 역할 · 상태는 이미 바뀐 채 503 `AUTH_013` 이고, 옛 토큰은 만료(최대 access 수명)까지 옛 권한으로 남는다.** 같은 요청을 다시 보내면
  (같은 값 · 같은 상태라도) 컷오프를 다시 써 복구한다. 재활성화(`active=true`)는 컷오프를 쓰지 않는다.
  비밀번호 변경 · 비활성화는 Redis `auth:admin-access-cutoff:{memberId}` 에 다음 초를 쓰고, 게이트웨이가 관리자 토큰의 `iat` 가 그 시각보다 이르면 004 로 끊는다.
  본인 요청의 `jti` 는 로그아웃 차단 목록에도 넣는다. 다른 관리자를 끌 때는 그 사람의 jti 를 저장하지 않으므로 컷오프만 쓴다.
  컷오프는 로그아웃 차단과 같이 게이트웨이만 본다. 서비스로 직접 붙는 호출은 만료까지 옛 토큰이 남는다. 보관 TTL 은 access 수명 상한 + 시계 오차(기본 61분)다.
  컷오프 쓰기가 실패하면 계정 변경은 반영된 채 503 `AUTH_013` 이다.

### 11-4. 관리자 감사 로그 (공통 방식 · auth 영속화 #192)

관리자 행위는 **구조화된 감사 로그 한 줄**로 남긴다. auth-service 는 같은 네 칸을 DB(`auth.admin_audit_log`)에도 남기고 조회 API 를 연다 (#192, 아래 "영속화").

```text
action=ADMIN_LOGIN actorMemberId=- target=member:4611686018427387904 result=FAILURE
action=MEMBER_SEARCH actorMemberId=4611686018427387904 target=members?role=ALL&page=0&size=20 result=SUCCESS
```

- **로거 이름은 `admin.audit`, 수준은 INFO** 다 — 로그 수집기가 로거 이름으로 따로 모아 보관 기간을 앱 로그와 다르게 둘 수 있게 나눈다.
- 칸은 언제나 `action · actorMemberId · target · result` 넷이고 이 순서다. 모르는 칸은 `-`, 값에 공백을 넣지 않는다.
  - `action` — 대문자 스네이크(`ADMIN_LOGIN` · `MEMBER_SEARCH` 등, 정본은 `AdminAuditAction`). 로그 검색 키라 한번 정한 이름을 바꾸지 않는다.
    관리자 OTP(#238)는 `ADMIN_OTP_ENROLL`(등록 확인) · `ADMIN_OTP_DISABLE` · `ADMIN_OTP_RECOVERY_REGENERATE` 이고 대상은 `member:<본인 id>` 다. 성공 · 실패를 모두 남기되
    판정 전 실패(시도 제한 429 · 계수기 장애 503)는 감사에 남기지 않는다. 비밀 · 코드 · 복구 코드 · 비밀번호는 싣지 않는다. 등록 시작(비밀 발급)은 확인 전에는 아무것도 켜지지 않아 남기지 않는다.
    **로그인 2단계(#238 PR-B)는 `ADMIN_LOGIN_PASSWORD_VERIFIED`(1단계 비밀번호 통과)와 `ADMIN_LOGIN`(2단계 결과)을 쓴다** — 1단계 통과는 `target=member:<id> result=SUCCESS`, 2단계 성공은 `ADMIN_LOGIN` 성공,
    대상 관리자를 안 뒤의 2단계 실패(코드 틀림 · 재사용 · 그 사이 비활성화 · 잠금 대기)가 `ADMIN_LOGIN` 실패(`actorMemberId=- target=member:<id>`)다. 챌린지가 무효라 대상을 모르는 실패 ·
    2단계 시도 제한 429 · 계수기 장애 503 은 남기지 않는다. TOTP 였는지 복구 코드였는지는 싣지 않는다 — 감사 조회 결과로 어떤 코드를 썼는지 드러나지 않게.
    동료 OTP 복구는 `ADMIN_OTP_PEER_RECOVERY` 로 행위자 memberId · 대상 `member:<id>` · 결과만 남긴다. 비밀번호·TOTP·복구 코드·비밀은 남기지 않는다. Redis 컷오프 실패 전에 DB 교체가 끝났으면 보안 상태 변경 자체는 성공으로 감사하고 503과 운영 경보를 별도로 남긴다.
    support-service 는 `SupportAdminAuditAction` 이 정본이다. 상담 지식은 `KNOWLEDGE_*`(대상 `knowledge:<문서 id>`), 상담 대화(#471)는 `CONVERSATION_ASSIGN`(본인 수락 · 지정 배정 · 재배정) ·
    `CONVERSATION_STATUS_CHANGE`(해결 · 종료) · `CONVERSATION_MESSAGE_SEND`(상담원 답장, 보낼 때마다 · 재생 포함, 메시지 읽기는 감사하지 않음)이고 대상은 `conversation:<대화 id>` 다. 낙관 충돌 재시도를 거친 최종 결과 한 줄만 남기며, 고객 메시지 · 고객 정보는 싣지 않는다.
    AI 답변 피드백 등록(#472)은 `CS_MESSAGE_FEEDBACK_CREATE`(대상 `conversation:<대화 id>`, 같은 내용의 200 재생 · 동시 등록 재판정을 거친 최종 결과 한 줄)이다. 사유 · 메모(자유 입력) · 메시지 본문은 싣지 않는다. 개선 목록 · 집계 · 대화의 AI 답변 목록 읽기는 감사하지 않는다.
    본문 보존 보류(#470)는 `CONVERSATION_RETENTION_HOLD_PLACE` · `CONVERSATION_RETENTION_HOLD_RELEASE`(대상 `conversation:<대화 id>`, 무변경 재요청 포함)다. 사유 코드는 싣지 않는다 — 보류 테이블에 남는다. 조회는 감사하지 않는다.
  - `actorMemberId` — 행위한 관리자의 `member.id`(access 토큰의 `sub`). 요청 본문 값을 쓰지 않는다.
  - `target` — 대상 리소스 · 조건(`member:<id>` · `members?role=..&page=..&size=..` · `admins?active=ALL|true|false&page=..&size=..`).
    운영자 계정 관리(#236 PR-B1)는 `ADMIN_SEARCH`(목록) · `ADMIN_ROLE_CHANGE` · `ADMIN_REACTIVATE` 이고 정지는 기존 `ADMIN_DEACTIVATE` 다. 대상은 `member:<id>` 다.
    **역할 변경 감사에는 바꾸기 전 · 뒤 역할이 없다** — 네 칸 형식 밖이라 싣지 않는다. 누가 언제 어느 계정의 역할을 바꿨는지만 남고, 무엇에서 무엇으로는
    현재 역할(운영자 목록)로만 알 수 있다. **알려진 한계: 새 역할이 남지 않아 대표 관리자(OWNER) 부여를 감사만으로 추적할 수 없다** — 운영자 추가(`ADMIN_CREATE`)도
    역할을 싣지 않는다. 역할 이력 표 또는 target 확장(예: `member:<id>#role=OWNER`)은 후속에서 정한다.
  - `result` — `SUCCESS` · `FAILURE`. 실패 이유(회원 없음 · 비밀번호 틀림 · 고객 계정)는 나누지 않는다.
- **운영자 권한 거부 (#236)** — 운영자 역할 토큰(`ADMIN`·`OWNER`·`MANAGER`·`STAFF`)의 403(URL 층 · `@PreAuthorize` 둘 다)은 security-core 가
  `action=ADMIN_ACCESS_DENIED actorMemberId=<sub> target=admin-api?method=<METHOD>&resource=<자원> result=FAILURE` 한 줄로 남긴다(`AdminAccessDeniedAudit`).
  자원은 `/api/v1/admin/` 바로 아래 한 구간(`[a-z0-9-]` 가 아니면 `unknown`, 어드민 경로가 아니면 `non-admin`)뿐이고 식별자 · 쿼리 · 본문 · 토큰 · jti 는 싣지 않는다.
  고객 · 서비스 토큰의 거부와 익명 401 은 감사하지 않는다(기존 로그만). DB 영속화는 없다 — 로그 줄이 정본이다.
  폭주 억제: 같은 (행위자, 메서드, 자원)은 `security.admin-audit.access-denied.window`(기본 1분, 1초~1시간)에 한 줄, 기억하는 키는
  `security.admin-audit.access-denied.max-keys`(기본 1,000, 1~100,000)까지다. 차면 만료 키를 비우고, 그래도 차 있으면 새 키는 남기지 않고
  창마다 WARN `admin access denied audit suppressed` 로 억제 누계만 남긴다. **억제 상태는 인스턴스 메모리라 재시작 · 다중 인스턴스에서는 줄 수가 그만큼 늘 수 있다.**
  고객 토큰의 어드민 경로 탐색 탐지는 별도 이슈 후보다.
- **개인정보 · 비밀을 싣지 않는다** — 이메일 · 이름 · 전화 원문, 비밀번호 · 토큰, 검색어 원문. 관리자 로그인 실패는 이메일 원문 대신 그 이메일이 관리자 계정일 때만
  `target=member:<id>` 를 남긴다(고객 memberId 는 남기지 않는다) — 한 관리자 계정에 몰리는 대입을 찾을 수 있게.
- 쓰는 방식 — 아래 "어드민 쓰기 감사 공통 장치 (#163)" 를 따른다. 기본은 서비스의 `domainlayer/adminaudit` Processor 가 security-core 의 `AdminAuditLog` 를 부르는 것이고,
  out-port(`AdminAuditPort`) · `adapter/out/log` 어댑터는 **DB 싱크가 있는 서비스(auth)만** 둔다. auth 는 Facade 가 포트를 직접 주입하지 않고 `AdminAuditProcessor` 를 부른다
  (ArchUnit H11 — Facade 는 out-port 를 쓰지 않는다). auth 의 DB 싱크(`REQUIRES_NEW`)는 업무가 끝난 뒤(트랜잭션 밖) 부른다. 실패 로그의 대상 선택 같은 감사 정책은 Processor 에 둔다.
  operations 의 작업 취소는 `JobAdminAuditProcessor` 가 `AdminAuditLog` 를 직접 쓴다(DB 싱크 없음). order 도 `OrderAdminAuditProcessor` 가 직접 쓴다 — DB 싱크가 없어 감사 Port/로그 Adapter 를 두지 않는다.
  업무 이력이 이미 DB 에 있는 행위(재고 조정 이력 #86 · SKU 원가 이력 #361 등)는 그 이력이 감사의 정본이고, `admin.audit` 줄도 함께 남긴다(아래 C′).
- **영속화 (auth-service, #192)** — `AdminAuditPort` 계약은 그대로이고 구현이 `adapter/out/persistence/AdminAuditLogRepositoryAdapter` 다.
  - 계정 생성 · 비활성화 · 본인 비밀번호 변경은 `@AdminAudited`로 선언하고 기존 `AdminAuditProcessor → AdminAuditPort → 로그 + DB` 경로만 쓴다 (#163).
    역할 변경은 `ADMIN_ROLE_CHANGE`, 사용 여부 변경(`PATCH /admins/{memberId}/status`)은 선언이 행위 하나만 담아 `ADMIN_DEACTIVATE` 로 선언하고
    Facade 가 `active=true` 일 때 `ADMIN_REACTIVATE` 줄을 쓴다 (#236 PR-B1). 역할 변경 · 정지 SUCCESS 는 저장과 컷오프까지 끝난 뒤다.
    생성 SUCCESS는 업무 DB 커밋 뒤이며 이후 Presenter 실패로 뒤집지 않는다. 비활성화 · 비밀번호 변경 SUCCESS는 DB 변경과 필수 cutoff · 현재 jti 차단까지 완료한 뒤다.
    업무 RuntimeException(필수 Redis 단계 포함)은 기존 예외를 그대로 반환하고 FAILURE를 한 번 시도한다. 검증 400 · 보안 401 · 진입 인가 403은 무감사이며 업무 AUTH_046은 감사한다.
    이 세 행위의 감사 Port RuntimeException과 진단 로거 실패는 업무 결과를 바꾸지 않는다. 진단에는 고정 action · actor ID · 예외 타입만 남기고 메시지 · cause · stack은 싣지 않는다.
    DB 감사 저장 · 커밋 장애 진단에도 예외 원문을 싣지 않는다.
  - OTP 등록 시작은 `@AdminAuditExempt`(확인 전 임시 비밀만 생성), 확인·해제·재발급·동료 복구는 기존 네 행위를 `@AdminAudited`로 선언한다 (#163).
    본인 세 행위는 admission 뒤 업무와 정리까지 정상 반환하면 SUCCESS다. admission의 429·저장소 503은 무감사지만 admission 이후 등록 조회 503은 FAILURE다.
    실제 Processor가 discard/reset의 AUTH_013을 best-effort로 삼키면 정상 응답·SUCCESS를 유지한다. 예상 밖 정리 RuntimeException은 원래 오류를 전파하고 FAILURE를 한 번 시도한다.
    DB는 이미 커밋됐을 수 있으므로 FAILURE는 롤백 증거가 아니다. 성공 감사와 Presenter는 업무 catch 밖에 있어 응답 조립 실패가 FAILURE를 더하지 않는다.
    동료 복구는 DB 교체 직후 SUCCESS이며 뒤의 필수 cutoff가 실패해도 SUCCESS만 유지한다. 감사 Port 장애가 cutoff를 건너뛰거나 코드 응답을 막지 않는다.
    계정 세 행위와 OTP 네 행위의 감사 Port·진단 로거 RuntimeException은 업무 결과를 바꾸지 않는다. 공통 진단 문구는 `admin audit failed`이며
    action·actor ID·예외 타입만 남긴다. 동료 cutoff 진단도 actor/target ID·예외 타입만 남기고 메시지·cause·stack을 싣지 않으며 로거 실패로 원예외를 바꾸지 않는다.
    등록 비밀·이메일을 포함한 URI와 복구 코드 응답은 no-store이고 원문 재조회가 없다. 등록 확인 응답을 잃으면 이미 등록됐을 수 있어 같은 요청은 AUTH_037일 수 있다.
    등록 비밀을 가진 사용자는 다음 유효 TOTP로 복구 코드를 재발급할 수 있다. 재발급은 이전 코드를 모두 무효화하고, 새 응답을 잃으면 TOTP 또는 동료 복구가 필요할 수 있다.
    해제 재시도의 AUTH_036은 앞선 해제 실패의 증거가 아니다. 동료 복구는 TOTP 비밀을 반환하지 않으며 cutoff 실패·응답 유실 뒤 새 증명으로 다시 복구할 수 있으나
    같은 요청의 멱등 재생·동일 코드 재전송·응답 보관·cutoff 자동 재시도는 보장하지 않는다.
  - 업무 DB · 감사 DB · 로그는 서로 원자적이지 않은 best-effort 기록이다. 업무 커밋 후 프로세스 종료나 로그 장애로 감사가 누락될 수 있고 자동 재적재는 없다.
    Redis 장애의 FAILURE는 DB 롤백을 뜻하지 않는다. 계정 변경은 이미 커밋됐을 수 있으며 cutoff 자동 복구는 없다.
    비활성화 재시도는 AUTH_033, 이전 비밀번호 재시도는 AUTH_032로 cutoff 전에 끝날 수 있으므로 503 재시도만으로 복구된다고 안내하지 않는다.
  - 순서: `admin.audit` 로그 한 줄(`AdminAuditLogAdapter`)을 **먼저** 남기고 `auth.admin_audit_log` 에 한 행을 더한다. 칸 값은 `AdminAuditRecord` 팩토리 한 곳에서 만든다 —
    로그 줄과 행이 같은 값이다. 로그 어댑터는 지우지 않는다(수집기 형식 · 다른 서비스와 같은 줄 · DB 장애 때의 증거).
  - DB 쓰기는 `REQUIRES_NEW` 짧은 트랜잭션이고 예외는 그 바깥에서 삼킨다 — 감사 저장 실패가 로그인 · 조회 응답을 바꾸지 않는다(로그인 실패 응답이 달라지면
    계정 존재가 드러난다). 실패하면 error 한 줄(행위 · 관리자만)을 남기고 그 기간은 로그 줄이 정본이다. 뒷날 업무 트랜잭션 안에서 불려도 업무를 rollback-only 로
    만들지 않고, 업무가 롤백돼도 감사 행은 남는다. 단 업무 트랜잭션 안에서 부르면 스레드가 커넥션 2개를 잡는다 — 지금 호출자는 모두 트랜잭션 밖이다.
  - **행위자도 대상도 없는 기록은 행을 만들지 않는다** — 없는 이메일 · 고객 계정으로 관리자 로그인에 실패하면 로그 한 줄(`target=-`)만 남는다.
    인증 전 요청이라 이메일을 바꿔 가며 반복하면 행이 끝없이 쌓이기 때문이다. 노린 관리자 계정이 있는 실패(`target=member:<id>`)는 행으로 남는다.
  - 테이블은 append-only 이고 개인정보가 없다 — 행위 · 관리자 memberId(모르면 null) · 대상 · 결과 · 시각. 엔티티는 `@Immutable`, 조회 · 추가 리포지토리는 `JpaRepository` 가 아니라
    `Repository` 를 상속해 `saveAndFlush` 와 조회만 연다. DELETE 문장은 보관 정리 리포지토리(`AdminAuditLogRetentionRepository`)만 연다. 행위는 문자열 칼럼이다
    (행위를 더할 때 check 제약 DDL 이 생기지 않게). 결과만 check 로 막는다.
  - **보관 기간은 기본 2년**이다 (`auth.admin-audit.retention.period`, `P2Y`). 개인정보의 안전성 확보조치 기준 접속기록 **최소** 보관(1년, 대규모 · 고유식별 · 민감정보는 2년)을 덮는다.
    1년 미만이면 기동하지 않는다(`AdminAuditRetentionProperties` — 평년 1월 1일 기준으로 달력 1년 미만을 거절한다. 365일은 통과하고 364일은 막힌다).
    정리 스케줄러 `AdminAuditLogRetentionScheduler` → `AdminAuditLogRetentionSchedulerUseCase` → `AdminAuditLogRetentionSchedulerFacade`(배치마다 트랜잭션) → Processor 가 `id < 컷오프 아이디` 인 행만 배치로 지운다.
    컷오프는 `SnowflakeIdGenerator.lowestIdAt(지금 - 보관 기간)` 이라 그 밀리초의 행은 남고, 더 이전 행만 지워진다. `created_at` 인덱스는 두지 않는다.
    한 번에 `batch-size`(기본 1000)건, 한 실행은 `max-batches-per-run`(기본 50)까지다. 삭제는 멱등이라 인스턴스가 여럿이어도 분산 락을 두지 않는다.
    한 배치가 실패하면 그 실행은 멈추고 다음 주기가 남은 행을 다시 집는다.
  - **운영 DB 권한 (#286).** 이 테이블만 스키마 공통 DML(`service-inventory.md` §4-2)에서 좁힌다. UPDATE 는 주지 않는다.
    DELETE 문장은 정리 배치 한 곳이다. 배포 DB 로그인은 아직 서비스·용도별로 나뉘지 않는다(#82, 분리는 #258)라 정리 배치도 앱과 같은 로그인을 쓴다.
    그래서 그 로그인에 이 테이블의 **INSERT · SELECT · DELETE** 를 준다. "정리 배치에만 DELETE" 는 코드 경로로 지킨다 — 요청 처리 리포지토리에는 삭제 메서드가 없다.
    앱 로그인을 INSERT · SELECT 만 두고 DELETE 를 다른 로그인에 주려면 DataSource 가 둘이어야 한다. #258 에서 계정을 나눌 때 이 테이블의 DELETE 를 정리 배치 로그인으로 옮긴다.
    그 전까지 로그인 둘을 만들지 않는다.
  - **접속기록 범위 (#286).** 안전성 확보조치 기준의 접속기록 항목은 식별자 · 접속일시 · 접속지 · 처리한 정보주체 · 수행업무다.
    이 테이블이 맡는 것은 **식별자(`actor_member_id`) · 접속일시(`created_at`, Snowflake 아이디) · 수행업무(`action`) · 대상 리소스(`target`) · 결과** 다.
    - **접속지(IP) 칸은 넣지 않는다.** 게이트웨이는 하류에 IP 원문을 넘기지 않고 HMAC 만 넘긴다(#135, §8). 원문을 행에 넣으면 하류가 개인정보(접속지)를 저장하고,
      "행에 개인정보가 없어 이 조회는 감사하지 않는다" 는 전제가 깨진다. 조회마다 행이 늘어나는 순환도 생긴다. HMAC 은 법정 접속지를 대신하지 않는다.
    - **처리한 정보주체 칸도 새로 두지 않는다.** 로그인 실패의 `target=member:<id>` 는 노린 관리자 계정이지 열람한 정보주체가 아니다.
      회원 목록 조회의 `target` 은 조건 문자열이라 정보주체 식별자가 아니다.
    - 그래서 이 테이블은 법정 접속기록을 **혼자 채우지 않는다.** 범위는 관리자 행위 감사다. 접속지와 정보주체 열람 기록은 이 테이블 밖이다.
  - **남은 위험** — 관리자 로그인에는 아직 시도 제한이 없다(#66). 노린 관리자 계정이 있는 실패는 반복하면 행이 늘어난다. 보관 정리가 기간이 지난 행을 지우므로 무한히 쌓이지는 않는다.
    #66 이 관리자 로그인을 대상으로 삼을 때 IP 단위 제한은 게이트웨이 시도 제한(#135)을 보고, 이 테이블에 IP 를 넣지 않는다.
  - 조회는 `GET /api/v1/admin/audit-logs`(ADMIN, `api-design-guide.md` §2-4). 조건은 `action` · `actorMemberId` · `target`(완전 일치) · `result` 다.
    로그인 실패는 행위자가 null 이라 `actorMemberId` 만으로는 한 계정을 노린 실패를 못 고른다. `action=ADMIN_LOGIN&target=member:<id>&result=FAILURE` 로 고르고,
    `(target, id)` 인덱스를 둔다. 이 조회 자체는 감사하지 않는다 — 행에 개인정보가 없고, 남기면 조회마다 행이 늘어난다.
    응답의 `actorDisplayName` · `targetDisplayName` 은 저장된 행이 아니라 조회 시 회원 이름을 마스킹해 붙인다 (#322, `api-design-guide.md` §2-4). 회원 목록 API 는 쓰지 않는다.
  - 다른 서비스(operations `JOB_CANCEL` 등)는 로그 한 줄만 남긴다. 서비스별 감사 DB 영속화는 하지 않는다 (#163 결정, 아래 "공통 장치").
- **서비스 전용 이력 테이블 사례 — delivery-service 배송비 정책 교체 이력 (#69).** 어드민 공통 감사 로그(DB)가 아직 없어 `delivery.shipping_policy_history`
  (+ 구간 스냅숏 `shipping_policy_history_area`)에 교체 전 · 후 값 · 교체한 관리자(`admin_member_id` — access 토큰의 memberId, 본문 값을 쓰지 않는다) · 시각을 남긴다.
  교체와 **같은 트랜잭션**이라 이력 저장이 실패하면 교체도 롤백된다 — 기록 없는 변경이 생기지 않는다(로그 한 줄 방식은 트랜잭션 밖이라 이 보장이 없다).
  조회는 `GET /api/v1/admin/shipping-policies/domestic/histories`(`FULFILLMENT_READ`, `api-design-guide.md` §6-2). append-only 라 고치거나 지우는 API 가 없다.
  `adminDisplayName` 은 auth-service 표시 이름 벌크 조회가 마스킹해 준 값이다 (#322). 원문 이름은 delivery 에 들어오지 않는다.
  #163 결정(C′)으로 이 표가 정본이고 `admin.audit` 줄(`SHIPPING_POLICY_DOMESTIC_REPLACE`)도 함께 남긴다(#163 PR-D).
- 적용 대상 (#6 · #238): 관리자 로그인 성공 · 실패(`AdminAuthWebFacade` — 1단계 · 2단계), 어드민 회원 목록 조회(`MemberAdminFacade` — 마스킹했어도 개인정보를 읽는 행위다).
- 적용 대상 (#212): 어드민 작업 취소 성공 · 실패(`JobAdminFacade` → `JobAdminAuditProcessor` → `AdminAuditLog` — `action=JOB_CANCEL target=job:<id>`). 취소의 시도별 트랜잭션과 재시도가 끝난 뒤 최종 결과만 한 번 남긴다.
  취소 반영 후 응답 재조회가 실패해도 취소 자체는 `SUCCESS` 다. `JobAdminController#cancel` 은 `@AdminAudited` 를 선언하고, 행위자는 access 토큰의 memberId 다. 작업 목록 · 상세 조회는 남기지 않는다 —
  payload · 결과 · 오류에 개인정보 원문을 두지 않는 규칙(`architecture-guide.md` §10)이라 읽기가 개인정보 열람이 아니다. 결과 파일 링크 발급(#212 PR-E)은 남긴다.
- 적용 대상 (#17): 어드민 주문 목록 · 상세 조회와 상태 변경(`OrderAdminFacade` → `OrderAdminAuditProcessor` → `AdminAuditLog`). 목록은 `action=ORDER_SEARCH target=orders?status=..&from=..&to=..&page=..&size=..`,
  상세는 `action=ORDER_VIEW target=order:<id>`(마스킹했어도 받는 분 · 기본 주소 · 맞춤 입력값을 읽는 행위다), 상태 변경은 `action=ORDER_STATUS_CHANGE target=order:<id>` 이고
  일괄 변경은 주문마다 한 줄이다(이미 그 상태라 그대로 둔 것도 `SUCCESS`). 바꾼 상태 · 사유는 감사 줄에 싣지 않는다 — 정본은 같은 트랜잭션의 주문 상태 이력이다.
  `OrderAdminController#changeStatus` · `changeStatuses` 는 `@AdminAudited(action = "ORDER_STATUS_CHANGE")` 를 선언한다. Facade 는 `Propagation.NEVER` 로 업무 트랜잭션 밖을 지키고,
  상태 변경 결과가 확정된 뒤 감사한다 — 단건 변경 뒤 응답 재조회만 실패해도 변경 자체는 `SUCCESS` 다. 낙관적 충돌 뒤 같은 목표 상태가 확인되면 그대로 두기 성공으로 본다.

#### 어드민 쓰기 감사 공통 장치 (#163)

어드민 쓰기가 감사 줄 없이 늘어나지 않게 공통 유틸 · 선언 애노테이션 · 스모크 가드를 둔다. 줄 형식은 위 네 칸 그대로다.

- **공통 유틸 — security-core `com.commercefoundry.security.audit.AdminAuditLog`** (static). `write(action, actorMemberId, target, succeeded)` · `target(type, id)` · `target(type, key)`.
  - 로거 `admin.audit`, INFO, `action={} actorMemberId={} target={} result={}` — auth `AdminAuditLogAdapter` 와 글자 하나 다르지 않다(수집기 파서 계약). `null` 은 `-`.
  - `action` 이 `^[A-Z][A-Z0-9_]{0,63}$` 가 아니면 `IllegalArgumentException`(호출 코드의 버그). `target` 의 `type` · `key` 는 `[a-z0-9-]+` 가 아니면 `IllegalArgumentException`.
    예외 메시지에는 원문을 싣지 않는다(이름 · 길이만).
  - `write` 는 `target` 전체 모양을 본다 — `null`(`-`) · `<type>:<key>` · 조회 조건 `<type>?<k>=<v>&...` 만 받는다(정규식 `^[a-z0-9-]+(?::[a-z0-9-]+|\?[A-Za-z0-9=&_:.-]*)?$`).
    조회 조건 문자는 auth `MEMBER_SEARCH` · order `ORDER_SEARCH`(`Instant` 기간 포함)가 쓰는 것만 연다. 맞지 않으면 일부를 고치지 않고 **통째로 `-`** 로 남기고, 원문 없는 WARN(행위 · 길이)을 남긴다 —
    이메일 · 한글 이름 · 서식 문자(U+202E · U+200B) · `;` 같은 값이 감사 줄로 새지 않게 한다.
  - **실제 트랜잭션과 동기화가 모두 활성화된 호출만 커밋 결과로 기록한다.** `isActualTransactionActive()` · `isSynchronizationActive()` 가 모두 참이면 줄을 미뤘다가
    `afterCompletion` 에서 **커밋됐고 `succeeded` 일 때만 `SUCCESS`**, 롤백 · 결과 모름이면 `FAILURE` 로 남긴다 — 롤백된 쓰기가 `SUCCESS` 로 남지 않는다. 그 밖에는 바로 쓴다.
    `NEVER` · 실제 트랜잭션 없는 `SUPPORTS` 범위에 Spring 기본값(`SYNCHRONIZATION_ALWAYS`)이 만든 빈 동기화는 업무 트랜잭션이 아니다. 이미 확정한 업무 결과를 즉시 남기므로
    그 뒤 응답 재조회가 실패해도 빈 범위의 종료 결과가 감사 결과를 뒤집지 않는다. 배송처럼 호출자가 응답 실패를 `succeeded=false` 로 판정하는 계약은 그대로 `FAILURE` 다.
    실제 Facade 트랜잭션(H2)의 커밋 · 롤백 · 커밋 시점 실패(`UnexpectedRollbackException`) 경로는 product `CategoryAdminAuditIntegrationTest` 가 본다(#163 PR-B).
    예외는 auth 의 DB 싱크다 — `REQUIRES_NEW` 로 따로 저장하므로 지금처럼 트랜잭션 밖에서 부른다.
  - spring-tx 는 `compileOnly` 다. 감사를 남기는 서블릿 서비스는 persistence-core 로 이미 가진다. 리액티브 게이트웨이는 이 클래스를 부르지 않는다(불려도 spring-tx 가 없으면 바로 쓴다).
- **선언 — `@AdminAudited(action = "...")` · `@AdminAuditExempt(reason = "...")`** (같은 패키지, METHOD · RUNTIME). 애노테이션은 줄을 쓰지 않는 선언이다.
  실제 줄은 Facade → 서비스 `adminaudit` Processor 가 `AdminAuditLog.write` 로 쓴다.
- **서비스 쪽 구성** — 서비스당 `domainlayer/adminaudit`(application 만): `<Svc>AdminAuditAction` enum + `<Svc>AdminAuditProcessor`. Port/Adapter 는 DB 싱크가 있을 때만(auth).
  **operations 부분 통합 (#163 R1, #597, #599)**: `OperationsAdminAuditAction`·`OperationsAdminAuditProcessor`는 프로필 `STORE_PROFILE_UPDATE`, 법적 문서
  `LEGAL_DOCUMENT_DRAFT_SAVE`·`LEGAL_DOCUMENT_PUBLISH`, 푸터 `STORE_FOOTER_DRAFT_SAVE`·`STORE_FOOTER_PUBLISH`, 상단 메뉴 `STORE_NAVIGATION_DRAFT_SAVE`·`STORE_NAVIGATION_PUBLISH`를 소유한다.
  enum은 전체 서비스 선언 집합이 아닌 이관한 네 컨텍스트의 부분집합이다.
  JOB 취소·결과 다운로드와 CAMPAIGN 미리보기·관리는 컨텍스트의 기존 경로(`JobAdminAuditProcessor` · `CampaignAdminAuditProcessor`)를 유지하며 서비스 전체 감사 통합은 후속 범위다.
  프로필 입력 검증 400은 감사하지 않으며, 저장 성공·버전 충돌 실패에는 본문 없이 `store-profile:1`만 기록한다.
  행위자는 컨트롤러의 `@AuthenticationPrincipal MemberPrincipal` 에서 꺼낸다 — 감사에만 쓰면 UseCase 마지막 인자 `long actorMemberId`, 업무 데이터(이력 표의 관리자 칸 등)면 Command 에 싣는다.
  요청 본문 값을 행위자로 쓰지 않는다. 컨트롤러의 `@AdminAudited.action()` 집합과 enum 값 집합이 같은지 서비스 테스트가 본다(operations는 이관한 네 컨트롤러만 비교한다).
  **target 은 업무 호출 전에 만든다** — 경로 변수 · Command 의 식별자로 `AdminAuditLog.target(...)` 을 먼저 만들어 두어야 업무가 예외로 끝나도 같은 대상으로 `FAILURE` 를 남긴다.
- **프로필·법적 문서·푸터·상단 메뉴 감사 경계 (#566·#569·#597·#599·#163 R1)** — 네 AdminFacade가 공통 `OperationsAdminAuditProcessor`를 호출한다.
  `@AdminAudited` 선언, 실제 JWT 행위자, 고정 허용 코드 대상 `legal-document:{terms|privacy}-{ko|en}`, 네 칸 형식과 본문 금지는 동일하다.
  adapter 트랜잭션 완료와 Presenter 조립이 모두 성공한 뒤 `SUCCESS`를 기록한다. Presenter 실패는 기존대로 `FAILURE`이며 DB 변경이 이미 커밋됐을 수 있다.
  프로필 사전 validate는 감사 범위 밖이고 법적 문서 도메인 키 검증 실패는 범위 안이므로 `target=- result=FAILURE`다. HTTP 본문 검증 400·401·403은 진입 전이라 감사하지 않는다.
  푸터 쓰기의 업무 실패는 고정 대상 `store-footer:1`로 기록한다. 링크 URL·표시명·저작권 문구는 감사·진단에 싣지 않는다.
  상단 메뉴 초안 저장·게시(#599)도 같은 경계로 고정 대상 `store-navigation:1`에 기록하며 항목 key·URL·표시명·설명·카테고리 아이디는 싣지 않는다.
  성공 감사는 업무 try 밖에서 한 번만 호출한다. 공통 Processor가 동기 writer의 RuntimeException을 격리하고, 진단도 실패하면 격리해 업무 응답·원래 예외를 보존한다.
  진단에는 코드가 정한 action·actorMemberId·예외 타입만 남기며 message·cause·stack·target·입력 본문은 전달하지 않는다.
  보호 범위는 현재 동기 HTTP 경로다. 외부 실제 트랜잭션에서 나중에 실행되는 afterCompletion 콜백 장애까지 보호하는 전역 보장은 아니다.
  감사만을 위한 새 DB 테이블은 만들지 않는다. 반복 게시 응답·업무 트랜잭션·권한·네 칸 형식은 그대로다.
- **가드 — `ResourceServerSmokeTestSupport.adminWriteHandlersDeclareAudit()`** (서비스 `*SecuritySmokeTest` 가 상속). 실제 매핑 중 `/api/v1/admin` 아래의
  POST · PUT · PATCH · DELETE(메서드 조건이 없는 매핑 포함) 핸들러는 `@AdminAudited` 또는 `@AdminAuditExempt` 를 선언해야 한다. 둘 다 붙이거나, 행위 이름 형식이 틀리거나,
  면제 이유가 비면 실패다. 위반은 `클래스#메서드 [경로] → 고치는 법` 으로 알린다. 패키지 기준 ArchUnit 규칙은 두지 않는다(실제 매핑을 보는 런타임 가드 하나로 본다).
  - **대기 목록** — 아직 선언을 붙이지 않은 핸들러는 서비스가 `auditDeclarationPending()`(`Map<String, String>`)에 `"클래스#메서드"` → 맡은 이슈 표기(`"#163 PR-B"`)로 둔다.
    비어 있지 않으면 WARN 을 남긴다. 아래는 실패다 — 이슈 표기에 `#<번호>` 가 없음, 이미 선언했거나 없어진 항목(선언을 붙인 PR 이 목록에서 지운다),
    한 항목이 같은 이름의 쓰기 핸들러 둘 이상(오버로드)과 맞음(새 핸들러가 묻어 가지 않게). 새 핸들러를 대기 목록으로 넘기지 않는다.
    지금은 모든 서비스의 대기 목록이 비었다(product 는 #163 PR-C′ 에서 마지막 4건을 지웠다). 새 어드민 쓰기 핸들러는 처음부터 선언을 붙인다.
- **방식 C′(혼합)** — 업무 이력 표가 있는 행위(재고 조정 · SKU 원가 · 상품 초안 · 국내 배송비 정책 · 주문 상태 · 작업 취소)는 그 표가 정본이고, **그래도 `admin.audit` 줄을 한 줄 남긴다**
  (서비스를 가로지르는 검색 색인). 감사를 위해 새 이력 표를 만들지 않는다.
- **어드민 쓰기 API(`/api/v1/admin`)의 실패 기준** — UseCase 에 닿은 뒤의 업무 실패(404 · 409 · 5xx)만 `FAILURE` 다. 본문 검증 400 · 401 · 403 · 429 는 남기지 않는다.
  결과는 `SUCCESS` · `FAILURE` 둘이고 **errorCode 는 싣지 않는다**(네 칸 형식 유지).
  관리자 로그인 · OTP 의 기존 규칙(위 행위 설명, 관리자 429 는 요청마다 `target=- result=FAILURE` 한 줄 — §14)은 그대로다.
- **금지 필드** — 위 "개인정보 · 비밀" 에 더해 바꾼 값(가격 · 원가 · 수량 · 정책 본문 · 상태 · 사유 · 메모)을 싣지 않는다. 바뀐 값의 정본은 업무 이력 표다.
- **면제 대상** (`@AdminAuditExempt`) — 전시 미리보기(저장 없음) · 알림 읽음 · 온보딩 투어 기록(본인 상태) · OTP 등록 시작(확인 전에는 아무것도 켜지지 않는다). 그 밖의 면제는 리뷰에서 이유를 본다.
- **다른 서비스의 DB 영속화는 하지 않는다.** DB 에 남는 감사는 auth 의 `auth.admin_audit_log` 하나다. 다른 서비스는 로그 줄이 정본이고(업무 이력 표가 있으면 그 표), 필요해지면 별도 이슈로 본다.
- **행위 이름** — `<RESOURCE>_<VERB>` 대문자 스네이크. 로그 검색 키라 한번 정한 이름을 바꾸지 않는다. 동사는 `CREATE` · `UPDATE` · `DELETE` · `REORDER` · `REPLACE` · `ADJUST` · `REJECT` · `CANCEL` 처럼
  업무 동작 그대로 쓴다. 이름의 정본은 서비스의 `<Svc>AdminAuditAction` enum 이다. 아래 표에서 `*` 로 적은 이름은 맡은 PR 에서 확정한다.

| 서비스 | 행위 | 상태 |
|--------|------|------|
| auth | `ADMIN_LOGIN` · `ADMIN_LOGIN_PASSWORD_VERIFIED` · `MEMBER_SEARCH` · `ADMIN_SEARCH` · `ADMIN_CREATE` · `ADMIN_DEACTIVATE` · `ADMIN_REACTIVATE` · `ADMIN_ROLE_CHANGE` · `ADMIN_PASSWORD_CHANGE` · `ADMIN_OTP_ENROLL` · `ADMIN_OTP_DISABLE` · `ADMIN_OTP_RECOVERY_REGENERATE` · `ADMIN_OTP_PEER_RECOVERY` | 계정 5개(#236 PR-B1 역할 · 상태 포함)·OTP 4개 선언 완료, OTP 등록 시작 면제(#163) — 기존 Port · 로그 + DB 경로 유지 |
| order | `ORDER_SEARCH` · `ORDER_VIEW` · `ORDER_STATUS_CHANGE` · `CLAIM_SEARCH` · `CLAIM_VIEW` · `CLAIM_REFUND_RECONCILIATION_SEARCH` · `CLAIM_RETRY` · `CLAIM_REFUND_CONFIRM` · `CLAIM_COMPLETE` · `CLAIM_RETURN_APPROVE` · `CLAIM_RETURN_REJECT` · `CLAIM_CANCELLATION_REJECT` · `CLAIM_NO_REFUND_CONFIRM` · `CLAIM_ORDER_SETTLEMENT_VIEW` · `CLAIM_ORDER_SETTLE` | 사용 중 — 상태 변경 · 다시 시도(#17 A2b) · 수동 환불 확정 · 복원 생략 종결(#17 A3) · 결제 후 취소 거절(#17 A4 — SUCCESS 는 거절 기록 커밋 뒤, payment 무환불 판정 거부 052 · 053 · 054 · 078 도 false) · '환불 없음' 수동 확정(#795 — SUCCESS 는 거절 기록 커밋 뒤, 플래그 꺼짐 081 · payment 봉인 미확정 052 · 079 · 080 도 false, 메모 원문 없음) · 주문 정리(#695 PR-3 — 미리보기 GET 도 돈 대조를 보여 성공 · 실패를 남긴다. 실행 SUCCESS 는 정리 커밋 직후라 이어진 재고 복원 결과와 무관하다) · 반품 승인 · 거절(#17 B2c-2 — 승인 SUCCESS 는 결정 커밋 직후라 이어진 환불이 503 `ORDER_036` 이어도 SUCCESS 다. 수동 환불 확정 · 다시 시도는 이어지는 원격 단계(progress) 뒤에 기록해 036 이면 false — 이 차이를 알고 읽는다)(모두 실패도 false) 선언 · `OrderAdminAuditProcessor`와 `ClaimAdminAuditProcessor`의 직접 `AdminAuditLog` 호출(요청당 한 줄). 클레임은 JWT 관리자와 검증된 필터/ID만 기록하며 멱등키·항목·사유 원문·개인정보는 제외한다. 결정 사유는 클레임의 마지막 결정 칸과 #694의 `claim_decision`에 저장한다. 어드민 상세에는 사유와 시각을 제공하고 결정자 아이디와 직전 실패 코드는 내부 기록에만 둔다 |
| payment | `SETTLEMENT_MISMATCH_RESOLVE` (`settlement-mismatch:<id>`) | #219 PR3b. `SETTLEMENT_MANAGE` 의 실제 JWT 관리자, 성공 · 실패(404 · 409 포함) 한 줄. 트랜잭션 밖 Facade 가 `SettlementAdminAuditProcessor`(order 와 같은 직접 로그 방식)로 쓴다. 해소 사유 · 금액 · 결제키는 싣지 않는다 — 정본은 해소 이력 표(`settlement_mismatch_resolution`)다. 검증 400 · 401/403 은 업무 미도달이라 무감사. 서비스 행위 enum 은 아직 없다(order 와 같이 Processor 상수 + 컨트롤러 선언을 시험이 맞춘다) |
| operations | `SETTLEMENT_RECONCILE_REQUEST` (`settlement-reconcile?from=<날짜>&to=<날짜>`) | #219 PR3c. `SETTLEMENT_MANAGE` 의 실제 JWT 관리자, 성공 · 실패(409 꺼짐 · 기간 위반 400 포함) 한 줄. Facade 가 트랜잭션 안에서 `OperationsAdminAuditProcessor` 로 부르므로 커밋 뒤에 남고 롤백이면 FAILURE 다. 대상은 요청 기간(ISO 날짜)뿐이고 금액 · 결제키 · 주문번호는 없다. 행위 enum `OperationsAdminAuditAction` 과 컨트롤러 선언을 `OperationsAdminAuditProcessorTest` 가 맞춘다. 본문 형식 400(101 · 102 · 100) · 401/403 은 업무 미도달이라 무감사 |
| operations | `ASSISTANT_QUESTION_SUBMIT` (`assistant-question:<id>`) | #224. `REPORT_READ` 의 실제 JWT 관리자, 요청당 한 줄. 접수 · 같은 질문 재요청(동시 등록 승자 합류 포함)은 질문 ID 로 SUCCESS, 플래그 꺼짐 503 · 끝나지 않은 기간 400(104) · 입력 충돌 409 · 작업 엔진 거절 · 저장소 실패는 대상 없이 FAILURE. 트랜잭션 밖 Facade 가 `OperationsAdminAuditProcessor` 로 등록 결과가 확정된 뒤 쓴다. 기간 · 통화 · 요청 키 · 근거 리포트 ID 는 싣지 않는다. 요청 키 400(103) · 본문 형식 400(102) · 401/403 은 업무 미도달이라 무감사 |
| operations | `ASSISTANT_SALES_INQUIRY_SUBMIT` (`assistant-sales-inquiry:<id>`) | #224. `REPORT_READ` 의 실제 JWT 관리자, 요청당 한 줄. 접수 · 같은 문장 재요청(동시 등록 승자 합류 포함)은 문의 ID 로 SUCCESS, 플래그 꺼짐 · 모델 없음 503 · 문장 충돌 409 · 작업 엔진 거절 · 저장소 실패는 대상 없이 FAILURE. 요청 키(103) · 문장 형식(105) · 개인정보 표현(106) 400 은 업무 미도달이라 남기지 않는다. 질문 문장 · 요청 키는 기록하지 않는다 |
| operations | `ASSISTANT_FINDING_EXPLANATION_REQUEST` (`assistant-finding-explanation:<id>`) | #224. 탐지 결과 설명 접수 권한의 실제 JWT 관리자, 요청당 한 줄. 접수 · 같은 종류 재요청(동시 등록 승자 합류 포함)은 설명 ID 로 SUCCESS, 플래그 꺼짐 · 모델 없음 503 · 목록에 보이지 않는 종류 404 · 종류 충돌 409 · 작업 엔진 거절 · 저장소 실패는 대상 없이 FAILURE. 종류 형식(103) · 요청 키(104) 400 은 업무 미도달이라 남기지 않는다. 종류 · 요청 키는 기록하지 않는다 |
| operations | `JOB_CANCEL` · `JOB_RESULT_DOWNLOAD` | 취소 · 다운로드 발급은 `@AdminAudited` · `AdminAuditLog` 사용. 취소는 `JobAdminAuditProcessor` 직접 호출로 통일(#163 PR-E 일부). 알림 읽음(`markRead` · `markAllRead`) · 온보딩 투어 기록(`updateTour` · `updateTourLegacy`)은 본인 상태라 `@AdminAuditExempt` (#163 PR-E) |
| operations | `CAFE24_DETAIL_IMAGE_VIEW` (`transfer-job:<id>`) | #678. `REPORT_READ`·`CATALOG_READ`의 실제 JWT 관리자, 확인 주소 발급마다 성공·실패(404·409·410·503) 한 줄. `Cafe24DetailImageReviewProcessor`가 `AdminAuditLog`로 직접 쓴다. 대상은 요청에 적힌 취득 작업 아이디다. 주소·비공개 키·버킷·이미지 수는 싣지 않는다. 검증 400·401/403은 업무 미도달이라 무감사 |
| operations | `CAMPAIGN_RECIPIENT_PREVIEW` | #230 PR-B. ADMIN의 JWT memberId, 고정 target=`campaign-preview:recipients`, 성공·실패 한 줄. 수신자 ID 목록·원격 본문 없음. 검증400·401/403은 업무 미도달로 감사 없음 |
| operations | `CAMPAIGN_CREATE` · `CAMPAIGN_UPDATE` · `CAMPAIGN_ACTIVATE` · `CAMPAIGN_PAUSE` · `CAMPAIGN_END` (`campaign:<id>`, 생성 실패는 `-`) | #230. 실제 JWT 관리자, 성공 · 실패(404 · 409 포함) 한 줄. 트랜잭션 밖 Facade 가 커밋 뒤 `CampaignAdminAuditProcessor` 로 쓴다. 이미 목표 상태인 전이도 SUCCESS 한 줄이다. 이름 · 제목 · 본문 · 시나리오 · 상태 값은 싣지 않는다. 검증 400 · 401/403 은 업무 미도달이라 무감사 |
| operations | `STORE_FOOTER_DRAFT_SAVE` · `STORE_FOOTER_PUBLISH` | #597. SETTINGS_MANAGE의 실제 JWT 관리자, 고정 target=`store-footer:1`, 성공·실패 한 줄. URL·표시명·저작권 문구는 기록하지 않는다. 수정 이력은 푸터 리비전 표가 소유한다 |
| operations | `STORE_NAVIGATION_DRAFT_SAVE` · `STORE_NAVIGATION_PUBLISH` | #599. SETTINGS_MANAGE의 실제 JWT 관리자, 고정 target=`store-navigation:1`, 성공·실패 한 줄. URL·표시명·설명은 기록하지 않는다. 수정 이력은 상단 메뉴 리비전 표가 소유한다 |
| operations | `STORE_BRAND_DRAFT_SAVE` · `STORE_BRAND_PUBLISH` · `STORE_BRAND_UPLOAD` | #598. SETTINGS_MANAGE의 실제 JWT 관리자와 고정 target=`store-brand:1`로 유스케이스 성공·실패를 한 줄 기록한다. 게시 감사는 되돌리기 요청에도 적용한다. 복구 출처는 브랜드 리비전에 남긴다 |
| product | `PRODUCT_DELETE` (`product:<id>`) · `PRODUCT_CUSTOM_ORDER_REPLACE` (`product:<id>`, #9 PR-B) · `PRODUCT_CONTENT_BLOCKS_REPLACE` (`product:<id>`, #810) · `CATEGORY_CREATE` · `CATEGORY_UPDATE` · `CATEGORY_DELETE` (`category:<id>`) · `SIZE_CHART_TEMPLATE_CREATE` · `SIZE_CHART_TEMPLATE_UPDATE` · `SIZE_CHART_TEMPLATE_DELETE` (`size-chart-template:<id>`) · `PRODUCT_SIZE_CHART_REPLACE` (`product:<id>`) — 생성 실패는 `-` | 사용 중 (#163 PR-B, `ProductAdminAuditAction`) |
| product | `MEDIA_IMAGE_UPLOAD_ISSUE` · `MEDIA_IMAGE_UPLOAD_CONFIRM` · `MEDIA_VIDEO_UPLOAD_ISSUE` · `MEDIA_VIDEO_UPLOAD_CONFIRM` (대상 `media-upload:<UUID>`, 식별자 없는 실패는 `-`) — URL · 전체 키 · ETag · MIME · 바이트 · 헤더 제외 | 사용 중 (#508 · #796, `ProductAdminAuditAction`) |
| product | `PAGE_IMAGE_UPLOAD_ISSUE` · `PAGE_IMAGE_UPLOAD_CONFIRM` (대상 `page-document:<pageId>`) — 업로드 키 · 자산 ID · 객체 키 · URL · ETag 제외. 이미지 미리보기 GET 은 감사하지 않는다 | 사용 중 (#75, `ProductAdminAuditAction`) |
| product | `SIZE_CHART_DRAFT_CREATE` (`product:<id>`) · `SIZE_CHART_DRAFT_REFRESH` · `SIZE_CHART_DRAFT_APPLY` (`size-chart-draft:<id>`) · `SIZE_CHART_DRAFT_BATCH_CREATE` (고정 `size-chart-draft:batch`) — 일괄 제출은 항목마다 `SIZE_CHART_DRAFT_CREATE` 한 줄과 배치 한 줄(결과를 돌려줬으면 항목 일부 실패여도 `SUCCESS`. 요청 형식(DTO) 400 은 퍼사드에 닿지 않아 무감사, 퍼사드에 도달한 400 · 벌크 조회 503 은 `FAILURE`, 항목이 비어 운영자를 모르면 `-`). 원문 텍스트 · 이미지 · 상품 아이디 목록 제외 | 사용 중 (#217 · #737, `ProductAdminAuditAction`) |
| product | `DISPLAY_SECTION_CREATE` · `DISPLAY_SECTION_UPDATE` · `DISPLAY_SECTION_DELETE` (`display-section:<id>`) · `DISPLAY_SECTION_REORDER` (고정 `display-section:order`) · `LOOK_CREATE` · `LOOK_UPDATE` · `LOOK_DELETE` (`look:<id>`) · `LOOK_REORDER` (고정 `look:order`) — 아이디를 받기 전 생성 실패는 `-`, 저장 뒤 롤백된 생성은 발급됐던 아이디로 `FAILURE`. UseCase 안의 도메인 400(잠금 전 규칙 판정 · 순서 집합 불일치)도 `FAILURE` 다(본문 `@Valid` 400 · 401 · 403 은 무감사). 제목 · 문구 · 링크 · 미디어 · 이미지 주소 · 구성 상품 · 순서 변경의 아이디 목록은 싣지 않는다. 전시 미리보기(`DisplayPreviewAdminController#preview`)는 저장이 없어 `@AdminAuditExempt` | 사용 중 (#163 PR-C, `ProductAdminAuditAction`) — Facade 쓰기 트랜잭션 안에서 불러 커밋 결과로 남는다(롤백 · 커밋 실패는 `FAILURE`) |
| product | `STOCK_ADJUST` (`sku:<skuId>`) · `SKU_COST_CREATE` (`sku:<skuId>` — 원가 행 아이디가 아니라 SKU) · `PRODUCT_DRAFT_CREATE` · `PRODUCT_DRAFT_REJECT` · `PRODUCT_DRAFT_GENERATE` · `PRODUCT_DRAFT_REFRESH` · `PRODUCT_DRAFT_REGENERATE` · `PRODUCT_DRAFT_APPLY` · `PRODUCT_DRAFT_APPLY_TO_PRODUCT`(#359 B1 · B2b · B3 · C2 · #797) (`product-draft:<id>`, 회차 · 작업 아이디 · 입력 hash · 적용 검토 값 · 만든 상품 · 대상 상품 아이디는 싣지 않는다 — 적용의 정본은 초안의 적용 기록) — Processor 가 초안을 돌려주기 전의 생성 실패(검증 · 저장 단계 예외)는 `-`, 저장 뒤 롤백된 생성은 발급됐던 아이디로 `FAILURE`. 이미 거절한 초안의 재전송(그대로 200)은 `SUCCESS` 다. UseCase 안의 도메인 400(원가 적용 시작이 미래 · 초안 대표 이미지 중복 등)도 `FAILURE` 다(본문 `@Valid` 400 · 401 · 403 은 무감사). 잠금 · 동시 변경 예외를 바꾼 409(`SKU_COST_005` · `PRODUCT_DRAFT_025`)도 `FAILURE` 다. 재고의 수량 · 기대 수량 · 관리 여부 · 사유 · 메모, 원가의 금액 · 통화 · 유형 · 적용 시각 · 사유, 초안의 입력 사실 · 문구 · 이미지 · 생성 결과 · 거절 사유는 싣지 않는다. **`FAILURE` 는 "요청이 오류로 끝났다" 이지 "반영되지 않았다" 가 아니다** — 정본은 이력 표(`stock_adjustment_history` · `sku_cost` · `product_draft`)다 | 사용 중 (#163 PR-C′, 이력 표 + 줄, `ProductAdminAuditAction`) — Facade 쓰기 트랜잭션 안에서 불러 커밋 결과로 남는다(롤백 · 커밋 실패는 `FAILURE`). 행위자는 access 토큰의 memberId. product 의 감사 대기 목록은 이 PR 로 비었다 |
| delivery | `SHIPPING_POLICY_DOMESTIC_REPLACE` (대상 `shipping-policy:domestic`) · `SHIPPING_POLICY_INTERNATIONAL_REPLACE` (대상 `shipping-policy:international`) — 처음 만들기도 같은 행위. 금액 · 구간 · 국가 · 안내 문구는 싣지 않는다. Facade 쓰기 트랜잭션 안에서 불러 커밋 결과로 남는다(롤백 · 커밋 실패는 `FAILURE`). **`FAILURE` 는 "요청이 오류로 끝났다" 이지 "정책이 바뀌지 않았다" 가 아니다** — 커밋 결과를 모르는 경우도 `FAILURE` 이므로, 국내는 이력 표로, 해외는 현재 정책 조회로 실제 반영 여부를 확인한다. 검증 400 · 401/403 은 업무 미도달이라 감사 없음 | 사용 중 — #163 PR-D (국내는 이력 표 + 줄, 해외는 줄만. 해외 교체도 행위자를 access 토큰의 memberId 로 받는다) |
| delivery | `SHIPMENT_REGISTER` (대상 `order:<id>`, 일괄은 주문마다 · 이미 등록도 `SUCCESS` · 재시도한 관리자도 한 줄. Facade 의 `NEVER` 범위에서는 실제 트랜잭션 없이 각 항목의 확정 결과를 즉시 남긴다) | 사용 중 — #18 PR-B1 (`domainlayer/adminaudit` 의 `DeliveryAdminAuditAction` · `DeliveryAdminAuditProcessor` 를 처음 둔다. 배송 상태 이력 표 + 줄) |
| delivery | `SHIPMENT_STATUS_CHANGE` (대상 `delivery:<deliveryId>`, 같은 상태라 그대로 둔 것도 `SUCCESS` · 404 · 409 · 5xx 업무 오류는 `FAILURE`. **`FAILURE` 는 "요청이 오류로 끝났다" 이지 "상태가 바뀌지 않았다" 가 아니다** — 결과 모름(`DELIVERY_029` · `030`)은 배송 완료 · 반영 대기로 남고, 응답용 다시 읽기 실패(`031`)는 상태 변경 뒤일 수 있다. 상태 변경 여부의 정본은 배송 상태 이력이다. 바꾼 상태 · 사유도 싣지 않는다). 송장 목록 · 상세 · 고객 배송 조회는 개인정보(받는 분 · 주소 · 회원)를 싣지 않아 열람 감사를 남기지 않는다 | 사용 중 — #18 PR-B2 (배송 상태 이력 표 + 줄) |
| product | `PRODUCT_CREATE` (`product:<id>`, 커밋 전 실패는 `-`) · `PRODUCT_UPDATE` · `PRODUCT_*_REPLACE` (`product:<id>`) · `PRODUCT_CURRENCY_PRICES_UPDATE` (`product:<id>`, #20 B2 — 통화 · 금액 · SKU 는 싣지 않고, 플래그 꺼짐 409 · 도메인 400 · 롤백도 `FAILURE`) · `PRODUCT_IMAGE_UPLOAD_ISSUE` (`product-image-upload:<token>` — 키 원문 · 서명 URL · 헤더 제외(토큰만), 실패는 `-`) | 사용 중 (#9, `ProductAdminAuditAction`) — 등록은 트랜잭션 밖 Facade 라 등록 트랜잭션 커밋 뒤 바로 `SUCCESS`(응답 조립 실패와 무관), 커밋 결과를 모르는 실패는 `FAILURE` · `-` 로 남는다 — **`FAILURE` 는 "요청이 오류로 끝났다" 이지 "상품이 생기지 않았다" 가 아니다**(정본은 `product.created_by_member_id`) |

- **알려진 한계**
  - 커밋된 뒤 `afterCompletion` 전에 프로세스가 끝나면 그 줄은 유실된다(업무는 커밋됨). 이력 표가 있는 행위는 표가 남는다.
  - 트랜잭션 동기화를 끈 구성(`SYNCHRONIZATION_NEVER`)에서는 바로 쓰므로 롤백돼도 `succeeded` 대로 남는다. 서비스는 기본값(`SYNCHRONIZATION_ALWAYS`)을 바꾸지 않는다.
  - 마지막 변경자 칼럼(`updated_by_member_id`)은 두지 않는다 — "지금 값을 누가 바꿨나" 는 로그 검색으로 찾는다. 화면에 필요해지면 별도 이슈로 본다.
  - 가드는 선언만 본다. 선언하고 Facade 에서 줄을 빠뜨린 경우는 서비스의 일치 테스트 · 리뷰로 본다.
  - `REQUIRES_NEW` 안쪽 트랜잭션에서 `write` 하면 **안쪽 트랜잭션의 커밋 기준**으로 기록된다 — 바깥 트랜잭션이 나중에 롤백돼도 `SUCCESS` 로 남는다. 감사 줄은 업무 트랜잭션(바깥) 범위에서 쓴다.
  - 대기 목록 남용(새 핸들러를 목록에 넣어 통과시키기)은 리뷰로 막는다 — 가드는 이슈 표기(`#<번호>`)와 한 항목 한 핸들러만 강제한다.
  - GET 감사(`ORDER_VIEW` · `ORDER_SEARCH` · `MEMBER_SEARCH` 등 열람 감사)는 가드 대상 밖이다. 개인정보를 읽는 어드민 조회를 더할 때는 리뷰에서 감사 여부를 본다.
  - Facade 본문에 들어가기 전 인프라 실패(트랜잭션 시작 실패 — DB 연결 불가 등)와 `Error` 는 줄을 남기지 않는다. 실패 기록은 본문의 `RuntimeException` 에만 걸린다 — 그런 장애는 오류 로그로 본다.

### 11-5. 이중 방어 확인

CUSTOMER 토큰으로 어드민 경로에 오면 게이트웨이와 서비스가 각각 거부한다. 회귀 테스트는 실제 회원 경로(`/api/v1/admin/members`)로 둔다.

| 층 | 테스트 | 보는 것 |
|----|--------|---------|
| 게이트웨이 | `GatewaySecurityTest` (`adminMembers*` · `*AdminMembersPath*`) | 무토큰 401 · CUSTOMER 403 · ADMIN 은 auth 라우트로. `..` · `%2e%2e` · `..;` · `;` · `%2f`/`%2F` · `%252e` 는 400 `GATEWAY_004`, `%61dmin` · 끝 슬래시는 401 · 403, 모두 하류 미도달 |
| 서비스 | `AuthServiceSecuritySmokeTest` (`adminMembers*` · `bypassPaths*` · `*AdminMembersPath`) | 무토큰 401 · CUSTOMER 403 · ADMIN 200. 우회 경로(위와 같음)는 방화벽 400, `%61dmin` 은 401 · 403, 끝 슬래시는 401 · 403 · ADMIN 404 |
| 서비스 슬라이스 · 흐름 | `MemberAdminControllerTest` · `AdminFlowIntegrationTest` · `AuthTokenFlowIntegrationTest#adminLogoutRevokesJtiOnly` | `AdminAuthority.CS_READ`(ADMIN · OWNER · MANAGER · STAFF 200, CUSTOMER 403) · 시드 → 로그인 → 조회 · 로그아웃은 jti 차단(서비스 직접 호출은 200 — 차단 목록은 게이트웨이만 본다) |

기능 권한으로 좁힌 auth 어드민 엔드포인트(감사 로그 · 운영자 추가/비활성화 · 동료 OTP 복구)의 MANAGER · STAFF 403 은 각 컨트롤러 슬라이스가 본다(§3-1 표).

- 서비스 스모크의 "컨트롤러 미도달" 은 감사 로그(`action=MEMBER_SEARCH`)가 stdout 에 없는 것으로 판정한다 — 로깅 설정이 그 로거를 콘솔에서 빼면 거짓 통과하므로,
  같은 테스트의 ADMIN 200 케이스가 그 줄이 잡히는 것(`contains`)을 함께 단언한다.

## 12. Eureka 레지스트리 인증 (#248)

같은 docker 네트워크에 붙은 컨테이너면 누구나 Eureka 에 아무 서비스 이름으로 인스턴스를 등록할 수 있었다. 가짜 `PAYMENT-SERVICE` 가 등록되면
게이트웨이 `lb://` 가 사용자 요청 일부를 그쪽으로 보내고, 그 인스턴스가 `Authorization` 토큰과 요청 본문을 받는다. 네트워크 분리(`deploy-guide.md` §6)에 더해 레지스트리를 인증으로 닫는다.

### 12-1. 방식 — HTTP Basic

| 방식 | 판단 |
|------|------|
| **HTTP Basic** (채택) | Spring Cloud 가 공식 지원하는 경로다. 클라이언트는 `defaultZone` URL 의 userinfo 를 Basic 헤더로 바꿔 싣고(userinfo 를 뗀 URL 로 요청), 코드가 없다. 서버는 보안 체인 하나와 기동 가드다. 새 시크릿은 하나다 |
| mTLS | CA · 서비스별 인증서 발급 · 갱신을 2인이 운영해야 하고, 게이트웨이 → 서비스 · 서비스 간 호출까지 TLS 가 아니면 반쪽이다. §9-9(2단계)와 함께 본다 |
| 네트워크 정책만 | 이미 적용돼 있고(#196) 잘못 붙은 컨테이너 · 호스트 안 프로세스를 막지 못한다. 테스트로 증명할 수 없다 |

- 평문 HTTP 위 Basic 이라 도청에는 무력하다 — 사설망 평문 HTTP 전제(`architecture-guide.md` §6)와 같은 한계다.
- 틀린 자격 증명마다 BCrypt 를 돌리므로 같은 네트워크 안에서는 Eureka CPU 를 소모시킬 수 있다. 정상 부하(heartbeat · 조회 약 0.5 rps)는 문제가 없고, 네트워크 분리가 1차 방어다.
- **계정은 하나다** — 사용자 `eureka`(고정, 비밀 아님), 비밀번호 `EUREKA_PASSWORD`. service-discovery · 게이트웨이 · 서비스 전부 같은 값, 환경(dev · prod)마다 다른 값이다.
  Eureka 는 계정과 서비스 이름을 묶지 않아 서비스별 계정은 효과가 없다.

### 12-2. 서버 (`cloud/service-discovery`)

- `DiscoverySecurityConfig` — 세션 · CSRF · 폼 로그인을 끄고 HTTP Basic 을 켠다. `/actuator/health` 만 익명(compose healthcheck), 다른 actuator 는 막고, 나머지
  (`/eureka/**` 등록 · 조회 · heartbeat, 대시보드)는 인증이 필요하다. 무자격 · 틀린 자격 증명은 401 + `WWW-Authenticate: Basic` 이다.
- 비밀번호는 BCrypt 로 해시해 메모리에 둔다. `spring.security.user.*` 는 쓰지 않는다(`{noop}` 평문 저장).
- **대시보드는 기본 닫힘**(`eureka.dashboard.enabled: false`) — 브라우저가 Basic 자격 증명을 기억하는 유일한 경로다. 로컬만 연다.
  배포 환경은 ssh 터널로 `curl -u eureka:<비밀번호> http://127.0.0.1:<호스트 포트>/eureka/apps` 를 본다.
- **기동 가드**(`DiscoveryPasswordStartupGuard`) — `EUREKA_PASSWORD` 가 비었거나 · 플레이스홀더가 풀리지 않았거나 · 32자 미만이거나 ·
  영문 · 숫자 · `. _ ~ -` 밖의 문자가 있으면 뜨지 않는다. 메시지에 값을 싣지 않는다. 인증을 끄는 스위치 · 기본값은 없다.

### 12-3. 클라이언트 (게이트웨이 · 서비스 전부)

```yaml
eureka:
  client:
    service-url:
      defaultZone: http://eureka:${EUREKA_PASSWORD}@${EUREKA_HOST:localhost}:8761/eureka/
    should-enforce-registration-at-init: true
```

- URL 은 yml 이 조립한다. env 는 호스트(`EUREKA_HOST`)와 비밀번호만 준다 — 비밀번호를 URL 째 Vault 에 두면 서버용과 두 벌이 돼 교체 때 어긋난다.
- **비밀번호 문자 규칙이 필수인 이유** — Eureka 클라이언트는 userinfo 를 디코딩해 `:` 로 나누고, 두 조각이 아니거나 URL 이 파싱되지 않으면
  **예외 없이 인증 없이** 요청한다. `:` 는 `%3A` 로도 안 된다. 인코딩을 풀지 않고 `openssl rand -hex 32` 로 문제 자체를 없앤다. 서버 가드가 같은 규칙을 강제해
  잘못된 값은 Eureka 배포 단계에서 먼저 드러난다.
- `should-enforce-registration-at-init` — 기동 때 등록이 실패하면(401 · 연결 불가) 클라이언트가 뜨지 않는다. 비밀번호가 틀린 채 "등록 안 된 UP" 으로 숨지 않는다.
  그래서 **Eureka 가 먼저 떠 있어야 한다**(`deploy-guide.md` §5 기동 순서). 테스트는 `eureka.client.enabled=false` 라 영향이 없다.
- `EUREKA_PASSWORD` 는 기본값이 없다. 로컬도 `backend/.env` 에 넣는다(`local-run-guide.md` §2).
- **로그에 비밀번호가 나오지 않게 한다** — Eureka 에 닿지 않으면 `RedirectingEurekaHttpClient` 가 INFO · WARN 으로 `defaultZone` 원문(userinfo 포함)을 남긴다.
  모든 모듈 yml 이 그 로거를 `ERROR` 로 둔다(연결 실패 신호는 `RetryableEurekaHttpClient` 의 WARN 이 남긴다). `com.netflix.discovery` 를 DEBUG 로 올리지 않는다 —
  `ConfigClusterResolver` 등이 같은 URL 을 찍는다. 요청 자체는 userinfo 를 뗀 URL 로 나가 예외 메시지에는 실리지 않는다.

### 12-4. 비밀번호 교체 런북

이전 값을 함께 받는 `_PREVIOUS` 는 두지 않았다. 교체 중 잠깐의 등록 실패를 감수한다.

1. 새 값을 만든다 — `openssl rand -hex 32`. 그 환경 Vault secret 의 `EUREKA_PASSWORD` 를 바꾼다.
2. service-discovery 를 다시 배포한다. 레지스트리는 메모리라 비워지고, 이때부터 옛 비밀번호의 heartbeat 는 401 이다.
3. 게이트웨이 → 서비스 순서로 다시 배포한다. 새 값으로 30초 안에 다시 등록된다.
- 2~3 사이에는 게이트웨이가 마지막으로 받아 둔 레지스트리로 **살아 있는** 옛 인스턴스에 계속 라우팅한다. 새로 뜨는 인스턴스는 3 이 끝나야 보인다.
- 비밀번호가 새면 같은 절차를 바로 밟는다. 새 값이 들어가기 전까지 그 값을 아는 컨테이너는 인스턴스를 등록할 수 있다 — 네트워크 분리가 1차 방어다.

### 12-5. 테스트

| 위치 | 테스트 | 고정하는 것 |
|------|--------|-------------|
| service-discovery | `DiscoverySecurityTest` (실제 포트 HTTP) | 무자격 조회 401 + `WWW-Authenticate: Basic` · 무자격 / 틀린 비밀번호 / 다른 사용자 등록 401 이고 레지스트리에 없음 · 올바른 자격 증명 등록 204 · 조회 200 · health 익명 UP · 다른 actuator 401 · 대시보드 익명 401 · 인증해도 기본 꺼짐 404 |
| service-discovery | `DiscoveryPasswordStartupGuardTest` | hex 64자 통과 · 없음 · 공백 · 풀리지 않은 플레이스홀더 · 31자 · `:` `@` `%3A` 공백 포함 시 기동 실패, 메시지에 값 없음 |
| service-discovery | `EurekaClientCredentialTest` | 클라이언트가 `http://eureka:<비밀번호>@localhost:<port>/eureka/` userinfo 를 Basic 으로 실어 등록한다 · 틀린 비밀번호는 Basic 으로 실려도 등록되지 않는다 · userinfo 에 `:` 가 더 있으면 등록되지 않고 클라이언트가 뜨지 않는다 · 연결 거부 로그에 비밀번호가 없다(`RedirectingEurekaHttpClient` ERROR, 모든 모듈 yml 과 같은 설정) |

## 13. 소셜 고객 로그인 (#5)

인가 코드는 auth-service가 Kakao/Naver 공식 REST API에 교환한다. 외부 HTTP와 BCrypt는 DB 트랜잭션 밖이다.
고정 HTTPS endpoints에만 접속하고 redirect를 따르지 않으며 connect/request timeout과 제공자별 kakao/naver 서킷을 적용한다.
4xx(429 제외)는 인가 거절로 분류하고 서킷 실패로 세지 않는다. provider 토큰/본문/HTTP 예외 원문은 저장하거나 로그에 남기지 않는다.

state와 별도 verifier는 각각 SecureRandom 256비트다. Redis 키에는 state SHA-256 지문을, 값에는 provider와 verifier SHA-256 지문을 둔다.
저장 SET NX와 TTL(기본 5분)은 같은 명령이며, Lua가 provider/verifier 일치 검증과 삭제를 원자 수행한다.
틀린 verifier/provider는 state를 삭제하지 않는다. 일치 후 실패한 흐름도 재사용할 수 없으며 인가를 다시 시작한다.
FE는 verifier를 같은 탭 sessionStorage에만 보관하고 제공자 인가 URL에는 보내지 않는다.
이는 OAuth PKCE를 대체하는 provider 파라미터가 아니라 이 애플리케이션의 브라우저 바인딩 비밀이다.

social_identity(provider, subject) 유니크 제약으로 계정을 식별한다. 이메일은 기존 계정 연결 근거가 아니며 충돌은 409다.
Kakao 이메일 신뢰 플래그 두 가지가 true인 경우에만 신규 가입하며 Naver는 email_verified가 없으므로 id 중심으로 처리한다.
기존 identity는 이메일이 바뀌거나 없어도 CUSTOMER 역할을 확인해 로그인하며 저장된 이메일을 덮어쓰지 않는다.
신규 회원·identity·약관 이력은 한 트랜잭션이다. 경합 실패 트랜잭션이 끝난 뒤 동일 provider/subject만 다시 찾아 로그인한다.
Member의 비밀번호 필수 구조는 유지하되 임의 256비트 비밀의 BCrypt 해시만 저장한다.

**계정 종류 (#1894)** — 처음 가입한 방법으로 정해지고, 지금은 뒤에 바뀌지 않는다. 구분은 `auth.member.password_enabled` 하나로 한다.

| 계정 | `password_enabled` | 비밀번호 로그인 | 재설정 요청 메일 | 소셜 연결 추가 | 소셜 연결 해제 |
|---|---|---|---|---|---|
| 일반 — 이메일 가입 · 이관 회원 · 운영자 | `true` | 가능 | 재설정 링크. 재설정하면 소셜 연결을 모두 해제한다 (§13-2) | 고객만, 비밀번호 확인 뒤 가능 (§13-1) | 고객만, 비밀번호 확인 뒤 가능 (§13-1) |
| 소셜 전용 — 소셜로 처음 가입한 고객 | `false` | 불가 (`AUTH_001`) | 간편 로그인 안내. 링크를 만들지 않는다 | 불가 (`AUTH_070`) | 불가 (`AUTH_070`). 유일한 로그인 수단이다 |

`password_enabled` 의 뜻은 여기가 정본이다. **이 계정이 비밀번호를 인증 수단으로 쓰는가.**

- `true` 는 비밀번호 로그인, 재설정, 비밀번호 재확인(소셜 연결 #355 · 해제 #1895, 회원 탈퇴 #884)을 쓴다. 이관 회원처럼 아직 아무도 비밀번호를 모르는 계정도 `true` 다 — 재설정으로 처음 정한다.
- `false` 는 위 세 가지를 모두 거절한다. `password_hash` 는 아무도 모르는 난수의 해시 자리값이다. 고객만 `false` 가 될 수 있고 DB 제약(`ck_member_password_disabled_customer`)이 막는다.
- "소셜 연결이 있는가"와는 다른 사실이다. 그것은 `social_identity` 로 본다. 소셜을 연결한 일반 계정은 `true` 다.
- **회원 탈퇴(#884)의 본인 확인 분기도 이 칸을 쓴다.** 같은 뜻의 칸을 새로 만들지 않는다.
- 소셜로 가입한 뒤 #1894 이전 버전에서 비밀번호를 재설정한 회원도 처음 가입이 소셜이라 소셜 전용이다. 그때 만든 비밀번호로는 더 로그인할 수 없고 소셜로 로그인한다. 이 때문에 해시가 맞아도 `password_enabled` 를 먼저 본다.

비밀번호 로그인은 소셜 전용 계정도 없는 회원처럼 더미 해시와 한 번 비교하고 `AUTH_001` 로 답한다. 응답과 시간으로 계정 종류를 알 수 없다.

소셜 로그인은 토큰을 발급하기 직전에 **회원 행을 잠그고 `(provider, subject)` 연결이 그대로인지 다시 읽는다.** 재설정이나 연결 해제가 먼저 잠갔으면 커밋을 기다렸다가 사라진 연결을 보고 409 `AUTH_057` 로 끝나며 세션을 만들지 않는다.
재확인이 먼저 끝났으면 로그인 시각이 폐기 시각보다 이르거나 같아 발급된 refresh 가 끊긴다. 잠금 대기 · 교착 · 5초 상한도 409 `AUTH_057` 이다.

**잠금 순서는 언제나 회원 행 → identity 행이다.** 연결(#355) · 해제(#1895) · 재설정(#1894) · 소셜 로그인 재확인 · 탈퇴(#884)가 지킨다.
탈퇴는 그 사이에 배송지를 지운다 — 회원 행 잠금 → 배송지 → 회원 UPDATE → outbox → identity 행 → Redis 폐기다(§13-3).

공식 계약: [Kakao REST API](https://developers.kakao.com/docs/ko/kakaologin/rest-api),
[Naver 로그인 API](https://developers.naver.com/docs/login/api/api.md).

### 13-1. 기존 고객 계정 연결 · 해제 (#355 · #1895)

목록·인가 시작·연결 완료·해제 모두 CUSTOMER JWT를 요구하고 memberId를 요청으로 받지 않는다.
소셜 전용 계정(§13)은 시작과 해제에서 재인증 계수와 BCrypt 비교 **전에** 409 `AUTH_070`으로 거절하고, 완료와 해제는 잠근 회원 행으로 다시 거절한다. 가입한 소셜 하나만 쓴다.
시작과 해제는 DB 조회를 마친 뒤 기존 MemberLoginProcessor로 현재 비밀번호를 BCrypt 비교한다. 64자 초과는 자리값을 비교한 뒤 같은 400 `AUTH_058`로 거절한다.
비밀번호·인가 코드·state/verifier 원문·provider 토큰은 저장하거나 로그에 싣지 않으며 요청 DTO toString도 가린다.

연결 시작과 해제는 `auth.login-guard.enabled=true`와 HMAC 키가 필수다. 꺼져 있으면 503 `AUTH_060`으로 닫는다.
기존 LoginAttemptPolicy와 LOGIN 종류의 정규화 이메일 HMAC 카운터를 재사용하며 BCrypt **전** 시도를 기록한다.
허용 횟수까지 비교하고 초과하면 429 `AUTH_059`다. 실패·한도 초과 시 카운터를 초기화하지 않으며 고정 창을 늘리지 않는다.
올바른 비밀번호일 때만 카운터를 초기화한다. 계수·초기화 저장소 장애도 503으로 연결 시작과 해제를 중단한다.
이 변경은 기존 일반 로그인·회원가입의 제한 흐름을 변경하지 않는다.

연결 state와 verifier는 각각 SecureRandom 256비트, TTL은 로그인과 같은 짧은 설정(기본 5분)이다.
`auth:oauth-link-state:{state SHA-256}` 키에 `LINK:{memberId}:{provider}:{verifier SHA-256}`을 SET NX + TTL로 한 번에 저장한다.
로그인용 `auth:oauth-state:*` 키·기존 값 형식은 유지한다. Lua compare-and-delete로 목적·대상 회원·제공자·verifier가 일치할 때만 원자 소비한다.
다른 회원·제공자·verifier·목적 불일치는 소비하지 않는다. 만료·이미 소비한 증명은 실패하며 소비 뒤 HTTP/DB가 실패해도 재사용하지 않는다.
FE는 같은 탭 sessionStorage에 목적별로 보관하며 콜백 state 비교 후 JWT와 함께 제출한다 (`api-design-guide.md`, FE #356).

provider code 교환은 기존 timeout·서킷·오류 변환을 사용하고 DB 트랜잭션 밖이다. 이메일 신뢰 여부는 연결 근거로 사용하지 않는다.
연결 저장은 고객 확인과 회원 행 잠금을 포함한 최대 5초 트랜잭션이다. 동일 회원 요청을 직렬화하고 두 유니크 키
`(provider,subject)`와 `(member_id,provider)`로 다른 회원 및 제공자 경합도 막는다. 잠금 대기·교착·시간 상한은 롤백 뒤 409 `AUTH_004`로 변환한다.
같은 회원·같은 identity는 성공하고 기존 행을 유지한다. 다른 회원의 identity 또는 같은 제공자의 다른 subject는 409 `AUTH_057`다.
신규 회원·약관·프로필 수정·토큰 발급은 없고, 목록은 제공자 제어 코드와 비밀번호 사용 여부(`passwordEnabled`)만 반환한다. 기존 회원 병합은 지원하지 않는다.

**연결 해제 (#1895)** — 처리 순서는 **폐기 시각 확인 → 제공자 이름 해석 → 비밀번호 재인증 → 회원 행 잠금(최대 5초) → 역할 · 계정 종류 · 폐기 시각 · 비밀번호 해시 재확인 → 그 제공자의 연결 삭제 → 남은 연결 조회 → refresh 전체 폐기 → DB 커밋**이다.

- 연결을 지우면 현재 기기를 포함한 모든 refresh 를 끊는다. 해제한 소셜로 이미 들어와 있던 사람도 내보내기 위해서다. 새 토큰은 주지 않는다.
- 폐기를 DB 트랜잭션 안에 두는 것은 §13-2 와 같은 보안 예외이고, **마지막**에 둔다. 뒤에 질의가 남으면 Redis 가 늦을 때 5초 상한을 넘겨 폐기만 되고 연결은 롤백될 수 있다.
  폐기에 실패하면 삭제도 롤백하고 503 `AUTH_013` 이다. 폐기가 일부 반영된 채 실패했거나 폐기 뒤 커밋이 실패하면 연결은 그대로이고 로그인만 끊긴다. 그래서 실패 뒤의 `AUTH_011` 은 해제에 성공했다는 증거가 아니다.
- 연결돼 있지 않은 제공자의 해제도 같은 성공 응답이다. 이때는 세션을 폐기하지 않는다 — 바뀐 로그인 수단이 없어 끊을 이유가 없고, 화면이 낡아 다시 누른 고객까지 로그아웃된다. 재확인은 연결이 있는지보다 먼저 한다.
- 폐기 시각을 해시보다 먼저 본다. 재설정과 겹쳤으면 비밀번호 불일치(`AUTH_058`)가 아니라 다시 로그인(`AUTH_011`)으로 답한다. 폐기 없이 해시만 달라졌으면 `AUTH_058` 이다.
- 제공자 이름만 해석하고 `AUTH_SOCIAL_ENABLED` 는 보지 않는다. 소셜 로그인을 꺼도 고객이 연결을 끊을 수 있어야 한다.
- 삭제가 커밋되기 전에 시작한 소셜 로그인은 발급 직전의 재확인(§13)이, 재확인을 먼저 마친 로그인은 폐기 시각이 막는다. **막는 대상은 재발급할 수 있는 세션이다.** 이미 받은 access 는 고객 접속 차단(§7-1-1)이 꺼져 있으면 만료(기본 30분)까지 일반 API 에 유효하다. 인스턴스 시계는 §2-3 의 NTP 전제를 따른다.
- 카카오 · 네이버 쪽 "연결된 서비스" 는 끊지 않는다. 제공자 토큰을 저장하지 않아 서버가 끊을 수 없다.
- **남는 위험**: 재인증은 이메일 기준의 LOGIN 창을 로그인과 함께 쓴다. 이메일을 아는 사람이 틀린 비밀번호를 한도까지 보내면 그 창이 끝날 때까지 해제도 `AUTH_059` 로 막힌다. 비밀번호 재설정은 한도가 따로이고 연결을 모두 지우므로, 켜져 있으면 우회로가 된다.

**비밀번호 재설정이나 연결 해제 전 access 로는 연결도 해제도 하지 못한다 (#1879 · #1895).** 시작 · 완료 · 해제 모두 access 의 `iat` 가 회원 폐기 시각(`auth:refresh-member-cutoff:{memberId}`) 이하면 401 `AUTH_011` 이고, 폐기 시각을 읽지 못하면 503 `AUTH_013` 으로 닫는다.
고객 접속 차단(§7-1-1)을 켜면 게이트웨이가 먼저 401 `SECURITY_004` 로 답한다. auth 의 판정은 게이트웨이가 통과시킨 요청(저장소 장애, 확인한 뒤에 폐기됨)을 막으므로 그대로 둔다.
완료는 state 소비 전에, 해제는 재인증 전에 한 번 보고, 둘 다 회원 행을 잠근 뒤 다시 본다. 뒤의 확인은 재설정 · 해제와 같은 행 잠금 안에서 읽어야 의미가 있어 Redis 읽기를 DB 트랜잭션 안에 둔 보안 예외다.
같은 초에 발급한 토큰은 모두 거절한다. 경계 판단의 근거는 [고객 재설정 문서](../service/auth-service/docs/customer-password-reset.md)에 있다.

### 13-2. 고객 비밀번호 재설정 (#1879)

비밀번호를 쓰는(§13 일반 계정) 활성 `CUSTOMER` 만 메일의 일회용 링크로 비밀번호를 바꾼다. 소셜 전용 계정에는 링크 대신 간편 로그인 안내를 보내고, API 응답은 모두 같다 (#1894). 상세 계약 · 한도 근거 · 장애 표는 [고객 재설정 문서](../service/auth-service/docs/customer-password-reset.md)가 정본이다.

- 운영자 재설정(§11)과 Redis 키 접두어 · 오류 코드 · 활성화 플래그를 나눈다. 운영자 링크로 고객 비밀번호를, 고객 링크로 운영자 비밀번호를 바꿀 수 없고, 사용할 때 잠근 회원 행의 역할을 다시 본다.
- 사용 순서는 **GETDEL 소비 → BCrypt → 회원 행 잠금(최대 5초 대기) → 역할 · 계정 종류 · 비밀번호 검사 → 저장 → 소셜 연결 전체 삭제 → refresh 전체 폐기 → DB 커밋**이다. Redis 폐기를 DB 트랜잭션 안에 두는 것은 §11 과 같은 보안 예외다.
  링크는 회원 버전이 아니라 만들 때의 비밀번호 해시 지문에 묶는다. 비밀번호가 바뀌면 남은 링크가 모두 무효고, 프로필 변경은 링크를 무효로 만들지 않는다.
  폐기에 실패하면 비밀번호와 연결 삭제도 롤백하고 503 `AUTH_013` 이다. 비밀번호만 바뀌고 옛 세션이나 옛 소셜 연결이 남은 채 성공으로 답하지 않는다.
- **소셜 연결을 모두 지우는 이유 (#1894)** — 재설정은 메일함 주인에게 계정을 돌려주는 일이다. 다른 사람이 먼저 연결해 둔 소셜이 남으면 그 사람이 계속 들어올 수 있다. 연결은 새 비밀번호로 로그인한 뒤 다시 한다.
  지우는 도중에 시작한 소셜 로그인은 토큰 발급 직전의 재확인(§13)이 막는다.
- 고객 로그인은 비밀번호를 비교한 뒤 회원 행을 잠가 해시가 그대로인지 다시 본다. 달라졌으면 `AUTH_001` 이다. refresh 에 남기는 로그인 시각과 access 의 `iat` 는 비밀번호 · 소셜 로그인 모두 회원 조회 전 시각이라, 재설정과 겹친 로그인의 토큰도 폐기 시각에 걸린다.
- 고객 access 는 게이트웨이의 고객 접속 차단(§7-1-1, 기본 꺼짐)을 켜야 재설정과 함께 끊긴다. 꺼져 있으면 만료까지 유효하다. 다만 재설정 전 access 로 소셜을 연결하거나 해제하는 것은 막는다(§13-1).
- 링크 요청 한도(클라이언트 · 이메일 · 전체)는 한 번에 확인하고 모두 남았을 때만 함께 센다. 클라이언트 식별이 꺼져 있으면 warn 을 남긴다. BFF 를 신뢰 프록시(§7-3)에 넣지 않으면 전 고객이 한 클라이언트로 묶이므로 켤 때 확인한다.
- **이메일 선점 방지 (#1957)** — §10-1을 활성화한 이메일·비밀번호 가입은 메일 소유 증표가 있어야 가능하다. 활성화 전에 이미 선점된 계정은 실제 주인의 재설정으로 비밀번호 · 소셜 연결 · refresh 를 끊는다. 이미 받은 access 는 고객 접속 차단(§7-1-1)이 꺼져 있으면 만료(기본 30분)까지 남는다.
  네이버는 이메일 소유를 확인해 주지 않아 남의 이메일로 **소셜 전용** 계정이 먼저 생길 수도 있다. 이때 실제 주인은 가입(이메일 중복)도 재설정(안내 메일만)도 할 수 없어 고객센터가 처리한다. 이메일을 안다는 주장만으로 계정을 넘기지 않는다.

### 13-3. 회원 탈퇴 (#884)

`POST /api/v1/members/me/withdrawal` 이고 기본은 꺼짐이다(503 `AUTH_071`). 익명화 값과 겹친 요청의 결과는 [회원 탈퇴 관측 설계](member-withdrawal-evidence.md#be-3b-구현-탈퇴-실행)가 정본이다.

- 처리 순서는 **스위치 확인 → 본인 재확인 → 주문 관측 판정 → 회원 행 잠금(최대 5초) → 역할 · 탈퇴 여부 · 계정 종류 · 폐기 시각 · 비밀번호 해시 재확인 → 배송지 삭제 → 회원 익명화 → outbox → 소셜 연결 삭제 → refresh 전체 폐기 → DB 커밋 → 지금 기기의 access 차단 · family 삭제**다.
- **본인 재확인** — 비밀번호를 쓰는 계정은 §13-1 과 같은 재인증이다. 간편 로그인 전용 계정은 보낸 refresh 의 최초 로그인 시각(§2-3)이 10분(상한 1시간) 안이어야 한다.
  access 의 `iat` 는 재발급마다 새로워져 쓰지 않는다. 남의 토큰 · 이미 회전한 토큰 · 폐기된 family · 회원 폐기 시각 이전의 로그인은 거절한다.
- **refresh 전체 폐기를 DB 트랜잭션 안의 마지막에 둔다.** §11 · §13-1 · §13-2 와 같은 보안 예외다. 커밋 뒤에 두면 폐기에 실패했을 때 "탈퇴했는데 폐기 시각이 없는" 회원이 남고 다시 시도할 주체가 없다.
  폐기 뒤에 SQL 이 남으면 Redis 가 늦을 때 5초 상한을 넘겨 폐기만 되고 탈퇴는 롤백될 수 있다. outbox INSERT 는 저장할 때 바로 나가지 않으므로 소셜 연결 삭제보다 먼저 남긴다 — 그 삭제가 쌓인 쓰기를 모두 내보낸다.
- 폐기에 실패하면 모두 롤백하고 503 `AUTH_013` 이다. 폐기가 일부 반영된 채 실패했거나 폐기 뒤 커밋이 실패하면 회원은 그대로이고 로그인만 끊긴다.
- 잠금 대기 · 교착 · 5초 상한은 롤백한 뒤 409 `AUTH_074` 다. **커밋 중에 난 실패는 이미 탈퇴했을 수 있어 "다시 시도" 로 안내하지 않고 500 `AUTH_075` 로 답한다.**
- 커밋 뒤 정리는 실패해도 200 이고 warn 로그(회원 아이디 · `jti`)를 남긴다. 되돌릴 수 없는 일을 오류로 답하면 고객이 다시 보내고 `AUTH_011` 을 받는다.
- 탈퇴한 회원 · 없는 회원 · 운영자는 모두 404 `AUTH_003` 이다. 탈퇴 여부를 따로 알리지 않는다.
- **남는 위험 — 다른 기기의 access.** 지금 기기의 access 만 `jti` 로 막는다. 게이트웨이의 고객 접속 차단(§7-1-1)이 꺼져 있으면 다른 기기에서 받은 access 는 만료(기본 31분, 상한 61분 — §7-1)까지 order · payment · support 등 다른 서비스에서 유효하다.
  `GATEWAY_CUSTOMER_ACCESS_CUTOFF_ENABLED` 를 탈퇴 스위치보다 먼저 켠다(`deploy-guide.md` §4-1).
- **남는 위험 — 간편 로그인 재확인.** 제공자(카카오 · 네이버) 로그인이 브라우저에 남아 있으면 다시 로그인할 때 아이디 · 비밀번호를 묻지 않을 수 있다. 10분 확인은 "방금 간편 로그인을 마친 세션" 까지만 보장한다. 켜기 전에 사용자 확인이 필요하다.
- **남는 위험 — LOGIN 창.** 비밀번호 재확인은 로그인 · 연결 · 해제와 같은 이메일 창을 쓴다. 이메일을 아는 사람이 창을 채우면 끝날 때까지 탈퇴도 `AUTH_059` 로 막힌다.

## 14. 로그인 · 회원가입 시도 제한 (#66)

같은 이메일로 반복하는 비밀번호 추측 · 가입 시도를 auth-service 가 이메일 단위 고정 창으로 센다. 게이트웨이 요청 제한(§7-3)과 겹치지 않는다 —
게이트웨이는 장바구니 · 주문 쓰기를 회원 id · IP 로 세고 `/api/v1/auth/**` 를 세지 않는다.

**회원가입 IP 차원 보완 (#66 인계)** — `POST /api/v1/auth/sign-up`은 `X-Client-Subject`를 Command에 옮기고
Facade가 BCrypt·이메일 카운터보다 먼저 IP 창을 검사한다. `auth:sign-up-ip-attempt:{clientSubject}` 키를 쓰며
기본 한도는 30회·10분(`auth.login-guard.sign-up.client-ip.max-attempts/window`)이다. 한도와 창 검증 범위는 이메일 정책과 같다.
IP 식별자는 §7-3의 22자 base64url 형식만 받고 대소문자를 보존한다. 이메일 정규화·추가 HMAC은 적용하지 않는다.
없거나 잘못된 헤더는 IP 차원만 건너뛰며 이메일 제한은 유지한다. 원문 IP·XFF·remoteAddress를 신뢰하거나 대체값으로 사용하지 않는다.
넘으면 이메일 제한과 같은 429 `AUTH_041`·`Retry-After`이고 가입 계수기 장애는 fail-open이다. 성공해도 IP 창은 지우지 않는다.
값은 인증·인가 근거가 아니고 로그에는 앞 8자만 남는다. 사설망 직접 호출·꺼진 게이트웨이 IP 해석의 한계는 §7-3과 같다.
게이트웨이 `GATEWAY_CLIENT_IP_ENABLED=true`, 신뢰 프록시 및 HMAC 키 배포는 #135에서 수행한다. 설정 전에는 IP 보호가 활성화됐다고 간주하지 않는다.
고객·관리자 로그인은 이번 인계에서도 이메일 카운터를 사용하며 IP 기반 password spraying 제한은 남은 운영 보완이다.

### 14-1. 대상 · 기본값

| 종류 (`AttemptKind`) | 경로 | Redis 키 | 기본 (`auth.login-guard.*`) | 넘으면 | 성공 시 창 | 계수기 장애 |
|----------------------|------|----------|-----------------------------|--------|------------|-------------|
| `LOGIN` | `POST /api/v1/auth/login` | `auth:login-attempt:{emailHmac}` | 5회 · 15분 (`max-attempts` · `window`) | 429 `AUTH_040` | 지운다(DEL) | 503 `AUTH_013` (fail-closed) |
| `ADMIN_LOGIN` | `POST /api/v1/auth/admin/login` | `auth:admin-login-attempt:{emailHmac}` | 로그인과 같은 값, 창은 따로 | 429 `AUTH_040` | **지우지 않는다** (§14-2) | 503 `AUTH_013` (fail-closed) |
| `SIGN_UP` | `POST /api/v1/auth/sign-up` | `auth:sign-up-attempt:{emailHmac}` | 5회 · 10분 (`sign-up.max-attempts` · `sign-up.window`) | 429 `AUTH_041` | 지우지 않는다 | 세지 않고 통과 (fail-open) |
| `ADMIN_OTP` (#238) | `POST /api/v1/admin/me/otp` · `…/otp/deactivation` · `…/otp/recovery-codes` | `auth:admin-otp-attempt:{memberId}` | 로그인과 같은 값, 창은 따로 | 429 `AUTH_043` | 지운다(DEL) | 503 `AUTH_013` (fail-closed) |
| `ADMIN_OTP_LOGIN` (#238 PR-B) | `POST /api/v1/auth/admin/login/otp` | `auth:admin-otp-login-attempt:{memberId}` | 로그인과 같은 값, 재인증과 창은 따로 | 429 `AUTH_043` | **지우지 않는다** | 503 `AUTH_013` (fail-closed) |
| `ADMIN_OTP_PEER_RECOVERY` (#238 PR-C) | `POST /api/v1/admin/admins/{memberId}/otp/recovery` | `auth:admin-otp-peer-recovery-attempt:{actorMemberId}` | 로그인과 같은 값, 본인 재인증·로그인 창과 따로 | 429 `AUTH_043` | **지우지 않는다** | 503 `AUTH_013` (fail-closed) |

- 횟수는 1~100, 창은 1분~1시간이다(`LoginAttemptPolicy` — 벗어나면 기동하지 않는다). 키 형식 · TTL 은 `coding-conventions.md` §9-7 이다.
- **관리자 OTP 코드 시도(`ADMIN_OTP`, #238)** 는 6자리 코드 대입을 막는다 — 주체는 이메일이 아니라 access 토큰의 memberId(개인정보가 아니라 HMAC 없이 키에 넣는다)이고,
  비밀번호 · 코드를 보기 전에 요청마다 1회 센다(비밀번호가 틀려도 센다). **`auth.login-guard.enabled=false` 여도 센다** — 비상 스위치가 OTP 대입까지 열지 않는다.
  `LoginGuardProcessor#admitAdminOtp` · `#clearAdminOtp` 로만 받고 이메일 경로(`admit` · `clear`)에 넘기면 바로 실패한다. 잠금 전환 로그에는 memberId 를 그대로 남긴다.
  **로그인 2단계(`ADMIN_OTP_LOGIN`, PR-B)는 이 창과 나눈다(결정 2026-10-29).** 같은 창이면 access 토큰만 가진 사람이 틀린 재인증을 반복해 진짜 관리자의 로그인 2단계를
  잠근다(세션이 끝나면 다시 들어오지 못한다). 2단계 창의 주체 · 켜짐 · 장애 규칙은 같고, `LoginGuardProcessor#admitAdminOtpLogin` 으로만 받는다(짝이 되는 clear 가 없다).
  **2단계는 성공해도 창을 지우지 않는다** — 관리자 로그인(§14-2)과 같은 이유로, 성공 DEL 이 있으면 비밀번호를 아는 쪽이 한 번 맞힐 때마다(예: 훔친 복구 코드) 6자리
  대입 횟수를 다시 채운다. 대가로 관리자도 창 안에서 2단계를 허용 횟수 넘게 시도하면(성공 포함) 창이 끝날 때까지 429 다 — §14-4 비상 절차 1 로 푼다.
  챌린지는 1단계를 다시 하면 새로 나오지만 창은 memberId 단위라 챌린지를 바꿔도 새 창이 열리지 않는다.
- **단위는 정규화한 이메일의 HMAC** 이다 — 로그인 · 관리자 로그인 Facade 는 `strip().toLowerCase(ROOT)` 를 한 번 하고 같은 값을 시도 제한 · 회원 조회(고객 로그인은 창 지우기도)에 넘긴다.
  가입 Facade 는 받은 이메일을 그대로 넘긴다 — `LoginGuardProcessor` 가 받은 값에 언제나 `Member.canonicalEmail` 을 적용하므로(멱등) 두 경로 모두 저장 · 조회 키와 같은 형태로 센다.
  대소문자 · 앞뒤 공백만 바꿔 새 창을 열 수 없다. 해시는 HMAC-SHA256 앞 16바이트 base64url 22자(`AUTH_LOGIN_GUARD_HASH_KEY`, 게이트웨이 `ClientIpHasher` 와 같은 형식)이고
  이메일 원문은 키 · 로그에 남지 않는다.
- 응답은 429 봉투 + `Retry-After` 초다. 예외(`LoginAttemptLimitedException`, 429 코드만 받는다)는 남은 창 시간 원값(`Duration`)만 싣고,
  헤더 형식 — `max(1, ceil(남은 ms / 1000))` 초 — 은 `MemberExceptionHandler` 가 헤더를 만들 때 정한다(`coding-conventions.md` §8-1).
  문구는 "로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요."(가입은 "회원가입 시도가 너무 많습니다. …")이고,
  **단일 응답 기준으로** 있는 계정 · 없는 계정이 같은 본문 · 같은 헤더다(요청 사이에 이어지는 관측은 §14-5).

### 14-2. 판정 순서

```text
고객 로그인:   정규화(1회) → admit → findByEmail → BCrypt 비교 → 회원 행 잠금 · 해시 재확인(§13-2) → (성공 시) clear → 토큰 발급
관리자 로그인: 정규화(1회) → admit → findByEmail → BCrypt 비교 · 관리자 확인 → (OTP 미등록) 토큰 발급 / (OTP 등록) 챌린지 발급   (clear 없음)
관리자 2단계:  챌린지 조회 → admitAdminOtpLogin → 활성 관리자 → 코드 확인 → 잠금 + 코드 소비 → 챌린지 GETDEL → 토큰 발급   (clear 없음)
회원가입:      admit(Processor 가 정규화) → BCrypt 해시 → existsByEmail · 저장
```

- **인증 전에 센다(admit = INCR).** 그래야 동시 요청이 몰려도 BCrypt 가 허용 횟수로 묶인다 — 같은 이메일 기준으로 창 하나에 허용 횟수만큼이고,
  고객 로그인은 성공한 `clear` 뒤 새 창이 열리므로 그 뒤 시도를 다시 센다. 정규화할 수 없는 입력은 세지 않는다(아래 — 그 입력의 더미 BCrypt 는 묶이지 않는다).
  초과면 DB · BCrypt · 발급 없이 429 다 — 잠금 판정이 계정 존재와 무관하므로 응답 시간으로도 존재가 갈리지 않는다(구조는 Facade 테스트의 무호출 검증이 고정한다).
- **잠금 중에는 맞는 비밀번호도 거절한다(D3).** 잠금 시간은 창의 남은 TTL 이고 별도 잠금 키는 없다. **해제는 시간 경과뿐이다**(운영은 키를 직접 지운다 — §14-4 비상 절차 1).
  `clear` 는 잠기기 전의 누적만 지운다 — 잠긴 뒤에는 admit 이 먼저 429 를 내 인증 · `clear` 까지 가지 않는다. 어드민 시도 제한 잠금 해제 API는 없다. 운영자 비밀번호 재설정은 §11을 따른다.
- **`clear`(DEL)는 고객 로그인이 인증에 성공했을 때와 고객 비밀번호 재설정이 끝났을 때만** 부른다(재설정은 `LOGIN` 창을 지워 새 비밀번호가 옛 실패 때문에 429 가 되지 않게 한다, #1879). 저장소 장애(`AUTH_013`)는 응답을 바꾸지 않는다(best-effort, warn 1분 1회) —
  맞는 비밀번호에서만 나오는 새 응답은 그 자체로 오라클이다. 저장소 장애가 아닌 오류(버그)는 삼키지 않고 그대로 올린다.
- **관리자 로그인은 성공해도 창 안의 시도 수를 지우지 않는다 — 성공 DEL 이 관리자 여부를 드러내지 않게(사용자 결정 2026-10-22).**
  성공 시 지우면 같은 이메일로 시도를 쌓던 쪽이 카운터가 0 으로 돌아간 것(429 가 예상보다 늦게 오는 것)으로 그 이메일이 관리자 계정인지와 로그인 시점을 알아낸다.
  대가로 관리자도 창(기본 15분) 안에서 성공 · 실패를 합쳐 허용 횟수(기본 5회)를 넘겨 시도하면 6번째부터 창이 끝날 때까지 429 다 —
  1인 운영이라 감수하고, 비상 시 §14-4 비상 절차 1(키 직접 삭제)로 푼다.
- 정규화할 수 없는 이메일(공백만 · 소문자화로 254자 초과)은 세지 않고 "없는 회원" 과 같은 더미 BCrypt 로 400 `AUTH_001`(관리자 `AUTH_030`)이다 — 어떤 계정과도 맞지 않는다.
- 판정은 `LoginGuardProcessor`(`admit` · `clear`)가 하고 Facade 는 계수기 포트를 직접 쓰지 않는다(ArchUnit H11).
  종류별 장애 정책은 `LoginGuardProcessor#failOpen` 의 switch 하나다 — 종류가 늘면 컴파일이 그 종류의 정책을 정하라고 요구한다.

### 14-3. Redis 장애 (D5)

- **고객 로그인은 fail-closed(503 `AUTH_013`)** 다. fail-open 이면 "맞는 비밀번호 → refresh 저장 503, 틀린 비밀번호 → 400" 으로 비밀번호 오라클이 열린다.
  고객 로그인은 refresh 저장 때문에 원래 Redis 없이 성공하지 못한다.
- **관리자 로그인도 fail-closed(503 `AUTH_013`)** 다. 근거는 오라클이 아니라 통일이다 — 관리자 로그인은 refresh 를 저장하지 않아 위 오라클이 없지만,
  어드민 경로는 게이트웨이 차단 목록(§7-1)처럼 fail-closed 로 맞춘다. **이번(#66)부터 Redis 장애면 관리자 로그인도 503 이다** — 전에는 Redis 없이도 됐다.
- 장애 동안 두 로그인은 없는 이메일 · 틀린 비밀번호 · 맞는 비밀번호가 모두 같은 503 이고 BCrypt 도 돌지 않는다. 예외는 정규화할 수 없는 입력이다 —
  admit 을 건너뛰므로 장애와 무관하게 400(`AUTH_001` · `AUTH_030`)이다. 어떤 계정과도 맞지 않아 오라클이 되지 않는다.
- **기존 회원가입 시도 계수기는 fail-open** 이다. §10-1 이메일 인증을 활성화하면 별도의 증표 저장소 실패가 가입을 막는다. 대신 **장애 동안은 같은 이메일의 가입 한도도,
  그 이메일로 도는 BCrypt 의 상한도 없다** — fail-open warn(`attempt counter unavailable kind=SIGN_UP`)을 경보로 건다.
- **warn 빈도** — `LoginGuardProcessor` 의 warn(가입 fail-open `attempt counter unavailable` · clear 실패 `attempt counter reset failed`)은 warn 마다 1분에 한 번이다.
  저장소 어댑터 공통 warn(`TokenStoreRedisSupport`, `token store unavailable: <예외 타입>`)은 따로이고 **실패마다** 남는다 — 장애 중 로그 양은 이 줄이 정한다.
  로그인은 원래도 refresh 저장에서 요청마다 이 warn 을 남겼다.

### 14-4. 로그 · 운영 (런북)

- 잠금으로 바뀌는 순간(창 안 허용 + 1 번째)에만 info 한 줄 — `attempt limit reached kind=LOGIN subject=<꼬리표 8자> retryAfterMs=900000`. 이후 거절은 debug 다.
  `retryAfterMs` 는 남은 창 원값이다(헤더의 초가 아니다). 이메일 원문 · 전체 해시 · 키는 남기지 않는다.
- **`subject` 꼬리표로 한 계정 집중과 다수 계정 잠금을 가른다.** 꼬리표는 키에 쓰는 HMAC 의 앞 8자(`LoginAttemptRedisAdapter#subjectTag`)라
  같은 이메일이면 종류 · 창과 무관하게 같은 값이다(키를 바꾸기 전까지). 같은 `subject` 가 창마다 되풀이되면 한 계정 집중(대입 · 피해자 잠금),
  짧은 시간에 서로 다른 `subject` 가 많으면 다수 계정 잠금(스프레이 · 대량 잠금)이다. 잠금 info 는 (이메일, 종류)마다 창당 한 줄이라 줄 수가 곧 잠긴 수다.
- 관리자 잠금 거절은 감사 로그에도 남는다(§11-1). **관리자 429 는 요청마다 `admin.audit` 한 줄(`target=- result=FAILURE`)을 남긴다** —
  잠긴 뒤에도 요청이 이어지면 감사 줄이 요청 수만큼 쌓이니 수집기 용량 · 보관 비용을 확인한다.
- **켜고 끄기** — 기본 켬이다(application.yml `enabled: ${AUTH_LOGIN_GUARD_ENABLED:true}`, 프로파일 yml 은 덮지 않는다).
  배포 Compose는 기존 배포 계약(#355)에 따라 미설정 시 `false`를 주입한다(`deploy-guide.md` §4). 앱 자체 기본값과 구분한다.
  배포에서 켜려면 `AUTH_LOGIN_GUARD_ENABLED=true`와 유효한 HMAC 키를 함께 설정한다. 명시한 빈 값은 `false`로 치환하지 않고 기동을 거절한다.
  끄는 방법은 **`AUTH_LOGIN_GUARD_ENABLED=false`(`.env` 또는 OS 환경변수) 하나**다(비밀이 아니라 Vault 에 두지 않는다 — `secret-management.md` §2).
  꺼진 채 뜨면 기동 때 warn 한 줄(`login guard disabled. property=auth.login-guard.enabled`)을 남긴다 — 운영은 이 줄을 경보로 건다.
  켜면 `AUTH_LOGIN_GUARD_HASH_KEY` 가 필수다(base64 32바이트 이상, 비었거나 풀리지 않으면 기동하지 않는다 — 검증은 프로퍼티 compact 생성자라 거절된 값이 로그에 찍히지 않는다).
- **인스턴스 전부 같은 `enabled` · 같은 `hash-key` 여야 한다.** 키가 다르면 같은 이메일이 인스턴스마다 다른 창에 들어가 한도가 인스턴스 수만큼 늘어난다.
- **키를 바꾸면 진행 중인 창이 모두 초기화된다**(잠긴 이메일도 풀린다). 롤링 배포 중에는 키가 섞여 한도가 잠시 최대 두 배가 될 수 있다. 교체는 공격이 없는 시간에 한 번에 한다.
- **고객 로그인 성공의 DEL 은 공격자의 누적 횟수도 지운다** — 단위가 이메일이라 피해자가 로그인에 성공하면 그때까지 쌓인 공격자 시도도 함께 사라진다.
  관리자 로그인은 성공해도 지우지 않으므로 해당하지 않는다.
- 키는 창 길이만큼만 남는다(키당 약 120B). 이메일을 바꿔 가며 보내면 키 수 ≈ 처리량 × 창이다 — 운영 Redis 는 `noeviction` 이라 창 상한을 1시간으로 묶었다(`coding-conventions.md` §9-7).

**비상 절차**

1. **특정 이메일 잠금 해제** — 키 이름이 이메일의 HMAC 이라 auth 의 키(`AUTH_LOGIN_GUARD_HASH_KEY`)로 계산해 그 키 하나만 지운다(운영 도구는 후속).
   이메일은 앞뒤 공백을 지우고 소문자로 바꾼 값(정규화)을 넣는다. 아래 값은 `LoginAttemptKeyHasher` 와 같다(HMAC-SHA256 앞 16바이트 base64url, 패딩 없음 22자).

   ```bash
   # Vault 의 AUTH_LOGIN_GUARD_HASH_KEY(base64)를 디코드한 키의 hex
   HEXKEY=$(printf '%s' "$AUTH_LOGIN_GUARD_HASH_KEY" | base64 -d | xxd -p -c 256)
   printf '%s' "<정규화 이메일>" | openssl dgst -sha256 -mac HMAC -macopt hexkey:"$HEXKEY" -binary | head -c 16 | base64 | tr '+/' '-_' | tr -d '='
   # redis-cli — 종류에 맞는 키 하나(LoginAttemptRedisKeys)
   DEL auth:<login|admin-login|sign-up>-attempt:<위 값>
   ```

   이메일 · 키 · 계산한 값은 티켓 · 채팅 · 작업 기록에 남기지 않는다(셸 기록도 지운다). 공격이 이어지면 곧 다시 잠긴다 — 2 를 같이 본다.
2. **지속 공격** — 같은 `subject` 의 잠금이 창마다 되풀이되면(특히 관리자) LB · WAF 에서 관리자 로그인 경로(`/api/v1/auth/admin/login`)로 오는 공격 IP 를 막거나
   관리자 IP 허용 목록을 둔다(후속 — 지금 코드 · 게이트웨이에는 없다).
3. **guard 끄기(`AUTH_LOGIN_GUARD_ENABLED=false`)는 최후 수단이다** — 모든 이메일의 무차별 대입 · 가입 반복을 한꺼번에 연다.
   승인자와 최대 시간을 정해 짧게만 쓰고, 인스턴스 전부를 같은 값으로 재기동하며, 끈 동안 로그인 실패율을 지켜본 뒤 바로 되돌린다.
4. **대량 잠금의 긴급 초기화** — 다수 계정이 한꺼번에 잠겼으면 키(`AUTH_LOGIN_GUARD_HASH_KEY`)를 새 값으로 바꿔 인스턴스 전부를 재기동한다 — 모든 창이 새로 시작한다
   (옛 키의 창은 TTL 로 사라진다). Vault 값 교체라 `secret-management.md` 절차를 따른다. **한계** — 공격자는 같은 요청으로 바로 다시 잠근다.
   원인(2)을 막지 않으면 잠깐 숨을 돌리는 것뿐이고, 롤링 중 키가 섞인 동안은 한도가 늘어난다.

### 14-5. 알려진 한계 (D3′ · D11 · #135)

- **피해자 계정 잠금(D3′, 감수)** — 이메일만 알면 허용 횟수(기본 5)만큼의 요청이면 피해자의 다음 시도가 429 이고, 창마다 되풀이해 계속 잠글 수 있다.
  한 번 잠그면 상한은 창 하나(연장 없음)다. IP 차원이 없는 지금은 근본 완화가 없고, #135 뒤에 "IP 한도 우선, 이메일 잠금은 보조" 로 다시 조정한다.
- **요청 사이의 관측(감수)** — 카운터가 요청 사이에 이어진다. 단일 응답은 계정 존재를 드러내지 않지만, 같은 이메일로 시도를 나눠 보내는 쪽은
  고객 로그인의 성공 DEL 로 카운터가 0 으로 돌아간 것(429 가 예상보다 늦게 오거나 `Retry-After` 가 새 창 값으로 커짐)을 보고
  그 이메일의 로그인 활동 시점 — 곧 그 이메일이 실제 계정이라는 것 — 을 관측한다. 고객 로그인은 이것을 감수한다.
  관리자 로그인에서 관리자 계정인지까지 판별되던 문제는 성공해도 지우지 않는 결정(2026-10-22, §14-2)으로 해소됐다.
  관리자 이메일을 노린 탐침은 잠기기 전 `target=member:<id>` 감사 줄(§11-4)로 드러나니 운영은 그 빈도를 경보로 건다.
- **이메일을 바꿔 가며 하는 공격은 막지 못한다** — 가입 409 로 가입 여부를 하나씩 확인하는 열거(§10), 서로 다른 이메일로 BCrypt 를 돌리게 하는 CPU 소모,
  흔한 비밀번호 하나로 여러 계정을 찔러 보는 password spraying 이다. 이메일마다 창이 따로라서다. IP 차원(#135) 전까지의 한계다.
- **전역 익명 폭주 공백(D11)** — 회원가입은 유효한 게이트웨이 식별자가 있을 때 IP 창으로 이메일 교체를 제한한다. 그 밖의 전역 익명 폭주는 별도 보호가 필요하다. 게이트웨이 IP 단위 제한은 기본 꺼짐이고 켜도 쓰기 경로만 센다(§7-3 · §7-4).
  LB 단 제한 또는 #135 에서 다룬다.
- 전역 가입 상한은 두지 않는다 — 공격자 한 명이 모든 가입을 막게 된다. BCrypt 동시 실행 상한(bulkhead, `AUTH_042` 예약)은 아직 없다.

### 14-6. 테스트

| 테스트 | 보는 것 |
|--------|---------|
| `LoginGuardProcessorTest` | 꺼짐이면 포트 무호출 · 정규화(`canonicalEmail`) · 허용/초과 경계 · 종류별 코드 · 남은 시간 원값 · 전이 순간만 info · 로그인 fail-closed · 가입 fail-open · clear 는 저장소 장애만 삼킴 · warn 1분 1회 |
| `LoginAttemptLimitedExceptionTest` | 429 코드만 받음(그 밖 IAE) · 음수 · null 거절 |
| `AuthWebFacadeTest` · `AdminAuthWebFacadeTest` · `MemberWebFacadeTest` | 호출 순서(InOrder) · 초과 · 장애 시 조회 · BCrypt · 발급 · existsByEmail 무호출 · 관리자 잠금 감사 · 관리자 성공 시 clear 없음 |
| `AuthWebControllerTest` · `AdminAuthWebControllerTest` · `MemberWebControllerTest` | 429 봉투 + `Retry-After` — 초 변환 경계(0 · 1 · 999 · 1000 · 1001 · 1500ms)는 `AuthWebControllerTest` |
| `AuthServiceApplicationTests` | 켬은 `${AUTH_LOGIN_GUARD_ENABLED:true}` 기본값 · 프로파일 yml(local · dev · test)이 스위치를 덮지 않음 |
| `AuthLoginGuardBeansConfigTest` | `AUTH_LOGIN_GUARD_ENABLED` 없음 → 켬, `false` → 꺼짐 + 기동 warn(`login guard disabled`), 빈 값 → 기동 실패 |
| `AuthDeploymentLoginGuardTest` | 실제 Compose의 dev/prod 보간 결과로 정책 빈 바인딩: 미설정 → 배포 기본 꺼짐, true/false 보존, 빈 값·비불리언·키 없는 켬 기동 거절. Compose CLI 필요, 데몬·실제 Vault 불필요. CLI 없는 local은 skip, CI 누락은 실패. local 독립 실행 파일은 `TEST_DOCKER_COMPOSE_BINARY`로 지정 |
| `LoginGuardFlowIntegrationTest` | 5회 실패 → 맞는 비밀번호도 429 → 창 뒤 200, 없는 이메일 같은 429, 변형 이메일 한 창, 고객 성공 시 리셋, 관리자 성공은 리셋 없음, 고객 · 관리자 창 분리, 가입 429, fail-closed · fail-open |
| `LoginAttemptRedisAdapterTest` (Testcontainers) | Lua 원자성 · TTL 비연장 · 종류별 키 분리(관리자 포함) |

## 15. 비회원 상담 세션 자격 증명

비회원 상담 자격 증명은 256비트 불투명 토큰을 발급하고 SHA-256 지문만 저장한다. 절대 만료는 7일이며, 폐기와 만료 오류를 동일하게 처리한다. 내부 발급의 트랜잭션 경계와 후속 공개 API의 보호 조건은 [support-guest-session-guide.md](support-guest-session-guide.md)를 따른다(#470 PR-B1a).

### 고객 상담 REST 인증과 필수 쓰기 제한 (#470 PR-B2a)

기존 대화 상세·메시지 조회/POST는 CUSTOMER 또는 기존 guest 자격만 허용한다. CUSTOMER bearer가 우선하며
JWT memberId만 사용한다. 잘못된/만료 bearer는 401로 종료하고 guest 헤더로 대체하지 않는다. 운영자는 403이다.
bearer가 없을 때 guest 누락·오류·폐기·만료는 같은 401 GUEST_SESSION_001이다. 인증/소유 검증은 매 요청 수행하고 타인/부재는 404다.
개인 메시지 응답은 인증 실패를 포함해 no-store다. 자격·본문·키는 로그에 싣지 않는다.

POST /api/v1/support/conversations/{id}/messages를 support-write 버킷(기본 분당 20, burst 5)으로 센다
(B2b-1부터 패턴은 비회원 발급을 뺀 `/api/v1/support/**` POST 전부, id 유지 — 아래 절).
gateway.rate-limit.support-write로 한도를 조정한다. 회원은 memberId, 비회원은 기존 IP HMAC 버킷을 사용한다.
보호는 필수다: 전역 rate-limit OFF, client-ip OFF, 신뢰 가능한 주체 계산 불가, Redis 오류/빈 응답/2초 상한 초과면
하류로 보내지 않고 503 GATEWAY_002다. 회원 요청도 IP 보호 설정과 주체 계산이 준비되어야 한다.
실제 한도 초과만 429 GATEWAY_006 + Retry-After다. 기존 cart/order/payment의 fail-open 정책은 유지한다.
IP 해석은 기본 OFF이므로 공개 쓰기를 활성화하려면 기존 신뢰 프록시·HMAC 키·Redis 설정을 먼저 갖춘다.
비회원 발급은 아래 B2b-1 절, 대화 생성(B2b-2)·WS 티켓(C)은 후속 보호와 함께 공개한다.

상담 /api/v1/support/**의 no-store는 게이트웨이 초기 WebFilter에서도 적용한다.
보안·요청 제한 필터보다 앞에서 헤더를 설정하고 응답 커밋 직전에 다시 고정하므로,
하류에 닿지 않은 인증 401·한도 429·보호 장애 503과 하류 응답 모두 캐시하지 않는다.
이 필터는 다른 서비스 경로의 Cache-Control을 수정하지 않는다.

### 비회원 자격 공개 발급과 필수 발급 제한 (#470 PR-B2b-1)

`POST /api/v1/support/guest-sessions`는 본문 없이 201 `{token, expiresAt}`을 낸다. 세션 id는 응답에 없다.
`@PreAuthorize("isAnonymous()")`라 bearer가 없을 때만 발급한다 — 유효한 회원·운영자 JWT는 403, 잘못되거나 만료된 bearer는 401이며 익명으로 대체하지 않는다.
**BFF는 인증 쿠키가 전혀 없을 때만 발급을 호출한다**(access 만료 회원은 먼저 재발급 — 오발급 방지, FE #223 계약). 쿠키는 BFF가 세팅한다.
토큰은 응답 본문에만 한 번 실리고 응답 record toString·로그·예외에 원문·지문을 남기지 않는다. 서비스·게이트웨이 모두 이 응답과 401·403·429·503을 no-store로 낸다.

게이트웨이는 발급을 별도 필수 정책 `support-guest-session`(기본 분당 6, burst 3 — `gateway.rate-limit.support-guest-session`)으로 센다.
`RateLimitPolicy`의 첫 항목이라 `support-write` catch-all보다 먼저 맞고, 끝 슬래시·하위 경로는 `support-write`로 센다(둘 다 필수라 우회가 아니다).
버킷은 support-write와 따로이며 익명 요청이라 IP HMAC으로 센다. 필수 판정은 enum `mandatory` 속성이고 상담 두 정책만 참이다.
전역 rate-limit OFF, **client-ip OFF(기본값)**, 주체 계산 불가, Redis 오류/빈 응답/2초 상한 초과면 하류로 보내지 않고 503 GATEWAY_002다 —
**닫힌 기본값이라 신뢰 프록시(`GATEWAY_TRUSTED_PROXIES`)·`GATEWAY_CLIENT_IP_HASH_KEY`를 갖추고 client-ip를 켜기 전에는 발급이 열리지 않는다.**
신뢰 프록시 없이 켜면 비회원 전체가 BFF 주소 한 버킷(분당 6)이 된다(§7-3). 실제 한도 초과만 429 GATEWAY_006 + Retry-After(10초)다.
한 IP 뒤 여러 사용자(NAT)는 같은 발급 버킷을 공유한다 — 한도는 설정으로만 조정한다.

**운영에서 client-ip 를 켜기 전 전제(관문)** — 서비스 자체 계수기(#470-C, Redis ACL 뒤)와 만료 비회원 행 정리(보존 스케줄러)가 먼저다.
지금은 주체당 버킷(IPv4 주소 1개 · IPv6 /64)만 있어 분산된 주소로 발급 행(`support_guest_session`)을 늘릴 수 있고, 전역 발급 버킷은 두지 않았다(PR 결정 항목).
support-service(8087) 직접 접근은 게이트웨이 제한을 거치지 않으므로 사설망 전제(§5-1)에 기댄다.
