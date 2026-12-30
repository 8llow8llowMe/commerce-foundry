'use client';

import { TextField } from '@cf/ui';
import {
  useEffect,
  useEffectEvent,
  useId,
  useRef,
  useState,
  type MouseEvent,
  type ReactNode,
} from 'react';
import type { CustomerCareGuideLoad } from '@/lib/customer-care-guide';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { SupportEntry } from './SupportEntry';

const deliveryPeriodId = 'delivery-period';
const exchangeReturnId = 'exchange-return';
const searchable = (value: string) => value.normalize('NFC').toLowerCase();

function guideIdFromHash(hash: string) {
  try {
    const id = decodeURIComponent(hash.slice(1));
    return id === deliveryPeriodId || id === exchangeReturnId ? id : null;
  } catch {
    return null;
  }
}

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
  const [fragmentGuide, setFragmentGuide] = useState<{ id: string } | null>(null);
  // 안내 링크를 누를 때 이미 처리한 해시. 뒤따라 오는 hashchange 가 다시 초점을 옮기지 않게 한다
  const openedId = useRef<string | null>(null);

  useEffect(() => {
    // Next scrolls to the fragment after sign-in. Put keyboard focus at the same published guide.
    const id = guideIdFromHash(window.location.hash);
    if (id) document.getElementById(id)?.focus({ preventScroll: true });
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
  const visibleItems = items.filter(
    (item) => item.id === fragmentGuide?.id || matches.includes(item),
  );

  const updateFragmentGuide = useEffectEvent(() => {
    const id = guideIdFromHash(window.location.hash);
    const opened = openedId.current;
    openedId.current = null;
    if (id && id === opened) return;
    if (id && items.some((item) => item.id === id)) {
      setFragmentGuide({ id });
      return;
    }

    // Clearing the temporary section here would remove any active element inside it.
    const currentSection =
      fragmentGuide && document.getElementById(fragmentGuide.id)?.parentElement;
    if (!currentSection?.contains(document.activeElement)) setFragmentGuide(null);
  });

  // hashchange 는 누른 뒤 늦게 온다. 그때 초점을 옮기면 그사이 검색창으로 간 고객의 초점을 빼앗으므로 바로 옮긴다.
  function openGuide(event: MouseEvent, id: string) {
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    // 해시가 그대로면 hashchange 가 오지 않는다. 남은 표시가 다음 뒤로 가기를 건너뛰지 않게 한다
    openedId.current = guideIdFromHash(window.location.hash) === id ? null : id;
    setFragmentGuide({ id });
  }

  useEffect(() => {
    const onHashChange = () => updateFragmentGuide();
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  useEffect(() => {
    if (!fragmentGuide) return;
    const heading = document.getElementById(fragmentGuide.id);
    heading?.focus({ preventScroll: true });
    heading?.scrollIntoView();
  }, [fragmentGuide]);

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
            onChange={(event) => {
              setQuery(event.currentTarget.value);
              setFragmentGuide(null);
            }}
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
                  <a
                    href={`#${id}`}
                    onClick={(event) => openGuide(event, id)}
                    className="underline underline-offset-4"
                  >
                    {heading}
                  </a>
                </li>
              ))}
            </ul>
          )}
          {visibleItems.map(({ id, heading, text }) => (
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
