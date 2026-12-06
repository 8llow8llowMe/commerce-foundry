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
