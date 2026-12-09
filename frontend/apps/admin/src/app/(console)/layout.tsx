import { open } from 'node:fs/promises';
import { join } from 'node:path';
import { cookies } from 'next/headers';
import type { ReactNode } from 'react';
import { AdminShell } from '@/components/AdminShell';
import { authCookies } from '@/lib/auth-cookies';
import { operatorRoleOfToken } from '@/lib/auth/session-member';

const QUICK_REFERENCE_HREF = '/manuals/admin-quick-reference-ko.pdf';

async function publishedQuickReferenceHref() {
  try {
    // Next standalone에서 정적 URL과 같은 앱의 public 파일을 확인한다.
    const file = await open(join(process.cwd(), 'public', QUICK_REFERENCE_HREF), 'r');
    try {
      if (!(await file.stat()).isFile()) return null;
      const header = Buffer.alloc(5);
      await file.read(header);
      return header.toString('ascii') === '%PDF-' ? QUICK_REFERENCE_HREF : null;
    } finally {
      await file.close();
    }
  } catch {
    return null;
  }
}

/**
 * 콘솔 화면은 모두 같은 화면 틀을 쓴다. 로그인 화면(`app/login`)은 이 그룹 밖이다.
 * 운영자 역할은 서버에서 access 쿠키의 `role` claim 만 읽어 넘긴다(#237) — 토큰은 브라우저로 보내지 않는다.
 */
export default async function ConsoleLayout({ children }: { children: ReactNode }) {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  const quickReferenceHref = role ? await publishedQuickReferenceHref() : null;
  return (
    <AdminShell role={role} quickReferenceHref={quickReferenceHref}>
      {children}
    </AdminShell>
  );
}
