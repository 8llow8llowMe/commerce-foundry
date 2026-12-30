// @vitest-environment jsdom
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SESSION_CHANGED, SIGNED_OUT } from '@/lib/assistant/job-request';
import {
  ASSISTANT_QUESTION_OPERATOR_HEADER,
  ASSISTANT_QUESTION_SESSION_CHANGED,
} from '@/lib/assistant/question-intake';
import { FINDING_EXPLANATION_JOB } from '@/lib/assistant/findings/explanation';
import { DEFAULT_FINDING_QUERY, type FindingQuery } from '@/lib/assistant/findings/query';
import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { JOB_POLL_INTERVAL_MS } from '@/lib/job/detail';
import { FindingList } from './FindingList';

const { push, replace } = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push, replace }) }));
vi.mock('next/link', () => ({
  default: ({ href, children }: ComponentProps<'a'>) => <a href={href}>{children}</a>,
}));

const LIST = '/api/v1/admin/assistant/findings?';
const ID = '9250000000000001';
const code = (value: string, name = '이름', description = '상태 설명') => ({
  code: value,
  name,
  description,
});
const envelope = (dataBody: unknown, status = 200, resultCode: string | null = null) =>
  Response.json(
    { dataBody, dataHeader: { success: status < 400, resultCode, resultMessage: '서버 원문' } },
    { status },
  );
const receipt = (type: string) =>
  envelope({ explanationId: ID, replayed: false, type: code(type) }, 202);
const explained = (explanation: unknown, extra: Record<string, unknown> = {}) =>
  envelope({
    explanationId: ID,
    status: code('SUCCEEDED', '완료', '설명을 만들었습니다.'),
    type: code('OVERDUE_FULFILLMENT', '출고 지연 주문'),
    retryScheduledAt: null,
    failureNotice: null,
    explanation,
    ...extra,
  });
const explanation = (extra: Record<string, unknown> = {}) => ({
  countedAt: '2026-12-30T01:00:00Z',
  scanState: code('INCOMPLETE', '끝까지 실행하지 못함'),
  lastCompleteScanAt: '2026-12-29T01:00:00Z',
  openCount: 1203,
  severityCounts: [
    { severity: code('CRITICAL', '긴급'), count: 3 },
    { severity: code('WARNING', '주의'), count: 1200 },
    { severity: code('INFO', '안내'), count: 0 },
  ],
  sentences: [
    { code: 'COUNT', text: '결과는 1,203건입니다.' },
    { code: 'RULE', text: '규칙 문장입니다.' },
    { code: 'FUTURE_CODE', text: '모르는 코드의 문장입니다.' },
    { code: 'ALERT', text: '알림 문장입니다.' },
  ],
  notices: ['판정이 아닙니다.', '빠진 건이 있을 수 있습니다.', '지금 목록과 다를 수 있습니다.'],
  ...extra,
});

