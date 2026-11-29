import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import { CONFIRM_CHANGED, CONFIRM_GONE } from './image-upload';
import {
  checkVideoFile,
  confirmDisplayVideo,
  DISPLAY_VIDEO_UPLOAD_PATH,
  uploadDisplayVideo,
  uploadVideo,
  VIDEO_CONFIRM_SESSION_EXPIRED,
  VIDEO_CONFIRM_UNKNOWN,
  VIDEO_EMPTY,
  VIDEO_FORMAT_NOT_ALLOWED,
  VIDEO_MAX_BYTES,
  VIDEO_SIZE_NOT_ALLOWED,
  VIDEO_UPLOAD_DISABLED,
  VIDEO_UPLOAD_FAILED,
  VIDEO_UPLOAD_SESSION_EXPIRED,
  VIDEO_UPLOAD_UNAVAILABLE,
  videoConfirmFailure,
  videoContentType,
  videoUploadFailure,
} from './video-upload';

// 테스트용 가짜 주소 · 키 — 실데이터를 쓰지 않는다(공개 저장소)
const ticket = {
  uploadKey: '3f2a1c4e-8b7d-4e2a-9c1f-5a6b7c8d9e0f.mp4',
  uploadUrl: 'https://storage.example.com/bucket/uploads/x.mp4?X-Amz-Signature=abc',
  method: 'PUT',
  headers: { 'Content-Type': 'video/mp4' },
  expiresAt: '2026-11-01T03:05:00Z',
};
const confirmed = {
  publicUrl: 'https://cdn.example.test/products/media/1/3f2a/abc.mp4',
  contentType: 'video/mp4',
  contentLength: 2048,
};

const envelope = (status: number, body: unknown, resultCode: string | null = null) =>
  new Response(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode,
        resultMessage: status < 400 ? null : '서버 문구',
        fieldErrors: null,
      },
      dataBody: body,
    }),
    { status, headers: { 'content-type': 'application/json' } },
  );

const mp4 = (size = 2048, name = 'a.mp4', type = 'video/mp4') =>
  new File([new Uint8Array(size)], name, { type });
const error = (status: number, code: string | null, kind: ApiError['kind'] = 'server') =>
  new ApiError(kind, status, code, '서버 문구');

describe('checkVideoFile', () => {
  it('MP4 와 1B ~ 100MB 만 통과한다', () => {
    const file = (type: string, size: number, name = 'a.mp4') => ({ type, size, name });
    expect(checkVideoFile(file('video/mp4', 1))).toBeNull();
    expect(checkVideoFile(file('video/mp4', VIDEO_MAX_BYTES))).toBeNull();
    expect(checkVideoFile(file('video/mp4', VIDEO_MAX_BYTES + 1))).toBe(VIDEO_SIZE_NOT_ALLOWED);
    expect(checkVideoFile(file('video/mp4', 0))).toBe(VIDEO_EMPTY);
    // 아이폰 기본 녹화(QuickTime) · webm 은 받지 않는다 — 이름이 .mp4 여도 형식이 다르면 거절
    expect(checkVideoFile(file('video/quicktime', 10, 'a.mov'))).toBe(VIDEO_FORMAT_NOT_ALLOWED);
    expect(checkVideoFile(file('video/quicktime', 10, 'a.mp4'))).toBe(VIDEO_FORMAT_NOT_ALLOWED);
    expect(checkVideoFile(file('video/webm', 10, 'a.webm'))).toBe(VIDEO_FORMAT_NOT_ALLOWED);
    expect(checkVideoFile(file('image/png', 10, 'a.png'))).toBe(VIDEO_FORMAT_NOT_ALLOWED);
  });

  it('형식 칸이 빈 파일은 이름이 .mp4 일 때만 MP4 로 본다(형식 표에 mp4 가 없는 PC)', () => {
    expect(videoContentType({ type: '', name: '봄 화보.MP4' })).toBe('video/mp4');
    expect(videoContentType({ type: '', name: 'a.mov' })).toBeNull();
    expect(videoContentType({ type: '', name: 'mp4' })).toBeNull();
    expect(videoContentType({ type: ' Video/MP4 ', name: 'x' })).toBe('video/mp4');
    expect(checkVideoFile({ type: '', size: 10, name: 'a.mp4' })).toBeNull();
    expect(checkVideoFile({ type: '', size: 10, name: 'a.mov' })).toBe(VIDEO_FORMAT_NOT_ALLOWED);
  });
});

