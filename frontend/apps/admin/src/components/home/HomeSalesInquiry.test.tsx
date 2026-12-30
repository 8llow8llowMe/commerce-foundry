// @vitest-environment jsdom
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE, FORBIDDEN_TITLE } from '@/lib/api-errors';
import { SESSION_CHANGED, SIGNED_OUT } from '@/lib/assistant/job-request';
import {
  ASSISTANT_QUESTION_OPERATOR_HEADER,
  ASSISTANT_QUESTION_SESSION_CHANGED,
} from '@/lib/assistant/question-intake';
import { SALES_INQUIRY_JOB, SALES_INQUIRY_PATH } from '@/lib/assistant/sales-inquiry';
import { MAX_AUTO_READS } from '@/lib/assistant/use-job-request';
import { JOB_POLL_INTERVAL_MS } from '@/lib/job/detail';
import { HomeSalesInquiry } from './HomeSalesInquiry';

const { push, replace } = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push, replace }) }));
vi.mock('next/link', () => ({
  default: ({ href, className, children }: ComponentProps<'a'>) => (
    <a href={href} className={className}>
      {children}
    </a>
  ),
}));

const ID = '9250000000000001';
const QUESTION = '12월 첫 주 순매출 알려줘?';
const ASK = '매출 물어보기';
const RECHECK_SUBMIT = '접수 결과 다시 확인';
const RECHECK_READ = '다시 확인';

const envelope = (
  dataBody: unknown,
  status = 200,
  resultCode: string | null = null,
  headers?: HeadersInit,
) =>
  Response.json(
    { dataBody, dataHeader: { success: status < 400, resultCode, resultMessage: '서버 원문' } },
    { status, headers },
  );
const receipt = (inquiryId = ID, replayed = false) => envelope({ inquiryId, replayed }, 202);
const code = (value: string, name = '상태 이름', description = '상태 설명') => ({
  code: value,
  name,
  description,
});
const inquiry = (status: ReturnType<typeof code>, extra: Record<string, unknown> = {}) =>
  envelope({
    inquiryId: ID,
    status,
    retryScheduledAt: null,
    failureNotice: null,
    answer: null,
    ...extra,
  });
const running = () => inquiry(code('RUNNING', '확인 중', '질문에 답할 값을 찾고 있습니다.'));
const answered = () =>
  inquiry(code('SUCCEEDED', '완료', '답을 만들었습니다.'), {
    answer: {
      kind: code('UNSUPPORTED', '답할 수 없는 질문'),
      period: null,
      evidence: code('NOT_APPLICABLE'),
      missingDates: [],
      truncatedDates: [],
      currencies: [],
      text: '비교는 아직 답할 수 없습니다.',
      notices: [],
      answeredAt: '2026-12-30T01:00:00Z',
    },
  });

function deferred() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

