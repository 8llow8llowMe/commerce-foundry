'use client';

import { apiFetch, ApiError } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { ResetPanel } from '@/components/auth/PasswordResetPanels';
import { navigateToProvider } from '@/components/auth/SocialLoginButtons';
import { useDictionary, useLocalePrefix, useLocalizedHref } from '@/components/i18n/LocaleProvider';
import { announceSessionChange } from '@/lib/auth/session-change';
import { SOCIAL_PROVIDERS, sessionFlowStorage, type SocialProvider } from '@/lib/auth/social';
import {
  RELINK_LOGIN_PATH,
  SOCIAL_ACCOUNTS_PATH,
  SOCIAL_LINK_PAGE,
  isSocialOnlyAccount,
  readSocialAccounts,
  socialLinkStartErrorText,
  startSocialLink,
  type SocialAccountList,
} from '@/lib/auth/social-link';
import { unlinkFailure, unlinkResult, unlinkedLoginPath } from '@/lib/auth/social-unlink';
import { fill } from '@/lib/i18n/format';
import { useRetryCooldown } from '@/lib/use-retry-cooldown';
import { SignedOutNotice } from './SignedOutNotice';
import { SocialPasswordForm } from './SocialPasswordForm';

type Load =
  | { status: 'loading' }
  | { status: 'failed' }
  | { status: 'signedOut' }
  | { status: 'loaded'; accounts: SocialAccountList }
  /** 해제됐다 — 로그아웃하고 로그인 화면으로 가는 중 */
  | { status: 'leaving'; provider: SocialProvider }
  /** 해제됐지만 이 기기의 로그아웃을 마치지 못했다 */
  | { status: 'logoutFailed'; provider: SocialProvider }
  /** 해제됐는지 모른다 */
  | { status: 'unknown' };

/** 로그아웃 응답을 기다리는 한도 — 넘으면 실패로 본다 */
export const LOGOUT_TIMEOUT_MS = 10_000;

