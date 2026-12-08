'use client';

import { Button } from '@cf/ui';
import { driver, type Driver } from 'driver.js';
import { useEffect, useRef, useState, useSyncExternalStore, type MouseEvent } from 'react';
import { tourProgress } from '@/lib/tour/progress';
import { driveSteps, prefersReducedMotion, tourMotion, tourSelector } from '@/lib/tour/steps';
import type { TourStep } from '@/lib/tour/tours';

/** 화면의 조회 위치를 설명하는 수동 안내. 운영자별 진행률과는 독립적으로 열린다. */
export function ReadingGuideTour({ steps }: { steps: TourStep[] }) {
  const instance = useRef<Driver | null>(null);
  const [unavailable, setUnavailable] = useState(false);
  const onboardingLoading = useSyncExternalStore(
    tourProgress.subscribe,
    () => tourProgress.get().server.mode === 'loading',
    () => true,
  );

  useEffect(() => () => instance.current?.destroy(), []);

  function start({ currentTarget: trigger }: MouseEvent<HTMLButtonElement>) {
    // driver.js uses one document-wide active instance, including the console tour.
    if (onboardingLoading || document.body.classList.contains('driver-active')) return;

    const resolved = driveSteps({ id: 'local-reading-guide', steps }, (target) =>
      Boolean(document.querySelector(tourSelector(target))),
    );
    setUnavailable(resolved === null);
    if (!resolved) return;

    instance.current = driver({
      steps: resolved,
      ...tourMotion(prefersReducedMotion(window)),
      showProgress: resolved.length > 1,
      progressText: '{{current}} / {{total}}',
      nextBtnText: '다음',
      prevBtnText: '이전',
      doneBtnText: '마치기',
      closeBtnLabel: '안내 닫기',
      disableActiveInteraction: true,
      popoverClass: 'cf-tour',
      onDestroyed() {
        instance.current = null;
        if (trigger.isConnected) trigger.focus();
      },
    });
    trigger.focus();
    instance.current.drive();
  }

  return (
    <div className="mt-3 space-y-2">
      <Button type="button" variant="secondary" onClick={start} disabled={onboardingLoading}>
        단계별 안내 시작
      </Button>
      {onboardingLoading && (
        <p role="status" className="text-muted-fg">
          콘솔 안내를 확인하는 중입니다.
        </p>
      )}
      {unavailable && (
        <p role="status" className="text-muted-fg">
          조회 결과가 표시되면 단계별 안내를 시작할 수 있습니다.
        </p>
      )}
    </div>
  );
}
