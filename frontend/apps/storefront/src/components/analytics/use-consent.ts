'use client';

import { useSelectedLayoutSegment } from 'next/navigation';
import { useSyncExternalStore } from 'react';
import {
  consentSnapshot,
  serverConsentSnapshot,
  subscribeConsent,
  type ConsentState,
} from '@/lib/analytics/consent';

/** 동의 배너 영역 id — 푸터 설정 버튼의 `aria-controls` */
export const ANALYTICS_BANNER_ID = 'analytics-consent';
/** 푸터 "방문 분석 설정" 버튼 id — 배너가 닫힌 뒤 포커스를 옮길 곳(푸터에 하나만 있다) */
export const ANALYTICS_SETTINGS_ID = 'analytics-settings';

/** 동의 상태. 서버 렌더 · hydration 중에는 null(쿠키를 읽기 전) */
export function useConsentState(): ConsentState | null {
  return useSyncExternalStore(subscribeConsent, consentSnapshot, serverConsentSnapshot);
}

/**
 * 어드민이 iframe 으로 감싸 보는 메인 전시 미리보기(`/preview`, #71)인가 — 방문자 화면이 아니라 배너 · 설정 버튼을 두지 않는다.
 * `[locale]` 레이아웃 아래에서 부른다(그 아래 세그먼트가 `preview`).
 */
export function useIsPreview(): boolean {
  return useSelectedLayoutSegment() === 'preview';
}