describe('탐지 결과 AI 설명', () => {
  const fetchMock = vi.fn<typeof fetch>();
  const post = vi.fn<(init: RequestInit) => Promise<Response>>();
  const read = vi.fn<() => Promise<Response>>();
  let node: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    [post, read, push, replace].forEach((mock) => mock.mockReset());
    fetchMock.mockReset().mockImplementation(async (url, init) => {
      if (String(url).startsWith(LIST)) {
        return envelope({ contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 });
      }
      return init?.method === 'POST' ? post(init) : read();
    });
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    node = document.createElement('div');
    document.body.append(node);
    root = createRoot(node);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    node.remove();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  const render = (
    query: Partial<FindingQuery> = {},
    {
      role = 'OWNER',
      operatorId = '105',
    }: { role?: OperatorRole; operatorId?: string | null } = {},
  ) =>
    act(async () =>
      root.render(
        <FindingList
          query={{ ...DEFAULT_FINDING_QUERY, ...query }}
          permissions={permissionsOf(role)}
          role={role}
          explanationOperatorId={operatorId}
        />,
      ),
    );
  const section = () => node.querySelector<HTMLElement>('section')!;
  const text = () => section().textContent ?? '';
  const select = () => section().querySelector('select')!;
  const button = (name: string) =>
    [...section().querySelectorAll('button')].find((item) => item.textContent === name);
  const request = (name = '설명 요청') => act(async () => button(name)!.click());
  const choose = (value: string) =>
    act(async () => {
      select().value = value;
      select().dispatchEvent(new Event('change', { bubbles: true }));
    });
  const sent = (index: number) => {
    const init = post.mock.calls[index]![0];
    const headers = new Headers(init.headers);
    return {
      key: headers.get('idempotency-key'),
      operator: headers.get(ASSISTANT_QUESTION_OPERATOR_HEADER),
      body: JSON.parse(String(init.body)) as unknown,
    };
  };

  it('회원을 확인하지 못했거나 권한이 없으면 구역을 두지 않는다', async () => {
    await render({}, { role: 'STAFF', operatorId: null });
    expect(node.querySelector('section')).toBeNull();
    expect(node.textContent).not.toContain('AI 설명');
    expect(node.textContent).toContain('지금 확인할 탐지 결과가 없습니다.');
  });

  it('역할로 볼 수 있는 종류만 고르게 하고, 직접 고르기 전까지 목록 조건을 따른다', async () => {
    await render({}, { role: 'MANAGER' });
    expect([...select().options].map(({ value }) => value)).not.toContain('PAYMENT_FAILURE_SPIKE');
    expect(select().value).toBe('');
    await render({ type: 'PAYMENT_FAILURE_SPIKE' }, { role: 'MANAGER' });
    expect(select().value).toBe('');
    await render({ type: 'HIGH_VALUE_ORDER' }, { role: 'MANAGER' });
    expect(select().value).toBe('HIGH_VALUE_ORDER');
    await choose('UNRESOLVED_RETURN');
    await render({ type: 'OVERDUE_FULFILLMENT' }, { role: 'MANAGER' });
    expect(select().value).toBe('UNRESOLVED_RETURN');
  });

  it('종류를 고르지 않으면 보내지 않고 칸에서 알린다', async () => {
    await render();
    await request();
    expect(text()).toContain('설명할 종류를 골라 주세요.');
    expect(document.activeElement).toBe(select());
    expect(post).not.toHaveBeenCalled();
  });

  it('문장과 안내를 받은 순서 그대로 보이고, 목록 조건이 바뀌어도 남긴다', async () => {
    post.mockResolvedValue(receipt('OVERDUE_FULFILLMENT'));
    read.mockResolvedValue(explained(explanation()));
    await render({ type: 'OVERDUE_FULFILLMENT' });
    await request();
    expect(sent(0)).toMatchObject({ operator: '105', body: { type: 'OVERDUE_FULFILLMENT' } });
    const items = () => [...section().querySelectorAll('li')].map((item) => item.textContent);
    const expected = [
      '결과는 1,203건입니다.',
      '규칙 문장입니다.',
      '모르는 코드의 문장입니다.',
      '알림 문장입니다.',
      '판정이 아닙니다.',
      '빠진 건이 있을 수 있습니다.',
      '지금 목록과 다를 수 있습니다.',
    ];
    expect(items()).toEqual(expected);
    expect(text()).toContain('심각도별 건수긴급 3건 · 주의 1,200건');
    expect(text()).toContain('마지막 탐지끝까지 실행하지 못함');
    expect([...section().querySelectorAll('time')].map((time) => time.dateTime)).toEqual([
      '2026-12-29T01:00:00Z',
      '2026-12-30T01:00:00Z',
    ]);
    expect(text()).not.toContain('FUTURE_CODE');

    await render({ status: 'RESOLVED', type: 'HIGH_VALUE_ORDER', page: 2 });
    expect(items()).toEqual(expected);
    expect(text()).toContain('출고 지연 주문 설명');
    expect(read).toHaveBeenCalledTimes(1);
  });

  it('끝까지 실행한 적이 없으면 0건이나 없다고 쓰지 않는다', async () => {
    post.mockResolvedValue(receipt('OVERDUE_FULFILLMENT'));
    read.mockResolvedValue(
      explained(
        explanation({
          scanState: code('NEVER_COMPLETED', '끝까지 실행한 적 없음'),
          lastCompleteScanAt: null,
          openCount: 0,
          severityCounts: [{ severity: code('CRITICAL', '긴급'), count: 0 }],
          sentences: [{ code: 'COUNT', text: '아직 건수를 알 수 없음' }],
          notices: ['빠진 건이 있을 수 있음'],
        }),
      ),
    );
    await render({ type: 'OVERDUE_FULFILLMENT' });
    await request();
    expect(text()).toContain('끝까지 실행한 적 없음');
    expect(text()).toContain('마지막으로 끝까지 실행한 시각없음');
    expect(text()).not.toMatch(/0건|없습니다/);
    expect(text()).not.toContain('심각도별');
  });

  it.each([
    ['null 설명', explained(null), '끝났지만 저장된 결과를 읽을 수 없습니다.'],
    [
      '실패',
      explained(null, {
        status: code('FAILED', '실패'),
        failureNotice: 'AI 서비스에 연결하지 못했습니다.',
      }),
      'AI 서비스에 연결하지 못했습니다.',
    ],
    ['404', envelope(null, 404, 'ASSISTANT_FINDING_002'), FINDING_EXPLANATION_JOB.copy.notFound],
    ['401', envelope(null, 401, 'AUTH_001'), SIGNED_OUT],
  ])('조회 결과 %s를 구분하고 목록은 그대로 둔다', async (_label, reply, message) => {
    post.mockResolvedValue(receipt('OVERDUE_FULFILLMENT'));
    read.mockResolvedValue(reply);
    await render({ type: 'OVERDUE_FULFILLMENT' });
    await request();
    expect(text()).toContain(message);
    expect(node.textContent).toContain('조건에 맞는 탐지 결과가 없습니다.');
    // 설명 때문에 목록 화면을 떠나게 하지 않는다
    expect(replace).not.toHaveBeenCalled();
  });

  it.each([
    [503, 'ASSISTANT_FINDING_502', '지금은 AI 설명을 쓸 수 없습니다'],
    [401, ASSISTANT_QUESTION_SESSION_CHANGED, SESSION_CHANGED],
    [401, 'AUTH_001', SIGNED_OUT],
    [403, 'SECURITY_005', '권한이 없어'],
  ])('접수 %s %s이면 구역만 잠그고 목록과 조건은 남는다', async (status, resultCode, message) => {
    post.mockResolvedValue(envelope(null, status, resultCode));
    await render({ type: 'OVERDUE_FULFILLMENT' });
    await request();
    expect(text()).toContain(message);
    expect(text()).not.toMatch(/ASSISTANT_|서버 원문/);
    expect(section().querySelector('form')).toBeNull();
    expect(node.querySelector('form[role="search"]')).not.toBeNull();
    expect(node.textContent).toContain('조건에 맞는 탐지 결과가 없습니다.');
    if (resultCode === 'AUTH_001') {
      expect(section().querySelector('a')?.getAttribute('href')).toBe(
        '/login?next=' + encodeURIComponent('/assistant/findings?type=OVERDUE_FULFILLMENT'),
      );
    }
  });

  it('404와 409 뒤에는 새 키로, 결과를 모르면 목록 조건이 바뀌어도 같은 키 · 종류로 보낸다', async () => {
    post
      .mockResolvedValueOnce(envelope(null, 404, 'ASSISTANT_FINDING_001'))
      .mockResolvedValueOnce(envelope(null, 409, 'ASSISTANT_FINDING_003'))
      .mockResolvedValueOnce(envelope(null, 503, 'ASSISTANT_FINDING_503'))
      .mockResolvedValueOnce(receipt('OVERDUE_FULFILLMENT'));
    read.mockResolvedValue(explained(explanation()));
    await render({ type: 'OVERDUE_FULFILLMENT' });
    await request();
    expect(text()).toContain('지금 볼 수 없는 종류입니다.');
    await request();
    expect(text()).toContain('다시 누르면 새로 요청합니다.');
    await request();
    expect(new Set([0, 1, 2].map((index) => sent(index).key)).size).toBe(3);

    await render({ type: 'HIGH_VALUE_ORDER' });
    expect(select().value).toBe('OVERDUE_FULFILLMENT');
    await request('접수 결과 다시 확인');
    expect(sent(3)).toEqual(sent(2));
    expect(text()).toContain('출고 지연 주문 설명');
  });

  it('진행 · 실패 상태에 요청한 종류를 적어 바뀐 선택 칸과 헷갈리지 않게 한다', async () => {
    post.mockResolvedValue(receipt('OVERDUE_FULFILLMENT'));
    read.mockResolvedValue(
      explained(null, { status: code('FAILED', '실패'), failureNotice: '연결하지 못함' }),
    );
    await render({ type: 'OVERDUE_FULFILLMENT' });
    await request();
    await render({ type: 'HIGH_VALUE_ORDER' });
    expect(select().value).toBe('HIGH_VALUE_ORDER');
    expect(text()).toContain('요청한 종류: 출고 지연 주문실패 — 연결하지 못함');
  });

  it('계정이 바뀌면 앞 계정의 보관한 시도와 결과를 버린다', async () => {
    post
      .mockResolvedValueOnce(receipt('OVERDUE_FULFILLMENT'))
      .mockResolvedValueOnce(envelope(null, 502))
      .mockResolvedValueOnce(envelope(null, 502));
    read.mockResolvedValue(explained(explanation()));
    await render({ type: 'OVERDUE_FULFILLMENT' });
    await request();
    await request();
    expect(button('접수 결과 다시 확인')).toBeDefined();
    await render({ type: 'OVERDUE_FULFILLMENT' }, { operatorId: '106' });
    expect(text()).not.toContain('규칙 문장입니다.');
    await request();
    expect(sent(2).operator).toBe('106');
    expect(sent(2).key).not.toBe(sent(1).key);
  });

  it('진행 중에는 새 요청을 막고 끝난 뒤 푼다', async () => {
    vi.useFakeTimers();
    post.mockResolvedValue(receipt('OVERDUE_FULFILLMENT'));
    read
      .mockResolvedValueOnce(explained(null, { status: code('QUEUED', '대기', '차례를 기다림') }))
      .mockResolvedValueOnce(explained(explanation()));
    await render({ type: 'OVERDUE_FULFILLMENT' });
    await request();
    expect(text()).toContain('대기 — 차례를 기다림');
    expect(text()).toContain('앞서 보낸 요청을 확인하고 있습니다.');
    await request();
    expect(post).toHaveBeenCalledTimes(1);
    await act(async () => vi.advanceTimersByTimeAsync(JOB_POLL_INTERVAL_MS));
    expect(text()).toContain('규칙 문장입니다.');
    await request();
    expect(post).toHaveBeenCalledTimes(2);
  });
});
