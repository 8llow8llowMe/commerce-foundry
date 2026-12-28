import { ApiError } from '@cf/api-client';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { serverFetch } from './server-api';

const gatewayRequest = vi.hoisted(() => vi.fn());
const cookies = vi.hoisted(() => vi.fn());
vi.mock('@cf/api-client/server', () => ({ gatewayRequest }));
vi.mock('next/headers', () => ({ cookies }));
vi.mock('next/root-params', () => ({ locale: async () => 'en' }));

beforeEach(() => {
  gatewayRequest.mockReset();
  cookies.mockReset();
  cookies.mockResolvedValue({ get: () => ({ value: 'access-token' }) });
});

const sentHeaders = () => new Headers(gatewayRequest.mock.calls[0]?.[1]?.init?.headers);

describe('serverFetch', () => {
  it('스토어 언어를 Accept-Language 로 보낸다', async () => {
    await serverFetch('/api/v1/products');
    expect(sentHeaders().get('accept-language')).toBe('en');
  });

  it('호출자가 정한 Accept-Language 는 덮어쓰지 않는다', async () => {
    await serverFetch('/api/v1/products', { headers: { 'accept-language': 'ko' } });
    expect(sentHeaders().get('accept-language')).toBe('ko');
  });

  it('access 쿠키를 토큰으로 넘긴다', async () => {
    await serverFetch('/api/v1/products');
    expect(gatewayRequest.mock.calls[0]?.[1]?.accessToken).toBe('access-token');
  });

  it('anonymous 면 쿠키를 읽지 않고 토큰 없이 보낸다 — 공개 조회의 캐시가 사용자마다 갈리지 않게', async () => {
    await serverFetch('/api/v1/displays/main', { next: { revalidate: 60 } }, { anonymous: true });
    expect(cookies).not.toHaveBeenCalled();
    expect(gatewayRequest.mock.calls[0]?.[1]?.accessToken).toBeNull();
    expect(gatewayRequest.mock.calls[0]?.[1]?.init?.next).toEqual({ revalidate: 60 });
    expect(sentHeaders().get('accept-language')).toBe('en');
  });
});

describe('serverFetch publicRead — 막힌 토큰이 쿠키에 남은 기기의 공개 조회 (#1941)', () => {
  const PATH = '/api/v1/products';
  const publicRead = { publicRead: true };
  const rejected = () => new ApiError('unauthorized', 401, 'SECURITY_004', null);
  const sentTokens = () => gatewayRequest.mock.calls.map(([, options]) => options.accessToken);

  it('401 이면 같은 요청을 토큰 없이 한 번만 다시 부른다', async () => {
    gatewayRequest.mockRejectedValueOnce(rejected()).mockResolvedValueOnce('public');
    await expect(serverFetch(PATH, undefined, publicRead)).resolves.toBe('public');
    expect(sentTokens()).toEqual(['access-token', null]);
    expect(gatewayRequest.mock.calls[1]?.[0]).toBe(PATH);
    expect(new Headers(gatewayRequest.mock.calls[1]?.[1].init.headers).get('accept-language')).toBe(
      'en',
    );
  });

  it('다시 부른 것도 실패하면 그 오류를 올리고 더 부르지 않는다', async () => {
    const second = new ApiError('unavailable', 503, 'GATEWAY_002', null);
    gatewayRequest.mockRejectedValueOnce(rejected()).mockRejectedValueOnce(second);
    await expect(serverFetch(PATH, undefined, publicRead)).rejects.toBe(second);
    expect(gatewayRequest).toHaveBeenCalledTimes(2);
  });

  it('회원 전용 조회(표시 없음)의 401 은 그대로 올린다', async () => {
    const cause = rejected();
    gatewayRequest.mockRejectedValueOnce(cause);
    await expect(serverFetch('/api/v1/members/me')).rejects.toBe(cause);
    expect(sentTokens()).toEqual(['access-token']);
  });

  it.each([
    new ApiError('forbidden', 403, 'SECURITY_005', null),
    new ApiError('notFound', 404, 'PRODUCT_001', null),
    new ApiError('rateLimited', 429, 'GATEWAY_006', null),
    new ApiError('unavailable', 503, 'GATEWAY_002', null),
    new ApiError('network', null, null, null),
  ])('401 이 아닌 오류($kind)는 다시 부르지 않는다', async (cause) => {
    gatewayRequest.mockRejectedValueOnce(cause);
    await expect(serverFetch(PATH, undefined, publicRead)).rejects.toBe(cause);
    expect(gatewayRequest).toHaveBeenCalledTimes(1);
  });

  it.each(['POST', 'put', 'DELETE'])('%s 는 다시 부르지 않는다', async (method) => {
    const cause = rejected();
    gatewayRequest.mockRejectedValueOnce(cause);
    await expect(serverFetch(PATH, { method }, publicRead)).rejects.toBe(cause);
    expect(gatewayRequest).toHaveBeenCalledTimes(1);
  });

  it('쿠키가 없으면 401 이어도 다시 부르지 않는다 — 같은 요청이 된다', async () => {
    cookies.mockResolvedValue({ get: () => undefined });
    const cause = rejected();
    gatewayRequest.mockRejectedValueOnce(cause);
    await expect(serverFetch(PATH, undefined, publicRead)).rejects.toBe(cause);
    expect(sentTokens()).toEqual([null]);
  });
});
