'use client';

import { Button } from '@cf/ui';
import { driver } from 'driver.js';
import { useEffect, useRef, useSyncExternalStore } from 'react';
import { tourProgress } from '@/lib/tour/progress';
import { driveSteps, prefersReducedMotion, tourMotion, tourSelector } from '@/lib/tour/steps';
import type { Tour } from '@/lib/tour/tours';

const GUIDE: Tour = {
  id: 'main-display-local',
  steps: [
    {
      target: 'main-display-guide-add',
      title: '섹션 추가와 상품 선택',
      body: '안내를 닫은 뒤 상품 픽 추가를 열어 문구와 상품을 채울 수 있습니다.',
    },
    {
      target: 'main-display-guide-order',
      title: '메인 섹션 배치',
      body: '섹션이 있으면 손잡이 또는 위·아래 버튼으로 배치하세요. 배치 반영에는 순서 저장을 누릅니다.',
      optional: true,
    },
    {
      target: 'main-display-guide-preview',
      title: 'PC·모바일 미리보기',
      body: '미리보기에서 저장 전 내용과 순서를 확인하세요.',
      optional: true,
    },
    {
      target: null,
      title: '저장과 공개 확인',
      body: '노출과 기간을 확인하고 편집을 저장하세요. 적용한 내용은 고객용 쇼핑몰 메인에서 확인합니다.',
    },
  ],
};

/** 메인 화면에서 요청할 때만 시작하며 계정의 투어 상태를 기록하지 않는다. */
export function MainDisplayGuide() {
  const instance = useRef<ReturnType<typeof driver> | null>(null);
  const onboardingLoading = useSyncExternalStore(
    tourProgress.subscribe,
    () => tourProgress.get().server.mode === 'loading',
    () => true,
  );

  useEffect(
    () => () => {
      const active = instance.current;
      instance.current = null;
      active?.destroy();
    },
    [],
  );

  function start(trigger: HTMLButtonElement) {
    if (
      !trigger.isConnected ||
      instance.current ||
      tourProgress.get().server.mode === 'loading' ||
      document.body.classList.contains('driver-active')
    ) {
      return;
    }
    const steps = driveSteps(
      GUIDE,
      (target) => document.querySelector(tourSelector(target)) !== null,
    );
    if (!steps) return;

    instance.current = driver({
      steps,
      ...tourMotion(prefersReducedMotion(window)),
      showProgress: true,
      progressText: '{{current}} / {{total}}',
      nextBtnText: '다음',
      prevBtnText: '이전',
      doneBtnText: '마치기',
      closeBtnLabel: '안내 닫기',
      overlayOpacity: 0.5,
      stagePadding: 6,
      disableActiveInteraction: true,
      popoverClass: 'cf-tour',
      onDestroyed: (_element, _step, { driver: active }) => {
        if (instance.current !== active) return;
        instance.current = null;
        if (trigger.isConnected) trigger.focus();
      },
    });
    trigger.focus();
    instance.current.drive();
  }

  return (
    <Button
      type="button"
      variant="secondary"
      disabled={onboardingLoading}
      onClick={({ currentTarget }) => {
        window.setTimeout(() => start(currentTarget), 0);
      }}
    >
      메인 전시 안내
    </Button>
  );
}
