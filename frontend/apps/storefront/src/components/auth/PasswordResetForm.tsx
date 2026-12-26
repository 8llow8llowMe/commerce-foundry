'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError, TextField, type Locale } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { useDictionary, useLocale } from '@/components/i18n/LocaleProvider';
import {
  openResetInLocale,
  PASSWORD_RESET_API,
  resetFailure,
  socialAccountsUnlinked,
  syncRouterAddress,
  takeResetToken,
  type ResetFormErrors,
} from '@/lib/auth/password-reset';
import { withSessionChange } from '@/lib/auth/session-change';
import { RELINK_LOGIN_PATH } from '@/lib/auth/social-link';
import type { LocaleTarget } from '@/lib/i18n/routing';
import { useRetryCooldown } from '@/lib/use-retry-cooldown';
import { PanelLink, RequestNewLink, ResetDisabled, ResetPanel } from './PasswordResetPanels';

/** 이 화면을 다른 언어로 여는 버튼 하나. 문구는 그 언어로 쓴다 */
export type ResetLanguage = { locale: Locale; label: string; target: LocaleTarget };

type Phase =
  /** 주소를 읽기 전(서버 렌더 포함) — fragment 는 브라우저에서만 보인다 */
  | { kind: 'reading' }
  | { kind: 'form' }
  /** 토큰이 없다 — 새로 고침했거나 주소가 잘렸다 */
  | { kind: 'missing' }
  | { kind: 'spent' }
  | { kind: 'unknown' }
  | { kind: 'disabled' }
  | { kind: 'done'; socialUnlinked: boolean };

type Errors = ResetFormErrors & { confirm: string[] };
const NO_ERRORS: Errors = { form: [], field: [], confirm: [] };

/**
 * 메일 링크로 새 비밀번호를 정한다(#1880 · BE #1879). 토큰은 주소의 `#token=` 에서 읽어 ref 에만 두고 바로 주소에서 지운다 —
 * React 상태 · 저장소 · 로그 · 분석에 두지 않고 JSON 본문으로만 보낸다. 라우터가 든 주소까지 지우는 까닭은 `syncRouterAddress`.
 * 열린 탭에서 다른 메일 링크를 열면 문서 이동 없이 hash 만 바뀌므로 `hashchange` 때도 같은 일을 한다.
 * 비밀번호 칸은 제어하지 않는다. 성공하면 BFF 가 이 브라우저의 인증 쿠키를 지우므로 헤더를 다시 그린다(다른 탭은 `withSessionChange`).
 */
