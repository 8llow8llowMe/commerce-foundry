'use client';

import { useSyncExternalStore } from 'react';
import { useSignedIn } from '@/components/auth/SessionProvider';
import {
  cartMergedCount,
  serverCartMergedCount,
  subscribeCartMerged,
} from '@/lib/cart/merge-signal';
import { GuestCart } from './GuestCart';
import { MemberCart } from './MemberCart';

/**
 * 로그인 상태면 회원 장바구니, 아니면 로컬 장바구니. 로그인 직후 병합이 끝나면 회원 장바구니를 다시 읽는다.
 * 병합 완료 횟수는 공유 상태라 이 화면이 뜨기 전에 끝난 병합도 놓치지 않는다(#876).
 * `freeShipping` 은 배송비 정책의 무료배송 기준 안내 문구다(없으면 null).
 */
export function CartView({ freeShipping }: { freeShipping: string | null }) {
  const signedIn = useSignedIn();
  const mergedCount = useSyncExternalStore(
    subscribeCartMerged,
    cartMergedCount,
    serverCartMergedCount,
  );

  return signedIn ? (
    <MemberCart refreshKey={mergedCount} freeShipping={freeShipping} />
  ) : (
    <GuestCart freeShipping={freeShipping} />
  );
}
