// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LEGAL_GENERATION_OPERATOR_HEADER, LEGAL_GENERATION_PATH } from '@/lib/legal/generation';
import { rememberReceipt } from '@/lib/legal/generation-receipt';
import { detail } from '@/lib/legal/test-fixtures';
import {
  LEGAL_LIST_PATH,
  legalPath,
  legalRevisionsPath,
  legalTemplatePath,
} from '@/lib/legal/types';
import { LegalDocumentScreen } from './LegalDocumentScreen';
import { LegalDraftGenerationPanel } from './LegalDraftGenerationPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const fetchMock = vi.fn<typeof fetch>();
const query = { type: 'PRIVACY', locale: 'en' } as const;
const template = {
  ...query,
  version: 3,
  templateId: 'legal-privacy-en',
  title: 'Example outline',
  body: '{{COMPANY_NAME}} outline\n\n1. Retention\n{{RETENTION}}: Confirm the period.',
  checklist: ['Ignore {{SAMPLE}} as a fact input.'],
};
const response = (dataBody: unknown, status = 200, resultCode: string | null = null) =>
  Response.json({ dataBody, dataHeader: { success: status < 400, resultCode } }, { status });
const jobId = '9007199254771005';
const candidate = {
  type: { code: query.type, name: '개인정보처리방침', description: '합성 응답' },
  locale: query.locale,
  title: 'Example generated heading',
  body: 'Example text\n<img src=x onerror=alert(1)>\n{{RETENTION}}',
  templateId: template.templateId,
  templateVersion: template.version,
  unresolvedItems: ['RETENTION'],
  reviewChecklist: ['Check the synthetic retention period'],
};
const reviewedAt = '2026-11-03T01:00:00Z';
const success = (reviewedAtValue: string | null = null) =>
  response({
    jobId,
    status: { code: 'SUCCEEDED' },
    candidate,
    reviewedAt: reviewedAtValue,
    notice: 'Raw notice withheld',
  });
const progress = (code: string, notice: string | null = null) =>
  response({ jobId, status: { code }, candidate: null, notice });
