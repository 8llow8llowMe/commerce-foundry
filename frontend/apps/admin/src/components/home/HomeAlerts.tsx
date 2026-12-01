import { cookies } from 'next/headers';
import { authCookies } from '@/lib/auth-cookies';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { loadHomeAlerts } from '@/lib/home/alerts';
import { serverFetch } from '@/lib/server-api';
import { HomeAlertList } from './HomeAlertList';

export async function HomeAlerts() {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return <HomeAlertList snapshot={await loadHomeAlerts(role, serverFetch)} />;
}