describe('videoUploadFailure', () => {
  it('업무 코드별 문구 — 요청 검증 코드도 같은 뜻의 문구다', () => {
    const message = (code: string) =>
      (videoUploadFailure(error(400, code)) as { message: string }).message;
    expect(message('MEDIA_UPLOAD_009')).toBe(VIDEO_FORMAT_NOT_ALLOWED);
    expect(message('MEDIA_UPLOAD_107')).toBe(VIDEO_FORMAT_NOT_ALLOWED);
    expect(message('MEDIA_UPLOAD_108')).toBe(VIDEO_FORMAT_NOT_ALLOWED);
    expect(message('MEDIA_UPLOAD_010')).toBe(VIDEO_SIZE_NOT_ALLOWED);
    expect(message('MEDIA_UPLOAD_109')).toBe(VIDEO_SIZE_NOT_ALLOWED);
    expect(message('MEDIA_UPLOAD_104')).toBe(VIDEO_EMPTY);
    expect(message('MEDIA_UPLOAD_103')).toBe(VIDEO_UPLOAD_FAILED);
    expect(
      (videoUploadFailure(error(503, 'MEDIA_UPLOAD_011', 'unavailable')) as { message: string })
        .message,
    ).toBe(VIDEO_UPLOAD_DISABLED);
    expect(
      (videoUploadFailure(error(503, 'MEDIA_UPLOAD_012', 'unavailable')) as { message: string })
        .message,
    ).toBe(VIDEO_UPLOAD_UNAVAILABLE);
    // 이미지 코드 · 기본 속성 이름은 영상 표에 없다 — 일시 오류
    expect(message('MEDIA_UPLOAD_003')).toBe(VIDEO_UPLOAD_UNAVAILABLE);
    expect(message('toString')).toBe(VIDEO_UPLOAD_UNAVAILABLE);
  });

  it('401 은 화면을 지키는 문구, 403 은 접근 상태, 429 는 서버 문구', () => {
    expect(videoUploadFailure(error(401, null, 'unauthorized'))).toEqual({
      ok: false,
      kind: 'error',
      message: VIDEO_UPLOAD_SESSION_EXPIRED,
    });
    expect(videoUploadFailure(error(403, null, 'forbidden'))).toEqual({
      ok: false,
      kind: 'access',
      denied: 'forbidden',
    });
    expect(videoUploadFailure(error(429, 'GATEWAY_006', 'rateLimited'))).toMatchObject({
      message: '서버 문구',
    });
    expect(videoUploadFailure(new TypeError('x'))).toMatchObject({
      message: VIDEO_UPLOAD_UNAVAILABLE,
    });
  });
});

describe('uploadDisplayVideo', () => {
  it('발급 → PUT(쿠키 없이 · 리다이렉트 금지) → 확정 순서로 부르고 공개 주소를 돌려준다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, ticket))
      .mockResolvedValueOnce(new Response(null, { status: 200 }))
      .mockResolvedValueOnce(envelope(200, confirmed));
    const file = mp4();

    expect(await uploadDisplayVideo(file, {}, fetchImpl)).toEqual({
      ok: true,
      publicUrl: confirmed.publicUrl,
    });
    const [issueUrl, issueInit] = fetchImpl.mock.calls[0]!;
    expect(issueUrl).toBe(DISPLAY_VIDEO_UPLOAD_PATH);
    expect(JSON.parse(String(issueInit?.body))).toEqual({
      contentType: 'video/mp4',
      contentLength: 2048,
    });
    const [putUrl, putInit] = fetchImpl.mock.calls[1]!;
    expect(putUrl).toBe(ticket.uploadUrl);
    expect(putInit).toMatchObject({
      method: 'PUT',
      headers: ticket.headers,
      body: file,
      credentials: 'omit',
      redirect: 'error',
    });
    const [confirmUrl, confirmInit] = fetchImpl.mock.calls[2]!;
    expect(confirmUrl).toBe(`${DISPLAY_VIDEO_UPLOAD_PATH}/${ticket.uploadKey}/confirm`);
    expect(confirmInit?.method).toBe('POST');
    expect(confirmInit?.body).toBeUndefined();
  });

  it('형식 칸이 빈 .mp4 파일도 MP4 로 발급받는다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, ticket))
      .mockResolvedValueOnce(new Response(null, { status: 200 }));
    expect(await uploadVideo(mp4(10, 'clip.mp4', ''), {}, fetchImpl)).toEqual({
      ok: true,
      uploadKey: ticket.uploadKey,
    });
    expect(JSON.parse(String(fetchImpl.mock.calls[0]![1]?.body))).toMatchObject({
      contentType: 'video/mp4',
    });
  });

  it('검사에 걸리면 서버를 부르지 않는다', async () => {
    const fetchImpl = vi.fn<typeof fetch>();
    expect(await uploadDisplayVideo(mp4(10, 'a.mov', 'video/quicktime'), {}, fetchImpl)).toEqual({
      ok: false,
      kind: 'error',
      message: VIDEO_FORMAT_NOT_ALLOWED,
    });
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('발급 실패는 코드별 문구이고 올리지 않는다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(503, null, 'MEDIA_UPLOAD_011'));
    expect(await uploadDisplayVideo(mp4(), {}, fetchImpl)).toMatchObject({
      message: VIDEO_UPLOAD_DISABLED,
    });
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('쓸 수 없는 업로드 자리는 따르지 않는다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, { ...ticket, method: 'POST' }));
    expect(await uploadDisplayVideo(mp4(), {}, fetchImpl)).toMatchObject({
      message: VIDEO_UPLOAD_UNAVAILABLE,
    });
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('PUT 거절 · 연결 실패는 다시 고르라는 문구이고 확정하지 않는다', async () => {
    for (const put of [
      () => Promise.resolve(new Response(null, { status: 403 })),
      () => Promise.reject(new TypeError('Failed to fetch')),
    ]) {
      const fetchImpl = vi
        .fn<typeof fetch>()
        .mockResolvedValueOnce(envelope(201, ticket))
        .mockImplementationOnce(put);
      expect(await uploadDisplayVideo(mp4(), {}, fetchImpl)).toEqual({
        ok: false,
        kind: 'error',
        message: VIDEO_UPLOAD_FAILED,
      });
      expect(fetchImpl).toHaveBeenCalledTimes(2);
    }
  });

  it('확정 결과를 모르면 같은 키로 다시 확인할 수 있게 남긴다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, ticket))
      .mockResolvedValueOnce(new Response(null, { status: 200 }))
      .mockRejectedValueOnce(new TypeError('Failed to fetch'));
    expect(await uploadDisplayVideo(mp4(), {}, fetchImpl)).toEqual({
      ok: false,
      kind: 'error',
      message: VIDEO_CONFIRM_UNKNOWN,
      retryKey: ticket.uploadKey,
    });
  });

  it('올리는 중 취소는 결과가 아니라 그대로 던진다', async () => {
    const controller = new AbortController();
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, ticket))
      .mockImplementationOnce(() => {
        controller.abort();
        return Promise.reject(new DOMException('aborted', 'AbortError'));
      });
    await expect(
      uploadDisplayVideo(mp4(), { signal: controller.signal }, fetchImpl),
    ).rejects.toThrow('aborted');
  });
});

