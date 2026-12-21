'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useId, useRef, useState, type MouseEvent } from 'react';
import { useDictionary, useLocale } from '@/components/i18n/LocaleProvider';
import { fill } from '@/lib/i18n/format';
import { SignedOutNotice } from './SignedOutNotice';

const WITHDRAWAL_PATH = '/api/v1/members/me/withdrawal';
const BLOCKER_CODES = [
  'ORDER_IN_PROGRESS',
  'ORDER_AWAITING_PURCHASE_CONFIRMATION',
  'CLAIM_IN_PROGRESS',
  'REFUND_UNRESOLVED',
] as const;

type BlockerCode = (typeof BLOCKER_CODES)[number];
type Blocker = { code: BlockerCode; count: number };
type Result = { status: 'eligible' } | { status: 'blocked'; blockers: Blocker[] };
type PreviewState = Result | { status: 'idle' | 'loading' | 'unavailable' | 'signedOut' };

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isBlockerCode(value: unknown): value is BlockerCode {
  return BLOCKER_CODES.some((code) => code === value);
}

function readPreview(value: unknown): Result | null {
  if (
    !isRecord(value) ||
    typeof value.withdrawable !== 'boolean' ||
    !Array.isArray(value.blockers)
  ) {
    return null;
  }
  if (value.withdrawable !== (value.blockers.length === 0)) return null;

  const blockers: Blocker[] = [];
  for (const item of value.blockers as unknown[]) {
    if (!isRecord(item) || !isRecord(item.reason)) return null;
    const { code } = item.reason;
    const { count } = item;
    if (
      !isBlockerCode(code) ||
      typeof count !== 'number' ||
      !Number.isSafeInteger(count) ||
      count < 1
    ) {
      return null;
    }
    if (blockers.some((blocker) => blocker.code === code)) return null;
    blockers.push({ code, count });
  }

  return value.withdrawable ? { status: 'eligible' } : { status: 'blocked', blockers };
}

export function WithdrawalPreview() {
  const t = useDictionary().account.withdrawal;
  const locale = useLocale();
  const titleId = useId();
  const titleRef = useRef<HTMLHeadingElement>(null);
  const [preview, setPreview] = useState<PreviewState>({ status: 'idle' });

  const checkEligibility = async (event: MouseEvent<HTMLButtonElement>) => {
    if (preview.status === 'loading') return;
    const trigger = event.currentTarget;
    setPreview({ status: 'loading' });
    try {
      const value = await apiFetch<unknown>(WITHDRAWAL_PATH, {
        method: 'GET',
        cache: 'no-store',
        headers: { 'Accept-Language': locale },
      });
      setPreview(readPreview(value) ?? { status: 'unavailable' });
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 401) {
        if (document.activeElement === trigger) titleRef.current?.focus();
        setPreview({ status: 'signedOut' });
      } else {
        setPreview({ status: 'unavailable' });
      }
    }
  };

  return (
    <section
      aria-labelledby={titleId}
      className="mt-10 flex flex-col gap-4 border-t border-border pt-8"
    >
      <div className="flex flex-col gap-2">
        <h2 id={titleId} ref={titleRef} tabIndex={-1} className="text-lg font-medium">
          {t.title}
        </h2>
        <p className="text-sm text-muted-fg">{t.description}</p>
      </div>
      {preview.status === 'signedOut' ? (
        <SignedOutNotice returnPath="/mypage/profile" />
      ) : (
        <>
          <Button
            type="button"
            variant="secondary"
            className="self-start aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
            onClick={checkEligibility}
            aria-disabled={preview.status === 'loading'}
          >
            {preview.status === 'unavailable' ? t.retry : t.check}
          </Button>
          <div role="status" className="text-sm">
            {preview.status === 'loading' && <p className="text-muted-fg">{t.loading}</p>}
            {preview.status === 'eligible' && <p>{t.eligible}</p>}
            {preview.status === 'blocked' && (
              <>
                <p>{t.blocked}</p>
                <ul className="mt-3 flex flex-col gap-3">
                  {preview.blockers.map(({ code, count }) => {
                    const reason = t.blockers[code];
                    return (
                      <li key={code} className="bg-muted px-4 py-3">
                        <p className="font-medium">
                          {fill(t.blockerCount, {
                            reason: reason.name,
                            count: count.toLocaleString(locale),
                          })}
                        </p>
                        <p className="mt-1 text-muted-fg">{reason.description}</p>
                      </li>
                    );
                  })}
                </ul>
              </>
            )}
          </div>
          {preview.status === 'unavailable' && (
            <p role="alert" className="text-sm text-muted-fg">
              {t.unavailable}
            </p>
          )}
        </>
      )}
    </section>
  );
}
