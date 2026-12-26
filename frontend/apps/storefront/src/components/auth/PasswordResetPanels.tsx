'use client';

import { useEffect, useId, useRef, type ReactNode } from 'react';
import { useDictionary } from '@/components/i18n/LocaleProvider';
import { Link } from '@/components/i18n/Link';
import { PASSWORD_RESET_REQUEST_PAGE } from '@/lib/auth/password-reset';

const TEXT_LINK = 'text-sm text-muted-fg underline underline-offset-4';
const PRIMARY_LINK =
  'inline-flex h-12 w-full items-center justify-center rounded-md bg-primary px-4 text-sm font-medium text-primary-fg';

/**
 * 비밀번호 재설정(#1880)의 폼이 아닌 상태 하나. 문구는 role 로 읽히고(완료 · 접수는 status, 실패는 alert),
 * 버튼을 누른 결과로 폼이 사라졌으면(`focus`) 제목으로 초점을 옮긴다 — 초점이 문서 맨 위로 떨어지지 않게.
 * 초점이 간 제목과 함께 읽히도록 본문을 제목의 설명으로 잇는다. 간편 로그인 연결 해제의 '결과를 모름' 도 쓴다(#1896).
 */
export function ResetPanel({
  role,
  title,
  focus,
  message,
  children,
}: {
  role: 'status' | 'alert';
  title: string;
  focus: boolean;
  message: ReactNode;
  children: ReactNode;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  const messageId = useId();
  useEffect(() => {
    if (focus) heading.current?.focus();
  }, [focus]);
  return (
    <div className="flex flex-col gap-8">
      <div className="flex flex-col gap-3">
        <h2
          ref={heading}
          tabIndex={-1}
          aria-describedby={messageId}
          className="scroll-mt-32 text-lg font-medium outline-none"
        >
          {title}
        </h2>
        <div id={messageId} role={role} className="flex flex-col gap-3 text-sm">
          {message}
        </div>
      </div>
      <div className="flex flex-col items-center gap-5">{children}</div>
    </div>
  );
}

export function PanelLink({
  href,
  primary = false,
  children,
}: {
  href: string;
  primary?: boolean;
  children: ReactNode;
}) {
  return (
    <Link href={href} className={primary ? PRIMARY_LINK : TEXT_LINK}>
      {children}
    </Link>
  );
}

/** 새 링크가 필요한 상태 공통 — 메일을 다시 요청하는 길 */
export function RequestNewLink({ primary = true }: { primary?: boolean }) {
  const t = useDictionary().auth.passwordReset;
  return (
    <PanelLink href={PASSWORD_RESET_REQUEST_PAGE} primary={primary}>
      {t.requestNew}
    </PanelLink>
  );
}

/** 기능이 꺼져 있다(503 AUTH_068). 고객센터를 열 수 있을 때만(`customerCareHref`) 문의를 안내한다 */
export function ResetDisabled({ customerCareHref }: { customerCareHref?: string }) {
  const t = useDictionary().auth.passwordReset;
  return (
    <ResetPanel
      role="alert"
      title={t.disabledTitle}
      focus
      message={<p>{customerCareHref ? t.disabledCare : t.disabled}</p>}
    >
      {customerCareHref && (
        <PanelLink href={customerCareHref} primary>
          {t.customerCare}
        </PanelLink>
      )}
      <PanelLink href="/login">{t.backToLogin}</PanelLink>
    </ResetPanel>
  );
}
