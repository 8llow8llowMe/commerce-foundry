# Service Inventory

> 서비스별 책임 · 상태 · 의존의 요약이다. 서비스 책임이 바뀌면 이 문서를 같은 PR 에서 갱신한다.

order-service의 #582 A는 `order_stock_restoration` 작업원장·CAS·운영 DDL/backfill 저장 기반을 제공한다.
B1은 PAYMENT_RECORD 의도·작업 동시 생성, 재전달 누락 보충·전체 출처 대조, 인라인 복원 완료의 작업·결제·inbox·outbox 원자 저장을 연결한다.
B2는 기본 OFF 전용 ShedLock 스윕으로 커밋된 PAYMENT_RECORD의 장기 장애·DLT 복구를 지원한다. 소비·운영 결제 게이트의 기존 선행 조건을 지킨다.
API·FE 계약은 유지한다. 버려진 확정 선점, 프로브 장애 이관, 지표·알림은 #582 후속이다.
> 포트는 확정했다(#3 · #36). 바꾸면 이 표와 모듈의 `application.yml`, 서비스의 `*ApplicationTests`, `local-run-guide.md` §5 를 같이 고친다.

## 1. 실행 모듈

payment-service의 #308 C3a-2는 주문 미회신 지연 건수·최대 나이·거절 잔존·관측 실패 지표를 제공한다.
세 Gauge는 독립 읽기이며 기존 #616 A4a API와 별도다. 생산 회신 소비나 게이트 활성화는 포함하지 않는다(`payment-guide.md` §6-2).

payment-service C3b는 `OrderPaymentReplyEventUseCase`의 원천/로컬 대조·payment/inbox 원자 기록과 커밋 후 비PG 정책 훅을 제공한다.
C3b는 PR #654로 완료했다. C3c는 기본 OFF Kafka listener에서 같은 UseCase를 호출하며 FE·HTTP 계약은 바뀌지 않는다.
consumer와 messaging 두 게이트가 모두 켜졌을 때만 두 회신 토픽·두 DLT를 요구한다(`payment-guide.md` §6-4). 운영 활성화는 별도다.

payment-service #591은 기본 OFF 재대조와 DB 거절 재시도를 제공한다. payment.shedlock의 독립 이름과 두 lane 영속 cursor로
제한된 ID 순회를 수행하고 C3b 원자 기록을 재사용한다. #579의 기본 OFF 정책은 취소 의도만 기록하고 별도 실행자가 PG를 호출하며 복원 완료를 추정하지 않는다.
운영 추가 DDL·seed·lease와 처리 예산·실행 대기 시험은 `payment-guide.md` §6-3을 따른다. operations-service는 주문 결제 회신 DLT 두 토픽을 기본 OFF 관리자 이상 알림에 포함한다(`anomaly-notifications.md`).

| 모듈 | 포트 | 상태 | 책임 |
|------|------|------|------|
| `cloud/service-discovery` | 8761 | 구성됨 (#3) | Eureka 서버 |
| `cloud/api-gateway` | 8000 | 라우팅·CORS 구성됨 (#3), local·dev 헬스·Swagger 통합 (#36), JWT 검증·ADMIN 확인·로그아웃 차단 목록 조회 (#4), 방문 국가 판정 (#226, 기본 꺼짐), 폐기된 고객 로그인의 access 차단 (#1939, 기본 꺼짐) | 라우팅(`api-design-guide.md` §1-2), JWT 검증(전역 보안 체인 — `security-guide.md` §7), 로그아웃 차단 목록 · 회원 폐기 시각 조회(Redis, 어드민 경로만 fail-closed), `/api/v1/admin/**` ADMIN 확인, CORS, 동의한 유입의 방문 국가 판정(메모리의 GeoIP 파일 → 하류 `X-Visit-Country`, `security-guide.md` §7-3), local·dev 헬스 체크·Swagger UI |
| `service/auth-service` | 8081 | 골격 (#36) · Resource Server (#41) · 서비스 간 인증 (#51) · 회원가입 · 내 정보 · 로그인 · 토큰 재발급 · 로그아웃 (#4) · 배송지 주소록 (#7) · 관리자 계정 (#6) · 로그인 · 가입 시도 제한 (#66) · 회원 탈퇴 가능 여부 미리보기 (#884 BE-3a) · 회원 탈퇴 실행 (#884 BE-3b, 기본 꺼짐) | 회원가입·로그인, JWT 발급·재발급·로그아웃, 카카오·네이버 소셜 로그인·연결·해제, 관리자 계정, 배송지 주소록, 회원 탈퇴 |
| `service/product-service` | 8082 | 골격 (#36) · Resource Server (#41) · 서비스 간 인증 (#51) · 카탈로그 조회 (#8) · 재고 (#10) · 어드민 카테고리 관리 (#9) · 어드민 상품 목록 · 상세 (#9) · 메인 전시 (#63) · 상품 사이즈표 (#216) · 룩 — 어드민 관리 · 고객 조회 (#62) · 주문 만료 · 취소 이벤트 → 선점 해제 컨슈머 (#309) · SKU 원가 이력 어드민 (#361 PR-A) · 시점 원가 internal 조회 (#361 PR-B) · 운영자 온보딩 상품 사실 (#402) · AI 상품 초안 — 저장 · 조회 · 거절 (#359 PR-1) · 이미지 키 · ETag 고정과 operations 전용 생성 입력 internal (#359 PR-2a, 플래그 닫힘 — 생성은 operations 작업 후속) · 어드민 쓰기 감사 — 카테고리 · 사이즈표 (#163 PR-B) · 본문 관리 이미지 교체 internal (#678, 플래그 닫힘 — 부르는 operations 작업은 후속) | 카테고리, 상품, 옵션·SKU, 재고(선점/확정/해제/결제 후 복원 · 주문 만료 · 취소 이벤트 소비), 상품 이미지, 다국어 상품정보, 통화별 가격, 메인 전시 섹션, 사이즈표(템플릿 · 상품별 치수), 룩(Shop the Look), SKU 원가 이력(매입 · 제작 원가 · 포장 변동비, append-only · 어드민 전용, 서비스 간에는 operations-service 의 시점 원가 조회 `POST /internal/v1/sku-costs/query` 만), 운영자 온보딩 상품 사실(`GET /internal/v1/onboarding-facts/product-registration`, 허용 호출자 operations-service), AI 상품 초안 생성 입력(`GET /internal/v1/product-drafts/{draftId}/generation-input` · `generation-images/{index}`, 허용 호출자 operations-service, 플래그 `product-draft.generation-enabled`) |
| `service/order-service` | 8083 | 골격 (#36) · Resource Server (#41) · 서비스 간 인증 (#51) · 장바구니 (#12) · 주문 스냅숏 기반 (#13 C1) · 멱등 요청 기반 (#13 C2a) · 재고 선점 (#13 C2b) · CUSTOMER 주문 생성/멱등 재생 API (#13 C3) · 미결제 만료 스윕/transactional outbox (#96) · 출고 · 배송 완료 반영 internal (#18 PR-A) · 고객 부분 반품 접수/멱등/수량 예약 (#16) · 어드민 클레임 목록/상세 조회 · 결제 후 취소 다시 시도 · 수동 환불 확정 · 복원 생략 종결 (#17) · 정리 불가 취소 · 반품 주문 정리 (#695) | 장바구니, 주문서 금액 계산, 주문, 주문 상태, 클레임(취소/반품) |
| `service/payment-service` | 8084 | 골격 (#36) · Resource Server (#41) · 서비스 간 인증 (#51) · 결제 준비 · 승인 · 조회(#14) · 결제 승인 이벤트 `payment-approved` transactional outbox (#308 PR-A1) · 회신 도메인·inbox 저장소 기반 (#308 C3a-1, 생산 소비 후속) · 어드민 결제 목록 조회 (#15 읽기 범위) | 결제 준비·승인·취소, 웹훅, UNKNOWN 재조회, 결제 승인 → 주문 반영 이벤트 · 주문 회신 수신(#308) |
| `service/delivery-service` | 8085 | 골격 (#36) · Resource Server (#41) · 서비스 간 인증 (#51) · 국내 배송비 정책 (#11) · 해외 배송비 (#22) · 국내 배송비 정책 교체 이력 (#69) · 운영자 온보딩 사실 internal (#357 PR-B1) · 송장 등록 · 출고 반영 (#18 PR-B1) · 배송 상태 변경 · 배송 완료 반영 · 어드민 송장 조회 · 고객 배송 조회 (#18 PR-B2) | 배송비 정책(국내/해외), 송장, 배송 상태 추적, 운영자 온보딩의 국내 배송비 정책 저장 사실(`GET /internal/v1/onboarding-facts/shipping-policy`, 허용 호출자 operations-service) |
| `service/operations-service` | 8086 | 골격 · Resource Server · 서비스 간 인증 (#212 PR-A) · 작업 엔진 — 등록 · 가져가기 · 워커 · 재시도 · lease (#212 PR-B) · 어드민 작업 목록 · 상세 · 취소 (#212 PR-C) · Kafka 실행 신호 컨슈머 · outbox · lease 만료 판정 (#307) · 어드민 알림 센터(#213) · 운영자 온보딩 투어 진행 (#357 PR-A) · 온보딩 업무 완료 tasks — 배송 (#357 PR-B2) · 상품 (#402) 사실 Feign 조회 · AI 사용량 원장 · 월 한도 (#215 PR-B · #403) · ai-core 연결 — 계량 인터셉터 · 원장 정리 스케줄러 (#435) · AI 상품 초안 생성 작업 핸들러 (#359 PR-2b) · 상품 초안 생성 등록 영수증 · 결과 조회 internal (#359 PR-2b-2) · 어드민 캠페인 등록 · 상태 관리 · 예약의 캠페인 귀속 · 캠페인별 발송 이력 조회 (#230) | 백그라운드 작업(등록 · 실행 · 재시도 · 진행률 · 결과 · 취소), 정기 작업, 어드민 작업 API(`/api/v1/admin/jobs/**`), 어드민 알림 센터(`/api/v1/admin/notifications/**`, #213), 운영자별 온보딩 안내 투어 진행(`/api/v1/admin/onboarding/**`, #357 — 실제 업무 완료 판정 `tasks` 는 담당 서비스 사실로만, 배송 정책 저장은 PR-B2 · 상품 등록은 PR-C), 마케팅 캠페인 관리(`/api/v1/admin/campaigns/**`, #230 — 상태는 발송을 켜거나 끄지 않는다. 새 예약에 진행 중 캠페인을 기록하고, 캠페인별 발송 이력을 수신자 정보 없이 보여 준다). 전에 후순위로 두었던 batch · notification 을 흡수한다 (`architecture-guide.md` §1) |
| `service/support-service` | 8087 | 골격 · Resource Server · 서비스 간 인증 (#470 PR-A) · 지식 문서 버전/게시 영속성 (#469 PR-A) · 지식 ADMIN 관리 API/쓰기 감사 (#469 PR-B) · 현재 게시 지식 내부 키워드 검색 (#469 PR-C) · 비회원 세션 자격 증명 영속성 (#470 PR-B1a) · 회원/비회원 대화 생성·소유 조회 기반 (#470 PR-B1b) · 고객 메시지 저장·멱등·순번 (#470 PR-B1c) · 기존 대화/메시지 고객 REST 및 필수 게이트웨이 support-write 제한 (#470 PR-B2a) · 비회원 자격 공개 발급과 필수 support-guest-session 제한 (#470 PR-B2b-1, 대화 생성·WS 후속) · 상담 이벤트 일별 집계·재집계 (#472) · 어드민 일별 지표의 조회 시점 재문의율(#472, 기본 꺼짐) · 운영자 AI 답변 피드백 어드민 API(대화의 AI 답변 목록·등록·개선 목록·사유별 집계, 기본 꺼짐 `SUPPORT_AI_FEEDBACK_ENABLED`, #472) · 고객 공개 게시 FAQ 목록 · 낱말 검색 `GET /api/v1/support/faqs` (#222) · 상담 영업시간 설정과 상담원 대기 안내 `handoffNotice`(기본 꺼짐 `STORE_SUPPORT_BUSINESS_HOURS_ENABLED`, #471) · 회원 탈퇴 이벤트로 열린 상담 종료 · 실시간 연결 끊기(기본 꺼짐 `SUPPORT_MEMBER_WITHDRAWN_CONSUMER_ENABLED`, #1932) · 끝난 상담의 메시지 본문 보존 정리(기본 꺼짐 `SUPPORT_RETENTION_ENABLED`, #470) · 분쟁 중인 상담을 그 정리에서 빼는 대화별 보류 · 해제 어드민 API(#470) | 고객 상담 — 대화(`conversations`, 회원 · 비회원) · AI 상담 응답 · 상담원 이관 · 어드민 상담 큐 · 실시간 전달(WebSocket, #470-C), 상담 지식 문서/불변 게시 버전과 ADMIN 관리 API(`/api/v1/admin/support/knowledge`), 정확한 언어·유효기간·카테고리의 검색 근거(`support-knowledge-guide.md`). 고객 `/api/v1/support/**` · 어드민 `/api/v1/admin/support/**`. 설계 정본은 이슈 #470 "설계 확정 (2026-11-02)" 댓글 — 장기 WS 연결 · 고객 공개 트래픽을 operations 작업 엔진과 다른 JVM 으로 격리한다 |

#217 TEXT 단계에서 product-service의 `sizechart` 컨텍스트는 생성 입력·템플릿 스냅숏, 7일 초안 보관·정리, 관리자 검토·revision 조건부 적용과
`/api/v1/admin/size-chart-drafts/**`를 소유한다. operations-service의 `sizechartgeneration` 컨텍스트는 draft ID별 영구 등록 영수증,
`SIZE_CHART_GENERATION` JobHandler·AI 호출·확정 결과를 소유하고 기존 job 완료 알림을 재사용한다.
IMAGE 입력(플래그 `size-chart.draft.image-enabled`, 기본 닫힘)은 product가 관리 키 상품 이미지의 후보·확인·해시 재검증과
internal 이미지 바이트 읽기(`generation-images/{index}`)를 소유한다. 외부 주소는 내려받지 않는다.
양 서비스의 기능 전용 internal API와 허용 호출자는 `security-guide.md` §9-4, API·복구 계약은 [ai-size-chart-guide.md](ai-size-chart-guide.md)다.
본문 TEXT 후보(`GET …/size-chart/text-sources`)와 최대 10개 상품 일괄 제출(`POST /api/v1/admin/size-chart-drafts/batches`, #737)도 product가 소유한다 —
일괄 제출은 항목마다 단건 멱등 경로를 재사용하고 별도 job 을 만들지 않는다. 두 서비스 모두 무승인 이미지 AI 전송을 허용하지 않는다.

#359 AI 상품 초안은 product-service `productdraft` 가 초안 · 사실 · 이미지 키/ETag 고정 · 적용을, operations-service `productdraftgeneration` 이
`PRODUCT_DRAFT_GENERATE` JobHandler · product 입력/이미지 바이트 Feign · AI 호출(`ai.features.product-draft`) · 검증한 결과 JSON 을 소유한다(PR-2b-1).
PR-2b-2 에서 product 전용 등록 · 결과 조회 internal(`/internal/v1/product-draft-generation-jobs`)과 (draft ID, 회차 1~3) 영구 등록 영수증
(`operations.product_draft_generation_receipt`), 플래그 `operations.product-draft-generation.enabled`(기본 닫힘)를 더했다. product 연결은 PR-3 이다.
계약은 `api-design-guide.md` §2-14(product) · §7-3(operations)이다.

product-service의 `pagedocument`는 #74의 페이지 slug, 검증된 불변 문서 버전과 게시 이력을 소유한다.
메인 전시 데이터와 분리하며 상품·룩 참조는 각 담당 컨텍스트에서 확인한다. [페이지 문서 가이드](page-document-guide.md)를 따른다.
페이지에 귀속된 비공개 이미지 자산 원장(`product.page_document_asset`, #75)과 버전별 자산 참조(`product.page_document_version_asset`, #75)도 `pagedocument`가 소유한다.
현재 게시본이 참조하는 이미지의 익명 조회(`GET /api/v1/pages/{slug}/assets/{assetId}`)도 같은 컨텍스트다. 스키마 2 쓰기는 설정으로 닫혀 있다.

product-service는 전시 · 룩 공용 이미지 업로드(#508)와 메인 전시 영상 업로드(#796, MP4 · 100MiB) 발급/확정도 맡는다(`domainlayer/mediaupload`).
`/api/v1/admin/displays/image-uploads` · `/api/v1/admin/displays/video-uploads`(`CATALOG_MANAGE`)에서 storage-core를 통해 직접 PUT 서명과 검증된 공개 복사를 제공한다.
기존 전시 · 룩 저장은 공개 URL 계약을 유지한다. DB/참조 원장/파일 GC는 추가하지 않으며 보관과 운영 한계는
[display-media-upload-guide.md](display-media-upload-guide.md)를 따른다.
별도 어드민 멀티파트 경로(`/api/v1/admin/displays/multipart-uploads`, #1820)는 사용자 소유 세션과 quota를 관리하고 part 서명과 만료 Abort를 수행한다.
완료 객체는 비공개 격리 상태로 보관한다. 상품 서비스는 검사 요청과 일치하는 Worker 결과를 소비하고, 별도 비공개 승인본의 바이트를 검증한 뒤 세션에 승인 상태를 기록한다(#1946).
개발 설정과 API는 [대용량 멀티파트 안내](display-media-upload-guide.md#대용량-멀티파트-업로드-1820)를 따른다.

"골격" 은 실행·Eureka 등록·헬스 체크·Swagger 그룹까지 갖추고 도메인 코드는 없는 상태다 (`bootstrap-conventions.md`).
"Resource Server" 는 JWT 검증 · `/api/v1/admin/**` ADMIN 규칙 · 보안 오류 봉투가 걸려 있고 인가 스모크가 도는 상태다 (`security-guide.md` §5).
"서비스 간 인증" 은 `/internal/**` 이 서비스 토큰(1단계, 공용 HS256 비밀)으로만 열리고 인가 스모크가 그것을 보는 상태다 (`security-guide.md` §9).
"회원가입 · 내 정보" 는 고객 회원가입(`POST /api/v1/auth/sign-up`)과 내 정보 조회 · 수정(`/api/v1/members/me`)이 있는 상태다 (`api-design-guide.md` §2-4).
테이블은 `auth.member`(고객 · 관리자 한 테이블, `role` CUSTOMER / ADMIN — #4 결정 4)와 `auth.member_agreement`(동의 이력, 추가만 한다)다.
"로그인 · 토큰" 은 고객 로그인 · 토큰 재발급 · 로그아웃(`/api/v1/auth/login` · `/token/reissue` · `/logout`)이 있고
refresh 토큰을 Redis 에 지문으로 두고 회전 · 재사용 감지(30초 유예)하는 상태다 (`security-guide.md` §2-3). 로그인은 최초 로그인부터 30일이 절대 상한이다(#67).
"로그인 · 가입 시도 제한" 은 고객 로그인 · 관리자 로그인 · 회원가입을 같은 이메일(HMAC) 단위 고정 창(Redis)으로 세어 넘으면 429 `AUTH_040` · `AUTH_041` + `Retry-After` 를 내는 상태다
(기본 켬, 로그인 fail-closed · 가입 fail-open — `security-guide.md` §12).
"배송지 주소록" 은 내 배송지 목록 · 단건 · 추가 · 전체 교체 · 삭제 · 기본 지정(`/api/v1/members/me/shipping-addresses/**`)이 있는 상태다 (`api-design-guide.md` §2-4).
테이블은 `auth.shipping_address`(회원당 상한 20, 기본 배송지는 `default_member_id` 유니크 키로 최대 하나)다.
주문은 배송지 값을 요청에 실어 스냅숏으로 저장하므로 배송지 internal API 는 두지 않는다 — 필요해지면 #13 에서 연다 (`order-flow-guide.md` §4).
"관리자 계정" 은 초기 관리자 시드(환경변수 `ADMIN_SEED_*`, 기동 시 멱등) · 관리자 로그인(`POST /api/v1/auth/admin/login`, access 만) ·
어드민 회원 조회(`GET /api/v1/admin/members`, 마스킹 · `PageResponse`) · 관리자 감사 로그(`admin.audit` 로거 한 줄)가 있는 상태다 (`security-guide.md` §11).
가게 운영자 계정 추가 · 비활성화 · 본인 비밀번호 변경이 있다 (`POST /api/v1/admin/admins`, `PATCH /api/v1/admin/admins/{memberId}`, `PATCH /api/v1/admin/me/password`, #193).
운영자 목록 · 역할 변경 · 사용 여부 변경이 있다 (`GET /api/v1/admin/admins`, `PATCH /api/v1/admin/admins/{memberId}/role`, `PATCH /api/v1/admin/admins/{memberId}/status`, #236 PR-B1).
역할을 지정한 추가 · 역할 변경은 `auth.operator-roles.issuance-enabled`(기본 꺼짐)가 켜져야 받는다. 본문 없는 `PATCH /admins/{memberId}` 는 deprecated 이고 #237 뒤 지운다.
고객 이메일은 관리자로 올리지 않고, 마지막 활성 대표 관리자(ADMIN · OWNER)는 끄지 못한다. 관리자 감사는 로그 한 줄과 `auth.admin_audit_log` 에 함께 남고 `GET /api/v1/admin/audit-logs` 로 본다 (#192).
응답에는 마스킹한 `actorDisplayName` · `targetDisplayName` 을 붙인다 (#322). 감사 로그를 거를 관리자 선택용 경량 목록은 두지 않는다.
관리자 본인 OTP 상태 · 등록 시작 · 확인 · 해제 · 복구 코드 재발급이 있다 (`/api/v1/admin/me/otp/**`, #238 PR-A2). OTP 를 등록한 관리자는 로그인 2단계(`POST /api/v1/auth/admin/login/otp`, TOTP 또는 복구 코드)를 거쳐야 토큰을 받는다 (#238 PR-B). 동료 OTP 복구는 행위자의 재인증 뒤 대상 자격을 새 ID·비밀·복구 코드로 교체한다 (`POST /api/v1/admin/admins/{memberId}/otp/recovery`, PR-C).
운영자 분실 비밀번호 재설정(#589)은 대표의 발송 요청·익명 일회용 사용 API와 auth 전용 SMTP 어댑터를 소유한다.
Redis 지문 grant·시도 제한과 DB 비밀번호 변경/컷오프를 묶는다. 메일 발송 범용 API는 제공하지 않는다.
고객 비밀번호 재설정(#1879)은 링크 요청·사용 공개 API다. 같은 SMTP 접속 정보를 쓰지만 grant 키·플래그는 운영자와 나누고, 성공하면 그 회원의 refresh를 모두 폐기한다(기본 꺼짐).
회원 탈퇴(#884)는 미리보기와 실행(`GET` · `POST /api/v1/members/me/withdrawal`)이 있다. 실행은 `AUTH_WITHDRAWAL_ENABLED`(기본 꺼짐)가 켜져야 받고, 회원 행을 익명화하고 배송지·소셜 연결을 지운 뒤
이벤트 `auth.member-withdrawn` 을 낸다. 다른 서비스의 회원 데이터는 그 서비스가 이벤트를 받아 정리한다 — 장바구니 #1926, 재입고 신청 #1927, 열린 상담 종료 #1932 (`member-withdrawal-evidence.md`).
서비스 간 회원 표시 이름은 `GET /internal/v1/member-display-names`(마스킹된 이름만, 허용 호출자 delivery-service)다.
보관 기간(기본 2년, 하한 1년)이 지난 행은 auth-service 스케줄러가 Snowflake 아이디 범위로 지운다 (#286, `security-guide.md` §11-4).
"카탈로그 조회" 는 고객 카테고리 트리 · 상품 목록 · 상품 상세(`/api/v1/categories` · `/api/v1/products/**`)와 서비스 간 SKU 벌크 조회(`/internal/v1/skus`)가 있는 상태다.
상품은 프리오더 여부 · 발송 예정일(`product.preorder` · `expected_ship_date`)을, 상품 미디어는 영상(`ImageType.VIDEO` + `poster_url`)을 가진다 — 플래그 `store.features.preorder` ·
`store.features.product-video`(기본 꺼짐, local · dev 켬)로 응답에서 숨긴다 (#61, `api-design-guide.md` §2-7). 입력은 어드민 상품 쓰기(#9)에서 연다. "재고" 는 SKU 재고 · 어드민 재고 조회 · 조정 · 조정 이력(`/api/v1/admin/stocks/**`, #10 · #86) · 서비스 간 재고 선점 · 확정 · 해제(`/internal/v1/stock-reservations/**`) · 결제 후 취소 · 반품 재고 복원(`/internal/v1/stock-restorations`, 클레임당 1회, #85) · 선점 만료 스케줄러가 있는 상태다 (`order-flow-guide.md` §3).
"어드민 카테고리 관리" 는 숨김 포함 트리 조회 · 생성 · 수정(이동 포함) · 삭제(`/api/v1/admin/categories/**`)가 있는 상태다 — 깊이 3단계 · 순환 금지, 하위나 연결 상품이 있으면 삭제 409 (`api-design-guide.md` §2-5).
"어드민 상품 목록" 은 숨김 포함 상품 페이지 목록(`GET /api/v1/admin/products` — 상품명 · 카테고리(하위 포함) · 판매 상태 · 노출 · 재고 반영 판매 가능 상태 조건,
최신순 · 이름순)이 있는 상태다 (`api-design-guide.md` §2-6). 상품 soft delete · 옵션 은퇴 · 낙관적 락 버전 · 등록자 컬럼과 그 조회 규칙(삭제 상품은 고객 · 어드민 목록에서 빠지고
서비스 간 SKU 조회에는 판매 불가로 남는다)이 있다. 상품 삭제 API(`DELETE /api/v1/admin/products/{productId}`)는 `AdminAuthority.CATALOG_MANAGE` 이며 이미 삭제된 상품도 200이다.
읽은 버전과 merge 시점이 충돌하면 409 `PRODUCT_010`이며 자식·재고·기존 선점은 유지한다. 옵션 은퇴 쓰기는 `POST /option-retirements`(#9 PR-C2)다 (`api-design-guide.md` §2-13). 어드민 상품 상세(`GET /api/v1/admin/products/{productId}`)는 숨김 · 은퇴 옵션 · 판매 종료 SKU 와 저장된 설정을 포함하며 삭제 상품은 404 다.
재고 · 원가는 기존 별도 API 로 조회한다. 상품 등록(E1)·이미지 업로드 발급(F1)·등록 시 첨부(F2)·정지 이미지 전체 편집(F3)·상품 삭제와 기본 정보/상태·카테고리·가격 수정이 구현됐다. 정지 이미지 편집은 VIDEO와 기존 객체 속성을 보존하고 신규 복사만 트랜잭션 밖에서 수행한다. 기존 옵션 이름·노출 순서 편집은 `/options`, 기존 SKU 필드 편집은 `/skus`, 맞춤 제작 설정(사용 여부 · 안내 · 소요일 · 입력 항목) 전체 교체는 `/custom-order` API로 제공하고 등록 본문도 `customOrder` 를 받는다(#9 PR-B). 옵션 값 · 새 조합 SKU 추가는 `POST /skus`(#9 PR-C1)이고, 옵션 · 값 은퇴는 `POST /option-retirements`(#9 PR-C2)다. 새 옵션 그룹 추가 · 은퇴 되돌리기는 v1 에 없다. 상세 콘텐츠 블록(제작 공정 · 소재 · 체형별 착용 정보, 상품당 0~10개) 전체 교체는 `PUT /content-blocks` 이고 고객 · 어드민 상세의 `contentBlocks` 로 읽는다. 블록 이미지는 이 상품의 갤러리 이미지를 가리키며 정지 이미지 편집이 갤러리에서 빠진 이미지의 참조를 함께 지운다(`product_content_block` · `product_content_block_image`, #810). 기준통화 밖의 추가 통화 가격(상품 판매가 · 정가 + SKU 추가금) 조회 · 병합 편집은 `GET` · `PATCH /currency-prices`(#20 B2, 플래그 `additional-currency-pricing.admin-edit-enabled` 기본 꺼짐 — `usd-pricing-guide.md` §7-2)이다. 고객 상품 상세 · 목록은 `?currency=` 로 그 통화 가격을 읽는다(#20 C1 · C2a, `store.selectable-currencies` 기본 꺼짐 · 조회 전용 — 목록은 그 통화로 파는 상품만). 고객 전시 · 룩(C2b)도 같은 설정 뒤에서 `?currency=`로 상품 카드를 읽는다. internal 명시 통화(D)는 후속 범위다.
옵션 그룹·값의 ko/en 이름은 기존 `/options`에서 편집한다(#20). 영문명 미지정/null은 보존하고 빈 값은 삭제하며 어드민 상세는 저장된 두 언어를 반환한다.
고객 상세의 옵션 이름은 기존 locale 정책으로 en을 선택하고 누락 번역은 필드별 한국어로 대체한다. 공개 원문 필드·SKU 조합·재고와 internal 한국어 이름은 유지한다.
SKU 는 해외 배송비 · 통관용 배송 무게 · HS 코드(둘 다 nullable)를 가지고 서비스 간 SKU 벌크 조회가 그대로 내린다 — 해외 주문 거절은 order-service 몫이다 (#80, `order-flow-guide.md` §2-2).
"국내 배송비 정책" 은 고객 정책 안내(`/api/v1/shipping-fees/policy`) · 어드민 정책 조회·전체 교체(`/api/v1/admin/shipping-policies/domestic`) · 서비스 간 배송비 견적(`/internal/v1/shipping-fees/quotes`)이 있는 상태다.
"국내 배송비 정책 교체 이력" 은 교체가 성공할 때 같은 트랜잭션에서 교체 전 · 후 값 · 관리자 · 시각을 `delivery.shipping_policy_history`(+ `shipping_policy_history_area`)에 남기고
어드민이 최신순 페이지로 조회(`GET /api/v1/admin/shipping-policies/domestic/histories`)하는 상태다 (`api-design-guide.md` §6-2).
항목의 `adminDisplayName` 은 auth-service 표시 이름 벌크 조회로 페이지당 한 번 붙인다 (#322). 해외 정책 이력은 아직 없다.
"해외 배송비" 는 고객 해외 정책 안내(`/api/v1/shipping-fees/international-policy`) · 어드민 해외 정책 조회·전체 교체(`/api/v1/admin/shipping-policies/international`)가 있고, 같은 견적 API 가 KR 외 국가를 국가 그룹 · 무게 구간으로 계산하는 상태다. `store.features.international-shipping` 이 꺼지면(기본값) 고객 안내는 null, KR 외 견적은 `DELIVERY_002` 다(본문 검증 `118` · `119` · `120` 이 플래그 확인보다 먼저다). 견적 무게는 SKU 무게(#80) × 수량 합을 order-service 가 보내고(#13), 통관 신고 금액은 송장 · 출고(#18)다.
"송장" 은 어드민 송장 일괄 등록(`POST /api/v1/admin/deliveries`, 1~20건 · 요청 처리 마감 8초 · 건별 결과)과 order-service 출고 반영(Feign, 서킷 `order-service`)이 있는 상태다 (#18 PR-B1) —
`delivery.shipment`(주문당 1건 · `order_synced` · `completion_pending` · `previous_status`) · `delivery.shipment_status_history`(사유 포함) 에 남는다.
배송 상태 변경(`PATCH /api/v1/admin/deliveries/{deliveryId}/status` — `IN_TRANSIT` 은 delivery 안, `DELIVERED` 는 order 배송 완료 반영) · 어드민 송장 상세(`GET .../{deliveryId}`) ·
목록(`GET /api/v1/admin/deliveries?orderId=&status=&synced=`) · 고객 배송 조회(`GET /api/v1/deliveries?orderId=`, 송장 회원 스냅숏으로 로컬 소유 판정)가 있다 (#18 PR-B2). 택배사 추적은 후속 이슈다
(`order-flow-guide.md` §4, `api-design-guide.md` §2-19).
"출고 묶음(피킹 · 포장 검수)"은 어드민 생성·상세·주문별 검수·닫기·담긴 묶음 조회(holdings)·피킹 리스트 CSV 다운로드 API(`/api/v1/admin/deliveries/picking-batches/**`,
`api-design-guide.md` §2-20)를 제공한다. 요청 주문 1~20건을 order 피킹 스냅숏(Feign, 서킷 `order-service` 공유)으로 판정해
상품 준비 중 · 국내 · 일반 상품 주문만 묶음에 담고 나머지는 제외 사유와 함께 남긴다. 주문 하나는 열린 묶음 하나에만 담긴다(`picking_order.open_order_id` 유일 키,
이미 담긴 주문은 `IN_ANOTHER_BATCH` 제외, 닫으면 점유를 풀고 검수는 막는다, #742) — `delivery.picking_batch`(낙관적 락 · 검수 수 · 닫은 시각 `closed_at`) ·
`picking_order`(대상 · 제외 사유 · 점유) · `picking_item`(대상 주문의 상품 옵션별 수량) · `picking_check`(검수 기록, append-only).
**검수 완료는 출고가 아니다** — 주문 상태 · 송장 · 재고를 바꾸지 않고 출고는 송장 등록이 그때의 주문 상태로 판정한다.
"장바구니" 는 회원 장바구니(`/api/v1/carts/me/**` — 조회 · 담기 · 수량 변경 · 삭제 · 로컬 장바구니 병합)가 있고, 가격 · 판매 상태를 product-service SKU 벌크 조회(Feign, 서비스 토큰 · 서킷)로 매번 읽는 상태다. 정책은 `order-flow-guide.md` §2-1.

operations-service는 상품 상세 조회를 수집하고 일별·기간별 조회수를 제공한다 ([방문 분석](visit-analytics.md), #226).

operations-service의 `salesreport` 컨텍스트는 `SALES_DAILY_AGGREGATE` 작업으로 매장 시간대 하루 단위 매출 요약(`sales_daily_summary` · `sales_daily_product` · `sales_daily_payment_method`)을 쌓는다 — order 결제 승인 코호트 · payment 정상 승인 · product 대표 카테고리를 날짜마다 읽어 그 날짜를 통째 교체한다. 플래그 `operations.sales-report.enabled` 기본 OFF, 플래너 기본 미등록. 정의는 [매출 리포트](sales-report.md) (#220 PR3a).
같은 컨텍스트의 `SALES_REPORT` 작업은 그 일별 요약만 합산해 일간 · 주간 · 월간 리포트를 `sales_report` 에 이력으로 남기고(원천 재호출 없음), 어드민 API
`POST · GET /api/v1/admin/reports/sales` · `GET /api/v1/admin/reports/sales/{reportId}` 로 요청 · 목록 · 상세를 낸다. 정기 생성분만 대표 관리자에게 `REPORT_READY` 알림을 남긴다.
같은 플래그를 따르고 정기 생성은 기본 OFF 인 날짜 고정 스케줄러(`operations.sales-report.schedule`, 플래너 `SALES_REPORT` 항목과 함께 쓰면 기동 실패)로 등록하며, 게이트웨이 라우트는 `ServiceRoute.OPERATIONS` 의 `/api/v1/admin/reports/**` 다 (#220 PR3b, `sales-report.md` §7).

## 2. 서비스 간 호출 (동기, Feign)

| 호출하는 쪽 | 대상 | 용도 |
|-------------|------|------|
| order-service | product-service | SKU 가격·판매 상태·무게·HS 코드 벌크 조회, 재고 단일 선점 (#13 C2b). C3는 같은 orderId로 복구하며 자동 재시도·보상 해제하지 않는다. 만료는 `order-expired` outbox → Kafka → product 컨슈머로 선점을 해제한다 (#96·#309). 결제 반영 전 선점 확정(`POST /internal/v1/stock-reservations/{id}/confirmation`) · 해제 · 만료 뒤 같은 orderId 재선점 → 즉시 확정(#308 PR-B1 `OrderStockProcessor#confirmOrReReserve`, 컨슈머 연결은 PR-B2, `order-flow-guide.md` §3-4). 결제 후 복원 호출은 #308 PR-C · #16 |
| order-service | delivery-service | 배송비 견적(`POST /internal/v1/shipping-fees/quotes` — 주문서 미리보기 · 주문 생성, #13). 업무 거절 `DELIVERY_001/002/003/011` 만 `ORDER_012~015` 로 번역하고 나머지 실패는 503 `ORDER_011`. 해외 주문에 무게 · HS 미입력 SKU 가 있으면 실제 견적 대신 같은 엔드포인트로 배송 가능 국가 확인용 견적(총 무게 1g)을 부른다 (`order-flow-guide.md` §2-3) |
| order-service | payment-service | 결제 승인 재조회(`GET /internal/v1/payments/{paymentId}`, #308) — `payment-approved` 이벤트는 서명이 없어 컨슈머가 상태 · 금액 · 통화 · 주문 · 회원을 다시 확인한다. 같은 조회의 `partialCancelable` 로 고객 일부 취소 접수 · 환불 미리보기가 결제수단을 판정한다(#684 — 요청마다 한 번 · 트랜잭션 밖, 실패 503 `ORDER_035`, 주문 상세는 부르지 않는다). 받는 API 는 #308 PR-A2, 호출 구현은 PR-B1(`PaymentClient` · `PaymentQueryPort`, 서킷 `payment-service`, 404 `PAYMENT_001` = 없는 결제, `payment-guide.md` §6). 결제 후 취소 클레임 환불 실행(`POST /internal/v1/payments/{paymentId}/cancellations`, `Idempotency-Key` = 클레임 아이디, #16 PR-2) — 고객 취소 요청 직후와 재시도 스케줄러(`ClaimCancellationRetryScheduler`)가 클레임에 저장된 결제 아이디 · 환불액만 보낸다. `paymentCancelClient` · 서킷 `payment-cancellation`(조회와 분리) · read timeout 10초. 200 → 환불 확정, `PAYMENT_016/017/019/001` · 400 `PAYMENT_1xx` → 종결 거절(REFUND_FAILED), 그 밖(`PAYMENT_018` · 타임아웃 · 5xx · 서킷 · 인증 설정) → 미확정 재시도(`payment-guide.md` §8, `order-flow-guide.md` §5). 환불 실패 클레임 거절 전 무환불 판정 · 봉인(`POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/void`, #691) — 받는 API 는 #691 PR 1b, 호출 기반(같은 `PaymentCancelClient` · 서킷 `payment-cancellation-void`)은 #17 A4 PR-1, 호출부는 PR-2 의 대표 취소 거절 (`POST /api/v1/admin/claims/{claimId}/cancellation-rejection`, `ClaimCancellationVoidProcessor` — 어드민 동작 1회당 1회, 트랜잭션 밖, 상세 조회 · 스케줄러는 부르지 않음). 200 `outcome` 이 `NO_REFUND_CONFIRMED` 일 때만 거절한다(`payment-guide.md` §8-1, `order-flow-guide.md` §5 "결제 후 취소 거절"). 배포는 #691 payment 먼저다. 수동 환불 확정 전 외부 확인 환불 기록(`POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/external-refund`, 본문 `channel` = `PG` · `OFF_PG`, #693) — 받는 API 는 #693 PR B, 호출 계층(같은 `PaymentCancelClient` · `PaymentCancelPort#recordExternalRefund` · 서킷 `payment-cancellation-external-refund`)은 #693 PR-1, 호출부는 PR-2 의 대표 수동 환불 확정(`POST /api/v1/admin/claims/{claimId}/refund-confirmation`, `ClaimRefundConfirmationPaymentProcessor` — 자격 확인 tx1 뒤 어드민 동작 1회당 1회, 트랜잭션 밖, 상세 조회 · 스케줄러는 부르지 않음, payment 먼저 → order 커밋, outbox 없음). 200 `outcome` 이 `RECORDED` · `ALREADY_REFUNDED` 일 때만 확정하고 그 밖은 409 `ORDER_062` · 503 `ORDER_063` 다(`payment-guide.md` §8, `order-flow-guide.md` §5 "수동 환불 확정"). 배포는 #719 · #721 payment 먼저다. 대조 불가 결제의 수동 무환불 봉인(`POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/manual-no-refund`, #795) — 받는 API 는 #1071, 호출 계층(같은 `PaymentCancelClient` · `PaymentCancelPort#confirmNoRefundManually` · 서킷 `payment-cancellation-void` 공유)은 #795 PR-A, 호출부는 PR-B 의 대표 "환불 없음" 수동 확정(`POST /api/v1/admin/claims/{claimId}/no-refund-confirmation`, `ClaimManualNoRefundProcessor` — 플래그 `order.claim.manual-no-refund.enabled`(기본 꺼짐) 뒤 자격 확인 tx1 다음 어드민 동작 1회당 1회, 트랜잭션 밖, 상세 조회 · 스케줄러는 부르지 않음, `Idempotency-Key` 없음 · 같은 대표 · 같은 메모 재요청으로 수렴)이다. `CONFIRMED`(`NO_REFUND_CONFIRMED` · `sealed=true` · `MANUAL_CONFIRMATION`)일 때만 거절하고 그 밖은 409 `ORDER_052` · `079`, 503 `ORDER_080` 이다(`manual-no-refund-seal.md`, `order-flow-guide.md` §5 "'환불 없음' 수동 확정"). 배포는 #1071 payment 근거 DDL 먼저다(`deploy-guide.md`). 수동 환불 대사 후보 조회(`GET /internal/v1/manual-refund-reconciliations/candidates`, #910)도 payment가 제공한다. order는 주기 수집에서 이 후보를 읽고 관측을 저장한다(#910 B). 수집 기본값은 OFF다. |
| payment-service | order-service | 결제 준비 시 주문 요약 조회(`GET /internal/v1/orders/{orderId}/payment-summary?memberId=`, #14 — 서버 총액 · 주문명 · 상태 · 결제 기한, `order-flow-guide.md` §2-5). 저장된 최초 반영 결과 조회 원천 API(`GET /internal/v1/order-payments/{paymentId}`, #308 C1a; 호출자 연동은 후속). 결제 완료 반영은 `payment-approved` 이벤트 → order 컨슈머(#308, `payment-guide.md` §6) |
| delivery-service | order-service | 송장 등록 시 출고 반영(`POST /internal/v1/orders/{orderId}/shipment` — `PREPARING → SHIPPING`, `shipped_at`), 배송 완료 반영(`POST /internal/v1/orders/{orderId}/delivery-completion` — `SHIPPING → DELIVERED`, `delivered_at`). 둘 다 멱등이고 응답 `memberId` · `countryCode` 를 송장에 스냅숏한다 (#18, `order-flow-guide.md` §4 · `api-design-guide.md` §2-18). 404 · 409 `ORDER_020` · 400 시각이면 등록은 대기 송장을 지우고 배송 완료는 송장을 직전 상태로 되돌린다. `ORDER_025` · 타임아웃 · 5xx 면 남겨(등록 `order_synced=false` · 완료 `completion_pending=true`) 같은 요청 재시도로 수렴한다(자동 재전송 없음). order 쪽 받는 API 는 #18 PR-A, delivery 출고 호출은 PR-B1(`OrderShipmentClient` · 서킷 `order-service` · read timeout 3초), 배송 완료 호출은 PR-B2(같은 클라이언트 · 서킷). order → delivery 역방향 호출은 두지 않는다 — 어드민 수동 배송 완료로 갈라진 송장은 운영자가 배송 완료를 보내 맞춘다. 해외 출고 통관 품목(주문 항목 스냅숏) 조회는 후속 이슈. 피킹 묶음 생성 시 주문 스냅숏 벌크 조회(`GET /internal/v1/orders/picking-snapshots?orderIds=`, #363 — 최대 20건, 상태 · 국가 코드 · 항목 SKU · 수량 · 제작 여부만, 개인정보 없음, 없는 주문은 결과에서 빠지고 대상 판정은 delivery 가 한다) |
| delivery-service | product-service | 단건 포장 검수의 바코드 → SKU 벌크 조회(`POST /internal/v1/skus/barcodes/resolve`, #741). `SERVICE_delivery-service`만 호출하며 등록된 바코드만 반환한다. 조회 장애는 503 `DELIVERY_039`로 응답하고 검수 이력을 저장하지 않는다. |
| delivery-service | auth-service | 회원 표시 이름 벌크 조회(`GET /internal/v1/member-display-names`, #322). 배송비 정책 이력 한 페이지의 관리자 아이디를 한 번에 보낸다. 응답은 마스킹된 이름만이고 원문은 없다. 실패는 503 `DELIVERY_013` |
| product-service | operations-service | 재주문 설명 작업 등록(`POST /internal/v1/reorder-explanations`, #815). `SERVICE_product-service`만 호출한다. 동일 운영자·SKU·추천 세대의 영수증은 종료 후에도 같은 작업 ID를 반환한다. 결과 벌크 조회(`POST /internal/v1/reorder-explanations/results`)는 요청자의 성공 설명만 반환한다. 실행 설정은 기본 OFF이며, 설명을 조회하지 못해도 기존 추천 목록을 반환한다. |
| support-service | operations-service | 게시 FAQ(`support-faq`)와 공개 상품 답변(`support-catalog`)의 AI 사용량 예약·정산(`POST /internal/v1/ai-usage/reservations`, `POST /internal/v1/ai-usage/reservations/{callId}/settlement`, #222). operations가 서비스 토큰의 support-service 소유와 기능 허용 목록을 확인한다. |
| support-service | operations-service | 상담 일별 집계용 AI 토큰·비용 원장 입력(`GET /internal/v1/ai-usage/support-faq/daily-costs`, #472). support-service만 허용하며 원장 호출일과 예산 시간대, 관측 시각을 반환한다. support는 일별 재집계에서 벌크 조회(`POST /internal/v1/ai-usage/support-faq/daily-costs/query`)로 얻은 비용 관측을 저장한다. 어드민은 저장 관측을 재생하고 비용이 저장되지 않은 날짜만 각 컷오프로 한 번에 조회한다. 비용 원장 장애는 상담 지표와 별도로 표시한다. |
| support-service | operations-service | 상담 AI 응답 실패율 원천(`GET /internal/v1/ai-usage/support-faq/daily-failures`, #472). support-service만 허용하며 끝난 호출일의 분류별 건수를 0 포함 모든 날짜로 반환한다. support 어드민 일별 지표가 조회 시점에 끝난 날만 한 번 읽어 `aiResponse`로 표시하고 저장하지 않는다. 원장 장애·계약 위반은 해당 칸만 `UNAVAILABLE`이다. |
| support-service | auth-service | 상담 배정 자격 조회(`GET /internal/v1/support-assignment-eligibility/{memberId}`, #790). 활성 운영자의 CS_MANAGE 보유 여부만 반환한다. 허용 호출자는 support-service, 조회 실패는 503 SUPPORT_503이다. |
| support-service | order-service | 상담 배송 조회의 첫 단계(`GET /internal/v1/orders/{orderId}/support-shipment-status?memberId=`, #222). 상담 소유 회원이 소유한 주문의 상태 하나를 반환한다. 타인 주문과 없는 주문은 모두 `200 + null`이다. |
| support-service | delivery-service | 본인 주문의 출고·배송 상태 조회(`GET /internal/v1/shipments/{orderId}/support-status?memberId=`, #222). 주문 소유를 확인하고 같은 회원으로 송장 소유를 다시 확인한다. 출고 미반영·타인·송장 없음은 모두 `200 + null`이다. 주문 반영 대기 중인 배송 완료는 고객 배송 조회와 같이 배송 중으로 보인다. |
| auth-service | order-service | **연결됨(BE-3a · BE-3b)** — 회원 탈퇴 가능 여부 미리보기(`GET /api/v1/members/me/withdrawal`)와 실행(`POST` 같은 경로, 기본 꺼짐)이 주문 · 클레임 상태 관측(`GET /internal/v1/members/{memberId}/order-observation`, #884 BE-2)을 요청마다 한 번 부른다. 활성 고객 확인(DB, 실행은 본인 재확인까지) 뒤 트랜잭션 밖에서만 부른다. `MemberOrderObservationClient`(서비스 토큰, `contextId` `memberOrderObservationClient`, 연결 1초 · 응답 3초) · 서킷 `order-service`(4xx `ignore-exceptions`). 응답은 상태별 건수 · 관측 시각뿐이고 판정은 auth `withdrawal` 컨텍스트가 한다(fail-closed). 타임아웃 · 연결 실패 · 서킷 오픈 · 5xx(`ORDER_071` 포함) · 모든 4xx · 실패 봉투 · 계약 위반(완결 목록 누락 등)은 503 `AUTH_065`이며 0건으로 바꾸지 않는다. Payment 원장은 아직 보지 않는다(`member-withdrawal-evidence.md`). |
| operations-service | support-service | 장기 미수락 상담 관측(`GET /internal/v1/support/handoff-observations?minWaitMinutes=&size=&afterHandoffRequestedAt=&afterConversationId=`, 계약 #471 PR-2a · 호출 PR-2b). `SERVICE_operations-service`만 허용하는 읽기 전용이며 영업시간 판정(`OPEN` · `CLOSED` · `NOT_CONFIGURED`)과 오래 기다린 대기 대화 아이디 · 이관 요청 시각 · 대기 시작점만 반환한다. keyset 페이지라 호출자는 `hasMore=false` 까지 직전 마지막 item 을 커서로 이어 읽는다. 소비자 `CsHandoffWaitingObservationClient`(contextId 같은 이름, 서킷 `support-service` — operations 의 support 호출 전용, 응답 계약 검증은 서킷 밖)가 상담 장기 미수락 재알림 스케줄러에서 `hasMore=false` 또는 `max-pages` 까지 읽는다. 스케줄러는 `OPERATIONS_CS_HANDOFF_ALERT_ENABLED` · `OPERATIONS_CS_HANDOFF_REMINDER_ENABLED` 둘 다 켜야 돈다(기본 OFF). 판정 · 알림은 operations, 대기 사실은 support 소유([계약](support-conversation-guide.md#장기-미수락-관측-internal-api-471), [재알림](support-conversation-guide.md#장기-미수락-재알림--operations-471-pr-2b)) |
| operations-service | support-service | 상담 품질 일별 스냅숏 재집계(`POST /internal/v1/support/metrics/daily-rebuilds`, 계약 #1811 · 호출 #1783). `SERVICE_operations-service`만 호출한다. 기본 OFF인 `SUPPORT_DAILY_QUALITY_REBUILD` 작업이 서울 달력의 기준일과 계획 컷오프를 고정해 보내며, 스냅숏의 저장과 최신 컷오프 보호는 support가 맡는다. 설정은 [일별 재집계 스케줄](support-conversation-guide.md#operations-일별-재집계-스케줄-1783)을 따른다. |
| operations-service | auth-service | 시스템 알림 수신자 ID keyset 조회(`GET /internal/v1/admin-notification-recipients`, #477 A1). auth가 활성 대표 관리자(ADMIN · OWNER, #236) 판정을 소유하고 ID만 숫자 오름차순으로 최대 100개 반환한다. 허용 호출자는 operations 하나다. CS 이관 알림만 모든 페이지에 `authority=CS_READ`를 붙이며, 권한 조건은 기존 활성 대표 관리자 집합 안에서 적용한다 (#860) |
| operations-service | auth-service | 업무 할 일 알림 수신자 ID keyset 조회(`GET /internal/v1/operator-notification-recipients?authority=`, #224). 활성 운영자(ADMIN · OWNER · MANAGER · STAFF) 중 역할 권한에 `authority` 가 있는 운영자 ID 만 숫자 오름차순으로 최대 100개 반환한다. 허용 호출자는 operations 하나다. 시스템 경보는 위 대표 전용 조회를 그대로 쓴다. 운영 비서 미출고 탐지(#224, 기본 OFF)가 스캔마다 `authority=FULFILLMENT_READ`, 미처리 반품 탐지(#224 P2, 기본 OFF)가 `authority=ORDER_READ` 로 keyset 순회해 최대 1,000명을 읽는다. 실패 · 비정상 페이지는 `NOTIFICATION_050` 이고 그 스캔은 탐지 결과만 저장하고 알림을 다음 주기로 미룬다([anomaly-notifications.md](anomaly-notifications.md) "운영자 권한별 수신자 · 수신자별 요약 알림"). |
| operations-service | delivery-service | 운영자 온보딩 업무 사실 — 국내 배송비 정책 저장 여부 · 운영자별 최초 저장 시각(`GET /internal/v1/onboarding-facts/shipping-policy`, #357). memberId 는 operations 가 access 토큰으로 확인한 운영자. 호출 구현 #357 PR-B2 (`ShippingPolicyFactClient`, 서킷 `delivery-service`) — 장애면 그 업무만 `UNAVAILABLE`, 조회는 200 |
| operations-service | product-service | 운영자 온보딩 상품 등록 사실 — 구매 가능 상품 존재 여부 · 운영자별 미삭제 상품 최초 등록 시각(`GET /internal/v1/onboarding-facts/product-registration`, #402). `ProductRegistrationFactClient`, 서킷 `product-service` — 장애면 상품 업무만 `UNAVAILABLE`, 조회는 200. 등록자 기록을 쓰는 상품 등록 API는 #9 의존 |
| operations-service | product-service | 시점 원가 일괄 조회(`POST /internal/v1/sku-costs/query`, #361 PR-B) — 공헌이익 스냅숏이 (SKU, 결제 승인 시각) 쌍을 마이크로초 기준으로 중복 제거해 100개씩 보낸다. 없는 SKU 는 빠지고 원가 미입력은 빈 costs 다(#362 C2). |
| operations-service | order-service | 공헌이익 주문 원천(`GET /internal/v1/orders/sales-lines`, #362 B). 승인 주문·원 라인·확정 환불 및 재입고 근거 상태를 페이지로 제공한다. operations 호출 구현은 있으나 페이지마다 읽기 시점이 달라 리포트 작업은 쓰지 않고 아래 단일 관측을 쓴다. |
| operations-service | order-service | 단일 공헌이익 주문 관측(`POST /internal/v1/orders/contribution-cohort-observations/query`, #362). 전체 PAID와 기대 승인별 최초 주문 판정을 한 읽기 스냅숏에서 각각 1,000건까지 반환한다. 공헌이익 리포트 작업이 완결된 결과를 작업마다 한 번 고정해 재시도에 다시 쓴다. 상류 마감과 확정 제외는 후속 계약이다. |
| operations-service | order-service | 미처리 반품 검토 후보(`GET /internal/v1/claims/unresolved-return-review-candidates`, #224 P2 연결). 접수 시각 범위의 미처리 반품 상태 · 시각 · 시도 근거를 최대 50건 읽기 전용으로 제공한다. 운영 비서 미처리 반품 탐지 스캔이 기본 OFF 게이트(`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` · `OPERATIONS_ASSISTANT_UNRESOLVED_RETURN_ENABLED`)를 켜면 인스턴스마다 10분 간격으로 접수 시각 창을 50건씩 최대 10쪽 읽는다(`unresolvedReturnSourceClient`, 서킷 `order-unresolved-returns`). 접수 48시간 · 승인 뒤 24시간 · 종결 실패 즉시 기준으로 탐지 결과 · `ORDER_READ` 운영자별 요약 알림(건수만)만 남기고 클레임 상태는 바꾸지 않는다. 실패하면 반품 탐지 결과를 그대로 두고 스캔 사유만 남긴다([operations-assistant.md](operations-assistant.md) "미처리 반품 탐지"). |
| operations-service | order-service | 반복 취소 회원(`GET /internal/v1/claims/repeated-cancellation-members`, #224 P3-2a 원천 · P3-2 연결). 취소 클레임 접수 시각 범위(최대 31일)에서 결제 후 취소를 접수한 서로 다른 주문 수가 하한 이상인 회원 아이디 · 취소 주문 수 · 마지막 접수 시각을 회원 아이디 keyset 으로 최대 50명씩 읽기 전용으로 제공한다(거절 포함, 결제 전 취소 · 반품 제외). 고객 정보 · 주문 아이디 · 금액은 제공하지 않는다. 운영 비서 반복 취소 회원 탐지 스캔이 기본 OFF 게이트(`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` · `OPERATIONS_ASSISTANT_REPEATED_CANCELLATION_ENABLED`)를 켜면 인스턴스마다 10분 간격으로 30일 창 · 하한 3을 50명씩 최대 10쪽 읽는다(`repeatedCancellationSourceClient`, 서킷 `order-repeated-cancellations`, 연결 2초 · 읽기 7초 — order 는 쪽마다 취소 클레임 전체를 다시 집계하고 읽기 트랜잭션이 5초다). 탐지 결과 · `ORDER_READ` 운영자별 요약 알림(회원 수만)만 남기고 주문 · 클레임 · 회원 상태는 바꾸지 않는다. 회원 아이디는 로그 · 알림에 싣지 않는다. 실패하면 결과를 그대로 두고 스캔 사유만 남긴다([operations-assistant.md](operations-assistant.md) "반복 취소 회원"). |
| operations-service | order-service | 고액 주문 검토 후보(`GET /internal/v1/orders/high-value-review-candidates`, #224). 주문 생성 시각 범위(최대 31일)에서 결제 금액이 통화별 하한 이상인 출고 전 주문의 아이디 · 생성 시각을 주문 아이디 keyset 으로 최대 50건씩 읽기 전용으로 제공한다. 금액 · 회원 · 고객 정보는 제공하지 않는다. 운영 비서 고액 주문 탐지 스캔이 기본 OFF 게이트(`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` · `OPERATIONS_ASSISTANT_HIGH_VALUE_ORDER_ENABLED`)를 켜면 인스턴스마다 10분 간격으로 최대 10쪽 읽는다(`highValueOrderSourceClient`, 서킷 `order-high-value-orders`, 연결 2초 · 읽기 7초). 탐지 결과 · `ORDER_READ` 운영자별 요약 알림(건수만)만 남기고 주문 상태는 바꾸지 않는다. 실패하면 결과를 그대로 두고 스캔 사유만 남긴다([operations-assistant.md](operations-assistant.md) "고액 주문"). |
| operations-service | order-service | 같은 배송지 묶음(`GET /internal/v1/orders/shared-shipping-address-groups`, #224). 주문 생성 시각 범위(최대 31일)의 결제된 주문을 배송지로 묶어 서로 다른 회원이 하한(3~100) 이상인 묶음의 대표 주문 아이디 · 회원 수 · 마지막 주문 시각을 대표 주문 아이디 keyset 으로 최대 500건씩 읽기 전용으로 제공한다. 배송지 비교는 order DB 질의 안에서만 하고 배송지 · 받는 분 · 회원 아이디와 그 파생값은 제공하지 않는다. 운영 비서 같은 배송지 여러 계정 탐지 스캔이 기본 OFF 게이트(`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` · `OPERATIONS_ASSISTANT_SHARED_SHIPPING_ADDRESS_ENABLED`)를 켜면 인스턴스마다 10분 간격으로 30일 창 · 하한 3을 한 번(최대 500건) 읽는다(`sharedShippingAddressSourceClient`, 서킷 `order-shared-shipping-addresses`, 연결 2초 · 읽기 7초 — order 는 부를 때마다 창 안 주문 전체를 묶고 읽기 트랜잭션이 5초다). 탐지 결과 · `ORDER_READ` 운영자별 요약 알림(건수만)만 남기고 주문 상태는 바꾸지 않는다. 실패하면 결과를 그대로 두고 스캔 사유만 남긴다([operations-assistant.md](operations-assistant.md) "같은 배송지 여러 계정"). |
| operations-service | order-service | 출고 지연 후보(`GET /internal/v1/orders/overdue-fulfillment-candidates`, #224 P1-3 연결). 운영 비서 미출고 탐지 스캔이 기본 OFF 게이트(`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` · `OPERATIONS_ASSISTANT_OVERDUE_FULFILLMENT_ENABLED`)를 켜면 인스턴스마다 10분 간격으로 승인 시각 창을 50건씩 최대 10쪽 읽는다(인스턴스 N개면 10분에 최대 N번 — 겹침만 ShedLock 으로 막는다)(`fulfillmentOrderSourceClient`, 서킷 `fulfillment-evidence-order`, 읽기 전용). 결과는 operations 의 탐지 결과 · `FULFILLMENT_READ` 운영자별 요약 알림(건수만)으로만 남고 주문 상태는 바꾸지 않는다. 실패하면 탐지 결과를 그대로 두고 스캔 사유만 남긴다([operations-assistant.md](operations-assistant.md) "업무 할 일 탐지 실행"). |
| operations-service | order-service | 장바구니 이탈 발송 직전 회차 판정(`POST /internal/v1/carts/abandonment-eligibility`, #230). `ABANDONED_CART` 예약 실행에서 동의가 있을 때만 단건 호출(`cartAbandonmentEligibilityClient`, 서킷 `order-cart-eligibility`). `false`면 `SKIPPED_CART_INACTIVE`, 실패·판정 누락은 발송 보류 후 작업 재시도. 회원 아이디·회차 UUID만 보낸다. |
| operations-service | product-service | 상품 대표 · 최상위 카테고리 벌크 조회(`GET /internal/v1/products/categories?ids=`, #220 PR2) — 리포트가 상품별 매출을 카테고리로 묶는다. 숨김 · 삭제 상품 포함, 없는 아이디 · 경로를 풀지 못한 상품은 빠진다. 호출 구현은 #220 후속 |
| operations-service | product-service | 스토어 상단 메뉴 게시 전 카테고리 존재 확인(`GET /internal/v1/products/categories/existing?ids=`, #599). `StoreNavigationCategoryClient`와 기존 `product-service` 서킷을 사용한다. |
| operations-service | product-service | 등록된 상품 본문의 외부 이미지 출처 조회 · 승인된 관리 이미지로 교체(`GET /internal/v1/products/{productId}/detail-image-sources` · `POST …/detail-image-replacement`, #678). 출처 조회는 작업 `CAFE24_DETAIL_IMAGE_TRANSFER`와 `CAFE24_DETAIL_IMAGE_APPLY`가 시도마다 한 번 부른다(`Cafe24DetailImageSourceClient`, 읽기 10초, 서킷 `product-service`). 교체는 `CAFE24_DETAIL_IMAGE_APPLY`가 시도마다 한 번 부른다(`Cafe24DetailImageReplacementClient`, 읽기 100초, 서킷 `product-detail-image-replacement`). 두 서비스의 플래그 `operations.cafe24-detail-image.enabled` · `product-detail-image-migration.enabled` 는 기본 OFF다. 계약은 `api-design-guide.md` §1-3, 흐름은 `migration-guide.md` D5 |
| operations-service | product-service | 품절 임박 커서 조회(`GET /internal/v1/stocks/low`, #229 PR-2). operations-service만 허용하는 조회 기반이다. 소비자 `LowStockObservationClient`(contextId 같은 이름, 서킷 `product-service` 공유, 응답 계약 검증은 서킷 밖)와 점검 상태 저장은 #229 PR-3a, 스케줄러·활성화 게이트(`LOW_STOCK_ALERT_ENABLED`, 기본 OFF)는 PR-3b |
| operations-service | product-service | AI 상품 초안 생성 입력 · 이미지 바이트(`GET /internal/v1/product-drafts/{draftId}/generation-input` · `…/generation-images/{index}`, #359 PR-2a 계약). 생성 요청 때 고정한 관리 키 · ETag 로만 읽고 바뀌었으면 410 `PRODUCT_DRAFT_044`. 플래그 `product-draft.generation-enabled` 기본 닫힘. `PRODUCT_DRAFT_GENERATE` 작업(#359 PR-2b)이 시도마다 입력 1번 + 이미지 순번마다 1번(최대 8) 부른다. `ProductDraftGenerationInputClient`(contextId 같은 이름, 읽기 10초), 서킷 `product-service`. 4xx 는 재시도 불가 종결(410 `044` → `IMAGE_CHANGED`), 5xx · 서킷은 재시도 |
| product-service | operations-service | AI 상품 초안 생성 등록(`POST /internal/v1/product-draft-generation-jobs`) · 결과 조회(`GET /internal/v1/product-draft-generation-jobs/{jobId}/result`) (#359 등록 연결 B1, 결과 반영 B2). (draft ID, 회차 1~3) 영수증으로 재생하고 hash · 요청자 · 만료가 다르면 409 `PRODUCT_DRAFT_GENERATION_002`. product 는 초안 커밋 뒤 회차를 claim 해 등록하고 jobId 를 묶는다. 상품 초안 전용 서킷을 써 사이즈표 호출과 분리한다. 플래그 `operations.product-draft-generation.enabled` 기본 닫힘(신규 등록만 503). 계약은 `api-design-guide.md` §7-3 |
| operations-service | payment-service | PG 정산 수집 · 대사(`POST /internal/v1/settlements/reconcile`, 본문 매출일, #219). 받는 API 는 PR1(기능 플래그 기본 OFF), 호출은 PR2 의 `SETTLEMENT_RECONCILE` 작업(`settlementreconcile` 컨텍스트, 플래그 `operations.settlement-reconcile.enabled` 기본 OFF, 플래너 기본 미등록)이 어제부터 7일 전까지 날짜마다 1번 부른다 — 같은 매출일 재호출은 멱등이다. 409 `SETTLEMENT_002`(다른 실행이 진행 중 · 넘겨받음)는 끝난 것이 아니라 그 날짜만 미완료로 두고 재시도하며, 503 `003`(PG 수집 실패) · `004`(시간 초과) · 연결 실패 · 서킷 열림도 같다. 409 `001`(꺼짐) · 그 밖의 4xx 는 재시도 불가 종결이다. 날짜는 한 번에 하나씩 차례로(최신부터) 부른다. `SettlementReconcileClient`(contextId 같은 이름, connect 2초 · 읽기 15분 — 서버 최악 처리 시간 약 13분 이상 · 리스 15분 이하), 서킷 전용 `payment-settlement`(결제 관측 조회의 `payment-service` 서킷과 분리). 새 불일치가 있으면 어드민 알림(`SETTLEMENT_MISMATCH`)을 남긴다 |
| operations-service | payment-service | 결제 승인 참조 조회(`GET /internal/v1/payments/approved-cohort?from=&to=&currency=`, #1334, #362) — 공헌이익 리포트 작업이 승인 기간의 정상 승인 참조(주문 · 결제 아이디, 승인 시각, 통화) 전체를 위 단일 주문 관측 앞뒤로 두 번 읽어 대조한다. 한 페이지 500건이고 `next`를 `afterApprovedAt` · `afterPaymentId`로 돌려보낸다. 종료된 UTC 최대 31일, 1,000건까지이며 넘으면 리포트를 만들지 않는다. 결제키 · 회원 정보 없음. |
| operations-service | payment-service | 결제별 PG 수수료 · 확정 여부 벌크 조회(`GET /internal/v1/settlements/payment-fees?ids=`, #362 PR-A) — 공헌이익 리포트가 결제 아이디 100개씩 보내 결제별 순수수료(승인 · 취소 거래 수수료 합, 음수 가능)와 `CONFIRMED` · `PROVISIONAL` · `UNAVAILABLE` 을 받는다. 없는 결제는 빠지고, payment 정산 플래그가 꺼져 있으면 `settlementEnabled=false` · 빈 목록이다. 결제키 · 회원 정보 없음. #362 C2 스냅숏 조회가 사용한다. |
| operations-service | payment-service | 결과 미확정(UNKNOWN) 결제 후보(`GET /internal/v1/payment-observations/unknown-candidates?fromInclusive=&cutoffExclusive=&limit=`, payment PR #1785, #224 P3-1 PR-C 연결). 마지막 승인 요청 시작 시각 범위(최대 366일)의 UNKNOWN 결제 아이디 · 시각 · 고정 사유를 최대 50건 읽기 전용으로 제공한다. 운영 비서 결제 결과 미확정 탐지 스캔이 기본 OFF 게이트(`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` · `OPERATIONS_ASSISTANT_PAYMENT_UNKNOWN_STUCK_ENABLED`)를 켜면 인스턴스마다 10분 간격으로 90일 창을 50건씩 최대 10쪽 읽는다(`paymentUnknownSourceClient`, 서킷 `payment-unknown-candidates` — 결제 이상 알림의 `payment-service` 서킷과 분리, 연결 2초 · 읽기 3초). 수동 검토 즉시 · 그 밖은 승인 요청 뒤 1시간 기준으로 탐지 결과만 남기고(`SETTLEMENT_READ` 어드민 목록 전용, **알림 없음** — 결제 이상 알림과 중복 방지) 결제 상태는 바꾸지 않는다. 결제 아이디는 PG 주문번호와 같은 값이라 로그 · 알림에 싣지 않는다. 실패하면 결과를 그대로 두고 스캔 사유만 남긴다([operations-assistant.md](operations-assistant.md) "결제 UNKNOWN 장기 체류"). |
| operations-service | payment-service | 결제 승인 결과 집계(`GET /internal/v1/payment-observations/approval-outcomes?fromInclusive=&cutoffExclusive=`, #224). 마지막 승인 요청 시작 시각 범위(최대 24시간)의 통화별 실패 · 승인 주문 수와 마지막 실패 시도 시각을 읽기 전용으로 제공한다. 운영 비서 결제 실패 급증 탐지 스캔이 기본 OFF 게이트(`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` · `OPERATIONS_ASSISTANT_PAYMENT_FAILURE_SPIKE_ENABLED`)를 켜면 인스턴스마다 10분 간격으로 최근 1시간을 한 번 읽는다(`paymentApprovalOutcomeSourceClient`, 서킷 `payment-approval-outcomes`, 연결 2초 · 읽기 3초). 통화별로 실패 주문 10건 이상 · 실패율 50% 이상이면 탐지 결과를 남기고 대표 관리자(ADMIN · OWNER)에게 알린다. 결제 상태는 바꾸지 않고 PG 를 부르지 않는다. 실패하면 결과를 그대로 두고 스캔 사유만 남긴다([operations-assistant.md](operations-assistant.md) "결제 실패 급증"). |
| operations-service | auth-service | 마케팅 동의 `POST /internal/v1/marketing-consents/query` (#230). PR-B의 ADMIN 수신자 미리보기에서 실제 Feign 호출(`campaignConsentClient`, 서킷 `auth-service`). 최대100개 ID, 이름·연락처 없음. 실패·응답 계약 위반은503. 실제 발송 연결은 후속. C2 부터 항목에 `nightAgreed` 추가(하위 호환). 수신 동의 재확인 대상 `POST /internal/v1/marketing-consents/reconfirm-targets`(#230 C2, 커서 최대100명, 회원 아이디 · 최신 동의 또는 재확인 응답 시각만) — 호출 연결은 C3. |

operations-service의 정상 승인 집계 읽기 권한(#550): payment-service가
`GET /internal/v1/payments/approval-summary?from=&to=`를 operations 전용으로 제공한다. 승인일 기준 최대 31일의 통화 · 수단별 건수와 원금을
단일 질의로 반환하며 식별자 · 결제키는 없다. 취소 뒤에도 최초 승인액을 유지하고 늦은 승인은 제외한다. 호출 구현 · 리포트 연결은 #220 후속이다.

operations-service의 PG 정산 대사 실행 권한(#219): payment-service가 `POST /internal/v1/settlements/reconcile`(본문 매출일)을 operations 전용으로 제공한다.
payment `settlement` 컨텍스트가 토스 정산 조회(별도 Feign `toss-settlements`, read 60초) · 거래 저장 · 결제 원장 대사 · 불일치 기록을 소유하고, operations 는 정기 작업으로
매일 최근 7일을 날짜별로 차례로 부른다(PR2 — operations `settlementreconcile` 의 `SETTLEMENT_RECONCILE` 작업 · `SettlementReconcileClient` · 서킷 `payment-settlement`, 정기 실행은 플래너 기본 미등록). 기능 플래그는 payment · operations 모두 기본 OFF다. 어드민이 기간을 등록하면(`POST /api/v1/admin/settlement-reconcile-jobs`, PR3c) 7일 이하 묶음마다 같은 작업을 payload 범위로 등록해 같은 방식으로 부른다. 규칙은 `payment-guide.md` §10.

operations-service의 주문 매출 집계 읽기 권한(#220 PR1): order-service가
`GET /internal/v1/orders/sales-summary?from=&to=`를 operations 전용으로 제공한다. 결제 승인 시각 기준 최대 31일 코호트의 통화 · 배송 범위별
주문 수 · 스냅숏 금액 · 환불액 · 순매출 · 취소/반품 주문 수와 상품별 항목 합(최대 1000행)을 한 읽기 스냅숏으로 반환하며 주문 · 회원 식별자는 없다.
정의는 `order-flow-guide.md` §2-6이다. operations 호출 구현 · 일별 요약 저장은 #220 후속 PR이다.

operations-service의 상품 대표 카테고리 읽기 권한(#220 PR2): product-service가 `GET /internal/v1/products/categories?ids=`(최대 100개)를
operations 전용으로 제공한다. 상품별 대표 카테고리(`product.category_id`)와 `parent_id`를 따라 올라간 최상위 카테고리의 아이디 · 이름만 돌려주며,
숨김 · 삭제 상품과 숨긴 카테고리도 포함한다(리포트는 지난 판매 상품도 묶는다). 카테고리 경로를 풀지 못한 데이터 이상 상품은 응답에서 빠지므로
호출하는 쪽이 "미분류"로 묶는다. 컨텍스트는 product(Facade)가 카테고리 컨텍스트 `CategoryProcessor#rootPathsOf`를 부르는 기존 의존 방향이다.
계약은 `api-design-guide.md` §1-3 목록이다. operations 호출 구현은 #220 후속 PR이다.

operations-service의 outbox 원천 관측 권한(#477): payment-service와 order-service의
`GET /internal/v1/outbox-observations/ready`는 `SERVICE_operations-service`만 허용한다. 각 서비스가 미래 예약을 제외한 발행 가능 미발행 건수·최소시각을
단일 집계로 제공한다. order-service 원천은 기본 OFF인 operations 조회·수집 게이트, 독립 ORDER 상태 키와 커밋 후 지연·해소 알림을 사용한다. [관측 계약](outbox-observation-guide.md)을 따른다.

`GET /internal/v1/payment-observations/anomalies`는 operations 전용 결제 이상 후보 여섯 버킷을 단일 집계로 제공하고,
자동 취소 게이트 ON이면 같은 트랜잭션의 두 번째 집계로 7번째 `autoCancelManualReview`를 더한다(게이트 OFF면 null).
payment 소유 Processor의 domain 관측값을 paymentobservation Facade가 조합한다. operations notification 컨텍스트는 A4b-1에서
엄격 원천 소비와 사건의 불변 순수 정책을 소유한다 — #477 PR 2부터 7번째 버킷을 `AUTO_CANCEL_MANUAL_REVIEW` 사건으로 읽어 여섯 사건이며,
버킷 누락·null은 미관측으로 그 사건 상태만 유지한다. A4b-2는 `operations.payment_anomaly_alert_state` 여섯 행과
최대 1,000명 알림의 원자 저장 Processor를 추가한다(한 트랜잭션 안에서 5,000건씩 나눠 저장). 결제·주문 업무 상태와 PG 처리는 변경하지 않는다.
다섯 행 DB는 업그레이드 DDL(`ddl/payment-anomaly-alert-state-auto-cancel.sql`, [deploy-guide.md](deploy-guide.md))이 먼저다.
E3a는 잠금 후 필수 HTTP timing 검증과 미연결 단일 worker·대기 16배치 전달 기반을 추가한다. 생성 시 worker는 0개다.
자동 수집·활성화·커밋 후 알림 전달 연결과 PG 생산 중 포화 검증은 E3b 후속이며 [관측 계약](payment-observation-guide.md)과 [저장 경계](anomaly-notifications.md)를 따른다.

operations-service의 결과 미확정 결제 후보 읽기 권한(#224 P3-1): payment-service가
`GET /internal/v1/payment-observations/unknown-candidates?fromInclusive=&cutoffExclusive=&limit=`를 operations 전용으로 제공한다.
승인 요청 시작 시각 구간(최대 366일)의 UNKNOWN 결제(수동 검토 포함)를 결제 아이디 · 승인 요청 시작 시각 · 고정 사유 코드로 최대 50건과 잘림 여부만 돌려준다.
payment 소유 Processor의 domain 값을 paymentobservation Facade가 검증 · 변환한다. 결제 상태 · PG · outbox는 건드리지 않는다.
operations 호출(지연 결제 탐지 `PAYMENT_UNKNOWN_STUCK`)은 #224 P3-1 PR-C 후속이다. 계약은 [결제 관측 계약](payment-observation-guide.md#결과-미확정-결제-후보-224-p3-1)이다.

순환 호출(order ↔ payment, order ↔ delivery)이 있다. **같은 요청 안에서 왕복하지 않게** 설계한다 —
A 가 B 를 부르는 처리 안에서 B 가 다시 A 를 부르면 타임아웃이 겹친다.

호출은 모두 서비스 토큰을 싣고(`InternalFeignClientConfiguration`), 대상 internal 핸들러는 이 표의 호출하는 쪽을 허용 호출자로 선언한다
(`@PreAuthorize("hasAuthority('SERVICE_order-service')")`, `security-guide.md` §9-4). 호출 관계가 바뀌면 이 표와 허용 목록을 같이 고친다.

## 3. core 모듈 사용처

| core | 사용 서비스 |
|------|-------------|
| `ai-core` | operations (#435 — `AiUsageMeteringInterceptor` 가 모든 호출을 사용량 원장 · 월 한도에 예약 · 정산한다. 기본 꺼짐 `AI_ENABLED`. 기능은 작업 엔진(#212) 핸들러가 부른다 — 첫 기능 #359). 대화형 고객 상담 FAQ는 support 요청 경로에서 실행하고 operations에 예약·정산한다(#222). 기본 기능 플래그는 꺼져 있다 |
| `common-core` | 전부 |
| `commerce-support` | product · order · payment · delivery — Money 응답·금액 컬럼 변환. common-core와 shared-commerce를 조합하며 서비스별 DTO·엔티티는 포함하지 않는다 (#68) |
| `messaging-core` | product(inbox — `order-expired` · `order-canceled` 컨슈머, #309 · `member-withdrawn` 재입고 알림 정리, #1927 기본 꺼짐) · order(outbox — `order-expired` 발행, #96 · 컨슈머 — `member-withdrawn` 장바구니 정리, #1926 기본 꺼짐) · operations(outbox · 컨슈머 — 작업 실행 신호, #307) · payment(outbox — `payment-approved` 발행, #308 PR-A1; inbox 저장소 기반 — C3a-1, 생산 회신 소비 후속) · auth(outbox — `marketing-consent-changed` 발행 #230 C3a, `member-withdrawn` 발행 #884 · 탈퇴 스위치 기본 꺼짐) · support(컨슈머 — `member-withdrawn` 열린 상담 종료, #1932 기본 꺼짐, inbox 없음). 테스트는 픽스처의 가짜 outbox · inbox · `OutboxStoreContract` |
| `persistence-core` | auth · product · order · payment · delivery · operations · support |
| `redis-core` | auth(토큰·소셜 state · 로그인 · 가입 시도 계수기 — #66) · api-gateway(로그아웃 차단 목록 읽기 — #4 적용, 회원 폐기 시각 읽기 — #1939, 기본 꺼짐) · support(연결만 — WS 1회용 티켓 · 대화 이벤트 pub/sub 은 #470-C). order 는 쓰지 않는다 — 장바구니(#12) · 주문 멱등 기록(#13)은 PostgreSQL `orders` 스키마다 |
| `security-core` | 서비스 전부(서블릿 Resource Server — #41 적용, 서비스 간 인증 — #51 적용, 테스트는 픽스처의 키 · 토큰 · 인가 스모크) · auth(발급 — #4) · api-gateway(리액티브 검증기 · 오류 코드 · 차단 목록 키 — #4 적용) |
| `storage-core` | product(상품 이미지 — 모듈만 있다(#9 PR-A). 연결은 이미지 업로드 발급 · 첨부(#9 PR-F)에서 한다), operations(비공개 작업 결과 파일 저장·서명 다운로드·만료 삭제, #212 PR-E) |
| `shared-commerce` | product · order · payment · delivery · auth(배송지 국내 국가 판정 — #144) |

## 4. 데이터 저장소

- PostgreSQL 한 database(`commerce_foundry`)에 **서비스별 스키마**를 둔다 (`auth`, `product`, `orders`, `payment`, `delivery`, `operations`, `support`).
  다른 서비스 스키마를 직접 조회하지 않는다 — 필요한 데이터는 내부 API 로 받는다.
- 운영 규모가 커지면 인스턴스를 나눌 수 있게 스키마 간 FK·조인을 만들지 않는다.
- 스키마 관리: 마이그레이션 도구 없음 — local · dev 는 `ddl-auto: update`, 운영은 `none` 이고 사용자가 DDL 을 직접 적용한다
  (`coding-conventions.md` §9-8).
- 환경을 어떻게 나누고 DB 계정을 어떻게 두는지는 §4-2 다.
- 오브젝트 스토리지(상품 이미지): **사용자 인프라의 S3 호환 MinIO** 를 path-style 로 쓴다 (#9 D2). 코드는 `storage-core` 의 S3 호환 클라이언트 하나라
  다른 S3 호환 제공자로 바꿔도 endpoint · region 설정만 바뀐다. 접속 값은 Vault, 버킷 CORS · 수명 규칙 설정은 사용자 몫이다 (`bootstrap-conventions.md` Storage).

### 4-1. 기술 버전

정본은 `backend/build.gradle` · `backend/gradle/wrapper/gradle-wrapper.properties` 다. 올릴 때 이 표도 고친다.

| 항목 | 버전 | 비고 |
|------|------|------|
| Java | 21 | Gradle toolchain |
| Gradle | 9.7.1 | Wrapper |
| Spring Boot | 4.0.8 | Spring Framework 7 · Hibernate 7.2 · **Jackson 3** (`tools.jackson`) |
| Spring Cloud | 2025.1.3 | Boot 4.0 대응 GA 트레인. Boot 4.1 은 트레인 2026.0 이 GA 된 뒤 함께 올린다 |
| Spring Security | 7.0.7 (Boot BOM) | JOSE 는 Nimbus JOSE + JWT 10.4. jjwt 를 쓰지 않는다 (`security-guide.md`) |
| springdoc-openapi | 3.0.3 | Boot 4 대응 라인 |
| QueryDSL | OpenFeign 포크 7.7 | `com.querydsl` 원본은 2024년 이후 릴리스가 없다 |
| MapStruct | 1.6.3 (+ lombok-mapstruct-binding 0.2.0) | Entity ↔ Domain 매퍼 (`coding-conventions.md` §4). Boot BOM 이 관리하지 않아 루트 `ext` 에서 고정 |
| ArchUnit | 1.4.1 (core 라이브러리만) | 컨트롤러 인가 · Feign 전역 설정 정적 규칙 (`security-guide.md` §9-11). JUnit 엔진(archunit-junit5)은 쓰지 않는다. Boot BOM 이 관리하지 않아 루트 `ext` 에서 고정 |
| WireMock | 3.13.2 (`wiremock-standalone`, 테스트 전용) | 외부 API(토스) 어댑터 테스트. Jetty · Jackson 을 shaded 로 품어 Boot 4 · Jackson 3 와 섞이지 않는다. Boot BOM 이 관리하지 않아 루트 `ext` 에서 고정 |
| Testcontainers | 2.0.5 (Boot BOM) | 리포지토리 테스트의 PostgreSQL 17. Docker 가 없으면 로컬은 건너뛰고 CI 는 실패한다 (`bootstrap-conventions.md`) |
| datasource-proxy | 1.11.1 (delivery-service `testImplementation` 만) | JDBC 왕복 · 배치 실행 횟수 측정(`coding-conventions.md` §9-6, #255). Boot BOM 이 관리하지 않아 서비스 build.gradle 에서 고정 |
| AWS SDK for Java v2 | 2.55.11 (storage-core 만 · `s3` + `url-connection-client`) | Boot BOM 이 관리하지 않아 루트 `ext` 에서 고정. `implementation` 이라 서비스는 SDK 타입을 보지 못한다. 딸려 오는 `apache5-client` · `netty-nio-client` 는 뺀다 (Boot BOM 이 HttpClient 5 를 낮춰 고정한다) |
| S3 호환 테스트 서버 | MinIO RELEASE.2025-07-23 (`bitnamilegacy/minio:2025.7.23-debian-12-r5`, digest 고정) | storage-core 왕복 테스트(CI 전용). MinIO 공식 이미지 · 바이너리 배포가 끝나 Bitnami 가 마지막으로 빌드한 이미지를 고정한다(갱신 없음). 태그는 다시 밀어 넣을 수 있어 멀티 아키텍처 index digest 로 고정하고 태그는 주석으로 남긴다 — 이미지를 바꾸면 테스트의 `MINIO_IMAGE` 상수와 이 행을 같이 고친다. Testcontainers MinIO 모듈은 공식 이미지 기동 방식이라 쓰지 않고 `GenericContainer` 로 띄운다 |
| OpenAI Java SDK | 4.96.0 (ai-core, `openai-java`) | Responses API, explicit provider selection, shared concurrency and metering (#468). See [ai-provider-guide.md](ai-provider-guide.md). |
| Anthropic Java SDK | 2.34.0 (ai-core 만 · `anthropic-java`) | Claude API 공식 클라이언트. Boot BOM 이 관리하지 않아 루트 `ext` 에서 고정. `implementation` 이라 서비스는 SDK 타입을 보지 못한다. OkHttp 4.12 · Jackson 2(`com.fasterxml`)를 끌고 온다 — Jackson 3 와 패키지가 달라 섞이지 않고, Boot BOM 은 Jackson 2 를 올려(2.21.x) 맞출 뿐 낮추지 않는다. SDK 가 끄는 javax 판 `swagger-annotations` 는 빼고 같은 클래스의 `swagger-annotations-jakarta` 를 둔다 — springdoc 판과 한 모듈로 합쳐지게(둘 다 오르면 `/v3/api-docs` 가 500, #435) |
| PostgreSQL / Redis (로컬) | 17 / 7.4 | `docker-compose-local.yml` |

### 4-2. 환경별 DB 분리 (#82)

**환경은 DB 서버(인스턴스)로 나누고, database · 스키마 이름은 모든 환경에서 같게 둔다.** 환경 차이는 접속 정보(`DB_URL` · `DB_USERNAME` · `DB_PASSWORD`)로만 갈린다.
`delivery_dev` · `auth_prod` 같은 환경 접미사 스키마를 만들지 않는다.

| 환경 | DB 서버 | database · 스키마 | `ddl-auto` | 접속 정보 출처 |
|------|---------|-------------------|------------|----------------|
| local | 개발자 PC 의 `docker-compose-local.yml` PostgreSQL | `commerce_foundry` · 서비스별 스키마 (init 스크립트) | `update` | `backend/.env` (`local-run-guide.md` §2) |
| test (컨텍스트) | H2 메모리 (PostgreSQL 모드) | 서비스 스키마 하나 (`INIT=CREATE SCHEMA ...`) | `create-drop` | `application-test.yml` (비밀 아님) |
| test (리포지토리) | Testcontainers PostgreSQL 17 | DDL 스냅숏(`src/test/resources/ddl/<서비스>-schema.sql`)이 만드는 스키마 | `validate` | 컨테이너가 준다 |
| dev | **dev 전용 DB 서버** | `commerce_foundry` · 서비스별 스키마 | `update` | Vault (`kv/commerce-foundry/backend/dev/env`) |
| prod | **prod 전용 DB 서버** | `commerce_foundry` · 서비스별 스키마 | `none` | Vault (`kv/commerce-foundry/backend/prod/env`) |
| staging (도입 시) | **prod 와 같은 구성의 별도 서버** | 같음 | `none` | Vault (`.../staging/env`) |

이렇게 정한 이유:

- **스키마 이름이 코드에 고정돼 있다.** 서비스 `application.yml` 의 `hibernate.default_schema` 가 리터럴이고, 엔티티 · JPQL 은 스키마를 따로 적지 않는다.
  환경마다 스키마 이름이 다르면 yml 을 환경별로 갈라야 하고, 한 곳만 빠뜨려도 다른 환경의 스키마에 쓴다.
- **DDL 이 환경과 무관해야 한다.** DDL 스냅숏과 PR 본문의 운영 DDL(`coding-conventions.md` §9-8)은 `auth.member` 처럼 스키마를 붙여 쓴다.
  스키마 이름이 같으면 같은 스크립트를 dev · staging · prod 에 그대로 적용하고 리허설할 수 있다.
- **dev 와 prod 가 한 서버를 쓰면 안 된다.** dev 의 부하 시험 · 잘못된 쿼리가 운영을 느리게 만들고, 권한을 잘못 주면 dev 계정이 운영 데이터를 읽는다.
  dev 에는 테스트 데이터만, 운영 개인정보는 운영 서버에만 둔다.

**차선책 — 서버를 나눌 예산이 없을 때**: 같은 인스턴스 안에서 **database** 를 `commerce_dev` · `commerce_prod` 로 나눈다(스키마 이름은 그대로).
PostgreSQL 은 database 사이를 조인 · 조회할 수 없어 데이터 경계는 지켜지지만, CPU · 메모리 · 디스크 · 연결 수는 나뉘지 않는다.
임시로만 쓰고, prod 트래픽이 생기기 전에 서버를 나눈다. database 이름이 달라지는 것은 `DB_URL` 뿐이라 코드 · yml 은 그대로다.

**staging** 을 도입하면 prod 와 같은 PostgreSQL 메이저 버전 · 같은 계정 구성 · `ddl-auto: none` 으로 두고, **운영 DDL 을 prod 보다 먼저 적용해 보는 곳**으로 쓴다.
prod 데이터를 복사해 쓰지 않는다(개인정보) — 필요하면 마스킹한 데이터만 넣는다.

#### DB 계정

| 계정 | 쓰는 쪽 | 권한 |
|------|---------|------|
| 서비스별 앱 계정 (예: `auth_app`) | 서비스 하나 | **자기 스키마만** — `USAGE` 와 테이블 `SELECT` · `INSERT` · `UPDATE` · `DELETE`. 다른 서비스 스키마에는 아무 권한이 없다. prod · staging 은 DDL 권한(`CREATE` · `ALTER` · `DROP`)이 없다 |
| DDL 적용 계정 (예: `commerce_ddl`) | 사람(운영 DDL 을 적용하는 사용자) | 서비스 스키마 소유자. 앱에는 주지 않는다 |
| 슈퍼유저 | 서버 관리 | 계정 · database 생성에만. 앱 · DDL 적용에 쓰지 않는다 |

- 앱 계정을 서비스마다 나누면 **"다른 서비스 스키마를 직접 조회하지 않는다"(§4)를 권한으로 강제**한다. 코드 리뷰가 놓쳐도 DB 가 거절한다.
- dev 는 `ddl-auto: update` 라 앱 계정에 **자기 스키마에 한해** `CREATE` 권한을 준다. 테이블 수정에는 해당 테이블의 소유권도 필요하다.
  DDL 적용 계정이 소유한 테이블의 변경은 그 계정으로 적용한다. 다른 서비스 스키마 권한은 dev 에서도 주지 않는다.
- prod 앱 계정에 DDL 권한이 없으므로 `ddl-auto` 를 실수로 `update` 로 켜도 DB 가 DDL 을 거절해 스키마가 바뀌지 않는다
  (Hibernate 는 기본값 `hibernate.hbm2ddl.halt_on_error=false` 라 경고 로그만 남기고 뜬다 — 기동 로그의 DDL 실패 경고를 신호로 본다). 운영 DDL 은 DDL 적용 계정으로 사람이 넣는다.
- DDL 적용 계정이 만든 테이블에 앱 계정 권한이 붙도록 `ALTER DEFAULT PRIVILEGES` 를 같이 건다. 아래는 형식 예다 — 비밀번호는 Vault 에서 만들고 여기 적지 않는다.

  ```sql
  -- 슈퍼유저로, 서비스마다 (auth 예)
  create role auth_app login;                           -- 비밀번호는 \password 로 따로
  grant connect on database commerce_foundry to auth_app;
  grant usage on schema auth to auth_app;
  grant select, insert, update, delete on all tables in schema auth to auth_app;
  alter default privileges for role commerce_ddl in schema auth
      grant select, insert, update, delete on tables to auth_app;
  -- dev 에서만: ddl-auto update 용
  -- grant create on schema auth to auth_app;
  ```

- 식별자는 Snowflake 라 시퀀스 권한은 필요 없다. 시퀀스를 쓰는 테이블이 생기면 `usage` · `select` on sequences 를 같이 준다.
- `auth.admin_audit_log` 만 예외다 (#286, `security-guide.md` §11-4). UPDATE 는 주지 않는다. DELETE 는 보관 정리 배치가 내는 문장뿐이다.
  로그인 분리는 #258 까지 미루므로, 그 전까지 앱 로그인이 이 테이블의 INSERT · SELECT · DELETE 를 함께 가진다.
- **현재 상태 (#82 시점)**: 배포 env 의 `DB_USERNAME` · `DB_PASSWORD` 는 서비스 공통 키라(`deploy-guide.md` §4-1) 한 환경 안에서 서비스들이 계정 하나를 같이 쓴다.
  서비스별 계정은 키를 서비스별로 나누는 설정 변경(compose · `.env.example` · Vault)이 필요해 #258 에서 한다. 그 전까지 공용 계정에는 서비스 스키마 전부의 DML(dev 는 `CREATE` 포함)만 주고,
  스키마 소유자 · 슈퍼유저 권한은 주지 않는다.

#### 개발 auth Compose 계정 선택 (#258)

개발 auth의 Compose 입력 `AUTH_DB_USERNAME`과 `AUTH_DB_PASSWORD`가 모두 비어 있으면 기존 공용 `DB_USERNAME`·`DB_PASSWORD`를 사용한다.
두 전용 값이 모두 있으면 개발 컨테이너에는 전용 값만 전달한다. 한쪽만 값이 있으면 시작 셸이 인증 정보 없이 오류를 기록하고 Java를 실행하기 전에 종료한다.
애플리케이션은 선택된 쌍을 기존 `DB_USERNAME`·`DB_PASSWORD`로 읽는다. 운영 auth는 기존 공용 키를 사용한다. Compose가 전체 파일을 보간하므로 공용 두 키는 개발 배포에도 필요하다.

값을 출력하지 않고 Compose 설정만 확인할 때는 `docker compose config -q`를 사용한다. 쌍 검사는 개발 컨테이너 시작 시 실행된다.
저장소 루트에서 로컬 Docker를 사용해 `python3 backend/service/auth-service/verify-dev-db-credentials.py`로 합성 env와 네트워크가 없는 컨테이너에서 선택과 거절을 재현한다.
전용 두 키는 개발 auth 배포 환경에만 함께 등록한다. 실제 개발 계정 생성, Vault 키 등록과 배포 확인은 #258의 후속 범위다.

#### 개발 auth 계정 경계 합성 검증 (#258)

저장소 루트에서 Docker를 실행할 수 있는 상태로 다음 명령을 실행한다.

```bash
bash backend/docker/postgres/verify-auth-role-isolation.sh
```

전용 PostgreSQL 17 컨테이너를 네트워크·포트 공개 없이 기동하고, 데이터는 임시 파일시스템에 둔다. 스크립트가 종료되면 컨테이너를 정리한다.
컨테이너 내부 소켓의 테스트용 인증으로 `auth_app`에 접속하여 기존 테이블과 기본 권한으로 생성된 이후 테이블의 DML, 자기 스키마에 직접 만든 테이블의 DDL을 확인한다.
`product` 스키마의 조회·쓰기·테이블 생성과 DDL 적용 계정이 소유한 `auth` 테이블 변경은 각각 SQLSTATE `42501`로 거절되어야 한다.
스키마 권한이나 테이블 수준 권한이 한쪽에만 잘못 부여돼도 검사에서 실패한다.
합성 일반 테이블을 검사하는 재현 절차다. 실제 dev 계정 기동·환경 변수 주입과 감사 로그 테이블의 개별 권한 확인은 별도다.

#### 개발 order Compose 계정 선택 (#258)

개발 order의 선택 입력 `ORDER_DB_USERNAME`·`ORDER_DB_PASSWORD`가 모두 비어 있으면 공용 `DB_USERNAME`·`DB_PASSWORD`를 사용한다.
두 값이 모두 있으면 개발 order 컨테이너는 전용 쌍을 기존 앱 변수에 전달하고, 한쪽만 값이 있으면 Java 시작 전에 종료한다.
운영 order는 기존 공용 키를 사용한다. Compose 전체 파일 보간 때문에 공용 두 키는 개발 배포에도 필요하다.

`docker compose config -q`는 Compose 설정을 확인하고, 쌍 검사는 개발 컨테이너의 시작 셸에서 수행한다.
저장소 루트에서 로컬 Docker로 `python3 backend/service/order-service/verify-dev-db-credentials.py`를 실행하면 합성 환경에서 전환과 거절을 재현할 수 있다.
전용 키는 개발 order 배포 환경에만 함께 등록하며, 실제 `orders_app` 계정·Vault 등록 및 배포 확인은 #258의 후속 범위다.

#### 개발 delivery Compose 계정 선택 (#258)

개발 delivery의 선택 입력 `DELIVERY_DB_USERNAME`·`DELIVERY_DB_PASSWORD`가 모두 비어 있으면 공용 `DB_USERNAME`·`DB_PASSWORD`를 사용한다.
두 값이 모두 있으면 전용 쌍을 기존 앱 변수에 전달하고, 한쪽만 값이 있으면 Java 시작 전에 종료한다.
운영 delivery는 기존 공용 키를 사용한다. Compose 전체 파일 보간 때문에 공용 두 키는 개발 배포에도 필요하다.

`docker compose config -q`는 Compose 설정을 확인하고, 쌍 검사는 개발 컨테이너의 시작 셸에서 수행한다.
저장소 루트에서 로컬 Docker로 `python3 backend/service/delivery-service/verify-dev-db-credentials.py`를 실행하면 합성 환경에서 전환과 거절을 재현할 수 있다.
전용 키는 개발 delivery 배포 환경에만 함께 등록하며, 실제 `delivery_app` 계정·Vault 등록 및 배포 확인은 #258의 후속 범위다.

#### 새 서비스 · 새 환경을 더할 때

| 무엇을 | 어디에 |
|--------|--------|
| 스키마 이름 | 서비스의 짧은 이름 하나(`delivery`). SQL 예약어면 복수형(`orders`). 모든 환경에서 같다 — `application.yml` `hibernate.default_schema`, `docker/postgres/init/01-create-schemas.sql`, 이 절과 §4 의 목록, `coding-conventions.md` §9-8 의 스키마 목록 |
| 스키마 만들기 | local 은 init 스크립트(`local-run-guide.md` §3). dev · staging · prod 는 DDL 적용 계정으로 `create schema` 를 먼저 적용한다 — JPA 는 스키마를 만들지 않는다 |
| 앱 계정 | 위 SQL 로 그 환경 DB 에 만든다. 이름은 `<스키마>_app` |
| 접속 정보 | 그 환경의 Vault secret(`kv/commerce-foundry/backend/<env>/env`)에 키 이름 그대로 넣는다(`secret-management.md` §3). 새 환경은 secret 경로를 하나 더 만든다 |

## 5. 결정 대기

| 항목 | 선택지 | 결정할 이슈 |
|------|--------|-------------|
| 서비스 간 비동기 메시징 | **Kafka 로 확정**(2026-10-25 사용자 결정, Infra 공유 클러스터) · 발행 정합성은 transactional outbox + 폴링 릴레이(CDC 안 함). 규칙은 `architecture-guide.md` §8-1, 남은 세부(dev 접속 방식 · ShedLock · 지표 노출 · 토픽 prefix 등)는 #304 설계 댓글의 결정 항목 | #304 (구현 #306 ~ #310) |
| 비회원 주문 | 지원 / 미지원 | 주문 생성 |
| USD 가격 | **관리자 수동 고정 KRW/USD 가격으로 확정**. 상품×통화 기본가·정가 + SKU×통화 추가금, 환산 없음. [정책·단계별 계획](usd-pricing-guide.md)은 #20 A다. 가격행 저장 · 호환 writer(B1)와 관리자 추가 통화 편집 API(B2, 기본 꺼짐)는 구현됐고, 고객 · internal 명시 통화와 nullable SKU 는 구현 전 목표다. 현재 단일 통화/internal 조회·주문 추론·KRW 결제 계약은 유지한다 | #20 B 운영 전환 · C~E 구현·검증 및 USD 개방은 별도 승인 |
| 원가 통화 ↔ 판매 통화 불일치 | SKU 원가 이력은 통화를 (SKU, 유형) 첫 행으로만 고정하고 판매가 통화와 맞추지 않는다(#361). 마진 계산 때 환산 / 거절 / 표시만 중 고른다 | #362 |
| 배포 환경 | 단일 VM + docker compose / 관리형 컨테이너 | 인프라 |
| 시크릿 주입 방식 | Jenkins 배포 agent의 AppRole → 환경별 Vault KV v2 → 임시 `.env.runtime` → Compose 환경변수로 확정. 환경별 AppRole 분리는 prod 배포 전 운영 조건(`secret-management.md` §3) | #32 |
| 서비스 간 인증 2단계 | 서비스별 RS256 키 / 플랫폼 mTLS — 1단계(공용 HS256, #51)의 호출자 "선언" 을 "증명" 으로 바꾼다 (`security-guide.md` §9-9) | 배포 환경 결정 후 |

### 소셜 로그인 구현 범위 (#5)

auth-service가 고객 Kakao/Naver 소셜 인가 URL 발급과 code 교환 로그인을 제공한다
(GET /api/v1/auth/oauth/{provider}/authorize-url · POST /api/v1/auth/oauth/{provider}/login).
auth.social_identity 테이블과 auth:oauth-state:{SHA-256 지문} Redis 키를 소유한다.
회원/identity/약관 신규 저장은 원자적이며 이메일 자동 연결은 제공하지 않는다.
전체 및 제공자 플래그는 기본 false이며 활성화·Vault 키·배포 compose 규칙은 deploy-guide.md 소셜 로그인 절을 따른다.

기존 고객 계정의 소셜 연결·목록·해제도 auth-service가 소유한다 (#355 · #1895):
`GET /api/v1/members/me/social-accounts`, `POST .../{provider}/authorize-url`, `POST .../{provider}`, `POST .../{provider}/disconnection`.
CUSTOMER JWT와 기존 비밀번호 재인증으로 기존 member_id에만 연결한다. 회원·프로필·약관 변경이나 토큰 발급은 없다.
목록은 제공자 제어 코드와 비밀번호 사용 여부(`passwordEnabled`, #1894)를 반환하고 FE #356이 표시 이름·아이콘과 목적별 콜백 분기를 맡는다.
기존 LOGIN 시도 정책·HMAC 카운터를 재사용하며 guard가 꺼졌거나 Redis가 실패하면 연결 시작과 해제를 차단한다.
`auth:oauth-link-state:{SHA-256 지문}`과 LINK/member/provider/verifier 바인딩을 소유한다. 로그인 state 형식은 유지한다.
회원별 잠금·5초 DB 상한과 identity의 두 유니크 키로 제공자별 단일 연결과 경합을 보장한다.
해제는 같은 잠금 안에서 연결을 지우고 그 회원의 refresh를 모두 폐기한다. 지운 연결이 없으면 폐기하지 않는다 (`security-guide.md` §13-1).
운영 제약 추가 SQL·중복 사전 점검과 FE 계약은 `api-design-guide.md`의 #355 절을 따른다.

### 결제 outbox 운영 관측 (#477 A3b)

operations-service는 auth 활성 관리자 목록과 payment-service의 읽기 전용 A3a 관측 API(PR #548)를 수집해 발행 지연 CRITICAL·ready 대기 해소 INFO를 알린다. 신규 `operations.outbox_alert_state`는 PAYMENT 단일 소스의 사고 상태·관측 워터마크를 소유한다. 결제/주문 업무 상태·PG·downstream 건강 판정은 소유하지 않는다. 기본 비활성 플래그·배포·실패 보존·시계 제약은 [anomaly-notifications.md](anomaly-notifications.md)를 따른다. FE 스키마 변경과 새 Vault 비밀은 없다.

operations-service는 payment-service의 읽기 전용 결제 이상 후보 관측 API도 기본 비활성 주기 수집으로 읽는다(#477 E3b).
활성 관리자 전체 수신자와 여섯 사건(#477 PR 2에서 결제 자동 취소 수동 확인 추가)의 상태·알림을 원자 저장하고 정상 커밋 뒤 SSE로 최선 전달한다.
결제·주문 상태를 바꾸거나 후보 소멸을 복구·PG 취소 완료로 판정하지 않는다. 설정·억제·실패 보존·종료 한계는
[anomaly-notifications.md](anomaly-notifications.md)의 E3b 절을 따른다. 새 공개 API·FE 계약·Vault 비밀은 없다.
PR 2의 운영 DDL은 기존 상태 테이블의 CHECK 교체·행 1개 추가 스크립트뿐이다([deploy-guide.md](deploy-guide.md) "결제 이상 알림 여섯 사건 DDL").

### DLT 이상 징후 알림 (#477 A2)

operations-service는 기본 비활성 기능으로 기존 네 DLT를 구독하고 auth A1 internal 수신자 API의 활성 관리자에게 ANOMALY 알림을 저장한다. 결제 승인 DLT는 CRITICAL, 나머지는 WARNING이다. 회원 탈퇴 정리 실패 `auth.member-withdrawn.dlt`(#1931)는 별도 스위치를 켠 환경만 받는다. 토픽별 억제·파티션별 워터마크로 상태를 제한하며 업무 상태는 변경하지 않는다. 신규 operations 테이블은 `dlt_alert_state`·`dlt_partition_checkpoint`다. 배포·ACL·실패/복구·FE 계약은 [anomaly-notifications.md](anomaly-notifications.md)를 따른다.

### 품절 임박 정기 점검 알림 (#229 ①)

operations-service notification 컨텍스트가 product 품절 임박 커서 조회를 읽어 새로 품절 임박이 된 SKU 건수를 LOW_STOCK 알림(요약 1건 × 수신자)으로 저장한다.
신규 operations 테이블은 점검 워터마크 단일 행 `low_stock_alert_state`와 알린 SKU 추적 `low_stock_alert_sku`다. 재고 수량·기준값·상품 정보는 소유하지 않는다.
PR-3b가 전용 1스레드 스케줄러 · ShedLock `operations-low-stock-alert` · auth 수신자(ADMIN·OWNER) 조회 · 커밋 뒤 SSE 전달을 더했다.
기본 OFF(`LOW_STOCK_ALERT_ENABLED`)이며 동작·설정·켜는 순서는 [stock-alert-guide.md](stock-alert-guide.md)를 따른다.

## 쇼핑몰 공개 정보 (#566)

operations-service `storeprofile`이 배포당 단일 쇼핑몰 이름·공개 사업자·CS 정보와 낙관적 버전을 소유한다.
ADMIN 전체 교체 저장은 즉시 공개된다. 익명 공개 조회는 표시 필드만 반환하며 내부 버전·행위자는 노출하지 않는다.
Gateway 경로는 `/api/v1/store/**`·`/api/v1/admin/store/**`다. 신규 테이블은 `operations.store_profile`이며
실제 Hibernate DDL은 `service/operations-service/src/test/resources/ddl/operations-schema.sql`에 포함한다.
FE #568의 설정 화면·푸터 BUSINESS_* 이행 계약은 `api-design-guide.md` 쇼핑몰 공개 정보 절을 따른다. 새 Vault 키는 없다.

## 스토어 법적 문서 (#569)

operations-service `legaldocument`는 TERMS/PRIVACY × ko/en의 불변 초안 리비전·게시 포인터·최초 게시 기록을 소유한다.
ADMIN 편집·검토 확인 후 즉시 게시·이력·브랜드 비종속 시작 템플릿과 익명 게시본 조회를 제공한다.
AI·외부 수집·auth 동의 수집을 호출하지 않으며 새 초안은 공개 게시본을 바꾸지 않는다.
계약·운영 DDL·FE #570 영향과 #566 store route 배포 의존은 [store-legal-guide.md](store-legal-guide.md)를 따른다.

## 스토어 배송 기간·교환 및 반품 안내 (#992)

operations-service `customercareguide`가 국문·영문 배송 기간과 교환·반품 안내의 초안, 현재 게시본, 낙관적 버전을 소유한다.
설정 권한이 있는 운영자가 검토를 확인하고 게시하면 해당 언어의 새 안내만 익명 고객 조회에 반영된다.
FE #897은 게시된 평문을 표시한다. 기존 스토어 라우트와 관리자 감사 체계를 사용하며 외부 호출과 새 Vault 키는 없다.
운영 DDL은 Hibernate가 생성한 `operations-schema.sql`에서 고객 안내 테이블과 제약을 발췌한다.

## 스토어 푸터 링크 (#597)

operations-service `storefooter`는 배포당 하나의 이중 언어 푸터 초안·게시본·이력과 외부 링크 순서를 소유한다.
`storeprofile`(#566)의 회사·CS 실정보와 `legaldocument`(#569)의 정책 본문·게시 여부를 복제하지 않는다.
관리자 저장은 공개 포인터를 바꾸지 않고 명시적 게시 후에만 공개 GET에 반영된다. 새 테이블·호스트 허용 설정,
FE #600 안전 렌더링과 운영 DDL은 [store-footer-guide.md](store-footer-guide.md)를 따른다. 새 Vault 비밀은 없다.

## 스토어 상단 메뉴 (#599)

operations-service `storenavigation`은 배포당 하나의 이중 언어 상단 메뉴 트리 초안·게시본과 항목 순서·노출 위치를 소유한다.
관리자는 보존된 리비전과 최초 게시 기록을 조회한다. 새 게시 전에는 product-service의 operations 전용 internal API로 카테고리 ID의 존재만 확인한다.
관리자 저장은 공개 포인터를 바꾸지 않고
명시적 게시 후에만 공개 GET(`/api/v1/store/navigation`)에 반영된다. 설정 키 `commerce.store.navigation.allowed-external-hosts`
(`STORE_NAVIGATION_ALLOWED_EXTERNAL_HOSTS`, 기본 빈 목록 = 외부 링크 거부, 비밀 아님)는 푸터 허용 목록과 별개다.
테이블 3개(PR-A #772) + 항목 컬럼 4개·check 2개(PR-B)·운영 DDL·FE #602 헤더 매핑은 [store-navigation-guide.md](store-navigation-guide.md)를 따른다. 새 Vault 비밀은 없다.

## 스토어 테마 (#72)

operations-service `storetheme`은 배포별 테마 프리셋, 초안, 불변 게시 이력과 공개 토큰을 소유한다.
기존 스토어 공통 라우트를 사용한다. 미게시 상태는 빈 토큰으로 브랜드 CSS를 유지한다.
API 및 스키마 적용은 [스토어 테마 가이드](store-theme-guide.md)를 따른다.

## 스토어 브랜드 이미지 (#598)

operations-service `storebrand`는 배포별 기본·어두운 배경용 로고, 사이트 아이콘의 검증·등록과 초안·게시·복구를 소유한다.
이미지는 기존 비공개 오브젝트 스토리지의 브랜드 전용 경로에 보관한다. 공개 API는 현재 게시본에 연결된 PNG만 제공한다.
검증·저장 정책과 FE #601 연결 계약은 [스토어 브랜드 이미지 가이드](store-brand-assets-guide.md)를 따른다.

### 결제 자동 취소와 복구 (#579)

payment-service가 주문 반영 거절·LATE_APPROVED 자동 취소 의도와 lease/token 실행, 별도 세 lane의 발견·재시도를 담당한다.
금전 원장은 payment_cancel이며 최초 준비 시 생성한 **양수 Snowflake claimId**를 payment_auto_cancel에 영속 매핑한다.
PG 키는 payment-auto-cancel-v1-<paymentId>로 동결하고 결제키 GET의 요청별 거래 증거로 확정한다.
빠른 정책은 의도만 저장하며 payment.auto_cancel_cursor 스케줄러가 커밋 뒤 실행과 중단 복구를 담당한다.
단일 게이트 payment.auto-cancel.enabled는 기본 OFF다. #591 커서·두 seed·가드와 order-service는 변경하지 않는다.
운영 DDL·게이트·롤백은 payment-guide §8과 payment-cancellation-ddl을 따른다. #213/operations 어드민 알림 연동은 미구현이다.
FE·HTTP 응답 계약 영향은 없다.
