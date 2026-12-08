'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import { useEffect, useState } from 'react';
import { useDictionary } from '@/components/i18n/LocaleProvider';
import { withSupportRequest } from '@/lib/support';

type Guide = { kind: 'loading' | 'empty' | 'unavailable' } | { kind: 'published'; text: string };

export function SupportExchangeGuide({ locale }: { locale: Locale }) {
  const { support, customerCare } = useDictionary();
  const [guide, setGuide] = useState<Guide>({ kind: 'loading' });

  useEffect(() => {
    const controller = new AbortController();
    const query = new URLSearchParams({ locale });
    void withSupportRequest(
      controller.signal,
      (signal) =>
        apiFetch<unknown>(`/api/v1/store/customer-care-guides?${query}`, {
          cache: 'no-store',
          signal,
        }),
      3000,
    ).then(
      (body) => {
        if (controller.signal.aborted) return;
        if (typeof body !== 'object' || body === null) {
          setGuide({ kind: 'unavailable' });
          return;
        }
        const {
          locale: publishedLocale,
          publishedAt,
          exchangeReturnText,
        } = body as Record<string, unknown>;
        if (
          publishedLocale !== locale ||
          typeof publishedAt !== 'string' ||
          !publishedAt.trim() ||
          (exchangeReturnText != null && typeof exchangeReturnText !== 'string')
        ) {
          setGuide({ kind: 'unavailable' });
          return;
        }
        setGuide(
          exchangeReturnText?.trim()
            ? { kind: 'published', text: exchangeReturnText }
            : { kind: 'empty' },
        );
      },
      (cause: unknown) => {
        if (controller.signal.aborted) return;
        setGuide({
          kind:
            cause instanceof ApiError &&
            cause.kind === 'notFound' &&
            cause.code === 'CUSTOMER_CARE_GUIDE_001'
              ? 'empty'
              : 'unavailable',
        });
      },
    );
    return () => controller.abort();
  }, [locale]);

  const text =
    guide.kind === 'loading'
      ? support.exchangeGuideLoading
      : guide.kind === 'empty'
        ? customerCare.guideEmpty
        : guide.kind === 'unavailable'
          ? customerCare.guideUnavailable
          : support.exchangeGuideReady;
  return (
    <>
      <p role="status" className={guide.kind === 'published' ? 'sr-only' : undefined}>
        {text}
      </p>
      {guide.kind === 'published' && (
        <div
          role="region"
          aria-label={customerCare.exchangeReturnHeading}
          tabIndex={0}
          className="max-h-[min(8rem,25dvh)] overflow-y-auto focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primary"
        >
          <p className="wrap-anywhere whitespace-pre-wrap">{guide.text}</p>
        </div>
      )}
    </>
  );
}
