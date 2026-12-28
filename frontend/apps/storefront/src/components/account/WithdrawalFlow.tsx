'use client';

import { ApiError, apiFetch, WITHDRAWAL_MEMBER_HEADER } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useEffect, useEffectEvent, useRef, useState } from 'react';
import { ResetPanel } from '@/components/auth/PasswordResetPanels';
import { useDictionary, useLocale } from '@/components/i18n/LocaleProvider';
import { watchSessionChanges } from '@/lib/auth/session-change';
import { SOCIAL_ACCOUNTS_PATH, type SocialAccountList } from '@/lib/auth/social-link';
import { useSessionExit } from '@/lib/auth/use-session-exit';
import {
  isWithdrawn,
  markWithdrawalResult,
  MEMBER_API,
  PROFILE_PAGE,
  readWithdrawalAccounts,
  readWithdrawalMember,
  recentWithdrawalResult,
  WITHDRAWAL_API,
  WITHDRAWAL_COMPLETE_PAGE,
  WITHDRAWAL_LOGIN_PATH,
  WITHDRAWAL_TIMEOUT_MS,
  withdrawalFailure,
  type WithdrawalFailure,
  type WithdrawalMember,
  type WithdrawalResult,
} from '@/lib/auth/withdrawal';
import { fill } from '@/lib/i18n/format';
import { useRetryCooldown } from '@/lib/use-retry-cooldown';
import { withTimeout } from '@/lib/with-timeout';
import { SignedOutNotice } from './SignedOutNotice';
import { WithdrawalForm, type WithdrawalFormError } from './WithdrawalForm';
import { WithdrawalUnknown } from './WithdrawalUnknown';

/** 탈퇴할 계정과 그 종류 */
type Target = { member: WithdrawalMember; accounts: SocialAccountList };
type Step =
  | { status: 'loading' | 'failed' | 'signedOut' }
  | ({ status: 'form' } & Target)
  | { status: 'relogin'; accounts: SocialAccountList }
  /** 탈퇴했는지 모른다 */
  | { status: 'unknown' };

async function readTarget(): Promise<Step> {
  try {
    // 회원을 먼저 읽는다. 두 요청 사이에 계정이 바뀌면 옛 회원 아이디가 남아 BFF 가 막는다
    const member = readWithdrawalMember(await apiFetch<unknown>(MEMBER_API, { cache: 'no-store' }));
    if (!member) return { status: 'failed' };
    const accounts = readWithdrawalAccounts(
      await apiFetch<unknown>(SOCIAL_ACCOUNTS_PATH, { cache: 'no-store' }),
    );
    return accounts ? { status: 'form', member, accounts } : { status: 'failed' };
  } catch (cause) {
    const signedOut = cause instanceof ApiError && cause.kind === 'unauthorized';
    return { status: signedOut ? 'signedOut' : 'failed' };
  }
}

/**
 * 회원 탈퇴 단계(#1935). 탈퇴할 계정과 계정 종류를 먼저 읽고(추측하지 않는다) 본인 확인 폼을 보인다.
 * 성공하면 완료 화면으로 옮기고, 결과를 모르면 다시 보내지 않고 다시 로그인해 확인하게 한다.
 * 열려 있는 동안 로그인한 계정이 바뀌었을 수 있으면 단계를 닫는다 — 화면이 보인 계정이 아닌 계정이 탈퇴되면 안 된다.
 * 알림이 오지 않은 변경은 BFF 가 요청 헤더의 회원 아이디로 막는다(`BFF_008`).
 */