async function requestLogout(): Promise<void> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), LOGOUT_TIMEOUT_MS);
  try {
    await apiFetch<null>('/api/v1/auth/logout', { method: 'POST', signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

/** 재인증 + 연결용 인가 URL 발급. 비밀번호는 이 요청 본문에만 싣는다(일반 BFF 프록시, 응답에 토큰 없음) */
export function requestLinkAuthorizeUrl(
  provider: SocialProvider,
  currentPassword: string,
): Promise<unknown> {
  return apiFetch<unknown>(`${SOCIAL_ACCOUNTS_PATH}/${provider}/authorize-url`, {
    method: 'POST',
    json: { currentPassword },
  });
}

/** 재인증 + 연결 해제(BE #1895). 비밀번호는 이 요청 본문에만 싣는다 */
export function requestUnlink(provider: SocialProvider, currentPassword: string): Promise<unknown> {
  return apiFetch<unknown>(`${SOCIAL_ACCOUNTS_PATH}/${provider}/disconnection`, {
    method: 'POST',
    json: { currentPassword },
  });
}

/** 상태 안내. 버튼을 누른 결과로 나타났으면(`focus`) 초점을 옮긴다 — 폼이 사라져 문서 맨 위로 떨어지지 않게 */
function StatusNotice({ focus = false, children }: { focus?: boolean; children: ReactNode }) {
  const notice = useRef<HTMLParagraphElement>(null);
  useEffect(() => {
    if (focus) notice.current?.focus();
  }, [focus]);
  return (
    <p
      ref={notice}
      role="status"
      tabIndex={-1}
      className="scroll-mt-32 bg-muted px-5 py-4 text-sm break-keep outline-none"
    >
      {children}
    </p>
  );
}

/**
 * 간편 로그인 연결 · 해제(#356 · #1896 · BE #355 · #1895). 연결 안 된 제공자는 현재 비밀번호 확인 → 제공자 인가 화면(`startSocialLink`),
 * 연결된 제공자는 현재 비밀번호 확인 → 해제다. 간편 로그인으로 가입한 계정(`passwordEnabled: false`)은 가입에 쓴 소셜만 보인다.
 * 해제하면 바로 로그아웃하고 로그인 화면으로 보낸다. 로그아웃하지 못하면 보내지 않고 다시 시도하게 한다. 결과를 모르면 해제됐다고 하지 않고 다시 로그인해 확인하게 한다.
 * `linked` 는 연결 콜백이 성공 뒤 넘긴 제공자다(완료 안내).
 */
export function SocialAccounts({ linked }: { linked: SocialProvider | null }) {
  const dict = useDictionary();
  const t = dict.auth;
  const texts = t.socialLink;
  const account = dict.account;
  const localePrefix = useLocalePrefix();
  const localize = useLocalizedHref();
  const router = useRouter();
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  /** 폼이 열린 제공자. 연결 · 해제 중 무엇인지는 목록의 연결 여부가 정한다 */
  const [open, setOpen] = useState<SocialProvider | null>(null);
  /** 취소한 폼의 제공자 — 다시 나타난 버튼으로 초점을 돌려준다 */
  const [cancelled, setCancelled] = useState<SocialProvider | null>(null);
  /** 해제하려 했지만 이미 연결돼 있지 않았던 제공자 */
  const [notLinked, setNotLinked] = useState<SocialProvider | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const cooldown = useRetryCooldown();
  const loggingOut = useRef(false);

  const reload = useCallback(
    () =>
      apiFetch<unknown>(SOCIAL_ACCOUNTS_PATH).then(
        (value) => {
          const accounts = readSocialAccounts(value);
          setLoad(accounts ? { status: 'loaded', accounts } : { status: 'failed' });
        },
        (cause: unknown) => {
          setLoad({
            status:
              cause instanceof ApiError && cause.kind === 'unauthorized' ? 'signedOut' : 'failed',
          });
        },
      ),
    [],
  );

  useEffect(() => {
    void reload();
  }, [reload]);

  // 제공자 화면에서 뒤로 와 bfcache 로 되살아나면 "이동 중" 인 채로 멈춰 있지 않게 푼다
  useEffect(() => {
    const onShow = (event: PageTransitionEvent) => {
      if (event.persisted) setPending(false);
    };
    window.addEventListener('pageshow', onShow);
    return () => window.removeEventListener('pageshow', onShow);
  }, []);

  /**
   * 로그아웃하고 로그인 화면으로. 로그아웃하지 못하면 `onFailed` 를 부르고, 없으면 그래도 보낸다.
   * BE 의 해제는 refresh 만 끊는다 — 이미 받은 access 는 만료까지 일반 API 에서 쓰이므로, 이 기기는 BFF 로그아웃이 쿠키를 지워야 끝난다.
   * 다른 화면에는 주소를 바꾼 뒤에 알린다. 먼저 알리면 상담 위젯이 옛 주소에서 다시 그리기를 시작한다.
   */
  const leaveToLogin = async (path: string, onFailed?: () => void) => {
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
    router.replace(localize(path));
    announceSessionChange();
    router.refresh();
  };
  /** 연결은 이미 해제됐다. 로그아웃까지 마쳐야 로그인 화면이 "로그아웃됐다" 고 말할 수 있다 */
  const leaveUnlinked = (provider: SocialProvider) => {
    setLoad({ status: 'leaving', provider });
    return leaveToLogin(unlinkedLoginPath(provider), () =>
      setLoad({ status: 'logoutFailed', provider }),
    );
  };

  if (load.status === 'signedOut') return <SignedOutNotice returnPath={SOCIAL_LINK_PAGE} />;
  if (load.status === 'failed') {
    return (
      <div className="flex flex-col items-center gap-4 py-16 text-center">
        <p role="alert" className="text-sm text-muted-fg">
          {account.loadFailed}
        </p>
        <Button
          variant="secondary"
          onClick={() => {
            setLoad({ status: 'loading' });
            void reload();
          }}
        >
          {account.reload}
        </Button>
      </div>
    );
  }
  if (load.status === 'unknown') {
    return (
      <ResetPanel
        role="alert"
        title={texts.unlink.unknownTitle}
        focus
        message={<p className="break-keep">{texts.unlink.unknown}</p>}
      >
        <Button
          disabled={pending}
          onClick={() => {
            setPending(true);
            void leaveToLogin(RELINK_LOGIN_PATH);
          }}
          className="h-12 w-full"
        >
          {pending ? texts.starting : texts.unlink.checkAgain}
        </Button>
      </ResetPanel>
    );
  }
  if (load.status === 'logoutFailed') {
    const { provider } = load;
    return (
      <ResetPanel
        role="alert"
        title={texts.unlink.logoutFailedTitle}
        focus
        message={
          <p className="break-keep">
            {fill(texts.unlink.logoutFailed, { provider: texts.providers[provider] })}
          </p>
        }
      >
        <Button onClick={() => void leaveUnlinked(provider)} className="h-12 w-full">
          {texts.unlink.logoutRetry}
        </Button>
      </ResetPanel>
    );
  }
  if (load.status === 'leaving') {
    return (
      <StatusNotice focus>
        {fill(texts.unlink.revoked, { provider: texts.providers[load.provider] })}
      </StatusNotice>
    );
  }
  if (load.status === 'loading') {
    return (
      <p role="status" className="py-16 text-center text-sm text-muted-fg">
        {account.loading}
      </p>
    );
  }

  const { accounts } = load;
  if (!accounts.passwordEnabled) {
    return (
      <div className="flex flex-col gap-6">
        {/* 폼이 열린 채 왔으면 연결 · 해제가 AUTH_070 으로 거절돼 목록을 다시 읽은 것이다 */}
        <StatusNotice focus={open !== null}>{texts.socialOnly}</StatusNotice>
        <ul className="flex flex-col gap-2">
          {accounts.providers.map((provider) => (
            <li key={provider} className="flex flex-col gap-1 bg-muted px-5 py-5">
              <span>{texts.providers[provider]}</span>
              <span className="text-sm text-muted-fg">{texts.socialOnlyLinked}</span>
            </li>
          ))}
        </ul>
      </div>
    );
  }

  const show = (provider: SocialProvider) => {
    setOpen(provider);
    setCancelled(null);
    setNotLinked(null);
    setError(null);
  };
  const cancel = () => {
    setCancelled(open);
    setOpen(null);
    setError(null);
  };
  /** 전용 계정이라 거절됐다(AUTH_070). 목록이 여전히 일반 계정이면 폼과 이 문구가 남는다 */
  const refuseSocialOnly = async (message: string) => {
    await reload();
    setPending(false);
    setError(message);
  };

  const submitLink = async (provider: SocialProvider, currentPassword: string) => {
    setError(null);
    setPending(true);
    try {
      await startSocialLink({
        provider,
        currentPassword,
        localePrefix,
        storage: sessionFlowStorage(),
        requestAuthorizeUrl: requestLinkAuthorizeUrl,
        navigate: navigateToProvider,
      });
    } catch (cause) {
      const message = socialLinkStartErrorText(cause, t);
      if (isSocialOnlyAccount(cause)) return refuseSocialOnly(message);
      setPending(false);
      if (cause instanceof ApiError && cause.kind === 'unauthorized') {
        setLoad({ status: 'signedOut' });
        return;
      }
      cooldown.startFrom(cause);
      setError(message);
    }
  };

  const submitUnlink = async (provider: SocialProvider, currentPassword: string) => {
    setError(null);
    setPending(true);
    try {
      const result = unlinkResult(provider, await requestUnlink(provider, currentPassword));
      if (result.kind === 'revoked') {
        return leaveUnlinked(provider);
      }
      setPending(false);
      if (result.kind === 'unknown') return setLoad({ status: 'unknown' });
      setLoad({ status: 'loaded', accounts: result.accounts });
      setOpen(null);
      setNotLinked(provider);
    } catch (cause) {
      const failure = unlinkFailure(cause, t);
      if (failure.kind === 'socialOnly') return refuseSocialOnly(failure.message);
      setPending(false);
      if (failure.kind === 'unknown') return setLoad({ status: 'unknown' });
      cooldown.startFrom(cause);
      setError(failure.message);
    }
  };

  return (
    <div className="flex flex-col gap-6">
      <p className="text-sm break-keep text-muted-fg">{texts.description}</p>
      {linked && accounts.providers.includes(linked) && (
        <StatusNotice>{fill(texts.done, { provider: texts.providers[linked] })}</StatusNotice>
      )}
      {notLinked && (
        <StatusNotice focus>
          {fill(texts.unlink.notLinked, { provider: texts.providers[notLinked] })}
        </StatusNotice>
      )}
      <ul className="flex flex-col gap-2">
        {SOCIAL_PROVIDERS.map((provider) => {
          const name = { provider: texts.providers[provider] };
          const isLinked = accounts.providers.includes(provider);
          const form = {
            error,
            pending,
            blocked: cooldown.coolingDown,
            onCancel: cancel,
          };
          return (
            <li key={provider} className="flex flex-col gap-4 bg-muted px-5 py-5">
              <div className="flex items-center justify-between gap-4">
                <div className="flex flex-col gap-1">
                  <span>{name.provider}</span>
                  <span className="text-sm text-muted-fg">
                    {isLinked ? texts.linked : texts.notLinked}
                  </span>
                </div>
                {open !== provider && (
                  <Button
                    variant="secondary"
                    aria-label={fill(isLinked ? texts.unlink.openItem : texts.linkItem, name)}
                    disabled={pending}
                    autoFocus={cancelled === provider}
                    onClick={() => show(provider)}
                  >
                    {isLinked ? texts.unlink.open : texts.link}
                  </Button>
                )}
              </div>
              {open === provider &&
                (isLinked ? (
                  <SocialPasswordForm
                    {...form}
                    title={fill(texts.unlink.title, name)}
                    notes={
                      <ul className="flex list-disc flex-col gap-2 pl-5">
                        {texts.unlink.warnings.map((warning) => (
                          <li key={warning}>{fill(warning, name)}</li>
                        ))}
                      </ul>
                    }
                    submitLabel={pending ? texts.unlink.submitting : texts.unlink.submit}
                    onSubmit={(password) => void submitUnlink(provider, password)}
                  />
                ) : (
                  <SocialPasswordForm
                    {...form}
                    title={fill(texts.passwordTitle, name)}
                    notes={fill(texts.passwordNote, name)}
                    submitLabel={pending ? texts.starting : texts.submit}
                    onSubmit={(password) => void submitLink(provider, password)}
                  />
                ))}
            </li>
          );
        })}
      </ul>
    </div>
  );
}
