'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { useDictionary, useLocale } from '@/components/i18n/LocaleProvider';
import {
  PROFILE_PAGE,
  readWithdrawalPreview,
  WITHDRAWAL_API,
  type WithdrawalPreviewResult,
} from '@/lib/auth/withdrawal';
import { fill } from '@/lib/i18n/format';
import { SignedOutNotice } from './SignedOutNotice';
import { WithdrawalFlow } from './WithdrawalFlow';

type PreviewState =
  WithdrawalPreviewResult | { status: 'idle' | 'loading' | 'unavailable' | 'signedOut' };

/** 탈퇴 단계가 닫힌 이유. 단계가 사라졌으므로 초점을 받는다 */
function StopNotice({ children }: { children: string }) {
  const notice = useRef<HTMLParagraphElement>(null);
  useEffect(() => notice.current?.focus(), []);
  return (
    <p
      ref={notice}
      role="alert"
      tabIndex={-1}
      className="scroll-mt-32 bg-muted px-5 py-4 text-sm break-keep outline-none"
    >
      {children}
    </p>
  );
}

/**
 * 회원 탈퇴 가능 여부(#884). 가능하고 서버가 탈퇴 실행을 켰을 때만(`enabled: true`) 탈퇴 단계(`WithdrawalFlow`, #1935)로 가는 버튼이 보인다.
 */
export function WithdrawalPreview() {
  const t = useDictionary().account.withdrawal;
  const locale = useLocale();
  const titleId = useId();
  const titleRef = useRef<HTMLHeadingElement>(null);
  const [preview, setPreview] = useState<PreviewState>({ status: 'idle' });
  const [flow, setFlow] = useState<'closed' | 'open' | 'cancelled'>('closed');
  const [stopped, setStopped] = useState<'blocked' | 'disabled' | 'sessionChanged' | null>(null);

  const checkEligibility = async (trigger: HTMLButtonElement | null) => {
    if (preview.status === 'loading') return;
    setPreview({ status: 'loading' });
    try {
      const value = await apiFetch<unknown>(WITHDRAWAL_API, {
        method: 'GET',
        cache: 'no-store',
        headers: { 'Accept-Language': locale },
      });
      setPreview(readWithdrawalPreview(value) ?? { status: 'unavailable' });
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 401) {
        if (!trigger || document.activeElement === trigger) titleRef.current?.focus();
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
        <SignedOutNotice returnPath={PROFILE_PAGE} />
      ) : flow === 'open' ? (
        <WithdrawalFlow
          onCancel={() => setFlow('cancelled')}
          onBlocked={() => {
            setFlow('closed');
            setStopped('blocked');
            // 막는 사유는 탈퇴 응답에 없다 — 미리보기를 다시 읽어 보인다
            void checkEligibility(null);
          }}
          onStopped={(reason) => {
            setFlow('closed');
            setStopped(reason);
            setPreview({ status: 'idle' });
          }}
        />
      ) : (
        <>
          {stopped && <StopNotice key={stopped}>{t.run[stopped]}</StopNotice>}
          <Button
            type="button"
            variant="secondary"
            className="self-start aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
            onClick={(event) => {
              if (preview.status === 'loading') return;
              setFlow('closed');
              setStopped(null);
              void checkEligibility(event.currentTarget);
            }}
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
          {preview.status === 'eligible' && preview.enabled && (
            <Button
              className="self-start"
              // 단계를 취소하고 돌아오면 다시 나타난 이 버튼으로 초점을 돌려준다
              autoFocus={flow === 'cancelled'}
              onClick={() => {
                setStopped(null);
                setFlow('open');
              }}
            >
              {t.run.start}
            </Button>
          )}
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
