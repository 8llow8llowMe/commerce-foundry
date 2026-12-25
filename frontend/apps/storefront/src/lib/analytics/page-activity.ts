import { landingSourceFields, type AttributionCatalogue } from './attribution';
import { isAttributionGranted, isConsentGranted } from './consent';
import { ANALYTICS_EVENTS_URL, isProductId, newEventId } from './product-view';

/** 현재 스토어프론트 경로에 대응하는 BE VisitPage 코드. */
export type VisitPage =
  | 'HOME'
  | 'PRODUCT_LIST'
  | 'PRODUCT_DETAIL'
  | 'CART'
  | 'CHECKOUT'
  | 'ORDER'
  | 'MYPAGE'
  | 'CONTENT'
  | 'OTHER';

export function visitPageFor(pathname: string): VisitPage | null {
  const path = pathname.replace(/^\/(?:ko|en)(?=\/|$)/, '').replace(/\/$/, '');
  if (/^\/(?:preview|login\/oauth)(?:\/|$)/.test(path)) return null;
  // 새 비밀번호 화면은 주소로 일회용 토큰을 받는다(#1880) — 이벤트를 보내지 않는다. 이메일 요청 화면은 OTHER 다
  if (path === '/password-reset') return null;
  if (path === '') return 'HOME';
  if (path === '/shop') return 'PRODUCT_LIST';
  const productId = /^\/products\/([^/]+)$/.exec(path)?.[1];
  if (productId && isProductId(productId)) return 'PRODUCT_DETAIL';
  if (path === '/cart') return 'CART';
  if (path === '/checkout' || path === '/checkout/payment' || path === '/checkout/payment/fail')
    return 'CHECKOUT';
  if (path === '/checkout/payment/success' || /^\/mypage\/orders(?:\/[1-9]\d*)?$/.test(path))
    return 'ORDER';
  if (/^\/mypage(?:\/(?:addresses|profile|social))?$/.test(path)) return 'MYPAGE';
  if (path === '/terms' || path === '/privacy' || path === '/customer-care') return 'CONTENT';
  return 'OTHER';
}

type PageActivity =
  { type: 'PAGE_VIEW'; page: VisitPage } | { type: 'DWELL'; page: VisitPage; seconds: number };

const LANDING_KEY = 'cf_analytics_page_view_seen';

function markLanding(): boolean {
  if (!isConsentGranted()) return false;
  try {
    const storage = window.sessionStorage;
    if (storage.getItem(LANDING_KEY) !== null) return false;
    storage.setItem(LANDING_KEY, '1');
    return storage.getItem(LANDING_KEY) === '1';
  } catch {
    // 세션 저장소를 확인할 수 없으면 첫 유입을 추정하지 않는다.
    return false;
  }
}

function pageViewFields(catalogue: AttributionCatalogue | undefined) {
  const landing = markLanding();
  if (
    !landing ||
    !catalogue ||
    (catalogue.hosts.length === 0 && catalogue.campaigns.length === 0) ||
    !isAttributionGranted()
  )
    return { landing };
  const sources = landingSourceFields(
    catalogue,
    () => document.referrer,
    () => window.location.search,
    window.location.hostname,
  );
  return isAttributionGranted() ? { landing, ...sources } : { landing };
}

/** 페이지를 떠날 때도 전송할 수 있고 Referer에는 출처만 사용한다. */
export function sendPageActivity(activity: PageActivity, catalogue?: AttributionCatalogue): void {
  if (!isConsentGranted() || typeof fetch !== 'function') return;
  try {
    const eventId = newEventId();
    const common = { type: activity.type, page: activity.page, eventId, consent: true };
    const body = JSON.stringify(
      activity.type === 'PAGE_VIEW'
        ? { ...common, ...pageViewFields(catalogue) }
        : { ...common, seconds: activity.seconds },
    );
    if (!isConsentGranted()) return;
    void fetch(new URL(ANALYTICS_EVENTS_URL, window.location.origin).href, {
      method: 'POST',
      body,
      headers: { 'content-type': 'application/json' },
      keepalive: true,
      mode: 'same-origin',
      redirect: 'error',
      credentials: 'same-origin',
      referrerPolicy: 'origin',
    }).catch(() => undefined);
  } catch {
    // 연결이나 브라우저 API 실패는 조용히 버린다.
  }
}
