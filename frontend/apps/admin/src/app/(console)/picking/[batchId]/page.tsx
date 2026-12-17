import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { PickingWorkbench } from '@/components/picking/PickingWorkbench';
import { authCookies } from '@/lib/auth-cookies';
import { canManageFulfillment } from '@/lib/auth/permissions';
import { operatorRoleOfToken } from '@/lib/auth/session-member';

export const metadata: Metadata = { title: '출고 작업대' };

/**
 * 출고 묶음의 피킹 목록 · 포장 검수(#364). 검수 응답으로 화면을 바로 바꿔 그려서 클라이언트에서 읽는다.
 * 묶음이 바뀌면 `key` 로 작업대를 새로 시작한다(입력 · 안내 · 담긴 묶음을 다른 묶음에 남기지 않는다).
 * 묶음 닫기(#742, `FULFILLMENT_MANAGE`) 버튼을 거를 역할은 서버에서 access 쿠키의 `role` claim 만 읽어 넘긴다 — 토큰은 브라우저로 보내지 않는다.
 */
export default async function PickingBatchPage({ params }: PageProps<'/picking/[batchId]'>) {
  const { batchId } = await params;
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return <PickingWorkbench key={batchId} batchId={batchId} canClose={canManageFulfillment(role)} />;
}
