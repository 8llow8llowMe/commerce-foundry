'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button, FieldError, TextField } from '@cf/ui';
import { useEffect, useRef, useState } from 'react';
import { useDictionary, useLocale } from '@/components/i18n/LocaleProvider';
import { rateLimitTextOf } from '@/lib/auth/rate-limit';

const SIGN_UP_PATH = '/api/v1/auth/sign-up';
const MAX_TIMEOUT_MS = 2_147_483_647;

type Proof = { emailVerificationToken: string; expiresIn: number };
type Operation = 'request' | 'verify';
type RateLimit = { until: number; message: string };

export function useSignUpEmailVerification() {
  const auth = useDictionary().auth;
  const t = auth.signUp.verification;
  const locale = useLocale();
  const [email, setEmail] = useState('');
  const [requestedEmail, setRequestedEmail] = useState<string | null>(null);
  const requested = requestedEmail === email;
  const [code, setCode] = useState('');
  const [proof, setProof] = useState<{ email: string; token: string; expiresAt: number } | null>(
    null,
  );
  const [pending, setPending] = useState<Operation | null>(null);
  const [limits, setLimits] = useState<Partial<Record<Operation, RateLimit>>>({});
  const [error, setError] = useState<{ field: Operation; message: string } | null>(null);
  const generation = useRef(0);
  const inFlight = useRef(false);

  const resetProof = () => {
    setProof(null);
    setRequestedEmail(null);
    setCode('');
    setError({ field: 'request', message: t.expired });
  };

  useEffect(() => {
    if (!proof) return;
    const timer = setTimeout(
      () => {
        setProof(null);
        setRequestedEmail(null);
        setCode('');
        setError({ field: 'request', message: t.expired });
      },
      Math.max(0, proof.expiresAt - Date.now()),
    );
    return () => clearTimeout(timer);
  }, [proof, t.expired]);

  useEffect(() => {
    const deadlines = [limits.request?.until, limits.verify?.until].filter(
      (until): until is number => until !== undefined,
    );
    if (deadlines.length === 0) return;
    const timer = setTimeout(
      () => {
        const now = Date.now();
        setLimits((current) => ({
          request: current.request && current.request.until > now ? current.request : undefined,
          verify: current.verify && current.verify.until > now ? current.verify : undefined,
        }));
      },
      Math.max(0, Math.min(...deadlines) - Date.now()),
    );
    return () => clearTimeout(timer);
  }, [limits]);

  const editEmail = (next: string) => {
    if (next === email) return;
    generation.current++;
    setEmail(next);
    setProof(null);
    setRequestedEmail(null);
    setCode('');
    setError(null);
  };

  const run = async (operation: Operation, form: HTMLFormElement) => {
    if (inFlight.current || (limits[operation]?.until ?? 0) > Date.now() || proof) return;
    const emailInput = form.elements.namedItem('email');
    if (!(emailInput instanceof HTMLInputElement) || !emailInput.reportValidity()) return;
    const submittedEmail = emailInput.value;
    if (operation === 'verify' && (requestedEmail !== submittedEmail || !code.trim())) return;

    const started = generation.current;
    inFlight.current = true;
    setPending(operation);
    setError(null);
    const email = submittedEmail.trim();
    const headers = { 'accept-language': locale };
    try {
      if (operation === 'request') {
        await apiFetch<null>(`${SIGN_UP_PATH}/email-verification-requests`, {
          method: 'POST',
          headers,
          json: { email },
        });
        if (generation.current !== started) return;
        setRequestedEmail(submittedEmail);
        setCode('');
      } else {
        const result = await apiFetch<Proof>(`${SIGN_UP_PATH}/email-verifications`, {
          method: 'POST',
          headers,
          json: { email, code: code.trim() },
        });
        if (generation.current !== started) return;
        if (
          !result?.emailVerificationToken ||
          !Number.isSafeInteger(result.expiresIn) ||
          result.expiresIn <= 0
        ) {
          setError({ field: 'verify', message: t.failed });
          return;
        }
        setProof({
          email: submittedEmail,
          token: result.emailVerificationToken,
          expiresAt: Date.now() + Math.min(result.expiresIn * 1000, MAX_TIMEOUT_MS),
        });
        setCode('');
        const password = form.elements.namedItem('password');
        if (password instanceof HTMLInputElement) password.focus();
      }
    } catch (cause) {
      const limited = rateLimitTextOf(cause, auth);
      if (cause instanceof ApiError && cause.kind === 'rateLimited') {
        const wait =
          cause.retryAfterSec && Number.isFinite(cause.retryAfterSec) ? cause.retryAfterSec : 30;
        setLimits((current) => ({
          ...current,
          [operation]: {
            until: Date.now() + Math.min(Math.max(1, wait) * 1000, MAX_TIMEOUT_MS),
            message: limited ?? t.failed,
          },
        }));
      } else if (generation.current === started) {
        setError({
          field: operation,
          message:
            cause instanceof ApiError && cause.code === 'AUTH_079' ? t.invalidCode : t.failed,
        });
      }
    } finally {
      inFlight.current = false;
      setPending(null);
    }
  };

  return {
    email,
    editEmail,
    requested,
    code,
    setCode,
    pending,
    limits,
    error,
    run,
    resetProof,
    verified: proof !== null && proof.email === email,
    tokenFor: (value: string) =>
      proof && value === email && value === proof.email && Date.now() < proof.expiresAt
        ? proof.token
        : null,
  };
}

