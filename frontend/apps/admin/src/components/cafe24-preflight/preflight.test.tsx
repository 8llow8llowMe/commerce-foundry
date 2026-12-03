// @vitest-environment jsdom

import { act, type ComponentProps, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { JobDetailView } from '@/components/job/JobDetailView';
import { JobList } from '@/components/job/JobList';
import {
  preflightAccess,
  PREFLIGHT_JOBS_HREF,
  PREFLIGHT_OPERATOR_HEADER,
  PREFLIGHT_REGISTRATION_PATH,
  PREFLIGHT_SESSION_CHANGED,
  PREFLIGHT_TYPE,
} from '@/lib/cafe24-preflight/contract';
import { DEFAULT_QUERY } from '@/lib/job/query';
import { trackedJobs, TRACKED_JOBS_KEY } from '@/lib/job/tracked-jobs';
import { PreflightJobResult } from './PreflightJobResult';
import { PreflightRegistration } from './PreflightRegistration';

vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const SOURCE = '01970000-0000-7000-8000-000000000001';
const OPERATOR = '4611686018427387930';
const JOB = '4611686018427387931';
const RESULT_PATH = `/api/v1/admin/jobs/${JOB}/result-download`;
const SIGNED_URL = 'https://files.example.test/download?signature=synthetic';
const job = {
  jobId: JOB,
  type: PREFLIGHT_TYPE,
  typeName: '상품 CSV 사전 검증',
  status: { code: 'SUCCEEDED', name: '성공', description: '' },
  progressPercent: 100,
  progressMessage: null,
  notice: null,
  cancellable: false,
  requestedAt: '2026-01-13T00:00:00Z',
  finishedAt: '2026-01-13T00:01:00Z',
};
const downloadResult = () => ({
  url: SIGNED_URL,
  fileName: 'cafe24-product-preflight.json',
  contentType: 'application/json',
  sizeBytes: 128,
  expiresAt: new Date(Date.now() + 30_000).toISOString(),
});

function reply(dataBody: unknown, status = 200, code: string | null = null, headers?: HeadersInit) {
  return Response.json(
    {
      dataHeader: { success: status < 400, resultCode: code, resultMessage: 'internal fixture' },
      dataBody,
    },
    { status, headers },
  );
}

describe('상품 CSV 사전 검증', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let host: HTMLElement;
  let root: Root;

  beforeEach(() => {
    sessionStorage.clear();
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    host = document.createElement('div');
    document.body.append(host);
    root = createRoot(host);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    trackedJobs.untrack(JOB);
    host.remove();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  const render = (content: ReactNode) => act(async () => root.render(content));
  const renderForm = (operator = OPERATOR) =>
    render(<PreflightRegistration key={operator} operatorId={operator} />);
  const setSource = (value: string) =>
    act(async () => {
      const input = host.querySelector<HTMLInputElement>('#preflight-source-id')!;
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
  const dispatchSubmit = () =>
    host
      .querySelector('form')!
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  const submit = () => act(async () => void dispatchSubmit());
  const clickResult = () => act(async () => host.querySelector('button')!.click());

  it.each([
    ['ADMIN', true, true],
    ['OWNER', true, true],
    ['MANAGER', true, false],
    ['STAFF', false, false],
    [null, false, false],
  ] as const)('%s의 Jobs 진입 링크를 이중 권한에 맞춰 노출한다', async (role, read, register) => {
    fetchMock.mockResolvedValue(reply({ contents: [], totalPages: 0, totalElements: 0 }));
    await render(
      <JobList query={DEFAULT_QUERY} preflightAccess={preflightAccess(role, OPERATOR)} />,
    );
    expect(Boolean(host.querySelector(`a[href="${PREFLIGHT_JOBS_HREF}"]`))).toBe(read);
    expect(Boolean(host.querySelector('a[href="/jobs/cafe24-preflight"]'))).toBe(register);
  });

  it.each(['019ABCDE-0000-7000-8000-000000000001', 'https://example.test/a.csv'])(
    '정해진 입력 ID 형식이 아니면 거절한다',
    async (value) => {
      await renderForm();
      await setSource(value);
      await submit();
      expect(host.textContent).toContain('입력 ID의 형식을 확인해 주세요.');
      expect(fetchMock).not.toHaveBeenCalled();
    },
  );

  it('두 번 제출해도 202 등록을 한 번 보내고 작업 상세에 연결한다', async () => {
    let resolve!: (response: Response) => void;
    fetchMock.mockImplementationOnce(
      () =>
        new Promise((done) => {
          resolve = done;
        }),
    );
    const track = vi.spyOn(trackedJobs, 'track');

    await renderForm();
    await setSource(SOURCE);
    await act(async () => {
      dispatchSubmit();
      dispatchSubmit();
    });

    expect(fetchMock).toHaveBeenCalledOnce();
    const [path, init] = fetchMock.mock.calls[0]!;
    const headers = new Headers(init?.headers);
    expect(path).toBe(PREFLIGHT_REGISTRATION_PATH);
    expect(headers.get(PREFLIGHT_OPERATOR_HEADER)).toBe(OPERATOR);
    expect(headers.get('Idempotency-Key')).toMatch(/^[a-z0-9][a-z0-9_-]{15,79}$/i);
    expect(JSON.parse(String(init?.body))).toEqual({ sourceId: SOURCE, encoding: 'UTF_8' });
    await act(async () => resolve(reply({ jobId: JOB }, 202)));

    expect(track).toHaveBeenCalledWith(JOB);
    expect(host.querySelector(`a[href="/jobs/${JOB}"]`)).not.toBeNull();
    expect(JSON.parse(sessionStorage.getItem(TRACKED_JOBS_KEY)!)).toEqual([JOB]);
    expect(sessionStorage.length).toBe(1);
  });

  it.each([
    [400, 'MIGRATION_004', '입력 ID와 CSV 인코딩을 확인해 주세요.'],
    [400, 'MIGRATION_007', '준비된 CSV 파일의 크기는 1바이트 이상 1 MiB 이하여야 합니다.'],
    [401, PREFLIGHT_SESSION_CHANGED, '로그인 계정이 바뀌었습니다.'],
    [403, 'SECURITY_005', '권한이 없어 처리하지 못했습니다.'],
    [404, 'MIGRATION_006', '준비된 입력 파일을 찾을 수 없습니다.'],
    [409, 'MIGRATION_009', '등록 요청이 충돌했습니다.'],
    [410, 'MIGRATION_005', '준비된 입력 파일의 사용 기간이 지났습니다.'],
    [503, 'MIGRATION_501', '사전 검증 서비스에 일시적인 문제가 있습니다.'],
  ])('등록 HTTP %s를 정제된 문구로 표시한다', async (status, code, message) => {
    fetchMock.mockResolvedValueOnce(reply(null, status, code));
    await renderForm();
    await setSource(SOURCE);
    await submit();
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(message);
    expect(host.textContent).not.toContain('internal fixture');
  });

  it('429 대기 후 같은 입력·인코딩·멱등 키만 재전송한다', async () => {
    vi.useFakeTimers();
    fetchMock
      .mockResolvedValueOnce(reply(null, 429, 'RATE_LIMITED', { 'Retry-After': '5' }))
      .mockResolvedValueOnce(reply({ jobId: JOB }, 202));
    await renderForm();
    await setSource(SOURCE);
    await act(async () => {
      const select = host.querySelector('select')!;
      select.value = 'MS949';
      select.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await submit();
    expect(host.querySelector<HTMLInputElement>('input')?.disabled).toBe(true);
    expect(host.querySelector('button')?.disabled).toBe(true);
    await submit();
    expect(fetchMock).toHaveBeenCalledOnce();

    await act(async () => vi.advanceTimersByTimeAsync(5_000));
    expect(host.querySelector('button')?.disabled).toBe(false);
    await submit();
    const requests = fetchMock.mock.calls.map(([, init]) => ({
      body: JSON.parse(String(init?.body)),
      key: new Headers(init?.headers).get('Idempotency-Key'),
    }));
    expect(requests[1]).toEqual(requests[0]);
    expect(requests[0]?.body.encoding).toBe('MS949');
  });

  it.each(['network', 'invalid receipt'])(
    '접수 불명(%s)은 계정별 표시를 남기고 새 요청을 잠근다',
    async (kind) => {
      if (kind === 'network') fetchMock.mockRejectedValueOnce(new TypeError('internal fixture'));
      else fetchMock.mockResolvedValueOnce(reply({ jobId: Number(JOB) }, 202));

      await renderForm();
      await setSource(SOURCE);
      await submit();
      expect(host.textContent).toContain('접수 여부를 확인할 수 없습니다');
      expect(host.querySelector('form')).toBeNull();
      expect(sessionStorage.length).toBe(1);
      expect(sessionStorage.getItem(sessionStorage.key(0)!)).toBe('1');

      await renderForm('200');
      expect(host.querySelector('form')).not.toBeNull();
      await renderForm();
      expect(host.querySelector('form')).toBeNull();
      expect(host.querySelector('button')?.disabled).toBe(true);
      const review = host.querySelector<HTMLAnchorElement>(`a[href="${PREFLIGHT_JOBS_HREF}"]`)!;
      review.addEventListener('click', (event) => event.preventDefault());
      await act(async () => review.click());
      await act(async () => host.querySelector('button')!.click());
      expect(host.querySelector<HTMLInputElement>('input')?.value).toBe('');
      expect(fetchMock).toHaveBeenCalledOnce();
    },
  );

  it.each([
    [job, OPERATOR, true],
    [{ ...job, type: 'SALES_REPORT' }, OPERATOR, false],
    [{ ...job, status: { ...job.status, code: 'FAILED' } }, OPERATOR, false],
    [{ ...job, jobId: '200' }, OPERATOR, false],
    [job, null, false],
  ] as const)(
    '현재 사전 검증 성공 작업과 조회 권한이 있을 때만 결과를 보여 준다',
    async (item, actor, visible) => {
      fetchMock.mockResolvedValueOnce(reply(item));
      await render(<JobDetailView jobId={JOB} preflightReader={actor} />);
      expect(host.textContent?.includes('검증 결과 다운로드')).toBe(visible);
      expect(fetchMock.mock.calls.some(([path]) => path === RESULT_PATH)).toBe(false);
    },
  );

  it('클릭한 때만 링크를 발급하고 임시 앵커를 사용한 뒤 제거한다', async () => {
    fetchMock.mockResolvedValueOnce(reply(downloadResult()));
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      expect(this.href).toBe(SIGNED_URL);
      expect(this.rel).toBe('noopener noreferrer');
      expect(this.referrerPolicy).toBe('no-referrer');
      expect(this.hasAttribute('download')).toBe(true);
      expect(this.hasAttribute('target')).toBe(false);
    });
    await render(<PreflightJobResult jobId={JOB} operatorId={OPERATOR} />);
    expect(fetchMock).not.toHaveBeenCalled();

    await clickResult();
    expect(fetchMock).toHaveBeenCalledOnce();
    expect(fetchMock.mock.calls[0]?.[0]).toBe(RESULT_PATH);
    expect(fetchMock.mock.calls[0]?.[1]?.method).toBe('POST');
    expect(new Headers(fetchMock.mock.calls[0]?.[1]?.headers).get(PREFLIGHT_OPERATOR_HEADER)).toBe(
      OPERATOR,
    );
    expect(click).toHaveBeenCalledOnce();
    expect(document.querySelector(`a[href="${SIGNED_URL}"]`)).toBeNull();
    expect(host.textContent).not.toContain(SIGNED_URL);
  });

  it.each([
    [403, 'SECURITY_005', '권한이 없어 처리하지 못했습니다.'],
    [404, 'JOB_004', '다운로드할 사전 검증 결과를 찾을 수 없습니다.'],
    [410, 'JOB_023', '사전 검증 결과의 보관 기간이 지났습니다.'],
    [503, 'JOB_501', '결과를 다운로드하지 못했습니다.'],
  ])('결과 HTTP %s를 원문 없이 안내한다', async (status, code, message) => {
    fetchMock.mockResolvedValueOnce(reply(null, status, code));
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click');
    await render(<PreflightJobResult jobId={JOB} operatorId={OPERATOR} />);
    await clickResult();
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(message);
    expect(host.textContent).not.toContain('internal fixture');
    expect(click).not.toHaveBeenCalled();
  });

  it('결과 발급이 429이면 Retry-After가 지나기 전에는 다시 발급하지 않는다', async () => {
    vi.useFakeTimers();
    fetchMock
      .mockResolvedValueOnce(reply(null, 429, 'RATE_LIMITED', { 'Retry-After': '4' }))
      .mockResolvedValueOnce(reply(downloadResult()));
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    await render(<PreflightJobResult jobId={JOB} operatorId={OPERATOR} />);
    await clickResult();
    expect(host.textContent).toContain('기다린 뒤 결과를 다시 요청할 수 있습니다.');
    expect(host.querySelector('button')?.disabled).toBe(true);
    await clickResult();
    await act(async () => vi.advanceTimersByTimeAsync(3_999));
    expect(fetchMock).toHaveBeenCalledOnce();
    expect(click).not.toHaveBeenCalled();

    await act(async () => vi.advanceTimersByTimeAsync(1));
    await clickResult();
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(click).toHaveBeenCalledOnce();
  });

  it.each([
    { url: 'javascript:alert(1)' },
    { url: 'https://id:secret@files.example.test/' },
    { expiresAt: '2000-01-01T00:00:00Z' },
    { sizeBytes: -1 },
    { sizeBytes: 10 * 1024 * 1024 + 1 },
    { fileName: 'source.csv' },
    { contentType: 'text/html' },
  ])('유효하지 않은 결과 링크를 열지 않는다', async (patch) => {
    fetchMock.mockResolvedValueOnce(reply({ ...downloadResult(), ...patch }));
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click');
    await render(<PreflightJobResult jobId={JOB} operatorId={OPERATOR} />);
    await clickResult();
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(
      '결과를 다운로드하지 못했습니다.',
    );
    expect(click).not.toHaveBeenCalled();
  });
});
