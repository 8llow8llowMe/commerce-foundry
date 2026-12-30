import { ApiError } from '@cf/api-client';
import { renderToReadableStream } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { loadAssistantEvidence } from '@/lib/home/assistant-evidence';
import {
  HomeAssistantQuestionEntry,
  HomeOperationsAssistant,
  HomeSalesInquirySection,
} from './HomeOperationsAssistant';

const { cookies, serverFetch } = vi.hoisted(() => ({
  cookies: vi.fn(),
  serverFetch: vi.fn(),
}));

vi.mock('next/headers', () => ({ cookies }));
vi.mock('@/lib/server-api', () => ({ serverFetch }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn() }) }));

const reportId = '4611686018427387904';
const date = '2026-12-02';
const jobId = '4611686018427387905';

function observe(status: string, overrides: Record<string, unknown> = {}) {
  return {
    periodType: { code: 'DAILY', name: '일간', description: '' },
    status: { code: status, name: '표시하지 않을 응답 문구', description: '' },
    startDate: date,
    endDate: date,
    reportId: status === 'GENERATED' ? reportId : null,
    jobId: status === 'NOT_RUN' ? null : jobId,
    sourceFailureDate: status === 'SOURCE_UNAVAILABLE' ? date : null,
    ...overrides,
  };
}

function operator(role: string, sub = '105') {
  const token =
    'e30.' + Buffer.from(JSON.stringify({ role, sub })).toString('base64url') + '.fixture';
  cookies.mockResolvedValue({ get: () => ({ value: token }) });
}

beforeEach(() => {
  vi.resetAllMocks();
  operator('ADMIN');
});

async function renderReport() {
  const stream = await renderToReadableStream(<HomeOperationsAssistant />);
  await stream.allReady;
  return new Response(stream).text();
}

describe('HomeOperationsAssistant', () => {
  it.each([
    ['GENERATED', '정기 리포트가 저장되었습니다.'],
    ['SOURCE_UNAVAILABLE', '일별 집계 원천 조회 실패 기록이 있습니다.'],
    ['IN_PROGRESS', '정기 리포트 생성 작업이 대기 또는 실행 중입니다.'],
    ['FINISHED_WITHOUT_REPORT', '정기 생성 작업은 끝났으며 저장된 리포트가 없습니다.'],
    ['NOT_RUN', '이 날짜의 정기 리포트와 날짜 지정 생성 작업 기록이 없습니다.'],
  ])('서버 관측 코드 %s에 해당하는 근거만 표시한다', async (code, label) => {
    serverFetch.mockResolvedValue(observe(code));
    const html = await renderReport();
    expect(html).toContain(label);
    expect(html).toContain(`dateTime="${date}"`);
    expect(html).not.toContain(jobId);
    expect(html).not.toContain('표시하지 않을 응답 문구');
    if (code === 'GENERATED') expect(html).toContain(`href="/reports/sales/${reportId}"`);
    else expect(html).not.toContain('href=');
    expect(serverFetch).toHaveBeenCalledExactlyOnceWith(
      '/api/v1/admin/reports/sales/scheduled-observation?period=DAILY',
      { cache: 'no-store', signal: expect.any(AbortSignal) },
    );
  });

  it('REPORT_READ가 없는 운영자와 세션을 읽지 못한 경우에는 조회를 시작하지 않는다', async () => {
    operator('STAFF');
    expect(await renderReport()).toContain('조회 권한이 없습니다');
    cookies.mockResolvedValue({ get: () => undefined });
    expect(await renderReport()).toContain('href="/login"');
    expect(serverFetch).not.toHaveBeenCalled();
  });

  it.each([
    ['unauthorized', 401, 'href="/login"'],
    ['forbidden', 403, '조회 권한이 없습니다'],
    ['unavailable', 503, '리포트 상태 다시 불러오기'],
  ] as const)('서버의 %s 응답을 상태 근거 없이 안내한다', async (kind, status, notice) => {
    serverFetch.mockRejectedValue(new ApiError(kind, status, null, null));
    const html = await renderReport();
    expect(html).toContain(notice);
    expect(html).not.toContain('dateTime=');
    expect(html).not.toContain('저장된 리포트 보기');
  });

  it.each([
    observe('FUTURE_CODE'),
    observe('GENERATED', { reportId: 123 }),
    observe('GENERATED', { reportId: 'javascript:alert(1)' }),
    observe('NOT_RUN', { reportId }),
    observe('SOURCE_UNAVAILABLE', { sourceFailureDate: '2026-12-03' }),
    observe('IN_PROGRESS', { endDate: '2026-12-03' }),
    observe('IN_PROGRESS', { startDate: '0000-01-01', endDate: '0000-01-01' }),
    observe('IN_PROGRESS', { periodType: { code: 'WEEKLY' } }),
  ])('확인할 수 없는 응답은 실패로 처리한다', async (payload) => {
    await expect(
      loadAssistantEvidence('MANAGER', vi.fn().mockResolvedValue(payload)),
    ).resolves.toEqual({
      kind: 'error',
    });
  });

  it('질문 접수 칸은 REPORT_READ 역할과 현재 회원 ID가 있을 때만 보인다', async () => {
    const entry = async () => {
      const stream = await renderToReadableStream(await HomeAssistantQuestionEntry());
      await stream.allReady;
      return new Response(stream).text();
    };
    operator('MANAGER');
    const form = await entry();
    expect(form).toContain('aria-label="운영 비서 질문 접수"');
    expect(form).toContain('어제 순매출은 얼마였나요?');
    operator('STAFF');
    const denied = await entry();
    expect(denied).toContain('질문하려면 매출 리포트 조회 권한이 필요합니다.');
    expect(denied).not.toContain('href=');
    operator('ADMIN', 'not-a-member');
    const relogin = await entry();
    expect(relogin).not.toContain('<form');
    expect(relogin).toContain('다시 로그인해 주세요');
    expect(relogin).toContain('href="/login"');
    cookies.mockResolvedValue({ get: () => undefined });
    expect(await entry()).toContain('href="/login"');
    expect(serverFetch).not.toHaveBeenCalled();
  });

  it('매출 문장 질문 구역은 REPORT_READ 역할과 회원 ID를 확인했을 때만 둔다', async () => {
    const section = async () => {
      const stream = await renderToReadableStream(await HomeSalesInquirySection());
      await stream.allReady;
      return new Response(stream).text();
    };
    for (const role of ['ADMIN', 'OWNER', 'MANAGER']) {
      operator(role);
      expect(await section()).toContain('매출을 문장으로 묻기');
    }
    operator('STAFF');
    expect(await section()).toBe('');
    operator('ADMIN', 'not-a-member');
    expect(await section()).toBe('');
    cookies.mockResolvedValue({ get: () => undefined });
    expect(await section()).toBe('');
  });
});
