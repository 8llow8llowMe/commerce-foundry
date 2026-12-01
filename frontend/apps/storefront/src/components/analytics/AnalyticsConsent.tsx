'use client';

import { Button, cx } from '@cf/ui';
import { useEffect, useRef, type Ref } from 'react';
import { Link } from '@/components/i18n/Link';
import { useDictionary } from '@/components/i18n/LocaleProvider';
import {
  chooseConsent,
  consentSnapshot,
  isBannerVisible,
  type AnalyticsConsent as Choice,
} from '@/lib/analytics/consent';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { fill } from '@/lib/i18n/format';
import {
  ANALYTICS_BANNER_ID,
  ANALYTICS_SETTINGS_ID,
  useConsentState,
  useIsPreview,
} from './use-consent';

// 키보드 포커스가 보이게 — 브랜드 토큰 색만 쓴다
const FOCUS = 'focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-fg';

/**
 * 방문 분석 동의 배너(#227). 고르지 않은 첫 방문, 또는 푸터 "방문 분석 설정" 으로 다시 열었을 때만 보인다.
 * 화면을 막지 않는다 — 모바일은 본문 끝(푸터 바로 위)에 흐름대로 놓여 하단 고정 구매 바 · 필터 바를 가리지 않고,
 * PC(`lg`)는 하단 고정 바가 없어 왼쪽 아래에 작게 떠 있다. 들어오는 움직임은 없다. 미리보기(`/preview`)에는 띄우지 않는다.
 *
 * 포커스: 다시 열면 배너로 옮긴다. 고르면 배너가 사라지고, 포커스가 배너 안에 있었으면 푸터 고객 안내 목록의 "방문 분석 설정" 으로 옮긴다
 * (화면은 움직이지 않는다). 그 버튼은 푸터 맨 위 묶음이라 모바일에서는 사라진 배너 자리로 올라와 보이고, 하단 고정 바에 가리지 않는다.
 * "허용" 을 저장하지 못하면 배너를 닫지 않고 안내한다(포커스도 그대로).
 */
export function AnalyticsConsent({
  offerAttribution = false,
}: { offerAttribution?: boolean } = {}) {
  const state = useConsentState();
  const preview = useIsPreview();
  const labels = useDictionary().analytics;
  const regionRef = useRef<HTMLDivElement>(null);
  const reopened = state?.open ?? false;

  // 설정을 다시 열면 배너로 포커스를 옮겨 이어서 고를 수 있게 한다(모바일은 배너가 보이도록 스크롤된다)
  useEffect(() => {
    if (reopened) regionRef.current?.focus();
  }, [reopened]);

  if (preview || !state || !isBannerVisible(state)) return null;

  const choose = (choice: Choice, attribution: boolean) => {
    const hadFocus = regionRef.current?.contains(document.activeElement) ?? false;
    chooseConsent(choice, undefined, offerAttribution && attribution);
    if (hadFocus && !isBannerVisible(consentSnapshot())) {
      document.getElementById(ANALYTICS_SETTINGS_ID)?.focus({ preventScroll: true });
    }
  };

  return (
    <ConsentBanner
      ref={regionRef}
      labels={labels}
      current={state.open ? state.consent : null}
      saveFailed={state.saveFailed}
      offerAttribution={offerAttribution}
      onChoose={choose}
    />
  );
}

export type ConsentBannerProps = {
  labels: Dictionary['analytics'];
  /** 다시 열었을 때 지금 고른 값. 첫 방문이면 null */
  current: Choice | null;
  /** "허용" 을 저장하지 못했다(쿠키가 막힌 환경) — 보내지 않는다고 알린다 */
  saveFailed?: boolean;
  offerAttribution?: boolean;
  onChoose: (choice: Choice, attribution: boolean) => void;
  ref?: Ref<HTMLDivElement>;
};

/** 한 문장 설명 · 방침 링크 · 같은 무게의 두 버튼. 상태 없는 화면 조각이라 단독으로 그려 시험한다 */
export function ConsentBanner({
  labels,
  current,
  saveFailed = false,
  offerAttribution = false,
  onChoose,
  ref,
}: ConsentBannerProps) {
  const attributionRef = useRef<HTMLInputElement>(null);
  const choiceLabel = (choice: Choice) => (choice === 'granted' ? labels.allow : labels.deny);
  return (
    <div
      ref={ref}
      id={ANALYTICS_BANNER_ID}
      role="region"
      aria-label={labels.region}
      tabIndex={-1}
      className={cx(
        'mx-4 mb-10 bg-muted p-4 text-sm leading-6',
        'lg:fixed lg:bottom-6 lg:left-6 lg:z-40 lg:m-0 lg:max-w-md lg:border lg:border-border lg:bg-bg lg:p-5',
        FOCUS,
      )}
    >
      <p>
        {labels.description}{' '}
        <Link href="/privacy" className={cx('underline underline-offset-4', FOCUS)}>
          {labels.privacy}
        </Link>
      </p>
      {current && (
        <p className="mt-2 text-xs text-muted-fg">
          {fill(labels.current, { choice: choiceLabel(current) })}
        </p>
      )}
      {offerAttribution && (
        <label className="mt-3 flex items-start gap-2">
          <input ref={attributionRef} type="checkbox" className={FOCUS} />
          <span>{labels.attribution}</span>
        </label>
      )}
      {saveFailed && (
        <p role="alert" className="mt-2 text-xs text-danger">
          {labels.saveFailed}
        </p>
      )}
      {/* 허용과 허용 안 함은 같은 모양 · 같은 크기다 — 어느 쪽도 앞세우지 않는다 */}
      <div className="mt-4 grid grid-cols-2 gap-2">
        {(['granted', 'denied'] as const).map((choice) => (
          <Button
            key={choice}
            onClick={() => onChoose(choice, attributionRef.current?.checked ?? false)}
            aria-pressed={current === null ? undefined : current === choice}
            className={cx('w-full', FOCUS)}
          >
            {choiceLabel(choice)}
          </Button>
        ))}
      </div>
    </div>
  );
}
