import { cookies } from 'next/headers';
import { authCookies } from '@/lib/auth-cookies';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { loadHomeMetrics } from '@/lib/home/metrics';
import { serverFetch } from '@/lib/server-api';
import { HomeMetricList } from './HomeMetricList';

export async function HomeMetrics() {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return <HomeMetricList metrics={await loadHomeMetrics(role, serverFetch)} />;
}
