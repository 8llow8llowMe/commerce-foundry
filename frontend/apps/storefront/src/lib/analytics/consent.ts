/**
 * 방문 분석 동의(#227). 방문자가 고른 값(`granted-v2` · `granted-v3` · `denied`) 하나만 1st-party 쿠키에 둔다 — 방문자 식별자 · 시각 · 회원 정보는 두지 않는다.
 * 현재 범위에 동의하기 전에는 아무것도 보내지 않는다(명시적 동의 뒤에만 수집, `backend/docs/visit-analytics.md`).
 *
 * 쿠키를 고른 이유: 보관 기간을 브라우저가 Max-Age 로 지켜 주고(만료 시각을 따로 적지 않아도 된다), 서버로 가도 BFF 가 게이트웨이에 Cookie 를 넘기지 않는다.
 * httpOnly 가 아니다 — 토큰이 아니라 화면이 읽고 쓰는 선택 값이다. 쿠키 접근이 막힌 환경(설정 · 샌드박스)에서는 읽기 · 쓰기가 실패할 수 있어
 * 모두 try/catch 로 감싸고, 읽지 못하면 "고르지 않음"으로 본다(보내지 않는 쪽). 그런 환경에서 "허용" 을 골라도 저장되지 않아 보내지 않으며,
 * 화면도 허용된 것처럼 보이지 않게 배너에 안내를 남긴다(`chooseConsent`).
 */
export type AnalyticsConsent = 'granted' | 'denied';

export const CONSENT_COOKIE = 'cf_analytics_consent';
// 상품 조회만 허용한 이전 선택은 페이지 조회와 체류까지 허용하지 않는다.
const GRANTED_COOKIE_VALUE = 'granted-v2';
const ATTRIBUTION_COOKIE_VALUE = 'granted-v3';
type StoredConsent = typeof GRANTED_COOKIE_VALUE | typeof ATTRIBUTION_COOKIE_VALUE | 'denied';
/**
 * 보관 기간 1년. 한 번 고른 값을 매번 묻지 않되, 오래된 선택을 무기한 붙들지 않도록 해마다 다시 묻는다.
 * 법령이 정한 기한이 아니라 운영 기본값이다 — 개인정보처리방침의 방문 분석 항목과 함께 사업자가 정하면 바꾼다.
 */
export const CONSENT_MAX_AGE_SEC = 60 * 60 * 24 * 365;

type CookieJar = { cookie: string };

function parseStoredConsent(cookieHeader: string | null | undefined): StoredConsent | null {
  if (!cookieHeader) return null;
  for (const part of cookieHeader.split(';')) {
    const index = part.indexOf('=');
    if (index < 0 || part.slice(0, index).trim() !== CONSENT_COOKIE) continue;
    const value = part.slice(index + 1).trim();
    return value === GRANTED_COOKIE_VALUE ||
      value === ATTRIBUTION_COOKIE_VALUE ||
      value === 'denied'
      ? value
      : null;
  }
  return null;
}

export function parseConsent(cookieHeader: string | null | undefined): AnalyticsConsent | null {
  const stored = parseStoredConsent(cookieHeader);
  return stored === null || stored === 'denied' ? stored : 'granted';
}

function storedChoice(choice: AnalyticsConsent, attribution: boolean): StoredConsent {
  if (choice === 'denied') return choice;
  return attribution ? ATTRIBUTION_COOKIE_VALUE : GRANTED_COOKIE_VALUE;
}

/** `document.cookie` 에 쓸 문자열. https 에서는 Secure 를 붙인다(http 개발 서버에서는 Secure 쿠키를 쓸 수 없다) */
export function consentCookie(
  choice: AnalyticsConsent,
  secure: boolean,
  attribution = false,
): string {
  const parts = [
    `${CONSENT_COOKIE}=${storedChoice(choice, attribution)}`,
    `Max-Age=${CONSENT_MAX_AGE_SEC}`,
    'Path=/',
    'SameSite=Lax',
  ];
  if (secure) parts.push('Secure');
  return parts.join('; ');
}

const browserJar = (): CookieJar | undefined =>
  typeof document === 'undefined' ? undefined : document;
const isHttps = () => typeof location !== 'undefined' && location.protocol === 'https:';

export function readConsent(jar: CookieJar | undefined = browserJar()): AnalyticsConsent | null {
  try {
    return parseConsent(jar?.cookie);
  } catch {
    return null;
  }
}

