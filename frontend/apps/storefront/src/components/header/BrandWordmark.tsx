'use client';

import { useState } from 'react';
import type { BrandImage } from '@/lib/store-brand-assets';

export type BrandWordmarkProps = {
  /** 텍스트 워드마크 · 로고 대체 텍스트가 비었을 때의 이름 */
  brandName: string;
  /** 게시한 헤더 로고. 없으면 텍스트 워드마크 */
  logo: BrandImage | null;
};

/**
 * 헤더 가운데 워드마크(#601). 게시한 로고가 있으면 이미지, 없거나 이미지를 읽지 못하면 텍스트 워드마크다.
 * 로드 실패 폴백 때문에 이 칸만 클라이언트 컴포넌트다. hydration 전에 이미 실패한 이미지는 onError 가 오지 않으므로
 * 붙는 순간 `complete && naturalWidth === 0` 으로 한 번 더 본다.
 * 크기는 CSS 높이로 고정한다(모바일 32px · PC 40px, 폭은 비율대로 · 상한 있음) — 어드민 미리보기(`BrandHeaderPreview`)와 같은 값이다.
 * next/image 를 쓰지 않는다 — 주소가 게시 버전마다 바뀌는 같은 origin BFF 경로이고 최적화할 원본이 아니다.
 */
export function BrandWordmark({ brandName, logo }: BrandWordmarkProps) {
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  if (!logo || failedUrl === logo.url) return <>{brandName}</>;
  const fail = () => setFailedUrl(logo.url);
  return (
    // eslint-disable-next-line @next/next/no-img-element
    <img
      src={logo.url}
      alt={logo.altText || brandName}
      ref={(image) => {
        if (image && image.complete && image.naturalWidth === 0) fail();
      }}
      onError={fail}
      className="block h-8 w-auto max-w-[45vw] object-contain lg:h-10 lg:max-w-80"
    />
  );
}
