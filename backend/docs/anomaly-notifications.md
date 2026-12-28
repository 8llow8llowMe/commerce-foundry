# 이상 징후 알림 (#477 A2)

operations-service가 기존 DLT 메타데이터를 받아 활성 관리자에게 `ANOMALY` 알림을 저장한다. A2는 DLT 유입만 다룬다. outbox 장기 미처리·복구 탐지는 A3, 결제 불확실 상태 탐지는 A4 범위다. DLT 유입이 없다는 사실은 복구 증거가 아니므로 해결 알림을 만들지 않는다.

## 전달 방식 비교

| 방식 | 역할 | 고려 사항 |
|---|---|---|
| 기존 DLT 구독 — A2 | 생산자 변경 없이 재시도를 소진한 이벤트 탐지 | 업무 원인 확정 불가, DLT 읽기 권한 필요 |
| 전용 이상 징후 이벤트 | 향후 도메인이 확인한 이상·복구 증거 전달 | 생산자 계약·outbox·버전 관리 필요. A2 미구현 |
| internal POST | 향후 동기 운영 신호 전달 | 서비스 인증·재시도·중복 방지·가용성 결합 검토 필요. A2 미구현 |

`TopicNames`로 namespace를 붙인 `operations.job-run.dlt`, `order.order-expired.dlt`, `order.order-canceled.dlt`, `payment.payment-approved.dlt`, `order.order-paid.dlt`, `order.order-payment-rejected.dlt`, `support.conversation-handoff-requested.dlt`(#471-B2, 링크 `/admin/support/conversations`)만 명시적으로 구독한다.
DLT 알림을 켠 환경은 이 목록의 토픽이 모두 있어야 뜨므로, support 토픽을 먼저 만든 뒤 이 버전을 배포한다.
`auth.member-withdrawn.dlt`(회원 탈퇴 정리 실패, #1931)는 이 목록에 없고 `DLT_ALERT_MEMBER_WITHDRAWN_ENABLED=true`인 환경만 함께 구독한다. 꺼져 있으면(기본) 토픽·읽기 권한이 없어도 기존 알림이 그대로 뜬다. 패턴 구독·DLT 재발행은 없다. 리스너는 topic·partition·offset만 읽고 key·value·headers는 읽거나 남기지 않는다. 결제·주문·재고 상태를 바꾸지 않는다.

결제 승인과 주문 결제 회신 DLT는 CRITICAL, 나머지는 WARNING이다. 제목은 담당자의 점검을 요청하는 고정 한국어 문구다. 개인정보·주문번호·예외 원문·Kafka 이름을 넣지 않는다. 결제 관련 알림은 기존 `/admin/payments`, 작업은 `/admin/jobs`로 연결하고 그 밖의 주문 이벤트 알림 링크는 null이다. 회원 탈퇴 정리 실패는 "탈퇴한 회원의 남은 정보를 지우는 작업이 실패했습니다. 개발 담당자에게 확인을 요청해 주세요."로 따로 알리고, 확인할 어드민 화면이 없어 링크는 null이다. 목록·읽음·모두 읽음·SSE 계약은 유지한다. `sourceType=DLT_ALERT`, `sourceId=수신자별 알림 Snowflake ID`로 기존 JOB 출처 유니크 제약을 보존한다. FE 신규 API·화면은 필요하지 않다.

## 억제·중복·트랜잭션

`operations.notifications.dlt-alert.enabled`는 기본 false이며 `DLT_ALERT_ENABLED`로 설정한다. 이 값과 `commerce.messaging.enabled`가 모두 true여야 리스너와 추가 토픽 기동 검사가 등록된다. 억제 기간은 마지막 실제 알림 시각부터 정확한 Duration으로 판정한다. 기본 1h, 양수부터 7d까지 설정할 수 있다. 마지막 알림+기간과 정확히 같은 시각이면 다시 알린다. 억제된 이벤트는 기간을 연장하지 않는다.

`dlt_alert_state`는 허용 토픽마다 한 행이며 PESSIMISTIC_WRITE NOWAIT와 @Version으로 파티션 간 처리를 직렬화한다. `dlt_partition_checkpoint`는 관측한 토픽·파티션마다 최고 offset을 보관한다. 잠금 순서는 토픽 → 체크포인트다. 같거나 낮은 offset은 중복 처리하지 않는다. 억제된 높은 offset은 체크포인트만 전진한다. 토픽 묶음은 고객·이벤트 수와 무관하게 알림량과 상태 크기를 제한하기 위한 선택이다. 일반 알림 보존 정리는 이 두 테이블을 지우지 않는다.

수신자 전체 페이지 조회는 DB 트랜잭션 밖에서 끝낸다. Processor가 15s 제한 트랜잭션에서 토픽 잠금을 얻은 후 Clock을 읽는다. 체크포인트·억제 시각·모든 수신자 알림은 함께 커밋·롤백된다. 첫 INSERT 경합에서 진 트랜잭션은 전체 롤백하고 재전달에서 새로 시작한다. PostgreSQL이 중단한 트랜잭션을 재사용하지 않는다. 기존 행 잠금 충돌은 NOWAIT로 즉시 실패한다. 첫 INSERT 대기의 실제 제한은 JDBC·DB의 트랜잭션 시간 제한 적용에 의존하므로 운영 대기 지표도 확인한다.

리스너는 DB 커밋 성공 후에만 ACK한다. 실패는 원문 예외를 전파하지 않고 고정 WARN과 5s 지연 nack으로 무제한 재시도한다. 별도 무제한 재시도 오류 처리기도 DLT recoverer를 쓰지 않아 `.dlt.dlt`를 만들 수 없다.

수신자는 서비스 토큰을 붙인 `GET /internal/v1/admin-notification-recipients?afterId&size=100`으로 조회한다. 기존 auth-service 서킷과 Feign 연결 2s·읽기 3s 제한을 쓴다. 성공 봉투·본문·페이지 크기 100 이하·양의 long 문자열 정규형·페이지 간 엄격한 증가를 검증한다. 최대 1,000명, 끝 확인을 포함해 최대 11회 요청이다. 전체 0명·비정상 응답·호출 실패·상한 초과는 DB 진행 없이 실패한다. Kafka max.poll.interval은 전체 원격 조회+DB 예산보다 길어야 한다(기본 5m). 중복·억제 이벤트도 먼저 수신자를 조회하므로 auth 장애 중 지연될 수 있다. 페이지 조회는 auth DB 전체를 묶은 스냅숏이 아니다.

`CS_HANDOFF`만 모든 수신자 페이지 조회에 `authority=CS_READ`를 붙인다 (#860). auth는 활성 대표 관리자(ADMIN · OWNER) 중 그 기능 권한을 보유한 계정의 ID를 반환한다.
현재 두 역할이 모두 CS_READ를 가진다. DLT · 매출 리포트 등 나머지 알림은 기존과 같이 `authority`를 생략한다. CS 이관 알림도 조회가 비거나 실패하면 배정을 넓히지 않고 기록 전에 실패한다.
배포 시 auth의 새 조회 계약을 먼저 반영한 뒤 operations를 배포한다.

SSE는 커밋 뒤 현재 인스턴스 연결로 최선 전달한다. 커밋 후 전송 전 종료·다른 인스턴스 연결·SSE 실패는 저장된 목록으로 따라잡는다. SSE 실패로 커밋된 알림·체크포인트를 취소하지 않는다.

## 실패·재시도·복구 근거

| 증거 | 처리 | 복구 근거 |
|---|---|---|
| 새 DLT offset | 억제 기간 밖이면 관리자마다 알림 저장 | 자동 추론하지 않음 |
| 같거나 오래된 offset | 중복 알림 없음 | 해결 신호 아님 |
| auth 실패·비정상 페이지·0명·1,000명 초과 | ACK 없이 고정 WARN, 5s 뒤 재시도 | 정상 수신자 조회와 DB 커밋 |
| 잠금 충돌·첫 INSERT 경합·DB 실패·수신자 일부 저장 실패 | 상태·전체 알림 롤백, 새 트랜잭션 재시도 | DB 커밋 |
| DB 커밋 후 ACK 전 종료 | 재전달 offset 건너뜀 | 저장된 워터마크 |
| SSE 끊김·전송 실패 | 저장된 목록으로 복원 | 알림 전달 상태이며 업무 복구 증거는 아님 |
| 새 DLT 유입 없음 | 해결 알림 없음 | 운영자 확인 또는 후속 도메인 복구 탐지 필요 |

지표·추세는 건수·지연·지속 시간 변화를 보여 주고, 사용자 알림은 지금 담당자가 행동해야 하는 상황을 알려 준다. 억제는 Kafka lag·DLT 보존·outbox 나이·서비스 상태 감시를 대신하지 않는다. 알림 채널 장애는 같은 채널로 보고할 수 없으므로 고정 재시도 WARN과 그룹 lag를 외부에서 감시한다.

## 배포·ACL·활성화

1. `service/operations-service/src/test/resources/ddl/operations-schema.sql`에서 신규 두 테이블·감사 컬럼·버전 컬럼·토픽 PK·`(topic, partition_number)` 유니크 제약 DDL을 추출해 활성화 전에 적용한다. 운영 ddl-auto는 none이다. 전체 스냅숏을 기존 DB에 재실행하지 않는다.
2. `docker/kafka/topics.txt`의 위 구독 목록 일곱 DLT의 namespace를 확인한다. operations에는 일곱 토픽 DESCRIBE·READ, `<namespace>.operations.dlt-alerts` 그룹 READ가 필요하다. DLT WRITE는 필요 없다. 기존 outbox·워커 ACL은 별개다. 활성화 시 토픽 조회 실패는 기동을 멈춘다.
3. auth A1 수신자 API 배포, operations-service internal 토큰 허용, 활성 관리자 존재, auth 서킷·시간 제한을 확인한다.
4. 실제 배포 프로세스에 `MESSAGING_ENABLED=true`, 올바른 `KAFKA_NAMESPACE`, `DLT_ALERT_ENABLED=true`를 주입한다. 새 비밀 키는 없다. 억제 기간은 대응 주기에 맞춰 변경한다.
5. 회원 탈퇴 정리 실패 알림(#1931)은 1~4 뒤에 따로 켠다. ① `auth.member-withdrawn`과 `.dlt`를 Infra에 반영한다 ② operations에 `<namespace>.auth.member-withdrawn.dlt` DESCRIBE·READ를 준다(그룹은 그대로) ③ `DLT_ALERT_MEMBER_WITHDRAWN_ENABLED=true`로 재배포한다. 토픽이나 DESCRIBE 권한이 없으면 기동에 실패하고, READ 권한이 없으면 같은 구독의 기존 DLT 알림까지 멈춘다. 되돌리려면 `false`로 재배포한다. auth의 탈퇴 기능(#884)을 열기 전에 켠다. 새 테이블·DDL은 없다. 처음 켜면 보존된 실패부터 읽는다. 끌 때 상태·체크포인트 행을 지우지 않는다. 다시 켜면 이어 읽지만, 마지막 알림에서 억제 기간이 지나지 않았으면 꺼진 동안의 실패는 알림 없이 지나가므로 켠 직후 DLT를 직접 확인한다.
6. 그룹 lag·고정 재시도 WARN·저장된 알림·SSE와 목록 복원을 확인한다. 새 그룹은 보존된 DLT를 처음부터 읽으며 토픽 단위 억제를 적용한다.

## 운영자 대응 절차

1. 결제 CRITICAL은 즉시 승인 전달과 후속 주문 동기화를 점검한다. WARNING은 담당 작업·주문 이벤트 소비자와 DLT를 점검한다. 키·본문·헤더·개인정보·자격 증명을 알림이나 티켓에 복사하지 않는다.
2. 제한된 운영 도구에서 토픽·파티션·offset·lag를 연결해 본다. 앱은 본문을 저장·공개하지 않는다. auth·수신자 설정·DB·애플리케이션·원 소비자의 상태를 확인한다.
3. 원 서비스 문제를 해결하고 승인된 재처리·대사 절차를 따른다. 결제는 [서비스 간 정합성](payment-guide.md#6-서비스-간-정합성)과 [운영자 수동 확인](payment-guide.md#운영자-수동-확인)을 확인한다. 주문 이벤트는 [재고 선점 해제](order-flow-guide.md#3-5-주문-만료--취소-이벤트--선점-해제-309)와 [결제 승인 소비](order-flow-guide.md#3-6-결제-승인-소비-308-pr-b2)를 확인한다. 이 구독자는 업무 이벤트 재발행·상태 변경·복구 확정을 하지 않는다. 업무 기록과 소비 진행을 별도 확인한다.
4. **탈퇴한 회원의 정보 정리 실패 알림**(#1931)을 받은 운영자는 개발 담당자에게 알린다. 어드민에서 할 일은 없고, 고객의 탈퇴 자체는 끝난 상태다. 개발 담당자는 다음 순서로 처리한다.
   - 어느 서비스가 실패했는지 찾는다. 여러 서비스가 같은 DLT를 쓰므로 레코드의 `kafka_dlt-original-consumer-group` 헤더(`<namespace>.<서비스>.<목적>`)로 서비스를 찾고, 원인은 그 서비스의 오류 로그와 지표 `commerce.messaging.consumer.dlt.total`을 본다. 억제 기간(기본 1h) 안의 실패는 한 건으로 묶이므로 DLT에 쌓인 레코드를 모두 확인하고, 알림을 받은 때부터 억제 기간이 지난 뒤 한 번 더 확인한다.
   - 원인을 고친 뒤 원 토픽 `auth.member-withdrawn`으로 같은 이벤트를 키와 값 그대로(eventId 포함) 다시 보낸다. 키가 빠지면 받는 서비스가 거절해 다시 DLT로 간다. 키는 회원 아이디이므로 티켓에 옮기지 않는다. 받는 서비스는 처리 기록으로 중복을 거르므로 이미 끝낸 서비스는 다시 지우지 않는다. support-service만 처리 기록이 없어, 다시 받으면 그때 열려 있는 상담을 닫고 연결을 끊는다(#1932).
   - 해당 서비스에서 정리가 끝났는지 확인한다. DLT 보존 기간이 지나면 레코드가 사라지므로 그 전에 끝낸다. 해결 알림은 오지 않는다.
5. 토픽을 임의 삭제·재생성하지 않는다. 재생성하면 offset은 초기화되지만 체크포인트는 남는다. 필요하면 구독자를 중지하고 새 토픽 세대·사고 범위를 확인한 뒤 DB 운영자가 해당 토픽의 체크포인트·억제 상태만 통제된 트랜잭션으로 초기화하고 재시작한다. 알림 강제 발송·일반 보존 정리를 위해 워터마크를 지우지 않는다.
6. 알림 실패가 반복되면 외부 lag 감시를 유지하며 의존성을 복구하고 같은 DLT를 재시도한다. 수동 ACK·건너뛰기는 정상 복구 절차가 아니다.

## 검증

A4a는 payment의 읽기 전용 [결제 이상 후보 원천 API](payment-observation-guide.md)를 제공한다.
UNKNOWN 전체와 수동 검토 부분집합은 합산하지 않고, 누락·미래 후보 시각이나 원천 실패를 정상·해소로 간주하지 않는다.
operations의 엄격 소비·순수 정책은 아래 A4b-1이며 주기 수집·영속 상태·알림 전달 연결은 후속 작업이다.

## 결제 이상 원천 소비·순수 사건 정책 (#477 A4b-1)

`PaymentAnomalyObservationPort`는 A4a 원천을 읽고 같은 notification 컨텍스트의 불변 domain만 반환한다.
필수 여섯 버킷과 선택 7번째 버킷(`autoCancelManualReview`, #477 PR 2)을 검증한 뒤 UNKNOWN(전체와 수동 확인 부분집합), IN_PROGRESS, RETURNED_READY,
LATE_APPROVED, DONE_ORDER_UNSYNCED, AUTO_CANCEL_MANUAL_REVIEW 여섯 사건을 불변 상태와 신호로 함께 판정한다. 일반 UNKNOWN의 최솟값을 부분집합에서 빼서 추정하지 않는다.

기본 임계는 UNKNOWN 5분·수동 확인 0초·IN_PROGRESS 5분·RETURNED_READY 10분·LATE_APPROVED 0초·DONE 미동기화 10분·자동 취소 수동 확인 0초다
(설정 키 `operations.notifications.payment-anomaly-alert.auto-cancel-manual-review`).
나이는 요청 시작/PG 승인 기준이며 상태 체류시간이나 동일 결제의 연속 관측 시간이 아니다. 불변 설정 모델은 수동 확인·늦은 승인·자동 취소 수동 확인만 0초를 허용하고
나머지 임계는 1초 이상, 모두 최대 1일이다. 억제는 기본 1시간(1초~7일), 표본 나이는 기본 30초(1초~5분)다.

**자동 취소 수동 확인(7번째 버킷).** payment 자동 취소 의도가 MANUAL_REVIEW 로 멈춘 건수다 — 고객 돈이 PG 에 남아 사람 확인이 필요하다.
`oldestAt`은 진입 시각이 아니라 마지막 실행 예정·획득 시각의 최솟값이다. UNKNOWN 수동 확인과는 별개 테이블·별개 사실이라 합산·부분집합 검증을 하지 않고
`oldestAt ≤ observedAt` 시간 순서만 본다. 객체이면 다른 버킷과 같은 엄격 검증(정수 long·0/null 관계·마이크로초 시각)을 받고, 비객체·음수·잘못된 시각은
관측 전체 실패다. 심각도는 CRITICAL 고정이며 승격(ESCALATED)은 없다. 억제·반복·후보 소멸은 다른 사건과 같은 규칙이다.
버킷이 **누락(구버전 payment)이거나 JSON null(payment 자동 취소 게이트 OFF)이면 미관측**이다. 0건과 달리 이 사건의 이전 상태를 그대로 두고
신호를 내지 않으며 해소로 바꾸지 않는다. 억제 경계를 넘겨도 반복하지 않는다. 공통 원천/로컬 워터마크와 다른 다섯 사건의 판정은 평소대로 진행한다.
최초 표본이 미관측이면 이 사건은 NORMAL 로 시작한다. 후보 소멸 INFO는 PG 취소 완료를 선언하지 않는다.

최초 정상 표본도 원천/로컬 워터마크를 보존한다. 양수이며 임계 이상이면 사건을 개시하고, 마지막 신호 로컬 시각에서 억제 경계 이상이면 반복한다.
UNKNOWN의 수동 확인 조건 첫 충족은 억제 중에도 CRITICAL로 한 번 승격하며 억제를 다시 시작한다. 최초부터 수동 확인이면 개시 신호 하나만 만든다.
최고 긴급도는 사건 종료까지 유지하고 부분집합 출몰로 재승격하지 않는다. 양수 감소·젊어짐은 사건을 유지하되 임계 미만이면 반복하지 않는다.
유효한 최신 0/null만 INFO 후보 소멸을 한 번 만들고, 이후 재개는 이전 억제와 무관한 새 사건이다. 후보 소멸은 PG·주문 정합성·취소 완료의 증명이 아니다.
처음 0, 실패·잘못된 버킷/부분집합, 같은/이전·오래된·미래 표본, 이전 수락 로컬 시각보다 역행한 판정은 신호 없이 전체 상태와 워터마크를 보존한다.

이 단계는 SOURCE 읽기와 순수 판정만 제공한다. 아래 A4b-2가 영속 상태·수신자 fanout 저장을 추가하며 스케줄러·SSE 연결은 후속이다.
HTTP 전/후/최종 Clock·nanoTime 검증은 A4b-3, 여섯 행의 원자 저장·공통 워터마크 검증은 A4b-2에서 연결한다.
정책 Map의 반복 순서는 계약이 아니다. 후속 최초 INSERT는 잠금 조회의 `ORDER BY family`와 동일한 명시 정렬(`Enum::name`)을 사용해야 한다.
여섯 사건 이름은 첫 글자가 모두 달라(`AUTO_CANCEL_MANUAL_REVIEW` 가 처음) DB collation과 관계없이 두 정렬이 같다.

## 결제 이상 사건·전체 알림 원자 저장 (#477 A4b-2)

`PaymentAnomalyAlertStateProcessor`는 이미 검증한 원천 표본·정책 설정·양수이며 중복 없는 수신자 1~1,000명과 필수 timing을 받는 내부 저장 경계다.
수신자는 절삭하지 않으며 전체가 유효해야 한다. 전체 상태를 `ORDER BY family`·PESSIMISTIC_WRITE/NOWAIT로 한 번 읽은 뒤 최종 Clock과 ticker를 읽고 순수 정책을 적용한다.
0행 또는 허용된 여섯 키와 공통 원천/로컬 워터마크가 모두 일치할 때만 판정한다. 부분 행·잘못된 키·워터마크 손상은 쓰기 없이 실패하며 자동 보충하지 않는다.
#477 PR 2 이전의 다섯 행 DB도 부분 행이다 — 새 operations 배포 전에 업그레이드 DDL로 여섯 행을 만든다([deploy-guide.md](deploy-guide.md) "결제 이상 알림 여섯 사건 DDL").
최초 정상 표본도 상태 여섯 행을 INSERT하고 알림은 만들지 않는다. 빈 조회 뒤에는 경쟁자가 먼저 커밋해도 신규 INSERT를 유지한다.
기존 행은 같은 영속 컨텍스트에서 로딩·관리·쓰기 잠금이 확인된 Entity만 갱신해 감사 생성시각과 버전을 보존한다.

상태와 모든 알림은 `@Transactional(timeout=15)` 한 트랜잭션에 저장한다. 초기 INSERT 경합·잠금 충돌·중간 알림 실패는 전체 롤백한다.
NOWAIT는 기존 여섯 행 잠금 조회에 적용되며, 빈 조회가 존재하지 않는 키를 잠그거나 초기 PK INSERT 대기를 없애지는 않는다.
15초 설정은 모든 Java 처리·pool 획득·네트워크·커밋을 정확히 15초에 중단하는 보장이 아니다.
새 batch port는 호출자 트랜잭션을 요구하고 1~5,000개의 신규·미읽음·감사시각/버전 없는 알림과 ID 중복을 호출(배치) 단위로 전체 사전검증한 뒤 `saveAllAndFlush`한다.
반환은 입력 ID·순서에 대응하는 불변 목록이다. 한 번의 명시 flush는 JDBC batch 또는 SQL 한 문장을 뜻하지 않는다.
여섯 사건 × 1,000명(최대 6,000건)은 이 상한을 넘으므로 Processor가 같은 트랜잭션 안에서 5,000건씩 나눠 부른다. 원자성은 트랜잭션 하나로 그대로다.
두 번째 배치는 첫 배치 flush 뒤에 검증되지만, 실패하면 트랜잭션 전체가 롤백된다(알림 ID 는 Snowflake 라 배치 간 중복은 사실상 없다).
15초 트랜잭션 여유의 근거인 E1 측정(5,000건 최대 10초, [anomaly-storage-probe.md](anomaly-storage-probe.md))은 6,000건을 재지 않았다. JDBC batch 없이 한 건씩
INSERT 하므로 선형이면 여유가 약 3초로 준다. 6,000건 소요 시간은 CI 의 PostgreSQL 6,000건 시험으로 확인하고, 10초를 넘으면 timeout 조정이나 JDBC batching 을 따로 검토한다.
각 알림은 `ANOMALY`, `PAYMENT_ANOMALY_ALERT`, 수신자별 Snowflake 알림 ID를 sourceId로 사용하며 기존 전역 source 유니크 제약을 유지한다.
문구는 고정 한국어이고 링크는 `/admin/payments`다. 후보 소멸 INFO는 업무 복구·결제/주문 정합성 완료를 선언하지 않는다.
자동 취소 수동 확인의 주어는 "결제 자동 취소 수동 확인"이며 다른 사건과 같은 개시·반복·후보 소멸 접미를 쓴다. 개인정보·금액·키·식별자는 넣지 않는다.

배포 전 생성 DDL 스냅숏의 `payment_anomaly_alert_state` 신규 테이블·CHECK·주석만 적용한다. 전체 스냅숏을 기존 DB에 재실행하지 않는다.
이미 다섯 사건 테이블이 있는 DB(dev 포함)는 `service/operations-service/src/test/resources/ddl/payment-anomaly-alert-state-auto-cancel.sql`로
family·severity CHECK 교체·주석 갱신·UNKNOWN 워터마크를 복사한 NORMAL 행 1개 추가를 한 트랜잭션에 적용한다(0행이면 행 추가 없음, 재실행 가능).
순서는 수집 게이트 OFF → DDL → 새 operations 전체 배포 → 게이트 ON이다. 어긋나면 모든 사건 알림이 storage 사유로 멈추지만 쓰기는 없다.
운영 ddl-auto=none과 기존 단건·읽음·JOB·DLT·outbox 알림 경로는 유지한다. 새 Vault 비밀과 FE 응답 스키마 변경은 없다.
이 경계는 자동 실행되지 않는다. 실제 HTTP 전후 Clock/nanoTime 기록·수신자 조회·활성화·커밋 후 SSE 연결은 E3b 후속 범위다.
반환 목록 자체는 외부 트랜잭션이 있을 때 커밋 증거가 아니며, 후속 전달은 실제 커밋 이후에 연결해야 한다.
PG 시각 컬럼은 마이크로초 정밀도로 로컬 Clock의 나노초가 반올림될 수 있어 서브마이크로초 역행의 정확한 복원은 보장하지 않는다.
합성 1,000명 fanout의 시간·할당·2ms 샘플 heap은 해당 트랜잭션 관측값이며 SLA·retained heap·SSE 큐 포화 시 JVM 전체 안전성을 증명하지 않는다.

### 필수 시간 검증·미연결 전달 기반 (#477 E3a)

저장 메서드는 `accept(sample, recipients, settings, timing)` 단일 경계다. 불변 `PaymentAnomalyObservationTiming`의
`beforeHttp`, `afterHttp`, `startedNanos`는 필수이며 null이나 자동 대체 timing을 허용하지 않는다.
상태 잠금 조회 뒤 최종 Clock과 전용 `paymentAnomalyTicker`를 읽는다. HTTP 전후 wall-clock 역행, 최종 시각이 HTTP 종료보다 이른 경우,
음수 elapsed 또는 최대 관측 나이 초과면 상태·알림 전체 무쓰기다. 정확한 기본 30초 경계는 허용하며 기존 원천 freshness·워터마크 검증도 유지한다.
`nanoTime` 시작값의 부호는 제한하지 않고 정상 overflow wrap을 포함한 차이를 사용한다.
예산은 원천 HTTP 시작부터 잠금 후 판정까지다. auth 전체 조회나 flush·commit의 강제 종료 시한이 아니며 관측하지 않은 모든 시각 역행을 증명하지 않는다.

`PaymentAnomalyAlertPushProcessor → PaymentAnomalyAlertPushPort → PaymentAnomalyAlertPushAdapter`는 기존 `NotificationPushPort`로 전달하는
미연결 기반이다. StateProcessor·Facade·수집기에서 호출하지 않고 자동 실행·새 활성화 설정도 없다. 생성 시 worker 스레드는 0개다.
배치는 1~5,000건 전체 검증 뒤 불변 복사하며 배치 하나가 task 하나다. 단일 worker·대기 16배치·AbortPolicy로 제한한다.
개별 RuntimeException 뒤 나머지를 계속 전달하고 포화·종료 거절은 고정 event key와 reason만 WARN으로 남긴다. 식별자·본문·원문 예외는 기록하지 않는다.
거절된 전달을 DB에 재저장하거나 저장 결과를 취소하지 않는다. 실제 커밋 완료 프록시 반환 뒤 전달 연결은 E3b에서 검증한다.

Adapter가 plain ThreadPoolExecutor를 단독 소유하고 PreDestroy에서 신규 제출 차단, shutdownNow의 대기 큐 폐기·실행 중 interrupt 요청 후
최대 5초 종료 대기를 수행한다. 호출자 interrupt는 복원하고 반복 close는 추가 대기하지 않는다. 매 알림 전 closed·interrupt를 확인하되
검사 직후 send와의 경합으로 한 전송이 시작될 수 있다. 이미 진행 중인 동기 SSE 전송은 interrupt를 무시할 수 있으며 강제 5초 종료를 보장하지 않는다.
worker는 non-daemon이므로 비협조 전송은 JVM 종료를 지연시킬 수 있다. 5초 뒤 미종료는 경고하며 context 종료 이벤트 즉시 차단이나
후속 collector의 종료 순서는 이번 범위에서 보장하지 않는다.

서로 다른 최대 배치 17개의 실행·큐 점유와 18번째 거절·배출 시험은 기능 검증이다. 대기 80,000건·실행 5,000건 외에 PG 생산 중 일시 객체와
기존 SSE 연결·다른 작업까지 포함한 운영 heap 여유는 증명하지 않는다. PG 생산 중 포화·768MiB 통합 계측과 활성화 승인은 E3b 후속이다.

A3a(PR #548)는 payment-service의 읽기 전용 [outbox 원천 관측 API](outbox-observation-guide.md)를 제공한다. A3b는 아래의 operations 탐지기를 연결한다.

### 결제 이상 후보 자동 수집 연결 (#477 E3b)

`operations.notifications.payment-anomaly-alert.enabled`는 기본 `false`이며 메시징·결제 복구 게이트와 독립적이다.
켜면 operations 전용 1스레드 scheduler가 최초 1분 뒤, 실행 종료마다 1분 뒤 다시 수집한다. 전용 ShedLock 이름은
`operations-payment-anomaly-alert`, 기본 lease는 2분이다. lease 만료가 실행 직렬화를 보장하지 않으므로
겹친 실행은 상태 행 NOWAIT 잠금과 원천·로컬 워터마크로 늦은 관측의 저장을 막는다.
현재 ShedLock 해제는 만료된 실행의 소유권을 다시 확인하지 않으므로, 오래 걸린 실행 A가 후속 B의 lease를
짧게 만들어 추가 수집을 허용할 수 있다. 이 경우 원격 조회와 DB 경합은 늘지만 상태 저장은 위 방어를 따른다.
소유권을 확인하는 해제와 A/B/C 중첩 검증은 별도 후속 작업으로 남긴다.

수집은 기존 서비스 토큰으로 활성 관리자 전체를 먼저 100명씩 조회한다. 0명·1,001명·불완전 페이지·인가/통신 실패는
원천 조회와 업무 상태 저장 없이 끝난다. 1,000명은 11번째 빈 페이지까지 확인한다. 이후 payment 원천 HTTP의
전후 Clock과 시작 ticker를 기록해 기존 필수 timing 네 인자 저장 경계에 넘긴다. Facade는 호출자 트랜잭션을
중단하고 원격 I/O를 수행한다. 상태·전체 수신자 알림의 별도 트랜잭션이 실제 정상 커밋 반환한 비어 있지 않은
목록만 전용 비동기 전달기에 넘긴다. 실패하거나 결과가 불명확한 저장은 전송하지 않는다. 전송 실패·큐 포화는
저장을 되돌리거나 재저장하지 않으며 기존 알림 목록에서 확인한다.

원천 오류와 수신자 오류는 정상/해소로 변환하지 않는다. 빈 저장 목록은 정상 최초·억제·시간 거부 중 어느 것인지
구분할 수 없으므로 전송하지 않는다. 고정 분류 로그에는 결제키·금액·개인정보·토큰·예외 원문을 넣지 않는다.
종료 이벤트는 전달기 자신이 속한 ApplicationContext에서 온 경우에만 신규 제출 차단·대기 폐기·interrupt를 요청한다.
이미 시작된 동기 SSE가 interrupt를 무시하면 worker가 5초 안에 종료된다는 보장은 없다.
전달기는 worker 1개·대기 16배치, 배치당 최대 5,000건이다. 한 수집의 저장 결과가 5,000건을 넘으면(여섯 사건 × 1,000명) Facade가 5,000건씩
나눠 넣는다. 큐 포화 · 종료로 거절되면 전달기가 배치마다 고정 경고만 남기고 Facade 는 다음 배치도 시도한다. enqueue 가 예외를 던지면(배치 크기 위반 등)
나머지 배치는 넣지 않는다(최선 전달, 저장은 그대로). 768MiB에서 PG 생산과 큐 포화를 함께 계측하기 전에는
이 크기의 운영 안전성·활성화 승인을 주장하지 않는다. 다른 서비스 원천 확대와 PG/주문 자동 복구도 이 연결 범위 밖이다.

품절 임박 전달은 #800에서 별도 포트와 실행기로 분리했다. 결제 이상과 품절 임박은 각각 worker 1개와 대기 16배치를 갖고,
한쪽 대기열 포화는 다른 쪽 제출을 막지 않는다. 결제 이상 전달 경고는 기존 `payment_anomaly_push_*` 키를 사용한다.
두 실행기는 어드민 SSE 연결을 공통으로 사용하므로 같은 연결의 쓰기는 직렬화되며, 서로 다른 업무 사이의 SSE 도착 순서는 보장하지 않는다.

## 결제 outbox 지연·해소 관측 (#477 A3b)

기본 비활성인 `PAYMENT_OUTBOX_ALERT_ENABLED`는 messaging 활성화와 독립적이다. 릴레이가 꺼진 상태에서도 관측할 수 있다. operations 전용 단일 스레드 스케줄러가 초기 1분 후, 실행 종료마다 1분 간격으로 동작한다. 기존 작업 lease 회수·플래너·알림 보존 스케줄러와 HTTP 대기 스레드를 공유하지 않는다.

수집 락 이름은 `operations-payment-outbox-alert`, 기본 lease는 2분이다. 락 안에서 auth 활성 관리자 전체(100명 페이지, 최대 11회·총 1,000명)를 먼저 조회하고, 성공한 경우에만 payment의 최신 관측을 읽는다. 0명·불완전 페이지·상한 초과·인증 실패는 실패이며 아무 상태도 전진하지 않는다. 두 HTTP 호출은 DB 트랜잭션 밖이다. 기존 internal 서비스 토큰 발급기·Feign 설정과 connect 2초/read 3초, payment-service 서킷을 사용하고 HTTP 재시도하지 않는다. 페이지 전체 수집이나 전체 HTTP 구간에 대한 강제 종료 deadline을 보장하지 않는다.

설정은 `operations.notifications.payment-outbox-alert` 아래 `threshold=5m`, `suppression=1h`, `initial-delay=1m`, `fixed-delay=1m`, `max-observation-age=30s`, `lock-at-most=2m`이다. 기간은 양수·상한 검증을 받는다. 원천 count는 JSON 정수 long이며 음수·누락·null·문자열·소수·boolean·overflow를 거부한다. 시각은 ISO Instant 문자열(마이크로초 이하 정밀도), 0건이면 oldest=null, 양수이면 oldest<=observedAt여야 한다.

최종 처리에서는 `operations.outbox_alert_state`의 PAYMENT 한 행을 NOWAIT로 잠근 뒤 Clock을 읽는다. observedAt은 이전 수락 값보다 엄격히 증가해야 하고 미래가 아니며 최종 현재 시각에서 30초 이내여야 한다. 최종 로컬 시각은 이전 수락 시각보다 뒤이거나 같고, HTTP 전·후·최종 로컬 시각이 역행하지 않아야 한다. nanoTime으로 잰 원천 HTTP 시작부터 최종 처리까지도 30초 이내여야 한다. 관측하지 않은 시계 epoch 사이의 역행을 timestamp만으로 증명할 수는 없다.

NORMAL의 첫 정상 관측도 워터마크를 저장한다. 양수이고 `observedAt-oldestReadyAvailableAt>=5m`면 ACTIVE와 ANOMALY/CRITICAL을 저장한다. 첫 감지 시각은 oldest가 아닌 해당 observedAt이다. ACTIVE에서 같은 조건이 지속되면 실제 마지막 알림의 로컬 시각에서 1시간 경계 이상일 때만 반복한다. 억제 중 관측은 반복 시각을 늦추지 않는다. 양수지만 아직 임계 미만이면 ACTIVE를 유지하고 해소로 보지 않는다. ACTIVE의 신선한 0/null에서만 NORMAL과 ANOMALY/INFO 해소를 한 번 저장한다. 사고 전의 0건은 해소 알림이 없고 새 사고는 이전 사고의 억제 기간과 관계없이 즉시 알린다.

상태와 모든 수신자의 알림은 15초 상한 DB 트랜잭션 하나다. 수신자별 Snowflake 알림 ID를 sourceId에도 넣고 sourceType은 PAYMENT_OUTBOX_ALERT이다. 기존 전역 source 유니크 제약은 유지한다. 첫 INSERT 경쟁·잠금 충돌·중간 알림 실패는 전체 롤백하고 다음 실행이 다시 시도한다. ShedLock lease 만료 뒤 겹쳐도 DB 락·워터마크가 최종 정합성을 지킨다. 커밋 후 불변 수신자 알림 배치를 전용 단일 푸시 스레드의 최대 16개 배치 큐에 전달한다. 느린 SSE는 수집 스레드를 막지 않으며 큐 포화·전달 실패는 안전한 WARN과 함께 최선 전달을 포기하고 저장된 목록으로 복원한다. 인스턴스 간 SSE 브로드캐스트는 제공하지 않는다. 상태 행은 알림 보존 정리로 지우지 않는다.

수집 실패·비정상/오래된/같거나 이전/미래 관측·시계 역행은 기존 상태·사고 시각·워터마크를 그대로 보존한다. 수집 실패 WARN과 timing/freshness/watermark rejected WARN으로 관측 불가를 구분하고 auth·payment·DB·시계를 점검한다. 정상 또는 해소로 추정하지 않는다. 해소는 ready 미발행 행이 없다는 뜻뿐이며 downstream 반영·PG 결제 결과·릴레이 건강을 증명하지 않는다. 알림 문구는 고정 한국어이고 원문 응답·예외·토큰·URL을 로그/알림에 싣지 않는다.

배포 전 auth A1 API와 payment A3a(PR #548), 기존 internal 토큰 배포를 확인하고 Hibernate 생성 operations DDL 스냅숏의 outbox_alert_state 신규 테이블을 적용한다. 새 Vault 비밀은 없다. 현재 operations compose 서비스 정의가 없으므로 실제 배포 프로세스 환경에 플래그를 주입한다. FE 응답 스키마 변경은 없으며 기존 ANOMALY/CRITICAL·INFO 및 목록을 사용한다.

로컬 테스트는 정확한 억제 경계, 중복·억제 워터마크, 0명, 비정상·다중 페이지·상한 수신자, 메타데이터 전용 리스너, ACK/NACK, EmbeddedKafka → H2 → 실제 알림 스트림, 실패 재전달과 sentinel 원문 로그 미노출을 확인한다. PostgreSQL 17 테스트는 실제 JPQL NOWAIT, 동시 첫 INSERT·여러 파티션, 수신자 중간 실패 롤백·재시도를 확인한다. Testcontainers Kafka+PostgreSQL은 커밋 후 SSE 스트림 전달을 확인한다. Docker 테스트는 EnabledWithDockerOrOnCi로 로컬 Docker 부재 시 건너뛰고 CI는 Docker를 요구한다. DDL은 OperationsSchemaSnapshotTest로 대조하며 마지막에 operations cleanTest/check를 실행한다.

### 주문 outbox 지연·해소 관측 (#477)

[#1344](https://github.com/8llow8llowMe/commerce-foundry/pull/1344)의 order-service 읽기 원천, [#1352](https://github.com/8llow8llowMe/commerce-foundry/pull/1352)의
PostgreSQL 사전검증과 [#1362](https://github.com/8llow8llowMe/commerce-foundry/pull/1362)의 독립 `ORDER` 저장·조회 계약을 사용한다.
`ORDER_OUTBOX_ALERT_ENABLED`는 명시적 원천 읽기, `ORDER_OUTBOX_ALERT_COLLECTION_ENABLED`는 주기 수집 게이트다. 둘 다 기본 false이며,
둘 다 true일 때 전용 단일 스레드 스케줄러·푸시 실행기가 등록된다. ShedLock은 `operations-order-outbox-alert` 한 이름을 쓰고,
발행 대기 상태는 `operations.outbox_alert_state`의 `ORDER` 행만 NOWAIT로 잠근다. 결제와 서킷·상태·스케줄러·알림 출처를 공유하지 않는다. 리스 만료로 수집이 겹치면 DB의 행 잠금과 워터마크가 알림 중복을 막는다.

수집은 auth의 활성 대표 관리자(ADMIN·OWNER) 집합에서 주문 조회 권한 `ORDER_READ`를 가진 수신자 전체(페이지 100명, 최대 1,000명)를 먼저 조회한다.
0명·상한 초과·실패일 때 빈 알림이나 더 넓은 수신자로 대체하지 않는다. auth와 order HTTP는 DB 트랜잭션 밖에서 읽고 요청 안에서 재시도하지 않는다.
주문 수신자는 `order-outbox-recipients` 서킷, 원천은 audience가 `order-service`인 서명 토큰과 `order-outbox-observation` 서킷을 사용한다. 실패한 수집은 이전 상태를 유지하며 다음 주기에 다시 읽는다.

판정은 결제 A3b와 같은 `OutboxAlertState` 규칙을 사용한다. HTTP 전후와 잠금 뒤 로컬 Clock이 역행하거나, 원천 요청 시작부터 판정까지
단조 시계의 경과가 설정 한도를 넘으면 아무것도 저장하지 않는다. 원천 표본이 현재보다 미래이거나 너무 오래됐거나 기존 워터마크 이하이면 거부한다.
정체는 `observedAt - oldestReadyAvailableAt >= threshold`, 재알림은 마지막 실제 알림에서 억제 시간 이상일 때다.
열린 사건은 신선한 `0/null`에서 한 번 해소한다. 이 값은 발행 가능한 미발행 행이 없다는 뜻이다. downstream 반영·업무 완료는 별도 확인이 필요하다.

신호는 `ANOMALY`이고, 정체 심각도는 명시한 `WARNING` 또는 `CRITICAL`, 해소는 기존 INFO 계약을 사용한다.
고정 한국어 문구에는 링크·건수·원본 식별자를 싣지 않는다. `ORDER_OUTBOX_ALERT`와 수신자별 Snowflake ID를 사용한다.
`ORDER` 상태와 전체 수신자 알림을 15초 상한 트랜잭션에서 함께 저장한다. 잠금 경합·첫 INSERT 충돌·알림 저장 또는 커밋 실패면 전체 롤백한다.
커밋 성공으로 저장 경계가 반환된 배치만 주문 전용 최대 16개 대기열에 전달한다. SSE는 현재 인스턴스에서 최선 전달하며 실패해도 저장 목록은 남는다.

주문 운영 임계·억제·최대 신선도·초기/반복 간격·락 기간·정체 심각도에는 기본값이 없다. 두 게이트를 켠 환경에서 모두 지정해야 한다.
[배포 가이드](deploy-guide.md#주문-outbox-상태-스키마-호환-477)에 설정 이름과 선행 조건을 기록했다.

합성 PostgreSQL 17과 루프백 auth/order HTTP에서 서명 토큰·수신자 권한·정확한 경계·동일/역순·오래된 관측·HTTP 실패 뒤 재수집,
실제 커밋 실패의 전체 롤백·새 트랜잭션 재시도·커밋 후 SSE와 PAYMENT 불변성을 검증한다.

## 결제 반영 재고 복원 이상 알림 (#808)

order 의 결제 반영 재고 복원 작업(#582, `order-flow-guide.md` §3-6)이 밀리거나 사람 확인(HELD)으로 멈추면 활성 관리자에게 `ANOMALY` 알림을 저장한다.
결제 기록 출처 작업은 복원이 끝나야 거절 회신 · 환불이 나가므로 두 사고 모두 환불 지연을 뜻해 CRITICAL 이다. 구조는 위 A3b 와 같다.

- 게이트: `operations.notifications.payment-restoration-alert.enabled`(`ORDER_RESTORATION_ALERT_ENABLED`, 기본 false). messaging · A3b 와 독립이다.
  설정은 `aging-threshold=30m`(1초~1일) · `suppression=1h`(~7일) · `initial-delay=1m` · `fixed-delay=1m`(~1시간) · `max-observation-age=30s`(~5분) · `lock-at-most=2m`(~10분).
- 수집: 전용 단일 스레드 스케줄러 · 락 `operations-payment-restoration-alert` 안에서 활성 관리자 전체를 먼저 읽고, 성공한 경우에만 order 관측
  (`GET /internal/v1/payment-restorations/observation`, `api-design-guide.md` §1-5a)을 읽는다. 두 HTTP 는 DB 트랜잭션 밖이고 order-service 서킷을 쓰며 재시도하지 않는다.
  응답은 성공 봉투 · 정수 long 건수 · 마이크로초 이하 ISO Instant · 0 건이면 null · 양수면 관측 시각 이하만 받는다. 그 밖은 `NOTIFICATION_054` 로 관측 불가다.
- 판정: 한 관측으로 `outbox_alert_state` 의 두 행을 **언제나 `RESTORE_AGING` → `RESTORE_HELD` 순서로** NOWAIT 잠그고 A3b 와 같은 `OutboxAlertState.accept` 로 판정한다.
  - `RESTORE_AGING` — 대기 수 > 0 이고 `관측 시각 − 가장 오래된 대기 등록 시각 ≥ aging-threshold` 면 사고.
  - `RESTORE_HELD` — HELD 수 > 0 이면 즉시 사고(임계 0).
  - 둘 중 하나라도 신선도 · 워터마크 · 시계 검증을 통과하지 못하면 둘 다 저장하지 않는다(두 행의 워터마크가 함께 움직인다).
  - 사고가 이어지면 마지막 알림부터 1시간 경계에서만 반복하고, 사고 중 신선한 0 관측에서 해소 INFO 를 한 번 저장한다. 사고 전의 0 은 알림이 없다.
- 저장 · 전달: 상태와 모든 수신자 알림은 15초 상한 트랜잭션 하나다. `sourceType=PAYMENT_RESTORATION_ALERT`, 링크 `/admin/payments`.
  커밋 뒤 전용 단일 푸시 스레드(최대 16 배치 큐)로 SSE 에 최선 전달하고, 실패하면 저장된 목록으로 복원한다.
- 문구(고정, 업무 언어): 장기 대기 "환불 대기 결제의 재고 정리가 N분 넘게 끝나지 않았습니다. 결제 화면에서 환불 대기 건을 확인해 주세요."(N 은 임계),
  사람 확인 "사람 확인이 필요한 환불 대기 결제가 있습니다. 결제 화면에서 해당 건을 확인하거나 개발 담당자에게 알려 주세요.",
  해소 "환불 대기 결제의 재고 정리가 정상으로 돌아왔습니다." · "사람 확인이 필요하던 환불 대기 결제가 모두 정리되었습니다."
- 실패: 수집 실패 · 비정상/오래된/같거나 이전/미래 관측 · 시계 역행은 상태를 보존하고 WARN(`Payment restoration observation ...`)만 남긴다. 정상 · 해소로 추정하지 않는다.
  해소는 대기 · HELD 행이 없다는 뜻뿐이며 환불 완료를 증명하지 않는다. 주문 · 결제 아이디 · 원문 응답 · 예외는 알림 · 로그에 싣지 않는다.
- 배포: `deploy-guide.md` "결제 반영 재고 복원 이상 알림 활성화 (#808)". 원천 CHECK 확장 운영 DDL 이 필요하다. FE 응답 스키마 변경은 없다.

## 환불 기록 연속 실패 이상 알림 (#727)

결제 후 취소 · 반품의 환불이 결제사에서 끝났는데 주문 반영(order tx2)이 같은 클레임에서 503 `ORDER_036` 으로 잇달아 실패하면 활성 관리자에게 `ANOMALY` 알림을 저장한다.
order 가 기준 횟수(`order.claim-refund-recording-alert.threshold`, 기본 3) 이상 잇달아 실패해 아직 재시도 중인 클레임만 세어 준다(`order-flow-guide.md` §5
"환불 기록 연속 실패 경보"). 돈은 안전하다(payment 는 같은 claimId 성공 원장으로 PG 없이 200) — 주문 · 클레임 화면이 실제와 어긋난 상태라 WARNING 이다. 구조는 위 #808 과 같다.

- 게이트: `operations.notifications.refund-recording-alert.enabled`(`REFUND_RECORDING_ALERT_ENABLED`, 기본 false). messaging · 다른 이상 알림과 독립이다.
  설정은 `suppression=1h`(~7일) · `initial-delay=1m` · `fixed-delay=1m`(~1시간) · `max-observation-age=30s`(~5분) · `lock-at-most=2m`(~10분).
- 수집: 전용 단일 스레드 스케줄러 · 락 `operations-refund-recording-alert` 안에서 활성 관리자 전체를 먼저 읽고, 성공한 경우에만 order 관측
  (`GET /internal/v1/claim-refund-recordings/observation`, `api-design-guide.md` §1-5b)을 읽는다. 두 HTTP 는 DB 트랜잭션 밖이고 order-service 서킷을 쓰며 재시도하지 않는다.
  응답은 성공 봉투 · 정수 기준(2 이상) · 정수 long 건수 · 마이크로초 이하 ISO Instant · 0 건이면 null · 양수면 관측 시각 이하만 받는다. 그 밖은 `NOTIFICATION_055` 로 관측 불가다.
- 판정: `outbox_alert_state` 의 `REFUND_RECORDING` 한 행을 NOWAIT 잠그고 A3b 와 같은 `OutboxAlertState.accept` 로 판정한다. 멈춘 클레임 수 > 0 이면 즉시(임계 0) 사고,
  이어지면 마지막 알림부터 1시간 경계에서만 반복하고, 사고 중 신선한 0 관측에서 해소 INFO 를 한 번 저장한다. 사고 전의 0 은 알림이 없다.
- 저장 · 전달: 상태와 모든 수신자 알림은 15초 상한 트랜잭션 하나다. `sourceType=REFUND_RECORDING_ALERT`, 링크 `/admin/claims`.
  커밋 뒤 전용 단일 푸시 스레드(최대 16 배치 큐)로 SSE 에 최선 전달하고, 실패하면 저장된 목록으로 복원한다.
- 문구(고정, 업무 언어, 건수 · 클레임 번호 · 고객 정보 없음): 사고 "결제사 환불은 끝났지만 주문에 반영되지 않는 취소 · 반품이 있습니다. 클레임 화면에서 환불 대기 건을
  확인하거나 개발 담당자에게 알려 주세요.", 해소 "주문에 반영되지 않던 취소 · 반품 환불이 모두 정리되었습니다."
- 운영자 대응: 클레임 화면에서 환불 대기가 오래된 건을 찾고 결제 관리 화면의 환불 기록과 대조한다. 클레임 아이디는 order ERROR 로그
  `claim refund recording keeps failing, operator check needed` 에 있다(알림에는 싣지 않는다). 원인(주문 행 이상 등)은 개발 담당자가 확인한다.
- 실패: 수집 실패 · 비정상/오래된/같거나 이전/미래 관측 · 시계 역행은 상태를 보존하고 WARN(`Refund recording observation ...`)만 남긴다. 정상 · 해소로 추정하지 않는다.
  해소는 기준 이상 연속 실패 클레임이 없다는 뜻뿐이며 주문 반영 완료를 증명하지 않는다.
- 배포: `deploy-guide.md` "환불 기록 연속 실패 이상 알림 활성화 (#727 PR-B)". 원천 CHECK 확장 운영 DDL 이 필요하다. FE 응답 스키마 변경은 없다.

## 운영자 권한별 수신자 · 수신자별 요약 알림 (#224 P1-2 · P1-3 · P2 · P3-2)

운영 비서 업무 할 일 알림(출고 지연 주문 · 미처리 반품 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정)의 notification 쪽 경계다. 부르는 쪽은 operationsassistant 의 스캔 Facade 하나이고(#224 P1-3 · P2 · P3-2,
게이트 기본 OFF — [operations-assistant.md](operations-assistant.md) "업무 할 일 탐지 실행" · "미처리 반품 탐지" · "반복 취소 회원" · "고액 주문" · "같은 배송지 여러 계정"), 미출고 탐지는 `FULFILLMENT_READ`,
미처리 반품 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 탐지는 `ORDER_READ` 로 수신자를 읽어 기존 종류 `ANOMALY` 로 보낸다(출처 `ASSISTANT_OVERDUE_FULFILLMENT` · `ASSISTANT_UNRESOLVED_RETURN` ·
`ASSISTANT_REPEATED_CANCELLATION` · `ASSISTANT_HIGH_VALUE_ORDER` · `ASSISTANT_SHARED_ADDRESS`, 링크 `/admin/orders?status=PREPARING` · `/admin/claims?type=RETURN` · `/admin/claims?type=CANCELLATION` ·
`/admin/assistant/findings?type=HIGH_VALUE_ORDER` · `/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS`). 반복 취소 회원 알림의 제목 · 본문은
기간 · 하한 · 회원 수만 담고 회원 아이디 · 이름 · 주문번호 · 금액을 담지 않는다. 고액 주문 알림은 건수만 담고 기준 금액도 담지 않는다.
주문 목록에 금액 필터가 없어 고액 주문 알림은 그 종류로 거른 탐지 결과 목록을 연다.
같은 배송지 여러 계정 알림은 기간 · 하한 · 배송지 건수만 담고 배송지 · 받는 분 · 회원 · 주문번호를 담지 않는다. 링크도 고액 주문과 같은 모양이다.
새 알림 종류 · DB CHECK 변경 · 새 Vault 비밀 · FE 응답 스키마 변경은 없다. 위의 시스템 경보(대표 관리자 전원, `NotificationRecipientPort`)와 수신자 범위가 다르다.
결제 결과 미확정 탐지(`PAYMENT_UNKNOWN_STUCK`, #224 P3-1 PR-C)는 이 경계를 쓰지 않는다 — 같은 사건을 위 결제 이상 알림(ADMIN · OWNER)이 이미 알려 목록 전용이고,
스캔 Facade 가 수신자 조회 전에 그 종류를 건너뛴다(`AssistantFindingTypePolicy.alertRecipients` 가 `NONE`).
결제 실패 급증 탐지(`PAYMENT_FAILURE_SPIKE`, #224)는 알림을 보내지만 **수신자 경로가 다르다**. 조회 권한 `SETTLEMENT_READ` 는 대표(ADMIN · OWNER)만 가진 권한이고 아래 운영자 조회의 허용 목록 밖이다.
목록을 넓히면 대표 전용 범위가 업무 할 일 알림의 GET 으로 넓어지므로, 대신 `AdminNotificationRecipientProcessor.findRecipients(SETTLEMENT_READ)`(NEVER)가 위 시스템 경보와 같은 `NotificationRecipientPort`
(auth `admin-notification-recipients`)를 읽는다. 0명 · 1,000명 초과 · 실패는 예외라 결과만 저장하고 다음 주기에 다시 알린다. 저장 · 전달은 아래 요약 알림 경계를 그대로 쓴다(종류 `ANOMALY`,
출처 `ASSISTANT_PAYMENT_FAILURE_SPIKE`, 링크 `/admin/payments?status=FAILED`). 제목에는 통화 · 기간 · 기준만 담는다. 위 결제 이상 알림의 여섯 버킷에는 `FAILED` 가 없어
한 결제를 동시에 세지는 않지만, `UNKNOWN` 이 재조회로 `FAILED` 로 확정되면 결제 이상 알림에 이어 급증 알림이 갈 수 있다.

- 수신자: `OperatorNotificationRecipientProcessor.findRecipients(AdminPermission)` — DB 트랜잭션 안에서 부르면 실패한다(NEVER). auth
  `GET /internal/v1/operator-notification-recipients?authority=&afterId=&size=100`(서비스 토큰, 응답 `{memberIds:[String]}`) 을 `afterId=0` 부터 마지막 아이디로 keyset 순회해
  그 권한을 가진 **활성 운영자 전원**(ADMIN · OWNER · MANAGER · STAFF)을 읽는다. 보내는 권한은 auth 허용 목록
  `FULFILLMENT_READ` · `ORDER_READ` · `CS_READ` · `INVENTORY_READ` · `CATALOG_READ` · `REPORT_READ`(`OperatorNotificationRecipientQueryPort.SUPPORTED_AUTHORITIES`)
  안이어야 하고, 밖이면 Processor 가 호출 없이 `IllegalArgumentException` 으로 막는다(auth 는 400 으로 거절한다 — 원격 어댑터도 같은 목록을 다시 확인한다).
  누적 1,000명(`OperatorNotificationRecipients.MAX_RECIPIENTS`, fan-out 과 같은 상한)이 상한이라 1,000명이면 끝 확인 빈 페이지까지 최대 11번 부르고, 넘으면 절삭하지 않고 실패다. 그 권한의 운영자가 없으면 빈 목록이다.
  페이지마다 성공 봉투 · 100개 이하 · 정규형 양의 long 문자열 · 커서보다 큰 엄격한 오름차순만 받는다. 전송 오류 · 시간 초과 · 열린 `auth-service` 서킷 · 비정상 페이지 ·
  상한 초과는 모두 원인 · 원격 본문 없이 `NOTIFICATION_050`(`RECIPIENTS_UNAVAILABLE`) 하나이고, 앞서 읽은 페이지로 일부만 돌려주지 않는다.
  페이지 조회는 auth DB 전체를 묶은 스냅숏이 아니다.
- 저장: `OperatorSummaryNotificationProcessor.fanOut(수신자, 종류, 심각도, 제목, 링크, 출처 종류)` — 호출자 트랜잭션에 합류한다(MANDATORY).
  양수 · 중복 없는 수신자 1~1,000명(비면 거절 — 받을 사람이 없으면 부르지 않는다)과 기존 알림 종류(예: `ANOMALY`)를 받는다.
  수신자마다 새 Snowflake 아이디를 알림 아이디이자 `sourceId` 로 써서(위 결제 이상 알림과 같은 방식) 전역 유니크 `(source_type, source_id, kind)` 를 수신자끼리 다투지 않고,
  운영자별 읽음은 알림 행이 따로 갖는다. 모든 입력을 검증한 뒤 기존 `NotificationBatchInsertPort` 로 한 번에 저장한다(1,000건 < 배치 상한 5,000).
  제목 · 링크에는 건수 · 화면 경로만 둔다 — 주문번호 · 고객 정보 · 금액을 넣지 않는다.
- 커밋 뒤 SSE 전달은 부른 쪽(스캔 Facade) 몫이다. 반환 목록은 외부 트랜잭션이 있을 때 커밋 증거가 아니다.
  부른 쪽은 커밋 뒤 `OperatorSummaryNotificationPushProcessor.push(저장된 알림)` 만 부른다 — 트랜잭션 안에서 부르면 실패한다(NEVER), 1~5,000건.
  전달은 다른 업무 전달기와 나눈 전용 1스레드 · 16배치 대기열(`OperatorSummaryNotificationPushAdapter`, 로그 접두 `operator_summary_push_*`)이 최선으로 하고,
  대기열이 차거나 종료 중이면 버린다 — 알림 행은 남아 목록 · 미읽음 수로 따라잡는다. 알림 한 건씩 다시 읽지 않고 저장 결과를 그대로 보낸다.
- 탐지 결과 상태 · 알림 억제는 [operations-assistant.md](operations-assistant.md) "탐지 결과 저장".
