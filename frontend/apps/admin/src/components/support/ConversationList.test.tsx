// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import ConversationsPage from '@/app/(console)/support/conversations/page';
import type { ConversationSummary } from '@/lib/support/conversations';

const { replace } = vi.hoisted(() => ({ replace: vi.fn() }));

vi.mock('next/link', () => ({
  default: (props: ComponentProps<'a'>) => <a {...props} />,
}));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ replace }),
}));

const WAITING_PATH = '/api/v1/admin/support/conversations?status=WAITING_AGENT&page=0&size=20';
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

function page(contents: ConversationSummary[], pageNumber = 0, totalPages = 1) {
  return Response.json({
    dataHeader: { success: true },
    dataBody: { contents, page: pageNumber, size: 20, totalPages, totalElements: contents.length },
  });
}

describe('상담 인박스 목록', () => {
  let target: HTMLElement;
  let root: Root;
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    fetchMock.mockReset();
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

  it('진행 목록은 담당자와 페이지를 서버에 전달하고 대기 경과를 표시하지 않는다', async () => {
    fetchMock
      .mockResolvedValueOnce(
        page([summary('1', requestedAt, metadata('HUMAN_ACTIVE', '상담 진행'))]),
      )
      .mockResolvedValueOnce(page([], 2, 1));

    await navigate({ status: 'HUMAN_ACTIVE', assignee: 'ME' });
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
});
