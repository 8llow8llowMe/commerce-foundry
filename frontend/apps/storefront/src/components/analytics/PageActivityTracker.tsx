'use client';

import { usePathname } from 'next/navigation';
import { useEffect, useRef } from 'react';
import type { AttributionCatalogue } from '@/lib/analytics/attribution';
import { isConsentGranted, subscribeConsent } from '@/lib/analytics/consent';
import { sendPageActivity, visitPageFor, type VisitPage } from '@/lib/analytics/page-activity';
import { scheduleIdle } from '@/lib/analytics/product-view';
import { useConsentState } from './use-consent';

type Visit = {
  pathname: string;
  page: VisitPage;
  sent: boolean;
  startedAt: number | null;
};

function canSend(): boolean {
  return isConsentGranted() && navigator.onLine && typeof fetch === 'function';
}

function finishDwell(visit: Visit) {
  const startedAt = visit.startedAt;
  visit.startedAt = null;
  if (startedAt === null || !canSend()) return;
  const seconds = Math.min(1800, Math.floor((performance.now() - startedAt) / 1000));
  if (seconds > 0) sendPageActivity({ type: 'DWELL', page: visit.page, seconds });
}

export function PageActivityTracker({ catalogue }: { catalogue?: AttributionCatalogue } = {}) {
  const consent = useConsentState()?.consent;
  return consent === 'granted' && isConsentGranted() ? (
    <ConsentedPageActivity catalogue={catalogue} />
  ) : null;
}

function ConsentedPageActivity({ catalogue }: { catalogue?: AttributionCatalogue }) {
  const pathname = usePathname();
  const active = useRef<Visit | null>(null);

  useEffect(() => {
    if (!isConsentGranted() || !pathname) {
      active.current = null;
      return;
    }

    const previous = active.current;
    if (previous && previous.pathname !== pathname) finishDwell(previous);

    const page = visitPageFor(pathname);
    if (!page) {
      active.current = null;
      return;
    }

    let visit =
      previous?.pathname === pathname ? previous : { pathname, page, sent: false, startedAt: null };
    active.current = visit;
    let cancelIdle: (() => void) | null = null;
    let idleRevision = 0;

    function cancelStart() {
      idleRevision += 1;
      cancelIdle?.();
      cancelIdle = null;
    }

    function onConsentChange() {
      if (!isConsentGranted()) {
        cancelStart();
        visit.startedAt = null;
        active.current = null;
        return;
      }
      if (active.current === null) {
        visit = { pathname, page: visit.page, sent: false, startedAt: null };
        active.current = visit;
      }
      start();
    }

    function canStart(): boolean {
      return active.current === visit && canSend() && document.visibilityState === 'visible';
    }

    function start() {
      if (cancelIdle || visit.sent || !canStart()) return;
      const revision = ++idleRevision;
      cancelIdle = scheduleIdle(() => {
        if (revision !== idleRevision) return;
        cancelIdle = null;
        if (visit.sent || !canStart()) return;
        visit.sent = true;
        visit.startedAt = performance.now();
        sendPageActivity({ type: 'PAGE_VIEW', page: visit.page }, catalogue);
      });
    }

    function leave() {
      cancelStart();
      finishDwell(visit);
    }

    function onVisibility() {
      if (document.visibilityState === 'hidden') leave();
      else start();
    }

    function onOffline() {
      cancelStart();
      visit.startedAt = null;
    }

    const unsubscribe = subscribeConsent(onConsentChange);
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('pagehide', leave);
    window.addEventListener('pageshow', start);
    window.addEventListener('offline', onOffline);
    window.addEventListener('online', start);
    start();
    return () => {
      // React의 개발용 effect 재실행은 화면 이탈이 아니다.
      cancelStart();
      unsubscribe();
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('pagehide', leave);
      window.removeEventListener('pageshow', start);
      window.removeEventListener('offline', onOffline);
      window.removeEventListener('online', start);
    };
  }, [pathname, catalogue]);

  return null;
}
