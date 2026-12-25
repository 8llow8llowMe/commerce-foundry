'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError, TextField } from '@cf/ui';
import { useState, type FormEvent } from 'react';
import { useDictionary, useLocale } from '@/components/i18n/LocaleProvider';
import {
  PASSWORD_RESET_REQUEST_API,
  resetRequestFailure,
  type ResetFormErrors,
} from '@/lib/auth/password-reset';
import { useRetryCooldown } from '@/lib/use-retry-cooldown';
import { PanelLink, ResetDisabled, ResetPanel } from './PasswordResetPanels';

const NO_ERRORS: ResetFormErrors = { form: [], field: [] };

/**
 * 비밀번호 재설정 메일 요청(#1880). 서버는 가입 여부 · 계정 종류 · 발송 결과와 상관없이 같은 200 으로 답하고, 화면도 응답 내용을 보지 않고
 * 늘 같은 안내를 보인다. 입력한 이메일은 요청 본문으로만 보내고 안내 문구 · 주소 · 저장소에 남기지 않는다
 * (`method="post"` — 스크립트 전에 제출돼도 주소에 실리지 않는다).
 */
export function PasswordResetRequestForm({ customerCareHref }: { customerCareHref?: string }) {
  const t = useDictionary().auth;
  const locale = useLocale();
  const [view, setView] = useState<'form' | 'sent' | 'disabled'>('form');
  // 접수 안내에서 '다시 요청하기' 로 돌아온 폼 — 사라진 버튼 대신 이메일 칸에 초점을 둔다
  const [again, setAgain] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [errors, setErrors] = useState<ResetFormErrors>(NO_ERRORS);
  const cooldown = useRetryCooldown();

  const onSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (submitting || cooldown.coolingDown) return;
    const email = String(new FormData(event.currentTarget).get('email') ?? '');
    setSubmitting(true);
    setErrors(NO_ERRORS);
    try {
      await apiFetch<unknown>(PASSWORD_RESET_REQUEST_API, { method: 'POST', json: { email } });
      setView('sent');
    } catch (cause) {
      cooldown.startFrom(cause);
      const failure = resetRequestFailure(cause, t, locale);
      if (failure.kind === 'disabled') setView('disabled');
      else setErrors(failure.errors);
    } finally {
      setSubmitting(false);
    }
  };

  const requestAgain = () => {
    setAgain(true);
    setView('form');
  };

  if (view === 'disabled') return <ResetDisabled customerCareHref={customerCareHref} />;

  if (view === 'sent') {
    return (
      <ResetPanel
        role="status"
        title={t.passwordReset.sentTitle}
        focus
        message={
          <>
            <p>{t.passwordReset.sent}</p>
            <p className="text-muted-fg">{t.passwordReset.sentRetry}</p>
          </>
        }
      >
        <Button variant="secondary" className="h-12 w-full" onClick={requestAgain}>
          {t.passwordReset.requestAgain}
        </Button>
        <PanelLink href="/login">{t.passwordReset.backToLogin}</PanelLink>
      </ResetPanel>
    );
  }

  return (
    <div className="flex flex-col gap-8">
      <form method="post" onSubmit={onSubmit} className="flex flex-col gap-5">
        <p className="text-sm text-muted-fg">{t.passwordReset.requestDescription}</p>
        <TextField
          label={t.login.email}
          name="email"
          type="email"
          autoComplete="email"
          inputMode="email"
          maxLength={254}
          required
          autoFocus={again}
          errors={errors.field}
        />
        <FieldError messages={errors.form} />
        <Button
          type="submit"
          disabled={submitting || cooldown.coolingDown}
          className="h-12 w-full tracking-[0.15em]"
        >
          {submitting ? t.passwordReset.requestSubmitting : t.passwordReset.requestSubmit}
        </Button>
      </form>
      <p className="text-center">
        <PanelLink href="/login">{t.passwordReset.backToLogin}</PanelLink>
      </p>
    </div>
  );
}
