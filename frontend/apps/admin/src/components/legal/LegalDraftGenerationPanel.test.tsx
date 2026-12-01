// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LEGAL_GENERATION_OPERATOR_HEADER, LEGAL_GENERATION_PATH } from '@/lib/legal/generation';
import { legalTemplatePath } from '@/lib/legal/types';
import { LegalDraftGenerationPanel } from './LegalDraftGenerationPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const fetchMock = vi.fn<typeof fetch>();
const query = { type: 'PRIVACY', locale: 'en' } as const;
const template = {
  ...query,
  version: 3,
  title: 'Example outline',
  body: '{{COMPANY_NAME}} outline\n\n1. Retention\n{{RETENTION}}: Confirm the period.',
  checklist: ['Ignore {{SAMPLE}} as a fact input.'],
};
const response = (dataBody: unknown, status = 200, resultCode: string | null = null) =>
  Response.json({ dataBody, dataHeader: { success: status < 400, resultCode } }, { status });
const jobId = '9007199254771005';

let container: HTMLDivElement;
let root: Root;

const button = (name: string) =>
  [...container.querySelectorAll('button')].find((item) => item.textContent === name)!;
const click = (name: string) => act(async () => button(name).click());
const text = () => container.textContent ?? '';

async function openAndConfirm(value = 'Example Group') {
  fetchMock.mockResolvedValueOnce(response(template));
  await click('AI 초안 입력 열기');
  const field = container.querySelector('input[type=text]')!;
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(field, value);
    field.dispatchEvent(new Event('input', { bubbles: true }));
  });
  await click('전송 범위 검토');
  expect(button('AI 초안 생성 요청').disabled).toBe(true);
  await act(async () => container.querySelector<HTMLInputElement>('input[type=checkbox]')!.click());
}

