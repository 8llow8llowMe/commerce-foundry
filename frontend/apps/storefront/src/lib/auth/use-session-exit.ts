import { apiFetch } from '@cf/api-client';
import { useRouter } from 'next/navigation';
import { useCallback, useRef } from 'react';
import { useLocalizedHref } from '@/components/i18n/LocaleProvider';
import { withTimeout } from '@/lib/with-timeout';
import { announceSessionChange } from './session-change';

/** 로그아웃 응답을 기다리는 한도 — 넘으면 실패로 본다 */
export const LOGOUT_TIMEOUT_MS = 10_000;

function requestLogout(): Promise<null> {
  return withTimeout(LOGOUT_TIMEOUT_MS, (signal) =>
    apiFetch<null>('/api/v1/auth/logout', { method: 'POST', signal }),
  );
}

/**
 * 이 기기의 로그인을 끝내고 다른 화면으로 옮긴다(간편 로그인 연결 해제 #1896 · 회원 탈퇴 #1935).
 * 순서는 `changing` 알림 → (로그아웃) → replace → `changed` 알림 → refresh 다.
 * 다른 화면에는 주소를 바꾼 뒤에 알린다. 먼저 알리면 상담 위젯이 옛 주소에서 다시 그리기를 시작한다.
 */
export function useSessionExit() {
  const router = useRouter();
  const localize = useLocalizedHref();
  const loggingOut = useRef(false);

  const move = useCallback(
    (path: string) => {
      router.replace(localize(path));
      announceSessionChange();
      router.refresh();
    },
    [router, localize],
  );

  /** 로그인이 이미 끝났거나 끝났을 수 있을 때. 로그아웃을 부르지 않고 옮긴다 */
  const leaveSignedOut = useCallback(
    (path: string) => {
      announceSessionChange('changing');
      move(path);
    },
    [move],
  );

  /** 로그아웃하고 옮긴다. 로그아웃하지 못하면 `onFailed` 를 부르고, 없으면 그래도 보낸다 */
  const logoutAndLeave = useCallback(
    async (path: string, onFailed?: () => void) => {
      if (loggingOut.current) return;
      loggingOut.current = true;
      announceSessionChange('changing');
      const loggedOut = await requestLogout().then(
        () => true,
        () => false,
      );
      loggingOut.current = false;
      if (!loggedOut && onFailed) {
        onFailed();
        announceSessionChange();
        return;
      }
      move(path);
    },
    [move],
  );

  return { leaveSignedOut, logoutAndLeave };
}