describe('HomeSalesInquiry', () => {
  const fetchMock = vi.fn<typeof fetch>();
  const storage = vi.spyOn(Storage.prototype, 'setItem');
  let container: HTMLDivElement;
  let root: Root;

  beforeEach(async () => {
    vi.clearAllMocks();
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    vi.useFakeTimers();
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
    await act(async () => root.render(<HomeSalesInquiry operatorId="105" />));
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  const text = () => container.textContent ?? '';
  const input = () => container.querySelector('input')!;
  const button = (name: string) =>
    [...container.querySelectorAll('button')].find((item) => item.textContent === name);
  const click = (name: string) => act(async () => button(name)!.click());
  const type = (value: string) =>
    act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
        input(),
        value,
      );
      input().dispatchEvent(new Event('input', { bubbles: true }));
    });
  const ask = async (value = QUESTION) => {
    await type(value);
    await click(ASK);
  };
  const advance = (ms = JOB_POLL_INTERVAL_MS) => act(async () => vi.advanceTimersByTimeAsync(ms));
  const posts = () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST');
  const reads = () => fetchMock.mock.calls.filter(([, init]) => init?.method !== 'POST');
  const sent = (index: number) => {
    const init = posts()[index]![1]!;
    const headers = new Headers(init.headers);
    return {
      key: headers.get('idempotency-key'),
      operator: headers.get(ASSISTANT_QUESTION_OPERATOR_HEADER),
      body: JSON.parse(String(init.body)) as unknown,
    };
  };

  it('접수하면 이동하지 않고 보낸 문장, 진행, 답을 차례로 보인다', async () => {
    fetchMock
      .mockResolvedValueOnce(receipt())
      .mockResolvedValueOnce(running())
      .mockResolvedValueOnce(answered());
    await ask('  12월 첫 주　순매출 알려줘？ ');

    expect(posts()[0]?.[0]).toBe(SALES_INQUIRY_PATH);
    expect(sent(0)).toEqual({
      key: expect.stringMatching(/^[0-9a-f-]{36}$/),
      operator: '105',
      body: { question: QUESTION },
    });
    expect(input().value).toBe('');
    expect(text()).toContain('보낸 질문' + QUESTION);
    expect(text()).toContain('확인 중 — 질문에 답할 값을 찾고 있습니다.');
    expect(button(ASK)!.getAttribute('aria-disabled')).toBe('true');
    expect(text()).toContain('앞서 보낸 요청을 확인하고 있습니다.');

    await advance();
    expect(text()).toContain('비교는 아직 답할 수 없습니다.');
    expect(text()).toContain('보낸 질문' + QUESTION);
    expect(button(ASK)!.getAttribute('aria-disabled')).toBeNull();
    expect(container.querySelector('a')?.getAttribute('href')).toBe(
      '/assistant/sales-inquiries/' + ID,
    );
    await advance(JOB_POLL_INTERVAL_MS * 3);
    expect(reads()).toHaveLength(2);
    expect(push).not.toHaveBeenCalled();
    expect(replace).not.toHaveBeenCalled();
  });

  it('문장을 요청 주소 · 저장소 · 콘솔 · 현재 주소에 남기지 않고 입력 칸에 name을 두지 않는다', async () => {
    const consoles = (['log', 'info', 'warn', 'error', 'debug'] as const).map((level) =>
      vi.spyOn(console, level),
    );
    fetchMock.mockResolvedValueOnce(receipt()).mockResolvedValueOnce(answered());
    await ask();
    for (const markup of [
      container.innerHTML,
      renderToStaticMarkup(<HomeSalesInquiry operatorId="105" />),
    ]) {
      expect(markup).toMatch(/ autocomplete="off"/i);
      expect(markup).not.toMatch(/ name=/);
    }
    const urls = fetchMock.mock.calls.map(([url]) => decodeURIComponent(String(url)));
    expect(urls).toEqual([SALES_INQUIRY_PATH, `${SALES_INQUIRY_PATH}/${ID}`]);
    expect(decodeURIComponent(window.location.href)).not.toContain('순매출');
    expect(storage).not.toHaveBeenCalled();
    consoles.forEach((spy) => {
      expect(spy).not.toHaveBeenCalled();
      spy.mockRestore();
    });
  });

  it('형식이 틀린 문장은 보내지 않고 입력 칸 오류로 알린다', async () => {
    await click(ASK);
    expect(text()).toContain('질문을 입력해 주세요.');
    expect(document.activeElement).toBe(input());
    expect(input().getAttribute('aria-invalid')).toBe('true');
    await type('가'.repeat(201));
    expect(input().getAttribute('aria-invalid')).toBeNull();
    expect(text()).toContain('201 / 200자');
    await click(ASK);
    expect(text()).toContain('200자까지');
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ['OPERATIONS_ASSISTANT_105', '줄바꿈 없이'],
    ['OPERATIONS_ASSISTANT_106', '‘~로’ 바로 뒤에 숫자를 쓰면 주소로 볼 수 있습니다'],
  ])('서버가 거절한 입력(%s)은 문장을 남긴 채 입력 칸에서 알린다', async (resultCode, message) => {
    fetchMock.mockResolvedValue(envelope(null, 400, resultCode));
    await ask();
    expect(input().value).toBe(QUESTION);
    expect(document.activeElement).toBe(input());
    const error = document.getElementById(
      input().getAttribute('aria-describedby')!.split(' ').at(-1)!,
    );
    expect(error?.textContent).toContain(message);
    expect(text()).not.toMatch(/OPERATIONS_ASSISTANT|서버 원문/);
    await click(ASK);
    expect(sent(1).key).not.toBe(sent(0).key);
  });

  it.each([
    ['연결 실패', () => Promise.reject(new TypeError('끊김'))],
    ['502', async () => envelope(null, 502, 'GATEWAY_002')],
    ['저장 실패 503', async () => envelope(null, 503, 'OPERATIONS_ASSISTANT_503')],
    ['202가 아닌 성공', async () => envelope({ inquiryId: ID, replayed: false })],
    ['형식이 다른 202', async () => envelope({ inquiryId: 1 }, 202)],
  ])(
    '결과를 모르면(%s) 자동으로 보내지 않고 같은 키 · 같은 본문으로만 확인한다',
    async (_l, reply) => {
      fetchMock.mockImplementationOnce(reply);
      await ask();
      expect(text()).toContain(SALES_INQUIRY_JOB.copy.unknown);
      expect(document.activeElement?.textContent).toBe(SALES_INQUIRY_JOB.copy.unknown);
      expect(text()).toContain('새로 접수되어 AI 비용이 들 수 있습니다');
      await advance(60_000);
      expect(fetchMock).toHaveBeenCalledTimes(1);

      const recheck = deferred();
      fetchMock.mockReturnValueOnce(recheck.promise).mockResolvedValueOnce(answered());
      const action = button(RECHECK_SUBMIT)!;
      await act(async () => {
        action.focus();
        action.click();
        action.click();
      });
      expect(action.textContent).toBe(RECHECK_SUBMIT);
      expect(document.activeElement).toBe(action);
      expect(input().readOnly).toBe(true);
      await act(async () => recheck.resolve(receipt(ID, true)));
      expect(posts()).toHaveLength(2);
      expect(sent(1)).toEqual(sent(0));
      expect(text()).toContain('보낸 질문' + QUESTION);
    },
  );

  it('결과를 모르는 채 문장을 고치면 보관한 시도를 버리고 새 키로 보낸다', async () => {
    fetchMock
      .mockResolvedValueOnce(envelope(null, 504))
      .mockResolvedValueOnce(receipt())
      .mockResolvedValueOnce(answered());
    await ask();
    await ask('어제 순매출은?');
    expect(sent(1).key).not.toBe(sent(0).key);
    expect(sent(1).body).toEqual({ question: '어제 순매출은?' });
  });

  it('429는 기다린 뒤 같은 시도를 보내고 409 뒤에는 새 키로 보낸다', async () => {
    fetchMock
      .mockResolvedValueOnce(envelope(null, 429, 'GATEWAY_006', { 'Retry-After': '2' }))
      .mockResolvedValueOnce(envelope(null, 409, 'OPERATIONS_ASSISTANT_002'))
      .mockResolvedValueOnce(receipt())
      .mockResolvedValueOnce(answered());
    await ask();
    expect(text()).toContain('잠시 후 다시 보낼 수 있습니다');
    await click(ASK);
    expect(posts()).toHaveLength(1);
    await advance(2_000);
    expect(text()).toContain('다시 보낼 수 있습니다.');
    await click(ASK);
    expect(sent(1)).toEqual(sent(0));
    expect(text()).toContain('새 질문으로 접수');
    await click(ASK);
    expect(sent(2).body).toEqual(sent(0).body);
    expect(sent(2).key).not.toBe(sent(0).key);
  });

  it('429를 기다리는 동안 문장을 고치면 대기는 남고, 풀린 뒤 새 키 · 새 본문으로 보낸다', async () => {
    fetchMock
      .mockResolvedValueOnce(envelope(null, 429, 'GATEWAY_006', { 'Retry-After': '2' }))
      .mockResolvedValueOnce(receipt())
      .mockResolvedValueOnce(answered());
    await ask();
    await ask('어제 순매출은?');
    expect(posts()).toHaveLength(1);
    await advance(2_000);
    await click(ASK);
    expect(sent(1).body).toEqual({ question: '어제 순매출은?' });
    expect(sent(1).key).not.toBe(sent(0).key);
  });

  it('다시 확인이 429여도 풀린 뒤 같은 시도를 다시 확인한다', async () => {
    fetchMock
      .mockResolvedValueOnce(envelope(null, 502))
      .mockResolvedValueOnce(envelope(null, 429, 'GATEWAY_006', { 'Retry-After': '2' }))
      .mockResolvedValueOnce(receipt(ID, true))
      .mockResolvedValueOnce(answered());
    await ask();
    await click(RECHECK_SUBMIT);
    await click(RECHECK_SUBMIT);
    expect(posts()).toHaveLength(2);
    await advance(2_000);
    await click(RECHECK_SUBMIT);
    expect(posts()).toHaveLength(3);
    expect(sent(2)).toEqual(sent(0));
  });

  it('앞 작업을 다시 읽는 동안에도 접수 결과 확인은 막지 않는다', async () => {
    fetchMock
      .mockResolvedValueOnce(receipt())
      .mockResolvedValueOnce(envelope(null, 503))
      .mockResolvedValueOnce(envelope(null, 502))
      .mockResolvedValueOnce(running());
    await ask();
    await ask('어제 순매출은?');
    await click(RECHECK_READ);
    expect(text()).toContain('확인 중 — ');
    expect(button(RECHECK_SUBMIT)!.getAttribute('aria-disabled')).toBeNull();
    fetchMock
      .mockResolvedValueOnce(receipt('9250000000000009'))
      .mockResolvedValueOnce(envelope(null, 503));
    await click(RECHECK_SUBMIT);
    expect(posts()).toHaveLength(3);
    expect(sent(2)).toEqual(sent(1));
    expect(String(reads().at(-1)![0])).toContain('9250000000000009');
  });

  it('두 번 눌러도, 202를 받은 틱에 다시 눌러도 한 번만 보낸다', async () => {
    const post = deferred();
    fetchMock.mockReturnValueOnce(post.promise).mockResolvedValue(running());
    await type(QUESTION);
    const action = button(ASK)!;
    await act(async () => {
      action.click();
      action.click();
    });
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', false);
    post.resolve(receipt());
    // 응답 처리 뒤 렌더가 반영되기 전의 클릭도 막는다.
    for (let i = 0; i < 50; i++) {
      await Promise.resolve();
      action.click();
    }
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    await advance(1);
    await act(async () => action.click());
    expect(posts()).toHaveLength(1);
  });

  it.each([
    [503, 'OPERATIONS_ASSISTANT_502', '지금은 매출을 문장으로 물을 수 없습니다', false],
    [403, 'SECURITY_005', FORBIDDEN_INLINE, false],
    [401, ASSISTANT_QUESTION_SESSION_CHANGED, SESSION_CHANGED, false],
    [401, 'AUTH_001', SIGNED_OUT, true],
  ])('%s %s이면 안내만 남기고 잠근다', async (status, resultCode, message, login) => {
    fetchMock.mockResolvedValueOnce(envelope(null, status, resultCode));
    await ask();
    expect(text()).toContain(message);
    expect(document.activeElement?.textContent).toContain(message);
    expect(container.querySelector('input, button')).toBeNull();
    expect(container.querySelector('a')?.getAttribute('href')).toBe(login ? '/login' : undefined);
    expect(text()).not.toMatch(/OPERATIONS_ASSISTANT|BFF_|서버 원문/);
  });

  it.each([
    [401, ASSISTANT_QUESTION_SESSION_CHANGED],
    [403, 'SECURITY_005'],
  ])('접수가 %s %s이면 앞서 보인 답도 지운다', async (status, resultCode) => {
    fetchMock
      .mockResolvedValueOnce(receipt())
      .mockResolvedValueOnce(answered())
      .mockResolvedValueOnce(envelope(null, status, resultCode));
    await ask();
    expect(text()).toContain('비교는 아직');
    await ask('어제 순매출은?');
    expect(text()).not.toContain('비교는 아직');
    expect(text()).not.toContain(QUESTION);
  });

  it.each([
    [404, 'OPERATIONS_ASSISTANT_003', SALES_INQUIRY_JOB.copy.notFound],
    [401, 'AUTH_001', SIGNED_OUT],
    [403, 'SECURITY_005', FORBIDDEN_TITLE],
  ])(
    '조회가 %s이면 문장과 상태를 지우고 자동 조회를 멈춘다',
    async (status, resultCode, message) => {
      fetchMock
        .mockResolvedValueOnce(receipt())
        .mockResolvedValueOnce(running())
        .mockResolvedValueOnce(envelope(null, status, resultCode))
        .mockResolvedValueOnce(answered());
      await ask();
      await advance();
      expect(text()).toContain(message);
      expect(text()).not.toContain(QUESTION);
      expect(text()).not.toContain('확인 중');
      await advance(60_000);
      expect(reads()).toHaveLength(2);
      expect(button(ASK)!.getAttribute('aria-disabled')).toBeNull();

      // 다시 확인은 읽기만 한다. 문장은 이미 지워 돌아오지 않는다.
      await click(RECHECK_READ);
      expect(posts()).toHaveLength(1);
      expect(reads()).toHaveLength(3);
      expect(text()).toContain('비교는 아직');
      expect(text()).not.toContain(QUESTION);
      expect(document.activeElement?.getAttribute('role')).toBe('status');
    },
  );

  it.each([
    ['조회 장애', () => envelope(null, 503, 'OPERATIONS_ASSISTANT_504'), '불러오지 못했습니다'],
    ['계약과 다른 응답', () => envelope({ inquiryId: ID }), '서버 응답을 읽을 수 없습니다'],
  ])('%s에서 멈추면 마지막 상태를 남기고 새 요청을 허용한다', async (_label, reply, message) => {
    fetchMock
      .mockResolvedValueOnce(receipt())
      .mockResolvedValueOnce(running())
      .mockResolvedValueOnce(reply());
    await ask();
    await advance();
    expect(text()).toContain(message);
    expect(text()).toContain('마지막으로 확인한 상태: 확인 중');
    expect(text()).toContain('앞서 보낸 요청이 아직 진행 중일 수 있습니다.');
    expect(text()).toContain(QUESTION);
    await advance(60_000);
    expect(reads()).toHaveLength(2);

    const again = deferred();
    fetchMock.mockReturnValueOnce(again.promise);
    await click(RECHECK_READ);
    await click(RECHECK_READ);
    expect(reads()).toHaveLength(3);
    expect(button(RECHECK_READ)!.getAttribute('aria-disabled')).toBe('true');
    expect(button(ASK)!.getAttribute('aria-disabled')).toBe('true');
    await act(async () => again.resolve(reply()));
    expect(text()).toContain(message);
    fetchMock.mockResolvedValueOnce(receipt('9250000000000009'));
    await ask('어제 순매출은?');
    expect(posts()).toHaveLength(2);
  });

  it('다시 읽는 동안 앞 상태를 지우지 않고 한 번에 하나만 읽는다', async () => {
    const slow = deferred();
    fetchMock
      .mockResolvedValueOnce(receipt())
      .mockResolvedValueOnce(running())
      .mockReturnValueOnce(slow.promise);
    await ask();
    await advance(JOB_POLL_INTERVAL_MS - 1);
    expect(reads()).toHaveLength(1);
    const before = text();
    await advance(1);
    expect(reads()).toHaveLength(2);
    expect(text()).toBe(before);
    await advance(60_000);
    expect(reads()).toHaveLength(2);
    await act(async () => slow.resolve(answered()));
    expect(text()).toContain('비교는 아직');
  });

  it('자동 조회는 100회에서 멈추고 다시 확인하면 상한을 새로 센다', async () => {
    fetchMock.mockImplementation(async (_url, init) =>
      init?.method === 'POST' ? receipt() : running(),
    );
    await ask();
    await advance(JOB_POLL_INTERVAL_MS * (MAX_AUTO_READS - 2));
    expect(reads()).toHaveLength(MAX_AUTO_READS - 1);
    expect(text()).not.toContain('아직 끝나지 않았습니다');
    await advance(JOB_POLL_INTERVAL_MS * 5);
    expect(MAX_AUTO_READS).toBe(100);
    expect(reads()).toHaveLength(100);
    expect(text()).toContain('아직 끝나지 않았습니다');
    expect(button(ASK)!.getAttribute('aria-disabled')).toBeNull();
    await click(RECHECK_READ);
    expect(button(RECHECK_READ)).toBeUndefined();
    await advance(JOB_POLL_INTERVAL_MS * 200);
    expect(reads()).toHaveLength(200);
    expect(posts()).toHaveLength(1);
  });

  it('탭이 숨으면 요청과 내용을 지우고, 돌아오면 현재 세션으로 다시 읽은 뒤에만 문장을 보인다', async () => {
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    const change = (state: DocumentVisibilityState) =>
      act(async () => {
        visibility.mockReturnValue(state);
        document.dispatchEvent(new Event('visibilitychange'));
      });
    const stale = deferred();
    const fresh = deferred();
    try {
      fetchMock
        .mockResolvedValueOnce(receipt())
        .mockResolvedValueOnce(running())
        .mockReturnValueOnce(stale.promise)
        .mockReturnValueOnce(fresh.promise);
      await ask();
      await advance();
      await change('hidden');
      expect(reads()[1]?.[1]?.signal?.aborted).toBe(true);
      expect(text()).not.toContain(QUESTION);
      expect(text()).not.toContain('확인 중');
      await advance(60_000);
      expect(reads()).toHaveLength(2);

      await change('visible');
      expect(reads()).toHaveLength(3);
      await act(async () => stale.resolve(answered()));
      expect(text()).not.toContain(QUESTION);
      await act(async () => fresh.resolve(answered()));
      expect(text()).toContain('보낸 질문' + QUESTION);
      expect(posts()).toHaveLength(1);

      act(() => {
        window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
        // 브라우저가 문서를 얼리기 전에 동기로 지워야 한다.
        expect(text()).not.toContain(QUESTION);
        expect(text()).not.toContain('비교는 아직');
      });
    } finally {
      visibility.mockRestore();
    }
  });

  it('상한에서 멈춘 뒤 탭을 오가면 한 번만 읽고 새 요청을 다시 막지 않는다', async () => {
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    try {
      fetchMock.mockImplementation(async (_url, init) =>
        init?.method === 'POST' ? receipt() : running(),
      );
      await ask();
      await advance(JOB_POLL_INTERVAL_MS * MAX_AUTO_READS);
      expect(reads()).toHaveLength(MAX_AUTO_READS);
      for (const state of ['hidden', 'visible'] as const) {
        await act(async () => {
          visibility.mockReturnValue(state);
          document.dispatchEvent(new Event('visibilitychange'));
        });
      }
      await advance(JOB_POLL_INTERVAL_MS * 10);
      expect(reads()).toHaveLength(MAX_AUTO_READS + 1);
      expect(text()).toContain('자동 확인을 멈췄습니다');
      expect(button(ASK)!.getAttribute('aria-disabled')).toBeNull();
    } finally {
      visibility.mockRestore();
    }
  });

  it('화면을 떠나면 접수와 조회를 취소하고 예약을 버린다', async () => {
    const post = deferred();
    fetchMock.mockReturnValueOnce(post.promise);
    await ask();
    await act(async () => root.unmount());
    expect(posts()[0]?.[1]?.signal?.aborted).toBe(true);
    await act(async () => post.resolve(receipt()));
    expect(reads()).toHaveLength(0);

    root = createRoot(container);
    await act(async () => root.render(<HomeSalesInquiry operatorId="105" />));
    fetchMock.mockResolvedValueOnce(receipt()).mockResolvedValueOnce(running());
    await ask();
    await act(async () => root.unmount());
    await advance(60_000);
    expect(reads()).toHaveLength(1);
    root = createRoot(container);
  });
});