describe('confirmDisplayVideo', () => {
  it('확정 응답 주소가 쓸 수 없으면(빈 값 · https 아님) 결과 모름으로 본다', async () => {
    for (const body of [null, {}, { publicUrl: 'javascript:alert(1)' }, { publicUrl: 'x' }]) {
      const fetchImpl = vi.fn<typeof fetch>().mockResolvedValueOnce(envelope(200, body));
      expect(await confirmDisplayVideo('k.mp4', {}, fetchImpl)).toMatchObject({
        message: VIDEO_CONFIRM_UNKNOWN,
        retryKey: 'k.mp4',
      });
    }
  });

  it('같은 키로 다시 확정하면 같은 경로를 부른다(다시 확인)', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(503, null, 'MEDIA_UPLOAD_012'))
      .mockResolvedValueOnce(envelope(200, confirmed));
    const first = await confirmDisplayVideo(ticket.uploadKey, {}, fetchImpl);
    expect(first).toMatchObject({ message: VIDEO_CONFIRM_UNKNOWN, retryKey: ticket.uploadKey });
    expect(await confirmDisplayVideo(ticket.uploadKey, {}, fetchImpl)).toEqual({
      ok: true,
      publicUrl: confirmed.publicUrl,
    });
    expect(fetchImpl.mock.calls[0]![0]).toBe(fetchImpl.mock.calls[1]![0]);
  });

  it('확정 실패는 다시 확인으로 풀리는 것만 키를 남긴다', () => {
    for (const code of ['MEDIA_UPLOAD_008', 'MEDIA_UPLOAD_002', 'MEDIA_UPLOAD_110']) {
      expect(videoConfirmFailure(error(404, code), 'k')).toEqual({
        ok: false,
        kind: 'error',
        message: CONFIRM_GONE,
      });
    }
    expect(videoConfirmFailure(error(400, 'MEDIA_UPLOAD_009'), 'k')).toEqual({
      ok: false,
      kind: 'error',
      message: VIDEO_FORMAT_NOT_ALLOWED,
    });
    expect(videoConfirmFailure(error(400, 'MEDIA_UPLOAD_010'), 'k')).toEqual({
      ok: false,
      kind: 'error',
      message: VIDEO_SIZE_NOT_ALLOWED,
    });
    expect(videoConfirmFailure(error(503, 'MEDIA_UPLOAD_011', 'unavailable'), 'k')).toEqual({
      ok: false,
      kind: 'error',
      message: VIDEO_UPLOAD_DISABLED,
    });
    expect(videoConfirmFailure(error(409, 'MEDIA_UPLOAD_005', 'conflict'), 'k')).toMatchObject({
      message: CONFIRM_CHANGED,
      retryKey: 'k',
    });
    expect(videoConfirmFailure(error(503, 'MEDIA_UPLOAD_012', 'unavailable'), 'k')).toMatchObject({
      message: VIDEO_CONFIRM_UNKNOWN,
      retryKey: 'k',
    });
    expect(videoConfirmFailure(error(401, null, 'unauthorized'), 'k')).toMatchObject({
      message: VIDEO_CONFIRM_SESSION_EXPIRED,
      retryKey: 'k',
    });
    expect(videoConfirmFailure(error(403, null, 'forbidden'), 'k')).toEqual({
      ok: false,
      kind: 'access',
      denied: 'forbidden',
    });
  });
});
