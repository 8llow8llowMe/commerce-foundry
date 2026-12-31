# 전시 · 룩 미디어 업로드 (#508 이미지 · #796 영상)

product-service의 mediaupload 컨텍스트가 어드민 공용 이미지 업로드와 메인 전시 영상 업로드의 발급 · 확정을 맡는다.
기존 전시 · 룩 저장 API는 공개 URL을 받는다. 상품 등록 · 수정의 이미지 첨부 계약(#9)과 별도다. DB 변경, 발급 원장, 참조 추적, GC 스케줄러는 없다.

## API와 FE 흐름

| | 이미지 (#508) | 영상 (#796) |
|---|---|---|
| 발급 | `POST /api/v1/admin/displays/image-uploads` | `POST /api/v1/admin/displays/video-uploads` |
| 확정 | `POST /api/v1/admin/displays/image-uploads/{uploadKey}/confirm` | `POST /api/v1/admin/displays/video-uploads/{uploadKey}/confirm` |
| 형식 | JPEG(image/jpeg) · PNG(image/png) · WebP(image/webp) | MP4(video/mp4)만. webm 등은 후속 |
| 크기 | 1바이트~10MiB | 1바이트~100MiB |
| 업로드 키 | `{UUID}.{jpg\|png\|webp}` | `{UUID}.mp4` |
| 시그니처 | storage-core `ImageFormat` 앞 12바이트 | ISO BMFF `ftyp` box, 앞 128바이트 (`Mp4Signature`) |
| 쓰는 곳 | 전시 MEDIA IMAGE의 pcUrl/mobileUrl, 전시 VIDEO의 pcPosterUrl/mobilePosterUrl, 룩 image.url | 전시 MEDIA VIDEO의 pcUrl/mobileUrl |
| 감사 | `MEDIA_IMAGE_UPLOAD_ISSUE` · `MEDIA_IMAGE_UPLOAD_CONFIRM` | `MEDIA_VIDEO_UPLOAD_ISSUE` · `MEDIA_VIDEO_UPLOAD_CONFIRM` |

1. `CATALOG_MANAGE` 권한이 있는 운영자(ADMIN · OWNER) JWT로 발급 API에 `{contentType, contentLength}`를 보낸다.
2. 201 `Response` 봉투의 `{uploadKey, uploadUrl, method, headers, expiresAt}`를 읽고, 반환한 메서드와 헤더로 파일을 스토리지에 직접 PUT한다.
3. 같은 운영자 JWT로 확정 API를 호출한다. 본문은 없다.
4. 200 `Response` 봉투의 `{publicUrl, contentType, contentLength}`에서 publicUrl을 위 표의 쓰는 곳에 넣는다.

발급 · 확정 성공 응답은 `Cache-Control: no-store`다. 서명 URL, 헤더, 업로드 키를 로그에 남기지 않는다.
치수 width/height는 기존 선택 필드다. 서버가 파일의 치수를 해석하지 않으므로 모르면 생략한다.
MIME은 앞뒤 공백 제거 · 소문자 정규화 후 서명한다. 파라미터(`;codecs=…`)가 붙은 MIME은 받지 않는다.
SVG, GIF, QuickTime(mov), webm, 기타 파일은 지원 대상이 아니다. 확정 전에 전시/룩을 저장하지 않는다. FE 계약 검토 담당은 seonghoho다.

### 영상 VIDEO 저장 흐름과 대표 사진

전시 VIDEO는 영상 주소와 PC 대표 사진(pcPosterUrl, 필수)이 있어야 저장된다. **대표 사진(포스터)은 이미지 업로드 API를 그대로 쓴다** — 포스터 전용 API는 없다.

1. 영상 파일을 영상 API로 발급 → PUT → 확정해 publicUrl(`.mp4`)을 받는다.
2. PC · 모바일 대표 사진을 이미지 API로 발급 → PUT → 확정해 publicUrl을 받는다.
3. 전시 섹션 저장 요청의 MEDIA에 `mediaType=VIDEO`, `pcUrl`(모바일이 따로 있으면 `mobileUrl`)에 영상 URL,
   `pcPosterUrl`(모바일이 따로 있으면 `mobilePosterUrl`)에 사진 URL을 넣는다.

두 API의 공개 URL은 모두 `store.media.public-base-url` 아래라 전시 저장의 MediaUrlPolicy와 500자 제한을 통과한다.
전시 · 룩 저장은 주소의 확장자와 mediaType을 대조하지 않는다 — 영상 URL을 IMAGE · 포스터 칸이나 룩 image.url에 넣지 않게 FE가 칸별로 맞는 API의 결과만 넣는다.

## 소유권과 검증

클라이언트에는 lowercase canonical UUID와 종류별 확장자로 된 basename만 돌려준다.
source는 서버가 JWT actorId로 `uploads/display-media/{actorId}/{UUID}.{ext}`를 재구성한다.
다른 관리자의 키를 써도 자신의 namespace만 조회하므로 없는 객체와 같은 404다.
임의 사용자 ID, 전체 스토리지 경로, 외부 URL을 입력받지 않는다.

확정은 HEAD 존재 여부, 실제 크기(종류별 상한), 키 확장자와 HEAD MIME 일치, 비어 있지 않은 strong quoted ETag를 검증한다.
magic bytes는 조건부 range로 읽고 판별 결과를 키 형식 · HEAD MIME과 비교한다. 발급 때의 contentLength와 확정 때의 HEAD 크기 모두 상한을 본다
(서명에 길이가 들어가도 강제 여부가 스토리지마다 달라서다).
range와 copy 모두 HEAD의 opaque ETag를 따옴표까지 그대로 조건에 전달한다.
두 호출 중 원본이 바뀌면 409이며 다시 확정해야 한다. 검증하지 않은 바이트를 공개하지 않는다.

### MP4 시그니처 (`Mp4Signature`)

앞 128바이트를 읽어 ISO BMFF `ftyp` box를 본다. 확장자 · HEAD MIME만 믿지 않는다.

- 오프셋 0~3 box size(big-endian), 4~7 `ftyp`, 8~11 major brand, 12~15 minor version, 16~ compatible brand 4바이트씩
- box size는 16 이상 128 이하이고 4의 배수이며 box 전체가 읽은 범위 안에 있어야 한다. size 0(파일 끝까지) · 1(64비트 largesize)은 거절한다.
  일반 인코더(ffmpeg · HandBrake · Premiere)의 ftyp은 32바이트 안팎이고 128바이트면 compatible brand 28개까지 담는다.
- major brand는 4바이트 출력 가능 ASCII여야 한다. 출력 불가 compatible brand(0 패딩 등)는 거절하지 않고 판정에서 뺀다.
- major brand가 MP4 계열이면 받는다. 아니면 major가 MP4가 아닌 같은 계열 형식이 아니고 compatible brand 중 하나가 MP4 계열일 때 받는다
  (예: Sony XAVC S의 major `XAVC` + compatible `mp42`).

| 구분 | brand | 근거 |
|---|---|---|
| MP4 계열 | `isom` · `iso2`~`iso9` | ISO/IEC 14496-12 (ISO BMFF) 기본 brand와 판(edition)별 brand |
| | `mp41` · `mp42` | ISO/IEC 14496-14 (MP4 file format) v1 · v2 |
| | `avc1` | ISO/IEC 14496-15 (AVC file format) |
| | `dash` | ISO/IEC 23009-1 (MPEG-DASH) |
| | `M4V ` · `M4VH` · `M4VP` | Apple iTunes 영상 (MP4RA 등록) |
| | `MSNV` | Sony PSP MP4 (MP4RA 등록) |
| major이면 거절 | `qt  ` | QuickTime (video/quicktime) — 아이폰 기본 녹화(mov)는 MP4로 내보내야 한다 |
| | `M4A ` · `M4B ` · `M4P ` | iTunes 음성 (audio/mp4) |
| | `mif1` · `msf1` · `heic` · `heix` · `hevc` · `hevx` · `heim` · `heis` · `hevm` · `hevs` · `avif` · `avis` | HEIF · AVIF 정지 이미지 · 이미지 시퀀스 (ISO/IEC 23008-12 등) |
| | `crx ` · `jp2 ` · `jpx ` · `jpm ` · `mjp2` | Canon RAW, JPEG 2000 계열 (ISO/IEC 15444) |
| | `3g` 로 시작 | 3GPP · 3GPP2 (video/3gpp) |

이 판별은 브라우저가 재생할 만한 MP4 컨테이너인지 거르는 것이지 전체 디코딩 · 코덱(H.264/H.265/AV1) 검증이 아니다.
맨 앞이 ftyp이어야 하므로 HTML · SVG로 시작하는 폴리글롯은 통과하지 못한다. 그 뒤의 방어는 이미지와 같다 — 복사본 Content-Type 고정, 공개 도메인의 nosniff · origin 분리.
moov box가 파일 끝에 있으면(faststart 아님) 재생 시작이 늦을 수 있다. 서버는 이를 검사하지 않으므로 운영자는 웹용(faststart)으로 내보낸다.

### 공개 키

공개 키는 `products/media/{actorId}/{UUID}/{SHA256(opaque ETag UTF-8)}.{ext}`다.
`media`는 숫자 상품 ID와 구분되는 예약 segment다. 이 해시는 ETag의 namespace 구분값이며 콘텐츠 checksum이 아니다.
같은 ETag로 순차 · 동시 확정하면 같은 URL과 같은 representation을 만들고, 다른 ETag는 새 URL을 만든다.
COPY는 검증된 정규 MIME과 `public, max-age=31536000, immutable`로 메타데이터를 교체한다.
복사 전에 URL 500자 제한과 기존 MediaUrlPolicy를 확인한다. storage.public-base-url과 store.media.public-base-url이 어긋나면 503이며 복사하지 않는다.

**영상도 이미지와 같은 prefix(`uploads/display-media/` · `products/media/`)를 쓴다 (#796 결정).** 확장자(`.mp4`)로만 구분한다.

- 안전하다 — UUID는 발급마다 서버가 새로 만들고, 각 API의 basename 검증이 자기 종류의 확장자만 받는다. 이미지 API로 `.mp4` 키를, 영상 API로 이미지 키를 확정할 수 없다(400).
  확정은 키 형식 · HEAD MIME · 시그니처가 모두 맞아야 하므로 같은 prefix에 다른 종류의 바이트를 올려도 공개되지 않는다.
- 운영 정책을 새로 만들지 않는다 — 원본은 기존 `uploads/` 1일 lifecycle, 공개본은 기존 `products/*` 익명 GET 정책을 그대로 탄다. 새 예약 segment도 늘지 않는다.
- 상품 초안 이미지(#359)의 관리 키 패턴은 `.{jpg|png|webp}`만 받으므로 같은 prefix의 `.mp4`는 상품 이미지로 고정되지 않는다(`031`).
- 영상만 따로 저장량을 보려면 prefix가 아니라 접미 `.mp4`로 집계한다.

| 상태 | 이미지 | 영상 |
|---|---|---|
| 잘못된 basename | HTTP 경로 검증은 400 MEDIA_UPLOAD_106, 내부 호출의 방어 검증은 MEDIA_UPLOAD_002 | 400 MEDIA_UPLOAD_110, 방어 검증은 MEDIA_UPLOAD_002 |
| 형식 위반 (MIME · 확장자 · 시그니처) | 400 MEDIA_UPLOAD_003 | 400 MEDIA_UPLOAD_009 |
| 크기 위반 | 400 MEDIA_UPLOAD_004 | 400 MEDIA_UPLOAD_010 |
| 객체 없음 · 다른 관리자 namespace | 404 MEDIA_UPLOAD_001 | 404 MEDIA_UPLOAD_008 |
| range/copy ETag 변경 | 409 MEDIA_UPLOAD_005 | 409 MEDIA_UPLOAD_005 |
| 스토리지 비활성 | 503 MEDIA_UPLOAD_006 | 503 MEDIA_UPLOAD_011 |
| strong ETag 없음 · URL 설정 불일치 · 기타 스토리지 실패 | 503 MEDIA_UPLOAD_007 | 503 MEDIA_UPLOAD_012 |
| 깨진 JSON | 400 PRODUCT_100 (서비스 공통 ValidationErrorSupport) | 같음 |
| 요청 MIME 필수 · 형식 | MEDIA_UPLOAD_101 · 102 | MEDIA_UPLOAD_107 · 108 |
| 요청 길이 필수 · 최소 · 최대 | MEDIA_UPLOAD_103 · 104 · 105 | MEDIA_UPLOAD_103 · 104 · 109 |

001~007 · 101~106은 이미지 API의 기존 계약 그대로다. 영상은 문구가 종류를 말하는 코드를 따로 두고, 종류와 무관한 002 · 005 · 103 · 104는 같이 쓴다.

## 보관과 운영

확정 후 source를 즉시 삭제하지 않는다. COPY 응답이 유실되어도 동일 업로드 키로 재시도할 수 있어야 한다.
source는 기존 `uploads/` 1일 lifecycle(#451)의 대상이다. 운영자가 실제 MinIO/S3에 해당 정책을 적용해야 하며
애플리케이션이 정책을 설치하거나 삭제를 실행하지 않는다. 1일 경과는 삭제 대상이 되는 시점이며 스토리지 scan에 따라 실제 삭제는 지연될 수 있다.
정책이 미설정이면 미확정/확정 원본 모두 계속 쌓인다. 배포 후 lifecycle 적용과 삭제 추이를 운영에서 확인한다.

공개 copy는 참조 추적이 없어 미참조 · 이미지 교체 · 전시/룩 삭제 이후에도 자동 삭제하지 않는다.
누적 저장 비용을 관찰하고 보관/정리 정책을 별도로 운영한다. 고객 조회나 DB 행 삭제가 파일 삭제를 의미하지 않는다.
브라우저 PUT을 위해 스토리지 CORS에 실제 어드민 origin, PUT 및 반환된 서명 헤더를 허용해야 한다.
공개 미디어는 사용자 인증 쿠키와 분리된 origin으로 제공하고, CDN/스토리지에서 올바른 Content-Type과
`X-Content-Type-Options: nosniff`를 설정한다. 앱 코드가 이 외부 설정까지 적용했다고 간주하지 않는다.

### 영상의 저장 · 전송 비용 (#796)

파일당 상한이 이미지(10MiB)의 10배인 100MiB라 같은 운영 방식에서도 비용이 크게 늘어난다.

- **저장** — 확정 한 번에 원본(lifecycle 전까지)과 공개본이 함께 있어 최대 약 200MiB를 잠시 차지하고, lifecycle 뒤에도 공개본 100MiB가 남는다.
  영상을 바꿀 때마다 새 공개본이 생기고 **GC가 없어 지난 공개본은 지워지지 않는다.** 미확정 업로드도 lifecycle이 없으면 그대로 쌓인다.
- **전송** — 메인 HERO 영상은 방문마다 내려받는다. 100MiB 영상이면 방문 1,000회에 최대 약 100GiB의 egress다.
  immutable cache와 CDN이 반복 전송을 줄이지만 첫 전송 · 캐시 만료 · 다른 기기는 다시 내려받는다. 브라우저 재생은 Range 요청을 쓰므로 CDN/스토리지가 Range를 지원해야 한다.
- **운영 권장** — 상한은 안전 한도이지 권장 크기가 아니다. HERO용 짧은 루프 영상은 H.264 · 웹용(faststart)으로 압축해 수 MiB~수십 MiB로 올린다.
  저장 용량과 egress를 대시보드에서 관찰하고, 미참조 공개본 정리(GC)는 별도 이슈로 다룬다.
- **서버 측 복사** — 확정의 COPY는 스토리지 안에서 일어나지만 CopyObject 응답은 복사가 끝난 뒤 오므로,
  100MiB 객체는 `storage.read-timeout`(product-service 5초)과 `storage.api-call-timeout`(8초) 안에 끝나야 한다(대략 20MiB/s 이상).
  실제 dev 스토리지의 100MiB 확정 시간은 아직 재지 않았다 — 재어 보고 모자라면 copy 전용 타임아웃을 후속으로 둔다.
  느린 스토리지에서 시간이 넘으면 503(MEDIA_UPLOAD_012)이고, 같은 업로드 키로 다시 확정하면 같은 공개 키로 복사를 다시 시도한다.

## 감사와 계층

Controller → AdminUseCase → AdminFacade → Processor → StoragePort/Adapter, Info → Presenter → Response를 따른다.
이미지 · 영상은 Controller · UseCase · Facade · Presenter · 요청/응답 DTO를 따로 두고, `MediaUploadProcessor` · `MediaStoragePort` · `MediaStorageAdapter`를 같이 쓴다.
종류별 차이 중 형식 · 크기 상한 · 키 확장자 · 시그니처는 domain의 `MediaKind` · `MediaFormat` · `MediaUploadKey` · `Mp4Signature`가 정하고, 종류별 오류 코드 선택은 application의 `MediaUploadErrorCode`가 정한다.
확정 검증(크기 · MIME · 시그니처)은 HEAD → 조건부 range → 조건부 copy를 같은 ETag로 묶어야 하므로 어댑터가 한 번에 한다.
Facade는 NOT_SUPPORTED로 호출자의 DB 트랜잭션도 중단하여 외부 I/O 동안 트랜잭션을 잡지 않는다.
storage-core 타입은 out adapter 내부에서만 쓴다. 스토리지 예외 원인 · SDK 메시지는 응답/로그에 넣지 않는다.
감사는 기존 ProductAdminAuditProcessor만 사용한다.
`MEDIA_IMAGE_UPLOAD_*` · `MEDIA_VIDEO_UPLOAD_*`는 actorMemberId, action, target, result 네 칸을 기록한다.
target은 `media-upload:<UUID>`이고 식별자가 없는 실패는 `-`다. URL, ETag, 전체 키, MIME, 바이트, 헤더는 감사에 넣지 않는다.
요청 검증 실패 · 401 · 403은 UseCase에 도달하지 않으므로 업무 감사가 없다.

## 대용량 멀티파트 업로드 (#1820)

어드민 전용 경로는 `/api/v1/admin/displays/multipart-uploads`다. 모든 요청에 카탈로그 관리 권한(`CATALOG_MANAGE`)을 요구하고, 세션 단위 요청은 JWT의 사용자와 세션 소유자가 일치해야 한다. 멀티파트 완료 직후에는 비공개 격리 상태인 `UPLOADED`를 반환한다. 조회와 완료 재요청에서 기존 `status`와 함께 `scanStatus`로 검사 상태 `READY` 또는 `REJECTED`를 확인할 수 있다.

| 방법과 하위 경로 | 요청 | 응답과 동작 |
| --- | --- | --- |
| `POST /` | UUID `Idempotency-Key`, `contentType`, `contentLength` | 이미지 JPEG·PNG·WebP는 최대 800 MiB, MP4는 최대 1 GiB다. 같은 소유자·키·요청은 기존 세션을 반환한다. |
| `GET /{sessionId}` | 세션 UUID | 소유자의 상태, MIME, 예상 바이트, part 크기·개수와 만료를 반환한다. |
| `GET /{sessionId}/parts` | 세션 UUID | 만료 전 `UPLOADING` 세션에서 저장소 확인을 마친 조각을 `parts: [{partNumber, contentLength, etag, checksumSha256}]`로 반환한다. 조각 번호 오름차순이며 새로 발급할 URL은 별도 API로 요청한다. |
| `POST /{sessionId}/parts/{partNumber}` | 해당 조각 바이트의 `checksumSha256` 표준 Base64 | `partNumber`, `contentLength`, PUT `method`, `uploadUrl`, 필수 `headers`, URL `expiresAt`를 반환한다. 최초 발급한 번호별 체크섬은 재발급 때 유지한다. |
| `POST /{sessionId}/complete` | 조각 응답에서 받은 `parts: [{partNumber, etag}]` | 서버가 ListParts의 실제 번호·크기·체크섬·ETag를 대조하고 조립 후 HEAD를 검증한다. 같은 요청의 재시도로 완료 상태를 확인할 수 있다. |
| `DELETE /{sessionId}` | 세션 UUID | 진행 중 세션의 미완료 multipart를 Abort하고 예약을 해제한다. 원격 정리 실패 건은 재시도한다. |

브라우저는 32 MiB 단위로 자르고 마지막 조각만 남은 크기로 전송한다. 응답의 체크섬 헤더를 붙여 서버가 발급한 URL에 해당 크기의 Blob을 보낸다. Host와 Content-Length는 브라우저가 자동으로 보낸다. 만료 후에는 기존 번호·체크섬으로 URL을 다시 발급할 수 있으며, PUT 응답의 ETag를 브라우저에서 읽을 수 있도록 서명 대상 엔드포인트의 CORS를 설정해야 한다. URL과 헤더는 비밀로 다루고 중앙 로그에 남기지 않는다.

재개할 때는 같은 파일을 선택하고 `GET /{sessionId}/parts`를 호출한다. 조회한 조각의 크기와 SHA-256을 선택한 파일과 대조하고, 일치하는 조각은 전송을 건너뛴다. 체크섬이 다른 파일을 선택했다면 새 세션을 만든다. 같은 파일의 빠진 조각만 URL을 발급받아 전송한 뒤, 조회 응답과 새 PUT 응답의 ETag를 함께 완료 요청에 보낸다. 조회 목록에는 길이·고정 SHA-256·ETag가 검증된 조각만 들어가며 업로드가 시작되지 않았으면 `parts`가 빈 배열이다. 기능이 활성화돼 있으면 신규 URL 발급을 중지한 상태에서도 기존 세션의 조각을 조회할 수 있다. 만료되었거나 상태가 `UPLOADING`이 아니면 `MULTIPART_UPLOAD_007`(409), 저장소 조회가 실패하면 `MULTIPART_UPLOAD_013`(503)이다.

기본값은 URL 10분, 세션 24시간, 소유자별 진행 세션 3개·진행 중 예약량 3 GiB, 환경 전체 20 GiB, part당 URL 발급 10회다. `MULTIPART_UPLOAD_` 접두사의 `URL_TTL`, `SESSION_TTL`, `OWNER_MAX_ACTIVE_SESSIONS`, `OWNER_MAX_BYTES`, `ENVIRONMENT_MAX_BYTES`, `PART_ISSUE_LIMIT`로 조정한다. 객체 크기와 part 크기는 `IMAGE_MAX_BYTES`, `VIDEO_MAX_BYTES`, `PART_SIZE`로 설정한다. 게이트웨이의 part 상한은 32 MiB이며 세션당 최대 128 part를 발급한다.

사용자 바이트 한도와 동시 세션 한도는 모두 `CREATING`, `UPLOADING`, `COMPLETING`, `CANCELING` 상태로 집계한다. `UPLOADED`로 확정되면 검사·격리 정산을 기다리는 동안에도 사용자 한도에 해당 세션을 포함하지 않는다. 다른 진행 세션과 환경 전체 한도에 여유가 있으면 같은 관리자가 다음 상품·소개 미디어 업로드를 예약할 수 있다. 환경 전체 한도는 완료 후에도 회수되지 않은 격리 원본과 승인본이 남은 세션을 포함한다.

미존재·타인 세션은 `MULTIPART_UPLOAD_002`(404), 용량·동시 세션 한도는 `_005`(409), 진행 중인 완료·취소·정리 동작과 충돌하면 `_015`(409), part 발급 한도는 `_011`(429), 스토리지 장애는 `_013`(503)이다.

### 개발 배포 준비

1. 개발 DB에 세션·quota 원장과 quota 기준 행을 준비한다. 전용 비공개 격리 버킷의 서비스 계정에만 버킷 수준의 `s3:ListBucketMultipartUploads`와 `s3:ListBucket`, `quarantine/*` 객체 수준의 `s3:PutObject`, `s3:ListMultipartUploadParts`, `s3:AbortMultipartUpload`, `s3:GetObject`를 부여한다. `s3:ListBucket`은 내부 HEAD가 미존재 객체를 404로 구분하는 데 필요하다. 실제 버킷 정책으로 HEAD·ListParts·Abort를 검증하고, 공용 라우트에서는 part PUT과 승인된 CORS 사전 요청만 허용한다. [적용 DDL](../service/product-service/src/test/resources/ddl/product-multipart-upload.sql) · [S3 API 권한](https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-with-s3-policy-actions.html) · [HeadObject 응답](https://docs.aws.amazon.com/AmazonS3/latest/API/API_HeadObject.html)
2. 기존 개발 백엔드 배포의 Vault 경로에 `MULTIPART_UPLOAD_ENDPOINT`(서버 직접 요청), `MULTIPART_UPLOAD_PRESIGN_ENDPOINT`(브라우저 PUT), `MULTIPART_UPLOAD_REGION`, `MULTIPART_UPLOAD_BUCKET`, `MULTIPART_UPLOAD_ACCESS_KEY`, `MULTIPART_UPLOAD_SECRET_KEY`를 준비한다. Java SDK의 서명된 Host·경로·쿼리와 일치하는 CORS·게이트웨이 경로를 확인한다.
3. 연결과 DDL을 검증한 뒤 `MULTIPART_UPLOAD_ENABLED`를 켜고, 신규 발급 검증을 시작할 때 `MULTIPART_UPLOAD_ISSUE_ENABLED`를 켠다. 신규 발급만 중단할 때는 뒤의 스위치를 끄고, 기존 세션의 조회·완료·취소와 정리가 마무리될 때까지 기반 기능을 유지한다. 두 설정의 기본값은 `false`이며 운영 Compose도 두 플래그를 `false`로 고정한다.

개발 프로필의 `ddl-auto: update`가 먼저 두 테이블을 생성했다면 적용 DDL과 실제 테이블·제약·인덱스를 대조한다. 일치하는 경우 기존 테이블을 다시 생성할 필요 없이 `INSERT INTO product.multipart_upload_quota (id) VALUES (1) ON CONFLICT (id) DO NOTHING;`으로 기준 행을 준비한다. 스키마에 차이가 있으면 필요한 변경을 검토한 뒤 발급을 켠다.

만료 작업은 MinIO의 직접 Abort API로 정리한 뒤 예약을 해제한다. 스토리지 조립은 끝났지만 완료 응답을 받지 못한 경우 서버가 고유한 격리 객체의 HEAD를 대조해 복구한다. 완료된 격리 바이트는 저장소 총량 계산에 포함한다. 격리한 동일 MinIO 이미지와 SDK 2.55.11에서 SHA-256을 포함한 두 part 조립, 완료 후 HEAD, 동일 upload ID의 재완료 응답(404), 같은 key 반복 Abort를 확인했다. 실제 앱 경유 800 MiB·1 GiB 브라우저 업로드는 이후 개발 배포에서 검증한다. [Infra 앱·Worker 계약](https://github.com/8llow8llowMe/infra/blob/main/security-gateway/docs/multipart-application-contract.md) · [MinIO 검증 기록](https://github.com/8llow8llowMe/infra/issues/84#issuecomment-7899556063)

개발 검증 중에는 격리 객체 수·총량, 만료 정리 실패와 세션 테이블 증가를 확인한다. 운영 발급을 시작하기 전에 검사 결과별 격리 보존 기간, 최대 객체 수, 만료·취소된 세션의 멱등 키 보존 기간, 고아 업로드의 대조와 정리 절차를 확정한다.

## 검증 범위

MediaStorageAdapterTest는 이미지 · 영상의 형식 · 크기 · ETag · 조건부 range/copy · 설정 불일치 · 재시도 · 동시 확정과 delete 무호출, 종류별 오류 코드를 검증한다.
Mp4SignatureTest는 허용 · 거절 brand, box size 경계(16 · 128 · 4의 배수 · size 0/1), 잘린 box, 비 ASCII brand, PNG · HTML · WebM 시그니처 거절을 검증한다.
MediaUploadKeyTest와 MediaImageUploadAdminFacadeTest · MediaVideoUploadAdminFacadeTest는 basename, 종류 간 키 · MIME 분리, MIME 정규화, 실패 번역,
감사와 민감정보 출력 방지를 검증한다.
MediaImageUploadFlowIntegrationTest는 실제 signed JWT와 H2로 발급/확정 후 치수 없이 전시 · 룩에 저장하고 고객 조회에 같은 URL이 나오는 흐름을 검증한다.
MediaVideoUploadFlowIntegrationTest는 영상 요청 검증 코드(107~110 · 103 · 104)와 100MiB 경계, 영상 확정 + 이미지 API로 올린 대표 사진으로
전시 VIDEO를 저장하고 고객 조회에 같은 영상 · 포스터 URL이 나오는 흐름, 다른 관리자 404 · HEAD 크기 초과 · 시그니처 위반을 검증한다.
이 테스트들은 ObjectStorageClient를 대체한다. 실제 스토리지의 CORS, CDN 헤더, lifecycle 실행 및 운영 삭제 시점은 검증하지 않는다.

MediaStorageRoundTripTest는 Docker가 있을 때 실제 MinIO와 서명 PUT → 확정 COPY → 익명 공개 GET을 이미지(PNG)와 영상(MP4) 각각 왕복하고,
기존 products/* 공개 정책으로 products/media/*는 200, uploads/display-media/*는 403인 것을 검증한다.
서명 조건/바이트/MIME/cache와 원본 보존을 검증하는 magic-byte fixture이며 전체 이미지 · 영상 디코딩 · 치수 추출 검증은 아니다.
Docker 없는 로컬은 건너뛰고 CI에서는 Docker가 필수다. 스토리지와 공개 URL은 테스트 JVM의 `127.0.0.1` 임시 포트를 사용한다.
이 포트의 TCP 중계는 서명된 요청을 Testcontainers가 노출한 실제 MinIO 호스트와 포트에 바이트 그대로 전달한다.
원본은 인증 HEAD와 MinIO의 객체 버전·삭제 마커로 확인한다.

### 멀티파트 API와 실제 스토리지

`MultipartUploadRoundTripTest`는 PostgreSQL 17, 기존 테스트에 고정한 MinIO 이미지, 내장 Kafka, 테스트용 서명 JWT로 어드민 API와 결과 소비를 검증한다. 세션과 URL을 발급하고 5 MiB 조각과 작은 마지막 조각을 서명된 PUT으로 전송한다. 첫 조각을 전송한 뒤 조회에서 받은 ETag로 업로드를 재개한다. 완료·재완료·상태 조회, 조립 바이트, 취소된 결과 무시, 커밋된 결과의 승인본 바이트와 익명 조회 403, 요청 권한과 세션 소유자, 취소 후 MinIO Abort와 할당량 재사용을 확인한다.

Docker가 있는 환경에서 `./gradlew :service:product-service:test --tests '*MultipartUploadRoundTripTest' --no-build-cache`로 실행한다. 개발 배포에서는 브라우저의 CORS·ETag 노출·중단 재개와 800 MiB·1 GiB 실제 미디어 전송을 게이트웨이 경유로 확인한다.

### 격리 검사 요청 Outbox

`MULTIPART_UPLOAD_SCAN_REQUEST_ENABLED`는 기본값이 `false`이며 현재 운영 Compose는 `false`로 고정한다. 켜면 검증된 객체의 첫 `UPLOADED` 전이와 같은 DB 트랜잭션에서 `product.outbox` 행을 기록한다. v1은 조립 응답을 잃어도 격리 키의 객체를 확인해 정상 완료와 같은 상태 전이를 사용할 수 있다. v2의 응답 유실은 아래 원본 버전 근거에 따라 처리한다. 이미 완료된 세션을 조회하거나 완료를 재전송해도 새 Outbox 행을 만들지 않는다. Outbox 기록 실패 시 세션 전이를 롤백하고, MinIO에 이미 조립된 객체는 격리 공간에 보존한다.

| 항목 | 값 |
| --- | --- |
| Kafka 토픽 | `commerce-foundry.<env>.product.multipart-upload-scan-requested` |
| Kafka 키 및 집계 ID | 업로드 세션 UUID |
| 이벤트 | `multipart-upload-scan-requested`, 기본 스키마 버전 `1`, 원본 버전 지정 세션은 `2` |
| 페이로드 | `sessionId`, `objectKey` (`quarantine/<sessionId>`), `expectedContentType`, `expectedBytes` |

Worker는 실행 환경의 격리 버킷 설정으로 객체를 찾는다. 예상 타입은 업로드 시 검증한 선언 값으로, Worker가 검사한 실제 파일 형식을 보장하지 않는다. 중복 전달은 세션 UUID로 멱등 처리한다. 서명 URL, S3 multipart upload ID, 사용자 식별자나 인증정보는 전송하지 않는다.

이 플래그는 활성화 전 완료 세션을 역발행하지 않는다. 비활성화 후에도 이미 커밋된 Outbox 행은 릴레이 정책에 따라 전달된다.

### 격리 검사 결과와 승인 상태 (#1946)

- 검사 요청 이벤트 UUID를 Outbox·세션과 한 트랜잭션으로 저장한다. 결과는 `commerce-foundry.<env>.product.multipart-upload-scan-result`의 커밋된 레코드만 소비한다. 그룹 이름은 결과 토픽 이름과 같다. 검사 정책 버전은 1을 유지한다. Kafka 키·세션 UUID·원래 요청 이벤트 UUID를 대조하고 v2에서는 원본 버전도 일치해야 한다.
- Worker 결과는 `schemaVersion`, `policyVersion`, `sessionId`, `sourceEventId`, `decision`, `reason`, `attempts`를 담은 JSON이다. `PASS`에는 `bytes`, `contentType`, 소문자 16진수 `contentSha256`이 추가된다. 최종 판정과 `product.processed_event`는 함께 커밋한다. 같은 결과는 재처리해도 한 번만 반영하며 기존 판정과 충돌하면 DLT로 보낸다.
- `PASS`일 때 선언된 크기와 MIME을 확인하고, 전용 비공개 버킷의 `approved/v1/<sessionId>`로 복사한다. 서비스는 승인본을 읽으면서 크기·MIME·전체 SHA-256을 검증하고 DB에 승인 상태를 기록한다. 확인에 실패한 바이트는 비공개로 남긴다. 검사에서 거부됐거나 무결성이 일치하지 않는 세션은 `REJECTED` 상태로 조회할 수 있다. 저장소 장애 등 재처리 가능한 실패는 결과 토픽의 재시도·DLT 정책을 따른다.
- `READY`는 승인본 검증과 DB 반영을 마쳤다는 뜻이다. 응답은 세션 상태를 제공한다. 다운로드 URL 발급과 전시·룩 게시 연결에는 승인본 불변성 및 제공 권한을 검증하는 후속 기능이 필요하다.
- 격리 원본과 승인본이 함께 남을 수 있으므로 최대 논리 예약량의 두 배를 계획한다. 실제 사용량에는 multipart 잔여분·스토리지 버저닝·복제 및 여유 공간을 별도로 반영한다. 기본 환경 한도 20 GiB라면 이 경로의 현재 객체는 최대 40 GiB까지 차지할 수 있다. 격리 및 승인 prefix의 사용량을 따로 확인한다.

#### 개발 활성화와 장애 대응

1. PR에 포함된 PostgreSQL DDL을 먼저 적용한다. 기존 `kv/commerce-foundry/backend/dev/env`에 `PRODUCT_DEV_KAFKA_SASL_USERNAME`과 `PRODUCT_DEV_KAFKA_SASL_PASSWORD`를 함께 등록한다. 전용 계정 이름은 `commerce-foundry-dev-product-service`다. dev 상품 배포는 두 키가 모두 비어 있고 검사 요청·결과 소비도 꺼져 있으면 공용 Kafka 설정으로 기동한다. 일부 키만 등록하거나 공용 설정으로 검사를 활성화하면 Jenkins가 컨테이너 재생성 전에 중단한다.
   요청 토픽 `Write`는 상품 서비스의 Outbox principal에, 결과 토픽 `Write`는 검사 Worker principal에 한정한다. 환경 접두사에 부여된 공용 `Write` ACL에서 두 토픽을 제외한다. Worker에는 요청 읽기·그룹·요청 DLT 발행 권한을, 상품 서비스에는 결과 읽기·그룹·결과 DLT 발행 권한을 준다. 기존 상품 서비스 메시징의 토픽 권한도 전용 자격증명으로 확인한다.
2. 기존 개발 백엔드 Vault 경로에 `MULTIPART_UPLOAD_SCAN_RESULT_ENABLED`를 준비한다. `MULTIPART_UPLOAD_SCAN_STORAGE_TIMEOUT`의 기본값은 120초다. 이 값은 SDK 호출 및 소켓 읽기의 상한으로 적용되며 서비스는 복사·검증 도중에도 누적 경과 시간을 확인한다. 이미 진행 중인 호출이 반환될 때까지 전체 처리 시간이 이 값을 넘을 수 있으므로 800 MiB·1 GiB 객체를 실제로 시험한다. 상품 계정에만 승인 prefix의 `s3:GetObject`와 `s3:PutObject` 권한을 추가한다. 버저닝을 사용하는 경우 실제 요청에 필요한 `s3:GetObjectVersion`을 상품 계정의 격리·승인 prefix로 제한한다. 실제 상품 계정으로 HEAD·조건부 복사·스트리밍 GET을 확인하고 승인본의 익명 접근을 검증한다. Worker는 격리 원본 읽기만 수행한다. 승인 prefix는 게이트웨이에 열지 않고, 격리 prefix에 허용된 기존 part 업로드와 CORS 정책을 확인한다.
3. 개발에서만 결과 소비를 먼저 켜고 구독 상태와 정상 처리 시간을 확인한다. 다음으로 요청 발행을 켜고 새 세션에서 정상·거부·재전달·복사 후 DB 반영 실패·권한 거부를 시험한다. 운영 Compose에서는 요청·결과 스위치를 모두 `false`로 고정한다.
4. 장애 시 신규 요청 발행을 중지한다. ACL 위반 가능성이나 잘못된 결과가 있으면 소비도 중지한다. 적용한 DDL과 객체를 유지한다. 상품 서비스가 비정상 종료된 경우 5분 승인 작업 락이 만료되기 전에 Kafka 재시도가 소진되어 DLT로 갈 수 있다. 락 만료 및 원인 해결 후 권한 있는 환경에서 DLT와 세션의 요청 UUID·검사 결과를 대조하고, 동일한 결과 레코드만 재전송한다. 예상하지 못한 결과는 [Infra #84](https://github.com/8llow8llowMe/infra/issues/84)의 배포 전 점검 항목으로 기록한다. Kafka 페이로드 전문과 S3 서명 URL은 운영 로그에 남기지 않는다.

#### 검사에 원본 버전 지정

- `MULTIPART_UPLOAD_VERSIONED_SOURCE_ENABLED`는 기본값이 false다. 상품 서비스는 이 설정으로 신규 세션의 검사 모드를 고정한다. 기존 세션의 모드와 v1 이벤트 형식은 유지한다. 공유 dev에서 검사 Worker와 상품 서비스를 배치하더라도 버전 지정 모드는 별도 검증 전까지 꺼 둔다. [Infra Worker 계약](https://github.com/8llow8llowMe/infra/pull/139)
- 신규 v2 세션은 검사 요청 발행이 활성이고 업로드 버킷의 버저닝 상태가 `Enabled`일 때만 예약한다. 상태 미설정, `Suspended`, 조회 권한 오류나 타임아웃은 기존 `MULTIPART_UPLOAD_013`(HTTP 503)으로 반환하며 새 세션·예약량·MinIO 업로드를 만들지 않는다. 기존 멱등 재시도와 생성 응답 복구는 이미 저장된 세션 상태를 사용한다.
- 버킷 상태 조회는 트랜잭션 밖에서 수행한다. 조회 후에는 동일 멱등 키, 사용자와 환경 한도를 다시 확인한다. dev 전용 버킷을 연결할 때 상품 서비스의 업로드 계정에 해당 버킷 ARN의 `s3:GetBucketVersioning`을 부여하고 실제 자격증명으로 조회를 확인한다. 버저닝 조회는 버킷 격리와 쓰기 권한 구성을 판정하는 절차와 별도로 검증한다. [MinIO 권한 실측](https://github.com/8llow8llowMe/infra/pull/141) · [S3 버저닝 조회](https://docs.aws.amazon.com/AmazonS3/latest/API/API_GetBucketVersioning.html)
- v2는 세션 키를 처음 예약한 요청에서만 MinIO 업로드를 생성한다. 동일 멱등 키의 재시도는 같은 객체 키에 이미 열린 업로드가 정확히 한 개일 때만 그 ID를 복구한다. 목록이 비었거나 여러 개면 `STORAGE` 오류로 보류한다. 기존 v1 생성·복구 규칙은 유지된다.
- 업로드 ID가 확인되지 않은 v2 세션은 자동 만료 정리와 취소 정산에서 제외하고 예약량과 활성 세션 수를 유지한다. 업로드 ID가 확인됐으면 취소 시 저장된 ID에 대해서만 중단을 요청한다. 동일 키의 미완료 업로드가 남으면 취소 정산을 보류한다. lease 만료 뒤 늦게 돌아온 응답은 세션을 확정할 수 없다.
- 미확정 생성이 남으면 세션과 MinIO의 정확한 키를 대조한다. 단일 업로드가 확인되고 세션이 유효하면 기존 멱등 키로 복구한다. 세션이 만료됐거나 증거가 불명확하면 수동 확인 대상으로 남기고 예약량을 유지한다. v2를 켜기 전에 상품 서비스만 격리 키를 생성할 수 있도록 실제 dev 버킷의 작성 권한을 검증한다. [격리 쓰기 계정 검증](https://github.com/8llow8llowMe/infra/pull/142)
- v2 세션은 멀티파트 완료 응답으로 확인한 MinIO의 원본 버전 UUID와 ETag를 완료 작업에 귀속시킨다. 저장된 버전을 직접 조회해 길이·MIME·ETag·버전을 대조한 경우에만 완료 상태와 v2 검사 요청을 커밋한다. 완료 응답을 받지 못해 버전이 불명확하면 최신 객체를 원본으로 채택하거나 예약 용량을 반환하지 않는다. 이미 확인한 버전이 있으면 해당 버전만 조회해 완료를 재시도한다.
- v2 Outbox 요청에는 `payload.sourceVersionId`가 들어간다. 결과의 최상위 `sourceVersionId`와 세션에 기록한 원본 버전이 일치해야 통과·거부 판정을 반영한다. 승인 복사는 같은 원본 버전과 ETag를 조건으로 사용하고 승인 사본 전체 SHA-256·길이·MIME을 확인한다. v2 세션은 버전별 회수 절차가 검증될 때까지 자동 quota 정산 대상에서 제외한다.
- 새 이미지가 실행되기 전에 [원본 버전 선적용 DDL](../service/product-service/src/test/resources/ddl/product-multipart-upload-source-version-migration.sql)을 적용한다. 플래그가 false일 때도 애플리케이션은 세 컬럼을 읽는다. 기존 세션에는 기본 모드만 적용되고 원본 버전이나 ETag는 소급해서 기록하지 않는다.

v2 결과를 읽을 수 있는 상품 서비스와 v2 요청을 읽을 수 있는 Worker를 먼저 배치한다. 시험용 버전 버킷에서 실제 Worker의 원본 버전 읽기와 상품 계정의 버전 조회·조건부 승인 복사를 확인한다. 운영 중인 버킷을 바꾸기 전에 기존 세션과 서명 URL의 접근 경로를 보존할 전환 계획을 확인한다. 롤백할 때는 신규 v2 세션 발급을 먼저 끄고, 남은 v2 요청과 결과를 처리할 수 있는 바이너리를 유지한다. 오래된 바이너리로 돌아가야 하면 v2 입력·결과와 미완료 세션을 처리한 뒤 진행한다. 적용한 컬럼과 근거는 보존한다.

Linux에서 Docker로 격리된 MinIO·PostgreSQL과 내장 Kafka를 사용해 다음 검증을 실행한다. 시험은 버저닝 미설정 상태에서 신규 요청이 HTTP 503을 반환하고 세션과 예약량이 생기지 않는지 확인한다. 버저닝을 켜고 같은 멱등 키로 다시 업로드한 뒤 동일 크기의 교체 객체를 쓴다. 교체 버전의 검사 거부와 원본 버전의 검사 통과를 순서대로 전송한다. 승인 사본의 바이트가 원본과 일치하는지 검증한다.

```bash
cd backend
CF_RUN_MULTIPART_VERSIONED=1 ./gradlew :service:product-service:test \
    --tests '*MultipartUploadRoundTripTest.scansAndApprovesTheRecordedVersionAfterAnEqualSizeReplacement'
```

같은 어드민이 800 MiB 이미지와 1 GiB 영상을 순서대로 올려 승인하는 서비스 통합 시험은 아래 명령으로 따로 실행한다. 시험은 32 MiB 조각을 쓰고, 사용자 진행 바이트 한도를 1 GiB, 환경 전체 한도를 두 파일 합계로 설정한다. 각각의 원본과 승인본을 기록된 `VersionId`로 조회한다. 두 번째 승인 후 사용자 예약량은 0이고 환경 한도는 가득 차므로 추가 예약은 거절되어야 한다.

```sh
CF_RUN_MULTIPART_VERSIONED_LARGE=1 ./gradlew :service:product-service:cleanTest :service:product-service:test \
  --tests '*MultipartUploadRoundTripTest.sameAdminCanCompleteVersionedImageAndVideoAboveTheActiveOwnerLimit' --no-build-cache
```

파일 바이트와 검사 결과는 합성 데이터다. 이 시험에서는 상품 API·MinIO·Kafka·승인 처리 경계를 검증하며, 실제 미디어 디코딩과 개발 스캐너 검증은 개발 환경 시험에서 수행한다.

#### 완료 세션의 격리 원본 보존과 quota 회수 (#1960)

- 검사 결과 확정부터 `READY`는 24시간, `REJECTED`는 7일 뒤 회수 대상으로 조회한다. 보존 기간은 dev 설정에서 각각 5분 이상 90일 이하로 조절할 수 있다. 확정 시각이 없는 기존 세션은 일괄 정리하지 않는다. 기존 dev 시험 세션을 정리하려면 객체·승인 근거를 별도로 확인해야 한다.
- 독립 스케줄러가 한 번에 한 세션의 격리 원본만 확인한다. `READY`이면 승인본의 크기·MIME·기록된 ETag·버전과 전체 SHA-256을 확인한다. `REJECTED`라도 승인 경로에 객체가 남아 있으면 예약량 정산을 보류한다.
- 버저닝이 설정된 적 없는 전용 버킷에서 승인 경로 검사 전후로 격리 키의 `GetObjectTagging`이 HTTP 404와 `NoSuchKey`를 함께 반환해야 정산한다. 태그가 비어 있어도 조회가 성공하면 객체가 존재한다. 오류 코드가 없는 404, `NoSuchBucket`, 접근 제한, 연결 실패에는 예약량을 유지한다. 중간 종료 뒤에는 동일한 격리 키와 승인 상태를 다시 확인한다. 완료·검사 상태, 원래 요청 ID와 승인 정보는 유지한다.
- 격리 키는 DB 기본 키인 세션 UUID를 서버에서 생성해 `quarantine/<session-id>`로 정한다. 동일 멱등 키로 완료된 세션을 요청하면 기존 상태를 반환한다. 앱 밖에서 같은 격리 키를 덮어쓸 수 있으면 삭제 대상을 원본 세대와 연결할 근거가 별도로 필요하다. 공유 dev에서 만료 태깅을 켜기 전에 작성 주체와 덮어쓰기 경로를 점검한다.
- 회수 확인 후 환경 전체 한도에는 승인본이 남은 `READY`의 용량을 계속 포함한다. 승인본이 없고 원본도 회수된 `REJECTED`는 환경 전체 합계에서 빠진다. 완료 세션의 원본 회수는 사용자별 진행 예약량을 변경하지 않는다.

서비스는 정산 스위치가 꺼져도 두 컬럼을 읽는다. dev 자동 재배포가 시작되기 전에 아래 DDL을 적용한다. `develop` 머지가 자동으로 dev 배포를 시작하면 DDL을 머지 전에 적용한다. 기존 행의 두 컬럼은 NULL로 유지된다.

```sql
SET client_encoding = 'UTF8';
BEGIN;

ALTER TABLE product.multipart_upload_session
    ADD COLUMN IF NOT EXISTS scan_finalized_at timestamp(6) with time zone,
    ADD COLUMN IF NOT EXISTS quarantine_released_at timestamp(6) with time zone;

COMMENT ON COLUMN product.multipart_upload_session.scan_finalized_at IS '검사 결과 확정 시각';
COMMENT ON COLUMN product.multipart_upload_session.quarantine_released_at IS '격리 원본이 사라진 것이 확인된 시각';

COMMIT;

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_multipart_upload_session_status_scan_status_release_final
    ON product.multipart_upload_session (status, scan_status, quarantine_released_at, scan_finalized_at);
```

인덱스 문장은 트랜잭션 블록 밖에서 실행한다. 개발 정산 스위치 `MULTIPART_UPLOAD_QUARANTINE_RETENTION_ENABLED` 기본값은 false다. 적용 전 앱 계정에 전용 버킷의 `s3:GetBucketVersioning`과 해당 버킷 `quarantine/*`의 `s3:GetObjectTagging`을 부여한다. 실제 dev 앱 계정으로 존재 키의 태그 조회 성공, 미존재 키의 `NoSuchKey`, 격리 범위 밖의 태그 조회 거부를 확인한다.

현재와 동일한 MinIO Community 릴리스의 격리 호환 시험에서 잘못된 ETag를 지정한 조건부 삭제가 204를 반환하고 객체가 사라졌다. 따라서 상품 서비스 정산은 스토리지를 읽기만 하며 일반 삭제 권한을 추가하지 않는다. 예정 삭제는 격리 prefix와 태그로 범위를 제한한 수명주기 또는 정확한 버전 ID를 사용한 회수 절차를 별도로 설계·검증한 다음 연결한다. 개발 Compose에는 기존 Vault 경로를 통해 `MULTIPART_UPLOAD_QUARANTINE_READY_RETENTION`과 `MULTIPART_UPLOAD_QUARANTINE_REJECTED_RETENTION`을 조정할 수 있다. 정산을 멈출 때는 정산 스위치를 끄고 완료 세션 상태와 승인본을 보존한다. [조건부 삭제 규약](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-deletes.html)

이전 애플리케이션 버전으로 복귀할 때도 새 컬럼과 정산 기록을 보존한다. 이전 버전의 합계는 정산된 세션의 용량을 다시 포함하므로 복귀 직후 dev 예약 여유를 확인한다.

#### 격리 원본 만료와 정산 통합 검증

`MultipartUploadRoundTripTest.taggedLifecycleExpiryReleasesQuotaAndLeavesProtectedObjects`는 임시 PostgreSQL·MinIO와 내장 Kafka에서 실제 상품 API를 호출한다. 합성 검사 결과로 `READY`와 `REJECTED`를 만들고 보존 기한 전 태깅 거부를 확인한다. 시험 DB에서 보존 기간을 경과시킨 뒤 태그와 `quarantine/` 접두사를 모두 요구하는 날짜 기반 수명주기 규칙으로 만료를 가속한다.

MinIO는 만료 작업을 큐에 넣은 시점부터 HEAD 404를 반환할 수 있다. 시험 규칙이 활성인 상태에서 `GetObjectTagging`의 `NoSuchKey`를 확인하고 실제 정산 유스케이스로 환경 예약량, 회수 상태와 신규 예약 경계를 검증한다. 태그가 있는 승인본, 태그 없는 원본, 동일 키에 교체한 원본은 보존돼야 한다. 시험 규칙을 제거하고 규칙이 없음을 확인한 뒤 만료된 원본의 HEAD 404를 다시 확인한다. [MinIO HEAD 구현](https://github.com/minio/minio/blob/RELEASE.2025-06-13T11-33-47Z/cmd/object-handlers.go#L893-L901) · [MinIO 태그 조회 구현](https://github.com/minio/minio/blob/RELEASE.2025-06-13T11-33-47Z/cmd/object-handlers.go#L3058-L3105)

Docker를 사용할 수 있는 Linux에서 다음 명령으로 소형 시험을 실행한다. 현재 dev와 같은 MinIO 이미지를 로컬에 준비했다면 `CF_MULTIPART_RETENTION_MINIO_IMAGE`로 참조를 지정할 수 있다. 소형 시험을 통과한 뒤 `CF_MULTIPART_RETENTION_PNG`에 838,860,800바이트의 합성 PNG 경로를 지정하고 같은 명령을 실행한다. 대용량 모드는 32 MiB 조각을 사용하며, 기존 조각·quota 조건을 검사하는 메서드는 이 모드에서 실행 대상에서 제외한다.

```bash
cd backend
CF_RUN_MULTIPART_LIFECYCLE=1 ./gradlew :service:product-service:cleanTest :service:product-service:test \
  --tests '*MultipartUploadRoundTripTest.taggedLifecycleExpiryReleasesQuotaAndLeavesProtectedObjects' \
  --no-build-cache --max-workers=2
```

각 실행의 JUnit XML에서 시험 1건, 스킵·실패·오류 0건을 확인한다. 공유 버킷의 배타적 쓰기, 실제 보존 기간 경과 및 활성 규칙 아래의 삭제 완료 신호는 배포 전에 따로 확인한다.
