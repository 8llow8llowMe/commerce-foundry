import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import {
  checkBrandPng,
  ICON_IMAGE_INVALID,
  LOGO_IMAGE_INVALID,
  PNG_EMPTY,
  PNG_ONLY,
  PNG_SIGNATURE,
  PNG_TOO_LARGE,
  readUpload,
  STORAGE_UNAVAILABLE,
  UPLOAD_FAILED,
  UPLOAD_SESSION_EXPIRED,
  uploadBrandImage,
  uploadFailure,
} from './upload';

const ID = '33333333-3333-4333-8333-333333333333';
const PREVIEW = `/api/v1/admin/store/brand-assets/uploads/LOGO/${ID}`;

const png = (size = 64, type = 'image/png', name = 'logo.png') => {
  const bytes = new Uint8Array(size);
  bytes.set(PNG_SIGNATURE.slice(0, Math.min(size, PNG_SIGNATURE.length)));
  return new File([bytes], name, { type });
};

const envelope = (status: number, body: unknown, code: string | null = null) =>
  new Response(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody: body,
    }),
    { status, headers: { 'content-type': 'application/json' } },
  );

describe('checkBrandPng', () => {
  it('PNG 서명 · 1MB 이하면 통과', async () => {
    await expect(checkBrandPng(png())).resolves.toBeNull();
    await expect(checkBrandPng(png(1024 * 1024))).resolves.toBeNull();
  });

  it('형식 표시가 비어도 이름이 .png 면 서명으로 본다', async () => {
    await expect(checkBrandPng(png(64, '', 'LOGO.PNG'))).resolves.toBeNull();
    await expect(checkBrandPng(png(64, '', 'logo.jpg'))).resolves.toBe(PNG_ONLY);
  });

  it('다른 형식 · 서명이 다른 파일 · 빈 파일 · 1MB 초과를 막는다', async () => {
    await expect(checkBrandPng(png(64, 'image/jpeg', 'a.jpg'))).resolves.toBe(PNG_ONLY);
    await expect(checkBrandPng(png(64, 'image/svg+xml', 'a.svg'))).resolves.toBe(PNG_ONLY);
    const renamed = new File([new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4])], 'a.png', {
      type: 'image/png',
    });
    await expect(checkBrandPng(renamed)).resolves.toBe(PNG_ONLY);
    await expect(checkBrandPng(new File([], 'a.png', { type: 'image/png' }))).resolves.toBe(
      PNG_EMPTY,
    );
    await expect(checkBrandPng(png(1024 * 1024 + 1))).resolves.toBe(PNG_TOO_LARGE);
  });
});

describe('readUpload', () => {
  it('자산 아이디 · 미리보기 주소를 읽는다', () => {
    expect(readUpload({ assetId: ID, previewUrl: PREVIEW })).toEqual({
      assetId: ID,
      previewUrl: PREVIEW,
    });
  });

  it('모양이 틀리면 null', () => {
    expect(readUpload({ assetId: 'x', previewUrl: PREVIEW })).toBeNull();
    expect(readUpload({ assetId: ID, previewUrl: 'https://example.com/a.png' })).toBeNull();
    expect(readUpload(null)).toBeNull();
  });
});

describe('uploadBrandImage', () => {
  it('종류별 경로로 PNG 바이트를 그대로, Content-Type image/png 로 보낸다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValue(envelope(200, { assetId: ID, previewUrl: PREVIEW }));
    const file = png();
    await expect(uploadBrandImage('DARK_LOGO', file, undefined, fetchImpl)).resolves.toEqual({
      assetId: ID,
      previewUrl: PREVIEW,
    });
    const [path, init] = fetchImpl.mock.calls[0]!;
    expect(path).toBe('/api/v1/admin/store/brand-assets/uploads/DARK_LOGO');
    expect(init?.method).toBe('POST');
    expect(init?.body).toBe(file);
    expect(init?.credentials).toBe('same-origin');
    expect(new Headers(init?.headers).get('content-type')).toBe('image/png');
  });

  it('실패 봉투는 ApiError, 연결 실패는 network, 모양이 다르면 invalidResponse', async () => {
    const reject = (response: Response | Error) =>
      uploadBrandImage(
        'LOGO',
        png(),
        undefined,
        vi.fn<typeof fetch>(async () => {
          if (response instanceof Error) throw response;
          return response;
        }),
      );
    await expect(reject(envelope(422, null, 'STORE_BRAND_106'))).rejects.toMatchObject({
      name: 'ApiError',
      status: 422,
      code: 'STORE_BRAND_106',
    });
    await expect(reject(new TypeError('Failed to fetch'))).rejects.toMatchObject({
      kind: 'network',
    });
    await expect(reject(envelope(200, { assetId: ID }))).rejects.toMatchObject({
      kind: 'invalidResponse',
    });
  });

  it('취소하면 ApiError 가 아니라 취소 reason 을 던진다', async () => {
    const controller = new AbortController();
    const reason = new DOMException('aborted', 'AbortError');
    const fetchImpl = vi.fn<typeof fetch>(async () => {
      controller.abort(reason);
      throw reason;
    });
    await expect(uploadBrandImage('ICON', png(), controller.signal, fetchImpl)).rejects.toBe(
      reason,
    );
  });
});

describe('uploadFailure', () => {
  const error = (kind: ApiError['kind'], status: number | null, code: string | null) =>
    new ApiError(kind, status, code, null);

  it('형식 · 크기 · 이미지 내용을 운영자 문구로 바꾼다(아이콘은 정사각형 안내)', () => {
    expect(uploadFailure('logo', error('server', 413, 'STORE_BRAND_104'))).toBe(PNG_TOO_LARGE);
    expect(uploadFailure('logo', error('server', 415, 'STORE_BRAND_105'))).toBe(PNG_ONLY);
    expect(uploadFailure('logo', error('server', 422, 'STORE_BRAND_106'))).toBe(LOGO_IMAGE_INVALID);
    expect(uploadFailure('darkLogo', error('server', 422, 'STORE_BRAND_106'))).toBe(
      LOGO_IMAGE_INVALID,
    );
    expect(uploadFailure('icon', error('server', 422, 'STORE_BRAND_106'))).toBe(ICON_IMAGE_INVALID);
    expect(uploadFailure('logo', error('unavailable', 503, 'STORE_BRAND_030'))).toBe(
      STORAGE_UNAVAILABLE,
    );
  });

  it('앞단이 봉투 없이 413 을 주어도 크기 문구다', () => {
    expect(uploadFailure('logo', error('invalidResponse', 413, null))).toBe(PNG_TOO_LARGE);
  });

  it('401 은 다시 로그인 안내, 403 은 권한 문구, 그 밖은 다시 고르기', () => {
    expect(uploadFailure('logo', error('unauthorized', 401, null))).toBe(UPLOAD_SESSION_EXPIRED);
    expect(uploadFailure('logo', error('forbidden', 403, 'SECURITY_005'))).toBe(FORBIDDEN_INLINE);
    expect(uploadFailure('logo', error('network', null, null))).toBe(UPLOAD_FAILED);
    expect(uploadFailure('logo', new Error('boom'))).toBe(UPLOAD_FAILED);
  });

  it('투명 조건 안내가 문구에 들어 있다', () => {
    expect(LOGO_IMAGE_INVALID).toContain('완전히 투명한 부분과 보이는 부분이 함께');
    expect(ICON_IMAGE_INVALID).toContain('정사각형');
  });
});
