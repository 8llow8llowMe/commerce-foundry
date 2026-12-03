import { cookies } from 'next/headers';
import { authCookies } from '@/lib/auth-cookies';
import { memberIdOfToken, operatorRoleOfToken } from '@/lib/auth/session-member';
import { preflightAccess } from './contract';

export async function getPreflightAccess() {
  const token = (await cookies()).get(authCookies.accessName)?.value;
  return preflightAccess(operatorRoleOfToken(token), memberIdOfToken(token));
}
