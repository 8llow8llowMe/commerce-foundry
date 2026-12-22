import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { notFound } from 'next/navigation';
import { authCookies } from '@/lib/auth-cookies';
import { canManageCatalog } from '@/lib/auth/permissions';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { multipartLabEnabled } from '@/lib/env';
import { MultipartUploadLab } from './MultipartUploadLab';

export const metadata: Metadata = { title: '멀티파트 업로드 검증' };

export default async function MultipartLabPage() {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  if (!multipartLabEnabled() || canManageCatalog(role) !== true) notFound();
  return <MultipartUploadLab />;
}
