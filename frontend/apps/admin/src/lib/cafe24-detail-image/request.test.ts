// @vitest-environment jsdom

import { ApiError } from '@cf/api-client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import {
  APPLY_JOBS_HREF,
  APPLY_PATH,
  DETAIL_IMAGE_OPERATOR_HEADER,
  DETAIL_IMAGE_SESSION_CHANGED,
  DETAIL_IMAGES_HREF,
  imageViewsPath,
  TRANSFER_JOBS_HREF,
  TRANSFER_PATH,
} from './contract';
import {
  issueImageViews,
  registerApply,
  registerIssue,
  registerTransfer,
  viewIssue,
} from './request';

const JOB = '4611686018427387905';
const OPERATOR = '4611686018427387930';
const KEY = '00000000-0000-4000-8000-000000000001';
const fetchMock = vi.fn<typeof fetch>();
const reply = (dataBody: unknown, status = 200) =>
  Response.json(
    { dataHeader: { success: true, resultCode: null, resultMessage: null }, dataBody },
    { status },
  );
const failure = (status: number, code: string | null, message = `서버 문구 ${status}`) =>
  new ApiError('server', status, code, message);

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal('fetch', fetchMock);
});
afterEach(() => vi.unstubAllGlobals());

describe('등록 요청', () => {
  it.each([
    [registerTransfer, '7301', TRANSFER_PATH, { productId: '7301' }],
    [registerApply, JOB, APPLY_PATH, { transferJobId: JOB, privacyReviewed: true }],
  ])('본문 · 멱등 키 · 화면 계정을 싣는다', async (send, id, path, body) => {
    fetchMock.mockResolvedValueOnce(reply({ jobId: '99' }, 202));
    await expect(send({ id, key: KEY }, OPERATOR)).resolves.toBe('99');
    const [url, init] = fetchMock.mock.calls[0]!;
    const headers = new Headers(init?.headers);
    expect(url).toBe(path);
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual(body);
    expect(headers.get('Idempotency-Key')).toBe(KEY);
    expect(headers.get(DETAIL_IMAGE_OPERATOR_HEADER)).toBe(OPERATOR);
  });

  it.each([
    [200, { jobId: '99' }],
    [202, { jobId: 99 }],
    [202, { jobId: '0' }],
    [202, null],
  ])('HTTP %s 와 %j 는 접수로 보지 않는다', async (status, data) => {
    fetchMock.mockResolvedValueOnce(reply(data, status));
    const cause = await registerApply({ id: JOB, key: KEY }, OPERATOR).catch((e: unknown) => e);
    expect(registerIssue(cause)).toEqual({ kind: 'unknown' });
  });
});

it('계약과 다른 확인 주소 응답의 오류에 주소가 없다', async () => {
  const secret = 'https://id:synthetic-signature@staging.example.test/1';
  fetchMock.mockResolvedValueOnce(
    reply({
      transferJobId: JOB,
      expiresAt: '2026-12-03T03:01:00Z',
      images: [{ sourceSha256: '0'.repeat(64), contentType: 'image/png', url: secret }],
    }),
  );
  const cause = await issueImageViews(JOB, OPERATOR, new AbortController().signal).catch(
    (e: unknown) => e,
  );
  expect(cause).toBeInstanceOf(ApiError);
  const error = cause as ApiError;
  expect(error.cause).toBeUndefined();
  expect([error.message, error.stack, JSON.stringify(error)].join()).not.toContain('synthetic');
  expect(viewIssue(error).kind).toBe('error');
  expect(fetchMock.mock.calls[0]?.[0]).toBe(imageViewsPath(JOB));
  expect(fetchMock.mock.calls[0]?.[1]).toMatchObject({ method: 'POST', cache: 'no-store' });
});

const GONE = '가져온 이미지의 보관 기간이 지났습니다.';
const DISABLED = '카페24 상세 이미지 이관 기능이 꺼져 있습니다.';
const LOGIN = '이 화면을 연 계정으로 다시 로그인한 뒤';