export function SignUpEmailVerification({
  verification,
  disabled,
}: {
  verification: ReturnType<typeof useSignUpEmailVerification>;
  disabled: boolean;
}) {
  const t = useDictionary().auth.signUp.verification;
  const { verified, requested, pending, limits, error, code, setCode, run } = verification;
  const codeField = useRef<HTMLDivElement>(null);
  const busy = disabled || pending !== null;
  const showCode = requested && !verified;
  const requestError =
    limits.request?.message ?? (error?.field === 'request' ? error.message : null);
  const codeError = limits.verify?.message ?? (error?.field === 'verify' ? error.message : null);

  useEffect(() => {
    if (showCode) codeField.current?.querySelector('input')?.focus();
  }, [showCode]);

  return (
    <div className="flex flex-col gap-3 rounded-md border border-border p-3 sm:p-4">
      <p
        role="status"
        className={verified ? 'text-sm font-medium text-fg' : 'text-sm text-muted-fg'}
      >
        {verified ? t.verified : requested ? t.sent : t.required}
      </p>
      {showCode && (
        <div ref={codeField}>
          <TextField
            label={t.code}
            name="emailVerificationCode"
            inputMode="numeric"
            autoComplete="one-time-code"
            value={code}
            onChange={(event) => setCode(event.currentTarget.value)}
            errors={codeError ? [codeError] : []}
            onKeyDown={(event) => {
              if (event.key !== 'Enter' || event.nativeEvent.isComposing) return;
              event.preventDefault();
              const form = event.currentTarget.form;
              if (form && !busy && !limits.verify) void run('verify', form);
            }}
          />
        </div>
      )}
      <FieldError messages={!verified && requestError ? [requestError] : []} />
      {!verified && (
        <div className="flex flex-col gap-2 sm:flex-row sm:flex-wrap">
          {showCode && (
            <Button
              variant="secondary"
              disabled={busy || !!limits.verify || !code.trim()}
              onClick={(event) => {
                if (event.currentTarget.form) void run('verify', event.currentTarget.form);
              }}
            >
              {pending === 'verify' ? t.checking : t.verify}
            </Button>
          )}
          <Button
            variant="secondary"
            disabled={busy || !!limits.request}
            onClick={(event) => {
              if (event.currentTarget.form) void run('request', event.currentTarget.form);
            }}
          >
            {pending === 'request' ? t.sending : requested ? t.resend : t.send}
          </Button>
        </div>
      )}
    </div>
  );
}
