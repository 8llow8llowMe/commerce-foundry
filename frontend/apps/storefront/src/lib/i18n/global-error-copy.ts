import type { Locale } from '@cf/ui';

export type GlobalErrorCopy = {
  title: string;
  body: string;
  retry: string;
  home: string;
};

// 루트 오류 경계(app/global-error.tsx) 문구. 전체 사전(ko · en)을 import 하면 오류 경계 클라이언트 번들이 커져서
// 사전의 routeError 와 같은 값만 따로 둔다 — 어긋나지 않게 app/global-error.test.tsx 가 사전 값과 비교한다.
export const globalErrorCopy: Record<Locale, GlobalErrorCopy> = {
  ko: {
    title: '페이지를 불러오지 못했습니다.',
    body: '잠시 뒤 다시 시도하시거나 메인에서 다시 시작해 주세요.',
    retry: '다시 시도',
    home: '메인으로',
  },
  en: {
    title: 'We couldn’t load this page.',
    body: 'Please try again in a moment, or start again from the home page.',
    retry: 'Try again',
    home: 'Back to home',
  },
};
