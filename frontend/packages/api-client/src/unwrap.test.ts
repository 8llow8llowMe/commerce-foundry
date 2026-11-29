import { describe, expect, it } from 'vitest';
import { ApiError } from './api-error';
import { unwrap } from './unwrap';

const envelope = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });

describe('unwrap', () => {
  it('성공이면 dataBody 를 돌려준다', async () => {
    const res = envelope(200, {
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody: { id: 1 },
    });
    await expect(unwrap(res)).resolves.toEqual({ id: 1 });
  });

  it('성공 + dataBody null 은 null 이다 (선택적 하위 리소스 부재)', async () => {
    const res = envelope(200, {
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody: null,
    });
    await expect(unwrap(res)).resolves.toBeNull();
  });

  it('204 No Content 는 null 로 성공 처리한다', async () => {
    await expect(unwrap(new Response(null, { status: 204 }))).resolves.toBeNull();
  });

  it('실패 봉투는 ApiError 로 던진다', async () => {
    const res = envelope(404, {
      dataHeader: {
        success: false,
        resultCode: 'ORDER_001',
        resultMessage: '존재하지 않는 주문입니다.',
        fieldErrors: null,
      },
      dataBody: null,
    });
    const error = await unwrap(res).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({
      kind: 'notFound',
      status: 404,
      code: 'ORDER_001',
      message: '존재하지 않는 주문입니다.',
    });
  });

  it('기술 문구 공통 코드는 kind 기본 문구로 바꾸고 code 는 지킨다(#902)', async () => {
    const failure = (status: number, code: string, message: string) =>
      unwrap(
        envelope(status, {
          dataHeader: {
            success: false,
            resultCode: code,
            resultMessage: message,
            fieldErrors: null,
          },
          dataBody: null,
        }),
      ).catch((e: unknown) => e);
    for (const code of ['COMMON_001', 'GATEWAY_001', 'BFF_001']) {
      await expect(failure(404, code, '요청한 경로를 찾을 수 없습니다.')).resolves.toMatchObject({
        kind: 'notFound',
        code,
        message: '요청한 정보를 찾을 수 없습니다.',
      });
    }
    await expect(
      failure(405, 'COMMON_002', '지원하지 않는 요청 메서드입니다.'),
    ).resolves.toMatchObject({
      kind: 'server',
      code: 'COMMON_002',
      message: '일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.',
    });
    await expect(
      failure(415, 'COMMON_003', '지원하지 않는 요청 본문 형식입니다.'),
    ).resolves.toMatchObject({
      kind: 'server',
      code: 'COMMON_003',
      message: '일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.',
    });
    // 업무 문구 공통 코드는 서버 문구 그대로
    await expect(failure(400, 'COMMON_004', '잘못된 요청입니다.')).resolves.toMatchObject({
      message: '잘못된 요청입니다.',
    });
  });

  it('fieldErrors 를 그대로 싣는다', async () => {
    const fieldErrors = [{ code: 'MEMBER_103', field: 'phone', message: '형식 오류' }];
    const res = envelope(400, {
      dataHeader: {
        success: false,
        resultCode: 'MEMBER_103',
        resultMessage: '형식 오류',
        fieldErrors,
      },
      dataBody: null,
    });
    await expect(unwrap(res)).rejects.toMatchObject({ kind: 'validation', fieldErrors });
  });

  it('429 는 rateLimited 이고 Retry-After 초를 싣는다', async () => {
    const res = new Response(
      JSON.stringify({
        dataHeader: {
          success: false,
          resultCode: 'GATEWAY_006',
          resultMessage: null,
          fieldErrors: null,
        },
        dataBody: null,
      }),
      { status: 429, headers: { 'content-type': 'application/json', 'retry-after': '4' } },
    );
    await expect(unwrap(res)).rejects.toMatchObject({
      kind: 'rateLimited',
      status: 429,
      code: 'GATEWAY_006',
      retryAfterSec: 4,
    });
  });

  it('429 에 Retry-After 가 없으면 retryAfterSec 은 null 이다', async () => {
    const res = envelope(429, {
      dataHeader: {
        success: false,
        resultCode: 'GATEWAY_006',
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody: null,
    });
    await expect(unwrap(res)).rejects.toMatchObject({ kind: 'rateLimited', retryAfterSec: null });
  });

  it('429 가 아니면 Retry-After 가 있어도 retryAfterSec 을 싣지 않는다', async () => {
    const res = new Response(
      JSON.stringify({
        dataHeader: {
          success: false,
          resultCode: 'GATEWAY_002',
          resultMessage: null,
          fieldErrors: null,
        },
        dataBody: null,
      }),
      { status: 503, headers: { 'retry-after': '10' } },
    );
    await expect(unwrap(res)).rejects.toMatchObject({ kind: 'unavailable', retryAfterSec: null });
  });

  it('봉투가 아닌 JSON 은 invalidResponse 다', async () => {
    await expect(unwrap(envelope(403, { message: 'nope' }))).rejects.toMatchObject({
      kind: 'invalidResponse',
      status: 403,
    });
  });

  it('JSON 이 아닌 본문은 invalidResponse 다', async () => {
    await expect(unwrap(new Response('<html>', { status: 500 }))).rejects.toMatchObject({
      kind: 'invalidResponse',
      status: 500,
    });
  });

  it('success=true 인데 HTTP 오류 상태면 실패로 본다', async () => {
    const res = envelope(500, {
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody: null,
    });
    await expect(unwrap(res)).rejects.toMatchObject({ kind: 'server', status: 500 });
  });
});
