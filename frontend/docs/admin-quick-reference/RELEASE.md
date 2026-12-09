# 어드민 빠른 참조 매뉴얼 배포

| 항목        | 값                                                                                           |
| ----------- | -------------------------------------------------------------------------------------------- |
| 매뉴얼 판본 | v1.0                                                                                         |
| 화면 기준   | 2026-12-09 · develop `93190f09bd20ee3ee4371a8f7f19571b2b98009f`                              |
| 배포 파일   | [admin-quick-reference-ko.pdf](../../apps/admin/public/manuals/admin-quick-reference-ko.pdf) |
| 어드민 URL  | `/manuals/admin-quick-reference-ko.pdf`                                                      |
| 응답        | 기존 Next 정적 파일 · `application/pdf`                                                      |

어드민과 같은 출처에서 위 경로를 사용합니다. 버전은 본문의 첫 페이지에 표시하며 같은 경로에서 파일을 교체합니다.
기존 standalone 패키징이 `apps/admin/public`을 포함하므로, 코드나 별도 라우트 없이 릴리스 이미지에 파일이 들어갑니다.
확장자 경로는 어드민 로그인 프록시 대상에서 빠집니다. 이 PDF는 공개 저장소와 정적 URL에 올릴 수 있는 합성 자료만 담습니다.
어드민 도움말의 열기와 다운로드는 S8이 같은 URL에 연결합니다. 열기는 새 탭, 다운로드는 동일 출처 링크의 `download` 속성을 사용할 수 있습니다.
[어드민 Dockerfile](../../apps/admin/admin.Dockerfile) · [standalone 배포 문서](../deploy.md)

## 원본과 합성 화면

[첫 페이지](README.md), [업무 절차](verified-workflows.md), `images/`가 편집 원본입니다. 첫 페이지의 목차 링크는 한 PDF 안의 장으로 이동합니다.
화면이 바뀌면 매뉴얼 판본과 화면 기준, 해당 문구와 필요한 합성 캡처를 갱신하고 PDF를 다시 생성합니다.

- 공통 도움말, 재고, 페이지 초안 그림은 #1441의 합성 캡처입니다. [원본 변경 #1441](https://github.com/8llow8llowMe/commerce-foundry/pull/1441)
- 새 그림은 `5335a84c`의 어드민 standalone을 루프백에서 실행하고, 기존 브라우저 시험의 임시 복사본에 해당 단언 직후 캡처만 추가해 얻었습니다. 주문은 샘플 송장 연습 완료, 배송은 해외 정책의 합성 국가 그룹, 설정은 푸터 초안 저장 메시지를 촬영했습니다. [주문 시험](../../browser-tests/admin-order-payment-help.test.mjs) · [배송 시험](../../browser-tests/admin-shipping-policy-help.test.mjs) · [설정 시험](../../browser-tests/admin-contextual-help.test.mjs)
- 절차를 대조한 머지 가이드는 [공통 #1428](https://github.com/8llow8llowMe/commerce-foundry/pull/1428), [분석 #1429](https://github.com/8llow8llowMe/commerce-foundry/pull/1429), [회원·CS #1431](https://github.com/8llow8llowMe/commerce-foundry/pull/1431), [상품·재고 #1435](https://github.com/8llow8llowMe/commerce-foundry/pull/1435), [배송 #1436](https://github.com/8llow8llowMe/commerce-foundry/pull/1436), [쇼핑몰 설정 #1437](https://github.com/8llow8llowMe/commerce-foundry/pull/1437), [전시 #1438](https://github.com/8llow8llowMe/commerce-foundry/pull/1438)입니다. 주문 가이드는 develop의 [#1414 반영 커밋](https://github.com/8llow8llowMe/commerce-foundry/commit/84bb0aea71079daebf965d35cea055726d0acf94)에서 확인했습니다. [#1416 반영 커밋](https://github.com/8llow8llowMe/commerce-foundry/commit/7509ce878723e2c34e52a6091b589965ef4dc223) · [운영 알림 시험](../../apps/admin/src/components/sales-report/SalesReportNotification.browser.mjs)

## 글꼴

Noto Sans CJK KR Regular와 Bold를 사용합니다. Debian `fonts-noto-cjk` 패키지의 한글 글꼴을 Chromium이 부분 포함합니다.
PDF에는 문서에 필요한 글리프만 포함되며, 원본 글꼴 파일은 저장소에 추가하지 않습니다.
원본과 사용 허가는 [Noto CJK](https://github.com/notofonts/noto-cjk)와 [SIL Open Font License 1.1](https://github.com/notofonts/noto-cjk/blob/main/Sans/LICENSE)에서 확인합니다.
검증한 Debian 패키지는 `1:20240730+repack1-1`입니다. `fc-match 'Noto Sans CJK KR'`로 실제 선택 파일을 확인할 수 있습니다.

## 재생성

검증한 조합은 Debian 13, Python 3.12, Pandoc 3.1.11.1, Chromium 156.0.8078.79, Playwright 1.62.0, pypdf 6.21.4입니다.
Pandoc, Chromium, `fonts-noto-cjk`, Poppler를 설치한 환경에서 저장소 루트 기준 다음을 실행합니다.
렌더러는 로컬의 원본·글꼴·이미지만 읽고, 브라우저로 들어오는 요청을 임시 루프백 출처에 한정합니다.

```sh
python3 -m venv /tmp/cf-admin-manual-venv
/tmp/cf-admin-manual-venv/bin/pip install playwright==1.62.0 pypdf==6.21.4
/tmp/cf-admin-manual-venv/bin/python frontend/docs/admin-quick-reference/render-pdf.py
```

다른 Chromium 위치는 `--chromium`, 확인용 출력 경로는 `--output`으로 지정합니다.
아래 명령으로 A4 크기, 한글 텍스트, 내장 글꼴과 전체 페이지 렌더를 확인합니다.

```sh
pdf=frontend/apps/admin/public/manuals/admin-quick-reference-ko.pdf
pdfinfo "$pdf"
pdffonts "$pdf"
pdftotext -layout "$pdf" /tmp/cf-admin-manual.txt
pdftoppm -r 110 -png "$pdf" /tmp/cf-admin-manual
```

첫 페이지에서 목차의 각 목적지를 확인하고 PDF 뷰어에서 한글 업무명과 설명을 검색·선택해 복사합니다.
페이지 PNG의 본문, 표, 그림, 바닥글을 확인하고 원본·이미지·PDF에 실제 고객·주문·운영자 데이터가 없는지 검토합니다.
마지막으로 어드민 standalone의 `public`에 파일을 포함해 동일 출처 URL 응답과 파일 바이트를 대조합니다.

같은 도구 조합으로 재생성하면 본문 텍스트·페이지 렌더·링크·메타데이터가 일치합니다. Chromium의 PDF 접근성 태그 내부 ID는 달라질 수 있으므로 재생성 검증에는 위 항목을 대조합니다.

S8 브라우저 시험의 값은 `ADMIN_HELP_TEST_PDF_VERSION='개정판 v1.0'`와
`ADMIN_HELP_TEST_PDF_BASIS='화면 기준 2026-12-09 (develop 93190f09)'`입니다. 도움말 버튼이 연동된 빌드에서 두 값을 함께 지정합니다.
[도움말 접근 시험](../../browser-tests/admin-help-quick-reference.test.mjs)
