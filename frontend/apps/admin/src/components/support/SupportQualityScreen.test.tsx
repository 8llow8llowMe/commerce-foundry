// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_TITLE, LOAD_FAILED } from '@/lib/api-errors';
import { FEEDBACK_DISABLED, QUALITY_PERIOD_ERROR } from '@/lib/support/ai-feedback';
import { SupportQualityScreen } from './SupportQualityScreen';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));
vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));

const period = { from: '2026-11-01', to: '2026-11-08' };
const reason = (code: string) => ({ code, name: '서버 이름', description: '' });
const summary = {
  ...period,
  zone: 'Asia/Seoul',
  reasons: [
    { reason: reason('WRONG_ANSWER'), flaggedMessageCount: 4, feedbackCount: 5 },
    { reason: reason('NO_EVIDENCE'), flaggedMessageCount: 0, feedbackCount: 0 },
    { reason: reason('POLICY_VIOLATION'), flaggedMessageCount: 2, feedbackCount: 3 },
  ],
  flaggedMessageCount: 5,
  feedbackCount: 8,
};
const item = (feedbackId: string, extra: object = {}) => ({
  feedbackId,
  conversationId: '12',
  messageId: '31',
  reason: reason('WRONG_ANSWER'),
  memo: '합성 메모',
  createdAt: '2026-11-02T01:00:00Z',
  messageContent: '합성 AI 답변',
  ...extra,
});

function ok(body: unknown) {
  return Response.json({ dataHeader: { success: true }, dataBody: body });
}
function failure(status: number, resultCode: string) {
  return Response.json({ dataHeader: { success: false, resultCode } }, { status });
}

const fetchMock = vi.fn<typeof fetch>();
let host: HTMLDivElement;
let root: Root;
let routes: { summary: () => Response; list: (url: string) => Response };

beforeEach(() => {
  routes = {
    summary: () => ok(summary),
    list: (url) =>
      url.includes('cursor=')
        ? ok({ items: [item('6', { messageContent: null, memo: null })], nextCursor: null })
        : ok({ items: [item('7')], nextCursor: 'MTIz-NA' }),
  };
  fetchMock.mockReset().mockImplementation(async (input) => {
    const url = String(input);
    return url.includes('/feedback/summary') ? routes.summary() : routes.list(url);
  });
  vi.stubGlobal('fetch', fetchMock);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

const render = () => act(async () => root.render(<SupportQualityScreen initialPeriod={period} />));
const button = (label: string) =>
  [...host.querySelectorAll('button')].find((el) => el.textContent === label);
const text = () => host.textContent ?? '';

describe('AI 답변 품질', () => {
  it('사유별 대표값(메시지 수)과 보조값(표시 수)을 같은 기간으로 읽는다', async () => {
    await render();
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([
      '/api/v1/admin/support/feedback/summary?from=2026-11-01&to=2026-11-08',
      '/api/v1/admin/support/message-feedbacks?from=2026-11-01&to=2026-11-08&size=20',
    ]);
    const rows = [...host.querySelectorAll('table tr')].map((tr) =>
      [...tr.querySelectorAll('th, td')].map((cell) => cell.textContent),
    );
    expect(rows[1]).toEqual(['잘못된 안내', '4', '5']);
    expect(rows[2]).toEqual(['근거 없음', '0', '0']);
    expect(rows[3]).toEqual(['정책 위반', '2', '3']);
    expect(rows[4]?.slice(1)).toEqual(['5', '8']);
  });

  it('개선 목록을 불투명 커서로 이어 읽고 본문 · 메모가 없으면 따로 알린다', async () => {
    await render();
    const first = host.querySelector('[aria-labelledby="quality-items"] li')!;
    expect(first.textContent).toContain('합성 메모');
    expect(first.textContent).toContain('합성 AI 답변');
    expect(first.querySelector('a')?.getAttribute('href')).toBe('/support/conversations/12');
    await act(async () => button('더 보기')!.click());
    expect(String(fetchMock.mock.calls.at(-1)?.[0])).toBe(
      '/api/v1/admin/support/message-feedbacks?from=2026-11-01&to=2026-11-08&size=20&cursor=MTIz-NA',
    );
    const items = host.querySelectorAll('[aria-labelledby="quality-items"] li');
    expect(items).toHaveLength(2);
    expect(items[1]?.textContent).toContain('메모 없음');
    expect(items[1]?.textContent).toContain('답변 본문을 더 읽을 수 없습니다.');
    expect(button('더 보기')).toBeUndefined();
  });

  it('더 보기 실패는 읽은 목록을 두고 안내만 한다', async () => {
    await render();
    routes.list = () => failure(400, 'SUPPORT_129');
    await act(async () => button('더 보기')!.click());
    expect(host.querySelectorAll('[aria-labelledby="quality-items"] li')).toHaveLength(1);
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(
      '이어서 불러올 수 없습니다',
    );
  });

  it('404 는 기능 꺼짐으로 안내하고 오류로 띄우지 않는다', async () => {
    routes.summary = () => failure(404, 'COMMON_001');
    routes.list = () => failure(404, 'COMMON_001');
    await render();
    expect(text()).toContain(FEEDBACK_DISABLED);
    expect(host.querySelector('[role="alert"], table, form')).toBeNull();
  });

  it('403 은 공용 권한 안내다', async () => {
    routes.summary = () => failure(403, 'SECURITY_005');
    await render();
    expect(text()).toContain(FORBIDDEN_TITLE);
    expect(host.querySelector('table, form')).toBeNull();
  });

  it('집계 실패는 목록을 가리지 않고 그 영역만 다시 불러오게 한다', async () => {
    routes.summary = () => failure(503, 'SUPPORT_504');
    await render();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe(LOAD_FAILED);
    expect(host.querySelectorAll('[aria-labelledby="quality-items"] li')).toHaveLength(1);
    routes.summary = () => ok(summary);
    await act(async () => button('다시 불러오기')!.click());
    expect(host.querySelector('[role="alert"]')).toBeNull();
    expect(host.querySelector('table')).not.toBeNull();
  });

  it('92일을 넘는 기간은 보내지 않는다', async () => {
    await render();
    const [, to] = [...host.querySelectorAll<HTMLInputElement>('input[type="date"]')];
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
        to!,
        '2027-02-02',
      );
      to!.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => button('조회')!.click());
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(host.querySelector('[role="alert"]')?.textContent).toBe(QUALITY_PERIOD_ERROR);
  });
});
