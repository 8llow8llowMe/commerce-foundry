'use client';

import { Button, FieldError, TextField } from '@cf/ui';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Link } from '@/components/i18n/Link';
import { useDictionary } from '@/components/i18n/LocaleProvider';
import { PASSWORD_RESET_REQUEST_PAGE } from '@/lib/auth/password-reset';
import type { SocialAccountList } from '@/lib/auth/social-link';
import type { WithdrawalFailure } from '@/lib/auth/withdrawal';
import { fill } from '@/lib/i18n/format';
import { WithdrawalConfirm } from './WithdrawalConfirm';

/** 폼에 남아 알리는 실패 */
export type WithdrawalFormError = Extract<WithdrawalFailure, { kind: 'error' }>;

/**
 * 탈퇴 안내 + 본인 확인(#1935). 비밀번호 계정은 현재 비밀번호를 받고, 간편 로그인 전용 계정은 방금 로그인해야 한다고 알린다.
 * 제출하면 바로 보내지 않고 `WithdrawalConfirm` 으로 한 번 더 묻는다.
 * 비밀번호는 이 상태에만 있다 — 보내는 순간 · 확인을 취소할 때 · 화면을 떠날 때 비운다. 입력 칸에 name 이 없고 `method="post"` 라
 * 스크립트 전에 제출돼도 주소에 실리지 않는다.
 */
export function WithdrawalForm({
  email,
  accounts,
  login,
  coolingDown,
  onSubmit,
  onCancel,
}: {
  /** 탈퇴할 계정 */
  email: string;
  accounts: SocialAccountList;
  /** 가입에 쓴 간편 로그인 이름 */
  login: string;
  coolingDown: boolean;
  /** 확인까지 마쳤을 때. 폼에 남을 오류를 돌려주고, null 이면 이 폼을 떠난다 */
  onSubmit: (password: string) => Promise<WithdrawalFormError | null>;
  onCancel: () => void;
}) {
  const dict = useDictionary();
  const t = dict.account.withdrawal.run;
  const [password, setPassword] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<WithdrawalFormError | null>(null);
  const notesId = useId();
  const form = useRef<HTMLFormElement>(null);
  const errorBox = useRef<HTMLDivElement>(null);
  /** 확인을 취소하면 초점을 돌려줄 곳 */
  const opener = useRef<HTMLElement | null>(null);
  // 상태가 다시 그려지기 전의 두 번째 누름도 막는다 — 두 번 가면 성공한 뒤의 401 로 결과를 모르게 된다
  const sending = useRef(false);

  // 떠난 화면이 bfcache 에 남아도 비밀번호는 남지 않게
  useEffect(() => {
    const clear = () => setPassword('');
    window.addEventListener('pagehide', clear);
    return () => window.removeEventListener('pagehide', clear);
  }, []);

  useEffect(() => {
    if (!error) return;
    if (error.field) form.current?.querySelector('input')?.focus();
    else errorBox.current?.focus();
  }, [error]);

  const ask = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (confirming || sending.current || coolingDown) return;
    const active = document.activeElement;
    opener.current =
      active instanceof HTMLElement && event.currentTarget.contains(active)
        ? active
        : event.currentTarget.querySelector<HTMLElement>('button[type="submit"]');
    setError(null);
    setConfirming(true);
  };

  const cancelConfirm = () => {
    setPassword('');
    setConfirming(false);
    opener.current?.focus();
  };

  const send = async () => {
    if (sending.current) return;
    sending.current = true;
    setPassword('');
    setPending(true);
    const failure = await onSubmit(password);
    // 다른 화면으로 옮기는 중이다 — 잠근 채로 둔다
    if (!failure) return;
    sending.current = false;
    setPending(false);
    setConfirming(false);
    setError(failure);
  };

  return (
    <>
      <form ref={form} method="post" onSubmit={ask} className="flex flex-col gap-5">
        <div id={notesId} className="flex flex-col gap-3 text-sm break-keep">
          <p>{t.intro}</p>
          <p className="font-medium wrap-anywhere">
            {t.target}: {email}
          </p>
          <ul className="flex list-disc flex-col gap-2 pl-5 text-muted-fg">
            {t.warnings.map((warning) => (
              <li key={warning}>{warning}</li>
            ))}
            {accounts.providers.map((provider) => (
              <li key={provider}>
                {fill(t.providerWarning, {
                  provider: dict.auth.socialLink.providers[provider],
                })}
              </li>
            ))}
          </ul>
          <p>{accounts.passwordEnabled ? t.passwordNote : fill(t.recentLogin, { login })}</p>
        </div>
        {accounts.passwordEnabled && (
          <>
            <TextField
              label={t.password}
              type="password"
              autoComplete="current-password"
              maxLength={64}
              required
              value={password}
              onChange={(event) => setPassword(event.currentTarget.value)}
              errors={error?.field ? [error.message] : []}
            />
            <div className="flex flex-col gap-1 text-sm break-keep">
              <Link
                href={PASSWORD_RESET_REQUEST_PAGE}
                aria-describedby={`${notesId}-reset`}
                className="self-start underline underline-offset-4"
              >
                {dict.auth.passwordReset.forgot}
              </Link>
              <p id={`${notesId}-reset`} className="text-muted-fg">
                {t.resetNote}
              </p>
            </div>
          </>
        )}
        <div ref={errorBox} tabIndex={-1} className="outline-none empty:hidden">
          {error && !error.field && <FieldError messages={[error.message]} />}
        </div>
        <div className="flex gap-2">
          <Button
            type="submit"
            disabled={coolingDown}
            aria-describedby={notesId}
            className="h-12 flex-1"
          >
            {t.submit}
          </Button>
          <Button variant="secondary" onClick={onCancel} className="h-12">
            {t.cancel}
          </Button>
        </div>
      </form>
      {confirming && (
        <WithdrawalConfirm
          email={email}
          pending={pending}
          onConfirm={() => void send()}
          onCancel={cancelConfirm}
        />
      )}
    </>
  );
}