function readStoredConsent(jar: CookieJar | undefined): StoredConsent | null {
  try {
    return parseStoredConsent(jar?.cookie);
  } catch {
    return null;
  }
}

/** 써서 다시 읽혔으면 true. 쿠키가 막혀 못 썼을 때의 화면 처리는 `chooseConsent` 가 정한다 */
export function writeConsent(
  choice: AnalyticsConsent,
  jar: CookieJar | undefined = browserJar(),
  secure: boolean = isHttps(),
  attribution = false,
): boolean {
  if (!jar) return false;
  try {
    jar.cookie = consentCookie(choice, secure, attribution);
    return readStoredConsent(jar) === storedChoice(choice, attribution);
  } catch {
    return false;
  }
}

/**
 * 화면이 구독하는 동의 상태. `consent` 는 고른 값(없으면 null), `open` 은 푸터 "방문 분석 설정" 으로 배너를 다시 연 상태,
 * `saveFailed` 는 선택한 허용 범위를 쿠키에 쓰지 못한 상태다(배너를 닫지 않고 안내한다).
 * 서버 렌더에는 쿠키를 읽지 않으므로 상태가 없다(null) — 배너는 hydration 뒤에 나타난다.
 */
export type ConsentState = {
  consent: AnalyticsConsent | null;
  open: boolean;
  saveFailed: boolean;
};

let state: ConsentState | null = null;
// 저장하지 못한 철회는 이 화면에서 명시적으로 다시 허용을 저장할 때까지 유지한다.
let withdrawnLocally = false;
let attributionWithdrawnLocally = false;
const listeners = new Set<() => void>();
let consentChannel: BroadcastChannel | null = null;

/**
 * 탭 간 저장된 선택을 동기화한다. 알림을 받지 못하면 포커스나 가시성 복귀 때 쿠키를 다시 읽는다.
 */
export function subscribeConsent(listener: () => void): () => void {
  if (listeners.size === 0) watchOtherTabs(true);
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
    if (listeners.size === 0) watchOtherTabs(false);
  };
}

// 이벤트 객체를 jar 로 넘기지 않도록 감싼다
const onReturn = () => refreshConsent();

function watchOtherTabs(on: boolean) {
  if (typeof window === 'undefined') return;
  const method = on ? 'addEventListener' : 'removeEventListener';
  window[method]('focus', onReturn);
  document[method]('visibilitychange', onReturn);
  if (on) {
    try {
      if (typeof window.BroadcastChannel !== 'function') return;
      consentChannel = new window.BroadcastChannel(CONSENT_COOKIE);
      consentChannel.addEventListener('message', onConsentMessage);
    } catch {
      // 브라우저가 채널을 막으면 쿠키를 다시 읽는 방식으로 동작한다.
      closeConsentChannel();
    }
  } else {
    closeConsentChannel();
  }
}

function closeConsentChannel() {
  const channel = consentChannel;
  consentChannel = null;
  try {
    channel?.removeEventListener('message', onConsentMessage);
    channel?.close();
  } catch {
    // 채널 정리 실패는 현재 선택에 영향을 주지 않는다.
  }
}

function onConsentMessage({ data }: MessageEvent<unknown>) {
  if (withdrawnLocally || (data !== 'denied' && data !== 'granted')) return;
  const current = consentSnapshot();
  // 철회 알림이 늦어 쿠키가 이미 허용으로 돌아왔어도 이전 측정은 먼저 끝낸다.
  if (data === 'denied' && current.consent !== 'denied') {
    update({ consent: 'denied', open: current.open, saveFailed: false });
  }
  syncConsentCookie(browserJar());
}

/** 다른 탭에서 바꾼 쿠키를 반영한다. 저장하지 못한 이 화면의 철회가 우선이다. */
export function refreshConsent(jar: CookieJar | undefined = browserJar()): void {
  if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return;
  syncConsentCookie(jar);
}

function syncConsentCookie(jar: CookieJar | undefined) {
  if (withdrawnLocally) return;
  const stored = readConsent(jar);
  const current = consentSnapshot();
  if (stored === current.consent || (stored === null && current.consent !== 'granted')) return;
  update({ consent: stored, open: current.open, saveFailed: false });
}

