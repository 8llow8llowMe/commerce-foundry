import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { VisitAnalyticsConsent, VisitAnalyticsProductView } from './VisitAnalytics';

// 켜졌을 때 무엇을 그리는지만 본다 — 실제 배너 · 추적기는 서버 렌더에서 빈 문자열이라 표식으로 바꾼다
vi.mock('./AnalyticsConsent', () => ({ AnalyticsConsent: () => <i data-testid="banner" /> }));
vi.mock('./PageActivityTracker', () => ({
  PageActivityTracker: () => <i data-testid="page-activity-tracker" />,
}));
vi.mock('./ProductViewTracker', () => ({
  ProductViewTracker: ({ productId }: { productId: string }) => (
    <i data-testid="tracker" data-product={productId} />
  ),
}));

describe('VisitAnalytics 서버 스위치', () => {
  it('플래그가 꺼져 있으면 배너 · 추적기를 아예 그리지 않는다', () => {
    expect(renderToStaticMarkup(<VisitAnalyticsConsent enabled={false} />)).toBe('');
    expect(renderToStaticMarkup(<VisitAnalyticsProductView enabled={false} productId="42" />)).toBe(
      '',
    );
  });

  it('켜져 있으면 배너 · 추적기를 그린다', () => {
    expect(renderToStaticMarkup(<VisitAnalyticsConsent enabled />)).toBe(
      '<i data-testid="banner"></i><i data-testid="page-activity-tracker"></i>',
    );
    expect(renderToStaticMarkup(<VisitAnalyticsProductView enabled productId="42" />)).toBe(
      '<i data-testid="tracker" data-product="42"></i>',
    );
  });
});
