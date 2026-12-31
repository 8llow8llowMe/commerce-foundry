# 상담 대화·고객 메시지 내부 기반 (#470 PR-B1b/B1c)

`conversation`은 대화의 소유와 초기 상태를 관리한다. 공개 HTTP 계약은 없으며 내부 Java 진입은
`ConversationInternalUseCase → ConversationInternalFacade → ConversationProcessor → RepositoryPort`다.
HTTP가 없으므로 coding-conventions §8-1의 ExceptionHandler 생략 예외를 적용한다.

## 모델과 소유

대화는 양수 Snowflake `id`, nullable `memberId` 또는 `guestSessionId` 중 정확히 하나의 양수 소유자,
`locale=KO|EN`, `channel=WEB`, `status`, `lastSeq`, 낙관적 락 `version`과 BaseEntity 감사 시각을 가진다.
소유 XOR·양수·순번 비음수는 도메인과 DB check가 함께 강제한다. 외부 회원은 auth 소유 ID이며
JPA 관계나 서비스 간 물리 FK를 두지 않는다. 비회원 세션도 raw FK와 컬럼 주석으로 참조한다.
신규 상태는 `AI_ACTIVE`, 순번은 0이다. 상태 전이 · 담당자 · 상담원 이관은 아래 "상담원 이관 상태 머신 (#471)" 절이 정본이다.
AI 실행, 해결 정보, 소유 변경 기능은 아직 없다.

내부 memberId는 인증 경계에서 검증된 신뢰 가능한 양수 ID만 전달한다. 호출자가 임의의 회원 ID를 받는
공개 API로 직접 노출해서는 안 된다. Snowflake ID는 추측 방지 비밀이나 인증 수단이 아니다.
조회는 PK와 소유자를 함께 제한한다. 없는 ID, 타 회원, 타 비회원, 회원/비회원 교차 조회는 모두
404 `SUPPORT_010`의 같은 고정 메시지다. 잘못된 회원 ID와 누락 언어는 각각 400 `SUPPORT_110/111`이다.
Info는 `id/locale/channel/status/lastSeq`만 반환하며 소유 ID·토큰·지문을 포함하지 않는다.

## 트랜잭션과 비회원 인증

Facade가 트랜잭션을 소유한다. 회원 조회는 읽기 전용, 생성과 비회원 조회는 짧은 쓰기 트랜잭션이다.
다른 컨텍스트 조합은 Facade만 GuestSessionProcessor를 호출하고 반환된 domain `GuestSessionIdentity`를
자기 Processor로 넘긴다. 다른 컨텍스트 Info·Port·Repository·예외를 참조하거나 Facade에서 예외를 번역하지 않는다.

비회원 생성·조회는 매번 `resolveForUpdate`로 canonical 토큰 검사 → 지문 계산 → ID만 조회 → guest 행의
EntityManager refresh와 PESSIMISTIC_WRITE NOWAIT 획득 → Clock 읽기와 microsecond 정규화 → 만료·폐기 재검증을 수행한다.
엔티티 잠금 질의는 오래된 영속성 컨텍스트의 버전을 refresh 전에 거절할 수 있으므로 ID만 투영한다.
기존 영속성 컨텍스트에 읽힌 행이 있어도 refresh로 최신 폐기를 확인한다. ID 조회와 refresh 사이 폐기도 이때 재검증한다.
반환된 신원은 락을 유지하는 트랜잭션 안에서만 유효하다. 락 순서는 guest → conversation이며 외부 I/O는 없다.
`jakarta.persistence.lock.timeout=0`은 PostgreSQL NOWAIT다. 양수 timeout 설정은 PostgreSQL에서 대기 상한을 보장하지 않는다.
락 조회와 refresh의 잠금 실패는 SQL·자격 증명·원인 예외를 붙이지 않은 409 `GUEST_SESSION_004` 고정 메시지다.
같은 비회원의 동시에 수행된 조회도 409가 될 수 있다. 호출자는 완료 후 다시 요청할 수 있다.

guest 락을 먼저 얻으면 기존 revoke의 UPDATE가 커밋까지 기다린다. revoke UPDATE가 먼저면 비회원 업무가
NOWAIT 409로 거절된다. revoke 커밋 뒤에는 401 `GUEST_SESSION_001`이다. 형식 오류·없는 자격·만료·폐기도 같은 401이다.
생성과 조회를 함께 묶은 호출자 트랜잭션이 롤백되면 flush된 대화도 남지 않는다.

생성은 **비멱등**이다. 같은 소유자와 언어로 두 번 부르면 두 대화가 생성된다. 커밋 결과 불명이나 응답 유실은
자동 재시도하지 않는다. 공개 생성 API의 요청 키와 재조회 전략은 후속에서 설계한다.

## 검증과 후속 경계

도메인 불변식과 H2/PG 공통 계약으로 소유 격리·초기 상태·비멱등 생성·DB check·롤백·만료·폐기를 검사한다.
실제 PostgreSQL 17에서는 NOWAIT 경합, 오래된 영속성 컨텍스트의 폐기 refresh, 양방향 revoke 경합을 검증한다.
테스트는 생성된 전체 support DDL 스냅숏으로 초기화하고 Hibernate validate를 적용한다.

