// @vitest-environment jsdom
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import {
  ASSISTANT_QUESTION_PATH,
  INTAKE_DISABLED,
  INTAKE_UNKNOWN,
} from '@/lib/assistant/question-intake';
import { HomeAssistantQuestionIntake } from './HomeAssistantQuestionIntake';

const { push } = vi.hoisted(() => ({ push: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push }) }));
vi.mock('next/link', () => ({
  // prefetch 는 next/link 전용 속성이라 <a> 로 넘기지 않는다.
  default: ({ href, className, children }: ComponentProps<'a'>) => (
    <a href={href} className={className}>
      {children}
    </a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const fetchMock = vi.fn<typeof fetch>();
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
const questionId = '4611686018427387905';
const observation = (period = 'DAILY', extra: Record<string, unknown> = {}) => {
  const dates = {
    DAILY: ['2026-12-02', '2026-12-02'],
    WEEKLY: ['2026-11-23', '2026-11-29'],
    MONTHLY: ['2026-11-01', '2026-11-30'],
  }[period]!;
  return envelope({
    periodType: { code: period, name: '', description: '' },
    startDate: dates[0],
    endDate: dates[1],
    status: { code: 'GENERATED', name: '', description: '' },
    reportId: '71',
    jobId: '72',
    sourceFailureDate: null,
    ...extra,
  });
};
const receipt = (period = 'DAILY', currency = 'KRW', replayed = false) => {
  const dates = { DAILY: '2026-12-02', WEEKLY: '2026-11-23' }[period]!;
  return envelope(
    {
      questionId,
      replayed,
      periodType: { code: period, name: '', description: '' },
      startDate: dates,
      endDate: period === 'DAILY' ? dates : '2026-11-29',
      zone: 'Asia/Seoul',
      currency,
    },
    202,
  );
};

let container: HTMLDivElement;
let root: Root;

const button = (name: string) =>
  [...container.querySelectorAll('button')].find((item) => item.textContent === name);
const click = (name: string) => act(async () => button(name)!.click());
const choose = (value: string) =>
  act(async () => container.querySelector<HTMLInputElement>(`input[value="${value}"]`)!.click());
const text = () => container.textContent ?? '';
const posts = () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST');
const sent = (index: number) => {
  const init = posts()[index]![1]!;
  return {
    key: new Headers(init.headers).get('idempotency-key'),
    body: JSON.parse(String(init.body)) as Record<string, string>,
  };
};

async function render(canOpenReports = true) {
  await act(async () =>
    root.render(<HomeAssistantQuestionIntake operatorId="105" canOpenReports={canOpenReports} />),
  );
}

describe('HomeAssistantQuestionIntake', () => {
  beforeEach(async () => {
    push.mockReset();
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
    await render();
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });

  it('정해진 질문과 통화를 고르고 접수되면 결과 화면으로 이동한다', async () => {
    expect(text()).toContain('지금은 정해진 질문만 할 수 있습니다');
    expect(container.querySelectorAll('fieldset legend')).toHaveLength(2);
    expect(container.querySelector<HTMLInputElement>('input[value="KRW"]')!.checked).toBe(true);

    await choose('WEEKLY');
    await choose('USD');
    fetchMock.mockResolvedValueOnce(observation('WEEKLY'));
    fetchMock.mockResolvedValueOnce(receipt('WEEKLY', 'USD'));
    await click('질문 보내기');

    expect(fetchMock.mock.calls[0]?.[0]).toBe(
      '/api/v1/admin/reports/sales/scheduled-observation?period=WEEKLY',
    );
    expect(posts()[0]?.[0]).toBe(ASSISTANT_QUESTION_PATH);
    expect(sent(0).body).toEqual({
      periodType: 'WEEKLY',
      date: '2026-11-23',
      currency: 'USD',
      sourceSalesReportJobId: '72',
    });
    expect(sent(0).key).toMatch(/^[0-9a-f-]{36}$/);
    expect(push).toHaveBeenCalledExactlyOnceWith('/assistant/questions/' + questionId);
    expect(text()).toContain('질문 결과 화면을 여는 중입니다.');
  });

  it('두 번 눌러도 요청은 한 번만 나간다', async () => {
    fetchMock.mockResolvedValueOnce(observation()).mockResolvedValueOnce(receipt());
    await act(async () => {
      const action = button('질문 보내기')!;
      action.click();
      action.click();
    });
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(posts()).toHaveLength(1);
    expect(push).toHaveBeenCalledTimes(1);
  });

  it('기능이 꺼져 있으면 쉬운 안내만 남기고 다시 보낼 수 없게 한다', async () => {
    fetchMock
      .mockResolvedValueOnce(observation())
      .mockResolvedValueOnce(envelope(null, 503, 'OPERATIONS_ASSISTANT_502'));
    await click('질문 보내기');
    expect(text()).toContain(INTAKE_DISABLED);
    expect(button('질문 보내기')).toBeUndefined();
    expect(container.querySelector('input')).toBeNull();
    expect(text()).not.toContain('OPERATIONS_ASSISTANT');
    expect(text()).not.toContain('서버 원문');
    expect(document.activeElement?.textContent).toBe(INTAKE_DISABLED);
  });

  it('권한이 없으면 권한 안내로 잠근다', async () => {
    fetchMock
      .mockResolvedValueOnce(observation())
      .mockResolvedValueOnce(envelope(null, 403, 'SECURITY_005'));
    await click('질문 보내기');
    expect(text()).toContain(FORBIDDEN_INLINE);
    expect(button('질문 보내기')).toBeUndefined();
  });

  it('로그인이 끝났으면 다시 로그인 링크를 보인다', async () => {
    fetchMock.mockResolvedValueOnce(envelope(null, 401, 'AUTH_001'));
    await click('질문 보내기');
    expect(container.querySelector('a')?.getAttribute('href')).toBe('/login');
    expect(posts()).toHaveLength(0);
  });

  it('결과를 모르면 같은 키 · 같은 본문으로만 다시 확인한다', async () => {
    fetchMock
      .mockResolvedValueOnce(observation())
      .mockResolvedValueOnce(envelope(null, 502, 'GATEWAY_002'));
    await click('질문 보내기');
    expect(text()).toContain(INTAKE_UNKNOWN);
    expect(button('질문 보내기')).toBeUndefined();
    expect(push).not.toHaveBeenCalled();

    fetchMock.mockResolvedValueOnce(receipt('DAILY', 'KRW', true));
    await click('접수 결과 다시 확인');
    expect(fetchMock).toHaveBeenCalledTimes(3);
    expect(posts()).toHaveLength(2);
    expect(sent(1)).toEqual(sent(0));
    expect(push).toHaveBeenCalledExactlyOnceWith('/assistant/questions/' + questionId);
  });

  it('저장 실패(503) 뒤에도 같은 시도를 다시 보낸다', async () => {
    fetchMock
      .mockResolvedValueOnce(observation())
      .mockResolvedValueOnce(envelope(null, 503, 'OPERATIONS_ASSISTANT_503'))
      .mockResolvedValueOnce(receipt());
    await click('질문 보내기');
    await click('접수 결과 다시 확인');
    expect(sent(1)).toEqual(sent(0));
  });

  it('선택을 바꾸면 보관한 시도를 버리고 새 키로 보낸다', async () => {
    fetchMock.mockResolvedValueOnce(observation()).mockRejectedValueOnce(new TypeError('끊김'));
    await click('질문 보내기');
    expect(text()).toContain(INTAKE_UNKNOWN);

    await choose('USD');
    expect(text()).not.toContain(INTAKE_UNKNOWN);
    fetchMock.mockResolvedValueOnce(observation()).mockResolvedValueOnce(receipt('DAILY', 'USD'));
    await click('질문 보내기');
    expect(fetchMock).toHaveBeenCalledTimes(4);
    expect(sent(1).key).not.toBe(sent(0).key);
    expect(sent(1).body.currency).toBe('USD');
  });

  it('처리되지 않은 4xx 뒤에는 새 키로 다시 보낸다', async () => {
    fetchMock
      .mockResolvedValueOnce(observation())
      .mockResolvedValueOnce(envelope(null, 409, 'OPERATIONS_ASSISTANT_002'))
      .mockResolvedValueOnce(observation())
      .mockResolvedValueOnce(receipt());
    await click('질문 보내기');
    expect(text()).toContain('새 질문으로 접수');
    await click('질문 보내기');
    expect(sent(1).body).toEqual(sent(0).body);
    expect(sent(1).key).not.toBe(sent(0).key);
  });

  it('요청 제한 중에는 다시 눌러도 보내지 않는다', async () => {
    fetchMock
      .mockResolvedValueOnce(observation())
      .mockResolvedValueOnce(envelope(null, 429, 'GATEWAY_006', { 'Retry-After': '30' }));
    await click('질문 보내기');
    expect(text()).toContain('잠시 후 다시 보낼 수 있습니다');
    expect(button('질문 보내기')!.getAttribute('aria-disabled')).toBe('true');
    await click('질문 보내기');
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it.each([{ jobId: null }, { status: { code: 'IN_PROGRESS' }, reportId: null }])(
    '저장된 리포트 근거가 없으면 접수하지 않고 안내한다 %j',
    async (extra) => {
      fetchMock.mockResolvedValueOnce(observation('DAILY', extra));
      await click('질문 보내기');
      expect(text()).toContain('이 기간에 저장된 매출 리포트가 없어 아직 답할 수 없습니다.');
      expect(container.querySelector('a')?.getAttribute('href')).toBe('/reports/sales');
      expect(posts()).toHaveLength(0);
      expect(text()).not.toContain('72');
    },
  );

  it('매출 리포트 화면 권한이 없으면 링크를 보이지 않는다', async () => {
    await render(false);
    fetchMock.mockResolvedValueOnce(observation('DAILY', { jobId: null }));
    await click('질문 보내기');
    expect(text()).toContain('저장된 매출 리포트가 없어');
    expect(container.querySelector('a')).toBeNull();
  });

  it('화면을 떠나면 진행 중인 요청을 취소한다', async () => {
    let signal: AbortSignal | null | undefined;
    fetchMock.mockImplementationOnce((_input, init) => {
      signal = init?.signal;
      return new Promise<Response>((_resolve, reject) =>
        init?.signal?.addEventListener('abort', () => reject(init.signal!.reason)),
      );
    });
    await click('질문 보내기');
    expect(text()).toContain('매출 리포트를 확인하는 중입니다.');
    await act(async () => root.unmount());
    expect(signal?.aborted).toBe(true);
    root = createRoot(container);
  });
});
