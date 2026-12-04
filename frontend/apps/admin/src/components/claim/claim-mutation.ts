import { createContext, useContext, useRef, useState } from 'react';

/** 한 상세의 쓰기와 결과 확인에 필요한 재조회를 함께 잠근다. */
export function useClaimMutationLock() {
  const locked = useRef(false);
  const [busy, setBusy] = useState(false);

  return {
    busy,
    isLocked: () => locked.current,
    start() {
      if (locked.current) return false;
      locked.current = true;
      setBusy(true);
      return true;
    },
    finish() {
      locked.current = false;
      setBusy(false);
    },
  };
}

export const ClaimMutationContext = createContext<ReturnType<typeof useClaimMutationLock> | null>(
  null,
);

export function useClaimMutation() {
  const shared = useContext(ClaimMutationContext);
  const local = useClaimMutationLock();
  return shared ?? local;
}
