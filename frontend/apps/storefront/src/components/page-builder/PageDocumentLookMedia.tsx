'use client';

import type { HomeMediaSlot } from '@cf/ui';
import { useCallback, useState } from 'react';
import { MediaFrame } from '@/components/home/MediaFrame';
import { useDictionary } from '@/components/i18n/LocaleProvider';

const LOOK_FRAME = 'aspect-[3/4]';

export function PageDocumentLookMedia({ slot }: { slot: HomeMediaSlot }) {
  const image = slot.image;
  return image ? (
    <LookImage key={JSON.stringify([image.src, image.mobileSrc])} slot={slot} alt={image.alt} />
  ) : (
    <MediaFrame slot={slot} className={LOOK_FRAME} />
  );
}

function LookImage({ slot, alt }: { slot: HomeMediaSlot; alt: string }) {
  const { imageUnavailable } = useDictionary().pageDocument;
  const [failed, setFailed] = useState(false);
  const imageRef = useCallback((image: HTMLImageElement | null) => {
    // 수화 전에 받은 오류는 다시 전달되지 않으므로 DOM에 붙을 때도 확인한다.
    if (image?.complete && image.naturalWidth === 0) setFailed(true);
  }, []);

  return (
    <div className="relative">
      <MediaFrame
        slot={failed ? { image: null, placeholder: '' } : slot}
        className={LOOK_FRAME}
        imageEvents={{ ref: imageRef, onError: () => setFailed(true) }}
      />
      <p
        role="status"
        tabIndex={failed ? 0 : undefined}
        className={
          failed
            ? 'absolute inset-0 flex flex-col items-center justify-center-safe gap-1 overflow-auto px-1 text-center text-xs wrap-anywhere text-muted-fg'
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
    </div>
  );
}
