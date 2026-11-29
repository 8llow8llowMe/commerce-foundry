'use client';

import { isBannerVisible, openConsentSettings } from '@/lib/analytics/consent';
import {
  ANALYTICS_BANNER_ID,
  ANALYTICS_SETTINGS_ID,
  useConsentState,
  useIsPreview,
} from './use-consent';

/**
 * 푸터 고객 안내 목록의 "방문 분석 설정"(#227) — 언제든 동의 배너를 다시 열어 바꿀 수 있다. 바꾸면 다음 전송부터 바로 따른다.
 * 목록 항목(`<li>`)째로 그린다 — 미리보기(`/preview`)에서는 배너와 같은 판정으로 항목을 통째로 숨긴다.
 */
export function AnalyticsSettingsButton({
  label,
  className,
}: {
  label: string;
  className?: string;
}) {
  const expanded = isBannerVisible(useConsentState());
  const preview = useIsPreview();
  if (preview) return null;
  return (
    <li>
      <button
        id={ANALYTICS_SETTINGS_ID}
        type="button"
        aria-expanded={expanded}
        aria-controls={ANALYTICS_BANNER_ID}
        onClick={openConsentSettings}
        className={className}
      >
        {label}
      </button>
    </li>
  );
}
