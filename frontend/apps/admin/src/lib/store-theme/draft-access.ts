import { cookies } from 'next/headers';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { authCookies } from '@/lib/auth-cookies';

/** SETTINGS_MANAGE 기준으로 UI를 표시한다. 실제 쓰기 권한은 서버에서 확인한다. */
export async function themeDraftSaveAccess(enabled: boolean): Promise<boolean> {
  if (!enabled) return false;
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return role === 'ADMIN' || role === 'OWNER';
}
