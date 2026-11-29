'use client';

import { useEffect } from 'react';
import { SANITIZED_PARAM } from '@/lib/product/create';

export const SANITIZED_MESSAGE =
  '상세 설명에서 허용되지 않은 태그 · 주소를 정리해 저장했습니다. 아래 상세 설명이 저장된 내용입니다.';
export const SANITIZED_BLOCKS_MESSAGE =
  '상세 콘텐츠 본문에서 허용되지 않은 태그 · 주소를 정리해 저장했습니다. 저장된 내용은 상세 콘텐츠 수정 화면에서 확인할 수 있습니다.';

/**
 * 등록 · 수정 직후 본문이 정제됐다는 안내 — 상세 설명(`descriptionHtmlSanitized`, `?sanitized=1`) 또는
 * 상세 콘텐츠(`sanitized`, `?sanitized=blocks`, #826). 주소의 표시는 보자마자 지운다 —
 * 새로 고침 · 링크 공유에 다시 뜨지 않게(한 번만). 안내는 이 화면에 머무는 동안 남는다.
 */
export function SanitizedNotice({ kind = 'description' }: { kind?: 'description' | 'blocks' }) {
  useEffect(() => {
    const url = new URL(window.location.href);
    if (!url.searchParams.has(SANITIZED_PARAM)) return;
    url.searchParams.delete(SANITIZED_PARAM);
    window.history.replaceState(null, '', `${url.pathname}${url.search}${url.hash}`);
  }, []);

  return (
    <p role="status" className="max-w-5xl rounded-md bg-muted px-4 py-3 text-sm">
      {kind === 'blocks' ? SANITIZED_BLOCKS_MESSAGE : SANITIZED_MESSAGE}
    </p>
  );
}
