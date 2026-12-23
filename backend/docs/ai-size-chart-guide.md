# AI 사이즈표 초안·생성·이관 계약 (#217)

## 1. 범위와 현재 상태

상품 사이즈표의 정본은 product-service의 기존 `sizechart` 컨텍스트다(#216). AI 출력은 정본에 바로 쓰지 않는다.
operations-service의 작업 엔진(#212)과 알림 센터(#213), ai-core(#215)를 재사용한다.
이 문서는 #217의 구현 명세다. TEXT 입력의 생성·초안·운영자 적용 경계가 연결되어 있다.
IMAGE 입력은 product-service 쪽(후보·확인·해시 재검증·internal 바이트 읽기, PR1 #690)과 operations-service의 IMAGE 생성 경로(PR2)가 구현되어 있다.
product 플래그 `size-chart.draft.image-enabled`(기본 `false`)로 닫혀 있으며 운영 검증이 끝난 뒤에만 켠다. 닫혀 있으면 IMAGE 요청은 400 `SIZE_CHART_DRAFT_011`이다.
TEXT 본문 후보 검토와 최대 10개 상품의 TEXT/IMAGE 일괄 제출(#737)을 지원한다. 실제 운영 AI 호출은 별도 설정·배포 검증 뒤에만 한다.

| 소유자 | 책임 |
|---|---|
| product-service `sizechart` | 입력·템플릿 스냅숏, 초안, 검증·경고, 운영자 확인·확정, 요청 멱등성과 published chart revision |
| operations-service `sizechartgeneration` | 기능 전용 작업 등록 영수증, AI 핸들러·결과, 재시도·lease, 기존 완료 알림 |
| ai-core | 설정된 Provider 호출, 텍스트 마스킹, 구조화 출력, 사용량 계량 |

## 2. ADMIN·internal 계약

공개 고객 사이즈표와 기존 어드민 GET/PUT 응답은 보존한다. 새 관리자 API는 `Response<T>` 봉투와 문자열 ID를 쓴다.

| 경로 | 권한 | 성공·의미 |
|---|---|---|
| `POST /api/v1/admin/products/{productId}/size-chart/drafts` | `CATALOG_MANAGE` | 필수 UUID `Idempotency-Key`, `{templateId, mode:TEXT, sourceText}` 또는 `{templateId, mode:IMAGE, images:[{sourceId, approvedContentHash}] (1~4장), personalInfoRemovedConfirmed:true}` → 202 `{draftId, jobId}` |
| `GET /api/v1/admin/products/{productId}/size-chart/image-sources` | `CATALOG_READ` | IMAGE 후보 `[{sourceId, previewUrl, eligible, reason{code,name,description}}]`. 내려받지 않음 |
| `GET /api/v1/admin/products/{productId}/size-chart/image-sources/{sourceId}/inspection` | `CATALOG_MANAGE` | 이 상품 후보의 관리 키만 읽어 `{sourceId, contentHash(SHA-256), contentType, contentLength}`. 승인 흐름이고 요청마다 최대 5MiB 를 읽어 GET 이지만 관리 권한 |
| `GET /api/v1/admin/size-chart-drafts/{draftId}` | `CATALOG_READ` | 상태·버전·템플릿 스냅숏·후보 행/칸·경고·작업 ID. 원문 프롬프트·이미지 바이트는 제외 |
| `GET /api/v1/admin/size-chart-drafts?productId=&requestedByMe=&page=&size=` | `CATALOG_READ` | 복구용 초안 목록. 최신순·페이지 조회이며 각 행 때문에 operations를 호출하지 않음 |
| `POST /api/v1/admin/size-chart-drafts/{draftId}/refresh` | `CATALOG_MANAGE` | 끝난 작업의 검증된 결과를 초안에 반영. 아직 실행 중이면 현재 초안 상태 반환 |
| `POST /api/v1/admin/size-chart-drafts/{draftId}/apply` | `CATALOG_MANAGE` | `{expectedDraftVersion, correctedChart, acknowledgedWarningIds}`를 검증해 상품 사이즈표 전체 교체 |
| `GET /api/v1/admin/products/{productId}/size-chart/text-sources` | `CATALOG_READ` | 엄격 검사한 본문 표 후보 `[{sourceId, bodyHash, sourceText}]`. 민감·모호한 블록 제외 |
| `POST /api/v1/admin/size-chart-drafts/batches` | `CATALOG_MANAGE` | `{items:[{productId, idempotencyKey:UUID, input:단건생성본문}]}` (1~10개, `SizeChartDraftBatchLimits.MAX_ITEMS`). 200, 항목별 `{productId,idempotencyKey,draftId,jobId,errorCode,retryable}` |

TEXT 생성 입력은 운영자가 선택·입력한 치수 텍스트다. 상품 상세의 텍스트를 쓰려면 운영자가 차트 부분만 선택해 보내야 한다.
서버는 승인한 한·영 측정 항목 어휘와 사이즈·수치 외 자유 문장 및 임의 템플릿 항목 이름을 AI 경로에서 거절한다.
본문 후보는 국문·영문 HTML의 명확한 table만 처리한다. 자유 문장·개인정보·숨김 내용·병합 셀·중첩 표·불명확한 치수는 블록 전체를 거절한다.
숨김은 `hidden`·`aria-hidden`·`open` 없는 `<details>` 조상·인라인 스타일(`display:none`·`visibility:hidden`·`opacity:0`·`font-size:0`·`height`/`max-height`/`width`/`max-width:0`·`scale(0)`·화면 밖 배치 등)·흔한 숨김 클래스(`blind`·`sr-only`·`hide` 등)로 판정한다.
본문에 `<style>` 요소나 stylesheet `<link>` 가 있으면 그 언어 본문의 후보를 하나도 만들지 않는다. 외부 스타일시트로 숨긴 내용은 서버가 알 수 없으므로 후보는 운영자가 화면과 대조해 검토한 뒤 제출한다.
본문이 256KiB(문자 수)를 넘거나 파싱 오류가 있으면 해당 언어 본문에서는 후보를 만들지 않는다. 언어별로 앞 40개 table 만 검사하고 최대 20개 후보만 제공한다.
관리자가 검토한 후보의 sourceText와 `textSelection:{sourceId,bodyHash}`를 단건 또는 배치 input에 보낸다.
신규 생성 직전 현재 본문에서 후보를 다시 만들고 본문 SHA-256 및 선택 텍스트를 함께 대조한다. 불일치는 409 `SIZE_CHART_DRAFT_017`이다.
일괄에서도 `textSelection` 이 있는 항목은 배치 시작의 벌크 스냅숏이 아니라 그 항목 차례에 상품을 다시 읽어 대조한다(앞 항목 처리 중 바뀐 본문은 그 항목만 017 실패).
선택 메타데이터는 기존 TEXT 멱등 해시·source_json·적용 계약을 바꾸지 않는다. 이미 등록한 동일 키·입력의 재생은 저장된 스냅숏을 사용한다.
기존 단건 수동 TEXT 입력도 유지한다. 선택 정보는 TEXT에서만 허용하고 서버의 엄격 검사에 통과한 후보 텍스트 그대로 제출한다.
후보·배치 성공과 오류 응답은 no-store다. 배치는 전체 트랜잭션이나 별도 job 없이 기존 단건 등록을 순서대로 호출한다.
0개·10개 초과·중복 상품·중복 UUID(대소문자만 다른 문자열 포함)는 어떤 조회·초안도 만들기 전에 400 `SIZE_CHART_DRAFT_118`로 거절한다. UUID는 항목마다 클라이언트가 발급·보존한다.
상품·이미지는 벌크 조회한다. 반환 순서는 요청 순서다. 항목 하나의 필드 오류(형식·UUID·textSelection 모양 등)도 의도적으로 배치 전체 400이다 —
FE 가 고친 뒤 같은 본문을 다시 보내면 되고, 접수 뒤의 입력 안전성·템플릿·이미지·본문 대조 오류만 항목 실패로 처리한다.
응답의 `idempotencyKey` 는 정규화한 소문자 UUID 문자열이다(대문자로 보내도 소문자로 돌아온다). FE 는 이 값으로 요청 항목과 맞춘다.
항목 `errorCode` 는 단건 API 와 같은 체계다 — 사이즈표 업무 오류(PRODUCT_059~073)는 단건 핸들러와 같은 매핑으로 `SIZE_CHART_DRAFT_001`(없음)·`003`(충돌)·`502`·`030` 으로 낸다. 상품 컨텍스트 예외는 계층 규칙(H8)상 항목에서 해석하지 않고 `505` 로 둔다.
등록 불명은 draftId를 보존하며 같은 운영자·UUID·입력으로 실패 항목만 재시도한다. retryable은 5xx 및 매핑 전 원래 코드가 PRODUCT_072/073일 때만 true다(매핑 뒤 `003`).
멱등 영수증은 운영자 + 키 단위라 다른 운영자가 같은 키를 보내도 앞 운영자의 초안·작업을 받지 못한다.
예상하지 못한 항목 내부 오류는 원문 없이 SIZE_CHART_DRAFT_505(재시도 가능)로 격리하고, 로그에는 상품 아이디와 예외 타입·프레임만 남긴다.
감사는 항목마다 단건과 같은 `SIZE_CHART_DRAFT_CREATE`(`product:<id>`) 줄, 끝에 `SIZE_CHART_DRAFT_BATCH_CREATE`(`size-chart-draft:batch`) 한 줄이다.
배치 줄은 결과를 돌려줬으면(항목 일부 실패 포함) SUCCESS다. 요청 형식(DTO) 400 은 퍼사드에 닿지 않아 감사 줄이 없고, 퍼사드에 도달한 400(`118`)·벌크 조회 503 은 FAILURE다.
7일 멱등 보관 기간 안에서만 자동 재시도한다. 성공 항목 키를 교체하거나 배치 자체의 job을 만들지 않는다.
**응답 지연과 재전송.** 항목마다 operations 작업 등록(connect 2s + read 3s, 최대 약 5s/항목)을 순서대로 부르므로 10개면 최악 약 50s다.
IMAGE 항목은 승인 이미지 바이트 재확인(스토리지 api-call-timeout 8s, 최대 4장)이 더해진다. 게이트웨이 `response-timeout` 은 10s 라 그 전에 504 가 날 수 있다.
504·네트워크 오류면 FE 는 **같은 본문(같은 항목별 키) 전체를 그대로 다시 보낸다** — 이미 끝난 항목은 기존 초안을 재생하고 남은 항목만 처리된다. 키를 새로 만들면 초안과 유료 작업이 중복된다.
요청 단위 시간 예산은 두지 않았다(후속). 운영자별 생성 빈도 상한도 없다 — ai-core 월 한도가 유일한 상한이며, 운영 AI 를 켜기 전에 후속으로 정한다.

IMAGE 입력은 아래 순서를 따른다. 응답·오류·로그에는 스토리지 키·바이트·프롬프트를 싣지 않는다(미리보기는 우리 공개 주소만).

1. **후보** — 상품의 대표·갤러리 이미지(`IMG-{imageId}`)와 국문·영문 상세 본문 `<img src>`(`DESC-{주소 SHA-256 앞 32자}`)를 모은다(최대 40개).
   `storage_key`가 이 상품 경로(`products/{productId}/…`)인 이미지와 공개 저장소 주소로 키를 정확히 역산할 수 있는 본문의 미디어(`products/media/…`)·이 상품 이미지·
   D5 이관 이미지(`products/migrated/{소문자 SHA-256}.{jpg|png|webp}`)가 `eligible=true`다. 이관 키는 현재 상품의 실제 `<img src>`에 있을 때만 본문 후보로 인정한다.
   같은 이관 URL이 관리 키 없는 갤러리 행에도 있으면 본문의 적격 후보를 별도로 제공한다. 국문·영문 본문에서 반복된 URL은 후보 상한을 적용하기 전에 한 번만 센다.
   유효한 관리 키가 없는 갤러리 이미지 또는 지원하지 않는 관리 경로는 `LEGACY_IMAGE`, 외부 주소는 `EXTERNAL_IMAGE`(미리보기 없음), 다른 상품 경로는 `OTHER_PRODUCT_IMAGE`다.
   후보 조회는 객체를 읽지 않는다. `eligible=true`는 현재 상품의 참조와 관리 키 경로가 후보 규칙에 맞다는 뜻이다. 객체 존재·바이트 검증은 확인에서 판정한다.
   D5 관리 이미지는 현재 본문에 들어온 뒤 이 경로에서 후보가 된다. 등록된 상품의 본문에는 상세 이미지 반영 작업이 넣는다. 이미 적재한 합성 객체로 후보·확인·IMAGE 초안 저장과 내부 생성 입력을 검증했다. [#1244](https://github.com/8llow8llowMe/commerce-foundry/pull/1244)
2. **확인(inspection)** — 요청마다 현재 상품에서 후보를 다시 만들어 소속을 확인한 뒤 HEAD → ETag 조건 상한 읽기(storage-core `read`, 5MiB) →
   magic bytes(JPEG·PNG·WebP, GIF·SVG 거절) → SHA-256 소문자 16진수를 돌려준다. 형식 판별에는 저장된 Content-Type을 쓰지 않는다.
   D5 키는 읽은 바이트의 SHA-256과 magic bytes로 검출한 형식이 키의 해시·확장자와 일치할 때만 확인할 수 있다. 불일치는 400 `SIZE_CHART_DRAFT_013`이다.
3. **생성** — 운영자가 개인정보 제거를 확인(`personalInfoRemovedConfirmed=true`)하고 확인값을 `approvedContentHash`로 보낸다.
   멱등 요청 해시는 `[productId, templateId, "IMAGE", [[sourceId, approvedContentHash]…], true]`다(순서 포함, TEXT 해시 모양은 불변).
   신규 생성에서는 같은 승인 해시가 둘 이상이면 초안과 작업을 만들기 전에 400 `SIZE_CHART_DRAFT_030`으로 거절한다. 서로 다른 키에 있는 동일 바이트도 중복이므로 둘 중 하나만 선택한다.
   트랜잭션 밖에서 다시 읽은 바이트가 승인 SHA-256 및 D5 키 계약을 모두 만족할 때 저장한다. 다르면 409 `SIZE_CHART_DRAFT_015`이고 초안을 만들지 않는다.
   저장 입력은 `{"mode":"IMAGE","images":[{"key","sha256","contentType","length"}]}`이며 기존 `source_json` 열을 쓴다(DDL 변경 없음).
본문의 임의 URL을 따라가지 않는다. 템플릿 열 ID·단위와 상품 ID는 서버에서 다시 확인한다.
부분 치수는 초안에 남기되 빠진 칸을 0이나 추정값으로 채우지 않는다. 비정상적인 크기·순서는 경고 코드로 표시한다.
경고 코드는 `SIZE_ORDER`·`MISSING_CELL`·`MEASUREMENT_OUTLIER`·`MEASUREMENT_ORDER`·`UNCERTAIN_CELL`이다. `UNCERTAIN_CELL`은 IMAGE에서 AI가 값은 읽었지만
확실하지 않다고 표시한 칸이다(읽지 못한 칸은 `null` + `MISSING_CELL`). 숫자로 다시 판정할 수 없으므로 값을 고쳤는지와 관계없이 적용 시 항상 확인(ack)이 필요하다.
적용 요청은 빠진 칸을 모두 채우고 기존 #216의 1~30행·1~20열·값 범위·소수 둘째 자리 규칙을 통과해야 한다.

operations-service에는 범용 job 등록 API를 만들지 않는다. `POST /internal/v1/size-chart-generation-jobs`는
`SERVICE_product-service`만 허용하며 draft ID·입력 해시·검증된 요청자 ID만 받는다.
`GET /internal/v1/size-chart-generation-jobs/{jobId}/result`도 같은 호출자만 허용한다. 실행 중에는 `PENDING`, 성공 시에는 확정된 결과만 반환한다.
product-service의 `GET /internal/v1/size-chart-drafts/{draftId}/generation-input`은 `SERVICE_operations-service`만 허용한다.
응답에 `mode`, `imageCount`, `images[{index, sha256, contentType}]`를 더한다(TEXT는 `TEXT`, 0, 빈 배열로 하위 호환). IMAGE의 `sourceJson`은 키를 뺀 순서·해시·형식만이다.
`GET /internal/v1/size-chart-drafts/{draftId}/generation-images/{index}`도 같은 호출자만 허용하며 봉투 없는 `application/octet-stream` 바이트를 `no-store`로 돌려준다.
읽는 시점에 SHA-256·형식·길이를 다시 대조하고, 바뀌었거나 사라졌으면 재시도해도 성공할 수 없는 410 `SIZE_CHART_DRAFT_016`이다.
오류는 Accept 와 관계없이(`application/octet-stream` 만 보내도) 원래 상태 코드의 JSON 봉투로 나간다 — 예외 핸들러가 Content-Type 을 고정한다.
저장소 장애는 재시도 가능한 503 `SIZE_CHART_DRAFT_504`다. 플래그를 닫으면 이미 만든 IMAGE 초안의 바이트도 내보내지 않는다(400 `011`).
job payload·진행 문구·오류·알림에는 원문 치수·이미지·개인정보를 싣지 않고 내부 ID만 담는다.

## 3. 상태·원자성·재시도

초안은 `REQUESTED → READY | FAILED | CANCELLED`, `READY → APPLIED`다. 만료 뒤 적용·수정은 거절한다.
작업 상태·lease·재시도는 operations-service의 `job`이 소유하며 초안 상태와 혼동하지 않는다.

1. product 트랜잭션이 요청자/멱등 키·정규 입력 해시, 상품·템플릿과 기존 표의 revision, 안전한 입력 스냅숏을 저장한다.
2. 트랜잭션 밖에서 기능 전용 internal API로 작업을 등록한다. operations는 draft ID별 고유 영수증과 job을 한 트랜잭션으로 저장한다.
3. 같은 운영자·키·입력 해시는 같은 draft/job을 돌려준다. 같은 키의 다른 입력은 409다. 완료 뒤에도 영수증을 보존한다.
4. 등록 응답이 유실되면 안정적인 draft ID와 오류를 돌려주고 같은 키의 재시도로 영수증을 다시 읽는다.
   `503`의 `Location`은 `/api/v1/admin/size-chart-drafts/{draftId}`다. 등록 전 실패로 남은 초안은 만료 대상이며
   새 유료 job을 임의로 만들지 않는다. 기존 작업 여부는 operations 영수증으로 먼저 대조한다.
5. handler는 product internal API에서 불변 입력을 읽고 AI를 호출해 검증된 구조화 결과를 `JobOutcome`으로 반환한다.
   긴 호출 앞뒤에 checkpoint를 둔다. JSON 성공 확정은 워커·시도와 유효 lease를 함께 확인한다.
6. job 종료 알림은 기존 `JobFinishedEvent`를 쓴다. 알림은 생성 작업 완료를 뜻하며 초안 적용 완료를 뜻하지 않는다.
7. 초안 GET은 product DB의 저장 상태만 읽고 operations를 호출하거나 상태를 바꾸지 않는다. refresh 또는 apply가 결과를 초안에 저장한다.
   결과 조회는 외부 I/O이므로 DB 트랜잭션 밖에서 하고, 적용은 초안 상태·버전·만료를 다시 검사한다.
8. 적용은 템플릿 잠금 → 상품 표 잠금 순서를 유지한다. 초안을 만든 뒤 템플릿·상품 표가 바뀌었으면 409다.
   검토한 후보 저장·상품 표 교체·`APPLIED` 전이는 한 product 트랜잭션이다. 보관 기간 안의 동일 적용 재전송은 원래 결과를 돌려준다.

모든 수동 표 교체는 상품 표 revision을, 모든 템플릿 편집은 템플릿 revision을 올린다.
표가 없던 시점의 초안도 다른 운영자의 신규 표 생성과 경합하면 거절한다. AI는 사람의 새 편집을 덮지 않는다.
operations의 결과 보관은 초안 만료보다 길고 등록 영수증의 보관은 동일 키 재시도 창보다 길어야 한다.
결과가 먼저 만료되면 명시적 복구 불가 상태로 처리하며 다른 유료 작업을 조용히 등록하지 않는다.
초안 내용과 product 측 멱등 키의 유효 기간은 기본 7일이다. 그 시각부터 상세·생성 입력·refresh·apply는 410으로 내용 없이 거절하고
목록에서는 제외한다. 기본 시간당 최대 1,000행의 만료 초안을 조건부로 물리 삭제한다. 삭제가 늦어져도 읽기 차단은 즉시 적용된다.
삭제 뒤 같은 운영자·키의 제출은 **새 draft/job을 만들고 새 과금이 생길 수 있다**. 클라이언트는 7일이 지난 키를 자동 재시도하지 않는다.
operations의 기존 draft ID별 등록 영수증과 job 결과는 최소 90일 유지하며, 옛 결과를 새 draft ID에 결합하지 않는다.

새 오류 접두어는 `SIZE_CHART_DRAFT_`다. 없는 초안 `001`(404), 동일 키 다른 입력 `002`(409),
버전·바인딩 `003`(409), 적용 불가 상태 `004`(409), 만료 `005`(410), 템플릿 변경 `006`(409),
상품 표 변경 `007`(409), 다른 내용의 적용 재생 `008`(409), 경고 확인 누락 `009`(409),
결과 보관 만료 `010`(410), IMAGE 기능 닫힘 `011`(400), 이 상품에 없는 이미지 `012`(404), 쓸 수 없는 이미지 `013`(400),
형식·크기 거절 `014`(400), 승인 뒤 이미지 변경 `015`(409), internal 생성 이미지 변경 `016`(410, 재시도 불가),
안전하지 않은 입력·이미지 `030`(400), 등록 불명 `501`(503), 결과 조회 장애 `502`(503), 내부 결과 계약 오류 `503`(502),
이미지 저장소 장애 `504`(503)다. 필드별 검증 코드는 별도 `1xx`다(IMAGE: 이미지 수·중복 `112`, 이미지 아이디 `113`, 확인값 `114`,
개인정보 확인 `115`, IMAGE에 텍스트 `116`, TEXT에 이미지 `117`).

## 4. AI·이미지 안전 경계

operations의 기존 `AiClient` 구조화 출력을 쓴다. TEXT는 `size-chart`, IMAGE는 `size-chart-image` 기능(프롬프트 `ai/prompts/size-chart-image/v1`)이다.
SDK·Provider를 서비스가 직접 만들지 않는다. 두 입력 모두 같은 작업 타입 `SIZE_CHART_GENERATION`이고 핸들러가 생성 입력의 `mode`로 나눈다.
AI 출력은 불신 입력이다. 서버가 템플릿 열 소속, 크기·행 수·중복, 숫자 범위와 경고 코드를 다시 검증한다.
원문 출력·프롬프트·이미지 바이트·Provider 오류 본문은 로그·감사·작업 결과에 남기지 않는다.
텍스트는 운영자가 차트 부분만 선택해 제출한다. 공통 마스커와 승인 측정 어휘 검사로 알려진 패턴을 가리고
가릴 수 없는 이름·주소가 섞인 자유 문장 및 템플릿 이름은 AI 경로에서 거절한다. #216 수동 템플릿 편집은 제한하지 않는다.

`AiImage`는 이미지 안의 글자를 마스킹하지 않는다. **product-service 플래그가 닫혀 있는 동안 IMAGE 작업은 생기지 않는다.**

operations IMAGE 핸들러(PR2)의 순서는 다음과 같다. 어느 단계든 어긋나면 AI를 부르지 않는다.

1. 생성 입력의 `mode`·`images[{index,sha256,contentType}]`와 `sourceJson`의 이미지 목록이 순서·해시·형식까지 같아야 한다(1~4장, JPEG·PNG·WebP, 해시 중복 불가).
2. 이미지를 순번대로 한 장씩 읽는다. `Content-Length` 1~5MiB, `Content-Type: application/octet-stream`, 본문 길이 일치만 받고, 그 밖이면 본문을 더 읽지 않는다.
3. 장마다 다음 장을 읽기 전에 magic bytes와 **operations가 받은 바이트의 SHA-256**을 승인 해시와 대조하고 checkpoint를 둔다.
   어긋나거나 product가 410 `SIZE_CHART_DRAFT_016`을 주면 `SIZE_CHART_IMAGE_CHANGED`(재시도 불가)다. product 5xx·읽기 중 끊김은 재시도 가능하다.
4. AI에는 템플릿 스냅숏과 이미지 순번·형식만 데이터로 싣는다(해시·키 없음). 출력 칸의 `uncertain=true`는 값이 있을 때 `UNCERTAIN_CELL`이 된다.
5. 결과는 TEXT와 같은 검증(열 소속·행 수·숫자 범위·크기 상한)을 거쳐 `JobOutcome`으로 낸다. 바이트·출력 원문은 로그·결과에 남기지 않는다.
IMAGE는 운영자가 개인정보 제거를 확인한 사이즈표 자산의 **정확한 바이트 해시**를 승인한 경우에만 허용한다. 승인 뒤 자산이 바뀌면 다시 승인해야 한다
(생성 시 409 `015`, 생성 작업이 읽는 시점 410 `016`).
상품 본문의 `img[src]`는 후보를 식별하는 참조다. 확인과 생성은 관리 저장소를 키로 읽어 소속, 크기, magic bytes로 판별한 형식과 ETag 조건을 확인한다. 임의 외부 URL로 요청을 보내지 않는다.
[이관 가이드 §9 D5](migration-guide.md#d5-관리-이미지-참조-치환-678)는 원본 취득·관리 키 발급과 이관 초안 · 등록된 상품 본문의 치환을 다룬다. D5 이미지로 새 IMAGE 초안을 제출하려면 그 이미지가 현재 상품의 본문에 있어야 한다. 후보 조회·확인·생성은 기능 플래그가 켜져 있어야 하며, 생성 요청에는 운영자의 개인정보 제거 확인과 정확한 바이트 해시 승인이 필요하다. D5에는 최대 10 MiB를 적재할 수 있지만 IMAGE의 객체 읽기 상한은 5 MiB다. 관리 키를 확인할 수 있는 이미지 중 운영자가 개인정보 제거를 확인한 이미지만 IMAGE로 제출한다.

수용한 위험(IMAGE PR1 검토):

- 본문의 `products/media/…` 키는 이미 공개 확정된 미디어 객체라 업로더 소속을 보지 않는다. 이 상품 본문에 실려 있으면 후보로 인정한다.
- 일괄 생성은 요청 시작 때 조회한 상품·갤러리 스냅숏으로 각 항목의 소속을 판정한다. 요청 중 본문을 편집하면 새 요청의 후보에 반영된다.
- 초안을 만든 뒤 상품에서 뗀 이미지도 초안이 `REQUESTED`이고 7일 보관 안이며 해시가 같으면 생성에 쓰인다. 중단이 필요하면 플래그를 닫는다.
- `previewUrl`은 이미 고객에게 공개된 주소라 "어드민 응답에 스토리지 키 없음" 원칙의 예외다(공개 주소에 키 경로가 드러난다). 외부 주소는 싣지 않는다.

## 5. 검증·배포 경계

- 단위: 누락·이상 치수, 템플릿 매핑, 숫자·단위, 구조화 응답 거절, 개인정보 가림과 입력 차단.
- product DB: 멱등 키 경합, 초안·차트 revision, 중복 적용, 수동 편집 경합, 행·칸 전체 롤백과 실제 PostgreSQL DDL.
- operations DB: 완료 뒤 같은 draft 등록 재생, 중복 작업 억제, lease 만료·취소 경합, 실패 재시도와 job 완료 알림.
- 통합: 등록 응답 유실, 결과 조회 장애, 작업은 성공했으나 product가 일시 중단된 경우, 일괄 부분 실패와 재시도.
- 완료 기준(#217): `SizeChartDraftCompletionTest`가 TEXT·IMAGE 각각 초안 생성 → 결과 반영(refresh) → 적용 → 상품 사이즈표 교체를
  실제 Facade·저장소(H2)로 확인한다. operations 등록·결과 조회만 스텁이고 결과 JSON은 operations 검증기의 출력 모양과 같다(AI 미호출).
  IMAGE는 생성 입력에 스토리지 키가 없고, `UNCERTAIN_CELL` 확인 없이는 값을 고쳐도 적용되지 않는 것까지 본다.
  operations IMAGE 핸들러(바이트 읽기·해시 재검증·AI 스텁)는 `SizeChartGenerationImageJobProcessorTest`가 본다.
- 보안: ADMIN 역할·internal 허용 호출자, 이미지 소속·형식·용량, 로그·감사에 개인정보·바이트·서명 URL 없음.

새 엔티티와 revision 컬럼의 실제 운영 DDL은 PostgreSQL 17 생성 스냅숏으로 확인해 해당 PR 본문에 싣는다.
운영 DB에 additive DDL을 먼저 적용하고 모든 인스턴스를 호환 바이너리로 바꾼 뒤 기능을 연다.
메시징·AI 또는 필요한 내부 서비스가 꺼져 있으면 작업을 성공한 것처럼 응답하거나 초안을 자동 적용하지 않는다.
