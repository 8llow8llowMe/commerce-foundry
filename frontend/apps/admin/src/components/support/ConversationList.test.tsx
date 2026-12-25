// @vitest-environment jsdom

import { act, use, useState, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import ConversationsPage from '@/app/(console)/support/conversations/page';
import type { NotificationItem } from '@/lib/notification/types';
import type { ConversationSummary } from '@/lib/support/conversations';
import { announceHandoffs } from '@/lib/support/handoff-events';
import { HANDOFF_REFRESH_DELAY_MS } from './ConversationList';

const { push, replace } = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }));

vi.mock('next/link', () => ({
  default: ({
    onNavigate,
    ...props
  }: ComponentProps<'a'> & { onNavigate?: (event: { preventDefault(): void }) => void }) => (
    <a {...props} onClick={onNavigate ?? props.onClick} />
  ),
}));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push, replace }),
}));

const WAITING_PATH = '/api/v1/admin/support/conversations?status=WAITING_AGENT&page=0&size=20';
const AS_OF = '2026-12-01T01:00:00.000Z';
const AS_OF_ENCODED = encodeURIComponent(AS_OF);
const LATER = '2026-12-01T01:02:00.000Z';
const metadata = (code: string, name: string) => ({ code, name, description: '' });
const requestedAt = '2026-12-01T01:00:00Z';

function summary(
  id: string,
  handoffRequestedAt: string | null,
  status = metadata('WAITING_AGENT', '상담원 대기'),
): ConversationSummary {
  return {
    id,
    status,
    locale: metadata('KO', '한국어'),
    customerType: metadata('GUEST', '비회원'),
    memberId: null,
    assigneeMemberId: null,
    handoffReason: metadata('CUSTOMER_REQUEST', '고객 요청'),
    handoffRequestedAt,
    messageCount: 1,
  };
}

function page(
  contents: ConversationSummary[],
  pageNumber = 0,
  totalPages = 1,
  totalElements = contents.length,
) {
  return Response.json({
    dataHeader: { success: true },
    dataBody: { contents, page: pageNumber, size: 20, totalPages, totalElements },
  });
}

