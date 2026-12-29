import type { Currency } from '@cf/api-client';

/** 서버 전용. 브라우저는 게이트웨이를 직접 부르지 않는다. */
export const gatewayUrl = process.env.GATEWAY_URL ?? 'http://localhost:8000';

/**
 * 서버 전용. 언어 전용 호스트(`en=en.example.com`). 없으면 모든 언어가 경로 방식(/en/...)이다.
 * proxy 도 읽으므로 빌드 · 실행 모두에 같은 값을 준다.
 */
export const localeHosts = process.env.LOCALE_HOSTS;

/** 기본 호스트의 정식 주소(끝 슬래시 없이) — hreflang · canonical 의 절대 주소. 빌드 시점에 들어간다(NEXT_PUBLIC_) */
export const siteUrl = (process.env.NEXT_PUBLIC_SITE_URL || 'http://localhost:3000').replace(
  /\/+$/,
  '',
);

/**
 * 서버 전용. 메인 전시 미리보기(#71)를 iframe 으로 여는 어드민 origin(예: https://admin.example.com).
 * `/preview/*` 의 `frame-ancestors` 와 postMessage 발신자 확인에 쓴다. 비우면 개발에서는 http://localhost:3001,
 * 운영에서는 미리보기를 닫는다(어느 사이트도 iframe 으로 열 수 없다). proxy 도 읽으므로 빌드 · 실행 모두에 같은 값을 준다.
 */
export const adminOrigin =
  process.env.ADMIN_ORIGIN ||
  (process.env.NODE_ENV === 'production' ? undefined : 'http://localhost:3001');

/**
 * 토스페이먼츠 결제위젯 클라이언트 키(`test_gck_` · `live_gck_`, 공개돼도 되는 키 — `backend/docs/payment-guide.md` §2). 빌드 시점에 들어간다(NEXT_PUBLIC_).
 * 서버 화면이 읽어 결제 화면에 넘긴다. 비었거나 결제위젯 키 형식이 아니면 결제위젯을 띄우지 않는다(`widgetClientKey`).
 */
export const tossClientKey = process.env.NEXT_PUBLIC_TOSS_CLIENT_KEY;

/** 켜기 플래그 해석 — 정확히 `true` 일 때만 켠다. `TRUE` · `1` · 빈 값 · 없음은 모두 꺼짐(닫힌 기본값) */
export function isFlagOn(value: string | undefined): boolean {
  return value === 'true';
}

/**
 * 서버 전용 런타임 키. 방문 분석 수집(#227) — 동의 배너 · 푸터 "방문 분석 설정" · 상품 조회 전송 · BFF 수집 경로를 함께 켠다. **기본 꺼짐.**
 * BE `visit-analytics.enabled`(같은 이름의 env `VISIT_ANALYTICS_ENABLED`)와 짝이다. 켜기 전에 개인정보처리방침의 방문 분석 항목과
 * 운영 동의 · 보존 정책을 확인한다(`backend/docs/visit-analytics.md`). NEXT_PUBLIC 이 아니라 번들에 박히지 않는다 — 다시 빌드하지 않고
 * 컨테이너 env 만 바꿔 재시작하면 켜고 끈다. 서버(레이아웃 · 상세 페이지 · BFF)가 읽어 그릴지 · 보낼지를 정한다.
 */
export const visitAnalyticsEnabled = isFlagOn(process.env.VISIT_ANALYTICS_ENABLED);

/**
 * 서버 런타임 플래그. 게시 페이지 공개 렌더러(#75) — `/pages/{slug}` 화면과 그 이미지 BFF 경로를 함께 연다. 기본 꺼짐.
 * 요청마다 읽는다(테스트가 env 를 바꿔 끼운다).
 */
export function publicPageRendererEnabled(): boolean {
  return isFlagOn(process.env.STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED);
}

/** 서버 런타임 플래그. 가입 화면·BFF와 auth-service를 함께 전환한다(#1957, #1958). */
export function signUpEmailVerificationEnabled(): boolean {
  return isFlagOn(process.env.AUTH_SIGNUP_EMAIL_VERIFICATION_ENABLED);
}

/** 서버 런타임 설정. 상품 서비스와 같은 허용 목록을 설정하며, 비어 있거나 유효하지 않으면 기본값만 사용한다. */
export function storeSelectableCurrencies(): Currency[] {
  const values = (process.env.STORE_SELECTABLE_CURRENCIES ?? '').split(',').map((v) => v.trim());
  if (!values.every((v) => v === 'KRW' || v === 'USD')) return [];
  return [...new Set(values)];
}

export const secureCatalogCurrencyCookie = process.env.NODE_ENV === 'production';

/** 서버 런타임 플래그. 회원 고객 상담 위젯의 기본값은 꺼짐이다. */
export const supportWidgetEnabled = isFlagOn(process.env.STOREFRONT_SUPPORT_WIDGET_ENABLED);

/**
 * 서버 런타임 플래그. 비회원 상담 자격(쿠키 `cf_gs`)의 발급 · 사용(#223). 기본 꺼짐이고, 상담 위젯 플래그와 **둘 다** 켜져야 유효하다.
 * 요청마다 읽는다. 켜기 전 조건은 `docs/deploy.md` "비회원 상담"을 따른다.
 */
export function supportGuestEnabled(): boolean {
  return (
    isFlagOn(process.env.STOREFRONT_SUPPORT_WIDGET_ENABLED) &&
    isFlagOn(process.env.STOREFRONT_SUPPORT_GUEST_ENABLED)
  );
}

/**
 * 서버 런타임 플래그. 로그인 화면의 이관 회원 안내(#1880) — 이전 쇼핑몰 회원을 옮긴 뒤에만 켠다. 기본 꺼짐.
 * 모든 방문자에게 같은 문구라 가입 여부를 드러내지 않는다. 요청마다 읽는다.
 */
export function migratedMemberNoticeEnabled(): boolean {
  return isFlagOn(process.env.MIGRATED_MEMBER_NOTICE_ENABLED);
}

/** 지원 WebSocket 앞단이 준비된 환경에서만 켠다. */
export const supportRealtimeEnabled = isFlagOn(process.env.STOREFRONT_SUPPORT_REALTIME_ENABLED);
