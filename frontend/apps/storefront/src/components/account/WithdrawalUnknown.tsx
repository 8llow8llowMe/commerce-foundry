'use client';

import { Button } from '@cf/ui';
import { useState } from 'react';
import { ResetPanel } from '@/components/auth/PasswordResetPanels';
import { useDictionary } from '@/components/i18n/LocaleProvider';
import { useSessionExit } from '@/lib/auth/use-session-exit';
import { WITHDRAWAL_LOGIN_PATH } from '@/lib/auth/withdrawal';

/** 탈퇴했는지 모를 때(#1935). 성공 · 실패를 말하지 않고, 다시 보내는 대신 다시 로그인해 확인하게 한다 */
export function WithdrawalUnknown() {
  const t = useDictionary().account.withdrawal.run;
  const { logoutAndLeave } = useSessionExit();
  const [leaving, setLeaving] = useState(false);
  return (
    <ResetPanel
      role="alert"
      title={t.unknownTitle}
      focus
      message={t.unknown.map((line) => (
        <p key={line} className="break-keep">
          {line}
        </p>
      ))}
    >
      <Button
        disabled={leaving}
        onClick={() => {
          setLeaving(true);
          void logoutAndLeave(WITHDRAWAL_LOGIN_PATH);
        }}
        className="h-12 w-full"
      >
        {leaving ? t.moving : t.checkAgain}
      </Button>
    </ResetPanel>
  );
}
