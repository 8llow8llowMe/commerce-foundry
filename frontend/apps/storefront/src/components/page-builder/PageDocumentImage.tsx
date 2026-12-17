'use client';

import { useCallback, useState } from 'react';
import { useDictionary } from '@/components/i18n/LocaleProvider';

/**
 * 게시 페이지 이미지 블록(#75). `src` 는 같은 출처 BFF 상대 경로다(`pageImageSrc`).
 * `next/image` 를 쓰지 않는다 — 최적화기가 BE 의 "현재 게시본 참조" 판정과 무관하게 사본을 보관해 회수 목표(5분)를 깬다.
 * `alt` 가 null 이면 장식 이미지다(`alt=""`). 읽지 못하면 의미 있는 이미지는 대체 텍스트와 실패 안내를, 장식 이미지는 빈 칸을 남긴다.
 */
export function PageDocumentImage({
  src,
  alt,
  eager,
}: {
  src: string;
  alt: string | null;
  /** 문서 순서의 첫 이미지만 true — 나머지는 lazy(익명 동시 읽기 포화를 피한다) */
  eager: boolean;
}) {
  // 주소가 바뀌면 실패 상태를 버리고 다시 시도한다.
  return <ImageWithFallback key={src} src={src} alt={alt} eager={eager} />;
}

function ImageWithFallback({
  src,
  alt,
  eager,
}: {
  src: string;
  alt: string | null;
  eager: boolean;
}) {
  const { imageUnavailable } = useDictionary().pageDocument;
  const [failed, setFailed] = useState(false);
  const imageRef = useCallback((image: HTMLImageElement | null) => {
    // 수화 전에 받은 오류는 다시 전달되지 않으므로 DOM에 붙을 때도 확인한다.
    if (image?.complete && image.naturalWidth === 0) setFailed(true);
  }, []);

  return (
    <div data-page-image={failed ? 'unavailable' : ''}>
      {!failed && (
        // 최적화기 사본이 회수 목표(5분)를 깨므로 next/image 를 쓰지 않는다(위 주석)
        // eslint-disable-next-line @next/next/no-img-element
        <img
          ref={imageRef}
          src={src}
          alt={alt ?? ''}
          loading={eager ? 'eager' : 'lazy'}
          fetchPriority={eager ? 'high' : undefined}
          decoding="async"
          onError={() => setFailed(true)}
          className="block h-auto w-full"
        />
      )}
      {alt !== null && (
        <p
          role="status"
          tabIndex={failed ? 0 : undefined}
          className={
            failed
              ? 'flex flex-col items-center justify-center gap-1 bg-muted px-2 py-6 text-center text-xs wrap-anywhere text-muted-fg'
              : 'sr-only'
          }
        >
          {failed && (
            <>
              <span>{alt}</span>
              <span>{imageUnavailable}</span>
            </>
          )}
        </p>
      )}
    </div>
  );
}
