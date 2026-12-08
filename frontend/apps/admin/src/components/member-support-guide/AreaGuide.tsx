'use client';

import { Button } from '@cf/ui';
import { driver, type Driver } from 'driver.js';
import { useEffect, useRef, useState, type MouseEvent, type ReactNode } from 'react';
import { tourProgress } from '@/lib/tour/progress';
import { driveSteps, prefersReducedMotion, tourMotion, tourSelector } from '@/lib/tour/steps';
import type { Tour } from '@/lib/tour/tours';

export function AreaGuide({ tour, children }: { tour: Tour; children?: ReactNode }) {
  const active = useRef<Driver | null>(null);
  const [started, setStarted] = useState(false);
  const [notice, setNotice] = useState('');

  useEffect(
    () => () => {
      const instance = active.current;
      active.current = null;
      instance?.destroy();
    },
    [],
  );

  function start(event: MouseEvent<HTMLButtonElement>) {
    const trigger = event.currentTarget;
    // 같은 시점에 예약된 콘솔 투어가 먼저 시작할 수 있게 한 번 양보한다.
    window.setTimeout(() => startFrom(trigger), 0);
  }

  function startFrom(trigger: HTMLButtonElement) {
    if (!trigger.isConnected || active.current) return;
    // driver.js는 오버레이를 공유한다. 콘솔 진행률이 도착하기 전에는 실행하지 않는다.
    if (tourProgress.get().server.mode === 'loading') {
      setNotice('콘솔 안내를 확인 중입니다. 잠시 후 다시 시작해 주세요.');
      return;
    }
    if (document.body.classList.contains('driver-active')) {
      setNotice('열려 있는 안내를 닫은 뒤 다시 시작해 주세요.');
      return;
    }
    const steps = driveSteps(
      tour,
      (target) => document.querySelector(tourSelector(target)) !== null,
    );
    if (!steps?.length) {
      setNotice('안내할 화면을 찾지 못했습니다. 화면을 다시 확인해 주세요.');
      return;
    }
    setNotice('');
    const instance = driver({
      steps,
      ...tourMotion(prefersReducedMotion(window)),
      allowKeyboardControl: true,
      disableActiveInteraction: true,
      showProgress: steps.length > 1,
      progressText: '{{current}} / {{total}}',
      nextBtnText: '다음',
      prevBtnText: '이전',
      doneBtnText: '마치기',
      closeBtnLabel: '안내 닫기',
      stagePadding: 6,
      popoverClass: 'cf-tour',
      onDestroyed: (_element, _step, { driver: current }) => {
        if (active.current !== current) return;
        active.current = null;
        if (trigger.isConnected) trigger.focus();
      },
    });
    active.current = instance;
    instance.drive();
    setStarted(true);
  }

  return (
    <details className="rounded-md border border-border px-4 py-3 text-sm">
      <summary className="w-fit cursor-pointer font-medium">화면 도움말</summary>
      <ol className="mt-3 space-y-2">
        {tour.steps.map(({ title, body }) => (
          <li key={title}>
            <p className="font-medium">{title}</p>
            <p className="text-muted-fg">{body}</p>
          </li>
        ))}
      </ol>
      {children}
      <Button variant="secondary" className="mt-3" onClick={start}>
        {started ? '처음부터 다시 보기' : '투어 시작'}
      </Button>
      {notice && (
        <p role="status" className="mt-2 text-muted-fg">
          {notice}
        </p>
      )}
    </details>
  );
}
