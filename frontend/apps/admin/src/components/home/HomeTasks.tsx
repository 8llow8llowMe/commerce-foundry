import { cookies } from 'next/headers';
import { authCookies } from '@/lib/auth-cookies';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { loadHomeTasks } from '@/lib/home/tasks';
import { serverFetch } from '@/lib/server-api';
import { HomeTaskCards } from './HomeTaskCards';

export async function HomeTasks() {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  const tasks = await loadHomeTasks(role, serverFetch);
  return <HomeTaskCards tasks={tasks} checkedAt={new Date()} />;
}
