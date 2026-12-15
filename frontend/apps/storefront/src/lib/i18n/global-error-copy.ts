import type { Locale } from '@cf/ui';

export type GlobalErrorCopy = {
  title: string;
  body: string;
  retry: string;
  home: string;
};

// 오류 화면 문구의 정본. 루트 오류 경계(app/global-error.tsx)가 전체 사전(ko · en)을 import 하면 클라이언트 번들이 커져서
// 이 작은 모듈에 두고, 사전의 routeError([locale]/error.tsx 용)가 이 값을 그대로 참조한다.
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