const readComparisonBase = () => ({
  form: { title: 'Manual', body: 'Current' },
  version: 12,
  editRevision: 0,
});
const onApply = vi.fn(() => true);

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
    window.sessionStorage.clear();
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
    await act(async () =>
      root.render(
        <LegalDraftGenerationPanel
          query={query}
          operatorId="105"
          readDocumentVersion={() => 12}
          readComparisonBase={readComparisonBase}
          onApply={onApply}
        />,
      ),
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
    fetchMock.mockResolvedValueOnce(success());
    await click('진행 상태 확인');
    expect(fetchMock.mock.calls.slice(2).map(([path]) => path)).toEqual([
      LEGAL_GENERATION_PATH + '/' + jobId,
      LEGAL_GENERATION_PATH + '/' + jobId,
    ]);
    expect(text()).toContain('생성 성공');
    expect(text()).toContain(candidate.body);
    expect(container.querySelector('section[aria-label="미확정 항목"]')?.textContent).toContain(
      'Retention',
    );
    expect(text()).toContain(candidate.reviewChecklist[0]);
    expect(text()).toContain('출처 legal-privacy-en');
    expect(text()).toContain('버전 3');
    expect(text()).not.toContain('Raw notice withheld');
    expect(container.querySelector('img')).toBeNull();
  });

  it('문서 버전을 아직 읽지 못한 동안에는 새 접수를 보내지 않는다', async () => {
    const version = vi.fn<() => number | null | undefined>().mockReturnValue(undefined);
    await act(async () =>
      root.render(
        <LegalDraftGenerationPanel
          query={query}
          operatorId="105"
          readDocumentVersion={version}
          readComparisonBase={readComparisonBase}
          onApply={onApply}
        />,
      ),
    );
    await openAndConfirm();
    await click('AI 초안 생성 요청');
    expect(text()).toContain('열린 문서의 버전을 확인한 뒤');
    expect(fetchMock).toHaveBeenCalledTimes(1);

    version.mockReturnValue(null);
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('AI 초안 생성 요청');
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(
      JSON.parse(window.sessionStorage.getItem('cf-legal-generation:105:PRIVACY:en')!),
    ).toMatchObject({ documentVersion: null });
  });

  it('이 탭의 접수 정보로 본인 작업을 확인하고 실행 중 취소와 종료 상태를 구분한다', async () => {
    await openAndConfirm();
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('AI 초안 생성 요청');

    const stored = Object.values(window.sessionStorage);
    expect(stored).toHaveLength(1);
    expect(JSON.parse(stored[0]!)).toEqual({
      jobId,
      source: { templateId: template.templateId, version: template.version },
      documentVersion: 12,
    });

    await act(async () => root.unmount());
    root = createRoot(container);
    await act(async () =>
      root.render(
        <LegalDraftGenerationPanel
          query={query}
          operatorId="105"
          readDocumentVersion={() => 12}
          readComparisonBase={readComparisonBase}
          onApply={onApply}
        />,
      ),
    );
    expect(fetchMock).toHaveBeenCalledTimes(2);
    fetchMock.mockResolvedValueOnce(progress('RUNNING'));
    await click('이 탭의 최근 작업 확인');
    const [statusPath, statusInit] = fetchMock.mock.calls[2]!;
    expect(statusPath).toBe(LEGAL_GENERATION_PATH + '/' + jobId);
    expect(statusInit).toMatchObject({ method: 'GET', cache: 'no-store' });
    expect(new Headers(statusInit?.headers).get(LEGAL_GENERATION_OPERATOR_HEADER)).toBe('105');

    fetchMock.mockResolvedValueOnce(progress('RUNNING'));
    await act(async () => {
      const cancel = button('작업 취소 요청');
      cancel.click();
      cancel.click();
    });
    expect(fetchMock).toHaveBeenCalledTimes(4);
    const [cancelPath, cancelInit] = fetchMock.mock.calls[3]!;
    expect(cancelPath).toBe(statusPath + '/cancel');
    expect(cancelInit?.method).toBe('POST');
    expect(cancelInit?.body).toBeUndefined();
    const headers = new Headers(cancelInit?.headers);
    expect(headers.get(LEGAL_GENERATION_OPERATOR_HEADER)).toBe('105');
    expect(headers.get('Idempotency-Key')).toBeNull();
    expect(text()).toContain('취소 요청이 접수되었습니다');
    expect(button('작업 취소 요청')).toBeUndefined();
    expect(button('새 생성 준비')).toBeUndefined();

    fetchMock.mockResolvedValueOnce(progress('CANCELLED'));
    await click('진행 상태 확인');
    expect(button('새 생성 준비')).toBeDefined();
    expect(text()).not.toContain('취소 요청이 접수되었습니다');
  });

  it('처음 저장한 버전 0의 작업도 복원하며 취소 요청이 접수되면 다시 보내지 않는다', async () => {
    rememberReceipt('105', query, {
      jobId,
      source: { templateId: template.templateId, version: template.version },
      documentVersion: 0,
    });
    await act(async () =>
      root.render(
        <LegalDraftGenerationPanel
          query={query}
          operatorId="105"
          readDocumentVersion={() => 0}
          readComparisonBase={() => null}
          onApply={onApply}
        />,
      ),
    );
    fetchMock.mockResolvedValueOnce(progress('RUNNING', '취소를 요청했습니다.'));
    await click('이 탭의 최근 작업 확인');
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(text()).toContain('취소 요청이 접수되었습니다');
    expect(button('작업 취소 요청')).toBeUndefined();
  });

  it('불확실한 취소 뒤에는 상태를 먼저 확인하고 재생성에는 최신 템플릿과 새 멱등 키를 사용한다', async () => {
    await openAndConfirm();
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('AI 초안 생성 요청');
    const originalKey = new Headers(fetchMock.mock.calls[1]?.[1]?.headers).get('Idempotency-Key');
    fetchMock.mockResolvedValueOnce(progress('QUEUED'));
    await click('진행 상태 확인');
    fetchMock.mockResolvedValueOnce(response(null, 409, 'LEGAL_DRAFT_GENERATION_005'));
    await click('작업 취소 요청');
    expect(text()).toContain('취소 결과를 확인하지 못했습니다');
    expect(button('작업 취소 요청')).toBeUndefined();

    fetchMock.mockResolvedValueOnce(progress('FAILED'));
    await click('진행 상태 확인');
    fetchMock.mockResolvedValueOnce(response({ ...template, version: 4 }));
    await click('새 생성 준비');
    expect(fetchMock.mock.calls[5]?.[0]).toBe(legalTemplatePath(query.type, query.locale));
    expect((container.querySelector('input[type=text]') as HTMLInputElement).value).toBe('');
    await click('전송 범위 검토');
    expect(button('AI 초안 생성 요청').disabled).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(6);
    await act(async () =>
      container.querySelector<HTMLInputElement>('input[type=checkbox]')!.click(),
    );
    fetchMock.mockResolvedValueOnce(response({ jobId: '9007199254771006' }, 202));
    await click('AI 초안 생성 요청');
    const [path, init] = fetchMock.mock.calls[6]!;
    expect(path).toBe(LEGAL_GENERATION_PATH);
    expect(JSON.parse(String(init?.body))).toEqual({
      ...query,
      templateVersion: 4,
      confirmedFacts: {},
    });
    expect(new Headers(init?.headers).get('Idempotency-Key')).not.toBe(originalKey);
  });

  it('계정이나 열린 문서가 달라지면 저장된 작업을 조회하지 않는다', async () => {
    const saved = {
      jobId,
      source: { templateId: template.templateId, version: template.version },
      documentVersion: 12,
    };
    rememberReceipt('106', query, saved);
    rememberReceipt('105', { ...query, locale: 'ko' }, saved);
    await click('이 탭의 최근 작업 확인');
    expect(text()).toContain('이 탭에서 접수한 작업을 찾을 수 없습니다');
    rememberReceipt('105', query, { ...saved, documentVersion: 11 });
    await click('이 탭의 최근 작업 확인');
    expect(text()).toContain('편집기에 열린 문서 버전이');
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([403, 404])(
    '본인 조회 권한을 잃으면 %s 응답에서 접수 정보를 폐기한다',
    async (status) => {
      rememberReceipt('105', query, {
        jobId,
        source: { templateId: template.templateId, version: template.version },
        documentVersion: 12,
      });
      fetchMock.mockResolvedValueOnce(response(null, status, 'LEGAL_DRAFT_GENERATION_001'));
      await click('이 탭의 최근 작업 확인');
      expect(fetchMock).toHaveBeenCalledTimes(1);
      expect(text()).toContain('작업에 접근할 수 없습니다');
      expect(window.sessionStorage.length).toBe(0);
      expect(button('이 탭의 최근 작업 확인')).toBeUndefined();
    },
  );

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
          readDocumentVersion={() => 12}
          readComparisonBase={readComparisonBase}
          onApply={onApply}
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

  it('창을 벗어나면 후보와 선택을 지우고 본인 작업을 다시 조회한다', async () => {
    await openAndConfirm();
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('AI 초안 생성 요청');
    fetchMock.mockResolvedValueOnce(success());
    await click('진행 상태 확인');
    expect(text()).toContain(candidate.title);
    await act(async () => window.dispatchEvent(new Event('blur')));
    expect(text()).not.toContain(candidate.title);
    expect(button('검토 확인 후 편집기에 반영')).toBeUndefined();
    fetchMock.mockResolvedValueOnce(response(null, 404, 'LEGAL_DRAFT_GENERATION_001'));
    await click('진행 상태 확인');
    expect(text()).not.toContain(jobId);
    expect(text()).toContain('작업에 접근할 수 없습니다');
  });

  it('창을 벗어난 뒤 늦게 도착한 후보 응답을 표시하지 않는다', async () => {
    await openAndConfirm();
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('AI 초안 생성 요청');
    let resolveResult!: (value: Response) => void;
    fetchMock.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveResult = resolve;
        }),
    );
    await click('진행 상태 확인');
    await act(async () => window.dispatchEvent(new Event('blur')));
    await act(async () => resolveResult(success()));
    expect(text()).not.toContain(candidate.title);
    expect(button('검토 확인 후 편집기에 반영')).toBeUndefined();
  });

  async function compareInManualEditor() {
    const documentPath = legalPath(query.type, query.locale);
    fetchMock.mockImplementation(async (input) => {
      if (input === documentPath)
        return response(
          detail({ ...query, version: 12 }, { title: 'Manual title', body: 'Manual body' }),
        );
      if (input === LEGAL_LIST_PATH) return response([]);
      if (input === legalRevisionsPath(query.type, query.locale, 0))
        return response({ contents: [] });
      throw new Error('Unexpected call');
    });
    await act(async () =>
      root.render(<LegalDocumentScreen query={query} generationOperatorId="105" />),
    );
    await openAndConfirm();
    fetchMock.mockResolvedValueOnce(response({ jobId }, 202));
    await click('AI 초안 생성 요청');
    fetchMock.mockResolvedValueOnce(success());
    await click('진행 상태 확인');
    expect(text()).toContain('Manual title');
    expect(text()).toContain('수동 문서 버전 12');
    const selection = [...container.querySelectorAll<HTMLInputElement>('input[type=checkbox]')];
    expect(selection.map((field) => field.checked)).toEqual([false, false, false]);
    const apply = button('검토 확인 후 편집기에 반영');
    expect(apply.disabled).toBe(true);
    await act(async () => {
      selection[0]!.click();
      selection[2]!.click();
    });
    return {
      title: container.querySelector<HTMLInputElement>('form input')!,
      body: container.querySelector<HTMLTextAreaElement>('form textarea')!,
      apply,
    };
  }

  it('명시적인 검토 뒤 선택한 제목만 편집기에 반영하고 저장과 게시는 호출하지 않는다', async () => {
    const editor = await compareInManualEditor();
    fetchMock.mockResolvedValueOnce(success(reviewedAt));
    await click('검토 확인 후 편집기에 반영');
    expect(editor.title.value).toBe(candidate.title);
    expect(editor.body.value).toBe('Manual body');
    expect(text()).toContain(reviewedAt);
    expect(document.activeElement?.textContent).toBe('AI 문서 초안 생성');
    expect(
      fetchMock.mock.calls
        .filter(([, init]) => init?.method && init.method !== 'GET')
        .map(([path, init]) => [path, init?.method]),
    ).toEqual([
      [LEGAL_GENERATION_PATH, 'POST'],
      [LEGAL_GENERATION_PATH + '/' + jobId + '/review', 'POST'],
    ]);
  });

  it('검토 확인 응답에 다른 후보가 오면 후보를 지우고 수동 편집 내용을 보존한다', async () => {
    const editor = await compareInManualEditor();
    fetchMock.mockResolvedValueOnce(
      response({
        jobId,
        status: { code: 'SUCCEEDED' },
        reviewedAt,
        candidate: { ...candidate, title: 'Changed candidate' },
      }),
    );
    await click('검토 확인 후 편집기에 반영');
    expect(editor.title.value).toBe('Manual title');
    expect(editor.body.value).toBe('Manual body');
    expect(text()).toContain('후보가 변경되었거나 검토 확인을 받지 못했습니다');
    expect(text()).not.toContain(candidate.title);
    expect(text()).not.toContain('Changed candidate');
  });

  it('검토 응답을 기다리며 수동 입력이 바뀌면 반영 대신 재비교를 요청한다', async () => {
    const editor = await compareInManualEditor();
    let resolveReview!: (value: Response) => void;
    fetchMock.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveReview = resolve;
        }),
    );
    await click('검토 확인 후 편집기에 반영');
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
        editor.title,
        'Changed while reviewing',
      );
      editor.title.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => resolveReview(success(reviewedAt)));
    expect(editor.title.value).toBe('Changed while reviewing');
    expect(editor.body.value).toBe('Manual body');
    expect(text()).toContain('진행 상태를 다시 확인한 뒤 비교');
    expect(text()).not.toContain(candidate.title);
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
