# 개발 배포 검증

배포와 라벨 정책은 [Jenkins CI/CD 가이드](jenkins-cicd-guide.md#5-배포-라벨-게이트-fail-closed)를 따른다.

## 모듈 배포 라벨 합성 검증 (#198)

Groovy CLI와 `groovy-json`이 있는 환경에서 저장소 루트의 아래 명령을 실행한다.

```bash
groovy scripts/test_jenkins_backend_cd_label_gate.groovy
```

CLI 대신 Groovy 라이브러리 디렉터리를 사용할 때는 `GROOVY_LIB_DIR`에 core·JSON JAR가 있는 경로를 지정한다.

```bash
java -cp "$GROOVY_LIB_DIR/*" groovy.ui.GroovyMain scripts/test_jenkins_backend_cd_label_gate.groovy
```

공용 Jenkinsfile의 경로 판정·PR 라벨 조회·배포 허용 함수만 가져와 합성 Git 및 GitHub 응답으로 검증한다. `.github/labeler.yml`의 대상·다른 모듈·core·문서 경로 매핑도 함께 대조한다.

- 모듈 내 Markdown과 의존하지 않는 다른 모듈 경로는 변경 영향과 PR 라벨 수집 범위에서 제외된다. 자기 모듈과 의존 core 경로는 변경 범위에 들어간다.
- 라벨 없음, `backend-core`·`backend-docs` 또는 다른 모듈 라벨만 있으면 대상 모듈의 배포를 건너뛴다. 현재 브랜치에 머지된 PR의 정확한 대상 모듈 라벨로 배포 허용을 확인한다.
- 연속 머지의 범위 내 PR 라벨 합집합과 캐시된 닫힌 PR 조회를 대조한다. 직접 push는 라벨이 없고, GitHub 조회 오류는 배포를 차단해 `UNSTABLE`을 남긴다.

검증 범위는 발췌한 함수와 합성 응답이다. Jenkins CPS, 실제 GitHub App 권한, 파이프라인 단계 실행, Vault·컨테이너·배포 호스트는 미검증이다. 기존 CI에서 이 독립 Groovy 시험은 수동 실행 대상이다.

## Vault 로그 마스킹과 임시 파일 합성 검증 (#198)

Linux에서 Bash, jq 1.6 이상, Python 3.9 이상, Groovy CLI와 기본 파일 유틸리티를 준비한다. 쓰기 가능한 임시 디렉터리가 있는 환경에서 저장소 루트의 아래 명령을 실행한다. Groovy CLI 대신 JAR를 쓸 때는 먼저 `GROOVY_LIB_DIR`을 환경 변수로 내보낸다.

```bash
python3 -B scripts/test_jenkins_backend_cd_vault_log_contract.py -v
```

공용 Jenkinsfile의 `deployShellScript()` 반환 문자열을 Groovy로 해석하고 Bash와 jq로 실행한다. 임시 홈과 작업 디렉터리를 쓰고 `curl`, `rsync`, `docker`는 로컬 스텁으로 대체한다.

- 성공 실행에서 Vault 로그인·읽기·토큰 폐기 순서와 `.env.runtime`의 허용 키, 반대 환경 포트 자리값을 확인한다. Compose 설정 호출 시점에 `.env.runtime`과 Vault JSON 두 파일은 권한 600, JSON 디렉터리는 권한 700인지 검사한다.
- 기동 점검 실패의 컨테이너 표준 출력·표준 오류에서 짧은 토큰, 서로 겹치는 값, Compose에 전달하지 않은 여러 줄 키를 `****`로 가리는지 확인한다. 마스킹 필터가 출력 전에 실패하도록 주입해 원문 로그 대신 안내가 나오는지 확인한다.
- Vault 읽기 실패와 필수 키 공백에서 Compose 호출 전에 종료하는지 확인한다. Compose 설정 실패 시 이미 만든 파일을 정리하며 컨테이너 로그를 수집하지 않는지도 확인한다. 읽기 실패 시 종료 처리에서 토큰 폐기를 요청한다. 초기 잔재는 로그인 전에, 이번 실행의 `.env.runtime`과 Vault 작업 디렉터리는 성공·실패·조기 종료 뒤에 제거되는지 검사한다.

검증 범위는 Bash 출력과 로컬 임시 파일이다. 실제 Jenkins의 자격 증명 마스킹과 저장 기록, Vault 폐기 성공, Compose 자체 출력, SIGKILL 직후 Jenkins `finally` 동작은 별도 확인이 필요하다. 이 시험은 `codex-team-check`의 Windows 실행에서 건너뛰므로 Linux에서 수동으로 실행한다.