export function WithdrawalFlow({
  onCancel,
  onBlocked,
  onStopped,
}: {
  onCancel: () => void;
  /** 막는 사유가 생겼다 */
  onBlocked: () => void;
  /** 기능이 꺼졌거나 로그인한 계정이 바뀌었을 수 있다 */
  onStopped: (reason: 'disabled' | 'sessionChanged') => void;
}) {
  const dict = useDictionary();
  const locale = useLocale();
  const { account } = dict;
  const t = account.withdrawal.run;
  const { leaveSignedOut, logoutAndLeave } = useSessionExit();
  const cooldown = useRetryCooldown();
  const [step, setStep] = useState<Step>({ status: 'loading' });
  /** 계정을 읽은 횟수. 늘리면 처음부터 다시 읽는다 */
  const [attempt, setAttempt] = useState(0);
  const [restarted, setRestarted] = useState(false);
  const [leaving, setLeaving] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);
  const mounted = useRef(false);
  /** 탈퇴를 보내는 중이거나 이 화면을 떠나는 중 — 스스로 낸 세션 변경 알림에 멈추지 않는다 */
  const busy = useRef(false);
  /** 보내는 동안 온 세션 변경. 결과를 처리한 뒤에도 폼이 남으면 그때 닫는다 */
  const changedWhileBusy = useRef(false);

  // 누른 버튼이 사라졌으므로 제목으로. 안내보다 먼저 휴대폰 자판이 올라오지 않게 입력 칸으로 보내지 않는다
  useEffect(() => {
    heading.current?.focus();
    void readTarget().then(setStep);
  }, [attempt]);

  const onSessionChange = useEffectEvent(() => {
    if (busy.current) changedWhileBusy.current = true;
    else onStopped('sessionChanged');
  });
  useEffect(() => {
    mounted.current = true;
    const stopWatching = watchSessionChanges(() => onSessionChange());
    // bfcache 에 있던 동안의 변경은 알림을 받지 못했다
    const onShow = (event: PageTransitionEvent) => {
      if (event.persisted) onSessionChange();
    };
    window.addEventListener('pageshow', onShow);
    return () => {
      mounted.current = false;
      stopWatching();
      window.removeEventListener('pageshow', onShow);
    };
  }, []);

  const finish = (result: WithdrawalResult) => {
    markWithdrawalResult(result);
    leaveSignedOut(WITHDRAWAL_COMPLETE_PAGE);
  };

  const reload = () => {
    setStep({ status: 'loading' });
    setAttempt(attempt + 1);
  };

  /** 탈퇴를 한 번 보낸다. 폼에 남을 오류만 돌려주고, 나머지는 여기서 다음 화면으로 옮긴다 */
  const withdraw = async (
    { member, accounts }: Target,
    password: string,
  ): Promise<WithdrawalFormError | null> => {
    const { passwordEnabled } = accounts;
    busy.current = true;
    let failure: WithdrawalFailure = { kind: 'unknown' };
    try {
      const result = await withTimeout(WITHDRAWAL_TIMEOUT_MS, (signal) =>
        apiFetch<unknown>(WITHDRAWAL_API, {
          method: 'POST',
          json: passwordEnabled ? { currentPassword: password } : {},
          signal,
          headers: { 'Accept-Language': locale, [WITHDRAWAL_MEMBER_HEADER]: member.memberId },
        }),
      );
      if (isWithdrawn(result)) {
        finish('withdrawn');
        return null;
      }
    } catch (cause) {
      cooldown.startFrom(cause);
      failure = withdrawalFailure(cause, passwordEnabled, dict);
    }

    if (!mounted.current) {
      // 보내는 동안 떠났다. 탈퇴됐을 수 있으면 완료 화면에서 알린다 — 그 사이 다시 보내 확인된 탈퇴를 덮지는 않는다
      if (failure.kind === 'unknown' && recentWithdrawalResult() !== 'withdrawn') finish('unknown');
      return null;
    }
    if (failure.kind === 'unknown') {
      setStep({ status: 'unknown' });
      return null;
    }
    // 여기부터는 탈퇴하지 않은 것이 확실하다
    busy.current = false;
    if (changedWhileBusy.current) failure = { kind: 'sessionChanged' };
    switch (failure.kind) {
      case 'error':
        return failure;
      case 'blocked':
        onBlocked();
        break;
      case 'disabled':
      case 'sessionChanged':
        onStopped(failure.kind);
        break;
      case 'relogin':
        setStep({ status: 'relogin', accounts });
        break;
      case 'accountChanged':
        setRestarted(true);
        reload();
    }
    return null;
  };

  if (step.status === 'unknown') return <WithdrawalUnknown />;

  const loginOf = ({ providers: [provider] }: SocialAccountList) =>
    provider
      ? fill(t.signUpLogin, { provider: dict.auth.socialLink.providers[provider] })
      : t.anyLogin;

  if (step.status === 'relogin') {
    return (
      <ResetPanel
        role="alert"
        title={t.reloginTitle}
        focus
        message={<p className="break-keep">{fill(t.relogin, { login: loginOf(step.accounts) })}</p>}
      >
        <Button
          disabled={leaving}
          onClick={() => {
            busy.current = true;
            setLeaving(true);
            void logoutAndLeave(WITHDRAWAL_LOGIN_PATH);
          }}
          className="h-12 w-full"
        >
          {leaving ? t.moving : t.reloginSubmit}
        </Button>
        <Button variant="secondary" disabled={leaving} onClick={onCancel} className="h-12 w-full">
          {t.cancel}
        </Button>
      </ResetPanel>
    );
  }

  return (
    <div className="flex flex-col gap-5">
      <h3 ref={heading} tabIndex={-1} className="scroll-mt-32 text-base font-medium outline-none">
        {t.title}
      </h3>
      {restarted && (
        <p role="alert" className="bg-muted px-5 py-4 text-sm break-keep">
          {t.accountChanged}
        </p>
      )}
      {step.status === 'loading' && (
        <p role="status" className="text-sm text-muted-fg">
          {account.loading}
        </p>
      )}
      {step.status === 'failed' && (
        <>
          <p role="alert" className="text-sm text-muted-fg">
            {account.loadFailed}
          </p>
          <div className="flex gap-2">
            <Button onClick={reload}>{account.reload}</Button>
            <Button variant="secondary" onClick={onCancel}>
              {t.cancel}
            </Button>
          </div>
        </>
      )}
      {step.status === 'signedOut' && <SignedOutNotice returnPath={PROFILE_PAGE} />}
      {step.status === 'form' && (
        <WithdrawalForm
          email={step.member.email}
          accounts={step.accounts}
          login={loginOf(step.accounts)}
          coolingDown={cooldown.coolingDown}
          onSubmit={(password) => withdraw(step, password)}
          onCancel={onCancel}
        />
      )}
    </div>
  );
}