/** `useSyncExternalStore` 의 getSnapshot — 바뀌기 전까지 같은 객체를 돌려준다 */
export function consentSnapshot(): ConsentState {
  state ??= { consent: readConsent(), open: false, saveFailed: false };
  return state;
}

export function serverConsentSnapshot(): ConsentState | null {
  return null;
}

function update(next: ConsentState) {
  state = next;
  for (const listener of listeners) listener();
}

/**
 * 고르면 쿠키에 쓰고 배너를 닫는다. 철회(`denied`)는 다음 전송부터 바로 막는다(`isConsentGranted` 가 매번 다시 읽는다).
 * 쓰지 못했을 때(쿠키가 막힌 환경):
 * - `granted` — 저장된 기존 범위만 적용한다. 새 범위는 저장을 확인할 때까지 배너를 열어 둔 채 안내한다(`saveFailed`).
 * - `denied` — 이 화면에서 철회를 따르고 배너를 닫는다. 저장 실패로 남은 이전 허용 쿠키보다 메모리의 철회가 우선이다.
 * 저장됐으면 true.
 */
export function chooseConsent(
  choice: AnalyticsConsent,
  jar?: CookieJar,
  allowAttribution = false,
): boolean {
  const storage = jar ?? browserJar();
  const attribution = choice === 'granted' && allowAttribution;
  // 이전 허용이 남아 있으면 허용을 다시 읽는 것만으로는 쓰기가 성공했는지 확인할 수 없다.
  const staleGrant =
    choice === 'granted' &&
    ((withdrawnLocally && readConsent(storage) === 'granted') ||
      (attribution &&
        attributionWithdrawnLocally &&
        readStoredConsent(storage) === ATTRIBUTION_COOKIE_VALUE));
  const saved =
    (!staleGrant || writeConsent('denied', storage)) &&
    writeConsent(choice, storage, isHttps(), attribution);
  if (saved) attributionWithdrawnLocally = false;
  else if (!attribution) attributionWithdrawnLocally = true;
  if (choice === 'denied' && !saved) withdrawnLocally = true;
  if (choice === 'granted' && saved) withdrawnLocally = false;
  if (!saved && choice === 'granted') {
    // 배너는 이미 보이는 중이다(고르기 전이거나 다시 연 상태) — open 을 바꾸지 않아 포커스를 옮기지 않는다
    update({ ...consentSnapshot(), saveFailed: true });
  } else {
    update({ consent: choice, open: false, saveFailed: false });
  }
  if (saved && storage === browserJar()) {
    try {
      consentChannel?.postMessage(choice);
    } catch {
      // 쿠키가 정본이다. 알림 실패는 현재 선택에 영향을 주지 않는다.
    }
  }
  return saved;
}

/** 푸터 "방문 분석 설정" — 고른 뒤에도 언제든 다시 고를 수 있게 배너를 연다 */
export function openConsentSettings(): void {
  update({ ...consentSnapshot(), open: true });
}

/** 배너가 보이는가 — 고르기 전이거나, 다시 열었거나 */
export function isBannerVisible(current: ConsentState | null): boolean {
  return current !== null && (current.consent === null || current.open);
}

/**
 * 지금 보내도 되는가. 보내기 직전에 쿠키를 다시 읽는다 — 다른 탭에서 철회해도 다음 전송부터 멈춘다.
 * 쿠키가 `granted` 이고 이 화면에서 철회하지 않았을 때만 참이다. 쿠키를 쓸 수 없는 환경은 보내지 않는다(닫힌 쪽).
 */
export function isConsentGranted(jar: CookieJar | undefined = browserJar()): boolean {
  return !withdrawnLocally && state?.consent !== 'denied' && readConsent(jar) === 'granted';
}

/** 유입 범위는 별도로 허용하고 저장한 경우에만 쓴다. */
export function isAttributionGranted(jar: CookieJar | undefined = browserJar()): boolean {
  return (
    !withdrawnLocally &&
    !attributionWithdrawnLocally &&
    state?.consent !== 'denied' &&
    readStoredConsent(jar) === ATTRIBUTION_COOKIE_VALUE
  );
}

/** 시험 전용 — 모듈 상태를 비운다 */
export function resetConsentStateForTest(): void {
  state = null;
  withdrawnLocally = false;
  attributionWithdrawnLocally = false;
  listeners.clear();
  watchOtherTabs(false);
}