export function PasswordResetForm({
  languages,
  customerCareHref,
}: {
  /** 지금 언어를 뺀 나머지. 언어가 하나인 브랜드면 비어 있다 */
  languages: ResetLanguage[];
  customerCareHref?: string;
}) {
  const t = useDictionary().auth;
  const locale = useLocale();
  const router = useRouter();
  const token = useRef<string | null>(null);
  const [phase, setPhase] = useState<Phase>({ kind: 'reading' });
  const [submitting, setSubmitting] = useState(false);
  const [errors, setErrors] = useState<Errors>(NO_ERRORS);
  const cooldown = useRetryCooldown();
  const noticeId = useId();

  useEffect(() => {
    const read = () => {
      const found = takeResetToken(window);
      if (!found) return false;
      token.current = found.token;
      // 라우터의 replaceState 감싸기는 이 effect 와 같은 묶음의 뒤쪽(부모 effect)에서 설치된다 — 묶음이 끝난 뒤 맞춘다
      queueMicrotask(() => syncRouterAddress(window));
      return true;
    };
    const show = () => {
      setErrors(NO_ERRORS);
      setPhase({ kind: token.current ? 'form' : 'missing' });
    };
    // effect 가 다시 돌면(개발 모드 StrictMode) 주소는 이미 비었고 ref 에 남은 토큰을 쓴다
    read();
    show();
    const onHashChange = () => {
      if (read()) show();
    };
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  const onSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const sent = token.current;
    if (submitting || cooldown.coolingDown || !sent) return;
    const data = new FormData(event.currentTarget);
    const newPassword = String(data.get('newPassword') ?? '');
    if (newPassword !== String(data.get('newPasswordConfirm') ?? '')) {
      setErrors({ ...NO_ERRORS, confirm: [t.signUp.passwordMismatch] });
      return;
    }
    setSubmitting(true);
    setErrors(NO_ERRORS);
    try {
      const result = await withSessionChange(() =>
        apiFetch<unknown>(PASSWORD_RESET_API, {
          method: 'POST',
          json: { token: sent, newPassword },
        }),
      );
      token.current = null;
      setPhase({ kind: 'done', socialUnlinked: socialAccountsUnlinked(result) });
      router.refresh();
    } catch (cause) {
      cooldown.startFrom(cause);
      // 기다리는 사이 다른 링크를 열었으면 이 실패는 앞 링크의 것이다 — 새 링크의 폼을 그대로 둔다
      if (token.current !== sent) return;
      const failure = resetFailure(cause, t, locale);
      if (failure.kind === 'errors') {
        setErrors({ ...NO_ERRORS, ...failure.errors });
        return;
      }
      // 폼을 거두면 이 링크로 다시 보낼 길이 없다
      token.current = null;
      setPhase({ kind: failure.kind });
    } finally {
      setSubmitting(false);
    }
  };

  const openIn = (target: LocaleTarget) => {
    if (token.current) openResetInLocale(window.location, target, token.current);
  };

  const text = t.passwordReset;
  switch (phase.kind) {
    case 'reading':
      return (
        <p role="status" className="text-center text-sm text-muted-fg">
          {text.reading}
        </p>
      );
    case 'missing':
      return (
        <ResetPanel
          role="alert"
          title={text.missingTitle}
          focus={false}
          message={<p>{text.missing}</p>}
        >
          <RequestNewLink />
        </ResetPanel>
      );
    case 'spent':
      return (
        <ResetPanel role="alert" title={text.spentTitle} focus message={<p>{text.spent}</p>}>
          <RequestNewLink />
        </ResetPanel>
      );
    case 'unknown':
      return (
        <ResetPanel
          role="alert"
          title={text.unknownTitle}
          focus
          message={
            <>
              <p>{text.unknown}</p>
              <p>{text.unknownSocial}</p>
            </>
          }
        >
          <PanelLink href="/login" primary>
            {text.login}
          </PanelLink>
          <RequestNewLink primary={false} />
        </ResetPanel>
      );
    case 'disabled':
      return <ResetDisabled customerCareHref={customerCareHref} />;
    case 'done':
      return <ResetDone socialUnlinked={phase.socialUnlinked} />;
  }

  return (
    <div className="flex flex-col gap-8">
      <form method="post" onSubmit={onSubmit} className="flex flex-col gap-5">
        <div className="flex flex-col gap-1">
          <TextField
            label={text.password}
            name="newPassword"
            type="password"
            autoComplete="new-password"
            minLength={8}
            maxLength={64}
            required
            errors={errors.field}
          />
          {errors.field.length === 0 && (
            <p className="text-sm text-muted-fg">{t.signUp.passwordHint}</p>
          )}
        </div>
        <TextField
          label={text.passwordConfirm}
          name="newPasswordConfirm"
          type="password"
          autoComplete="new-password"
          maxLength={64}
          required
          errors={errors.confirm}
        />
        <FieldError messages={errors.form} />
        {/* 연결된 소셜이 있는지 여기서는 모른다 — 모두에게 같은 안내를 버튼 바로 위에 둔다 */}
        <p id={noticeId} className="rounded-md bg-muted px-4 py-3 text-sm">
          {text.socialUnlinkNotice}
        </p>
        <Button
          type="submit"
          disabled={submitting || cooldown.coolingDown}
          aria-describedby={noticeId}
          className="h-12 w-full tracking-[0.15em]"
        >
          {submitting ? text.submitting : text.submit}
        </Button>
      </form>
      {languages.length > 0 && (
        <div className="flex justify-center gap-4">
          {languages.map((language) => (
            <button
              key={language.locale}
              type="button"
              lang={language.locale}
              disabled={submitting}
              onClick={() => openIn(language.target)}
              className="text-sm text-muted-fg underline underline-offset-4 disabled:opacity-50"
            >
              {language.label}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

/**
 * 완료. 소셜 연결이 해제됐으면(BE #1894) 비밀번호 로그인을 먼저 하도록 순서를 알리고 연결 화면으로 이어지는 로그인을 주 버튼으로 둔다 —
 * 이메일이 다른 소셜로 먼저 로그인하면 별도 계정이 생기고 그 소셜은 이 계정에 다시 연결할 수 없다(AUTH_057). 소셜 로그인 버튼은 두지 않는다.
 */
export function ResetDone({ socialUnlinked }: { socialUnlinked: boolean }) {
  const text = useDictionary().auth.passwordReset;
  return (
    <ResetPanel
      role="status"
      title={text.doneTitle}
      focus
      message={
        socialUnlinked ? (
          <>
            <p>{text.relinkIntro}</p>
            <ol className="flex list-decimal flex-col gap-1 pl-5">
              {text.relinkSteps.map((step) => (
                <li key={step}>{step}</li>
              ))}
            </ol>
            <p className="rounded-md bg-muted px-4 py-3">{text.relinkWarning}</p>
          </>
        ) : (
          <p>{text.done}</p>
        )
      }
    >
      <PanelLink href={socialUnlinked ? RELINK_LOGIN_PATH : '/login'} primary>
        {text.login}
      </PanelLink>
    </ResetPanel>
  );
}
