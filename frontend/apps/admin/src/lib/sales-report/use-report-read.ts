'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { useEffect, useState } from 'react';
import { accessDeniedOf, type AccessDenied } from '@/lib/api-errors';

type ReadState =
  | { kind: 'ready'; data: unknown }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'notFound' }
  | { kind: 'failed' };

export function useReportRead(path: string) {
  const [request, setRequest] = useState(0);
  const [loaded, setLoaded] = useState<{ path: string; request: number; state: ReadState } | null>(
    null,
  );

  useEffect(() => {
    const controller = new AbortController();
    const save = (state: ReadState) => {
      if (!controller.signal.aborted) setLoaded({ path, request, state });
    };
    apiFetch<unknown>(path, { signal: controller.signal, cache: 'no-store' }).then(
      (data) => save({ kind: 'ready', data }),
      (cause: unknown) => {
        const denied = accessDeniedOf(cause);
        if (denied) save({ kind: 'denied', denied });
        else if (cause instanceof ApiError && cause.kind === 'notFound') save({ kind: 'notFound' });
        else save({ kind: 'failed' });
      },
    );
    return () => controller.abort();
  }, [path, request]);

  return {
    state: loaded?.path === path && loaded.request === request ? loaded.state : null,
    reload: () => setRequest((value) => value + 1),
  };
}
