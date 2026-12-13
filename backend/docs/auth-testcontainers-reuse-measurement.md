# 인증 모듈 전체 Testcontainers 재사용 측정 (#151)

[PR #1601](https://github.com/8llow8llowMe/commerce-foundry/pull/1601)의 직전 `develop` 커밋 `c91b4c3ac36018ebecf9693565b11b0421730529`(A)과 머지 커밋 `e9050edc038b50f81c48b6b97d3a13e9b04073bd`(B)를 비교했다. 두 커밋 사이의 변경은 PostgreSQL을 공유하는 회원 저장소 시험 세 클래스와 테스트 보조 코드다. 이전 PR의 표적 15건 비교를 보완하기 위해 이번에는 `auth-service`의 `test` 태스크 전체를 실행했다.

## 실행 조건

한 Cloud 호스트에서 측정했다. 호스트에서 확인한 자원은 vCPU 5개, 메모리 한도 16 GiB였고 Gradle worker는 최대 4개, 실제 테스트 JVM은 실행당 1개였다. JDK 21.0.13.1, Gradle 9.7.1, Docker 29.9.2를 사용했다. 두 커밋을 별도 detached worktree에 열고, 각 `backend/`에서 테스트 컴파일을 한 번 준비했다. 의존성 캐시와 준비된 컴파일 산출물을 사용했고 테스트는 매번 `--rerun`으로 실행했다. 빌드·구성 캐시는 비활성화했다.

```bash
CI=true ./gradlew :service:auth-service:testClasses \
  --offline --max-workers=4 --no-build-cache --no-configuration-cache --console=plain

CI=true ./gradlew :service:auth-service:test --rerun \
  --offline --max-workers=4 --no-build-cache --no-configuration-cache --console=plain --info --profile
```

측정은 `A → B`, `B → A`, `A → B` 세 쌍을 순차 실행했다. Gradle 명령 벽시간은 호출부터 프로세스가 반환할 때까지 잰 값이고, `test` 태스크는 Gradle 프로파일에서 읽었다. `--info` 로그에서 확보한 Testcontainers ID를 같은 호스트의 `docker events --filter type=container` 이벤트와 대조했다. 각 ID의 `create`, `start`, `die`, `destroy`를 확인하고, 마지막 `destroy`가 Gradle 반환보다 늦으면 그 차이를 벽시간에 더했다. 실행별로 `docker ps -aq --no-trunc` 결과를 대조해 해당 ID의 잔류를 확인했다.

## 실행별 결과

시간은 초 단위다. 컨테이너 수는 PostgreSQL, Redis, 정리용 Ryuk을 포함한 Testcontainers 기동 수다.

| 순서 | 커밋 | Gradle `test` | Gradle 명령 | 마지막 삭제까지 | 시험 | `FROM-CACHE` | PostgreSQL / 전체 기동 | 정리 후 잔류 |
| ---: | :---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | A | 267.97 | 270.474 | 279.525 | 1,658 | 0 | 13 / 22 | 0 |
| 2 | B | 251.78 | 255.332 | 264.898 | 1,658 | 0 | 11 / 20 | 0 |
| 3 | B | 257.94 | 262.721 | 272.525 | 1,658 | 0 | 11 / 20 | 0 |
| 4 | A | 292.53 | 297.732 | 306.927 | 1,658 | 0 | 13 / 22 | 0 |
| 5 | A | 243.24 | 248.231 | 257.281 | 1,658 | 0 | 13 / 22 | 0 |
| 6 | B | 230.59 | 234.756 | 244.879 | 1,658 | 0 | 11 / 20 | 0 |

성공한 여섯 번의 JUnit XML에서 클래스와 사례명 목록이 모두 같았다. 매 실행의 실패·오류·건너뜀은 0건이었다. Redis 8개와 Ryuk 1개는 실행마다 같았다.

## 중앙값과 변동 폭

괄호는 최솟값~최댓값이며, 폭은 두 값의 차이다.

| 측정값 | A 중앙값 (범위) | A 폭 | B 중앙값 (범위) | B 폭 | 중앙값 차이 (B−A) |
| --- | ---: | ---: | ---: | ---: | ---: |
| Gradle `test` | 267.97 (243.24~292.53) | 49.29 | 251.78 (230.59~257.94) | 27.35 | −16.19 |
| Gradle 명령 | 270.474 (248.231~297.732) | 49.501 | 255.332 (234.756~262.721) | 27.965 | −15.142 |
| 마지막 삭제까지 | 279.525 (257.281~306.927) | 49.646 | 264.898 (244.879~272.525) | 27.646 | −14.627 |

마지막 컨테이너 삭제까지의 시간은 같은 쌍에서 B가 차례로 14.627초, 34.402초, 12.402초 짧았다. Gradle 반환 뒤 마지막 삭제까지 걸린 시간의 중앙값은 A 9.051초, B 9.804초였다. 실행당 PostgreSQL 기동은 13개에서 11개로 줄었고 모든 실행에서 정리를 확인했다.

## 제외한 시도와 적용 범위

첫 측정 시도는 Docker 이벤트 형식이 현재 CLI에서 지원하지 않는 ID 필드를 읽어 Gradle을 실행하기 전에 중단됐다. `Actor.ID` 필드로 수정하고 A부터 다시 시작했다. 준비 컴파일과 중단된 시도는 표의 시간과 건수에서 제외했다.

실측 범위는 이 Cloud 호스트의 Auth 전체 `test` 태스크와 그 실행이 만든 Testcontainers의 정리까지다. `CI=true`는 저장소의 CI용 테스트 동작을 적용하는 데 사용했다. GitHub Actions의 그룹 벽시간과 다른 서비스의 성능은 이 수치로 판단할 수 없다. 전후 측정값의 범위가 일부 겹치므로 중앙값 차이는 이 여섯 실행에서 관측한 값으로 해석한다.