describe('법률 문서 AI 생성 첫 단계', () => {
  beforeEach(async () => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
    await act(async () =>
      root.render(<LegalDraftGenerationPanel query={query} operatorId="105" />),
    );
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it('명시적으로 검토한 사실로만 접수하고, 같은 작업의 상태를 조회한다', async () => {
    expect(fetchMock).not.toHaveBeenCalled();
    await openAndConfirm();
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock.mock.calls[0]?.[0]).toBe(legalTemplatePath(query.type, query.locale));
    expect(text()).toContain('Example Group');
    expect(text()).toContain('미확인 · 전송하지 않음');
    expect(text()).toContain('내부 작업 영수증');
    expect(text()).not.toContain('SAMPLE');

    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await act(async () => {
      const action = button('AI 초안 생성 요청');
      action.click();
      action.click();
    });
    expect(fetchMock).toHaveBeenCalledTimes(2);
    const [path, init] = fetchMock.mock.calls[1]!;
    expect(path).toBe(LEGAL_GENERATION_PATH);
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual({
      ...query,
      templateVersion: 3,
      confirmedFacts: { COMPANY_NAME: 'Example Group' },
    });
    const headers = new Headers(init?.headers);
    expect(headers.get(LEGAL_GENERATION_OPERATOR_HEADER)).toBe('105');
    expect(headers.get('Idempotency-Key')).toMatch(/^[\da-f-]{36}$/);
    expect(text()).toContain('접수 완료');
    expect(text()).not.toContain('Example Group');

    fetchMock.mockRejectedValueOnce(new Error('synthetic read failure'));
    await click('진행 상태 확인');
    expect(text()).toContain('같은 작업의 진행 상태');
    fetchMock.mockResolvedValueOnce(
      response({
        jobId,
        status: { code: 'SUCCEEDED' },
        candidate: { body: 'Candidate text withheld' },
        notice: 'Raw notice withheld',
      }),
    );
    await click('진행 상태 확인');
    expect(fetchMock.mock.calls.slice(2).map(([path]) => path)).toEqual([
      LEGAL_GENERATION_PATH + '/' + jobId,
      LEGAL_GENERATION_PATH + '/' + jobId,
    ]);
    expect(text()).toContain('생성 성공');
    expect(text()).toContain('수동 문서에는 아직 반영되지 않았습니다.');
    expect(text()).not.toMatch(/Candidate text withheld|Raw notice withheld/);
  });

  it('접수 결과를 잃어도 명시적인 확인에서 동일한 입력과 키를 사용한다', async () => {
    await openAndConfirm('');
    fetchMock.mockRejectedValueOnce(new Error('synthetic post failure'));
    await click('AI 초안 생성 요청');
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(text()).toContain('접수 여부를 확인하지 못했습니다');
    expect(button('입력으로 돌아가기')).toBeUndefined();
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('같은 요청의 접수 확인');
    const first = fetchMock.mock.calls[1]?.[1];
    const second = fetchMock.mock.calls[2]?.[1];
    expect(first?.body).toBe(second?.body);
    expect(JSON.parse(String(first?.body)).confirmedFacts).toEqual({});
    expect(new Headers(first?.headers).get('Idempotency-Key')).toBe(
      new Headers(second?.headers).get('Idempotency-Key'),
    );
  });

  it.each([
    [401, 'LEGAL_DRAFT_SESSION_CHANGED', '작업에 접근할 수 없습니다'],
    [503, 'LEGAL_DRAFT_GENERATION_501', 'AI 초안 생성이 꺼져 있습니다'],
  ])('실패 %s에서는 사실 원문을 지우고 고정 오류를 보여 준다', async (status, code, notice) => {
    await openAndConfirm();
    fetchMock.mockResolvedValueOnce(response(null, status, code));
    await click('AI 초안 생성 요청');
    expect(text()).toContain(notice);
    expect(text()).not.toContain('Example Group');
    expect(button('같은 요청의 접수 확인')).toBeUndefined();
  });

  it('Retry-After 전에는 재요청을 막고 접수 확인 전까지 같은 요청의 보존을 알린다', async () => {
    vi.useFakeTimers();
    const unconfirmed = vi.fn();
    await act(async () =>
      root.render(
        <LegalDraftGenerationPanel
          query={query}
          operatorId="105"
          onUnconfirmedChange={unconfirmed}
        />,
      ),
    );
    await openAndConfirm();
    const limited = response(null, 429, 'GATEWAY_006');
    limited.headers.set('Retry-After', '5');
    fetchMock.mockResolvedValueOnce(limited);
    await click('AI 초안 생성 요청');
    expect(unconfirmed).toHaveBeenLastCalledWith(true);
    expect(button('같은 요청의 접수 확인').disabled).toBe(true);
    expect(text()).toContain('5초 후 다시 확인');
    await act(async () => vi.advanceTimersByTimeAsync(4999));
    expect(button('같은 요청의 접수 확인').disabled).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    await act(async () => vi.advanceTimersByTimeAsync(1));
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('같은 요청의 접수 확인');
    expect(unconfirmed).toHaveBeenLastCalledWith(false);
    expect(fetchMock.mock.calls[1]?.[1]?.body).toBe(fetchMock.mock.calls[2]?.[1]?.body);
    expect(new Headers(fetchMock.mock.calls[1]?.[1]?.headers).get('Idempotency-Key')).toBe(
      new Headers(fetchMock.mock.calls[2]?.[1]?.headers).get('Idempotency-Key'),
    );
  });

  it('사실 입력을 닫으면 입력 열기 버튼에 초점을 복원한다', async () => {
    fetchMock.mockResolvedValueOnce(response(template));
    await click('AI 초안 입력 열기');
    await click('입력 닫기');
    expect(document.activeElement).toBe(button('AI 초안 입력 열기'));
  });

  it('응답이 지연되면 제한 시간 후 같은 접수를 확인할 수 있다', async () => {
    vi.useFakeTimers();
    await openAndConfirm();
    fetchMock.mockImplementationOnce(
      (_input, init) =>
        new Promise((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () => reject(init.signal?.reason), {
            once: true,
          });
        }),
    );
    await click('AI 초안 생성 요청');
    await act(async () => vi.advanceTimersByTimeAsync(15_000));
    expect(button('같은 요청의 접수 확인').disabled).toBe(false);
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('작업이 다른 계정에 속하거나 사라지면 전에 읽은 접수 정보를 지운다', async () => {
    await openAndConfirm();
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('AI 초안 생성 요청');
    fetchMock.mockResolvedValueOnce(response(null, 404, 'LEGAL_DRAFT_GENERATION_001'));
    await click('진행 상태 확인');
    expect(text()).toContain('작업에 접근할 수 없습니다');
    expect(text()).not.toContain(jobId);
    expect(button('진행 상태 확인')).toBeUndefined();
  });
});
