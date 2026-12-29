'use client';

import type { FocusEvent, ReactNode } from 'react';

export function revealFocusedPick({
  currentTarget: list,
  target: card,
}: FocusEvent<HTMLUListElement>) {
  if (!(card instanceof HTMLAnchorElement) || !card.matches(':focus-visible')) return;
  if (list.scrollWidth <= list.clientWidth) return;

  const viewport = list.getBoundingClientRect();
  const bounds = card.getBoundingClientRect();
  if (bounds.left >= viewport.left && bounds.right <= viewport.right) return;

  // 스냅 시작점으로 이동한다. 세로 페이지 스크롤과 터치 탐색은 브라우저가 관리한다.
  list.scrollTo({ left: list.scrollLeft + bounds.left - viewport.left, behavior: 'instant' });
}

export function ProductPickList({
  children,
  className,
}: {
  children: ReactNode;
  className: string;
}) {
  return (
    <ul data-reveal="media" className={className} onFocus={revealFocusedPick}>
      {children}
    </ul>
  );
}
