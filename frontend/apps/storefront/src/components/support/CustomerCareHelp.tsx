'use client';

import { TextField } from '@cf/ui';
import { useEffect, useId, useState, type ReactNode } from 'react';
import type { CustomerCareGuideLoad } from '@/lib/customer-care-guide';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { SupportEntry } from './SupportEntry';

const deliveryPeriodId = 'delivery-period';
const exchangeReturnId = 'exchange-return';
const searchable = (value: string) => value.normalize('NFC').toLowerCase();

export function CustomerCareHelp({
  guide,
  labels,
  support,
  children,
}: {
  guide: CustomerCareGuideLoad;
  labels: Dictionary['customerCare'];
  support?: { returnPath: string; contactId: string };
  children: ReactNode;
}) {
  const headingId = useId();
  const [query, setQuery] = useState('');

  useEffect(() => {
    // Next scrolls to the fragment after sign-in. Put keyboard focus at the same published guide.
    const id = window.location.hash.slice(1);
    if (id === deliveryPeriodId || id === exchangeReturnId) {
      document.getElementById(id)?.focus({ preventScroll: true });
    }
  }, []);

  const term = searchable(query.trim());
  const items =
    guide.kind === 'published'
      ? [
          {
            id: deliveryPeriodId,
            heading: labels.deliveryPeriodHeading,
            text: guide.deliveryPeriodText,
          },
          {
            id: exchangeReturnId,
            heading: labels.exchangeReturnHeading,
            text: guide.exchangeReturnText,
          },
        ].filter(({ text }) => text !== null)
      : [];
  const matches = term
    ? items.filter(
        ({ heading, text }) =>
          searchable(heading).includes(term) || (text !== null && searchable(text).includes(term)),
      )
    : items;

  return (
    <section aria-labelledby={headingId} className="mt-10">
      <h2 id={headingId} className="font-display text-2xl">
        {labels.guideHeading}
      </h2>
      {guide.kind === 'unavailable' ? (
        <p className="mt-3 text-sm">{labels.guideUnavailable}</p>
      ) : items.length === 0 ? (
        <p className="mt-3 text-sm">{labels.guideEmpty}</p>
      ) : (
        <>
          <TextField
            type="search"
            label={labels.guideSearch}
            value={query}
            maxLength={200}
            onChange={(event) => setQuery(event.currentTarget.value)}
            className="mt-4 w-full max-w-md"
          />
          <p role="status" className="mt-3 text-sm">
            {term &&
              (matches.length
                ? labels.guideMatches.replace('{count}', String(matches.length))
                : labels.guideNoMatches)}
          </p>
          {matches.length > 0 && (
            <ul className="mt-3 flex flex-wrap gap-x-6 gap-y-2 text-sm">
              {matches.map(({ id, heading }) => (
                <li key={id}>
                  <a href={`#${id}`} className="underline underline-offset-4">
                    {heading}
                  </a>
                </li>
              ))}
            </ul>
          )}
          {matches.map(({ id, heading, text }) => (
            <section key={id} className="mt-6" aria-labelledby={id}>
              <h3 id={id} tabIndex={-1} className="scroll-mt-28 font-display text-xl">
                {heading}
              </h3>
              <p className="mt-3 text-sm leading-relaxed wrap-anywhere whitespace-pre-wrap">
                {text}
              </p>
              {support && (
                <div className="mt-2 text-sm">
                  <SupportEntry
                    returnPath={support.returnPath + '#' + id}
                    contactId={support.contactId}
                    guide={heading}
                  />
                </div>
              )}
            </section>
          ))}
        </>
      )}
      <div className="mt-6 flex flex-wrap items-center gap-4 text-sm">{children}</div>
    </section>
  );
}