describe('확인 주소 발급 오류', () => {
  it.each([
    [410, 'MIGRATION_030', 'gone', GONE, DETAIL_IMAGES_HREF],
    [409, 'MIGRATION_017', 'blocked', DISABLED, undefined],
    [503, 'MIGRATION_514', 'error', '저장된 이미지를 볼 주소를 만들지 못했습니다.', undefined],
    [400, 'MIGRATION_198', 'blocked', '가져오기 작업 번호가 올바르지 않습니다.', undefined],
    [400, 'MIGRATION_107', 'blocked', '가져오기 작업 번호가 올바르지 않습니다.', undefined],
    [404, 'MIGRATION_021', 'blocked', '성공한 가져오기 작업을 찾을 수 없습니다.', undefined],
    [409, 'MIGRATION_022', 'blocked', '반영할 것이 없습니다.', undefined],
    [409, 'MIGRATION_023', 'blocked', '서버 문구 409', DETAIL_IMAGES_HREF],
    [401, DETAIL_IMAGE_SESSION_CHANGED, 'error', LOGIN, undefined],
    [401, 'AUTH_001', 'error', LOGIN, undefined],
    [403, 'SECURITY_005', 'blocked', FORBIDDEN_INLINE, undefined],
    [500, null, 'error', '주소를 받지 못했습니다.', undefined],
    [503, 'BFF_002', 'error', '주소를 받지 못했습니다.', undefined],
    [410, 'OTHER', 'error', '주소를 받지 못했습니다.', undefined],
    // 상태와 코드가 어긋나면 아는 오류로 보지 않는다
    [503, 'MIGRATION_030', 'error', '주소를 받지 못했습니다.', undefined],
  ])('HTTP %s %s → %s', (status, code, kind, message, href) => {
    const issue = viewIssue(failure(status, code));
    expect(issue).toMatchObject({ kind, message: expect.stringContaining(message) });
    expect('link' in issue ? issue.link?.href : undefined).toBe(href);
    expect(JSON.stringify(issue)).not.toMatch(/MIGRATION_|BFF_/);
  });

  it('429 는 Retry-After 동안 기다린다', () => {
    expect(viewIssue(new ApiError('rateLimited', 429, 'GATEWAY_006', null, [], 7))).toEqual({
      kind: 'limited',
      waitMs: 7000,
    });
  });
});

describe('등록 오류', () => {
  it.each([
    [410, 'MIGRATION_030', 'gone', GONE, DETAIL_IMAGES_HREF],
    [409, 'MIGRATION_017', 'blocked', DISABLED, undefined],
    [409, 'MIGRATION_018', 'error', '서버 문구 409', TRANSFER_JOBS_HREF],
    [409, 'MIGRATION_024', 'error', '서버 문구 409', APPLY_JOBS_HREF],
    [404, 'MIGRATION_021', 'blocked', '성공한 가져오기 작업을 찾을 수 없습니다.', undefined],
    [409, 'MIGRATION_022', 'blocked', '반영할 것이 없습니다.', undefined],
    [409, 'MIGRATION_023', 'blocked', '서버 문구 409', DETAIL_IMAGES_HREF],
    [401, DETAIL_IMAGE_SESSION_CHANGED, 'error', LOGIN, undefined],
    [401, null, 'error', LOGIN, undefined],
    [403, null, 'blocked', FORBIDDEN_INLINE, undefined],
    [400, 'MIGRATION_100', 'error', '요청이 접수되지 않았습니다.', undefined],
    [404, 'GATEWAY_001', 'error', '요청이 접수되지 않았습니다.', undefined],
    [409, 'OTHER', 'error', '요청이 접수되지 않았습니다.', undefined],
    [410, 'OTHER', 'error', '요청이 접수되지 않았습니다.', undefined],
  ])('HTTP %s %s → %s', (status, code, kind, message, href) => {
    const issue = registerIssue(failure(status, code));
    expect(issue).toMatchObject({ kind, message: expect.stringContaining(message) });
    expect('link' in issue ? issue.link?.href : undefined).toBe(href);
  });

  it.each([
    ['500', failure(500, null)],
    ['502', failure(502, null)],
    ['503 등록 장애', failure(503, 'MIGRATION_509')],
    ['503 연결 실패', failure(503, 'BFF_002')],
    ['504', failure(504, null)],
    ['상태와 코드가 어긋남', failure(503, 'MIGRATION_017')],
    ['연결 끊김', new ApiError('network', null, null, null)],
    ['봉투가 아닌 404', new ApiError('invalidResponse', 404, null, null)],
    ['알 수 없는 오류', new TypeError('synthetic')],
  ])('%s 는 결과 모름이다', (_, cause) => {
    expect(registerIssue(cause)).toEqual({ kind: 'unknown' });
  });
});
