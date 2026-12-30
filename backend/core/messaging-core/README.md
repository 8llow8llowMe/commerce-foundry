# messaging-core

Kafka 메시징 공통 모듈 (#306). 설계 기준은 #304 설계 댓글 A 절이고, 코드 규칙은 [`coding-conventions.md` §12](../../docs/coding-conventions.md) 다.

- **transactional outbox + 폴링 릴레이** — 업무 트랜잭션과 같은 커밋으로 outbox 행을 저장하고, 릴레이가 주기마다 Kafka 로 보낸다. CDC 는 쓰지 않는다.
- **멱등 컨슈머(inbox)** — 처리한 eventId 를 업무와 같은 트랜잭션으로 기록해 같은 이벤트를 한 번만 처리한다.
- **재시도 · DLT** — 컨슈머 안 지수 백오프 뒤 `<topic>.dlt`.
- **이벤트 봉투** — `{eventId, eventType, schemaVersion, occurredAt, producer, aggregateType, aggregateId, payload}` JSON. 헤더 `cf-event-id` · `cf-event-type` · `cf-schema-version`.
  페이로드에 개인정보 · 비밀정보로 보이는 필드 이름(`name` · `*Phone` · `*Email` · `*Address` · `paymentKey` · `*Secret` …)이 있으면 저장 전에 `FORBIDDEN_FIELD` 로 막는다.

## 붙이는 법

1. `implementation project(':core:messaging-core')`, 테스트는 `testImplementation testFixtures(project(':core:messaging-core'))`.
2. `*PropertiesConfig` 에 `@Import(MessagingPropertiesConfig.class)`, `*BeansConfig` 에 `@Import(MessagingConfigurer.class)`.
3. 서비스 스키마에 아래 세 테이블의 **엔티티 · 리포지토리 · 어댑터**를 두고, 어댑터가 SPI 를 구현해 빈으로 둔다 (엔티티는 서비스가 소유한다 — #304 A-3).
   - 이벤트를 내면 `OutboxStore`, 받으면 `ProcessedEventStore`. 릴레이 · 기록 정리의 단일 실행 락은 ShedLock 테이블이다 — 받기만 하는 서비스도 둔다(정리가 쓴다).
4. `application.yml` 에 아래 설정을 둔다. 운영 DDL 은 서비스 DDL 스냅숏에서 나온다.

## 설정 (`commerce.messaging.*`, 0 이하 수치는 기동 실패)

| 키 | 기본값 | 뜻 |
|---|---|---|
| `enabled` | false | `MESSAGING_ENABLED`. 꺼져 있으면 outbox 는 계속 저장하고 릴레이 · 리스너만 멈춘다 — 켜면 쌓인 행부터 나간다 |
| `namespace` | — | `KAFKA_NAMESPACE`, `commerce-foundry.<env>`. 마지막 토막이 활성 환경(local · dev · test, 없으면 prod)과 다르면 뜨지 않는다 |
| `service` | `spring.application.name` | 토픽 · 그룹 이름의 서비스 토막 |
| `required-topics` | [] | 기동 때 있는지 확인할 토픽(`<서비스>.<이벤트>`). 없으면 뜨지 않는다 |
| `max-payload-bytes` | 65536 | 봉투 한 건 상한 |
| `outbox.relay.enabled` | true | 인스턴스 단위 스위치(API 전용 인스턴스는 끈다). 끄면 릴레이와 기록 정리(outbox · inbox) 둘 다 이 인스턴스에서 돌지 않는다 |
| `outbox.relay.interval` · `batch-size` · `max-batches-per-run` | 1s · 100 · 10 | |
| `outbox.relay.publish-timeout` | 5s | 한 건 발행 응답 대기. 프로듀서 `max.block.ms`(토픽 메타데이터 대기)도 이 값이다 |
| `outbox.relay.lock-at-most-for` | 30s | 단일 실행 락 상한. `publish-timeout` 의 두 배 이상이어야 하고, 한 주기는 이 값의 절반 안에서 끝난다 |
| `outbox.relay.lock-at-least-for` | 500ms | 빠르게 끝난 실행도 락을 유지해 재획득 폭주를 막는다. 양수이며 `lock-at-most-for` 이하여야 한다 |
| `outbox.relay.oldest-age-warn` · `oldest-age-error` | 60s · 300s | 가장 오래된 미발행 나이 로그 임계. 양수이며 WARN < ERROR 여야 한다 |
| `outbox.relay.lock-table` | `shedlock` | 서비스 스키마를 붙인다(예 `orders.shedlock`). 기록 정리 락도 이 테이블 · `lock-at-most-for` 를 쓴다 — outbox 없는 서비스도 적는다 |
| `outbox.cleanup.enabled` · `interval` · `retention` · `batch-size` | true · 1h · 7d · 1000 | 발행 완료 outbox 행과 처리 기록(inbox) 정리. 키는 outbox 아래지만 inbox 정리에도 적용된다(하위 호환). `retention` 은 outbox 보존이고 Kafka 보존(7일)과 맞춘다 — 처리 기록 보존은 `inbox.retention` |
| `inbox.retention` | 7d | 처리 기록 보존 — 토픽 보존 + 재시도 창 이상 |
| `retry.attempts` · `initial-backoff` · `multiplier` · `max-backoff` | 5 · 1s · 2.0 · 30s | 컨슈머 재시도 |

Kafka 접속은 Boot `spring.kafka.*` 다 — `spring.kafka.bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:}`(Vault), `spring.kafka.admin.auto-create: false`(필수).
모듈이 강제하는 값: 멱등 프로듀서 · `acks=all` · `max.block.ms`, 자동 커밋 끔 · `auto.offset.reset=earliest` · 토픽 자동 생성 요청 끔, 키 · 값 (역)직렬화는 문자열(타입 헤더 미사용), 리스너 ack 모드 RECORD.
acks · 자동 커밋을 설정으로 덮거나 `NewTopic` 빈을 두면 기동 가드가 막는다. 켜져 있으면 리스너의 구독 토픽 · 그룹이 이 환경 namespace 로 시작해야 뜨고(토픽 패턴 구독 금지),
꺼져 있으면 `autoStartup` 을 적어도 리스너가 뜨지 않는다.
kafka-clients 의 `*Config values` INFO 로그에 접속 주소가 찍힌다 — 서비스 yml 에서 `org.apache.kafka.clients.producer.ProducerConfig` · `...consumer.ConsumerConfig` · `...admin.AdminClientConfig` 로거를 WARN 으로 둔다.
공유 클러스터 인증(#979)은 `KAFKA_SECURITY_PROTOCOL=SASL_SSL` · `KAFKA_SASL_MECHANISM=SCRAM-SHA-512` ·
`KAFKA_SASL_USERNAME` · `KAFKA_SASL_PASSWORD` · `KAFKA_SSL_CA_BASE64`를 Admin · Producer · Consumer 공통으로 적용한다.
서버 CA 인증서 PEM 묶음을 한 줄 Base64로 받고 HTTPS 호스트명 검증을 유지한다. 메시징을 켠 prod는 인증이 필수다.
로컬 · 전환 중 dev · test는 인증 키를 비운 PLAINTEXT 연결을 지원한다. 배포 방법과 Vault 키는 [배포 가이드](../../docs/deploy-guide.md) §4-4를 따른다.

## 서비스가 둘 테이블 (모양)

엔티티 · 인덱스 · 칸 설명은 서비스 규칙(`coding-conventions.md` §9)을 따른다. 아래는 SPI 가 기대하는 모양이다.

```text
outbox            id(Snowflake PK) · aggregate_type · aggregate_id · event_type · schema_version · payload(봉투 JSON, text)
                  · available_at · created_at · published_at · publish_attempts · last_error_code · version
                  인덱스: (published_at, available_at) 하나 — 미발행 조회(published_at is null and available_at <= now order by id) · 정리(published_at < cutoff)를 함께 받는다.
                          부분 인덱스 도입은 PostgreSQL 17 실측 뒤 판단한다. 기존 인덱스는 정리 · 지표 쿼리도 쓰므로 임의로 지우지 않는다
processed_event   (consumer_group, event_id) 유니크 · event_type · processed_at, 인덱스 (processed_at) — 정리
shedlock          name(PK) · lock_until · locked_at · locked_by   (ShedLock JDBC 표준 모양)
```

- `markPublished` 는 `published_at is null` 조건부 UPDATE, `markFailed` 는 `publish_attempts + 1` 조건부 UPDATE — 메서드마다 자기 트랜잭션이다(릴레이가 트랜잭션 밖에서 부른다).
- `append` · `ProcessedEventStore.exists` · `record` 는 호출자 트랜잭션에 합류한다.
- inbox 첫 구현은 product-service `JpaProcessedEventStore`(#309)다. order-service 도 같은 모양으로 둔다(#308, `orders.processed_event`).
- **기록 정리(`MessagingCleanup`)는 릴레이와 따로 돈다**(#378) — 서비스가 둔 저장소만 정리한다. outbox 가 있으면 발행 완료 행(`deletePublishedBefore`),
  inbox 가 있으면 처리 기록(`deleteProcessedBefore`)을 `batch-size` 씩 지운다(한 주기 최대 100 배치). 받기만 하는 서비스도 정리가 돈다. product 는 처음엔 받기만 했고 #229 ③-2a 부터 outbox(`product.outbox`)도 둔다.
  락 이름은 `commerce-messaging-outbox-cleanup` 이다(릴레이에 있던 때와 같다 — 롤링 배포 중 구 · 신 인스턴스가 같은 락을 쓴다).
- 릴레이 · 정리는 전용 스레드 하나(`messaging-background`, `MessagingBackgroundLifecycle`)에서 돈다. 메시징(`enabled`) · 인스턴스 스위치(`outbox.relay.enabled`) 중
  하나라도 꺼져 있으면 둘 다 돌지 않는다.

## 운영 전제

- 토픽 · DLT(`<topic>.dlt`)는 Infra 선언 스크립트가 만든다. 앱은 만들지 않고 `required-topics` 로 확인만 한다.
- 릴레이는 한 인스턴스만 돈다(ShedLock). 락이 만료돼 둘이 겹쳐도 표시는 조건부 UPDATE 로 한 번이고, 남은 중복 발행은 컨슈머 멱등이 흡수한다.
  현재 `shedlock-provider-jdbc` 의 `JdbcLockProvider` 는 앱(클라이언트) 시각으로 `lock_until` 을 비교한다. `usingDbTime()` 은
  `shedlock-provider-jdbc-template` 에만 있으므로 현재 provider 에 적용할 수 없다. 모든 인스턴스를 NTP 로 동기화하고 인스턴스 간 시계 차를
  `lock-at-most-for / 2` 미만(기본 15초 미만)으로 유지한다. 이는 운영 상한이며 락 중첩이 없다는 증명은 아니다 — 시계 차 · 긴 일시정지로 락이 만료될 수 있다.
  `lock-at-least-for`(기본 500ms)는 빠른 실행의 재획득을 늦출 뿐 시계 차를 보정하지 않는다. 다중 인스턴스 운영 때 jdbc-template + DB 시각 사용을 재검토한다.
- 발행이 실패하면 그 aggregateId 만 그 주기 동안 멈추고(같은 키의 순서 보존) 다른 키는 계속 보낸다. 실패 행은 시도 수 · 실패 코드(예외 타입)를 남기고
  다음 주기에 다시 보낸다 — `available_at` 백오프를 넣지 않는다. 1~9회 WARN, 10 · 100 · 1000회 ERROR 를 남기고, 그 사이와 이후 ERROR 는 행당 1분에 1회다.
  억제 상태는 실행 인스턴스의 메모리에만 있고 재시작 · 릴레이 소유자 변경 시 첫 실패 경고가 다시 나올 수 있다. 실패 카운터는 모든 전송 실패를 센다.
  Kafka 성공 뒤 `markPublished` 예외는 WARN + `commerce.messaging.outbox.publish.mark.failed.total` 이며 전송 실패 카운터와 구분한다.
  같은 키의 뒤 행은 이번 주기 동안 멈추고 다음 주기에 같은 eventId · 봉투를 재발행한다. 컨슈머 inbox 가 중복을 흡수해야 한다.
- **토픽과 함께 `<topic>.dlt` 도 있어야 한다.** DLT 가 없으면 재시도를 다 쓴 레코드를 보내지 못해 그 파티션이 같은 레코드를 계속 다시 처리하며 멈춘다.
  쓰는 토픽 · DLT 를 `required-topics` 에 적어 기동 때 확인한다.
- DLT 재처리는 사람이 한다 — Kafka UI 로 재전송하거나 outbox 행의 `published_at` 을 비워 릴레이가 다시 보내게 한다. DLT 헤더에는 예외 · 원인 클래스 이름만 있고 예외 메시지 · 스택트레이스는 없다.
- `auto.offset.reset=earliest` 라 이미 쌓인 토픽에 **새 컨슈머 그룹**을 붙이면 보존 기간(7일)치를 처음부터 처리한다. 지난 이벤트가 필요 없는 그룹은 리스너에 `properties = "auto.offset.reset=latest"` 를 둔다.
- **Kafka 인증은 브로커 연결과 토픽·그룹 접근을 보호한다**(#979). 돈 · 재고 상태를 바꾸는 컨슈머는 이벤트를 알림으로 받고 원본 서비스 internal API 로 재조회해 확정한다(#304 A-2).
  서명 헤더를 둘지는 결제 이벤트(#308) 전에 정한다.
- 지표: `commerce.messaging.outbox.published.total` · `…outbox.publish.failed.total{error}` · `…outbox.publish.latency` · `commerce.messaging.consumer.dlt.total{topic}`.
  미발행 행 수 · 가장 오래된 미발행 나이 게이지(`commerce.messaging.outbox.unpublished.count` · `…unpublished.oldest.age`)는 저장소를 가진 서비스가 단다 —
  operations-service `OutboxMetrics` 참고.
  릴레이는 락을 획득한 주기의 시작에 이 **초 단위 나이 게이지를 한 번 읽어 DB 조회 1회**를 추가한다. 기본 60초 WARN · 300초 ERROR 이고
  심각도별로 1분에 1회만 남긴다(심각도 상승은 즉시, 정상 복귀 · 임계 진동도 억제 시각을 초기화하지 않음).
  레지스트리 · 게이지가 없거나 NaN · 조회 실패면 임계 로그를 생략하고 발행은 계속한다. 메시징/릴레이가 꺼졌거나 락을 못 잡으면 이 경고도 돌지 않으므로
  별도 지표 수집 · 알림을 대체하지 않는다. 게이지 없는 서비스에는 임계 경고가 없다는 점을 배포 시 확인한다.
  공통 `OutboxAgeMetrics.oldestAgeSeconds` 를 쓰는 서비스에서 DB 조회의 `RuntimeException` 은
  `commerce.messaging.outbox.unpublished.oldest.age.observation.failed.total` 을 올리고 NaN(관측 불가)을 반환한다. 정상 0(미발행 없음/미래 예약)과 다르다.
  예외를 Micrometer 로 넘기면 `DefaultGauge` 가 원문 throwable 을 WARN/DEBUG 로 기록하므로 공급자 내부에서 처리하며 원문 로그를 남기지 않는다.
  operations-service 의 미발행 건수는 미발행 행이 없으면 0 이고, 조회 실패 시 NaN 과 태그 없는
  `commerce.messaging.outbox.unpublished.count.observation.failed.total` 을 기록한다(#1838).
  두 게이지는 카운터 기록이 실패해도 NaN 을 유지한다. 조회가 복구되면 실제 값을 다시 반환하며 실패 누계는 유지된다.

### 지표 노출과 알림 (#304)

중앙 관측은 실행 모듈의 기존 Micrometer OTLP를 사용한다. 기본 비활성이며 켠 환경에서 사설 HTTPS 수집기로 30초마다
보낸다. `service.name`과 `deployment.environment.name`으로 서비스와 배포 프로파일을 구분한다. Actuator의 웹 노출은
`health`로 유지한다. TLS·인증·환경 설정은 [배포 가이드](../../docs/deploy-guide.md#중앙-grafana-메트릭)를 따른다.
실제 수집 대상 등록·대시보드·알림 배포는 #1711에서 다룬다.

| 신호 | 운영에서 확인할 것 |
|---|---|
| `commerce.messaging.outbox.published.total`, `commerce.messaging.outbox.publish.latency` | Kafka 전송 응답을 받고 `markPublished`가 행을 갱신한 건의 수와 처리 시간이다. 타이머는 전송 시작부터 표시 성공까지 잰다. |
| `commerce.messaging.outbox.publish.failed.total{error}`, `commerce.messaging.outbox.publish.mark.failed.total` | 전송 응답 실패·타임아웃은 전송·브로커 경로를 확인한다. Kafka 응답 성공 후 DB 표시 실패는 DB 경로와 같은 봉투의 재발행 가능성을 확인한다. |
| `commerce.messaging.outbox.unpublished.count`, `commerce.messaging.outbox.unpublished.oldest.age` | 건수는 미래 예약을 포함한 전체 미발행 행이다. 초 단위의 나이는 가장 이른 `available_at`부터 재며, 미발행 행이 없거나 가장 이른 시각이 현재 이후이면 정상 0이다. 건수·나이의 추세와 릴레이 상태를 함께 본다. |
| `commerce.messaging.consumer.dlt.total{topic}` | DLT 복구 처리기가 반환한 건을 원본 입력 토픽으로 센다. 최근 증가를 보고 해당 `<topic>.dlt`의 실제 유입을 확인한다. Kafka 운영 도구에서 그룹·파티션별 lag(끝 오프셋과 커밋 오프셋의 차이)와 DLT의 보존 기간(현재 7일)·남은 레코드를 각각 확인한다. |

신선한 표본의 정상 0, 조회 예외를 뜻하는 NaN, 기대했던 표본의 누락·오래된 표본을 구분한다. #1838은 operations의 건수 조회 실패,
#1859는 oldest-age의 0·NaN·복구 값과 태그 없는 누적 관측 실패 카운터가 OTLP 본문에 유지됨을 검증했다.
`…observation.failed.total`은 정상 조회가 돌아와도 누적되므로 최근 증가를 본다. 재기동 시 누계는 새로 시작할 수 있다.
NaN은 원천 관측 불가, 누락·오래된 표본은 노출 경로 또는 수집 상태의 이상으로 분류한다. 둘 다 0으로 채우지 않는다.
누락을 조사할 때는 내보내기가 켜진 대상인지, 서비스가 해당 게이지를 등록하는지, 이벤트 카운터를 등록할 사건이 있었는지 확인한다.
같은 outbox를 읽는 여러 인스턴스의 게이지는 서비스 단위로 확인하며 인스턴스 값을 합산하지 않는다.

- **운영 모니터링.** 릴레이의 기본 60초 WARN·300초 ERROR는 장애 위치를 좁히는 데 쓴다. 메시징·릴레이가 꺼졌거나 락을
  얻지 못한 경우, 게이지 조회가 불가능하거나 같은 심각도의 로그가 억제된 경우에도 로그가 없을 수 있다. 릴레이가 동작해야
  하는 환경에서는 지속 적체를 경보로 본다. 전송·표시 실패, DLT 유입, 그룹 lag, 관측 실패·수집 공백도 담당 서비스 또는
  Kafka·수집기 운영자가 대응할 신호다.
- **어드민 `ANOMALY`.** 운영자가 대응할 도메인 사건은 기존 허용 DLT 또는 서비스 원천 관측을 사용한다. 활성화 게이트,
  반복 억제, 수신자, 해소 조건은 [이상 징후 알림](../../docs/anomaly-notifications.md)을 따른다.
  #477의 [ready-only 원천 API](../../docs/outbox-observation-guide.md)는 결제·주문에서 발행 가능 시각이 지난 미발행
  행만 집계한다(현재 시각과 같은 행 포함). DLT 유입이 멎었다는 사실만으로 업무 사건을 해소하지 않는다.

**읽기 전용 운영 점검**

1. 서비스·프로파일·Kafka namespace와 관측 시각을 맞춘다. 최종 적용된 메시징·릴레이·리스너 게이트와 해당 인스턴스의
   헬스·릴레이 로그를 확인한다. 메시징이 꺼져 있어도 outbox에 쌓일 수 있다. 권한이 있는 원천 조회에서 미발행 건수와
   가장 이른 `available_at`을 확인하고 미래 예약분을 구분한다.
2. 같은 시간대의 서비스 OTLP 송신 상태(활성화 여부·송신 실패)와 신뢰된 수집기의 수신 상태·최신 표본을 대조한다.
   여러 전송 주기에 걸쳐 같은 서비스·프로파일의 표본 시각, 값·단위, 해당 실패 카운터 증가를 확인한다.
3. Kafka 읽기 권한으로 해당 그룹·파티션의 커밋 및 끝 오프셋, 원본 토픽·DLT의 존재, DLT 유입·보존 기간을 조회한다.
   커밋 오프셋이 없거나 권한 부족으로 읽을 수 없으면 lag는 관측 불가로 기록한다.
   관측 복구는 신선한 유한값이 돌아오는지로 확인한다. 발행·소비 복구는 발행 가능한 적체와 그룹 lag가 줄거나 소진되는지,
   관련 실패·DLT가 다시 늘지 않는지로 확인한다. 업무 반영은 해당 도메인의 근거로 확인한다. 이 점검은 상태와 메타데이터 조회에 한한다.

## 인덱스 실측 계획 (#476, 미완료)

현재 환경에는 Docker 실행 파일이 없어 PostgreSQL 17 `EXPLAIN (ANALYZE, BUFFERS)` 를 실행하지 못했다. 인덱스 · 엔티티 · DDL 은 변경하지 않았다.
측정 결과 없이 인덱스 완료 기준을 통과로 처리하지 않는다. Docker 가 있는 환경에서 다음 작업을 별도로 수행한다.

1. PostgreSQL 17 Testcontainers 에 실제 서비스 DDL 스냅숏을 적용하고, 미발행 0 / 1,000 / 100,000건을 만든다. 이미 발행한 행과 미래 예약 행도 일정 비율로 섞고
   데이터 규모 · 분포 · PostgreSQL 버전 · 설정을 기록한다. 각 구성에서 `ANALYZE` 후 같은 기준 시각 · batch-size 로 여러 번 측정한다.
2. 실제 저장소 질의(릴레이 `published_at is null and available_at <= ? order by id limit N`, 정리, count, oldest-age)를 모두
   `EXPLAIN (ANALYZE, BUFFERS)` 로 실행하고 실행 시간 · 정렬 · 실제 행 수 · shared hit/read 를 남긴다.
3. 기존 `(published_at, available_at)` 유지 상태와 추가 `(id) where published_at is null` 후보를 비교한다.
   `(available_at, id) where published_at is null` + 정렬 변경 후보는 같은 키의 순서 계약을 먼저 검증한다 — 측정만으로 순서 변경을 승인하지 않는다.
4. 개선을 확인한 경우에만 별도 인덱스 변경을 결정한다. 부분 인덱스는 `@Index` 로 표현할 수 없으므로 실제 스냅숏 관리 방식을 정하고,
   운영 DDL 은 `CREATE INDEX CONCURRENTLY` 를 트랜잭션 밖 단독 실행하도록 제공한다. 실패한 INVALID 인덱스는 확인 후 삭제 · 재생성한다.
   기존 인덱스는 정리 · 지표 쿼리 영향까지 확인하기 전 유지한다.

## 테스트

- 모듈 자체: 단위 테스트 + 내장 Kafka(`spring-kafka-test`, KRaft) 왕복 — 커밋하면 발행 / 롤백하면 미발행, 중복 1회 처리, 재시도 상한 뒤 DLT. Docker 가 필요 없다.
- testFixtures: `InMemoryOutboxStore` · `InMemoryProcessedEventStore`(트랜잭션 커밋 · 롤백 흉내 — 동시성 · 예외 타입은 흉내 내지 않는다), `NoOpTransactionManager`,
  `MessagingKafkaContainers`(apache/kafka 4.3.1 Testcontainers).
- 서비스 JPA 어댑터의 SPI 계약(조건부 표시 · id 순 · available_at · 정리)은 testFixtures `OutboxStoreContract` 다(#308) — 서비스 `JpaOutboxStoreTest`(PostgreSQL)가
  상속해 저장소만 넘기고, 트랜잭션 밖 append 거절 · 칸 길이 · 지표 쿼리는 서비스 테스트가 더 본다(operations · payment). `InMemoryOutboxStore` 도 같은 계약을 모듈 테스트로 돈다.
  order-service 의 outbox 는 만료 · 취소 영속성 계약 테스트가 함께 보고, 아직 이 계약을 상속하지 않는다.
