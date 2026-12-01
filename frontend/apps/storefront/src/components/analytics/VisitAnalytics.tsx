import { configuredAttribution } from '@/lib/analytics/source-config';
import { AnalyticsConsent } from './AnalyticsConsent';
import { PageActivityTracker } from './PageActivityTracker';
import { ProductViewTracker } from './ProductViewTracker';

/*
 * 방문 분석(#227)의 서버 쪽 스위치. 서버(레이아웃 · 상세 페이지)가 런타임 플래그 `visitAnalyticsEnabled`(`lib/env.ts`, 기본 꺼짐)를
 * 읽어 `enabled` 로 넘긴다 — 꺼져 있으면 클라이언트 컴포넌트를 아예 그리지 않는다(브라우저 번들에 env 를 싣지 않고, 동의 쿠키도 건드리지 않는다).
 * 'use client' 가 아니다 — 서버 컴포넌트로 남아 판단이 서버에서 끝난다.
 */

/** 동의 배너와 페이지 활동 추적. 꺼져 있으면 그리지 않는다 */
export function VisitAnalyticsConsent({ enabled }: { enabled: boolean }) {
  if (!enabled) return null;
  const catalogue = configuredAttribution();
  return (
    <>
      <AnalyticsConsent offerAttribution={catalogue !== undefined} />
      <PageActivityTracker catalogue={catalogue} />
    </>
  );
}

/** 상품 상세 조회 전송. 꺼져 있으면 그리지 않는다(예약 · 전송 없음) */
export function VisitAnalyticsProductView({
  enabled,
  productId,
}: {
  enabled: boolean;
  productId: string;
}) {
  return enabled ? <ProductViewTracker productId={productId} /> : null;
}
