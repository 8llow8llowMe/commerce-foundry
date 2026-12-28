'use client';

import { useEffect, useRef, useState } from 'react';
import { PanelLink } from '@/components/auth/PasswordResetPanels';
import { useDictionary } from '@/components/i18n/LocaleProvider';
import { markWithdrawalResult, recentWithdrawalResult } from '@/lib/auth/withdrawal';
import { WithdrawalUnknown } from './WithdrawalUnknown';

/**
 * 탈퇴 결과 안내(#1935). 방금 이 탭에서 탈퇴했고 지금 로그인돼 있지 않을 때만 완료라고 말한다.
 * 결과를 모르면 로그인 여부와 상관없이 그렇게 알린다. 주소만 열거나 새로 고쳤거나 떠났다 돌아오면 중립 안내다.
 */
export function WithdrawalComplete({ signedIn }: { signedIn: boolean }) {
  const t = useDictionary().account.withdrawal.complete;
  // 서버와 새로 연 화면에서는 언제나 null 이라 하이드레이션이 어긋나지 않는다
  const [result, setResult] = useState(recentWithdrawalResult);
  // 보는 사이 다시 로그인했다 — 나중에 로그아웃해도 완료로 돌아가지 않는다
  if (signedIn && result === 'withdrawn') setResult(null);
  const done = result === 'withdrawn' && !signedIn;
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    if (done) heading.current?.focus();
  }, [done]);
  // 결과는 이 화면에서 한 번만 알린다. 다른 계정으로 로그인했다가 뒤로 와도 남의 결과가 보이지 않게 떠날 때 지운다
  useEffect(() => () => markWithdrawalResult(null), []);

  return (
    <>
      <h1
        ref={heading}
        tabIndex={-1}
        className="scroll-mt-32 font-serif text-[1.75rem] leading-tight break-keep outline-none"
      >
        {done ? t.doneTitle : t.neutralTitle}
      </h1>
      {result === 'unknown' ? (
        <WithdrawalUnknown />
      ) : (
        <>
          <p className="text-sm break-keep">{done ? t.done : t.neutral}</p>
          <PanelLink href="/" primary>
            {t.home}
          </PanelLink>
        </>
      )}
    </>
  );
}