describe('상담 인박스 목록', () => {
  let target: HTMLElement;
  let root: Root;
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    fetchMock.mockReset();
    push.mockReset();
    replace.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    target = document.createElement('div');
    document.body.append(target);
    root = createRoot(target);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    target.remove();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  async function navigate(params: Record<string, string | string[]> = {}) {
    const screen = await ConversationsPage({
      params: Promise.resolve({}),
      searchParams: Promise.resolve(params),
    });
    await act(async () => root.render(screen));
  }

  function hrefFor(text: string) {
    return Array.from(target.querySelectorAll('a'))
      .find((link) => link.textContent === text)
      ?.getAttribute('href');
  }

  async function selectWait(value: string) {
    const select = target.querySelector('select')!;
    await act(async () => {
      select.value = value;
      select.dispatchEvent(new Event('change', { bubbles: true }));
    });
  }

  function filter(label: string) {
    return Array.from(target.querySelectorAll('label'))
      .find((candidate) => candidate.firstChild?.textContent === label)!
      .querySelector('select')!;
  }

  async function selectFilter(label: string, value: string) {
    const select = filter(label);
    await act(async () => {
      select.value = value;
      select.dispatchEvent(new Event('change', { bubbles: true }));
    });
  }

  async function refresh() {
    const button = Array.from(target.querySelectorAll('button')).find(
      (candidate) => candidate.textContent === '새로고침',
    )!;
    await act(async () => button.click());
  }

  async function navigateHref(href: string) {
    await navigate(Object.fromEntries(new URL(href, 'http://localhost').searchParams));
  }

  it('필터 URL의 초기 서버 렌더에서는 호스트 시간대에 따른 기준 시각을 표시하지 않는다', async () => {
    const screen = await ConversationsPage({
      params: Promise.resolve({}),
      searchParams: Promise.resolve({ wait: '15-plus', waitAsOf: AS_OF }),
    });

    expect(renderToStaticMarkup(screen)).not.toContain('조회 기준');
  });

  it('인박스 목록을 열면 지표 진입만 표시하고 지표 API는 미리 호출하지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(page([]));
    await navigate();
    expect(hrefFor('일별 지표')).toBe('/support/conversations/metrics');
    expect(target.querySelector('details')?.textContent).toContain('상담 상세 열기');
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([WAITING_PATH]);
  });

  it('이미 열린 대기 목록에서 새 이관 알림을 누르면 같은 서버 목록을 다시 조회한다', async () => {
    fetchMock.mockResolvedValueOnce(page([])).mockResolvedValueOnce(page([summary('42', null)]));

    await navigate({ status: 'WAITING_AGENT', page: '0', handoffNotice: '7' });
    expect(target.textContent).toContain('조건에 맞는 상담이 없습니다.');
    await navigate({ status: 'WAITING_AGENT', page: '0', handoffNotice: '8' });
    expect(target.querySelector('a[href="/support/conversations/42"]')).not.toBeNull();
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([WAITING_PATH, WAITING_PATH]);
    expect(fetchMock).toHaveBeenLastCalledWith(
      WAITING_PATH,
      expect.objectContaining({ credentials: 'same-origin', cache: 'no-store' }),
    );
  });

  it('서버 이관 시각을 보이며 대기 경과만 다시 계산하고 목록은 호출하지 않는다', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-01T01:00:30Z'));
    fetchMock.mockResolvedValue(
      page([
        summary('1', requestedAt),
        summary('2', '2026-12-01T01:02:00Z'),
        summary('3', null),
        summary('4', 'not-a-date'),
      ]),
    );

    await navigate();
    const rows = target.querySelectorAll('tbody tr');
    expect(rows[0]?.querySelector('time')?.dateTime).toBe(requestedAt);
    expect(rows[0]?.textContent).toContain('1분 미만 대기');
    expect(rows[1]?.textContent).toContain('1분 미만 대기');
    expect(rows[2]?.querySelector('time')).toBeNull();
    expect(rows[3]?.querySelector('time')).toBeNull();
    expect(rows[2]?.textContent).toContain('—');
    expect(rows[3]?.textContent).toContain('—');

    await act(async () => vi.advanceTimersByTimeAsync(30_000));
    expect(rows[0]?.textContent).toContain('1분 대기');
    expect(rows[1]?.textContent).toContain('1분 미만 대기');
    expect(fetchMock).toHaveBeenCalledOnce();
  });

  it('대기 범위 선택은 첫 페이지로 이동하고 페이지 링크에 같은 시각과 서버 집계를 유지한다', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(AS_OF));
    fetchMock
      .mockResolvedValueOnce(page([], 2))
      .mockResolvedValueOnce(
        page(
          [summary('10', '2026-12-01T00:46:00Z'), summary('2', '2026-12-01T00:55:00Z')],
          0,
          3,
          42,
        ),
      )
      .mockResolvedValueOnce(page([summary('8', '2026-12-01T00:55:00Z')], 1, 3, 42));

    await navigate({ page: '2' });
    await selectWait('5-to-15');
    const first = `/support/conversations?status=WAITING_AGENT&page=0&wait=5-to-15&waitAsOf=${AS_OF_ENCODED}`;
    expect(push).toHaveBeenCalledWith(first);

    await navigateHref(first);
    expect(target.querySelector('select')?.value).toBe('5-to-15');
    expect(target.textContent).toContain('조회 기준');
    expect(target.querySelector('time')?.dateTime).toBe(AS_OF);
    expect(target.textContent).toContain('42건');
    expect(Array.from(target.querySelectorAll('tbody th')).map((cell) => cell.textContent)).toEqual(
      ['#10', '#2'],
    );
    const next = hrefFor('다음')!;
    expect(next).toBe(first.replace('page=0', 'page=1'));
    expect(hrefFor('상담 진행')).toBe('/support/conversations?status=HUMAN_ACTIVE&page=0');

    vi.setSystemTime(new Date(LATER));
    await navigateHref(next);
    expect(hrefFor('이전')).toBe(first);
    expect(target.querySelector('time')?.dateTime).toBe(AS_OF);
    expect(fetchMock.mock.calls.slice(1).map(([url]) => url)).toEqual([
      `${WAITING_PATH}&waitMinMinutes=5&waitMaxMinutes=15&waitAsOf=${AS_OF_ENCODED}`,
      `${WAITING_PATH.replace('page=0', 'page=1')}&waitMinMinutes=5&waitMaxMinutes=15&waitAsOf=${AS_OF_ENCODED}`,
    ]);
  });

  it('빈 후속 페이지 링크는 기준을 유지하고 새로고침은 새 기준의 첫 페이지로 이동한다', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(LATER));
    fetchMock.mockResolvedValueOnce(page([], 2, 1)).mockResolvedValueOnce(page([]));

    await navigate({ wait: '15-plus', waitAsOf: AS_OF, page: '2' });
    expect(target.textContent).toContain('이 페이지에는 상담이 없습니다.');
    expect(hrefFor('첫 페이지로')).toBe(
      `/support/conversations?status=WAITING_AGENT&page=0&wait=15-plus&waitAsOf=${AS_OF_ENCODED}`,
    );
    await refresh();
    const next = `/support/conversations?status=WAITING_AGENT&page=0&wait=15-plus&waitAsOf=${encodeURIComponent(LATER)}`;
    expect(replace).toHaveBeenCalledWith(next);

    await navigateHref(next);
    expect(target.textContent).toContain('선택한 대기 시간에 해당하는 상담이 없습니다.');
    await selectWait('');
    expect(push).toHaveBeenCalledWith('/support/conversations?status=WAITING_AGENT&page=0');
  });

  it('필터 화면에서 이관 알림을 열면 전체 대기 큐를 조회하고 기존 새로고침을 유지한다', async () => {
    fetchMock
      .mockResolvedValueOnce(page([]))
      .mockResolvedValueOnce(page([]))
      .mockResolvedValueOnce(page([summary('42', null)]));

    await navigate({ wait: 'under-5', waitAsOf: AS_OF });
    await navigate({ status: 'WAITING_AGENT', handoffNotice: '8' });
    expect(target.querySelector('select')?.value).toBe('');
    expect(target.textContent).toContain('조건에 맞는 상담이 없습니다.');
    await refresh();
    expect(replace).not.toHaveBeenCalled();
    expect(target.querySelector('a[href="/support/conversations/42"]')).not.toBeNull();
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([
      `${WAITING_PATH}&waitMaxMinutes=5&waitAsOf=${AS_OF_ENCODED}`,
      WAITING_PATH,
      WAITING_PATH,
    ]);
  });

  it('진행 목록은 담당자와 페이지를 서버에 전달하고 대기 경과를 표시하지 않는다', async () => {
    fetchMock
      .mockResolvedValueOnce(
        page([summary('1', requestedAt, metadata('HUMAN_ACTIVE', '상담 진행'))]),
      )
      .mockResolvedValueOnce(page([], 2, 1));

    await navigate({ status: 'HUMAN_ACTIVE', assignee: 'ME', wait: '15-plus', waitAsOf: AS_OF });
    // 대기 시간 선택은 대기 목록에만 있다
    expect(
      Array.from(target.querySelectorAll('label'), (label) => label.firstChild?.textContent),
    ).toEqual(['분류', '긴급도']);
    expect(target.querySelector('time')?.dateTime).toBe(requestedAt);
    expect(target.textContent).not.toContain('분 대기');
    expect(
      target.querySelector('nav[aria-label="상담 담당자"] a[aria-current="page"]')?.textContent,
    ).toBe('내 담당');

    await navigate({ status: 'HUMAN_ACTIVE', assignee: 'ME', page: '2' });
    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/v1/admin/support/conversations?status=HUMAN_ACTIVE&assignee=ME&page=2&size=20',
      expect.objectContaining({ credentials: 'same-origin', cache: 'no-store' }),
    );
    expect(target.textContent).toContain('이 페이지에는 상담이 없습니다.');
    expect(
      Array.from(target.querySelectorAll('a'))
        .find((link) => link.textContent === '첫 페이지로')
        ?.getAttribute('href'),
    ).toBe('/support/conversations?status=HUMAN_ACTIVE&assignee=ME&page=0');
  });

  it('분류와 긴급도 선택은 첫 페이지로 이동하며 대기 필터와 함께 링크 · 새로고침에 남는다', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(AS_OF));
    fetchMock.mockImplementation(async () => page([summary('10', requestedAt)], 1, 3, 42));
    const wait = `wait=15-plus&waitAsOf=${AS_OF_ENCODED}`;
    const base = '/support/conversations?status=WAITING_AGENT';

    await navigate({ wait: '15-plus', waitAsOf: AS_OF, page: '2' });
    await selectFilter('분류', 'DELIVERY');
    const categorized = `${base}&page=0&category=DELIVERY&${wait}`;
    expect(push).toHaveBeenLastCalledWith(categorized);

    await navigateHref(categorized);
    await selectFilter('긴급도', 'URGENT');
    const both = `${base}&page=0&category=DELIVERY&urgency=URGENT&${wait}`;
    expect(push).toHaveBeenLastCalledWith(both);

    await navigateHref(both.replace('page=0', 'page=1'));
    expect(filter('분류').value).toBe('DELIVERY');
    expect(filter('긴급도').value).toBe('URGENT');
    expect(hrefFor('이전')).toBe(both);
    expect(hrefFor('다음')).toBe(both.replace('page=0', 'page=2'));
    expect(hrefFor('#10')).toBe(
      `/support/conversations/10?${both.split('?')[1]!.replace('page=0', 'page=1')}`,
    );
    expect(hrefFor('상담 진행')).toBe(
      '/support/conversations?status=HUMAN_ACTIVE&page=0&category=DELIVERY&urgency=URGENT',
    );
    expect(fetchMock).toHaveBeenLastCalledWith(
      `${WAITING_PATH.replace('page=0&size=20', 'page=1&category=DELIVERY&urgency=URGENT&size=20')}&waitMinMinutes=15&waitAsOf=${AS_OF_ENCODED}`,
      expect.anything(),
    );

    vi.setSystemTime(new Date(LATER));
    await refresh();
    expect(replace).toHaveBeenCalledWith(both.replace(AS_OF_ENCODED, encodeURIComponent(LATER)));

    await selectFilter('분류', '');
    expect(push).toHaveBeenLastCalledWith(`${base}&page=0&urgency=URGENT&${wait}`);
  });

  it('이동이 끝나기 전에 필터를 이어서 골라도 앞 선택을 함께 보낸다', async () => {
    fetchMock.mockImplementation(async () => page([]));
    const screen = await ConversationsPage({
      params: Promise.resolve({}),
      searchParams: Promise.resolve({}),
    });
    const loading = new Promise<never>(() => {});
    // 새 화면이 준비되지 않아 이동이 끝나지 않는 상태를 만든다
    function Host() {
      const [pending, setPending] = useState(false);
      push.mockImplementation(() => setPending(true));
      if (pending) use(loading);
      return screen;
    }
    await act(async () => root.render(<Host />));

    await selectFilter('분류', 'DELIVERY');
    expect(filter('분류').value).toBe('DELIVERY');
    await selectFilter('긴급도', 'URGENT');

    expect(push).toHaveBeenLastCalledWith(
      '/support/conversations?status=WAITING_AGENT&page=0&category=DELIVERY&urgency=URGENT',
    );
  });

  it('진행 목록의 분류 · 긴급도는 담당 필터와 함께 조회하고 새로고침에도 남는다', async () => {
    fetchMock.mockImplementation(async () => page([]));
    const path =
      '/api/v1/admin/support/conversations?status=HUMAN_ACTIVE&assignee=ME&page=0&category=SIZE&urgency=ELEVATED&size=20';

    await navigate({
      status: 'HUMAN_ACTIVE',
      assignee: 'ME',
      category: 'SIZE',
      urgency: 'ELEVATED',
    });
    await refresh();

    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([path, path]);
    expect(hrefFor('전체 담당')).toBe(
      '/support/conversations?status=HUMAN_ACTIVE&page=0&category=SIZE&urgency=ELEVATED',
    );
    expect(hrefFor('수락 대기')).toBe(
      '/support/conversations?status=WAITING_AGENT&page=0&category=SIZE&urgency=ELEVATED',
    );
    expect(target.textContent).toContain('조건에 맞는 상담이 없습니다.');
  });

  it('대기 시간과 분류를 함께 건 빈 목록은 대기 시간만 탓하지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(page([]));
    await navigate({ wait: '15-plus', waitAsOf: AS_OF, category: 'OTHER' });
    expect(target.textContent).toContain('조건에 맞는 상담이 없습니다.');
    expect(target.textContent).not.toContain('선택한 대기 시간에');
  });

  it('행에 서버의 분류 · 긴급도 이름을 보이고, null 이거나 키가 없으면 — 로 표시한다', async () => {
    fetchMock.mockResolvedValueOnce(
      page([
        {
          ...summary('1', null),
          category: metadata('EXCHANGE_RETURN', '교환 · 반품'),
          urgency: metadata('URGENT', '긴급'),
        },
        { ...summary('2', null), category: null, urgency: null },
        summary('3', null),
      ]),
    );
    await navigate();
    expect(
      Array.from(target.querySelectorAll('tbody tr'), (row) =>
        Array.from(row.querySelectorAll('td'), (cell) => cell.textContent).slice(1, 3),
      ),
    ).toEqual([
      ['교환 · 반품', '긴급'],
      ['—', '—'],
      ['—', '—'],
    ]);
  });

  it.each([
    [401, '로그인이 만료되었습니다.', 1],
    [403, '이 기능을 사용할 권한이 없습니다.', 0],
  ])('BFF %s 응답에 권한 안내를 보인다', async (status, label, redirects) => {
    fetchMock.mockResolvedValue(
      Response.json(
        { dataHeader: { success: false, resultCode: 'fixture' }, dataBody: null },
        { status },
      ),
    );
    await navigate();
    expect(target.textContent).toContain(label);
    expect(target.querySelector('table')).toBeNull();
    expect(replace).toHaveBeenCalledTimes(redirects);
  });

  describe('새 이관 알림 자동 반영', () => {
    const handoff = (id: string): NotificationItem => ({
      notificationId: id,
      kind: metadata('CS_HANDOFF', 'CS 이관'),
      severity: metadata('WARNING', '주의'),
      title: '상담원 연결을 기다리는 문의가 있습니다',
      linkPath: `/admin/support/conversations/${id}`,
      read: false,
      createdAt: requestedAt,
    });
    const announce = (id: string) => act(async () => void announceHandoffs([handoff(id)]));
    const rowLinks = () =>
      Array.from(target.querySelectorAll('tbody th a')).map((link) => link.textContent);

    it('몰려온 알림을 묶어 1초 뒤 한 번만 다시 읽고, 읽는 동안 이전 행을 그대로 둔다', async () => {
      vi.useFakeTimers();
      let finish!: (response: Response) => void;
      fetchMock
        .mockResolvedValueOnce(page([summary('1', requestedAt)]))
        .mockReturnValueOnce(new Promise<Response>((resolve) => (finish = resolve)))
        .mockResolvedValueOnce(page([summary('3', requestedAt)]));
      await navigate();
      expect(rowLinks()).toEqual(['#1']);

      await announce('2');
      await act(async () => vi.advanceTimersByTimeAsync(400));
      await announce('3');
      await act(async () => vi.advanceTimersByTimeAsync(HANDOFF_REFRESH_DELAY_MS - 401));
      expect(fetchMock).toHaveBeenCalledTimes(1);
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(fetchMock).toHaveBeenCalledTimes(2);
      expect(fetchMock).toHaveBeenLastCalledWith(
        WAITING_PATH,
        expect.objectContaining({ cache: 'no-store' }),
      );
      expect(rowLinks()).toEqual(['#1']);
      expect(target.textContent).not.toContain('불러오는 중…');

      await act(async () => finish(page([summary('2', requestedAt), summary('1', requestedAt)])));
      expect(rowLinks()).toEqual(['#2', '#1']);
      expect(target.textContent).toContain('2건');

      // 묶음이 끝난 뒤 온 알림은 새로 묶는다
      await announce('3');
      await act(async () => vi.advanceTimersByTimeAsync(HANDOFF_REFRESH_DELAY_MS));
      expect(fetchMock).toHaveBeenCalledTimes(3);
      expect(rowLinks()).toEqual(['#3']);
      expect(push).not.toHaveBeenCalled();
      expect(replace).not.toHaveBeenCalled();
    });

    it('알림으로 다시 읽다 실패하면 이전 행을 지우지 않는다', async () => {
      vi.useFakeTimers();
      fetchMock
        .mockResolvedValueOnce(page([summary('1', requestedAt)]))
        .mockResolvedValueOnce(
          Response.json(
            { dataHeader: { success: false, resultCode: 'fixture' }, dataBody: null },
            { status: 503 },
          ),
        );
      await navigate();
      await announce('2');
      await act(async () => vi.advanceTimersByTimeAsync(HANDOFF_REFRESH_DELAY_MS));
      expect(fetchMock).toHaveBeenCalledTimes(2);
      expect(rowLinks()).toEqual(['#1']);
      expect(target.querySelector('[role="alert"]')).toBeNull();
    });

    it('대기 시간 필터가 있으면 다시 읽지 않고 새 이관 안내로 새로고침을 권한다', async () => {
      vi.useFakeTimers();
      vi.setSystemTime(new Date(LATER));
      fetchMock.mockResolvedValue(page([summary('1', requestedAt)], 1, 3, 41));
      await navigate({ wait: '15-plus', waitAsOf: AS_OF, page: '1' });
      const notice = () => target.querySelector('[data-handoff-notice]');
      // 알림 영역은 처음부터 비어 있는 채로 있다
      expect(notice()?.getAttribute('role')).toBe('status');
      expect(notice()?.textContent).toBe('');

      await announce('2');
      await announce('3');
      await act(async () => vi.advanceTimersByTimeAsync(HANDOFF_REFRESH_DELAY_MS * 3));
      expect(fetchMock).toHaveBeenCalledTimes(1);
      expect(notice()?.textContent).toBe(
        '새 이관 상담이 있습니다. 새로고침하면 지금 시각 기준으로 다시 조회합니다.',
      );
      expect(replace).not.toHaveBeenCalled();

      // 새로고침은 새 기준 시각의 첫 페이지로 옮기고, 그 화면에서는 안내가 사라진다
      const asOf = encodeURIComponent(new Date().toISOString());
      await refresh();
      const next = `/support/conversations?status=WAITING_AGENT&page=0&wait=15-plus&waitAsOf=${asOf}`;
      expect(replace).toHaveBeenCalledWith(next);
      await navigateHref(next);
      expect(notice()?.textContent).toBe('');
    });

    it('알림으로 다시 읽어 초점이 있던 행이 사라지면 목록 제목으로 초점을 옮긴다', async () => {
      vi.useFakeTimers();
      fetchMock
        .mockResolvedValueOnce(page([summary('1', requestedAt), summary('2', requestedAt)]))
        .mockResolvedValueOnce(page([summary('2', requestedAt), summary('3', requestedAt)]))
        .mockResolvedValueOnce(page([summary('2', requestedAt), summary('4', requestedAt)]));
      await navigate();
      target.querySelector<HTMLAnchorElement>('a[href="/support/conversations/1"]')!.focus();

      await announce('3');
      await act(async () => vi.advanceTimersByTimeAsync(HANDOFF_REFRESH_DELAY_MS));
      expect(rowLinks()).toEqual(['#2', '#3']);
      expect(document.activeElement).toBe(target.querySelector('h1'));

      // 남아 있는 행의 초점은 그대로 둔다
      const kept = target.querySelector<HTMLAnchorElement>('a[href="/support/conversations/2"]')!;
      kept.focus();
      await announce('4');
      await act(async () => vi.advanceTimersByTimeAsync(HANDOFF_REFRESH_DELAY_MS));
      expect(rowLinks()).toEqual(['#2', '#4']);
      expect(document.activeElement).toBe(kept);
    });

    it('진행 목록은 새 이관 알림으로 다시 읽지 않는다', async () => {
      vi.useFakeTimers();
      fetchMock.mockResolvedValue(
        page([summary('1', requestedAt, metadata('HUMAN_ACTIVE', '상담 진행'))]),
      );
      await navigate({ status: 'HUMAN_ACTIVE' });
      await announce('2');
      await act(async () => vi.advanceTimersByTimeAsync(HANDOFF_REFRESH_DELAY_MS * 3));
      expect(fetchMock).toHaveBeenCalledTimes(1);
    });

    it('목록을 떠나면 기다리던 다시 읽기를 취소한다', async () => {
      vi.useFakeTimers();
      fetchMock.mockResolvedValue(page([summary('1', requestedAt)]));
      await navigate();
      await announce('2');
      await act(async () => root.unmount());
      root = createRoot(target);
      await act(async () => vi.advanceTimersByTimeAsync(HANDOFF_REFRESH_DELAY_MS * 2));
      expect(fetchMock).toHaveBeenCalledTimes(1);
    });
  });
});
