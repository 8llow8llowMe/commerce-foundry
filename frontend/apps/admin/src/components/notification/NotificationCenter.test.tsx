// @vitest-environment jsdom

import type { EventStreamOptions } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { NotificationItem } from '@/lib/notification/types';
import { onHandoffReceived, type HandoffReceived } from '@/lib/support/handoff-events';
import { NotificationCenter } from './NotificationCenter';

const { apiFetch, readEventStream } = vi.hoisted(() => ({
  apiFetch: vi.fn(),
  readEventStream: vi.fn(),
}));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
  readEventStream,
}));
vi.mock('next/link', () => ({
  default: (props: ComponentProps<'a'>) => <a {...props} />,
}));

const meta = (code: string) => ({ code, name: code, description: '' });

function item(id: string, kind: string, linkPath: string): NotificationItem {
  return {
    notificationId: id,
    kind: meta(kind),
    severity: meta('WARNING'),
    title: `알림 ${id}`,
    linkPath,
    read: false,
    createdAt: '2026-12-01T00:00:00Z',
  };
}

describe('NotificationCenter — 상담 이관 알림 연결(#473)', () => {
  let target: HTMLElement;
  let root: Root;
  let stream: EventStreamOptions | undefined;

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    stream = undefined;
    apiFetch.mockReset();
    apiFetch.mockImplementation(async (path: string) =>
      path.endsWith('/unread-count')
        ? { count: 0 }
        : { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 },
    );
    readEventStream.mockReset();
    readEventStream.mockImplementation(
      (_path: string, options: EventStreamOptions) =>
        new Promise<void>((resolve) => {
          stream = options;
          options.signal.addEventListener('abort', () => resolve());
        }),
    );
    target = document.createElement('div');
    document.body.append(target);
    root = createRoot(target);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    target.remove();
    vi.unstubAllGlobals();
  });

  it('스트림으로 온 CS_HANDOFF 알림만 상담 아이디와 함께 창 이벤트로 알린다', async () => {
    const received: HandoffReceived[] = [];
    const stop = onHandoffReceived((event) => received.push(event));
    try {
      await act(async () => root.render(<NotificationCenter />));
      expect(stream).toBeDefined();
      await act(async () => stream!.onOpen?.());

      const emit = (value: NotificationItem) =>
        act(async () =>
          stream!.onEvent({ event: 'notification', data: JSON.stringify(value), id: null }),
        );
      await emit(item('1', 'JOB_FAILED', '/admin/jobs/1'));
      expect(received).toEqual([]);

      await emit(item('2', 'CS_HANDOFF', '/admin/support/conversations/42'));
      expect(received).toEqual([{ conversationIds: ['42'] }]);

      // 같은 알림이 다시 와도 다시 알리지 않는다
      await emit(item('2', 'CS_HANDOFF', '/admin/support/conversations/42'));
      expect(received).toHaveLength(1);
    } finally {
      stop();
    }
  });
});