이번 기반은 HTTP·요청 제한·Redis·WebSocket·AI·이관·이벤트·회원 연결을 제공하지 않는다.
공개 진입은 PR-B2의 인증 및 요청 제한과 함께 추가한다. 비회원 자격 만료 7일과 대화 보존 30일은 별도 정책이며,
본문 보존은 아래 [메시지 본문 보존 정리](#메시지-본문-보존-정리-470)를 따른다. 회원 연결·소유 승계는 후속에서 참조 및 폐기 원자성을 설계한다. #470 전체 완료로 보지 않는다.

## 고객 메시지 추가와 재생

내부 Java 진입은 `ConversationMessageInternalUseCase → ConversationMessageInternalFacade →
ConversationMessageProcessor → ConversationRepositoryPort/MessageRepositoryPort`다. 메서드는
`appendForMember(conversationId, memberId, clientMessageId, rawContent)`와
`appendForGuest(conversationId, token, clientMessageId, rawContent)`다. 신뢰할 수 있는 양수 회원 ID만 전달한다.
비회원 Facade는 기존 GuestSessionProcessor의 resolveForUpdate를 먼저 호출하고 domain 신원을 넘긴다.
항상 guest → conversation 순서로 잠그며 Facade 트랜잭션 안의 MANDATORY Processor가 처리한다. 외부 I/O는 없다.

대화 잠금도 소유자로 제한한 ID 투영 → getReference → refresh(PESSIMISTIC_WRITE, timeout=0) 순서다.
refresh 뒤 소유자를 다시 검사하고 최신 상태·lastSeq·version을 사용한다. 없는 대화와 소유 불일치는 모두 SUPPORT_010이다.
소유 확인 뒤 키·본문을 검증한다. 키는 소문자 canonical UUID 36자이며 UUID 버전은 제한하지 않는다.
본문은 raw와 canonical 모두 null·blank를 금지하고 UTF-16 길이 1~2000을 검사한다.
PostgreSQL이 저장할 수 없는 NUL 문자도 SUPPORT_113으로 거절한다.

고객·상담원이 쓴 글의 저장 본문은 `MessageContentPolicy.canonicalizeAuthored`가 만든다(#1783). NFKC로 정규화하고 두 단계로 가린 뒤 strip한다.

1. 이관 판정과 같은 `SensitiveContentDetector`가 찾은 값을 모두 가린다. 비밀번호·인증번호·OTP·CVC·PIN은 이름표를 남기고 값만 `[SECRET]`으로 바꾼다.
   `482 913`처럼 나눠 쓴 뒷묶음과 `ab12,cd34`처럼 붙여 쓴 나머지까지 한 값으로 본다. 카드·계좌·주민번호는 기본 규칙이 값 전체를 알아보면 그 이름(`[CARD]` 등)을,
   아니면(공백으로 나눈 계좌, en dash로 묶은 카드 등) `[SECRET]`을 쓴다.
2. 나머지에 ai-core의 `new PiiMasker(Map.of()).mask(..., List.of())`로 기본 개인정보를 가린다.

순서를 지킨다. 기본 규칙을 먼저 적용하면 `계좌로 110 123 456789`가 `[ADDRESS] 123 456789`로 바뀌는 것처럼 판정 문맥과 값의 일부가 사라져 나머지가 원문으로 남는다.
비밀번호 뒤에 전화번호·주소가 이어지면 비밀번호 구간은 그 시작에서 멈춘다. 게시 FAQ·배송·공개 상품 답변처럼 시스템이 만드는 본문은 2만 적용한다. AI Configurer를 import하지 않으며 AiClient 빈·AI 호출·계량은 없다.
raw 본문과 지문은 저장하지 않는다. 이름·비정형 주소·주문번호는 완전 탐지할 수 없으므로 개인정보 제거를 보장하지 않는다.
본문·키·토큰·원인 예외를 로그에 남기지 않으며 Message·MessageInfo의 toString도 본문·키를 숨긴다.

**규칙 변경과 재생 호환(#1783).** 재생은 저장된 본문이 같은 원문을 지금 규칙 또는 2만 쓰던 이전 규칙으로 가린 결과와 같으면 인정한다(`matchesStored`).
정책 버전 칸은 두지 않는다. 이전 규칙으로 저장한 행은 고치지 않으며 재생하면 저장된 그대로 돌려준다. 다음에 규칙을 바꿀 때도 이전 결과를 비교 목록에 남긴다.
구버전 인스턴스가 함께 떠 있는 배포 중에는 새 인스턴스가 저장한 비밀번호 포함 메시지를 구버전에 같은 키로 다시 보내면 409 SUPPORT_014가 날 수 있다.
가린 결과의 2000자 검사는 새로 저장할 때만 한다.

멱등 범위는 `(conversationId, clientMessageId)`다. 같은 키와 같은 canonical masked 본문(위 호환 규칙 포함)이면 기존 MessageInfo를 반환하고
부모 seq·version과 메시지 행을 바꾸지 않는다. 서로 다른 전화번호도 둘 다 `[PHONE]`이면 같은 본문으로 간주한다.
같은 키에 다른 canonical 본문은 SUPPORT_014다. 종료 상태에서도 기존 키 재생은 허용하지만 인증·소유 확인은 항상 선행한다. 보존 정리로 본문을 지운 메시지의 같은 키 재전송도 SUPPORT_014다.
새 키만 상태를 검사한다. 회원 · 비회원 모두 AI_ACTIVE·WAITING_AGENT·HUMAN_ACTIVE에서 추가할 수 있다.
비회원 상담원 연결 플래그(`store.support.guest-handoff`)는 이관 진입만 막는다 — 이미 이관된 비회원 대화는 플래그를 끈 뒤에도 소유자가 계속 쓴다(#471).

새 메시지는 Math.addExact로 부모 순번을 1 증가시키고 부모 saveAndFlush 후 메시지 insertAndFlush한다.
둘은 하나의 트랜잭션이며 메시지 삽입 실패나 호출자 롤백 시 부모 seq·version도 함께 복구된다.
메시지는 양수 Snowflake id·대화 ID·seq, CUSTOMER(고객) 또는 AGENT(담당 상담원, #471 A3) 작성자, COMPLETED 상태를 가지며 추가만 한다. 저장한 행을 고치는 경로는 본문 보존 정리 하나이고, 그 일괄 UPDATE 때문에 엔티티에 Hibernate `@Immutable` 을 붙이지 않고(7.2 는 예외로 막는다) 모든 칸을 `updatable = false` 로 둔다.
원 작성자는 잠근 대화의 소유자로부터 정하고 양수 memberId/guestSessionId XOR를 도메인·DB check로 강제한다.
후속 회원 연결이 생겨도 이 원 작성자 기록은 보존한다. DB unique는 대화별 seq 및 요청 키다. 물리 FK·JPA 관계는 없다.

고정 오류는 상태 409 SUPPORT_011, 잠금 409 SUPPORT_012, 낙관 충돌 409 SUPPORT_013,
키/메시지 unique 충돌 409 SUPPORT_014, 순번 소진 409 SUPPORT_015, 키 400 SUPPORT_112, 본문 400 SUPPORT_113이다.
예상 잠금·낙관·unique 충돌은 원인 예외 없이 반환한다. 이름이 일치하는 두 메시지 unique만 변환하고 다른 DB 장애는 전파한다.
HTTP·WebSocket·AI 응답·상태 전이·이벤트·회원 연결·삭제 보존은 제공하지 않는다.

메시지 검증은 domain/policy 단위와 H2/PostgreSQL 공통 계약으로 멱등·소유·상태·원자 롤백·DB check/unique를 검사한다.
부모를 flush한 뒤 실제 메시지 unique 실패로 트랜잭션 전체가 복구되는지 검사한다.
오래된 영속성 컨텍스트의 부모는 refresh로 최신 seq를 사용한다. PostgreSQL 전용 계약은 동일 대화 NOWAIT,
재시도 시 seq 1/2와 같은 키 단일 행, 다른 대화의 독립 진행, 양방향 비회원 폐기 경합을 검사한다.

## 소유자별 메시지 커서 조회 (#470 PR-B1e)

기존 내부 Java 진입에 `getForMember(conversationId, memberId, afterSeq, size)`와
`getForGuest(conversationId, token, afterSeq, size)`를 추가한다. 회원 ID는 신뢰할 수 있는 인증 경계에서 확정한 양수다.
비회원은 매 호출마다 Facade가 기존 `resolveForUpdate`로 인증하고 domain 신원만 Processor에 전달한다.
인증과 소유 확인은 커서·크기 검증보다 먼저 수행한다. 없는 대화와 다른 소유자·회원/비회원 교차 조회는 같은 404 SUPPORT_010이다.
잘못된 회원 ID는 400 SUPPORT_110, 비회원 만료·폐기·잘못된 토큰은 기존 401 GUEST_SESSION_001,
비회원 잠금 경합은 기존 409 GUEST_SESSION_004다. CLOSED·RESOLVED를 포함한 모든 대화 상태에서 읽을 수 있다.

소유자 조건을 포함한 scalar `lastSeq` projection으로 현재 트랜잭션에서 관측한 상한을 한 번 고정한다.
0은 정상적인 빈 대화이며 조회 결과 없음과 구분한다. 영속성 컨텍스트의 오래된 부모 엔티티 값을 사용하지 않는다.
메시지는 `conversationId`와 `afterSeq < seq <= lastSeq`로 한정하고 seq 오름차순으로 DB에서 최대 `size + 1`행만 읽는다.
기존 `(conversation_id, seq)` unique 인덱스를 사용하며 count 쿼리·전체 조회·새 인덱스·DDL 변경은 없다.
`0 <= afterSeq <= lastSeq`, `1 <= size <= 100`이며 잘못된 커서는 400 SUPPORT_114, 잘못된 크기는 400 SUPPORT_115다.
`afterSeq == lastSeq`이면 빈 목록, hasNext=false, nextCursor=afterSeq다.

반환은 `MessagePageInfo(messages, hasNext, nextCursor, lastSeq)`다. 목록은 방어 복사해 수정할 수 없고
기존 MessageInfo만 사용하므로 원 작성자 ID·요청 키·토큰을 노출하지 않는다. 저장한 canonical 본문을 재마스킹하지 않는다.
기본 마스킹 뒤에도 이름·주소 등의 개인정보가 남을 수 있어 본문 접근 인가가 계속 필요하다.
MessagePageInfo의 toString은 메시지 수와 커서만 남기며 본문은 포함하지 않는다.

hasNext는 이번 호출의 관측 상한 안에서 다음 행이 존재한다는 뜻이다. nextCursor는 실제 반환한 마지막 seq이며
빈 목록이면 입력 afterSeq다. lastSeq는 관측 상한이므로 다음 커서로 사용하면 안 된다.
다음 호출에는 nextCursor를 전달한다. 매 호출마다 상한을 다시 읽으므로 페이지 사이에 커밋한 새 append도 순서대로 받을 수 있다.
두 SELECT 사이에 append가 커밋해도 현재 페이지는 처음 관측한 상한까지만 반환한다.
hasNext=false는 영구 종료가 아니며 같은 nextCursor로 나중에 폴링할 수 있다. 별도 snapshotUpper 입력은 없다.

Facade는 기존 REQUIRED를 유지한다. 회원 조회만 readOnly=true이며, 비회원 조회는 인증 잠금을 위한 짧은 쓰기 트랜잭션이다.
Processor는 MANDATORY다. 호출자 트랜잭션의 미커밋 append도 읽고, 호출자가 롤백하면 부모 순번과 메시지가 함께 복구된다.
기본 READ COMMITTED에서는 각 호출이 당시 커밋된 상한을 관측한다. 더 강한 격리의 외부 트랜잭션에 참여하면 그 스냅숏을 따른다.
부모에는 추가 잠금을 잡지 않는다. 비회원 잠금은 참여한 트랜잭션 종료까지 유지되어 먼저 인증한 조회는 revoke를 기다리게 하고,
revoke가 먼저 잠근 경우 NOWAIT 409, 폐기 커밋 뒤에는 401이다. 외부 I/O는 수행하지 않는다.

이 조회는 현재 소유자가 바뀌지 않고 append와 부모 순번 증가가 원자적이며 메시지를 물리 삭제하지 않는 현재 모델을 전제로 한다.
본문 보존 정리는 행과 순번을 남기고 본문만 덮으므로 이 보장을 바꾸지 않는다. 향후 소유 이전·행 삭제를 구현할 때는 다시 설계해야 한다. 후속 HTTP·WebSocket 진입도 인증 우선순위,
소유자 범위, 실제 반환 커서, DB 조회 상한, 본문 비로깅 계약을 보존해야 한다. 공개 HTTP·WebSocket 계약은 이번 범위에 없다.

별도 H2/PostgreSQL 읽기 계약으로 소유·인증 우선순위, 커서·크기 경계, 모든 상태 읽기, 오름차순 무누락 페이지,
DB의 size+1 제한과 count 부재, 두 SELECT 사이 append, 오래된 부모의 scalar 상한, 호출자 자기 쓰기·롤백을 검증한다.
PostgreSQL 17 전용 검증은 양방향 비회원 조회·폐기 잠금 경합을 확인하며 기존 support DDL 스냅숏과 Hibernate validate를 사용한다.

## 고객 REST 진입 (#470 PR-B2a)

기존 대화에 대한 공개 진입은 Controller → ConversationWebUseCase → ConversationWebFacade → 기존 Processor → Presenter다.
WebFacade는 InternalUseCase/Facade를 호출하지 않는다. 회원·비회원 분기는 검증된 JWT memberId의 존재로 정하고
회원일 때 guest 헤더는 무시한다. 비회원 인증 잠금을 유지하기 위해 Facade의 짧은 쓰기 트랜잭션 안에서
GuestSessionProcessor.resolveForUpdate → Conversation/MessageProcessor 순서로 조합한다. 게시 FAQ 선택에 필요한 외부 I/O는 메시지 커밋 뒤의 별도 단계에서 실행한다.

| 메서드·경로 | 입력 | 성공 dataBody |
|---|---|---|
| POST /api/v1/support/conversations (#470 B2b-2) | 인증 헤더, {locale: KO\|EN} | id(String), locale, channel, status, lastSeq |
| GET /api/v1/support/conversations/{id} | 인증 헤더 | id(String), locale, channel, status, lastSeq |
| GET /api/v1/support/conversations/{id}/messages | cursor=0, size=20 기본 | messages, hasNext, nextCursor, lastSeq |
| POST /api/v1/support/conversations/{id}/messages | Idempotency-Key, {content, includeFaqAnswer?} | id(String), conversationId(String), seq, authorType, status, content, 선택 faqAnswer 또는 faqNotice |
| POST /api/v1/support/conversations/{id}/resolve (#1783) | 인증 헤더, {answerMessageId: String} | id(String), locale, channel, status, lastSeq |

모두 Response 봉투와 Cache-Control: no-store를 사용한다. POST 신규·동일 키 재생은 모두 200이며
저장된 마스킹 본문만 반환한다. 소문자 canonical UUID, 본문 2000 UTF-16 상한·NUL 거절·소유 우선 검증은
기존 Processor가 담당한다. 형식이 유효한 다른 소유자·없는 대화는 같은 404 SUPPORT_010이다.
잘못된 JSON·숫자 바인딩은 400 SUPPORT_100이며 본문 값과 자격 증명을 오류에 싣지 않는다.

**상담 열기(#470 B2b-2)** — `POST /api/v1/support/conversations` 는 "열린 대화 가져오기 또는 만들기"다. 소유자(회원 · 비회원 세션)마다
열린(해결 · 종료 전) 대화는 하나뿐이고, 있으면 그 대화를(요청 locale 이 달라도 기존 언어 그대로), 없으면 AI_ACTIVE 새 대화를 둘 다 200 으로 준다.
멱등 키가 없다 — 응답 유실 · 새로고침 · 탭 중복이 모두 같은 대화를 받는다. 해결 · 종료 뒤 다시 열면 새 대화다(지난 대화는 아이디로 계속 읽힌다).
불변식은 DB 가 강제한다: `open_member_id` · `open_guest_session_id`(열린 대화면 소유자 칸 그대로, 해결 · 종료면 null — 엔티티 저장 직전에 맞춘다)에
각각 유니크 `uk_support_conversation_open_*`, check `ck_support_conversation_open`. 비회원은 자격 행 잠금으로 같은 세션 요청이 줄을 서고,
회원은 잠글 행이 없어 동시에 만든 두 요청 중 패자가 유니크에 걸려 **409 SUPPORT_016** 이다(다시 보내면 승자의 대화). locale 이 없으면 400 SUPPORT_111.
내부 `createForMember` · `createForGuest` 도 같은 유니크를 따라 이미 열린 대화가 있으면 SUPPORT_016 이다. 게이트웨이는 `support-write` 한도로 센다.
FE 는 위젯을 열 때 한 번 부르고 conversationId 를 보관한다(메시지 쓰기와 한도를 같이 쓴다).

유효한 CUSTOMER bearer는 JWT memberId만 사용하고 비회원 헤더를 무시한다. 잘못되거나 만료된 bearer는
공개 경로에서도 security-core가 먼저 401로 거절하며 비회원으로 대체하지 않는다. 운영자는 403이다.
bearer가 없으면 기존 X-Support-Guest-Token이 필요하며 누락·형식 오류·미등록·폐기·만료는 동일한 401 GUEST_SESSION_001이다.
인증 오류도 캐시하지 않는다. 문법상 잘못된 JSON·숫자는 MVC 바인딩에서 먼저 400이 될 수 있다.
서비스의 no-store는 `global/web/SupportCacheControlFilter`가 보안 필터보다 먼저 `/api/v1/support/**` 전체(컬렉션 POST·비회원 발급 포함)에 건다.
퍼센트 인코딩·매트릭스 변수도 MVC와 같은 PathPattern으로 판정한다(#470 PR-B2b-1 — 이전에는 `/conversations/` 하위만이었다).

고객 조회의 대화 상세는 표의 다섯 필드를 반환한다. 메시지 목록은 표의 페이지 필드와 메시지별 `id`, `conversationId`, `seq`, `authorType`, `status`, `content`만 반환한다.
대화·메시지 ID는 문자열이다. 회원·비회원 세션·작성자·담당자 식별자, 요청 멱등 키, 자격 증명과 내부 작성 근거는 이 조회에서 응답에 싣지 않는다. 본문은 저장된 마스킹 결과다. 마스킹 후 남을 수 있는 개인정보도 소유자 인가로 보호한다.

`ConversationPublicPrivacyPostgresTest`는 합성 PostgreSQL과 공개 HTTP에서 다른 소유자와 미존재의 동일한 404 봉투, 잘못된 문법에 대한 원문 없는 400, 고객과 상담원이 작성한 메시지의 공개 필드·본문을 확인한다.
비회원은 다음 페이지의 커서가 있어도 만료 시각에 도달하거나 세션 폐기가 커밋되면 401 `GUEST_SESSION_001`을 받는다. 실패 봉투에는 대화 데이터가 없으며, 조회와 실패 응답 모두 `Cache-Control: no-store`다.
비회원 자격 만료·폐기는 조회 자격을 닫는 경계다. 본문 보존 기간은 [메시지 본문 보존 정리](#메시지-본문-보존-정리-470)가 따로 정한다.
정리 보류·증거 보존과 운영 승인 검토는 [상담 자료 정리의 승인 경계](support-retention-review-boundary.md)를 참고한다.

POST 메시지는 게이트웨이 support-write 필수 정책을 통과해야 한다. B2b-1부터 support-write는 비회원 발급(`support-guest-session`)을 뺀
`/api/v1/support/**` POST 전부를 센다 — 앞으로 생기는 상담 POST도 보호 없이 열리지 않는다(id는 그대로라 진행 중인 버킷이 이어진다). 제한기/IP 해석 비활성·주체 부재·Redis 장애/타임아웃은
503 GATEWAY_002, 실제 한도 초과만 429 GATEWAY_006 + Retry-After다. 조회는 이 쓰기 정책으로 세지 않는다.
배포는 기존 신뢰 프록시/IP HMAC 설정과 Redis가 필요하다. 전역 IP 해석의 기본 OFF에서는 상담 쓰기를 열지 않는다.

FE #223은 재시도 시 같은 키와 본문을 유지하고 다음 조회에 nextCursor를 사용한다. hasNext=false 후에도 같은 커서로 폴링할 수 있다.
계약 검토자는 seonghoho다. 이 PR에는 비회원 발급·대화 생성 HTTP(B2b), WS·티켓(C), AI·이벤트·새 DDL이 없다.


B2a의 locale/channel/status/authorType/message status는 coding-conventions §11의 제어 코드 예외다.
FE는 코드 자체를 문구로 표시하지 않고 언어 선택, 채널 처리, 입력·종료 동작, 말풍선 배치·완료 렌더링에만 사용한다.
표시가 필요하면 FE의 코드별 ko/en 문구로 변환한다. wire 값은 locale=KO|EN, channel=WEB,
대화 status=AI_ACTIVE|WAITING_AGENT|HUMAN_ACTIVE|RESOLVED|CLOSED, authorType=CUSTOMER|AGENT|AI(게시 FAQ · 공개 상품 답변과 회원의 배송 상태 답변, #222),
메시지 status=COMPLETED로 고정하며 각 응답 필드의 Swagger allowableValues에 명시한다.
명칭 변경·삭제는 계약 변경이고, 새 작성자·상태는 후속 API 계약과 FE 처리를 함께 확장한다.
게이트웨이의 /api/v1/support/** 응답도 초기 WebFilter와 커밋 직전 헤더 적용으로 no-store를 보장한다.
서비스에 닿지 않은 401·429·503에도 같은 계약을 적용하며 다른 서비스 경로의 캐시 정책은 바꾸지 않는다.

## 게시 FAQ 응답과 사용량 원장 (#222)

- 기존 메시지 POST에 `includeFaqAnswer: true`를 넣으면 게시 FAQ 답변 또는 현재 언어의 고정 안내를 요청한다. `support.ai.enabled` 기본값은 false다.
  답변은 별도 `faqAnswer`에 id(String), seq, sourceCustomerMessageId(String), content, documentId(String), revisionNumber를 돌려준다.
  고객 메시지 필드와 Cache-Control은 기존 계약을 따른다.
  저장한 FAQ 답변은 고객 본인(회원·비회원)의 메시지 조회 `GET .../messages`와 WebSocket(`snapshot`·`message.created`)에 작성자 `AI`로도 나간다. 창을 다시 열거나 새로고침해도 같은 id·seq·본문이 보인다. 저장본을 보여 주므로 이후 FAQ가 교체·철회되거나 상담원이 수락해도 이력은 바뀌지 않는다. 근거 문서가 없는 저장 전용 AI 메시지는 고객에게 나가지 않는다.
  어드민 대화 이력에는 FAQ 답변을 싣지 않는다. 어드민 예외는 하나다 — AI 답변의 저장(마스킹) 본문은 `support.ai-feedback.enabled`일 때 `CS_READ` 피드백 경로([운영자 피드백 어드민 API](#운영자-피드백-어드민-api-472))인 개선 목록과 대화의 AI 답변 목록(`GET /api/v1/admin/support/conversations/{conversationId}/ai-answers`)에 한해 나간다. 어드민 대화 메시지 읽기(`.../messages`)는 계속 AI 메시지를 숨긴다. 회원 배송 답변의 공개 기준은 [API 계약](api-design-guide.md#회원-주문-배송-자동-응답-222)을 따른다.
- 회원·비회원 소유 확인과 고객 메시지 저장이 먼저 커밋된다. 새 저장만 원장 예약과 모델 선택을 시도한다.
  동일 키는 FAQ 근거가 있는 기존 답변만 현재 AI 상담과 원본 귀속 아래 재생한다. 최초 비옵트인·실패·기능 끔으로 저장된 같은 키는 재호출 없이 고객 메시지를 돌려준다.
- 원본 고객 메시지의 마스킹된 본문과 대화 언어를 사용한다. 후보는 같은 언어에 게시되어 승인·유효 조건을 충족하는 사이즈 또는 소재 FAQ다.
  NFKC, 공백 및 대소문자를 정리한 질문과 제목 전체가 정확히 일치하는 문서 한 건만 선택한다. 후보가 100건을 넘거나 일치 후보가 여러 건이면 고정 안내를 쓴다.
  모델에는 저장 가능한 답안을 확인한 뒤 게시 제목만 전달한다. 모델의 선택을 받은 후 서버가 게시된 리비전에서 본문을 다시 읽어 기존 마스킹 정책으로 저장하고, 근거를 붙여 반환한다.
- 원장과 모델 호출 중에는 DB 트랜잭션과 대화 잠금을 해제한다. 저장과 안내 직전에는 비회원 자격·대화 소유·원본·현재 AI 상태 및 메시지 직후의 대화 버전을 확인한다.
  지식 후보 유일성은 조회 스냅숏에 따르며, 선택한 문서는 공유 잠금 아래 현재 게시 포인터·승인·유효기간을 다시 확인한다.
  최종 판정보다 먼저 수락·취소·후속 메시지가 커밋돼 대화 상태나 버전이 바뀐 턴은 생략한다.
- `support-faq` 호출은 operations 원장에 사용량을 예약하고 동일 호출 아이디로 정산한다. 예산 거절·근거 부족은 허용 상태에서만 안전 안내로 이어진다. 예약 오류(`METERING_FAILED`)를 포함한 그 밖의 판정 호출 실패는 설정이 켜져 있으면 아래 AI_FAILURE 이관을 따른다(#471).
  정산 오류가 발생하면 모델 결과를 보존하고, 미정산 예약은 operations의 기존 회수 절차로 정리한다.
  실제 모델 전송은 ai-core의 단일 전송 경로를 지원하는 구성에 한정한다. 현재 지원되는 공급자는 OpenAI이며 Anthropic 단일 전송은 후속 범위다.
- **문장 먼저 보내기** — `support.faq-answer.stream-enabled`(`SUPPORT_FAQ_ANSWER_STREAM_ENABLED`, 기본·빈 값 false)를 켜면 판정을 통과한 답변을 저장하기 전에 문장 단위로 실시간 연결에 먼저 보낸다(프레임은 [실시간 연결](#실시간-연결-470-pr-1a--pr-1b) 9). 꺼져 있으면 잠금·조회·이벤트가 늘지 않는다. POST 응답의 필드와 내용은 켜도 같다.
  응답 시각은 늦어질 수 있다. 먼저 보내기 전체의 시간 예산은 1초(`FaqAnswerStreamProcessor.TIME_BUDGET`)이고 문장을 시작하기 전마다 확인한다. 이미 시작한 문장 하나는 끝까지 기다리므로, Redis 발행이 명령 타임아웃(1초)까지 막히면 최대 약 2초에 그 문장의 DB 처리 시간이 더해진다.
  폐기가 필요하면 발행이 한 번 더 있고, 저장 경합 재시도의 대기가 최대 50ms다. 예산을 넘으면 폐기 없이 멈추고 저장으로 간다.
  지금 원천은 잠금 아래 읽은 게시 본문(저장될 마스킹 본문과 같은 값) 하나이고 모델을 부르지 않는다. 생성 답변은 `AnswerTextSource` 구현을 바꿔 붙인다.
  - **문장 검사**(`AnswerSentenceGate`) — 문장이 끝났을 때만 검사하고, 하나라도 걸리면 그 문장과 이후를 모두 막는다. 같은 조각에서 뒤 문장이 막히면 앞 문장도 보내지 않는다. 문장 하나는 500자까지다.
    시작할 때 근거 본문 전체를 먼저 검사해 금지된 것이 있으면 아무 문장도 먼저 보내지 않는다. 검사하는 문장은 60개까지이고, 넘는 본문은 하나도 검사하거나 먼저 보내지 않고 완성 답변으로만 간다.
    근거: NFKC·공백·대소문자를 정리한 문장이 근거 본문에 그대로 있어야 하고, 낱말·숫자·이메일·URL 중간에서 맞은 것은 인정하지 않는다. 금지: 민감 정보 판정이나 마스킹에 걸리는 값, 결과를 약속하는 표현(`AnswerPromisePhrases` 한 곳의 고정 목록). 앞 문장과 이어 붙인 글, 폭 없는 글자를 지운 글도 함께 본다. 약속 표현은 애매하면 막는다.
    한글이 없는 문장은 `100%` 자체를 막는다 — 영문 혼용률(100% cotton) 답변은 먼저 보내지 않고 완성 답변으로만 간다. 국문은 `100% 보장`처럼 약속하는 말이 붙을 때만 막는다.
    근거 검사는 문장이 근거에 있는지만 본다. 근거의 절 하나만 떼어 뜻을 뒤집은 문장은 잡지 못하므로, 생성 답변을 붙이기 전에 이 검사를 보강한다.
  - **문장마다 재확인** — 짧은 새 트랜잭션에서 대화를 잠그고 이 턴이 최신인지(AI_ACTIVE·같은 버전·마지막 순번)와 게시본이 그대로인지 확인한 뒤 커밋 뒤에 낸다. 상담원 수락·새 메시지·철회가 먼저 커밋되면 그 뒤 문장은 나가지 않는다. 잠금 경합도 다시 시도하지 않고 멈춘다.
    켠 턴의 저장은 대화·비회원 세션 잠금 경합만 짧게(25ms 간격, 최대 3회) 다시 시도한다. 꺼져 있으면 기존처럼 한 번이다.
    문장 커밋과 발행 사이에 상담원 수락이 커밋되면 그 문장 하나는 DB 기준으로 수락 뒤에 발행될 수 있다. 상태 변경을 이미 받은 연결은 그 문장을 막는다.
  - 중간에 멈추거나 저장되지 않으면 보낸 문장을 폐기한다. 답변 하나에 최대 30문장이고 넘는 나머지는 완성 답변으로만 간다(폐기 아님). 멈춰도 저장·고정 안내 경로는 그대로다. 로그에는 사유 코드와 보낸 문장 수만 남긴다.

## 공개 카탈로그 근거 준비 (#222)

- support-service의 내부 읽기 포트는 서버가 선택한 양수 상품 ID, 국·영문과 상품 상세/사이즈표 종류만 받는다. product-service의 기존 공개 GET 두 경로에 `Accept-Language`를 전달한다. 인증 정보, 상담 원문, 임의 URL을 보내지 않는다.
- 상품 상세의 공개 이름·옵션 값·SKU 조합과 판매 상태 코드, 사이즈표의 단위·열·사이즈·치수만 사용한다. 영문으로 요청하면 상품이 제공한 필드별 한국어 폴백을 그대로 보존한다. 사이즈표의 행·열 이름은 저장 언어 그대로이며 단위는 코드로 읽는다. 상품 HTML·미디어·소재 블록·가격·비고는 근거로 전달하지 않는다.
- `404 PRODUCT_001`은 숨김과 부재가 같은 결과다. 공개 상품의 표가 없는 `200 dataBody:null`, 타임아웃, 응답 오류는 각각 구분한다. 실패에는 출처가 없다. 성공한 응답의 상품 ID를 요청과 대조해 `public-product:<id>` 또는 `public-size-chart:<id>`를 구성한다. 공개 원천에는 검증 가능한 콘텐츠 리비전이 없어 버전을 제공하지 않는다.
- 공개 읽기에는 `product-service` 서킷을 둔다. 전송 실패·시간 초과·5xx만 실패로 세고, 열려 있는 동안에는 호출하지 않고 조회 장애(`UNAVAILABLE`)로 끝난다. 상품은 고객 질문이 정하므로 없는 상품이나 한 상품의 잘못된 응답은 실패로 세지 않는다(원천이 응답했으므로 성공으로 기록) — 그 질문을 반복해 다른 상품 조회를 막을 수 없다.
- 서버는 승인한 상품 한 건과 대화 언어로 공개 근거 도구 목록을 만든다. 이름은 `read_public_product`와 `read_public_size_chart`뿐이다. 호출 인수는 최대 256 UTF-8 바이트의 JSON 객체이며 승인된 상품 ID의 정규 십진 문자열 `productId` 하나만 받는다. 회원·권한·언어·URL 등 다른 필드와 중복 키를 거절한다.
- 도구는 승인된 상품·언어로 #1353의 공개 읽기 포트를 호출한다. 조회 유형과 출처 ID가 모두 일치하고 실제 근거가 있을 때만 고정된 출처 ID와 구조화된 사실을 반환한다. 성공 JSON은 최대 8 KiB이며, 초과하면 자르지 않고 코드만 담은 오류를 반환한다. 숨김·부재, 표 없음, 타임아웃과 다른 조회 장애에도 출처나 원격 오류 원문을 반환하지 않는다.
- 내부 턴 검증기는 서버가 승인한 대화·원본 메시지·상품 조합과 신규 저장 영수증을 받는다. 잠금 아래 소유권(회원 우선, 비회원 자격 재검증), 현재 `AI_ACTIVE`, 버전·마지막 순번, 저장된 고객 원본·순번을 확인한다. 재전달, 이미 답변이 저장된 원본, 사람 검토 분류는 공개 조회를 열지 않는다.
- 커밋 뒤 활성 트랜잭션이 없는 호출만 받으며 외부 조회는 DB 잠금 밖에서 한다. 최초 조회가 성공하고 턴이 유지된 경우 같은 승인 상품·언어·도구로 한 번 더 읽어 고정 출처와 구조화된 사실이 동일한지 확인한다. 두 번째 조회 이후 잠금 아래 턴을 다시 확인한다. 출처·값이 바뀌거나 조회가 실패하거나 대화가 무효화되면 근거를 반환하지 않는다.
- 읽기가 확인된 턴만 내부 근거 제안을 만든다. 제안 검증은 같은 인증 주체·원본 턴·승인 도구로 공개 근거를 트랜잭션 밖에서 다시 읽고, 고정 출처와 구조화된 값이 여전히 같은지 검사한다. 이후 대화 쓰기와 같은 행 잠금 및 활성 트랜잭션 안에서 턴의 상태·버전·순번·기존 답변을 재확인한다. 상담원 수락이 잠금을 점유 중이거나 이미 커밋됐으면 제안을 거절한다.
- 공개 근거 제안의 내부 준비 판정은 같은 승인 도구의 근거와 최종 잠금 아래의 소유자·턴이 일치할 때 `READY`다. 유효한 근거가 바뀌거나 원천이 부재를 명시해도 같은 적격 턴을 확인한 경우에만 `NEEDS_HANDOFF_REVIEW`로 분류한다. 이관 대기·수락, 소유권 또는 비회원 자격 상실, 원본 턴 변경, 잠금 실패, 타임아웃·의존 장애·잘못된 응답처럼 적격성이나 근거를 확인할 수 없으면 `INELIGIBLE`이다. 이관 검토는 실제 이관 요청이나 비회원 이관 허용을 뜻하지 않는다. 게시 FAQ의 고정 안내와 본인 배송조회의 확인 불가·의존 장애 후속 처리는 각 기존 계약을 따른다.
- 현재 상담 메시지는 완료 기록만 저장하고, 공개 카탈로그 출처를 붙인 초안 보관·편집 계약은 없다. 검증은 메시지·순번·이력·이벤트를 쓰지 않는다. 반환된 판정은 별도 쓰기를 인가하지 않는다. 저장은 같은 쓰기 트랜잭션에서 마지막 로컬 판정과 함께 수행한다. 공개 원천 리비전이 없어 외부 값을 상담 트랜잭션에 고정할 수 없다. 위 준비 경계는 아래 [공개 상품 답변](#공개-상품-답변-222)이 쓴다. 초안 보관·편집 계약은 후속 범위다.

## 공개 상품 답변 (#222)

고객이 상품 하나를 명시하면 모델은 읽기 도구 이름만 고르고, 서버가 공개 상품·사이즈표를 읽어 고정 틀로 답한다. `support.ai.enabled`와 `support.catalog-answer.enabled`(`SUPPORT_CATALOG_ANSWER_ENABLED`, 기본·빈 값 false)가 모두 켜져야 동작한다. 하나라도 꺼져 있으면 관련 빈이 없고 기존 FAQ·배송 동작 그대로다.

- **진입** — `includeFaqAnswer: true`로 새로 저장한 고객 메시지만 대상이다. 배송 조회 턴 다음, 게시 FAQ 턴 앞에서 본다. 상품은 서버가 마스킹 전 원문에서 읽는다(`ProductInquiry`): `상품번호(는) N`·`product id|no.|number N`·`/products/N`의 **17~19자리** ID 하나다. 상품이 없거나 이 턴이 최신이 아니면 게시 FAQ 턴이 이어받는다.
  고르지 않는 글: 형식이 틀린 표기가 섞였거나, 다른 13자리 이상 숫자가 더 있는 글(`상품번호 A, B 비교`), `주문상품번호`처럼 앞에 한글이 붙은 이름표. `주문번호`·`order number` 이름표가 붙은 숫자는 있어도 된다.
  13자리 주민등록번호·16자리 카드번호를 상품으로 읽지 않으려고 17자리부터 본다. Snowflake ID는 2026-01-28 무렵부터 17자리이므로 그 전에 만들어 ID가 더 짧은 상품은 이 답변을 받지 못하고 기존 FAQ 경로로 간다.
  사람 검토 분류(환불·주문·개인정보 등)와 민감 원문은 모델 호출 전에 기존 이관(AI_DECISION)·차단 규칙을 따른다.
- **도구 선택** — `support-catalog` 기능으로 단일 전송 한 번(제한 5초, 동시 실행 대기 0.5초, 출력 64토큰)만 부른다. 모델에는 저장된 마스킹 본문(500자 이하)과 도구 이름·설명만 보낸다. 상품·회원·주문·대화 이력은 보내지 않는다.
  답은 `read_public_product`·`read_public_size_chart`·`NONE` 중 하나와 정확히 같아야 하고, 그 밖의 값은 모델 호출 실패로 본다. 도구 인수는 서버가 원문에서 읽은 상품으로 채운다. 500자를 넘는 글은 모델을 부르지 않고 `NONE`으로 본다.
- **답변** — 위 준비 경계로 근거를 두 번 읽고, 저장 직전에 한 번 더 읽어 같은지 본다(정상 턴의 공개 조회는 3회, 연결·읽기 제한 각 1초). 상품은 이름·판매 상태·옵션 그룹별 값·품절 또는 판매 종료 조합·SKU가 없는 조합(`선택할 수 없음`), 사이즈표는 단위와 행별 `열: 값`이다. 이름표는 대화 언어를 따르고 값은 공개 원천 그대로다. 가격·배송일·할인·환불은 답하지 않는다.
  사이즈표의 측정 기준·비고는 근거에 없어 답변에 넣지 않고, 끝에 상품 화면의 사이즈표를 확인하라는 고정 문구를 붙인다.
- **값 검사** — 이름표를 붙이기 전에 상품명·옵션 그룹명·옵션 값·열 이름·사이즈 라벨을 하나씩, 완성문을 한 번 더 본다. 걸리면 자르거나 고치지 않고 이관한다. 대화 언어와 무관하게 같은 기준이다.
  - FAQ와 같은 검사: 민감 정보·마스킹 대상, 약속 표현(`AnswerPromisePhrases`). 한글 없는 값의 `100%`도 막으므로 `100% cotton`은 이관된다.
  - 카탈로그 전용(`CatalogValuePhrases`): 배송·발송·출고·도착·할인·세일·특가·환불·반품·교환·보상·적립·쿠폰·무료와 영문 대응어(낱말 단위), `50% off` 꼴, URL·도메인, 제어·서식 문자. `세일러`·`보상화`(무늬 이름)·`new arrival`·사이즈 라벨 `FREE`는 막지 않는다.
  - 저장할 때 숫자의 뜻이 바뀌는 글자(`½`·`²`·`①`·`㎠`). `㎝`처럼 숫자와 무관한 호환 문자는 둔다.
  - 완성문 2,000자 초과, 옵션 조합 1,000개 초과, 그룹마다 값 하나씩인 조합으로 가리킬 수 없는 SKU.
- **저장과 발행** — 마지막 턴 판정과 저장은 같은 잠금 트랜잭션이고 이벤트는 커밋 뒤에만 나간다. 그 사이 상담원이 받았거나 새 메시지가 왔으면 아무것도 쓰지 않는다. 답변 행에는 `catalog_source_id`(`public-product:<id>`·`public-size-chart:<id>`)와 근거 JSON의 SHA-256인 `catalog_evidence_hash`를 함께 남긴다.
  답변은 POST 응답이 아니라 메시지 조회와 실시간 연결의 `authorType=AI` 메시지로 회원·비회원 본인에게 나간다. 첫 AI 답변·자동 해결 지표와 어드민 AI 답변 목록에도 포함된다. 같은 키 재전송은 모델·상품 조회 없이 고객 메시지만 돌려준다.
- **답하지 못한 턴**

  | 상황 | 결과 |
  |---|---|
  | `NONE` · 근거 부재·변경·조회 실패 | 상담원 이관(SYSTEM · AI_FAILURE) |
  | 값 검사에 걸림(금지 표현·주소·보이지 않는 글자·분수 문자) · 2,000자나 조합 상한 초과 · 설명할 수 없는 SKU | 상담원 이관(SYSTEM · AI_FAILURE) |
  | 모델 시간 초과·장애·잘못된 답 · 예약 오류 | 이관. `support.faq-answer.decision-failure-handoff=false`면 고정 안내 |
  | 사용 한도 초과 | 고정 안내(`faqNotice`) |
  | 비회원인데 비회원 이관이 꺼짐 | 고정 안내(`faqNotice`) |
  | 이관 트랜잭션이 실패 | 새 트랜잭션에서 최신 턴을 다시 확인하고 고정 안내(`faqNotice`). 그것도 실패하면 안내 없음 |
  | 이미 상담원이 받았거나 새 메시지가 온 턴 | 변경 · 안내 없음 |
  | 17자리보다 짧은 상품 ID · 다른 긴 숫자가 섞인 글 | 이 턴이 맡지 않는다. 기존 FAQ 결과 그대로 |

- 상품 이름 등 공개 값은 데이터로만 옮긴다. 모델에 보내지 않으므로 그 안의 지시는 도구 선택에 영향을 주지 않는다. 로그에는 예외 종류만 남기고 본문·상품명·식별자는 남기지 않는다.

## 실시간 연결 (#470 PR-1a · PR-1b)

DB 가 정본이고 실시간 전달은 최선 노력이다. 끊기거나 이벤트를 놓쳐도 클라이언트는 마지막으로 받은 순번으로 다시 구독해 메운다.

1. **티켓 발급** — `POST /api/v1/support/conversations/{conversationId}/stream-tickets`. 메시지 조회와 같은 인증 우선순위(회원 토큰 → 비회원 자격)와
   소유 확인을 거친다. 남의 대화 · 없는 대화는 404 다. 응답은 `{ticket, path:"/ws/v1/support", expiresInSeconds}`, 티켓은 32바이트 난수(base64url 43자)이고
   Redis `support:ws-ticket:{ticket}` 에 `support.stream.ticket-ttl`(기본 60초) 동안 둔다. 게이트웨이 `support-write` 한도(필수 보호)로 센다.
2. **연결** — `GET /ws/v1/support?ticket=...` (원시 WebSocket, STOMP 아님). 티켓은 `GETDEL` 로 한 번만 쓴다. 없음 · 만료 · 재사용 · 형식 오류면
   1008(정책 위반)로 닫는다. 인스턴스 연결 상한(`max-connections-per-instance`, 기본 500) · 대화별 상한(`max-connections-per-conversation`, 기본 3)을 넘으면
   1013 으로 닫는다. 허용 Origin 은 `SUPPORT_STREAM_ALLOWED_ORIGINS` 다(비어 있으면 브라우저 연결을 받지 않는다).
   게이트웨이는 `/ws/v1/support/**` 만 support 로 넘기고 토큰 인증을 걸지 않는다 — 티켓 검증은 support 가 한다(`GatewayRouteCoverageTest` 가 범위를 고정).
3. **받는 프레임** — `{"type":"subscribe","afterSeq":n}` · `{"type":"ping"}` 뿐이다. 그 밖의 형식은 1003 으로 닫고, `max-frame-bytes`(기본 4KB)를 넘는 프레임은
   컨테이너가 1009 로 닫는다. #470 초안의 SSE `Last-Event-ID`에 해당하는 재접속 커서는 WebSocket의 `afterSeq`다. 메시지 쓰기는 REST(멱등 키)로만 한다.
4. **보내는 프레임** — `snapshot{afterSeq, conversation, messages, truncated}`(afterSeq 다음 메시지, 최대 `snapshot-max-messages` 기본 500건. 넘으면 truncated=true 이고
   나머지는 커서 조회로 받는다) · `message.created{message}` · `conversation.status.changed{conversationId,status,lastSeq}` · `pong` · 답변 조각(아래 9).
   같은 snapshot의 모든 페이지는 소유 확인 때의 `conversation.lastSeq`를 상한으로 읽는다. 조회 중 온 이벤트는 snapshot 뒤에 보내고,
   이미 보낸 메시지 순번 이하는 버린다. 조회 중 버퍼가 가득 차 새 이벤트를 담을 수 없으면 4500으로 닫아 마지막 커서로 재접속하게 한다.
   재구독·빈틈 복구 때 대화의 현재 소유를 확인한다. 비회원은 티켓에 묶인 세션을 잠가 만료·폐기도 다시 확인한다.
   소유나 자격을 잃으면 1008, 비회원 세션 잠금 경합 등 임시 조회 실패는 재접속할 수 있는 4500으로 닫는다.
   비회원 폐기는 재구독·빈틈 복구 때 적용되며, 순번이 이어지는 실시간 전송은 아래 연결 수명 정책을 따른다.
5. **전달 시점** — 고객 메시지 저장 · 이관 요청 · 취소 · 상담원 수락 · 상태 변경 · 상담원 메시지 · 공개 자동 답변(게시 FAQ, 공개 상품, 회원 배송)은 **커밋 뒤** 이벤트를 낸다. 롤백되면 나가지 않는다.
   자동 답변의 바깥 프레임도 `message.created` 이고 `authorType=AI` 다. FAQ 답변은 요청한 탭이 POST 응답과 같은 답변을 한 번 더 받으므로 id · seq 로 합친다. 배송 답변은 비회원 연결에 보내지 않는다.
   여러 대를 차례로 교체하는 동안 FAQ · 공개 상품 답변 이벤트를 모르는 구버전 인스턴스는 그 이벤트를 버린다(`SUPPORT_STREAM_RELAY_DECODE_FAILED`, 본문 없음). 구버전에 붙은 탭에 빠진 답변은 창을 다시 열어 이력을 처음부터 읽을 때 보인다.
   본문은 저장된(마스킹된) 값만 싣고, 로그에 본문 · 토큰 · 티켓을 남기지 않는다.
6. **수명** — `max-connection-duration`(기본 30분, 비회원은 자격 만료가 더 이르면 그때)이 지나면 서버가 1001 로 닫는다. 클라이언트는 새 티켓으로 붙어 재구독한다.

7. **인스턴스 간 전달 (#470 PR-1b)** — `SUPPORT_STREAM_RELAY_ENABLED=true`(기본 false)면 커밋 뒤 이벤트를 이 인스턴스 연결에 바로 넘기고
   Redis 채널 `support:events:conversation` 에도 낸다. 다른 인스턴스는 받아서 자기 연결에 넘기고, 자기가 낸 것은 출처 아이디로 걸러 두 번 보내지 않는다.
   채널에는 이벤트(마스킹 본문 포함)만 싣고 티켓 · 토큰은 싣지 않는다. Redis 가 죽으면 같은 인스턴스 전달만 하고, 내보내기 실패는 요청을 실패시키지 않는다
   (`SUPPORT_STREAM_RELAY_PUBLISH_FAILED` 경고 로그, 본문 없음). **support 를 두 대 이상 띄우기 전에 켠다** — 끈 채로 늘리면 다른 인스턴스에 붙은 고객은
   새 메시지를 다음 재구독까지 받지 못한다.
   탈퇴한 회원의 연결 끊기(#1932)는 같은 스위치로 **따로 둔 채널** `support:events:member-disconnect` 에 낸다. 출처 아이디와 회원 아이디만 싣는다. 대화 채널의 모양은 그대로라 구버전 인스턴스도 대화 이벤트를 계속 읽는다.
   받는 쪽은 탈퇴 이벤트 소비 스위치와 무관하게 늘 듣고, 그 회원의 연결을 대화와 상관없이 1008 로 닫는다. 동작과 한계는 [회원 탈퇴 종료](#회원-탈퇴-종료-1932)에 있다.
8. **순번 빈틈 복구** — pub/sub 은 최대 한 번 전달이고 인스턴스마다 도착 순서가 다를 수 있다. 연결은 보낸 순번보다 2 이상 앞선 메시지, 또는 보낸 순번보다
   앞선 `lastSeq` 의 상태 이벤트를 받으면 보낸 순번 다음부터 DB 에서 다시 읽어 `snapshot`(그 `afterSeq` 포함)을 먼저 보낸다. 늦게 온 같은 순번은 버린다.
   빈틈이 `snapshot-max-messages` 를 넘으면 truncated=true snapshot 만 보내고 그 이벤트는 보내지 않는다 — 나머지는 클라이언트가 커서 조회로 받는다.
   FE 는 `snapshot` 을 구독 응답뿐 아니라 연결 중 언제든 받을 수 있고, `afterSeq` 다음 메시지를 순번으로 합친다.
9. **답변 조각 (#222, 기본 꺼짐)** — 저장 전에 먼저 보여 주는 임시 표시다. 회원·비회원 모두에게 간다.
   - `{"type":"answer.delta","conversationId","sourceCustomerMessageId","index","text"}` — `index` 는 0부터 연속이다. `text` 를 순서대로 이어 붙이면 완성 답변의 앞부분과 같다(문장 사이 공백·줄바꿈은 다음 조각 앞에 붙는다).
   - `{"type":"answer.discarded","conversationId","sourceCustomerMessageId"}` — 보여 준 조각을 지운다. 그 연결에 조각을 보낸 적이 있을 때만 온다.
   - 완성은 기존 `message.created`(`authorType=AI`, 원본 바로 다음 순번)다. FE 는 다음 중 하나면 임시 표시를 지운다: 완성, 폐기, AI_ACTIVE 가 아닌 상태, 원본보다 큰 순번의 메시지를 받음, 연결이 끊김. 조각은 끊긴 채로 끝날 수 있다.
     폐기 이벤트도 최선 노력이라 유실될 수 있다. 그러면 POST 응답을 받지 않는 다른 탭에는 재연결·상태 변경·다음 메시지까지 임시 표시가 남을 수 있다.
   - 저장하지 않으므로 `snapshot` 과 메시지 조회에 없고, 순번 커서와 빈틈 복구에 영향을 주지 않는다. 놓친 조각은 다시 보내지 않는다.
   - 연결마다 다시 거른다: 구독 전·snapshot 조회 중이면 버린다(대기열 없음). 마지막으로 보낸 상태가 AI_ACTIVE 가 아니거나, 마지막으로 보낸 메시지가 원본 고객 메시지가 아니거나(완성 답변·새 메시지 뒤), 번호가 이어지지 않거나, 이미 폐기한 원본이면 보내지 않는다.
     인스턴스 간 전달은 순서가 뒤바뀔 수 있어, 한 조각이 빠지거나 늦으면 그 연결은 나머지 조각 없이 완성 답변을 받는다.
   - 내부 이벤트는 `ANSWER_DELTA`·`ANSWER_DISCARDED` 다. `messageId`·`seq` 는 원본 고객 메시지의 것이고, 조각 번호는 `content` 앞에 `번호:` 로 붙인다(`"0:첫 문장."`).
     구성요소를 늘리지 않아 배포 중 이전 인스턴스는 이 두 이벤트만 버린다(`SUPPORT_STREAM_RELAY_DECODE_FAILED`).

대화 생성 API · 동시 열린 대화 상한은 PR-2 다. 지금은 support 가 auth · 게이트웨이와 같은 Redis 계정을 쓴다 — 서비스별 ACL(`~support:*` · `&support:events:*`)은 #470-C 다.

## 상담원 이관 상태 머신 (#471)

### 허용 전이 표

도메인 `Conversation` 의 `TRANSITIONS` 표만 전이를 허용한다. 표 밖은 `ConversationTransitionException` 이고 Processor 가 409 `SUPPORT_020` 으로 바꾼다.
같은 상태로의 전이는 담당자가 바뀌는 재배정만 허용한다. 멱등(200 무변경)은 Processor 에서 판정한다.

| 전이 | 행위자 | 진입 |
|------|--------|------|
| AI_ACTIVE → WAITING_AGENT | 고객(회원) · 비회원(플래그 on) · 시스템 | 고객 `POST .../handoff`, 시스템은 #222-D 가 부른다 |
| AI_ACTIVE → RESOLVED | 고객(회원) · 비회원 | 고객 `POST .../resolve` — 마지막 메시지인 공개 AI 답변을 해결로 확인할 때만(#1783) |
| WAITING_AGENT → AI_ACTIVE | 고객(회원) · 비회원 | 고객 `POST .../handoff/cancel` — 대기 중일 때만 |
| WAITING_AGENT → HUMAN_ACTIVE | 어드민(CS_MANAGE), 담당은 수락자 본인 또는 지정 운영자 | 어드민 `POST .../assign` |
| HUMAN_ACTIVE → HUMAN_ACTIVE | 어드민(CS_MANAGE), 지정 운영자로 담당 변경 | 어드민 `POST .../assign {assigneeMemberId}` |
| WAITING_AGENT → CLOSED | 어드민(스팸 · 중복) | 어드민 `PATCH .../status {CLOSED}` |
| HUMAN_ACTIVE → RESOLVED · CLOSED | 어드민 | 어드민 `PATCH .../status {RESOLVED\|CLOSED}` |
| AI_ACTIVE · WAITING_AGENT · HUMAN_ACTIVE → CLOSED | 시스템 | 회원 탈퇴 이벤트([회원 탈퇴 종료](#회원-탈퇴-종료-1932)) — 회원 대화만 |
| RESOLVED → CLOSED | 시스템 | 표에만 둔다. 부르는 곳은 아직 없다 |
| RESOLVED · CLOSED → 그 밖 | 없음 | 재문의는 새 대화 |

재개 전이는 두지 않는다. RESOLVED · CLOSED 는 열린 칸을 비우므로 재문의는 새 대화를 만든다(#470 B2b-2 "소유자당 열린 대화 1개" 와 충돌하지 않게).
고객은 기존 대화 열기 API를 사용한다. 이미 열린 후속 대화가 있으면 그 아이디를 받으며, 원래 대화의 상태와 메시지는 원래 아이디에서 계속 읽을 수 있다.
해결·종료 또는 이관 요청의 무변경 재시도는 200으로 응답하고 별도의 전이 기록, 이관 알림 또는 실시간 상태 이벤트를 추가하지 않는다.

`ConversationReopenTransitionPostgresTest`는 고객·운영자 JWT와 PostgreSQL을 사용해 상담 중 대화의 해결·종료를 각각 검증한다. `CS_READ`만 있는 운영자의 상태 변경은 403이며, 허용된 상태 변경과 같은 요청의 재시도는 200을 반환한다. 이미 끝난 대화에서 다른 종결 상태로 바꾸려 하면 운영자 API는 409 `SUPPORT_020`을 반환한다.
고객은 이전 대화에서 새 메시지를 쓰거나 이관을 다시 요청할 수 없으며, 기존 메시지는 그대로 읽고 같은 멱등 요청을 재생할 수 있다. 새 대화를 연 뒤 같은 열기·이관을 반복해도 새 대화와 이관 기록은 각각 하나다. 상태 변경 감사는 요청별로 남고, 재시도로 상태 이력이나 이관 outbox가 늘어나지 않는다.

이관 사유 `handoffReason` 은 진입 경로 3종(`CUSTOMER_REQUEST` · `AI_DECISION` · `AI_FAILURE`)으로 고정한다. 고객 · 비회원은 CUSTOMER_REQUEST,
시스템은 AI_* 만 쓴다. AI_DECISION 의 세부 사유는 대화가 아니라 전이 기록에만 남긴다([AI_DECISION 이관 진입](#ai_decision-이관-진입--규칙-분류-471)). 사유와 요청 시각은 둘 다 있거나 둘 다 없다(도메인 + `ck_support_conversation_handoff`). 취소하면 둘 다 비운다.

FAQ 판정 AI 호출이 예외로 끝나면(타임아웃 · 공급자 오류 · 거절 · 응답 형식 오류 · 입력 · 마스킹 실패 · 사용량 원장 장애 등) SYSTEM · `AI_FAILURE` 로
WAITING_AGENT 에 넣는다(#471). 새 트랜잭션에서 대화를 다시 잠그고, 이 턴이 아직 현재일 때만 이관한다 — AI_ACTIVE 이고 이 고객 메시지가 마지막이며 버전이 같다.
상담원이 이미 받았거나 새 메시지가 왔으면 아무것도 바꾸지 않는다. 운영자 사용 한도 초과(`AiException` `BUDGET_EXCEEDED`)는 한도가 풀릴 때까지
모든 FAQ 턴이 상담원 큐로 몰리지 않도록 이관하지 않고 고정 안내를 준다. 비회원 대화는 `store.support.guest-handoff=true` 일 때만 이관하고 아니면 고정 안내다.
판정이 '답하지 않음'을 정상 반환한 경우와 저장 단계의 DB 예외는 AI 장애가 아니므로 고정 안내다. 대화 · 비회원 세션 잠금이 겹치면 이관만 짧게
최대 3회 시도하고(판정은 반복하지 않는다), 그래도 실패하면 롤백하고 고정 안내를 준다.
이관한 턴의 응답에는 `faqAnswer` · `faqNotice` 가 없고 상태 변화는 WebSocket 상태 프레임으로 전한다(AI_DECISION 이관과 같은 모양).
`support.faq-answer.decision-failure-handoff=false`(`SUPPORT_FAQ_DECISION_FAILURE_HANDOFF_ENABLED`)면 모든 실패에 고정 안내만 준다. 기본은 켜짐이다.

### AI_DECISION 이관 진입 — 규칙 분류 (#471)

새 고객 메시지를 저장한 **같은 트랜잭션**에서 `InquiryClassifier` 로 판정하고, 사람 검토(`ELEVATED` · `URGENT`)면 SYSTEM · `AI_DECISION` 으로
WAITING_AGENT 에 올린다(이관 기록 · outbox 도 같은 트랜잭션). 자동 답변(게시 FAQ 판정 · 공개 카탈로그 근거 · 회원 배송 조회)은 모두 이 커밋 **뒤에**
`AI_ACTIVE` 인 턴만 처리하므로, 이관된 턴은 모델 · 원장 · 외부 조회를 한 번도 부르지 않는다. 비회원 이관이 꺼진 쇼핑몰(`store.support.guest-handoff=false`)의
비회원 턴은 이관하지 않지만, FAQ 턴과 공개 근거 검증이 같은 분류를 다시 보고 후보 조회 · 모델 판정 없이 고정 안내로 떨어진다.

| 분류 | 잡는 표현(국 · 영) | 긴급도 |
|------|--------------------|--------|
| 사고 | 오배송 · 파손 · 분쟁 · 이중/무단 결제, wrong item · damaged · dispute · charged twice | URGENT |
| 불만 · 상담원 요청 | 불만 · 항의 · 상담원 · 담당자 연결, complaint · live agent | ELEVATED |
| 주문 변경 | 주문/결제 취소 · 변경, 배송지 · 맞춤 제작 변경, cancel/change order | ELEVATED |
| 승인 · 예외 · 보상 | 승인 · 예외 · 보상, approve · exception · compensat* | ELEVATED |
| 반품 · 교환 · 환불 요청 | 방법 · 절차 안내 질문이 아니거나 요청 문장이 있는 경우, 환불해 주세요 · 환불 처리, refund me · process my refund | ELEVATED |
| 금전 약속 | 배상 · 손해배상 · 위자료 · 소송 · 고소 · 법적 조치 · 변호사 · 소비자원/소비자보호원 · 공정위 신고, 금액을 특정한 지급 요구("3만원 돌려주세요" · "5,000원 물어 주세요"), 쿠폰 · 적립금 · 포인트 지급 요구, lawsuit · lawyer · sue you · take you to court · chargeback · "give me store credit" · "I want a $20 coupon" · "you owe me $30" · "you must pay me for damages" · claim/seek damages | ELEVATED |
| 민감 정보 | 주민등록번호 · SSN · 카드번호 · 계좌번호 · 비밀번호/인증번호/OTP/CVC/PIN 원문 | ELEVATED |

- **금전 약속과 APPROVAL**: '보상' · compensat* 는 기존 APPROVAL 이 이미 잡는다. "보상 판매 정책이 뭐예요?" 같은 단순 문의도 ELEVATED 인 기존 동작을 바꾸지 않았고,
  금전 약속 규칙에는 APPROVAL 에 없는 표현만 둔다. 쿠폰 · 적립금은 **요구 동사**가 있을 때만 잡는다 — 명령형(주세요 · 줘 · 주십시오 · 달라 · 지급해 주세요 ·
  넣어 주세요 · 지급하세요)과 요구 선언(요청합니다 · 요구합니다), 영문 give me · send me · I want. 존댓말 질문('주시나요' · '주실 수 있나요'), 명사 '요청은',
  의문 어미('나요' · '까요' · '?')가 바로 붙은 문장, 사실 질문('Do you send me coupons ...?' · 'Do I need a coupon ...?')은 요구가 아니다 —
  "쿠폰은 어떻게 사용하나요?" · "적립금 언제 지급되나요?" · "회원가입 쿠폰 주시나요?" · "생일 쿠폰 요청은 어디서 하나요?" · "3만원 이상 무료배송인가요?" ·
  "Do you offer coupons?" 는 NORMAL 이다. 'Can you give me store credit?' 은 공손한 요청으로 보고 ELEVATED 다. '택배상자'의 '배상', '소비자 상담센터'(운영 문의)는 제외한다.
  영문 damages 는 지급 요구 문맥(you must/should pay (me) · pay me · I demand · pay for my damages · claim/seek/sue for damages)일 때만 잡는다 —
  "Who pays for damages during shipping?" 은 NORMAL 이다.
- **민감 정보는 마스킹 전 원문으로 판정한다.** 저장 본문은 `PiiMasker` 가 숫자를 `[RRN]` · `[CARD]` 로 바꾸는데, 주문번호(13~19자리)도 `[CARD]` · `[RRN]` 으로
  가려져 저장 본문으로는 구분할 수 없다. 그래서 메시지 쓰기(`ConversationMessageProcessor`)가 원문을 판정해 참 · 거짓만 `MessageAppendInfo.sensitiveContent`
  로 넘기고, 이관 · FAQ 턴 · 공개 근거 검증이 저장 본문 분류와 함께 본다. 이 값은 **새로 저장한 고객 메시지**(`inserted=true`)에만 싣는다 —
  같은 키 재생(`inserted=false`)은 원문을 판정하지 않고 false 로 싣고, 이관 · FAQ 차단에 쓰지 않는다(재생 판정은 마스킹된 본문을 비교하므로 원문이 처음과
  다를 수 있다. 재생은 이관 · 자동 답변을 다시 열지 않는다). 상담원 메시지는 판정하지 않는다.
  서비스 간 쓰기(`ConversationMessageInternalFacade.appendForMember` · `appendForGuest`)는 이 값을 대화 긴급도에만 반영하고(#222) 이관하지 않는다 — 이후 internal 경로로 받은 고객
  메시지에 자동 답변을 붙이려면 웹 경로처럼 같은 트랜잭션에서 `ConversationHandoffProcessor.requestForInquiry` 를 먼저 거쳐야 한다.
- **민감 정보 오탐 정책** — 상담원 큐를 채우지 않도록 형식만으로 잡지 않는다(`SensitiveContentDetector`). 입력은 NFKC(전각 숫자 · 전각 하이픈 · 전각 공백) ·
  소문자 · 공백 정리 뒤다.
  - 주민등록번호: 앞 6자리가 실제 날짜(YYMMDD)이고 7번째가 1~8. 하이픈으로 나눈 형식은 그대로, 공백으로 나눈 형식과 붙여 쓴 13자리는 '주민' · '외국인등록' ·
    'rrn' 문맥이 있어야 한다("241218 1500000원 결제했는데" 는 제외).
  - SSN: 같은 하이픈의 3-2-4, 지역 000 · 666 · 9xx · 그룹 00 · 일련 0000 제외. 붙여 쓴 9자리는 'ssn' · 'social security' 문맥이 있어야 한다.
  - 카드: 13~19자리 Luhn 통과 + (4자리 묶음 · 4-6-5 표기, 또는 '카드 ' · '카드번호' · 'card ' · 'card number' 문맥). 붙여 쓴 숫자만으로는 잡지 않는다.
    붙여 쓴 숫자는 바로 뒤의 이름표('카드번호' · 'card number')도 문맥으로 본다(#1783). '카드로 결제' 처럼 번호를 가리키지 않는 말은 문맥이 아니다.
    묶음 표기는 주문번호 · 송장 낱말이 **숫자에 바로 붙을 때만**('주문번호 ' · '주문 ' · '송장 ' · 'order number ' · 'order # ' · 'tracking ' 직후) 주문번호로 본다 —
    "주문할 때 쓴 카드 4111 1111 1111 1111 로 환불해 주세요" · "배송비 결제한 카드 4111-…" 은 카드다. 연도만 나열한 묶음("2023 2024 2025 2026")은 카드 문맥이 있어야 한다.
  - 계좌는 숫자 10~16자리와 '계좌' · '예금주' · 'bank account' · 'account number/no/#' · 'acct' · 'iban' 문맥(숫자 앞 20자 또는 뒤 12자)이 필요하다.
    붙여 쓰거나 하이픈으로 묶은 형태 외에 가로 공백으로만 나눈 2~4묶음도 판정한다(#1783). 공백 형태의 첫 묶음은 2~6자리, 뒤 묶음은 각각 1~8자리다.
    휴대폰 · 지역번호 · 070 · 050X 안심번호 · 080 · 대표번호와 NANP(하이픈이나 공백으로 나눈 3-3-4) 모양은 뺀다. 영문 'account' 단독은 계좌 문맥에 해당하지 않는다.
    공백 형태는 앞쪽의 전화 · 금액 · 치수 · 수량 표기가 계좌 문맥보다 가깝거나 숫자 바로 앞에 국제전화의 '+' 또는 통화 기호 · 코드가 있거나
    숫자 바로 뒤에 단위가 붙으면 제외한다.
  - 비밀번호 · 인증번호 · OTP · CVC · CVV · PIN: 낱말 바로 뒤(조사 · ':' · 'is' · '앞 두자리' 허용)의 숫자를 포함한 값.
    콜론 뒤 줄바꿈과 여는 괄호도 허용한다. '6자리' · '30초' · '8~16자' 같은 단위 표현, 값 자체가 단위 붙은 수('30sec' · '3cm' · '5min')나 시각('10:30'), 전화번호,
    "비밀번호를 잊어버렸어요" · "How do I reset my password?" 같은 값 없는 문의는 잡지 않는다.
    영문자가 섞인 값과 네 자리 이상 숫자('482913번이에요')에는 횟수 · 시간 단위를 적용하지 않고, '일치' · '자꾸' · '회원' 처럼 단위로 시작하는 다른 낱말은 단위로 보지 않는다(#1783).
  - 묶음 카드 · 주민번호 바로 뒤에 '원' · '개' 가 붙으면 금액 · 수량으로 본다.
  - 주민번호 · SSN · 붙여 쓴 카드 · 계좌는 주문 · 송장 · 운송장 · 배송 · 택배 · order · tracking 문맥(영문은 낱말 단위 — 'refund' · 'items' · 'ordered' 는 아니다)이
    자기 문맥보다 숫자에 가까우면 주문번호 · 송장번호로 본다.
  - 전화번호 · 이메일 · 날짜 · 금액 · 치수 숫자만으로는 이관하지 않는다. 문맥 없는 붙여 쓴 주민번호 · 카드번호는 놓친다 — 오탐(큐 적체) 비용을 더 크게 본 선택이다.
  - NANP 모양의 10자리 계좌는 잡지 않는다. FAQ 판정은 게시 제목만 모델에 보낸다.
- **세부 사유 (#1783)**: 왜 사람 검토인지는 `support_conversation_event.reason_detail` 에 코드 하나로 남긴다. 여러 개에 해당하면 아래 표에서 앞선 것 하나다
  (`HandoffReasonDetail` 선언 순서).

  | 순위 | 코드 | 위 분류 |
  |------|------|---------|
  | 1 | `INCIDENT` | 사고 (오배송 · 파손 · 분쟁 · 결제 사고) |
  | 2 | `SENSITIVE_INFO` | 민감 정보 — 원문에서만 드러난 경우와 저장 본문의 `[SECRET]` 포함 |
  | 3 | `MONETARY` | 금전 약속 (배상 · 금액을 특정한 지급 요구 · 법적 조치) |
  | 4 | `APPROVAL` | 승인 · 예외 · 보상 |
  | 5 | `ORDER_CHANGE` | 주문 변경 · 취소 |
  | 6 | `RETURN_EXCHANGE` | 반품 · 교환 · 환불 요청 ("환불해 주세요" 포함) |
  | 7 | `COMPLAINT` | 불만 · 상담원 요청 |

  AI_DECISION 이관에만 있다(도메인 + `ck_support_conversation_event_reason_detail`). 새 AI_DECISION 이관은 반드시 채우고, 이 칸이 생기기 전 기록은 null 로 둔다(소급 판정하지 않는다).
  `reason` · 대기열 `handoffReason` · 이관 outbox v1 · WebSocket · 지표 · 고객 응답은 진입 경로 3종 그대로이고 세부 사유를 싣지 않는다.
- **대화에 남기는 분류 (#222)**: 같은 판정의 분류(`InquiryCategory` — ORDER · DELIVERY · EXCHANGE_RETURN · SIZE · OTHER)와 긴급도(`InquiryUrgency` — 낮은 것부터
  NORMAL · ELEVATED · URGENT)를 `support_conversation.inquiry_category` · `inquiry_urgency` 에 남긴다. 어드민 상담 큐의 필터와 요약에만 쓴다.
  - **쓰는 때** — 새로 저장하는 고객 메시지에서만, 순번을 올리는 **같은 UPDATE** 에 싣는다. 따로 UPDATE 하면 대화 버전이 한 번 더 올라 자동 답변 턴의 버전 비교가 어긋난다.
    같은 키 재생 · 상담원 메시지 · AI 메시지는 바꾸지 않는다. 비회원 이관이 꺼져 이관하지 않은 대화와 이관 뒤의 고객 메시지, 서비스 간 쓰기도 남긴다.
  - **입력** — 이관과 같은 `InquiryClassifier.classify(저장 본문, 원문의 민감 정보 판정)` 이다. 원문에서만 민감 정보가 드러나도 최소 ELEVATED 다.
  - **누적** — `Conversation.recordInquiry` 가 정한다. 긴급도는 대화에서 가장 높은 값이고 내려가지 않는다. 분류는 새 문의의 긴급도가 지금보다 낮지 않으면 새 분류로
    바꾸되 구체적인 분류를 OTHER 로 덮지 않는다. 지금 분류가 OTHER 면 긴급도와 관계없이 구체적인 분류로 바꾼다.
    "배송 언제 와요" 뒤 "상담원 연결해 주세요" 는 DELIVERY · ELEVATED 다. 두 칸은 서로 다른 메시지에서 올 수 있다.
  - **null** — 두 칸은 함께 있거나 함께 없다(도메인 + `ck_support_conversation_inquiry`). 고객 메시지가 없거나 이 칸이 생기기 전 대화는 null 이고 소급 분류하지 않는다.
    칸이 생기기 전 대화에 새 고객 메시지가 오면 그 메시지부터 쌓는다.
    앱을 순차 교체하거나 되돌린 동안 구버전이 받은 메시지는 분류에 반영되지 않고, 다음 고객 메시지부터 다시 쌓는다.
  - 고객 응답 · WebSocket · 이관 outbox · 지표에는 싣지 않는다.
- **저장하지 않는 것**: 민감 정보 판정은 `MessageAppendInfo` 의 참 · 거짓만 메모리에서 쓰고, 결과는 대화 긴급도(ELEVATED 이상)로만 남는다(#222).
  판정기가 찾은 구간은 저장 전 마스킹에만 쓰고 로그에 남기지 않는다. 이관 기록 · outbox · 알림에는 민감 값 · 일치 구간을 싣지 않는다.
- **저장 본문**: 비밀번호류 값과 남은 민감 번호는 저장 전에 `[SECRET]`으로 가린다(#1783, "고객 메시지 추가와 재생"). 저장 본문을 다시 분류할 때 `[SECRET]`이 있으면
  사람 검토로 본다. 비회원 이관이 꺼져 이관하지 못한 턴도 가리기 전과 같이 모델을 부르지 않는다.
- **남은 위험**: 판정기가 놓치는 값은 가리지 못한다 — 숫자가 없는 비밀번호, 이름표 없는 인증번호, 전화번호 모양의 숫자 인증값, 한 자리씩 띄어 쓴 인증값, 문맥 없는 계좌.
  비밀번호 가운데 한글이 끼면 한글 앞까지만 가린다. 이 변경 전에 저장된 메시지는 그대로다.
  과거 행의 정리는 데이터 이관이라 별도 승인이 필요하다.
- **FE 영향 없음**: 고객 위젯은 기존 AI_DECISION 이관과 같은 모양을 받는다 — 메시지 응답에 `faqAnswer` · `faqNotice` 가 없고 상태는 WebSocket 상태 프레임으로
  WAITING_AGENT 가 온다. 새 필드 · 코드 · 오류는 없다. 어드민도 `handoffReason=AI_DECISION` 그대로이고,
  상세의 처리 이력에 `reasonDetail`(#1783), 대화 요약에 `category` · `urgency`(#222)가 더해진다.

### 전이 기록

`support_conversation_event` 는 추가만 한다. 전이 저장과 같은 트랜잭션에 쓰므로 기록 INSERT 가 실패하면 전이도 롤백된다.
종류는 `HANDOFF_REQUESTED`(사유 필수, AI_DECISION 이면 세부 사유도) · `HANDOFF_CANCELLED` · `ASSIGNED`(담당 필수) · `STATUS_CHANGED` 다.
`ASSIGNED` 의 행위자는 요청한 운영자이고 담당자는 새 운영자다. 재배정은 `HUMAN_ACTIVE → HUMAN_ACTIVE` 로 기록한다.
고객 · 어드민 행위자는 회원 아이디가 있고, 비회원 · 시스템은 없다. 같은 규칙을 도메인과 `ck_support_conversation_event_state` 가 함께 강제한다.

초기 이관 배포 DDL(`support-conversation-handoff.sql`)의 제약은 모든 동일 상태 이력을 거절한다. 해당 제약을 유지하는 환경에서 재배정을 배포하려면
`ADMIN`의 `HUMAN_ACTIVE → HUMAN_ACTIVE` 배정 이력만 허용하는 후속 제약이 필요하다. 적용 SQL과 PostgreSQL 17 검증 기록은 [#931 운영 DDL](https://github.com/8llow8llowMe/commerce-foundry/pull/931)에 있다.

`ConversationAdminPostgresPersistenceTest`는 대기 중인 대화의 직접 해결을 `SUPPORT_020`으로 거절하고 버전과 전이 이력이 그대로인지, 실시간 상태 이벤트 발행 없이 실패 감사 한 줄을 남기는지 검증한다.
또한 PostgreSQL 제약으로 대기 중 종료의 이력 INSERT를 실패시켜 대기 상태·버전·열린 대화 슬롯이 보존되고 실시간 상태 이벤트 없이 실패 감사만 남는지 확인한다.
제약 제거 뒤 같은 요청을 재시도하면 종료와 이력 한 건이 저장되고 실시간 상태 이벤트와 성공 감사가 한 번씩 남는다.

### 고객 이관 · 취소 API

`POST /api/v1/support/conversations/{id}/handoff` · `.../handoff/cancel` — 본문 · 멱등 키 없음, 인가식은 다른 고객 상담 API 와 같다
(`isAnonymous() or hasRole('CUSTOMER')`, 회원 JWT 가 비회원 토큰보다 우선). 응답은 200 + 대화 Detail 이다. 게이트웨이 support-write 필수 정책이 센다.

판정 순서(요청):
1. 인증 — 비회원 토큰 오류는 401 GUEST_SESSION_001
2. 소유 — 없는 대화 · 남의 대화 404 SUPPORT_010
3. 이미 WAITING_AGENT · HUMAN_ACTIVE 면 200 무변경 (응답 유실 뒤 재요청)
4. RESOLVED · CLOSED 면 409 SUPPORT_020
5. 비회원이고 `store.support.guest-handoff` 가 꺼져 있으면 409 SUPPORT_022
6. 전이 저장 + 기록

취소는 1 · 2 뒤 AI_ACTIVE 면 200 무변경, WAITING_AGENT 면 전이, 그 밖(상담원이 수락함 · 종료)은 409 SUPPORT_020 이다. 비회원 플래그는 취소를 막지 않는다.

트랜잭션은 Facade 하나다: 비회원 자격 잠금(`resolveForUpdate`) → 대화 행 `PESSIMISTIC_WRITE NOWAIT` → 도메인 전이 → `saveAndFlush`(@Version) → 기록 INSERT.
잠금 순서가 메시지 쓰기와 같아 교착이 없고, 진행 중인 메시지 쓰기와 겹치면 409 SUPPORT_012 로 빨리 실패한다. bulk UPDATE 는 쓰지 않는다.

### 고객 해결 확인 API (#1783)

`POST /api/v1/support/conversations/{id}/resolve` — 본문 `{"answerMessageId": "<메시지 아이디>"}` 는 필수다. 고객이 AI 답변으로 문의가 해결됐다고 직접 확인하는
경로이며, 인가식 · 비회원 토큰 · `Cache-Control: no-store` · 게이트웨이 정책은 이관 API 와 같다. 응답은 200 + 대화 Detail(`status = RESOLVED`)이다.
운영자 역할 토큰은 403 이다. 비회원 이관 플래그(`store.support.guest-handoff`)는 해결 확인을 막지 않는다.

판정 순서:
1. 본문 — 아이디가 없거나 비었거나 양의 정수 문자열이 아니면 400 SUPPORT_133, JSON 이 깨졌거나 아이디를 숫자 등 문자열이 아닌 값으로 보내면 400 SUPPORT_100
2. 인증 — 비회원 토큰 오류는 401 GUEST_SESSION_001
3. 소유 — 없는 대화 · 남의 대화 404 SUPPORT_010
4. 상태 — AI_ACTIVE 이거나 고객이 이미 확인한 해결(RESOLVED 이면서 담당자가 없음)이 아니면 409 SUPPORT_020. 상담원 대기 · 상담 중 · 상담원이 해결하거나 종료한 대화가 여기에 든다
5. 답변 — `answerMessageId` 가 대화의 마지막 메시지(`seq = lastSeq`)인 공개 AI 답변이 아니면 409 SUPPORT_025. 답변 뒤에 새 질문을 보냈거나, 지난 답변이거나,
   고객 메시지 · 비공개 AI 답변 · 다른 대화의 메시지면 여기에 든다. 공개 AI 답변은 게시 FAQ 근거(문서 · 리비전)가 저장된 답변과 회원 대화의 배송 자동 답변이다
6. 이미 확인한 해결이면 200 무변경 (응답 유실 뒤 재요청) — 기록 · 실시간 이벤트를 더하지 않는다
7. 전이 저장 + 전이 기록(`STATUS_CHANGED`, 행위자 CUSTOMER · GUEST)

트랜잭션과 잠금 순서는 이관과 같고, 실제로 바뀐 때만 커밋 뒤 상태 이벤트를 한 번 보낸다. 상담원에게 알릴 일이 없으므로 outbox 는 쓰지 않는다.
AI 답변 저장도 같은 대화 행을 잠그고 AI_ACTIVE 를 다시 보므로, 확인 뒤에 끝난 답변 생성은 저장되지 않는다. 확인한 답변의 아이디는 따로 저장하지 않는다 —
RESOLVED 뒤에는 메시지가 붙지 않아 확인한 답변은 언제나 마지막 순번의 메시지다.
확인한 대화는 열린 칸을 비우므로 재문의는 새 대화다. 담당자가 없는 RESOLVED 는 이 경로에서만 생기며, 어드민 목록 · 상세에서 `assigneeMemberId` 와 이관 칸이 `null` 이다.

### 어드민 상담 큐 · 배정 · 상태 변경 API (#471 A2 · #790)

경로는 `/api/v1/admin/support/conversations`, 진입은 `adapter/in/admin` → `ConversationAdminUseCase` → `ConversationAdminFacade` → `ConversationAdminProcessor` 다.

| API | 권한 | 동작 |
|-----|------|------|
| `GET ?status=&assignee=ME&category=&urgency=&page=&size=` | CS_READ | `PageResponse`. 기본 상태 WAITING_AGENT, 이관 요청 오래된 순 · 아이디 순(인덱스 `(status, handoff_requested_at, id)`). `assignee=ME` 면 내가 맡은 대화만. `category` · `urgency` 는 문의 분류 · 긴급도 필터다(아래 "문의 분류 필터") |
| `GET /{id}` | CS_READ | 요약 + 처리 이력(전이 기록, 오래된 순). 이력의 `reasonDetail` 은 AI 판단 이관의 세부 사유이고 없으면 null 이다(#1783). `previousConversation` 은 같은 고객의 직전 대화 요약이고 없으면 null 이다(아래 "직전 대화"). 메시지 본문 · 비회원 세션 아이디는 내리지 않는다 |
| `POST /{id}/assign` | CS_MANAGE · 감사 `CONVERSATION_ASSIGN` | 본문을 생략하면 본인 수락이다. `{"assigneeMemberId":"9007199254740993"}` 을 보내면 대기 중 대화를 지정 배정하거나 상담 중 담당자를 바꾼다. 이미 요청된 담당자면 200 무변경이다. |
| `PATCH /{id}/status {status}` | CS_MANAGE · 감사 `CONVERSATION_STATUS_CHANGE` | RESOLVED · CLOSED 만(그 밖은 400 SUPPORT_119). 같은 상태면 200 무변경, 표 밖은 409 SUPPORT_020 |

STAFF 는 CS_READ 만 있어 큐를 볼 수 있다. 수락 · 지정 배정 · 재배정 · 종료는 CS_MANAGE 가 필요하다. 응답의 상태 · 사유 · 처리 종류 · 주체는 `{code, name, description}` 이고 이름은 업무 언어다.
쓰기 응답은 처리 뒤 다시 읽은 상세다.

직전 대화(#1783): 재문의는 새 대화라 상담원이 앞 대화를 바로 열 수 있게 상세에 `previousConversation` 을 싣는다. 모양은 목록 요약과 같고 메시지 본문은 없다.

- **판정** — 같은 소유자의 대화 중 아이디(Snowflake)가 현재 대화보다 작은 것 가운데 가장 큰 1건이다. 상태는 가리지 않는다. 회원은 `member_id`,
  비회원은 `guest_session_id` 로만 찾고 두 칸을 섞지 않는다. 인덱스는 `(member_id, id)` · `(guest_session_id, id)` 다.
- **한계** — 비회원은 같은 비회원 세션 안에서만 이어진다. 세션이 새로 발급되면 앞 대화를 찾지 않고, 로그인 전 비회원 대화와 로그인 뒤 회원 대화도 잇지 않는다.
  서버 간 시계가 어긋난 채 종료 직후 재문의하면 드물게 앞뒤가 바뀌어 보일 수 있다. 저장된 데이터에는 영향이 없다.
- 목록 · 고객 응답 · 실시간 이벤트에는 싣지 않는다.

문의 분류 필터(#222)는 목록에 `category`(ORDER · DELIVERY · EXCHANGE_RETURN · SIZE · OTHER)와 `urgency`(NORMAL · ELEVATED · URGENT)를 더한다. 둘 다 선택이고 상태 · 담당자 · 대기 시간 조건과 함께(AND) 적용한다.
지정하면 분류 기록이 없는(null) 대화는 빠진다. 목록에 없는 값은 상태와 같이 400 SUPPORT_100 이다. 정렬 · 페이지 · 전체 건수 규칙은 그대로이고, 새 인덱스 없이 기존 `(status, handoff_requested_at, id)` 범위에서 거른다.
목록 · 상세 · 직전 대화의 요약은 `category` · `urgency` 를 `{code, name, description}` 으로 싣고 분류 기록이 없으면 둘 다 null 이다. 값을 정하는 규칙은 "AI_DECISION 이관 진입" 의 "대화에 남기는 분류" 를 따른다.

대기 시간 필터(#473)는 목록에 `waitMinMinutes`(포함), `waitMaxMinutes`(제외), `waitAsOf`(UTC 기준 시각)를 추가한다. 범위는 기본 상태를 포함해 `WAITING_AGENT`에 적용한다. 최소·최대 중 하나 이상과 기준 시각이 필요하며, 최소를 생략하면 0분이다. 분은 0 이상의 정수이고 최대가 있으면 최소보다 커야 한다. 잘못된 범위나 조합은 400으로 응답한다.

서버는 `handoffRequestedAt <= waitAsOf - min`을 적용한다. 최대가 있으면 `handoffRequestedAt > waitAsOf - max`도 적용한다. 이관 시각이 없는 대화는 범위 조회에서 빠진다. 같은 조건으로 전체 건수와 현재 페이지를 조회하고 기존 시각·ID 순서와 인덱스를 사용한다.

목록의 페이지와 전체 건수, 상세의 요약 · 처리 이력 · 직전 대화는 각각 한 요청의 PostgreSQL `REPEATABLE READ` 읽기 트랜잭션에서 같은 스냅샷으로 조회한다. `waitAsOf`는 대기 시간 필터의 기준일 뿐이다. 같은 기준 시각으로 다음 페이지를 요청해도 새 스냅샷에서 그때까지 커밋된 수락과 재배정을 반영한다. 운영 화면은 대기 시간과 현재 배정 상태를 보여준다. 온라인 상태·근무 시간·타임아웃을 이용한 상담원 가용성 판정은 이 조회의 범위 밖이다.

동시성: 어드민은 대화 행을 잠그지 않는다. Processor 가 시도마다 자기 트랜잭션에서 조회 → 도메인 전이 → `saveAndFlush`(@Version) → 기록 INSERT 를 하고,
낙관 충돌(SUPPORT_013)이면 Facade 가 새 트랜잭션으로 최대 3번 다시 시도한다. 다시 읽은 대화를 다른 상담원이 맡았으면 SUPPORT_021 로 끝난다(동시 수락 1승 1패).
지정 요청은 상태 · 담당자 · 이관 요청 시각을 읽고 읽기 트랜잭션을 닫은 뒤, auth-service 에서 대상 운영자의 활성 상태와 CS_MANAGE 를 조회한다.
대상이 없거나 자격이 없으면 400 SUPPORT_024, 조회 장애나 응답 계약 위반은 503 SUPPORT_503 이다. 쓰기 시도마다 처음 읽은 배정 상태와 비교하고 달라졌으면 409 SUPPORT_021 로 끝낸다.
배정할 수 없는 상태나 본인 수락 중 다른 담당자가 생겼을 때도 같은 409 다.

`ConversationConcurrentHandoffAcceptancePostgresTest`는 서로 다른 운영자 JWT로 같은 대화의 본인 수락을 요청한다. 두 번째 요청이 첫 요청의 버전 UPDATE보다 먼저 커밋하면 두 번째 요청만 200을 받고 첫 요청은 409 `SUPPORT_021`을 받는다.
PostgreSQL에는 승자의 담당자와 `WAITING_AGENT → HUMAN_ACTIVE` 배정 이력 한 건이 남는다. 앞선 이관 요청의 outbox 행은 그대로이며, 감사에는 두 요청의 최종 성공·실패가 각각 한 줄 남는다.

고객 글이 쓰일 때마다 version 이 오르므로 어드민이 기대 버전을 보내는 방식은 쓰지 않는다 — 재시도가 그 경합을 흡수한다. 고객 쪽 NOWAIT 잠금과 겹치면 어드민 UPDATE 가 잠깐 기다린다.

감사는 Facade 가 최종 결과(성공 · 실패) 한 줄을 남긴다. 대상은 `conversation:<id>` 다.

### 상담원 메시지 (#471 A3)

| API | 권한 | 동작 |
|-----|------|------|
| `GET /{id}/messages?cursor=0&size=20` | CS_READ | 고객 쪽과 같은 커서 페이지(114 · 115 오류도 같다). 고객 · 상담원 메시지를 순번 오름차순으로 보여준다. 읽기는 감사하지 않는다 |
| `POST /{id}/messages` + `Idempotency-Key` + `{content}` | CS_MANAGE · 감사 `CONVERSATION_MESSAGE_SEND`(본문 없음) | 작성자 AGENT, 작성자 칸은 상담원 회원 아이디 |

- **쓰는 사람**: HUMAN_ACTIVE 이고 본인이 담당일 때만 새 키를 쓴다. 그 밖(대기 · 다른 상담원 담당 · 해결 · 종료)은 409 SUPPORT_023 이다.
- **멱등**: 범위는 고객과 같은 `(conversationId, clientMessageId)` 다. 같은 상담원 · 같은 키 · 같은 정규화 본문은 상태와 무관하게 재생하고(종료 뒤 응답 유실 재시도 포함, 보존 정리로 본문을 지우기 전까지),
  본문이 다르거나 다른 작성자(고객 ↔ 상담원)가 같은 키를 쓰면 409 SUPPORT_014 다.
- **본문**: 고객 메시지와 같은 정책 — NFKC 정규화 · 개인정보 마스킹 · 1~2000자(SUPPORT_113), 키는 소문자 canonical UUID(SUPPORT_112).
- **잠금 · 순번**: 고객 쓰기와 같은 대화 행 `PESSIMISTIC_WRITE NOWAIT` 뒤 같은 `lastSeq` 를 1 올린다. 고객과 상담원이 한 순번을 나눠 쓰고, 겹치면 409 SUPPORT_012 로 빨리 실패한다
  (같은 키로 다시 보내면 된다). 낙관 재시도는 하지 않는다.
- **DB**: `support_message.author_type` enum check 에 AGENT 를 더하고, `ck_support_message_agent_author`(AGENT 면 회원 작성자 필수)를 둔다.
- **고객 화면**: 고객 메시지 조회에도 authorType=AGENT 가 섞여 나간다. 말풍선 배치는 FE 가 코드로 고른다.

### 회원 탈퇴 종료 (#1932)

고객 탈퇴 이벤트(`<ns>.auth.member-withdrawn` v1, #884)를 `MemberWithdrawnEventListener` 가 그룹 `<ns>.support.member-withdrawn` 으로 받아
**그 회원의 열린 상담을 CLOSED 로 끝내고 실시간 연결을 끊는다**. 메시지 · 담당자 · 이관 사유는 지우거나 바꾸지 않는다. 비회원 · 다른 회원 · 이미 끝난 상담은 건드리지 않는다.

- 스위치: `commerce.messaging.enabled` 와 `support.member-withdrawn.consumer.enabled`(`SUPPORT_MEMBER_WITHDRAWN_CONSUMER_ENABLED`, 기본 false)가 모두 true 일 때만 리스너와
  토픽 · DLT 확인을 등록한다. 공용 `required-topics` 에는 넣지 않는다. 켜는 순서는 [deploy-guide.md](deploy-guide.md) "탈퇴 회원 상담 종료 켜기 (#1932)" 절이다.
- 계약 정본은 auth-service `MemberWithdrawnMessage` 다. 종류 · 생산자 · aggregateType · 버전이 다르거나, 페이로드 · 탈퇴 시각이 없거나, 아이디가 양의 정수 문자열이 아니거나,
  페이로드 · aggregateId · Kafka 키의 회원이 서로 다르면 닫지 않고 바로 DLT 다. 로그 · 예외에는 eventId · 건수 · 예외 종류만 남긴다.
- 순서: ① 회원의 열린 대화 아이디만 읽고, 그 행을 **기다려서** 잠근 뒤 열린 상태와 회원을 다시 확인해 닫는다. 상태와 전이 기록(`STATUS_CHANGED`, 행위자 `SYSTEM`)은 한 트랜잭션이다
  ② 커밋 뒤 상태 프레임을 보낸다(닫았을 때만) ③ 연결 끊기를 보낸다(닫은 상담이 0건이어도 항상). 종료 시각은 탈퇴 시각이 아니라 처리한 시각이다.
- 다른 상담 쓰기는 잠금이 겹치면 바로 409 `SUPPORT_012` 지만 탈퇴 종료는 기다린다(기다리는 곳은 이것과 [보존 보류](#대화별-보존-보류-470)뿐이다). 메시지가 오가는 상담에서 재시도를 다 쓰고 DLT 로 가지 않게 하려는 것이다. 대기를 포함한 트랜잭션 상한은 5초다.
- 처리 기록(`processed_event`)을 두지 않는다. "열린 상담이 있으면 닫는다" 는 상태 조건으로 멱등이라 다시 온 이벤트는 닫을 것이 없어 성공한다.
- auth 를 다시 조회하지 않는다. 돈 · 재고를 바꾸지 않고, 위조 이벤트의 최대 피해는 한 회원의 열린 상담이 닫히고 실시간 연결을 표시가 있는 동안(기본 65초) 못 쓰는 것이다. 내용이 남고 고객은 새 상담을 열 수 있다.

| 실패 | 남는 것 | 처리 |
|------|---------|------|
| ① 트랜잭션 상한 5초 초과(잠금만 기다리면 약 4초에 끊긴다) · DB 오류 | 상태 · 기록 모두 그대로 | 컨슈머 재시도(기본 5회) 뒤 DLT |
| ① 커밋 뒤 프로세스가 멈춤 | 신호가 안 나감 | 이벤트를 다시 받아 0건으로 지나가고 ③ 을 보낸다 |
| ② · ③ 전달 실패 | 상담은 닫혔고 일부 연결이 남을 수 있음 | `SUPPORT_MEMBER_WITHDRAWN_SIGNAL_FAILED` 경고만 남기고 재시도하지 않는다. 남은 연결은 연결 수명 상한에 닫히고 쓰기는 이미 거절된다 |

연결 끊기는 인스턴스마다 회원을 **티켓 수명 + 5초**(기본 65초) 동안 메모리에 표시하고 그 회원의 연결을 1008 로 닫는다. 표시가 있는 동안 새로 붙는 연결도 닫으므로 탈퇴 전에 받은 티켓으로 다시 붙지 못한다.

동시에 온 요청은 먼저 잠근 쪽이 이긴다. 메시지가 먼저면 저장된 뒤 닫히고, 종료가 먼저면 메시지는 저장되지 않는다. 운영자가 먼저 끝냈으면 그 상태와 기록을 그대로 둔다.
자동 답변 · 자동 이관이 종료 뒤에 도착하면 저장하지 않고, 먼저 보낸 답변 조각은 `answer.discarded` 로 거둔다. `MemberWithdrawnConversationClosePostgresTest` 가 이 경합을 실제 행 잠금으로 확인한다.

남은 한계:

- 게이트웨이 고객 접속 차단(#1939, 기본 꺼짐)이 꺼져 있으면 다른 기기의 access 토큰은 만료까지 유효하다(`security-guide.md` §13-3). 정리와 겹치거나 그 뒤에 그 토큰으로 새 상담을 열면 열린 채 남고, 표시가 지난 뒤에는 새 티켓으로 다시 붙을 수도 있다.
  WAITING_AGENT · HUMAN_ACTIVE 는 운영자가 끝낼 수 있다. AI_ACTIVE 는 운영자 종료 전이가 없어 같은 이벤트를 다시 보내 닫는다.
  support 는 회원 단위로 토큰을 막지 않는다 — 그 차단은 게이트웨이 고객 접속 차단(#884 BE-4)의 몫이다.
- 다른 인스턴스에서는 상태 프레임과 닫기의 순서가 바뀔 수 있다. 결과는 같다. 이 신호를 모르는 구버전 인스턴스의 연결은 연결 수명 상한까지 남는다.
- 종료 전에 쌓인 이관 알림 outbox 는 그대로 나간다. 운영자는 이미 닫힌 상담의 알림을 한 번 받을 수 있다.
- DLT 로 간 이벤트는 자동으로 다시 처리되지 않는다. 운영자 알림은 operations 의 `DLT_ALERT_MEMBER_WITHDRAWN_ENABLED` 를 켜야 온다(#1931, `anomaly-notifications.md`).
  ERROR 로그와 `commerce.messaging.consumer.dlt.total` 로도 확인하고, 원인을 고친 뒤 토픽 보존 기간(7일) 안에 원 토픽으로 다시 보낸다.
- 시스템이 열린 상담을 닫는 경로는 이것 하나라 전이 기록만으로 탈퇴 종료를 구분할 수 있다. 무응답 자동 종료처럼 **다른 시스템 종료를 더하면 사유 칸(DDL)을 먼저 둔다.**

### 오류 코드

`SUPPORT_016` 같은 소유자의 열린 대화를 동시에 만든 요청의 패자(409, #470 B2b-2 — 다시 보내면 열린 대화를 받는다).
`SUPPORT_020` 표 밖 전이 · `SUPPORT_021` 다른 상담원이 이미 맡음 / 대기 아님 · `SUPPORT_022` 비회원 연결 꺼짐 · `SUPPORT_023` 내가 맡아 상담 중인 대화가 아님 · `SUPPORT_025` 확인하려는 답변이 마지막 공개 AI 답변이 아님(모두 409).
`SUPPORT_032` 보존 보류의 상태가 요청과 다름(다른 사유로 걸려 있거나 풀림, 409) · `SUPPORT_033` 그 대화의 보류가 아님(404).
고객 해결 확인의 답변 아이디 검증은 `SUPPORT_133` 이다. 보존 보류의 검증은 `SUPPORT_135`(보류 사유) · `136`(해제 사유) · `137`(보류 아이디)이다.
어드민 검증 메시지는 `ConversationValidationMessage` 의 `SUPPORT_116`(대화 아이디) · `117`(페이지) · `118`(크기) · `119`(바꿀 상태) · `120`(담당자 조건)이다.
장기 미수락 관측 internal 의 검증은 `SUPPORT_130`(최소 대기 분) · `131`(크기) · `132`(다음 페이지 커서)이다.

### 메시지 본문 보존 정리 (#470)

끝난 상담의 메시지 **본문만** 보존 기간이 지나면 지운다. 기준은 2026-12-25 사용자 결정(이슈 #470 댓글)이다. 기본 꺼짐이고 켜도 처음에는 건수만 센다.

| 구분 | 대상 | 보존 기간 |
|------|------|-----------|
| `DISPUTE_RECORD` | 교환 · 환불 · 파손 · 오배송 · 결제 문의, 상담원에게 이관된 대화, 종류가 불확실한 대화 | 3년 |
| `MEMBER_INQUIRY` | 그 밖의 단순 문의(회원) | 1년 |
| `GUEST_INQUIRY` | 그 밖의 단순 문의(비회원) | 30일 |

- **기산점**은 마지막 종료 시각이다. `RESOLVED` · `CLOSED` 로 바뀐 전이 기록 중 가장 늦은 `occurred_at` 을 쓰고, 서울 달력으로 기간을 뺀 컷오프보다 **앞설 때만** 지운다(같으면 아직 아니다).
  열린 대화와 [보류한 대화](#대화별-보존-보류-470)는 대상이 아니다. 종료 상태인데 종료 기록이 없는 대화는 기산점을 알 수 없어 지우지 않고 `undated` 건수로만 남긴다.
- **3년이 기본이고 단순 문의로 확인된 대화만 짧다.** 지우면 되돌릴 수 없어서다. 아래를 모두 만족해야 단순 문의다.
  - 이관 요청 · 배정 기록이 없다. 고객이 취소한 이관도 기록이 있으면 3년이다. 담당자 · 이관 사유 칸이 비어 있고 상담원 메시지가 없다.
  - 문의 분류가 `DELIVERY` · `SIZE` 이고 긴급도가 `NORMAL` 이다. `ORDER` 는 주문과 결제를 가르지 않고 `OTHER` 는 알아보지 못한 문의라 3년이다.
  - 고객 메시지가 모두 단순하다고 확인된다(`RetentionInquiry`). 대화의 문의 분류 칸은 뒤 메시지가 앞 분류를 덮으므로 저장 본문을 다시 본다.
    **허용 목록**이다. 문장마다 모든 낱말이 배송 일정 · 배송비 · 치수 질문 중 한 가지의 정해진 낱말이고 묻는 말이 있어야 한다("배송 언제 오나요?" · "How long does shipping take?").
    모르는 낱말이 하나라도 있으면 3년이다. 인사말만 있는 메시지는 막지 않는다. 그래서 단순 문의라도 다르게 쓰면 3년 남는다.
    낱말을 더할 때는 그 낱말로 교환 · 환불 · 파손 · 오배송 · 결제를 말할 수 없는지 먼저 확인하고 `RetentionInquiryTest` 에 반대 문장을 함께 넣는다.
- **지우는 방법**은 본문을 고정 문구로 덮는 것이다. 한국어 상담은 `보존 기간이 지나 삭제된 메시지입니다.`, 영어 상담은 `This message was deleted after its retention period.` 다.
  메시지 행 · 순번 · 작성자 · 요청 키 · AI 근거 아이디와 대화 · 전이 기록은 남으므로 커서와 상담 지표가 그대로다. 메시지의 `updated_at` 이 지운 시각이다.
  고정 문구를 바꾸면 이전 문구도 판별 목록에 남긴다. 빼면 이미 지운 메시지를 다시 지운다.
- **지운 뒤 달라지는 것**: 같은 키 재전송은 비교할 본문이 없어 409 `SUPPORT_014` 다. 피드백 개선 목록의 `messageContent` 는 `null` 이다. 지운 AI 답변에도 피드백 등록은 막지 않는다. 고객 · 어드민 메시지 목록과 실시간 연결은 고정 문구를 보여준다.

**실행.** `ConversationRetentionScheduler` 가 매일 한 번, 대화 아이디 순서로 한 묶음(기본 100개)씩 처리한다. 묶음마다 별도 트랜잭션(`READ COMMITTED`)이다.

1. 후보 대화의 아이디만 읽는다. 보류한 대화는 여기서 빠진다. 다음 묶음은 이 조회의 마지막 아이디 뒤에서 시작한다.
2. 대화 행을 `SKIP LOCKED` 로 잠근다. 다른 요청이 쓰고 있는 대화는 기다리지 않고 건너뛰며 다음 실행이 처리한다.
3. 잠근 뒤 상태 · 마지막 종료 시각 · 이관 기록 · 고객 본문 · 보류를 다시 읽어 판정하고, 만료된 대화의 본문을 한 번에 덮는다.

모든 상태 전이는 대화 행을 고친다. 그래서 정리 도중 대화가 다시 열리거나 다시 종료돼도 먼저 커밋된 전이는 3에서 걸리고, 아직 커밋되지 않은 전이는 2에서 건너뛴다.
지금은 끝난 대화를 다시 여는 전이가 없다. 이 전이를 더할 때도 대화 행을 고치는 규칙을 지켜야 한다.

- **중복 실행**: 기존 `support.shedlock` 의 전용 락으로 한 인스턴스만 돈다. 락이 먼저 풀려도 행 잠금과 "아직 지우지 않은 메시지" 조건 때문에 두 번 지우지 않는다.
- **상한**: 한 실행에서 지우는 대화 수(기본 2000, 미리보기에는 없다)와 실행 시간(기본 10분)에 상한이 있다. 묶음 사이에서만 확인하므로 한 묶음까지 넘을 수 있다.
- **실패**: 실패한 묶음만 되돌리고 그 실행을 멈춘다. 다음 실행이 처음부터 다시 찾는다.
- **로그**: 실행마다 `support retention finished` 한 줄에 구분별 건수만 남긴다. 본문 · 대화 아이디 · 회원 아이디 · 예외 메시지는 남기지 않는다.
  3년이 지난 대화는 구분을 따로 보지 않고 `disputeRecords` 로 센다. `retained` 는 살펴봤지만 남긴 대화(3년 대상이거나 후보로 고른 뒤 보류된 대화), `locked` 는 다른 요청이 쥐고 있어 건너뛴 대화다.
  `undated` 가 `-1` 이면 그 집계만 실패한 것이다. 후보에서 빠진 보류 대화는 대상 건수에도 `retained` 에도 없다(`undated` 는 보류와 관계없이 센다).

| `stop` | `complete` | 뜻 |
|--------|-----------|----|
| `EXHAUSTED` | `true` | 후보를 끝까지 봤다 |
| `CONVERSATION_LIMIT` | `false` | 대화 수 상한에 닿았다. 나머지는 다음 날 이어진다 |
| `TIME_LIMIT` (WARN) | `false` | 시간 상한에 닿았다. 3년으로 남는 단기 후보는 실행마다 다시 읽으므로 계속되면 뒤쪽 대화가 밀린다. 상한을 늘리거나 판정 결과를 저장하는 칸(DDL)을 더한다 |
| `FAILED` (ERROR) | `false` | 묶음이 실패했다. 같은 묶음이 날마다 실패하면 그 뒤 대화가 밀리므로 원인을 고친다 |

**스위치.** 켜는 순서는 [deploy-guide.md](deploy-guide.md) "상담 메시지 본문 보존 정리 켜기 (#470)" 절이다.

| 설정 | 기본 | 뜻 |
|------|------|----|
| `support.retention.enabled` (`SUPPORT_RETENTION_ENABLED`) | `false` | 꺼지면 스케줄러가 등록되지 않는다 |
| `support.retention.mode` (`SUPPORT_RETENTION_MODE`) | `PREVIEW` | `PREVIEW` 는 같은 판정으로 건수만 세고 아무것도 바꾸지 않는다. `ERASE` 만 지운다 |
| `support.retention.period.*` | `P3Y` · `P1Y` · `P30D` | 3년 미만의 분쟁 기록 기간, 30일 미만의 단순 문의 기간이면 기동하지 않는다 |

**본문 사본.** 저장소 안에서 메시지 본문을 영구 저장하는 곳은 `support_message.content` 하나다.

| 위치 | 본문 | 정리 |
|------|------|------|
| 이관 알림 outbox · 전이 기록 · 일별 지표 · AI 사용량 원장 | 없음(아이디 · 코드 · 시각 · 건수) | 대상 아님 |
| Redis pub/sub · WebSocket 프레임 | 있음. 저장하지 않는다 | 대상 아님. 이미 열린 화면은 새로 읽을 때 바뀐다 |
| AI 공급자 요청 | 게시 FAQ 판정은 FAQ 제목만 보낸다. 공개 상품 답변(`support.catalog-answer.enabled`)을 켜면 상품을 명시한 고객 글을 마스킹한 본문(최대 500자)으로 보낸다. 마스킹은 형식 있는 값만 가리므로 자유 글 속 이름·주소는 남을 수 있다 | 이 작업이 지우지 못한다. 공급자 쪽 보관은 공급자 설정·계약을 따른다 |
| `support_cs_message_feedback.masked_memo` | 운영자가 쓴 메모. 본문을 옮겨 적었을 수 있다 | **지우지 않는다.** 결정 범위가 메시지 본문이라 별도 결정이 필요하다 |
| DB 백업 · WAL · 복제본 · 아직 VACUUM 되지 않은 이전 행 | 있을 수 있다 | 이 작업이 지우지 못한다. 백업 보관 기간과 복원 뒤 재실행은 운영에서 정한다 |

### 대화별 보존 보류 (#470)

분쟁 · 조사 중인 대화를 본문 보존 정리에서 뺀다. 보류가 걸려 있는 동안 미리보기 · 삭제 모두 그 대화를 건너뛰고, 풀면 다음 실행부터 다시 대상이다.
보류는 본문 정리만 막는다. 상담 상태 · 답장 · 고객 화면은 달라지지 않고, 열린 대화에도 미리 걸 수 있다. 정리 스위치가 꺼져 있어도 쓸 수 있다.

> **보류가 성공하고 응답의 `contentErased` 가 `false` 면, 풀기 전까지 정리가 그 대화의 본문을 지우지 않는다.**

| 경로 (`/api/v1/admin/support/conversations/{conversationId}/retention-holds`) | 권한 | 결과 |
|------|------|------|
| `GET` | `CS_READ` | 200 |
| `POST` `{"reason"}` | `CS_MANAGE` | 새로 걸면 201 · 같은 사유로 이미 걸려 있으면 처음 보류 그대로 200 · 다른 사유면 409 `SUPPORT_032` |
| `POST /{holdId}/release` `{"reason"}` | `CS_MANAGE` | 200 · 같은 사유로 이미 풀었으면 그대로 200 · 다른 사유로 풀었으면 409 `SUPPORT_032` · 그 대화의 보류가 아니면 404 `SUPPORT_033` |

세 응답은 모양이 같다. 대화가 없으면 404 `SUPPORT_010` 이다.

```json
{
  "conversationId": "1234567890123456789",
  "contentErased": false,
  "activeHold": {
    "holdId": "1234567890123456792",
    "reason": {"code": "CUSTOMER_DISPUTE", "name": "고객 분쟁", "description": "고객과 다투는 중이라 상담 내용을 근거로 남깁니다."},
    "placedByMemberId": "1234567890123456791",
    "placedAt": "2026-12-30T03:00:00Z",
    "release": null
  },
  "holds": [
    {"holdId": "1234567890123456792", "...": "activeHold 와 같다"},
    {"holdId": "1234567890123456790", "...": "...", "release": {"reason": {"code": "PLACED_BY_MISTAKE", "...": "..."}, "releasedByMemberId": "1234567890123456791", "releasedAt": "2026-12-29T03:00:00Z"}}
  ]
}
```

- `activeHold` 는 걸려 있는 보류(없으면 `null`), `holds` 는 걸려 있는 것까지 포함한 전체 이력이고 최근 것부터다.
- **`contentErased`** 는 고정 문구로 덮인 메시지가 하나라도 있다는 뜻이다. `true` 여도 보류는 걸리지만 지운 본문은 되살아나지 않는다. 고객이 고정 문구와 똑같이 쓴 메시지도 `true` 가 된다.
- **사유는 고정 코드만** 받는다. 보류는 `CUSTOMER_DISPUTE`(고객 분쟁) · `PAYMENT_DISPUTE`(결제 분쟁) · `LEGAL_REQUEST`(법적 · 기관 요청) · `INCIDENT_INVESTIGATION`(사고 조사), 해제는 `REASON_ENDED`(보류 사유 종료) · `PLACED_BY_MISTAKE`(잘못 등록)다.
  자유 입력을 두면 정리하지 않는 곳에 상담 내용이 옮겨 적힌다. 사유를 바꾸려면 풀고 다시 건다.
- 해제는 보류 아이디로 한다. 화면을 연 뒤 다른 운영자가 새로 건 보류를 풀지 않게 하려는 것이다.
- **저장**: `support_conversation_retention_hold` 한 행이 보류 한 번이다. 풀어도 지우지 않고 누가 · 언제 · 왜 풀었는지 같은 행에 남긴다. 걸린 보류는 대화당 하나다(`active_conversation_id` 유니크).
- **정리와 겹칠 때**: 보류 · 해제는 대화 행을 **기다려서** 잠근 뒤 보류를 읽고 쓴다. 보류 행을 쓰는 경로는 이것 하나다. 정리도 같은 행을 잠근 뒤 보류를 다시 읽으므로 먼저 잠근 쪽이 이긴다.

  | 먼저 잠근 쪽 | 결과 |
  |------|------|
  | 보류 | 정리가 그 대화를 건너뛴다. 본문이 남는다 |
  | 정리(커밋) | 보류가 기다렸다가 저장되고 `contentErased=true` 다 |
  | 정리(롤백) | 보류가 기다렸다가 저장되고 `contentErased=false` 다. 그 뒤로는 지우지 않는다 |

  대기를 포함한 트랜잭션 상한은 5초다(잠금만 기다리면 약 4초). 그 안에 잠그지 못하면 409 `SUPPORT_012` 다. 잠근 뒤에 상한을 넘으면 이 코드로 바뀌지 않고 서버 오류로 나간다. 어느 쪽이든 저장되지 않으니 다시 보낸다.
  `ConversationRetentionRacePostgresTest` 가 이 순서들을 실제 행 잠금으로 확인한다.
- **감사**: `CONVERSATION_RETENTION_HOLD_PLACE` · `CONVERSATION_RETENTION_HOLD_RELEASE`, 대상은 `conversation:<대화 id>` 다. 사유는 로그에 싣지 않고 테이블에만 남긴다. 조회는 감사하지 않는다.
- **막지 못하는 것**: 보류를 모르는 구버전 인스턴스의 정리와 DB 직접 수정이다. 배포 · 롤백 · 복원 순서는 [deploy-guide.md](deploy-guide.md) "상담 메시지 본문 보존 정리 켜기 (#470)" 절이다.
  다음 검토일 · 만료 알림 · 보류 목록 화면은 없다. 오래된 보류는 풀 때까지 남는다.

### 상담원 이관 알림 이벤트 (#471-B)

support 는 이관 요청(AI_ACTIVE → WAITING_AGENT)을 `conversation-handoff-requested` 로 알린다. messaging-core transactional outbox 다(core/messaging-core/README.md).

- **원자성**: `ConversationHandoffProcessor` 가 전이 저장 · 전이 기록 INSERT · outbox INSERT 를 한 트랜잭션에서 한다. 하나라도 실패하거나 호출자가 롤백하면 셋 다 남지 않는다.
  취소 · 수락 · 상태 변경은 알리지 않는다. 이미 대기 · 상담 중이라 무변경 200 인 재요청도 알리지 않는다.
- **토픽 · 키**: `<ns>.support.conversation-handoff-requested`(+ `.dlt`, `docker/kafka/topics.txt`), Kafka 키 · aggregateId 는 대화 아이디, aggregateType `conversation`.
- **페이로드 v1**: `conversationId` · `handoffId`(이번 이관의 `support_conversation_event.id`) · `reason`(CUSTOMER_REQUEST · AI_DECISION · AI_FAILURE) ·
  `requestedBy`(CUSTOMER · GUEST · SYSTEM) · `requestedAt`. 고객 메시지 · 회원 아이디 · 비회원 세션 · 개인정보는 싣지 않는다.
- **멱등 키**: 받는 쪽(#471-B2)은 `(conversationId, handoffId)` 로 한 번만 알린다 — 같은 이벤트의 재발행은 같은 handoffId 다.
  취소 뒤 다시 이관하면 새 회차라 handoffId 가 다르다. 같은 대화의 짧은 반복 이관을 묶을지는 B2 가 정한다.
- **설정**: `MESSAGING_ENABLED`(기본 false) — 꺼져 있어도 outbox 에는 쌓이고 릴레이만 멈춘다. 락 테이블 `support.shedlock`, 지표 `OutboxMetrics`.

### 이관 알림 받기 — operations (#471-B2)

- **컨슈머**: `ConversationHandoffEventListener`, 그룹 `<ns>.operations.conversation-handoff`, `auto.offset.reset=latest`. 게이트 `OPERATIONS_CS_HANDOFF_ALERT_ENABLED`(기본 false)와
  메시징이 모두 켜져야 뜨고, 켜면 기동 때 토픽 · DLT 를 확인한다.
- **흐름**: 받는 사람(활성 대표 관리자 중 `CS_READ` 보유자, auth internal #860) 조회는 트랜잭션 밖 → 한 트랜잭션에서 중복 확인 · 억제 판정 · 회차 기록 · 받는 사람별
  `CS_HANDOFF` 알림(WARNING, 제목 "상담원 연결을 기다리는 문의가 있습니다", 링크 `/admin/support/conversations/{id}`, 고객 정보 없음) → 커밋 뒤 SSE 전달.
- **중복 방지**: `operations.cs_handoff_alert`(기본키 handoff_id). inbox 를 두지 않는다 — 같은 회차의 재전달 · 재발행은 기록만 보고 끝난다.
- **재이관 억제**: `operations.cs_handoff_alert_window`(기본키 conversation_id, 마지막 알림 시각). 같은 대화에서 `suppression-window`(기본 10분) 안에 이미 알렸으면
  새 회차는 `notified=false` 로 기록만 한다. 판정은 조건부 UPDATE 한 문장이라 동시 이벤트는 행 잠금으로 줄을 서고, 처음 보는 대화의 동시 INSERT 는 기본키 충돌로
  한쪽이 실패해 컨슈머 재시도 뒤 억제된다 — 같은 대화 동시 이벤트 2건에도 알림은 한 번이다(PostgreSQL 시험).
- **실패**: 받는 사람 조회 실패 · DB 오류는 재시도 뒤 DLT(`support.conversation-handoff-requested.dlt`, DLT 알림이 구독한다). 형식 오류 · 모르는 버전은 바로 DLT 다.
- **보존**: 두 테이블은 지우지 않는다(회차당 한 행, 대화당 한 행). 커지면 정리 스케줄을 후속으로 둔다.

### 장기 미수락 재알림 — operations (#471 PR-2b)

이관 알림 뒤에도 상담원이 수락하지 않고 오래 기다리는 대화를 운영자에게 다시 알린다. 원천은 support 의 [장기 미수락 관측 internal API](#장기-미수락-관측-internal-api-471)이고
판정 · 알림은 operations 가 한다(`architecture-guide.md` §8-1 운영 관측 예외 — 상담 상태를 바꾸지 않는다).

- **게이트**: `operations.notifications.cs-handoff-alert.reminder.enabled`(env `OPERATIONS_CS_HANDOFF_REMINDER_ENABLED`, 기본 false)와 이관 알림 게이트
  `OPERATIONS_CS_HANDOFF_ALERT_ENABLED` 가 **둘 다** 켜져야 스케줄러 · 전용 1스레드(`cs-handoff-reminder-`)가 뜬다(`CsHandoffReminderScheduler`, Facade 도 같은 조건을 다시 본다).
  한쪽만 켜면 기동은 하되 아무것도 하지 않는다 — 재알림만 켜서 첫 알림 없이 재알림만 나가거나, 이관 알림을 끈 환경에서 재알림이 도는 조합을 막는다.
  메시징(`MESSAGING_ENABLED`)은 보지 않는다 — 꺼져 있으면 첫 이관 알림이 없으므로 대기 대화는 `interval` 뒤 재알림으로 처음 알려진다.
- **한 주기**(`initial-delay` 2분 뒤, `fixed-delay` 5분 간격): ShedLock `operations-cs-handoff-reminder` → 받는 사람(auth, `CS_READ` 보유 활성 대표 관리자 — 이관 알림과 같다)
  → 관측 API 를 `minWaitMinutes = interval 분`, `size = page-size` 로 첫 페이지부터 직전 마지막 item 을 커서로 `hasMore=false` 또는 `max-pages` 까지 읽는다
  → 페이지마다 그 응답의 `observedAt` 으로 대기 경과(`observedAt − waitingSince`)가 `[interval, interval × (max-count + 1))` 이고
  이관 경과(`observedAt − handoffRequestedAt`)가 `give-up-after` 미만이면 후보(`CsHandoffReminderPolicy`)
  → 후보마다 한 트랜잭션에서 `cs_handoff_alert_window` 조건부 UPDATE(창 = `interval`, 처음 보는 대화면 INSERT)가 이기면 받는 사람마다 알림 → 커밋 뒤 SSE 전달.
  원격 호출(auth · support)은 모두 트랜잭션 밖이다(Facade `NOT_SUPPORTED`).
- **알림**: `CS_HANDOFF`(WARNING), 제목 "상담원 연결을 오래 기다리는 문의가 있습니다", 링크 `/admin/support/conversations/{id}`, `sourceType=CS_HANDOFF_REMINDER`
  (`sourceId` = 받는 사람별 알림 아이디). 고객 정보 없음. 종류가 같아 FE 는 이관 알림과 같은 링크 · 토스트를 쓴다 — FE 계약 변경 없음.
- **횟수 · 간격**: 억제 창을 `interval` 로 주므로 한 대화는 `interval` 에 한 번 이하이고, 후보 구간 길이가 `interval × max-count` 라 한 대기 구간에서 보통 `max-count` 번까지다
  (기본 30분 · 3회 → 대기 30 · 60 · 90분 무렵, 120분부터는 알리지 않는다 — 그 뒤는 어드민 상담 큐에서 본다). 주기 간격만큼 늦게 잡히면 횟수가 줄 수 있다.
  다만 후보 판정은 support 의 `observedAt`, 억제 창 claim 은 operations 시각으로 재므로 관측 · 처리 지연 차이만큼 드물게 `max-count + 1` 번째가 나갈 수 있다.
  영업시간 밖은 support 가 빈 목록을 줘 밤사이 재알림이 없다. 대기 시작점은 개장 · 점심 휴식 뒤처럼 영업 구간이 열릴 때마다(그리고 다시 이관하면) 다시 잡혀
  영업 구간마다 다시 셀 수 있으며, 이관 요청 뒤 `give-up-after`(기본 3일)가 지나면 더는 재알림하지 않는다 — support 에 `WAITING_AGENT` 자동 종료가 없으므로
  고객이 떠난 방치 대화는 어드민이 종료한다.
- **이관 알림과의 맞물림**: 재알림도 같은 억제 행의 마지막 알림 시각을 갱신한다. 그래서 이관 알림 직후 `interval` 안에는 재알림이 없고, 재알림 직후 `suppression-window` 안의
  새 이관 이벤트는 기록만 한다. 켤 때 `interval ≥ suppression-window` 를 기동 검증한다(재알림이 꺼져 있으면 보지 않는다 — 기존 억제 창 설정을 깨지 않게).
- **동시성**: 인스턴스 주기가 겹쳐도(lease 만료) 같은 대화는 조건부 UPDATE 가 줄을 세워 한 번만 알린다. 처음 보는 대화의 동시 INSERT 는 한쪽이 기본키 충돌로 실패하고
  Facade 가 그 대화만 건너뛴다(다음 주기에는 간격 안이라 알리지 않는다). 재알림과 새 이관 이벤트가 동시에 와도 둘 중 하나만 알린다(PostgreSQL 시험).
- **실패**: 락 · 받는 사람 · 관측(어느 페이지든) 실패는 아무것도 저장하지 않고 고정 사유 WARN(`cs_handoff_reminder_failed reason=lock|recipient|observation`) 뒤 다음 주기에 처음부터 다시 읽는다.
  락을 얻은 뒤 주기 안의 예상 밖 예외는 `reason=unexpected` 로 따로 남긴다(예외 원문 없음).
  관측 응답 계약 위반(봉투 · 아이디 정규형 · 시각 · 커서 뒤 엄격 오름차순 · `waitingSince` 가 요청 시각 이후 · 관측 시각 이전 · `hasMore` 인데 빈 목록 · `CLOSED` 인데 item 있음)도
  관측 실패다 — 0건으로 바꾸지 않는다. 한 대화의 저장 실패는 그 대화만 건너뛰고(`reason=storage conversations=n`), SSE 실패는 저장을 되돌리지 않는다.
  `max-pages` 에 걸려 `hasMore=true` 로 끝나면 읽은 범위(가장 오래 기다린 쪽)만 판정하고 WARN 한 줄(`cs_handoff_reminder_truncated reason=page_limit`)을 남긴다 —
  상한을 넘긴 오래된 대기가 앞을 채우면 그 뒤 대기가 밀리므로 `page-size` · `max-pages` 를 검토한다. 로그에 대화 아이디 · 원격 본문 · 예외 원문을 남기지 않는다.
- **원격 호출**: `CsHandoffWaitingObservationClient`(Feign 대상 `support-service`, 서비스 토큰 aud `support-service`), 서킷 `support-service`(operations 의 support 호출 전용,
  4xx 는 실패로 세지 않음), 타임아웃은 Feign 기본(연결 2초 · 읽기 3초). 새 오류 코드는 두지 않는다 — 스케줄러 안에서만 쓰여 HTTP 로 나가지 않으므로 원인 없는 고정 예외로 끝낸다.
- **설정**(`CsHandoffAlertProperties.Reminder`, 값이 빠지면 기본값, 범위 밖이면 기동 실패 — 재알림이 꺼져 있어도 범위는 본다):

  | 키 | 기본 | 범위 |
  |----|------|------|
  | `interval` | 30m | 분 단위, 1분~1일(관측 API `minWaitMinutes` 상한 1440), 켜면 `suppression-window` 이상 |
  | `max-count` | 3 | 1~10 |
  | `give-up-after` | 3d | 1시간~30일, `interval × (max-count + 1)` 이상(꺼져 있어도 기동 검증). 이관 요청 뒤 이 시간이 지난 대화는 더 알리지 않는다 |
  | `initial-delay` · `fixed-delay` | 2m · 5m | 1초~1일 |
  | `page-size` · `max-pages` | 100 · 10 | 1~100 · 1~50 |
  | `lock-at-most` | 5m | 1초~30분. 최악 주기(받는 사람 조회 + `max-pages` × 관측 호출 + 대화별 저장)보다 길게 둔다 — 짧으면 lease 가 먼저 풀려 다음 인스턴스 주기와 겹친다(중복 알림은 억제 창이 막는다) |

- **저장 · 선행 조건**: 새 테이블 · DDL 없음 — 이관 알림의 `operations.cs_handoff_alert_window` 를 같이 쓴다(운영 DDL `operations-cs-handoff-alert.sql` 선행).
  새 Kafka 토픽 없음. 켜는 순서는 deploy-guide.md "상담 장기 미수락 재알림 활성화 (#471 PR-2b)".

### 범위 밖 · 후속

- 고객이 이관 사유를 자유롭게 적는 입력과 상담원용 AI 대화 요약은 구현하지 않았다. 어드민 상세의 직전 대화도 목록과 같은 요약 칸만 보여주며 내용을 요약하지 않는다.
  요약의 시각은 이관 요청 시각뿐이라 이관 없이 끝난 대화는 시각이 비어 있다(#1783).
- AI 스트림 취소 · 상담원 부재 감지는 범위 밖이다. 장기 미수락 재알림은 support 관측 원천(아래 "장기 미수락 관측 internal API")과
  operations 재알림(위 "장기 미수락 재알림 — operations")으로 나뉘어 있다. 둘 다 기본 꺼짐이다.
- 재알림 상한(`max-count` · `give-up-after`)을 넘긴 오래된 대기가 `page-size × max-pages` 를 넘게 쌓이면 그 뒤 대기는 판정되지 않는다. 관측 API 가 오래 기다린 순이라
  제외 대상이 그대로 앞을 채우므로 `give-up-after` 로도 대부분 막히지 않는다. 후속으로 support 관측 API 에 최대 대기 상한 파라미터를 더하는 안이 있다.

### 상담 영업시간 (#471)

고객이 상담원 연결을 기다릴 때 지금이 상담 영업시간인지 안내한다. 일정은 **support 설정값**(`store.support.business-hours`, `SupportBusinessHoursProperties`)이 정본이다.
쇼핑몰마다 다른 운영 값이라 코드에 기본 일정 · 시간대를 두지 않는다. 쇼핑몰 공개 정보의 `customerServiceHours`([쇼핑몰 공개 정보](api-design-guide.md#쇼핑몰-공개-정보-566))는
표시용 자유 문구이고 판정에 쓰지 않는다 — 두 값을 맞추는 것은 운영자 몫이다.

- **꺼짐(기본)** — 판정하지 않는다. 항상 운영으로 보고 고객 응답에 안내 키를 싣지 않는다(지금 응답 모양 그대로).
- **켜면 필수** — 매장 시간대(`zone`, IANA)와 요일 구간 하나 이상. 시간대 없음 · 구간 0개 · 형식 오류 · 같은 날 구간 겹침 · 예상 응답 시간 1~1440 밖이면 **기동하지 않는다**.
- **요일 구간** — `weekly.<요일>` 에 `HH:mm-HH:mm` 을 콤마로 잇는다. 비면 그 요일 휴무다. 시작 포함 · 끝 제외이고 맞닿은 구간은 이어진 영업시간으로 본다.
  끝 ≤ 시작이면 자정을 넘는 구간이며 **시작 날짜에 속한다**(금요일 `22:00-02:00` 은 토요일 02:00 까지, `00:00-00:00` 은 하루 24시간).
- **휴무일 우선** — `closed-dates`(`yyyy-MM-dd` 콤마)는 요일 구간보다 우선하며 그 날짜에 **시작하는** 구간을 모두 닫는다. 전날 시작한 자정 넘김 구간은 끝까지 연다.
- **시간대 · 서머타임** — 벽시계 시각을 매장 시간대의 `ZonedDateTime` 으로 바꿔 판정한다. 공백 안의 시각(시작 · 끝 모두)은 공백 길이만큼 뒤로 밀고, 겹침은 이른 오프셋으로 본다.
- **요일을 넘는 겹침** — 같은 날 구간 겹침만 거절한다. 요일을 넘어 겹치거나 맞닿는 구간(월 `22:00-02:00` + 화 `01:00-09:00`)은 허용하고 하나로 이어서 본다(`closesAt` 은 화 09:00).
- **이관은 영업시간과 무관하다** — 영업시간 밖 요청도 지금처럼 `WAITING_AGENT` 로 전이하고, 처리 이력 · 이관 알림 outbox 도 바로 남는다(상태 머신 · 이벤트 · WS 프레임 변경 없음).
- **안내는 계산 필드다** — 고객 대화 상세(`POST /conversations` · `GET /{id}` · `POST /{id}/handoff` · `/handoff/cancel` 의 Detail, WS `snapshot` 프레임의 `conversation`)에
  `WAITING_AGENT` 일 때만 `handoffNotice` 를 조회 시점 현재 시각(업무 `Clock`)으로 계산해 싣는다. 저장하지 않으므로 같은 대화도 시각에 따라 바뀐다.
  영업시간 안이면 `RECEIVED_WITHIN_HOURS` + `closesAt`(지금 이어지는 영업시간의 끝), 밖이면 `RECEIVED_OUTSIDE_HOURS` + `nextOpenAt`(다음 영업 시작)이다.
  앞으로 31일 안에 열리지(끝나지) 않으면 그 시각 키를 뺀다. `expectedResponseMinutes` 는 영업시간 안이고 설정했을 때만 싣는다 — 밖에서 "곧 답한다"는 값과 다음 영업 시작이 같이 나가면 고객이 헷갈린다. 계산이 실패하면 안내만 뺀다(시각 범위 · 변환 한계는 WARN, 그 밖은 버그라 스택과 함께 ERROR) — 계산이 이관 트랜잭션 안에서 불리므로 예외를 올리면 이관이 롤백되기 때문이다.
- **FE** — 고객 위젯(#223)은 `conversation.status.changed` 프레임을 신호로 상세를 다시 읽어 안내를 갱신한다. 프레임 자체에는 안내가 없다.
  켜는 순서는 deploy-guide.md "상담 영업시간 (#471)".

### 장기 미수락 관측 internal API (#471)

operations 의 상담 재알림(PR-2b)이 주기 조회하는 읽기 전용 원천이다(`architecture-guide.md` §8-1 운영 관측 예외). support 는 대기 사실만 내고, 몇 번 · 누구에게 다시 알릴지는 operations 가 정한다.

- **경로 · 권한**: `GET /internal/v1/support/handoff-observations?minWaitMinutes=&size=&afterHandoffRequestedAt=&afterConversationId=`,
  `SERVICE_operations-service` 만(`@Hidden`, `Cache-Control: no-store`). 다른 서비스 토큰 403 `SECURITY_005`, 무토큰 · 사용자 토큰 401 `SECURITY_007`.
  파라미터 검증(400)이 권한 판정보다 먼저다(metrics 와 같은 순서) — 인자 바인딩 · 메서드 검증 단계라 허용되지 않은 서비스 토큰도 잘못된 파라미터면 400 이다.
- **파라미터**: `minWaitMinutes` 필수 1~1440, `size` 기본 50 · 1~100. 범위 · 누락 · 형식 오류는 필드별 400 `SUPPORT_130`(minWaitMinutes) · `SUPPORT_131`(size).
- **다음 페이지(keyset 커서)**: `afterHandoffRequestedAt`(ISO-8601 시각, 오프셋 포함) · `afterConversationId`(양의 long 문자열)를 둘 다 주거나 둘 다 뺀다.
  첫 페이지는 커서 없이 부르고, `hasMore=true` 면 직전 응답 마지막 item 의 `handoffRequestedAt` · `conversationId` 를 그대로 넘긴다. 한쪽만 · 형식 오류는 400 `SUPPORT_132`
  (field `cursor`). 받은 시각은 마이크로초로 버려 저장 정밀도에 맞추고(응답 값을 그대로 넘기면 경계가 정확하다), `(handoffRequestedAt, id)` 가 커서보다 뒤인 행부터 읽는다.
  페이지마다 그 요청의 `observedAt` 으로 경계 · 영업시간을 다시 판정하므로 영업시간 판정(`CLOSED` → 빈 목록, 영업 시작이 경계보다 늦음 → 빈 목록)은 커서와 무관하다.
  커서가 없으면 오래 방치된 대기가 매번 앞 `size` 개를 채워 그 뒤 대기가 보이지 않으므로, 호출자는 한 주기 안에서 `hasMore=false` 까지 이어 읽는다.
- **대상**: `status = WAITING_AGENT` 인 대화. 대기 시작점 `waitingSince` = max(`handoffRequestedAt`, 지금 이어지는 영업 구간의 시작) — 영업시간 밖에 접수돼 개장을 기다린 시간은
  대기로 세지 않는다. 영업 구간 시작은 맞닿거나 겹친 구간 · 전날 시작한 자정 넘김 구간을 이어서 거슬러 올라간 시각이며(`BusinessHours.openedAt`) 31일 안에서만 찾는다 —
  요청이 31일 안이면 영업 구간 시작과 견준 값이고, 구간이 31일 넘게 이어져 시작을 못 찾으면 그보다 오래된 대기는 요청 시각부터 센다.
  점심시간처럼 영업 구간이 끊기면 대기 기준이 새 구간 시작으로 다시 잡힌다(12:00 에 닫고 13:00 에 열면 11:00 요청도 13:00 부터 센다).
- **영업시간 판정 `businessHours`**: `OPEN` · `CLOSED` · `NOT_CONFIGURED`({code, name, description}). 설정이 꺼짐(`NOT_CONFIGURED`)이면 `waitingSince = handoffRequestedAt`.
  영업시간 밖(`CLOSED`)이면 DB 를 읽지 않고 `items` 는 빈 목록이다 — 밤사이 재알림을 하지 않는다.
- **선별 · 정렬**: `observedAt`(업무 `Clock` 한 번, 마이크로초 미만 버림) 기준 `waitingSince` 경과가 `minWaitMinutes` 이상(경계 포함)인 것만, 오래 기다린 순 `size` 개와
  `hasMore`(커서 뒤에 더 있는가).
  같은 영업 시작에 묶인 행은 요청 시각 · 아이디 순이다.
- **쿼리**: `handoff_requested_at <= observedAt - minWait` 한 조건으로 `idx_support_conversation_status_handoff_requested_at_id`(status, handoff_requested_at, id)를 정렬 없이
  앞에서부터(커서가 있으면 커서 지점부터 범위로) `size + 1` 행 읽는다(아이디 · 요청 시각만). 영업 시작이 그 경계보다 늦으면 어떤 행도 조건을 만족하지 못하므로
  DB 를 읽지 않고, 경계 이하면 읽은 행이 모두 조건을 만족한다 — `waitingSince` 가 요청 시각에 대해 단조 증가라 넉넉히 읽어 다시 거를 필요가 없다.
  커서 조건은 `handoff_requested_at > :at or (handoff_requested_at = :at and id > :id)` 이고, 같은 하한 `handoff_requested_at >= :at` 을 따로 적어 인덱스 범위 시작으로 쓴다.
  커서 유무로 쿼리를 나눈다(`:at is null or ...` 한 문장은 일반 계획에서 범위 하한을 잃는다). Facade 읽기 트랜잭션 한 번이다.
- **응답**: `{observedAt, businessHours, items:[{conversationId(문자열), handoffRequestedAt, waitingSince}], hasMore}`. 회원 · 비회원 · 메시지 · 이관 사유는 싣지 않는다.
- **조회 장애**: 이 API 의 처리기는 파라미터 오류만 받는다. DB 장애 등은 전역 처리기의 5xx(`COMMON_000`)이고 성공 봉투(빈 목록)로 바꾸지 않는다 — 호출자는 다음 주기에 다시 조회한다.

```json
{"observedAt":"2026-12-16T09:45:00Z","businessHours":{"code":"OPEN","name":"상담 영업시간 안","description":"..."},
 "items":[{"conversationId":"7340032019324928","handoffRequestedAt":"2026-12-16T07:00:00Z","waitingSince":"2026-12-16T09:00:00Z"}],"hasMore":false}
```

## 상담 품질·AI 비용 지표 (#472)

### 집계 기간과 기준 시각

- 조회 기간은 `[from, to)`다. 일별 집계는 `operations.ai.budget.zone`(현재 `Asia/Seoul`)의 자정부터 다음 자정 직전까지를 UTC `Instant` 범위로 변환한다. 같은 시간대를 월 비용의 달력 경계에도 사용한다.
- 집계 시점 `asOf`를 한 번 고정한다. 상담 접수·종료·이관·메시지와 호출 예약·정산은 `asOf` 직전까지 관측한 사실만 사용한다. 일별 집계는 [#212 정기 작업 플래너](architecture-guide.md#10-백그라운드-작업-실행-operations-service-212)에서 실행하고, 같은 기준일 재집계는 교체한다. 열린 상담의 이관, 재문의 관측 완료, 지연 정산은 원래 귀속 날짜에 반영한다.
- 상담 1건은 고객 메시지가 저장된 대화 1개다. 최초 `CUSTOMER` 메시지의 저장 시각을 접수 시각으로 삼고, 고객 메시지가 한 건도 없는 대화는 접수·종료 집계에서 모두 제외한다. 종료 시각과 상태는 `RESOLVED` 또는 `CLOSED`로 처음 진입한 `STATUS_CHANGED`의 `occurred_at`과 `to_status`다. 이후 `RESOLVED → CLOSED`가 생겨도 종료를 다시 세지 않는다.
- 전체 기간의 비율은 해당 기간의 분자 합계를 분모 합계로 나눈다. 분모가 0이면 비율은 미산출로 표시한다.

### 상담 품질 지표

| 지표 | 분자 | 분모 | 기간 귀속 |
| --- | --- | --- | --- |
| AI 자동 해결률 | 분모 중 아래 AI 단독 해결 조건을 충족한 대화 수 | 관측이 끝난 종료 대화 수. 상담원 처리와 미확인 종료를 포함한다 | 첫 종료 시각의 서울 날짜. 관측 창 N은 재문의율과 같은 설정값이며 [어드민 일별 지표](#어드민-일별-지표-조회)의 `automaticResolution`으로 노출한다(기본 꺼짐) |
| 상담원 이관률 | `asOf` 전에 `HANDOFF_REQUESTED`가 한 번 이상 기록된 접수 대화 수 | 기간 내 접수 대화 수 | 첫 고객 메시지 저장 시각 |
| 재문의율 | 분모 중 종료 후 관측 창 안에 같은 고객이 접수한 새 대화가 한 건 이상 있는 원 대화 수 | 관측이 끝난 종료 대화 중 같은 고객을 관측 창 전체에서 식별할 수 있는 대화 수 | 원 대화의 첫 종료 시각의 서울 날짜. 관측 창 N은 설정값(기본 7일)이며 [어드민 일별 지표](#어드민-일별-지표-조회)의 `recontact`로 노출한다(기본 꺼짐) |
| AI 응답 실패율 | `UNUSABLE` · `FAILED` · `TIMEOUT`으로 정산된 CS 호출 수 | `COMPLETED` 및 분자의 세 상태로 정산된 CS 호출 수 | 원장 `called_at`의 서울 날짜. [어드민 일별 지표](#어드민-일별-지표-조회)의 `aiResponse`로 노출한다 |

- 문의 건수와 이관 건수는 각각 이관률의 분모와 분자다. 접수된 대화에 이관 요청 기록이 있으면 접수일에 대화당 한 번 센다. 접수 전이나 조회 기간 뒤에 요청했더라도 `asOf` 전에 기록됐으면 포함한다. 대기 취소·재요청·재배정·알림 억제는 건수를 바꾸지 않는다. 사유는 구분하지 않으므로 AI 장애로 인한 `AI_FAILURE` 이관(#471)도 이관 건수에 들어간다 — AI 장애가 길면 이관률이 오른다. 사유별 분리는 후속이다. 상담원의 실제 수락은 `WAITING_AGENT → HUMAN_ACTIVE`인 `ASSIGNED`로 별도 식별할 수 있다.
- 재문의 관측 창은 첫 종료 시각 초과, 그 시각에 `N × 24시간`을 더한 시각 미만이다. 이 창에 첫 고객 메시지가 저장된 다른 `conversationId`만 센다. 창 끝이 `asOf` 이하인 종료 건만 자동 해결률·재문의율 분모에 넣고, 그전까지는 관측 중으로 표시한다. 새 대화가 여러 건이어도 원 대화당 한 번만 센다. 조회 기간이 끝난 뒤의 재문의도 관측 창에 있으면 반영한다.
- 고객 식별은 support 내부의 회원 `member_id` 또는 비회원 `guest_session_id`를 같은 소유자 유형 안에서 비교한다. 동일 비회원 세션 내 재문의만 관측할 수 있다. 세션의 만료 또는 폐기가 창 끝보다 이르면 재문의율 분모에서 제외하고 재문의 없음으로 판정하지 않는다. 창 끝과 같은 시각의 만료·폐기는 창 전체를 관측한 것으로 본다. 다른 비회원 세션이나 회원 전환을 연락처·본문으로 연결하지 않으며, 집계에 고객 식별자를 내보내지 않는다.
- AI 단독 해결은 첫 종료가 고객 또는 비회원의 해결 확인(`AI_ACTIVE → RESOLVED`)이고, 대화의 마지막 메시지가 고객에게 공개된 `AI` 답변이며, `asOf` 전에 저장된 `AGENT` 메시지가 0건인 대화다. 응답 성공·모델 호출 성공·고객 무응답만으로는 해결을 확인할 수 없다.
- 고객 무응답·중도 이탈로 끝났거나 고객의 해결 확인 없이 종료된 AI 상담은 **미확인 종료**로 따로 센다. 열린 채 무응답인 대화는 종료 이벤트가 있을 때 집계한다. 미확인 종료는 관측이 끝나면 자동 해결률 분모에 남고 분자에서는 빠진다. 80~90%는 장기 목표다.
- 실패율은 모델 호출 단위다. `NOT_SENT`는 전송 전 종료, `PENDING`은 정산 대기, `ABANDONED`는 응답 결과를 확인하지 못한 예약 회수로 따로 센다. 세 상태는 실패율 분자·분모에서 제외한다. 예산 거절, 예약 실패, 모델 호출 없이 돌려준 고정 안내는 원장 결과 분류로 셀 수 없으므로 호출 실패율에 넣지 않는다.

**support 원천.** `support_conversation.id`와 소유자 키, `support_message.conversation_id`·`author_type`·`seq`·`created_at`, `support_conversation_event.conversation_id`·`kind`·`from_status`·`to_status`·`actor_type`·`occurred_at`를 읽는다. 비회원 관측에는 `support_guest_session.id`·`expires_at`·`revoked_at`를 사용한다. 상태 전이 기록은 상태 저장과 같은 트랜잭션에 추가된다. #470의 실시간 알림은 커밋 뒤 전달되고 #471의 Kafka 알림은 이관 요청만 전달하므로, 전달 건수로 상담 생명주기를 복원하지 않는다. 상담 사실은 support 경계에서 읽고, operations는 상담 DB를 직접 조회하지 않는다.

- 탈퇴로 끝난 상담(#1932)도 종료다. 다른 종료와 같이 고객 메시지가 있는 상담만 센다. 일별 `closedCount` 에 들어가고(해결만 세는 `unconfirmedAiClosureCandidateCount` 에는 안 든다), 관측이 끝나면 자동 해결률 분모에만 들어간다(고객 확인이 없어 분자는 아니다). 재문의율 분모에도 들어간다 — 탈퇴한 회원은 다시 문의하지 않으므로 탈퇴가 몰린 날은 재문의율이 낮아 보일 수 있다.

#### 재문의 기간과 자동 해결률 결정 (#472)

**재문의 관측 창 N — 설정값, 기본 7일.** `support.metrics.recontact.observation-days`(환경 변수 `SUPPORT_METRICS_RECONTACT_OBSERVATION_DAYS`, 기본 7, 1~30)로 둔다.
`@Validated` 설정이라 범위를 벗어나면 support-service가 기동하지 않는다. 7일을 고른 근거는 둘이다.

- 업계의 첫 응대 해결(FCR)·재문의 관측에서 가장 흔한 창이 7일이다. 30일은 다른 문의가 섞이고, 1~3일은 주말을 넘긴 재문의를 놓친다.
- 모집단이 N에 따라 흔들리지 않는 가장 짧은 창이다. 비회원 세션은 발급 시각에서 정확히 7일(P7D, `GuestSessionProcessor.LIFETIME`) 뒤 만료하고
  사용으로 연장하지 않는다([비회원 세션 기반](support-guest-session-guide.md)). 대화의 종료는 발급 뒤이므로 비회원 종료의 창 끝(종료 + N일)은
  **N ≥ 7이면 언제나 세션 만료보다 늦고, 비회원 종료는 모두 분모에서 빠진다**(회원 전용 재문의율). N < 7이면 발급 뒤 `7 − N`일 안에 끝난
  비회원만 분모에 섞여 회원·비회원 구성이 N에 따라 달라진다. 7일은 그 구성이 흔들리지 않는 단일 모집단(회원)을 주며, 7일보다 긴 창은
  비회원 관측에 아무것도 더하지 않는다(모집단은 같은 회원이다).

비회원을 "재문의 없음"으로 세지 않고 분모에서 뺀 수는 날짜 행의 `recontact.excludedGuestTerminalCount`로 드러낸다 — 기본값에서는 그 날 비회원 종료 전체다.
비회원을 포함하려면 세션 수명 또는 회원 전환 연결을 먼저 바꿔야 하며 별도 결정이다.

**노출 스위치 — 기본 꺼짐.** `support.metrics.recontact.enabled`(환경 변수 `SUPPORT_METRICS_RECONTACT_ENABLED`, 기본 `false`). 켜면 어드민 일별 지표의
`recontactRate`가 값을 가지는데, 현재 어드민 FE 파서는 이 칸이 `null`이 아니면 응답 전체를 거절하므로 FE 반영 뒤에 켠다. 꺼져 있으면 저장소를 읽지 않는다.

**AI 자동 해결률 — 고객이 해결을 확인한 대화만 센다(#1783).** 분자의 근거는 [고객 해결 확인 API](#고객-해결-확인-api-1783)가 남긴 전이 기록 하나다.
분모는 그 날짜에 처음 종료했고 관측 창 N이 끝난 대화 전체이며 상담원 처리와 미확인 종료를 포함한다. N은 재문의율과 같은 `support.metrics.recontact.observation-days`를 쓴다.
고객 확인 자체는 창이 끝나기를 기다릴 필요가 없지만, 재문의율과 귀속일 · 관측 창을 맞춘다. 단, 모집단은 다르다 — 자동 해결률은 비회원 종료를 포함하고 재문의율은 기본 N에서 뺀다. 재문의는 분자에서 빼지 않고 재문의율로 따로 본다.
해결 버튼을 누르지 않고 떠난 고객은 종료 기록이 없으면 분모에도 들어가지 않는다. 종료 기록이 있으면 분모에 남고 분자에서 빠진다. 정상 종료를 고객 확인 없이 해결로 추정하지 않으며,
AI 미확인 종료 후보 건수를 대용값으로 쓰지 않는다.

읽을 때의 한계:

- 버튼을 누르지 않은 해결은 세지 않으므로 하한에 가깝다.
- 대화 건수 기준이다. 해결 확인이 열린 대화를 끝내므로 한 고객이 `열기 → 질문 → 해결 확인`을 되풀이하면 분자 · 분모와 접수 · 종료 건수가 함께 는다.
  막는 것은 게이트웨이 `support-write` 한도뿐이고 고객별 상한은 없다. 값을 의사 결정에 쓰기 전에 고객별 상한이나 고유 고객 수 병기를 정한다.
- 배송 상태를 확인하지 못했다는 회원 배송 답변도 공개 AI 답변이므로 고객이 해결로 확인하면 분자에 든다.

**근거 시작일 — 기본 꺼짐.** `support.metrics.automatic-resolution.evidence-from`(환경 변수 `SUPPORT_METRICS_AUTOMATIC_RESOLUTION_EVIDENCE_FROM`, `yyyy-MM-dd`, 기본 빈 값)은
고객이 해결 확인을 쓸 수 있게 된 첫 서울 날짜다. 비어 있으면 관측하지 않고 저장소도 읽지 않는다. 그 전 날짜는 확인할 방법이 없던 날이므로 0이 아니라 미산출로 둔다.
고객 화면에 해결 확인이 배포되고 어드민 FE 파서가 새 칸을 받은 뒤에, 하루 전체가 배포 뒤인 첫 날짜로 설정한다.
종료 사실 자체가 기록되지 않은 이탈을 언제 종료로 처리할지는 여전히 미확정이다.

### support 집계 읽기 계약

`ConversationMetricsProcessor.read(from, to, asOf)`는 접수 건수, 그중 이관 요청이 있었던 건수, 최초 종료 상태별 건수(`RESOLVED` · `CLOSED`)와 AI 미확인 종료 후보 건수를 반환한다. 최초 고객 메시지는 관측된 `CUSTOMER` 메시지의 대화 내 순번으로 정하고 집계일은 그 행의 저장 시각으로 정한다. 종료 집계는 접수 집계와 별개이며, 첫 종료 전이는 `occurred_at` · 이벤트 아이디 순으로 판정한다.

AI 미확인 종료 후보는 최초 종료 상태가 `RESOLVED`이고 고객·비회원이 해결을 확인하지 않은 대화 중 종료 시각까지 AI 답변이 저장됐고 `asOf` 전에 저장된 상담원 메시지가 없는 건이다. 종료 요청이 전이 전에 시각을 얻으므로 상담원 메시지를 전이 시각만으로 배제하지 않는다. 이 집계에는 고객 무응답이나 이탈로 종료됐는지 판정할 근거가 없다. 미확인 종료 전체 건수에는 별도 관측 근거가 필요하고, 자동 해결률과 재문의율은 각각의 관측 조회로 읽는다.

두 집계는 독립 읽기 트랜잭션의 같은 DB 스냅숏에서 실행하며 대화·고객 식별자와 메시지 본문을 반환하지 않는다. 호출자는 조회 기간과 관측 기준 시각을 제공한다. 기준 시각은 현재 읽을 수 있는 메시지의 저장 시각과 전이의 발생 시각에 적용한다.

서비스 간 조회는 `GET /internal/v1/support/metrics?from=&to=&asOf=`이며 `SERVICE_operations-service`만 허용한다. 세 파라미터는 필수 ISO-8601 시각이며 UTC 기준 `0001-01-01T00:00:00Z`부터 `9999-12-31T23:59:59.999999Z`까지 받는다. `from < to`이고 기간은 최대 31 × 24시간이다. `asOf`는 독립 컷오프이며 조회 기간의 끝보다 앞서거나 뒤따를 수 있다. 나노초 입력은 원래 경계를 응답에 유지하고 저장된 마이크로초 시각을 그 경계와 비교한다.

성공은 `Cache-Control: no-store`와 공통 응답 봉투를 사용한다. 본문은 UTC `from` · `to` · `asOf`, `receivedCount` · `handoffRequestedCount`, `terminalCount` · `resolvedCount` · `closedCount`, `unconfirmedAiClosureCandidateCount`를 제공한다. `handoffRate`는 이관 수를 접수 수로 나눈 0~1 사이의 비율이며 소수 넷째 자리로 반올림한다. 접수 수가 0이면 `handoffRate`는 `null`이다. `automaticResolutionRate` · `recontactRate` · `unconfirmedClosureCount`는 이 조회에서 산출하지 않으므로 명시적으로 `null`이다. 자동 해결률과 재문의율은 [어드민 일별 지표](#어드민-일별-지표-조회)에서만 노출한다.

시각 범위 또는 기간 위반은 400 `SUPPORT_123`, 형식 오류와 누락은 각각 400 `SUPPORT_198` · `SUPPORT_199`다. 지원 서비스용 토큰이 없거나 유효하지 않으면 401 `SECURITY_007`, 시각 형식이 유효한 요청을 보낸 허용 목록 밖 서비스면 403 `SECURITY_005`다. 저장소 조회·트랜잭션 실패는 503 `SUPPORT_504`다.

### support 첫 상담원 답변 관측 읽기

`ConversationAgentFirstResponseFacade.read(from, to, asOf)`는 접수 코호트의 내부 Java 조회다. 기존 접수 집계와 같이 `asOf` 전 관측된 `CUSTOMER` 중 가장 작은 대화 내 순번을 사용하고, 그 메시지의 저장 시각으로 `[from, to)`에 귀속한다. UTC 입력 범위와 최대 31 × 24시간, 저장 마이크로초의 반열린 경계는 위 조회와 같다. 배치 전체를 하나의 독립 읽기 스냅숏에서 읽는다. 같은 컷오프로 새로 조회하면 나중에 커밋됐더라도 저장 시각이 컷오프 전인 행을 관측할 수 있다.

답변은 같은 대화에서 고객 메시지보다 순번이 크고 `asOf` 전에 저장된 첫 `AGENT` 메시지다. 답변은 접수 기간이 끝난 뒤에도 관측할 수 있다. AI 메시지·이관 요청·수락·종료·전달 이벤트는 답변을 고르는 근거에서 제외한다. 같은 요청 키로 재생하면 기존 메시지 행이 유지되므로 관측을 추가하지 않는다.

`measuredCount`는 접수와 답변의 저장 시각 순서가 일치해 경과를 잴 수 있는 대화 수다. 두 시각이 같으면 측정된 0이며, 답변 시각이 접수보다 이르면 `inconsistentTimestampCount`로 분리한다. 답변이 관측되지 않은 `unansweredCount`는 컷오프 기준의 상태다. `totalResponseMicros`는 측정 가능한 실제 경과의 합계이며, 관측 결과에는 메시지·고객 식별자나 본문을 반환하지 않는다. `observedReplyCount`는 `measuredCount + inconsistentTimestampCount`다. `receivedCount`는 여기에 `unansweredCount`를 더한 값이다. 메시지의 저장 시각은 고객의 답변 수신 확인이나 커밋 시각과 구분한다. 영업시간 보정과 평균의 공개 계약은 후속이다.

`ConversationAgentFirstResponseFacade.readDaily(metricDate, asOf)`는 운영자 집계에 사용할 support 내부 Java 조회다. 기존 일별 집계와 같은 서울 자정의 반열린 접수 구간과 마이크로초로 올림한 컷오프에서 접수·이관·종료 건수와 첫 상담원 응답을 하나의 읽기 스냅숏으로 계산한다. 날짜·정규화한 컷오프와 집계값만 반환한다. 일별 저장 행·비용 원장과 공개 HTTP 응답은 이 조회의 범위 밖이다.

내부 평균은 `totalResponseMicros / measuredCount`를 합계와 표본 수로 그대로 제공한다. 표본이 없으면 평균은 미산출이다. 측정값이 모두 0이면 평균은 0이며, 역전 시각과 관측되지 않은 답변은 각각 건수를 유지하고 평균의 분모에서는 제외한다. 기간 평균에는 같은 읽기 스냅숏에서 집계한 전체 경과 합계와 전체 표본 수를 사용한다. 영업시간 보정, 표시 단위·반올림과 운영 실행은 후속 범위다.

### support 해결 증거 읽기

`ConversationResolutionEvidenceFacade.read(from, to, asOf)`는 기존 최초 종료 코호트의 저장 근거를 조회하는 support 내부 Java 계약이다. 시간 입력은 위 UTC 범위와 최대 31 × 24시간을 따르며, 하나의 독립 읽기 트랜잭션에서 최초 종료 전이와 관측된 상담원 메시지를 센다.

`operatorResolvedCount`는 최초 종료가 운영자(`ADMIN`)의 `HUMAN_ACTIVE → RESOLVED` 전이인 건수다. `terminalWithAgentMessageCount`는 최초 종료 코호트에서 `asOf` 전에 저장된 `AGENT` 메시지가 한 건 이상 있는 대화 수다. 종료 전이 시각 뒤에 저장됐어도 관측 컷오프 전이면 포함한다. 두 건수는 겹칠 수 있고, 운영자가 기록한 해결은 고객의 확인과 구분한다.

`operatorClosedFromHumanActiveCount`와 `operatorClosedFromWaitingAgentCount`는 각각 상담 중 또는 상담원 대기 중에 운영자(`ADMIN`)가 `CLOSED`로 전이한 최초 종료 건수다. 두 건수와 `operatorResolvedCount`는 서로 겹치지 않는다. `terminalWithoutRecognizedOperatorTransitionCount`는 이 세 전이로 분류되지 않은 최초 종료 건수다. `RESOLVED → CLOSED`는 최초 종료 이후의 전이이므로 어느 직접 종료 건수에도 포함되지 않는다.

`customerConfirmedCount`는 최초 종료가 고객(`CUSTOMER`) 또는 비회원(`GUEST`)의 `AI_ACTIVE → RESOLVED` 전이, 즉 [고객 해결 확인](#고객-해결-확인-api-1783)인 건수다. 운영자 전이가 아니므로 `terminalWithoutRecognizedOperatorTransitionCount`에는 그대로 포함된다.

`terminalWithoutRecordedResolutionCount`는 위 운영자 해결 전이와 고객 해결 확인이 모두 없는 최초 종료 건수다. 상담원 답변이 있어도 `CLOSED`에는 해결 확인을 귀속하지 않는다. 종료 이벤트가 없는 무응답은 이 건수에 들어가지 않는다. 고객이 확인하지 않은 정상 종료의 사유와 실제 이탈을 기록하는 원천은 없다. 기존 AI 미확인 종료 후보와 별도로 읽으며 공개 지표와 일별 스냅숏에는 이 건수를 연결하지 않는다.

탈퇴 종료([#1932](#회원-탈퇴-종료-1932))는 행위자가 `SYSTEM` 이라, 고객 메시지가 있는 상담이면 `terminalCount` · `terminalWithoutRecognizedOperatorTransitionCount` · `terminalWithoutRecordedResolutionCount` 에 들어가고, 운영자 종료 두 건수 · `operatorResolvedCount` · `customerConfirmedCount` 에는 들어가지 않는다. 상담원 메시지가 있으면 `terminalWithAgentMessageCount` 에도 든다.

### support 재문의 관측 읽기

`ConversationRecontactObservationProcessor.read(from, to, asOf, observationDays, guestObservationUntil)`는 support 내부 Java 조회 계약이다.
[어드민 일별 지표](#어드민-일별-지표-조회) Facade가 관측이 끝난 날마다 부르며, 호출자가 `N`에 해당하는 양의 `observationDays`를 제공한다.
같은 판정 로직을 [일별 품질 관측 대조](#support-일별-품질-관측-대조) 회귀 테스트는 하나의 읽기 스냅숏 안에서 `observeInSnapshot`(`MANDATORY`)으로 쓴다.
비회원 세션의 만료·폐기 시각은 guestsession 컨텍스트 소유라 호출자가 `GuestSessionProcessor::observationUntil`(읽기 전용 `MANDATORY`)을 함수로 넘기고,
Processor는 그 호출 안에서 배치마다 함수를 같은 트랜잭션으로 부르고 저장하지 않는다. 시간 입력은 위 UTC 시각 범위와 최대 31 × 24시간의 조회 기간을 따르며,
벗어나면 400 `SUPPORT_123`이다. 첫 종료가 `[from, to)`에 있고 `asOf` 전에 고객 메시지가 관측되었으며 관측 창 끝이 `asOf` 이하인 대화를 검사한다.

분모 `eligibleTerminalCount`는 창 전체에서 소유자를 식별할 수 있었던 종료 대화 수다. 세션의 만료·폐기가 창 끝보다 이르거나 세션 기록이 없는 비회원 종료는
분모에서 제외하고 `excludedGuestTerminalCount`로 따로 센다(분자·분모 밖의 표본 범위 표시). 분자 `recontactedCount`는 분모 중 같은 유형의 동일 소유자가 관측 창 안에서 접수한 다른 대화가 하나 이상 있는 원 대화 수다. 다른 대화의 접수는 `asOf` 전에 저장된 고객 메시지 중 가장 작은 순번의 저장 시각으로 판정한다. 기간과 관측 창의 경계는 마이크로초로 저장된 시각을 기준으로 판정한다.

대화와 비회원 세션은 하나의 독립 읽기 트랜잭션에서 읽는다. 호출 결과는 세 집계 건수(`ConversationRecontactCounts`)로 구성되며 조건을 만족하는 원 대화가 없으면 셋 다 0이다.

내부에서 `ConversationRecontactCounts.recontactRate()`로 기간 집계의 재문의율을 구한다. 분모가 0이면 결과가 비어 있고, 양수이면 재문의가 관측된 원 대화 수와 관측 적격 종료 대화 수를 정확한 정수 비율로 돌려준다. 양수 분모의 분자가 0인 경우는 계산된 0이다. 공개 표현은 이관률과 같이 0~1 비율을 소수 넷째 자리로 반올림(HALF_UP)한 값(`ConversationRecontactRate.toDecimal()`)이고,
운영 관측 일수는 [설정값](#재문의-기간과-자동-해결률-결정-472)(기본 7)이다.

### support 일별 품질 관측 대조

PostgreSQL 회귀 테스트는 `ConversationDailyQualityObservationTestSupport.read(metricDate, asOf, observationDays)`로 상담 건수, 첫 상담원·AI 응답, 재문의 관측을 하나의 읽기 스냅숏에서 대조한다. 같은 서울 날짜 구간에서 접수 건수와 첫 응답은 첫 고객 메시지에, 종료 건수와 재문의율은 첫 `RESOLVED` 또는 `CLOSED` 전이에 각각 귀속한다. 재문의율은 주어진 양의 관측 일수 동안 소유자를 확인할 수 있는 최초 종료만 분모에 넣고, 첫 응답 평균은 경과를 측정할 수 있는 접수만 표본으로 쓴다. 분모나 표본이 없을 때 해당 값은 미산출이다.

대조 결과의 `asOf`는 테스트가 넘긴 원래 시각이다. 저장된 시각의 배타 비교에 쓰는 마이크로초 경계는 올림하고, 재문의 관측 창이 끝났는지는 원래 시각까지의 경과로 판정한다. 결과는 집계값과 관측 입력만 포함한다.

#### 첫 AI 답변의 저장 근거

`DailyObservation.aiFirstResponse()`는 접수 대화별로 컷오프 전에 저장된 가장 작은 순번의 고객 공개 AI 답변을 관측한다. `COMPLETED` AI 메시지 중 (1) 게시 근거 문서와 리비전이 함께 저장되어 고객 POST에서 반환되는 FAQ 답변, (2) `shipmentAnswer`가 기록되어 회원 메시지 이력에 나타나는 배송 자동 답변, (3) 공개 출처(`catalogSourceId`)가 기록된 공개 상품 답변이 대상이다. FAQ 답변의 과거 저장 근거는 문서가 이후 개정되거나 철회되어도 유지된다. 배송 조회 의존성 장애로 이관만 한 경우에는 답변이 없다.

답변은 같은 대화에서 관측된 앞선 고객 메시지를 출처로 가져야 한다. 뒤이은 고객 메시지에 답했더라도 최초 적격 AI 답변이면 경과의 시작은 접수 메시지다. 서울 자정을 넘겨 저장된 답변도 접수일에 귀속하며, 컷오프와 같은 저장 시각은 제외한다. 순번상 첫 답변의 저장 시각이 접수보다 이르면 시각 불일치로 집계한다. 동일 저장 시각은 측정 표본 1건과 경과 0이며, 미관측만 있는 날의 평균은 비어 있다.

이 관측은 답변이 고객에게 노출되는 경로에서 커밋되었다는 증거를 읽는다. 고객 수신 확인 시각은 별도 계약이 필요하다. 내부 AI 작성자·출처만 있는 행, 저장하지 않은 안전 안내, 저장하지 않은 도구 제안과 원장 성공은 관측을 만들지 않는다. 새 자동 응답 경로를 집계하려면 원본 고객 메시지와 고객 공개 답변의 커밋을 같은 스냅숏에서 검증할 수 있는 저장 표식이 필요하다.

### support 일별 스냅숏 저장

`ConversationDailyMetricsUseCase.rebuild(metricDate, asOf)`는 서울 달력의 기준일을 받아 위 접수·종료 집계를 수행한다. 날짜의 양쪽 자정을 UTC로 바꿔 `[from, to)`로 읽는다. 저장 키의 달력은 현재 예산 시간대인 `Asia/Seoul`에 고정한다. 예산 시간대 변경 시 기존 키의 이행을 함께 결정한다. 저장 시각의 정밀도에 맞춰 관측 기준 시각은 마이크로초 단위로 올림하고 그 값을 스냅숏에 기록한다. 빈 날도 관측된 건수 0으로 저장한다.

`support.support_cs_daily_metrics`는 기준일을 기본 키로 사용한다. 접수·이관 요청·최초 종료 상태별·AI 미확인 종료 후보 건수와 그 컷오프로 관측한 AI 비용 그룹을 저장한다. 비용 원장은 상담 DB 트랜잭션 밖에서 한 번 조회한다. 확인 시각인 `capturedAt`과 그룹은 상담 건수와 한 행에서 원자적으로 기록한다. `asOf`는 원장 호출·정산의 제외 경계이며 `capturedAt`은 그 경계를 사용해 보존된 원장을 실제 확인한 UTC 시각이다.

같은 `asOf`로 재집계하면 상담 건수는 갱신하고 처음 저장된 성공 비용 관측은 유지한다. 빈 그룹도 성공한 관측이다. 원장 장애 또는 응답 불일치는 관측을 만들지 않으므로 같은 컷오프 재시도에서 처음 저장할 수 있다. 더 최신 컷오프가 행을 교체하면 비용도 그 컷오프에서 확인한 값으로 교체하며, 그 조회가 실패했으면 비용 관측은 비워 둔다. 이전 컷오프는 최신 행을 바꾸지 않는다. 상담 저장의 동시 쓰기 충돌은 같은 비용 관측을 사용해 상담 원천 조회부터 새 트랜잭션에서 재시도한다.

이관률의 분모는 접수 건수다. 분모가 양수이고 이관이 0건이면 0이며, 분모가 0이면 미산출이다. 최초 종료 건수는 `RESOLVED + CLOSED`이며, 자동 해결률·재문의율의 관측 완료 분모와는 별개다. 종료 이벤트가 없는 이탈은 종료 건수에 들어가지 않는다. 이탈 건수와 미확인 종료 전체 건수는 근거가 마련되기까지 미산출이다. 자동 해결률과 재문의율은 스냅숏에 저장하지 않고 [어드민 조회 시점](#어드민-일별-지표-조회)에 관측한다. AI 미확인 종료 후보 건수는 이들 지표의 대용값으로 사용하지 않는다.

#### 서비스 간 재집계 명령

`POST /internal/v1/support/metrics/daily-rebuilds`는 support 대상 서비스 토큰을 가진 `operations-service`에서 호출한다. 요청 JSON에는 두 문자열이 필수다.

- `metricDate`는 `Asia/Seoul` 기준일이다. `2026-11-30`과 같이 0001~9999년의 ISO 날짜를 보낸다.
- `asOf`는 `2026-12-01T00:00:00Z`과 같이 오프셋이 명시된 ISO-8601 시각이다. UTC로 환산한 값은 `0001-01-01T00:00:00Z`부터 `9999-12-31T23:59:59.999999Z`까지다. 요청한 시각을 정밀도 손실 없이 재집계 유스케이스에 넘기고, 저장 경계는 위와 같이 유스케이스가 계산한다.

성공하면 200과 `Cache-Control: no-store`, `dataBody: null`인 공통 응답 봉투를 반환한다. 잘못되거나 누락된 입력은 400 `SUPPORT_100`이다. 유효한 서비스 인증이 없으면 401 `SECURITY_007`이며, 유효한 요청을 보낸 다른 서비스는 403 `SECURITY_005`이다.

재시도는 같은 `metricDate`와 `asOf`를 보낸다. 같은 날짜와 컷오프의 재집계, 최초 성공 비용 관측 유지, 더 최신 컷오프 보호는 위 저장 계약을 따른다. 기존 서비스 토큰 조회 `GET /internal/v1/support/metrics`는 요청 범위의 원천 이벤트를 계속 읽는다.

#### operations 일별 재집계 스케줄 (#1783)

`SUPPORT_DAILY_QUALITY_REBUILD`는 기본적으로 꺼져 있다. 다음 예시는 운영 활성화 승인 후에 적용할 설정이며, 이 변경에서 실제 운영 설정을 적용하지 않는다.

```properties
operations.jobs.planner.enabled=true
operations.support-quality.schedule.enabled=true
operations.support-quality.schedule.daily-at=00:05
```

스케줄은 매일 `Asia/Seoul` 시각을 기준으로 한다. 기본 슬롯은 00:05다. 2026-12-01 00:05 서울 슬롯은 `metricDate=2026-11-30`과 `asOf=2026-11-30T15:05:00Z`를 등록 시점에 고정한다. 늦은 주기나 재시도에서도 워커는 처음 저장한 두 값을 보낸다. #212 플래너의 실행 주기와 catch-up 설정을 사용해, 지연 기동 시에는 catch-up 내의 최신 슬롯 한 건만 검토한다. 여러 누락일을 일괄 보충하지 않는다.

플래너 락 안에서 서울 기준일별로 등록한다. 같은 기준일의 작업 행이 보존되는 동안에는 종료됐거나 슬롯 시각을 변경한 뒤에도 다시 등록하지 않는다. 플래너가 켜져 있으면 `operations.jobs.planner.schedules`에 이 종류가 있을 때 기동을 중단한다. 등록하지 않는 워커 인스턴스는 `operations.jobs.planner.enabled=false`로 둘 수 있다. 워커에서도 작업을 실행하려면 `operations.support-quality.schedule.enabled=true`가 필요하다.

워커는 support 서비스 토큰으로 위 재집계 명령을 호출한다. 200의 공통 성공 봉투와 명시적인 `dataBody: null`을 확인한다. 전송 장애·5xx는 작업 엔진의 기본 한도와 백오프로 재시도한다. 4xx와 잘못된 응답은 고정 오류 코드로 종료한다. 공통 작업 조회 API의 진입 권한은 `REPORT_READ`이며 이 종류의 조회 권한은 `CS_READ`다.

Feign 기본 제한은 연결 2초, 읽기 3초다. 활성화 검토 시 승인된 개발 환경에서 비용 원장 호출과 스냅숏 저장을 포함한 재집계 시간을 확인한다. 측정 결과 조정이 필요하면 이 호출에만 적용되는 `spring.cloud.openfeign.client.config.supportDailyQualityRebuildClient.read-timeout`을 사용한다.

### 어드민 일별 지표 조회

`GET /api/v1/admin/support/metrics?from=2026-11-01&to=2026-12-02&groupBy=DAY`는 `AdminAuthority.CS_READ`가 필요하다. 필수 `from`(포함)과 `to`(제외)는 서울 달력 날짜 `yyyy-MM-dd`다. 두 날짜의 연도는 0001~9999이고 기간은 1~31일이다. `groupBy`는 필수이며 `DAY`를 받는다.

성공 응답은 공통 응답 봉투와 `Cache-Control: no-store`를 사용한다. `dataBody`에는 `from`, `to`, `zone`(`Asia/Seoul`), 날짜 오름차순의 `days`가 담긴다. 각 `metricDate`에는 저장된 최신 스냅숏의 `asOf`(UTC 관측 제외 경계)가 담긴다. 날짜별 컷오프는 다를 수 있고, 집계가 끝나기 전에 저장된 날은 그 시점까지의 관측값일 수 있다.

- `receivedCount`는 이관률 분모, `handoffRequestedCount`는 분자다. `handoffRate`는 0~1이며 소수 넷째 자리로 반올림한다. 집계 행이 있으면 접수 0건일 때 비율은 `null`이며, 접수는 있고 이관이 0건이면 비율은 0이다.
- `terminalCount`는 최초 종료 상태별 `resolvedCount + closedCount`다. `unconfirmedAiClosureCandidateCount`는 후보 건수다. `unconfirmedClosureCount`, `abandonedCount`는 미산출이므로 명시적으로 `null`이다.
  `automaticResolutionRate`는 아래 `automaticResolution.status`가 `OBSERVED`일 때만 `automaticResolution.rate`와 같은 값이고 그 밖에는 `null`이다(기본 설정에서는 항상 `null`).
  `recontactRate`는 아래 `recontact.status`가 `OBSERVED`일 때만 `recontact.rate`와 같은 값이고 그 밖에는 `null`이다(기본 설정에서는 항상 `null`).
- 요청 기간의 모든 날짜를 담는다. 스냅숏이 없는 날은 `asOf`와 상담 건수·이관률이 `null`이다(`aiResponse` · `recontact` · `automaticResolution`은 스냅숏과 무관하다). 집계가 저장된 빈 날은 `asOf`와 건수 0으로 나타낸다. 상담 건수와 비율은 저장된 스냅숏에서만 읽는다.

각 날짜의 `aiUsage`에는 비용 상태, 모델별 `groups`, `capturedAt`이 붙는다. 저장된 비용 관측은 원장 조회 없이 반환한다. 상담 스냅숏은 있으나 비용 관측이 없는 날짜(기존 데이터 또는 재집계 당시 원장 장애)는 #1237과 같이 각 행의 `asOf`로 원장을 한 번에 조회한다. 상담 DB 조회 트랜잭션은 서비스 호출 전에 끝난다. 이 조회는 저장하지 않으므로 `capturedAt`이 `null`이고, 원장 정리 뒤 같지 않을 수 있다. 저장 관측도 처음 확인할 때 원장에 보존됐던 범위를 나타낸다. 빈 그룹은 원래 호출이 없었거나 이미 정리됐을 수 있다.

| `aiUsage.status` | `groups` | 의미 |
| --- | --- | --- |
| `NOT_AGGREGATED` | `null` | 저장된 상담 스냅숏이 없어 해당 날짜는 원장 조회에서 제외한다. |
| `UNAVAILABLE` | `null` | 원장 의존성 장애 또는 응답의 날짜·컷오프·시간대 등 계약 불일치다. 상담 지표는 그대로 반환한다. |
| `UNOBSERVED` | `[]` | 같은 관측 경계에 보존되어 있는 대상 호출 행을 찾지 못했다. |
| `OBSERVED` | 관측 그룹 | 기능·공급자·모델·통화별 원장 정산액, 실측분, 추정분, 미정산 예약액과 실측 토큰을 반환한다. |

날짜는 상위 `metricDate`를 사용한다. 비용 단위는 micro-USD이며, 원장에서 관측된 0은 0, 미기록 공급자와 미관측 비용 분류 및 토큰은 `null`이다. 상담 어드민 기존 경로와 `CS_READ` 권한으로 함께 조회한다.

각 날짜의 `aiResponse`는 [AI 응답 실패율](#상담-품질-지표)이다. 원장 사실이므로 상담 스냅숏(`asOf`, `NOT_AGGREGATED` 여부)과 무관하게 조회 시점에 읽고 저장하지 않는다. 요청 기간 중 서울 기준 다음 자정이 지난 날만 [호출일별 입력](#상담-ai-응답-실패-일별-입력)으로 한 번에 조회한다. 컷오프는 요청을 처리한 시각을 마이크로초로 절사한 값이며 `observedAt`으로 돌려준다. 오늘과 미래 날짜는 원장을 부르지 않는다. 상담 DB 조회 트랜잭션은 서비스 호출 전에 끝난다.

| `aiResponse.status` | 나머지 칸 | 의미 |
| --- | --- | --- |
| `DAY_OPEN` | 모두 `null` | 서울 기준 아직 끝나지 않은 날이라 조회하지 않았다. |
| `UNAVAILABLE` | 모두 `null` | 원장 의존성 장애 또는 응답의 시간대(`Asia/Seoul`)·기간·컷오프·날짜 완결·건수(누락·음수) 계약 위반이다. 상담 지표와 비용은 그대로 반환한다. |
| `NO_ELIGIBLE_CALLS` | 건수, `failureRate = null` | 분모가 0이다. 비율을 0으로 표시하지 않는다. |
| `OBSERVED` | 모두 값 | 분모가 양수다. 실패가 없으면 `failureRate`는 0이다. |

`failureCount`는 분자, `eligibleCallCount`는 분모이며 `failureRate`는 이관률과 같이 0~1 비율을 소수 넷째 자리로 반올림(HALF_UP)한다. `pendingCount` · `notSentCount` · `abandonedCount`는 분자·분모 밖의 별도 건수다. `provisional`은 `pendingCount > 0`이며, 정산 대기가 남아 다음 조회에서 분자·분모가 바뀔 수 있음을 뜻한다. 원장 정리 뒤에는 같은 날짜의 값이 줄어들 수 있다. 호출 원장 보존 기간(`ai.usage.retention.days`, 기본 400일)이 지난 날짜는 모든 건수가 0인 `NO_ELIGIBLE_CALLS`로 보이며 "호출 없음"과 구분하지 않는다 — 구분이 필요해지면 별도 상태를 후속으로 둔다. support는 비용 조회와 다른 서킷(`operations-ai-failure-read`, 비용은 `operations-ai-usage-read` — 둘 다 `application.yml`에 작은 창으로 명시)을 써서 한쪽 엔드포인트의 장애나 배포 순서가 다른 칸을 막지 않게 한다. 조회 실패는 요청 실패가 아니며 응답은 200이다.

각 날짜의 `recontact`는 [재문의율](#상담-품질-지표)이다. `aiResponse`와 같이 어드민 조회 시점에 관측한다. 일별 스냅숏은 이 값을 저장하지 않는다.
귀속일은 원 대화의 첫 종료 시각의 서울 날짜이며 날짜마다 [그 날 서울 자정, 다음 자정)에 첫 종료한 대화를 [재문의 관측](#support-재문의-관측-읽기)으로 읽는다.
컷오프는 요청을 처리한 시각을 마이크로초로 절사한 값(`aiResponse.observedAt`과 같다)이다. 설정은 [결정](#재문의-기간과-자동-해결률-결정-472)을 따른다.

| `recontact.status` | 나머지 칸 | 의미 |
| --- | --- | --- |
| `DISABLED` | 모두 `null` | `support.metrics.recontact.enabled=false`(기본)라 관측하지 않았다. 저장소를 읽지 않는다. |
| `OBSERVING` | `observationDays`만 값 | 그 날짜의 다음 서울 자정 + `observationDays` × 24시간이 조회 시각보다 늦어 관측 창이 다 끝나지 않았다. 오늘·어제·미래 날짜가 여기에 든다. 저장소를 읽지 않는다. |
| `NO_ELIGIBLE_TERMINALS` | `observationDays`, 분모·분자 0, `excludedGuestTerminalCount` 값, `rate = null` | 분모가 0이다. 비율을 0으로 꾸미지 않는다. 기본 N = 7에서 비회원만 종료한 날이 여기에 든다. |
| `OBSERVED` | 모두 값 | 분모가 양수다. 재문의가 없으면 `rate`는 0이다. |

`eligibleTerminalCount`는 분모, `recontactedCount`는 분자, `excludedGuestTerminalCount`는 그 날 관측이 끝난 종료 중 비회원이라 관측 창을 덮지 못해
분모에서 뺀 수다(`DISABLED` · `OBSERVING`이면 `null`). N ≥ 7이면 비회원은 모두 분모에서 빠지므로 `rate`는 회원 기준 재문의율이다. `rate`는 이관률과 같이 0~1 비율을 소수 넷째 자리로 반올림(HALF_UP)한다. 같은 날짜도 이후 조회에서
늦게 커밋된 원천(컷오프 전 시각의 메시지·전이)이나 비회원 세션 폐기로 값이 바뀔 수 있다.

각 날짜의 `automaticResolution`은 [AI 자동 해결률](#상담-품질-지표)이다(#1783). `recontact`와 같은 귀속일·컷오프로 조회 시점에 관측하고 저장하지 않는다.
설정은 [결정](#재문의-기간과-자동-해결률-결정-472)을 따르며, `recontact`의 켜짐 여부와 독립이다.

| `automaticResolution.status` | 나머지 칸 | 의미 |
| --- | --- | --- |
| `DISABLED` | 모두 `null` | 근거 시작일 `support.metrics.automatic-resolution.evidence-from`이 비어 있어(기본) 관측하지 않았다. 저장소를 읽지 않는다. |
| `BEFORE_EVIDENCE` | `observationDays`만 값 | 근거 시작일 전의 날짜라 고객이 해결을 확인할 방법이 없었다. 저장소를 읽지 않는다. |
| `OBSERVING` | `observationDays`만 값 | 그 날짜의 다음 서울 자정 + `observationDays` × 24시간이 조회 시각보다 늦어 관측 창이 다 끝나지 않았다. 저장소를 읽지 않는다. |
| `NO_ELIGIBLE_TERMINALS` | `observationDays`, 분모·분자 0, `rate = null` | 그 날 종료한 대화가 없다. 비율을 0으로 꾸미지 않는다. |
| `OBSERVED` | 모두 값 | 분모가 양수다. 고객이 확인한 해결이 없으면 `rate`는 0이다. |

`maturedTerminalCount`는 분모(그 날 처음 종료했고 관측 창이 끝난 대화), `confirmedResolutionCount`는 분자다. `rate`는 0~1 비율을 소수 넷째 자리로 반올림(HALF_UP)한다.
고객이 버튼을 누르지 않으면 해결됐더라도 분자에 들지 않으므로, 이 값은 고객이 확인한 하한으로 읽는다.

**비용.** `ConversationRecontactProcessor`가 날짜마다 `DISABLED` · `OBSERVING` · 관측 창을 저장소 없이 판정하고, 어드민 지표 Facade가 관측 창이 끝난 날마다
`ConversationRecontactObservationProcessor.read`의 짧은 읽기 전용 `REPEATABLE_READ` 트랜잭션(`REQUIRES_NEW`)을 하나씩 연다 — 요청당 최대 31개이며 순서대로 실행해 커넥션은 한 번에 하나만 잡는다.
트랜잭션마다 종료 후보를 500건씩 키셋으로 읽고 배치마다 비회원 세션을 `in` 절 한 번으로 읽는다. 날짜를 한 트랜잭션으로 묶지 않는 것은 31일 전체 스냅숏을 오래 쥐지 않기 위해서다.
`automaticResolution`도 같은 방식으로 날짜마다 `ConversationAutomaticResolutionObservationProcessor.read`가 짧은 트랜잭션 하나를 열고, 분모와 분자를 질의 하나로 센다(요청당 최대 31개).
날짜 사이의 스냅숏은 다를 수 있다. 상담 DB 조회는 operations 원장 호출 전에 모두 끝난다.

잘못된 기간은 400 `SUPPORT_124`, 날짜 형식·지원하지 않는 그룹은 400 `SUPPORT_198`, 필수 파라미터 누락은 400 `SUPPORT_199`다. 인증 실패는 401, 권한 부족은 403, 저장소 조회·트랜잭션 실패는 503 `SUPPORT_504`다.
재문의·자동 해결 관측의 저장소 실패(후보 조회·비회원 세션 조회·트랜잭션 열기 실패)도 스냅숏 조회와 같은 DB라 별도 `UNAVAILABLE` 상태를 두지 않고 503 `SUPPORT_504`로 요청 전체를 실패시킨다 — 원장 장애처럼 칸만 비우지 않는다.

### 운영자 피드백 개선 목록 읽기

`CsMessageFeedbackImprovementUseCase.read(from, to, size, after)`는 `support_cs_message_feedback`(#1027)을 작성 시각 `[from, to)`로 읽는 support 내부 Java 조회다. 저장소의 기간·키셋 조회(#1639)에 한 번 위임하며 읽기 전용 트랜잭션 하나로 읽는다. 정렬은 작성 시각·아이디 내림차순이고 `size`는 1~100이다. 첫 페이지는 `after`를 비우고, 다음 페이지는 직전 결과의 `nextCursor`(저장된 마이크로초 작성 시각과 아이디)를 같은 기간과 함께 넘긴다. 마지막 페이지와 빈 페이지의 `nextCursor`는 비어 있다.

결과 한 건은 피드백·대화·메시지 아이디, 사유, 저장 시 마스킹한 메모, 작성 시각이다. 작성 운영자 식별자는 싣지 않는다. 개선 목록은 답변·근거·정책 수정의 입력이다. 행위자·대상 대화는 감사 로그에, 메시지 단위 표시자는 피드백 행의 `reviewer_member_id`에 남는다. 결과의 문자열 표현에는 메모를 넣지 않는다.

시각은 UTC `0001-01-01T00:00:00Z`부터 `9999-12-31T23:59:59.999999Z`까지이고 `from < to`여야 한다. 기간 상한은 두지 않는다. 시각 범위·기간 순서·페이지 크기·커서(아이디 양수, 마이크로초 정밀도, 기간 안의 작성 시각) 위반은 저장소 조회 전에 400 `SUPPORT_100`이다. 어드민 공개 경로는 아래 [운영자 피드백 어드민 API](#운영자-피드백-어드민-api-472)의 개선 목록이며, 어드민 경로는 이 조회를 서울 날짜로 감싸고 AI 메시지 본문을 붙인다. 사유 필터는 후속 범위다.

### 운영자 피드백 사유별 집계 읽기

`CsMessageFeedbackReasonSummaryUseCase.read(from, to)`는 지표 "정책 위반·잘못된 안내 건수"(대표값은 메시지 수, 행 수는 함께 제공)의 원천인 support 내부 Java 조회다. `support_cs_message_feedback`을 작성 시각(`created_at`) `[from, to)`로 센다. 피드백이 어느 기간에 속하는지는 대화·메시지 시각이 아니라 운영자가 표시한 시각으로 정한다. 사유별 집계(`group by reason`)와 전체 집계 두 쿼리를 읽기 전용 반복 읽기 트랜잭션 하나에서 실행해 같은 스냅숏으로 읽는다. 호출자 트랜잭션에 합류하면 격리 수준이 무시되므로 지표 조회와 같이 항상 새 트랜잭션(`REQUIRES_NEW`)으로 연다.

결과는 입력 그대로의 `from`, `to`와 `reasons`, 전체 `feedbackCount`, 전체 `flaggedMessageCount`다. `reasons`는 `CsMessageFeedbackReason`의 모든 값을 선언 순서(`WRONG_ANSWER`, `NO_EVIDENCE`, `POLICY_VIOLATION`)로 항상 담고, 기간 안에 행이 없는 사유도 0으로 명시한다. 항목마다 `feedbackCount`는 그 사유의 피드백 행 수, 즉 운영자 표시 수다. 같은 메시지를 운영자 둘이 표시하면 2다. `flaggedMessageCount`는 그 사유로 표시된 서로 다른 메시지 수다. 전체 `feedbackCount`는 행 합계이고, 전체 `flaggedMessageCount`는 사유와 무관하게 센 서로 다른 메시지 수다. 한 메시지가 운영자별로 다른 사유를 받을 수 있어 사유별 `flaggedMessageCount`의 합보다 작을 수 있다. 메모, 운영자·대화·메시지 식별자는 싣지 않는다.

지표 해석(#472 PR-A 결정): "잘못된 안내"는 `WRONG_ANSWER` 행만 뜻하고 `NO_EVIDENCE`(근거 없음)는 따로 본다. 대표값은 운영자 표시 수(행)가 아니라 서로 다른 메시지 수(`flaggedMessageCount`)이고, 행 수는 `feedbackCount`로 함께 낸다. 여러 사유의 합집합 메시지 수는 이 결과로 구할 수 없다 — 필요해지면 사유 집합을 받는 집계를 후속으로 둔다.

시각 범위·기간 순서 규칙과 오류는 개선 목록과 같다. UTC `0001-01-01T00:00:00Z`부터 `9999-12-31T23:59:59.999999Z`까지이고 `from < to`여야 하며 기간 상한은 없다. 위반과 빈 값은 저장소 조회 전에 400 `SUPPORT_100`이다. 저장 시각이 마이크로초라 두 경계를 마이크로초로 올림해 비교한다. 어드민 공개 경로는 아래 [운영자 피드백 어드민 API](#운영자-피드백-어드민-api-472)의 사유별 집계다.

### 운영자 피드백 어드민 API (#472)

네 경로는 `CsMessageFeedbackAdminController` 하나에 있고 **`support.ai-feedback.enabled`(환경 변수 `SUPPORT_AI_FEEDBACK_ENABLED`, 기본 `false`)가 `true`일 때만 등록된다.** 꺼져 있으면 경로 자체가 없어 운영자 토큰으로도 404다. 운영(`ddl-auto=none`)은 `support.support_cs_message_feedback` DDL(#1027, `service/support-service/src/test/resources/ddl/support-cs-message-feedback.sql`)을 먼저 적용한 뒤 켠다 — 테이블 없이 켜면 등록 · 개선 목록 · 집계와 답변이 있는 페이지의 AI 답변 목록이 모두 저장소 오류다. 저장소의 첫 조건부 어드민 컨트롤러이며 `CsMessageFeedbackAdminFeatureFlagTest`가 꺼짐(404 · 빈 없음)과 켜짐(빈 · 권한 · 감사 선언)을 확인한다. 모든 응답(오류 포함)은 공통 봉투와 `Cache-Control: no-store`다.

| 경로 | 권한 · 감사 | 성공 |
| --- | --- | --- |
| `POST /api/v1/admin/support/conversations/{conversationId}/messages/{messageId}/feedback` | `CS_MANAGE` · 감사 `CS_MESSAGE_FEEDBACK_CREATE`(대상 `conversation:<대화 id>`, 사유 · 메모 미포함) | 201 새 피드백 · 200 같은 내용의 기존 피드백 |
| `GET /api/v1/admin/support/message-feedbacks?from=&to=&size=&cursor=` | `CS_READ` | 200 개선 목록 한 페이지 |
| `GET /api/v1/admin/support/feedback/summary?from=&to=` | `CS_READ` | 200 사유별 집계 |
| `GET /api/v1/admin/support/conversations/{conversationId}/ai-answers?cursor=0&size=20` | `CS_READ` (감사 없음) | 200 대화의 AI 답변 한 페이지 · 본인 피드백 |

**등록.** 본문은 `{"reason":"WRONG_ANSWER","memo":"선택"}`이다. 작성자는 토큰의 회원 아이디뿐이며 본문으로 받지 않는다. 원문 1000자 초과 메모 · 사유 형식 오류는 요청 검증이라 아래 ①보다 먼저 400 이다. 그 뒤 판정 순서는 ① 귀속 — 메시지가 그 대화의 `AI` 메시지가 아니면 404 `SUPPORT_030`(대화 없음 · 메시지 없음 · AI 아님 · 다른 대화를 구분하지 않는다) ② 메모 정책 ③ 멱등이다. 메모는 원문 1000자(UTF-16) 이하만 받고, 메시지 저장과 같은 `PiiMasker`로 가린 뒤 앞뒤 공백을 없앤다. 결과가 비면 메모 없음(`null`), 500자를 넘거나 NUL이 있으면 400 `SUPPORT_126`이다. 같은 운영자 · 메시지의 행이 이미 있으면 사유와 **저장될(마스킹된) 메모**가 같을 때 그 행을 200 `created:false`로, 다르면 409 `SUPPORT_031`로 돌려준다. 원문이 달라도 가린 결과가 같으면 같은 피드백이다. 없으면 새로 넣고 201 `created:true`다. 동시 등록의 패자는 유일 위반으로 그 트랜잭션이 롤백된 뒤 **새 트랜잭션**에서 기존 행을 다시 읽어 같은 규칙(같으면 200, 다르면 409)으로 판정한다. 응답은 `{feedbackId, conversationId, messageId, reason:{code,name,description}, memo, createdAt, created}`이고 식별자는 문자열이다. 사유 누락 · 목록 밖 값은 400 `SUPPORT_125`, 1000자 초과 메모는 400 `SUPPORT_126`, 0 이하 대화 아이디는 400 `SUPPORT_116`, 깨진 JSON · 타입 오류는 400 `SUPPORT_100`이다. 감사는 판정이 끝난 최종 결과 한 줄(200 재생도 성공)이다. 요청 검증 400(DTO)은 감사 전에 끝나지만, 마스킹 뒤 500자 초과 · NUL 의 400 `SUPPORT_126`은 Processor 판정이라 실패 감사 한 줄이 남는다. 저장소 장애는 다른 상담 어드민 쓰기처럼 번역하지 않는다.

**개선 목록.** `from`(포함) · `to`(제외)는 서울 달력 `yyyy-MM-dd`이며 기간은 1~92일이다. 두 날짜의 서울 자정이 UTC `0001-01-01T00:00:00Z`~`9999-12-31T23:59:59.999999Z` 안이어야 한다. 위반 · 형식 오류 · 누락은 400 `SUPPORT_127`이다. `size`는 1~100(기본 20), 위반 · 형식 오류는 400 `SUPPORT_128`이다. 정렬은 작성 시각 · 아이디 내림차순(위 키셋)이다. 응답은 `{items, nextCursor}`이고 항목은 `{feedbackId, conversationId, messageId, reason, memo, createdAt, messageContent}`다. `messageContent`는 그 AI 메시지의 저장 본문(저장 때 이미 마스킹)이며 페이지의 메시지 아이디로 한 번에(in 절) 읽는다. 피드백과 다른 대화의 메시지이거나 더 읽을 수 없으면 `null`이다. 작성 운영자 식별자는 내지 않는다. `nextCursor`는 `<작성 시각 epoch 마이크로초>-<아이디>`를 base64url(패딩 없음)로 감싼 불투명 문자열이며 마지막 페이지는 `null`이다. 다음 페이지는 같은 `from` · `to`와 그 값을 `cursor`로 보낸다. 해석할 수 없거나 정규형이 아니거나 기간 밖인 커서는 400 `SUPPORT_129`다. 피드백 페이지와 본문은 한 읽기 트랜잭션에서 읽는다.

**사유별 집계.** 같은 날짜 규칙(400 `SUPPORT_127`)이다. 응답은 `{from, to, zone:"Asia/Seoul", reasons:[{reason, flaggedMessageCount, feedbackCount}], flaggedMessageCount, feedbackCount}`이고 `reasons`는 `WRONG_ANSWER` · `NO_EVIDENCE` · `POLICY_VIOLATION` 순서로 0도 담는다. 대표값과 "잘못된 안내" 해석은 위 사유별 집계 절과 같다.

**대화의 AI 답변 목록.** 등록 대상 `messageId`를 FE에 주는 경로다. 커서는 어드민 메시지 목록(`GET .../{conversationId}/messages`)과 같은 메시지 순번이다 — 그 대화의 `AI` 작성 메시지 중 순번이 `cursor`보다 크고 조회 시점의 마지막 순번 이하인 것을 순번 오름차순으로 `size`건 읽는다(`size + 1`건 조회로 `hasNext` 판정). 고객 · 상담원 메시지는 담지 않는다. 응답은 `{answers:[{messageId, seq, sourceCustomerMessageId, content, createdAt, myFeedback}], hasNext, nextCursor}`이고 식별자는 문자열이다. `nextCursor`는 마지막 답변의 순번이고 답변이 없으면 요청한 `cursor` 그대로다. `content`는 저장(마스킹) 본문이고, FE는 `sourceCustomerMessageId`로 어드민 메시지 목록의 고객 메시지 옆에 답변을 놓는다. `myFeedback`은 토큰의 운영자 본인이 그 메시지에 남긴 피드백 `{feedbackId, reason:{code,name,description}, memo, createdAt}`이고 없으면 `null`이다 — 페이지의 메시지 아이디로 한 번에(in 절) 읽고, 다른 운영자의 피드백은 내지 않는다. 대화 · 메시지 · 피드백은 한 읽기 트랜잭션이다. 오류는 어드민 메시지 목록과 같다 — 대화 없음 404 `SUPPORT_010`, 0 이하 대화 아이디 400 `SUPPORT_116`, `cursor`가 0 미만이거나 마지막 순번 초과 400 `SUPPORT_114`, `size` 1~100 밖 400 `SUPPORT_115`, 숫자 형식 오류 400 `SUPPORT_100`. 기존 개선 목록처럼 읽기라 감사하지 않는다. 기존 어드민 메시지 읽기(`ConversationMessageProcessor#getForAdmin`, `ConversationAdminAiMessageReadPostgresTest`)는 바꾸지 않는다.

세 읽기의 저장소 조회 · 트랜잭션 실패는 상담 지표와 같은 503 `SUPPORT_504`다. 인증 실패는 401, 권한 부족(STAFF의 등록 등)은 403이다. Facade 네 메서드는 `Propagation.NEVER`라 바깥 트랜잭션 안에서 부르면 `IllegalTransactionStateException`이다(유일 위반 뒤 재판정이 새 트랜잭션이어야 해서).

**AI 본문 공개 범위.** 플래그가 켜지면 피드백된 답변(개선 목록의 `messageContent`)뿐 아니라 **대화의 모든 AI 답변 본문**(AI 답변 목록의 `content`)이 `CS_READ`에 나간다. 나가는 값은 저장 때 `PiiMasker`를 거친 FAQ 게시 본문 · 배송 상태 고정 문구 · 공개 상품 답변이고, 같은 `CS_READ`가 이미 지식 문서 · 원천 고객 메시지(마스킹본)를 읽으므로 범위를 넓히지 않는다고 판정했다. 개선 목록 본문은 작성자 `AI` · 피드백 대화 일치일 때만 붙고(등록 · 읽기 이중 필터), AI 답변 목록은 그 대화의 `AI` 작성 행 중 FAQ 근거(`knowledge_document_id`)나 공개 상품 출처(`catalog_source_id`)가 있거나 배송 상태 답변(`shipment_answer`)인 행만 읽는다(허용 목록 — 근거 없는 원문 AI 쓰기 `ConversationAiMessageInternalUseCase` 의 행은 나가지 않는다). 공개 상품 답변(#222)은 고객 누구나 보는 공개 API 값을 고정 틀로 옮긴 글이라 같은 범위로 판정했다. **모델 자유 생성 · 공개되지 않은 도구 조회 결과가 섞인 AI 메시지를 저장하기 시작하거나(`ConversationAiMessageInternalUseCase` 에 운영 호출자가 생길 때 포함), 어드민 대화 메시지 읽기 · WebSocket 에 AI 메시지를 보여 줄 때는 이 공개 범위와 허용 목록을 다시 판정한다.** 고객 본인의 메시지 조회와 WebSocket은 #222에서 판정했다 — 회원 · 비회원에게 FAQ 근거 답변과 공개 상품 답변, 회원에게만 배송 상태 답변을 보내고 근거 없는 행은 보내지 않는다. 메모는 형식 있는 개인정보(전화 · 이메일 등)만 가려지므로 고객 이름 · 주소 · 주문번호를 적지 않는다는 안내를 FE 입력에 둔다.

**FE 대상 아이디.** 등록 대상 `messageId`는 같은 플래그 뒤의 대화의 AI 답변 목록(`GET .../conversations/{conversationId}/ai-answers`)의 `answers[].messageId`로 얻는다(#472 PR-A2). 어드민 대화 메시지 목록은 여전히 AI 메시지 아이디를 주지 않는다(고객용 WebSocket 은 어드민이 쓰지 않는다). 같은 응답의 `myFeedback`으로 본인이 이미 남긴 피드백을 표시하고, 다시 보내면 등록의 멱등 규칙(같으면 200, 다르면 409 `SUPPORT_031`)을 따른다.

### AI 비용 집계 원천

| 항목 | operations `aiusage` 원천과 키 |
| --- | --- |
| 호출 식별과 범위 | `operations.ai_usage_call.id`가 예약·정산·회수 공통 호출 키다. 현재 CS 기능은 `feature = support-faq`와 `support-catalog`(공개 상품 답변, #222)다. 아래 비용·실패 조회와 어드민 지표는 아직 `support-faq`만 센다. 원격 호출의 인증된 서비스는 `owner_service = support-service`에 기록된다. 모델이나 대화 ID로 CS 기능을 역추정하지 않는다. |
| 일·월 귀속과 모델 | 일별 키는 `called_at`을 예산 시간대로 변환한 날짜, 월별 키는 예약 때 고정한 `period`(`YYYY-MM`)다. 각각 `feature`, `provider`, `model`(`NULL`이면 `requested_model`), `cost_currency`로 묶는다. 과거 `provider = NULL`은 미기록으로 둔다. 지연 정산은 `settled_at` 일자가 아니라 최초 예약 일·월에 반영한다. |
| 토큰과 비용 | `settled_at < asOf`인 실측 행(`COMPLETED`·`UNUSABLE`)의 `input_tokens`(캐시 제외), `output_tokens`, `cache_creation_input_tokens`, `cache_read_input_tokens`를 합산한다. 정산액은 기준 시각 전에 닫힌 행의 `cost_micros` 합이며 단위는 micro-USD다. 실측 정산액과 `TIMEOUT`·`ABANDONED`의 추정 정산액을 따로 집계한다. `FAILED`·`NOT_SENT`는 정산액이 0이며 `PENDING`은 별도 예약액으로 집계한다. 원장에 저장된 금액을 사용한다. |
| 월 전체 예산 소진율 | `operations.ai_usage_month.period`별 `settled_micros / limit_micros_snapshot`이다. `reserved_micros`는 확정 비용과 진행 중 예약액을 더한 한도 판정 기준이므로 별도로 표시한다. 이 카운터와 한도는 전체 AI 기능의 조회 시점 값이다. 과거 `asOf` 시점의 카운터와 한도는 당시 스냅숏 없이는 복원할 수 없다. |
| 기능별 일 예산 | 제안 키는 `(KST 예약일, feature)`다. 호출 전에 월 전체 한도와 함께 확정 비용·진행 중 예약·새 요청 예상 비용을 검사한다. [사전 차단 계약 제안](#기능별-일-예산-사전-차단-계약-제안-472)에서 세부 규칙을 제안한다. |

`called_at < asOf`이고 `settled_at`이 없거나 `asOf` 이상인 호출은 집계 기준에서 `PENDING`이다. `requested_model`과 `estimate_cost_micros`를 사용하며, 이후 기록된 응답 모델·상태·실측 토큰은 다음 집계에서 반영한다.

operations 내부의 `AiUsageDailyCostQueryPort.readSupportFaq(from, to, asOf)`는 현재 설정된 예산 시간대의 호출일 `[from, to)`를 읽는다. 현재 보존된 원장에 두 조건(`support-faq`, `support-service`)으로 일치하는 그룹을 반환한다. 빈 날짜에 합성 0행을 만들지 않는다. 저장된 정산액 합계와 그중 실측분·추정분, 미정산 예약액을 별도 값으로 제공한다. 해당 분류의 원천 행이 없으면 금액은 `null`이고, 비용 0으로 기록된 정산만 있으면 정산액은 0이다. 토큰은 정산된 실측 토큰의 합이며 실측을 기록한 행이 없으면 `null`로 표시한다.

operations 내부의 `AiUsageMonthlyCostQueryPort.readSupportFaq(period, asOf)`는 한 달의 예약 월 `period`(`YYYY-MM`)로 조회한다. 같은 호출 시각도 예약 당시 예산 시간대에 따라 다른 월에 속할 수 있다. 월은 원장에 저장된 값을 사용하므로 현재 예산 시간대 변경이나 다음 달 정산에도 유지된다. 관측 기준 `asOf`는 원장에서 표현할 수 있는 UTC 시각이며 호출과 정산의 제외 경계다. 일별·월별 조회는 위 그룹 차원과 비용 분류를 공유한다. 빈 목록은 해당 월에 보존된 대상 호출이 없어 비용이 미관측임을 뜻한다. 일부 호출이 삭제된 월에는 남은 원장을 집계한다. 그룹 정산액 0원은 관측한 정산액의 합이 0이었다는 뜻이다.

operations 내부의 `AiUsageMonthlyBudgetReadProcessor.read(period)`는 예약 월 `period`의 전체 AI 기능 월 카운터 한 행을 읽는다. 금액은 micro-USD 정수다. `settledUsageRatio`는 조회 트랜잭션에서 읽은 확정 정산액을 저장된 한도로 나눈 값이며, 1은 100%다. 비율은 유효숫자 최대 34자리에서 절반 짝수 반올림(DECIMAL128)을 사용하며 1을 넘는 값도 반환한다. 월 행이 없으면 결과가 비어 있고, 한도 0이면 금액과 함께 비율 `null`을 반환한다. 양수 한도에 확정 정산액 0이면 비율은 0이다. 예약 포함 누계는 금액으로 별도 제공한다. 조회할 때마다 보이는 현재 카운터와 저장 한도를 반환하므로 이후에 반영된 정산이나 예약으로 같은 월의 값이 바뀔 수 있다.

operations 내부의 `AiUsageCostOverviewProcessor.readSupportFaq(dailyFrom, dailyTo, reservationMonth, costAsOf)`는 위 세 조회를 조립한다. `supportFaqCosts`에는 호출일 범위, 예약 월, 비용 관측 기준과 일·월 그룹을 담는다. 날짜 범위와 예약 월은 독립적으로 지정한다. 그룹 단위는 기능·공급자·모델·통화이며, 일별 그룹에는 호출일이 붙는다. 금액은 micro-USD 정수이고 실측 토큰, 실측 정산액, 추정 정산액, 미정산 예약액 및 정산액 합계를 원장에서 읽은 대로 전달한다. 각 분류의 미관측은 `null`, 관측된 0은 0, 관측된 그룹이 없으면 빈 목록이다.

`currentOverallMonthlyBudget`에는 같은 예약 월의 전체 AI 기능 카운터를 별도로 담는다. 월 행 부재는 빈 값이다. 세 조회는 조립 경계가 새로 연 읽기 전용 반복 읽기 트랜잭션의 DB 스냅숏을 공유한다. 카운터는 그 스냅숏에 보이는 현재 값이므로 비용 관측 기준 이후 정산과 다른 AI 기능의 비용도 포함할 수 있다.

비용·실패율의 호출 수는 ai-core의 논리 호출 단위이며 SDK 내부 재시도를 개별 공급자 요청으로 펼치지 않는다. 원장 `caller_ref`는 선택적인 내부 참조다. 비용·실패율 집계는 대화나 메시지와의 조인 없이 호출 단위로 계산한다. 호출 행 보존 기간을 지난 기능·모델별 세부 내역은 월 전체 카운터에서 복원할 수 없다. 사용량 결과와 비용의 상세 분류는 [계량 계약](bootstrap-conventions.md#ai-claude-api-를-쓰는-서비스만)과 [Provider 원장 규칙](ai-provider-guide.md#운영-단가와-원장-provider-식별)을 따른다.

#### 상담 AI 실패 관측의 내부 읽기

operations 내부 Java의 `SupportFaqFailureObservationProcessor.read(from, to, asOf)`는 예산 시간대의 완료된 호출일 `[from, to)` 1~31일을 읽는다. 종료 경계가 `asOf`보다 늦으면 기간 오류다. 조회는 `feature = support-faq`와 `owner_service = support-service`가 모두 맞는 보존 원장 행만 대상으로 한다. 호출과 정산에 `asOf` 제외 경계를 사용하고, 저장 단위의 마이크로초로 비교한다.

`asOf` 전 정산된 `UNUSABLE`·`FAILED`·`TIMEOUT`이 실패 분자이며, 여기에 `COMPLETED`를 더한 값이 분모다. 정산이 아직 관측되지 않은 행은 `PENDING`으로 세고, `NOT_SENT`·`ABANDONED`도 별도 건수다. 분모가 없으면 `failureCounts()`는 미산출이며, 양수 분모에서 실패가 없으면 분자는 0이다. 저장소 실패는 원장 조회 불가로 처리한다. 기간의 완료는 원장의 완전성을 보장하지 않는다. 이전 원장 정리로 제거된 행은 복원하지 않는다.

이 조회가 반환하는 값은 호출 분류별 건수와 정확한 분자·분모다. #1305가 조회하는 비용·일별 스냅숏, 서비스 토큰 권한 및 기존 응답 계약과는 별개 내부 조회다. 어드민 노출은 아래 `readDaily`의 [호출일별 입력](#상담-ai-응답-실패-일별-입력)을 쓴다. 배치 연결은 후속이다.

`readDaily(from, to, asOf)`(#472)는 같은 기간 검증·대상 행·정산 판정을 예산 시간대의 호출일별로 나눈다. 기간 오류와 원장 조회 불가도 `read`와 같다. 요청한 `[from, to)`의 모든 날짜를 오름차순으로 돌려주고, 행이 없는 날은 모든 건수가 0이며 `failureCounts()`는 미산출이다. 호출일은 정산 시각이 아니라 호출 시각의 로컬 날짜이므로, 같은 원장 상태에서 날짜별 건수를 더하면 같은 인자의 기간 조회와 같다. 두 조회는 별도 트랜잭션이므로, `asOf`가 현재보다 늦거나 두 호출 사이에 호출 기록·정산·원장 정리가 커밋되면 합이 달라질 수 있다. 두 값을 대조하는 호출자는 이미 지난 `asOf`를 쓴다. 조회는 분류에 필요한 호출·정산 시각과 상태만 한 읽기 트랜잭션에서 흘려 읽는다. 서비스 간 노출은 아래 입력이며 배치 연결은 후속이다.

#### 상담 AI 응답 실패 일별 입력

operations의 `GET /internal/v1/ai-usage/support-faq/daily-failures?from=&to=&asOf=`는 위 `readDaily`를 서비스 간에 노출한다(#472). operations 대상 서비스 토큰을 가진 support-service만 읽을 수 있다. `from`·`to`는 예산 시간대의 호출일(0001~9999년) `[from, to)` 1~31일이고, `asOf`는 필수 ISO-8601 UTC 시각이며 `to`의 예산 시간대 자정 이상이어야 한다. 끝나지 않은 날은 받지 않는다. 호출과 정산 모두 `asOf`를 제외 경계로 쓴다.

응답은 공통 봉투와 `Cache-Control: no-store`를 사용한다. `dataBody`는 `from`, `to`, `zone`, `asOf`와 `days`를 담는다. `days`는 요청 기간의 모든 날짜를 오름차순으로 담고, 항목마다 `calledDate`와 `completedCount` · `unusableCount` · `failedCount` · `timeoutCount` · `pendingCount` · `notSentCount` · `abandonedCount`를 정수로 제공한다. 원장 행이 없는 날도 모든 건수가 0이다. 비율은 싣지 않으며 분자·분모는 호출자가 위 정의대로 계산한다. 호출·대화 식별자는 담지 않는다.

기간·시각 범위 위반과 끝나지 않은 기간은 400 `AI_USAGE_120`, 형식 오류는 400 `AI_USAGE_198`, 필수 파라미터 누락은 400 `AI_USAGE_199`다. 유효한 서비스 토큰이 없으면 401, 파라미터 형식이 유효한 요청에서 허용 서비스가 아니면 403이다. 원장 조회 실패는 503 `AI_USAGE_501`이며 0건으로 반환하지 않는다.

#### 상담 일별 집계용 원장 입력

operations의 `GET /internal/v1/ai-usage/support-faq/daily-costs?from=&to=&asOf=`는 operations 대상 서비스 토큰을 가진 support-service만 읽을 수 있다. `from`과 `to`는 예산 시간대 기준 날짜(0001~9999년)이며 `[from, to)` 동안 1~31일을 받는다. `asOf`는 필수 ISO-8601 시각이다. UTC 기준 `0001-01-01T00:00:00Z`부터 `9999-12-31T23:59:59.999999Z`까지 받고, 호출과 정산 모두 이 시각을 제외 경계로 사용한다.

응답은 공통 봉투와 `Cache-Control: no-store`를 사용한다. `dataBody`는 `from`, `to`, `zone`, `asOf`와 관측한 `groups`를 담는다. 그룹 키는 `calledDate`, `feature`, `provider`, `model`, `costCurrency`다. 실측 토큰과 정산액·실측분·추정분·미정산 예약액을 원장 조회 결과대로 제공한다. 금액은 micro-USD 정수다. 관측 행이 없는 기간의 `groups`는 빈 목록이며, 미기록 공급자와 미관측 분류는 `null`, 원장에 기록된 0은 0이다. 호출·대화 식별자와 전체 월 예산은 응답에 담지 않는다.

support 이벤트 스냅숏의 날짜는 서울 기준이므로 두 원천을 날짜로 대조할 때는 `zone`이 `Asia/Seoul`이고 관측 시각이 같은지 확인한다. 예산 시간대가 다르면 같은 날짜 문자열이 다른 구간을 나타낸다. 이 조회는 보존된 원장의 비용 입력을 제공한다. 상담 재집계와 비용 미저장일의 어드민 응답은 아래 벌크 조회를 사용한다. 정기 재집계 연결은 후속이다.

기간과 시각 범위 오류는 400 `AI_USAGE_120`, 형식 오류는 400 `AI_USAGE_198`, 필수 파라미터 누락은 400 `AI_USAGE_199`다. 유효한 서비스 토큰이 없으면 401이다. 파라미터 형식이 유효한 요청에서 허용 서비스가 아니면 403이다. 원장 조회 실패는 503 `AI_USAGE_501`이며 빈 목록으로 반환하지 않는다.

날짜별 컷오프를 한 번에 조회하려면 `POST /internal/v1/ai-usage/support-faq/daily-costs/query`에 `{"days":[{"calledDate":"2026-11-30","asOf":"2026-12-01T00:00:00Z"}]}`를 보낸다. 최대 31일의 범위 안에서 중복 없는 날짜 1~31개를 받는다. 각 날짜는 기존 GET 기간에 포함할 수 있는 날짜다. 원장 호출과 정산에 각 날짜의 배타적 컷오프를 적용한다. 응답의 `days`는 날짜 오름차순으로 요청 컷오프를 되돌려 주고, `zone`과 `groups`는 기존 GET과 같은 의미다. 기존 서비스 토큰 권한과 `no-store`를 유지하며, 빈 입력과 잘못된 JSON은 400 `AI_USAGE_100`, 중복 날짜 및 범위 위반은 400 `AI_USAGE_120`으로 반환한다.

#### 기능별 일 예산 사전 차단 계약 제안 (#472)

다음은 기능별 일 한도의 후속 제안이다. operations가 계량 예약에서 한도를 판정하고, 상담 서비스에는 기존 기능 `support-faq`의 예약 결과를 전달한다. [#1109 월 예산 조회](https://github.com/8llow8llowMe/commerce-foundry/pull/1109) · [#1251 일별 비용 스냅숏](https://github.com/8llow8llowMe/commerce-foundry/pull/1251)

**귀속과 설정**

- operations가 예약 요청에서 한 번 읽은 시각을 `Asia/Seoul`로 변환해 자정부터 다음 자정 직전까지 `(KST 예약일, feature)`에 귀속한다. 내부 DB 재시도는 같은 시각을 사용한다. 공급자·모델이 달라도 같은 기능의 한도를 공유하며 호출 서비스의 기능 권한을 먼저 검사한다. 월 카운터는 기존 예산 시간대에서 예약 때 정한 `period`를 사용한다. 정산·회수에는 최초 예약의 두 귀속 키를 사용한다.
- 기능에 일 한도가 설정되지 않으면 기존 월 한도로 판정한다. 명시적 일 한도 0은 신규 예약을 모두 차단하며 예상액 0에도 적용한다. 월 한도가 누락되거나 적용할 일 정책을 검증·조회할 수 없는 경우는 계량 장애로 처리한다. 유효한 일 정책의 첫 예약에서 카운터 행이 없으면 판정 누계를 0으로 시작한다. 정책은 지정한 KST 날짜 경계에서 활성화하거나 변경한다. 활성화 이전에 월 한도로만 예약된 호출은 월에만 정산한다.

**예약·정산과 중복**

- 각 적용 한도의 판정 금액은 `확정 비용 + 진행 중 예약액 + 새 호출 예상액`이다. 양수 한도와 같은 금액은 허용한다. 월 한도를 먼저 판정하고 월 판정이 통과한 경우에만 일 한도를 판정한다. 두 한도를 동시에 넘으면 기존 월 거절을 반환한다. 일 한도 거절은 월 예약액을 늘리거나 월 초과로 집계하지 않는다. 월 판정에는 기존처럼 현재 설정 한도를 사용한다. #1109의 읽기 모델은 저장된 `limitMicrosSnapshot`을 보고한다.
- 적용되는 한도를 모두 통과하면 해당 카운터의 예약액 증가와 `PENDING` 호출 행을 한 트랜잭션에서 반영한다. 같은 잔액을 두 요청이 동시에 사용할 수 없도록 원자적으로 판정한다. 거절·경합 종료·저장 실패 때 한쪽에만 예약액이나 호출 행을 남기지 않는다. 적용 대상 카운터와 호출 행이 커밋된 뒤에만 모델 요청을 보낼 수 있다.
- 논리 호출의 예약 재전송은 호출 서비스와 안정적인 중복 키로 식별하는 것을 제안한다. 기존 `caller_ref`는 조회용 참조이므로 별도의 중복 계약이 필요하다. 같은 예약 입력이면 최초 판정을 재사용한다. 승인된 예약의 재전송은 최초 원장 호출 아이디와 귀속 키를 반환한다. 재전송 응답은 모델 재발송이나 추가 예약의 근거가 되지 않는다. 같은 키의 다른 입력은 충돌로 처리한다. 확정 여부를 확인할 수 없는 예약 타임아웃은 공급자 호출을 차단하고 기존 예약 여부 확인부터 한다. 커밋 뒤 응답이 유실된 경우 `PENDING`은 기존 회수 경로에서 닫힐 수 있다.
- 정산·회수는 소유자가 일치하는 `PENDING`을 한 번만 닫는다. 호출 행을 닫고 예약에 적용한 카운터들의 미정산 예약액을 예상액만큼 줄인 뒤 확정 비용에 결과액을 더하는 작업을 한 트랜잭션에서 처리한다. 일부 갱신에 실패하면 모두 롤백해 정산·회수 시 다시 판정할 수 있게 한다. `COMPLETED`·`UNUSABLE`은 실측, `FAILED`·`NOT_SENT`는 0, `TIMEOUT`·`ABANDONED`는 예상액을 사용한다. 실측이 예상액을 넘더라도 정산을 반영하며, 이후 신규 예약은 늘어난 누계로 판정한다. 자정·월경계를 넘은 정산도 최초 귀속에 반영한다. 회수와 실제 정산 중 먼저 닫힌 결과가 남으며 중복·늦은 재전송은 카운터를 다시 바꾸지 않는다.

**사전 거절과 관측**

- 월·일 한도 거절은 모델 전송 전에 종료한다. 월 거절의 기존 `429 AI_USAGE_001`은 유지한다. 일 거절은 내부에서 구분하고, 후속 연동에서 검증한 일 거절 응답을 기존 `BUDGET_EXCEEDED`와 고객 안전 안내에 매핑한다. 한도 거절은 자동 재시도하지 않는다. 예약 응답 타임아웃, 저장 실패, 응답 계약 불일치는 공급자 호출 없이 계량 장애로 분류한다. 기존 AI 응답 실패율의 분모는 정산된 `COMPLETED`·`UNUSABLE`·`FAILED`·`TIMEOUT`을 사용한다. `NOT_SENT`는 예약에 성공한 뒤 전송 전에 닫힌 호출에만 사용한다.
- 예산 운영 관측은 날짜·기능과 적용 한도, 확정 비용, 미정산 예약액, 관측 시각을 구분한다. operations는 확정한 월·일 거절을 구분하고 최초 판정만 센다. support가 관측한 예약 응답 장애는 별도 의존성 지표다. 일 거절 응답이 유실되면 원장에는 일 거절, support에는 계량 장애가 각각 남을 수 있으므로 두 지표를 합산하지 않는다. 한도 미설정, 명시적 0, 관측 불가를 구분한다. 로그와 지표의 판정 차원에는 기능과 고정 사유를 사용한다. 원문, 고객·대화 식별자, 인증 토큰, 공급자 오류 본문은 제외한다.
- #1251의 `asOf`는 호출·정산 제외 경계이고 `capturedAt`은 저장된 비용 관측을 확인한 시각이다. 스냅숏은 당시 보존된 원장의 비용 관측을 재생한다. 기존 비용 조회의 시간대와 일 예산의 KST 경계를 대조한 뒤 날짜를 비교한다. 한도, 잔액, 거절 건수는 별도 예산 관측에서 확인한다.

**합성 예시.** 금액은 모두 micro-USD이며, 개별 예시에서 언급하지 않은 한도는 충분하다고 가정한다.

| 상황 | 기대 결과 |
| --- | --- |
| `2026-11-30T14:59:59Z`에 30을 예약하고 `2026-11-30T15:00:02Z`에 40을 실측 정산 | 서울 11월 30일의 예약 30을 풀고 40을 확정한다. 월 예산 시간대가 서울이면 11월 카운터에 반영한다. `2026-11-30T15:00:00Z`부터 시작한 신규 예약은 12월 1일에 귀속된다. |
| 일 한도 100, 확정 60, 다른 진행 예약 30, 예상액 10인 요청 두 건이 동시 도착 | 한 건만 통과해 합계 100에 도달한다. 다음 건은 일 거절이며 두 카운터와 호출 행에 추가가 없다. |
| 월 한도 200에 누계 195, 일 한도 100에 누계 95, 예상액 10 | 두 한도를 모두 넘으므로 월 거절이다. 월 누계를 180으로 바꾸면 같은 요청은 일 거절이며 월 누계는 180에 남는다. |
| 일 한도 설정 없음 또는 일 한도 0, 예상액 0 | 설정이 없으면 월 판정을 따른다. 0으로 설정한 기능은 일 거절이다. 두 설정 모두 기존 예약의 정산을 계속 허용한다. |
| 20으로 예약한 논리 호출을 다시 보내고, 회수 뒤 같은 호출의 실측 30이 도착 | 예약 재전송은 한 건을 재사용한다. `ABANDONED`가 먼저 확정됐다면 최초 예약일·월에 예상액 20만 남고 늦은 실측은 반영하지 않는다. |
| 예약 응답을 받기 전에 타임아웃 | 공급자 요청은 0회이며 계량 장애로 분류한다. 커밋된 예약이 있다면 기존 회수 대상이다. |
| `settled_at`과 같은 `asOf`로 비용 그룹을 저장한 뒤 원장이 정리됨 | 그 컷오프의 `PENDING` 관측을 같은 `asOf`에서 재생한다. 원장 정리 뒤 첫 관측이 빈 그룹이면 그 조회에서 보존된 대상 호출을 관측하지 못한 결과다. |

활성화에 앞서 적용 기능·한도와 정책 변경일, 예약 중복 키의 호환·보존 기간, 일 거절 응답 매핑과 운영 관측 노출 범위를 확정해야 한다. 계약 검증에는 경계 시각, 동시 예약, 중복 정산·회수, 원장 장애 때의 공급자 미호출을 포함한다.

**Operations 원장 구현 범위**

- 선택적 `operations.ai.budget.daily-limits.<feature>`의 `usd`와 `effective-from`으로 일 한도를 표현한다. 적용 날짜는 KST 기준이며, 첫 승인 시 해당 날짜·기능의 한도를 일 카운터에 저장한다. 설정에서 기능을 비워 두거나 적용일이 오기 전에는 기존 월 예약 경로를 사용한다. 기능별 현재 정책은 하나이며, `effective-from`은 최초 적용일이며, 그 전에 모든 인스턴스에 같은 정책을 반영한다. 이미 활성화된 정책을 미래 적용일로 미리 교체하면 그 날짜까지 월 한도만 적용된다. 기존 한도를 변경할 때는 KST 자정 전에 해당 기능의 신규 예약을 중지하고 진행 중인 예약 판정을 마친다. 모든 인스턴스의 정책이 일치하면 자정 이후 재개한다.
- 월 판정 뒤에 일 한도를 확인한다. 일 거절 또는 호출 행 저장 실패 시 두 카운터와 호출 행을 한 트랜잭션에서 되돌린다. 일 거절로 해당 월의 첫 요청이 실패할 때도 빈 월 행이 남지 않는다. 일 한도가 적용된 호출에는 `daily_budget_date`를 저장한다. 해당 날짜·기능과 기존 `period`로 정산·회수하며, 값이 없는 과거 호출과 월 한도 전용 호출은 월 카운터에 정산한다.
- 일 거절은 원장 내부에서 구분한다. 호출 서비스에는 기존 계량 실패 응답을 유지하며, 월 거절의 기존 계약도 유지한다. 운영 설정에는 일 한도를 두지 않는다. 활성화에는 스키마를 먼저 배포하고 모든 Operations 인스턴스의 정산·회수가 일 귀속을 처리하는지 확인한 뒤, 별도로 일 거절 응답 매핑과 운영 관측을 검증해야 한다. 일 귀속을 처리하지 않는 버전으로 복귀하기 전에는 일 예산 신규 예약을 중단하고 미정산 예약을 모두 닫는다. 작업 키 예약은 Operations 내부 포트에서 선택적으로 사용한다.

**Operations 내부 작업 키 판정 (#472)**

- 호출 소유 서비스와 논리 호출의 작업 키가 한 판정을 식별한다. 내부 키는 영문·숫자로 시작하는 ASCII 토큰(최대 128자)이며, 기존 참조 `caller_ref`는 작업 키로 사용하지 않는다. 원장에는 키와 전체 예약 입력의 버전화된 해시만 저장한다. 같은 키의 다른 입력은 충돌이다.
- 첫 승인에서만 전송이 허용된다. 승인 재실행은 최초 호출 ID·예약 월·적용된 일자·예상액을 돌려준다. 월·일 거절도 최초 판정을 재생한다. 일 거절 시 작업 키 판정만 확정하고 월·일 카운터 변경은 롤백한다. 저장 실패 또는 경합으로 판정을 확정하지 못하면 키를 포함한 쓰기를 롤백한다.
- 동일 키로 재실행해도 재예약·재전송 근거가 생기지 않는다. 회수와 정산은 기존 `PENDING` 호출과 최초 귀속을 사용한다. 호출 원장의 기존 정리가 실행된 뒤에도 작업 키 판정은 보존한다. 운영에서 쓸 작업 키의 출처, 키 판정의 보존·폐기 계약, 외부 호출자 연동, 최초 월 거절 알림 및 일 거절 매핑은 활성화 전에 별도로 확정한다. 현재 서비스 간 계량 API와 기존 계량 호출은 변경하지 않았다.
