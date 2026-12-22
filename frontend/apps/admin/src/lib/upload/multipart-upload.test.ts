import { createHash } from 'node:crypto';
import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import {
  createMultipartClient,
  type MultipartSession,
  multipartUploadMessage,
} from './multipart-upload';

const ID = '00000000-0000-4000-8000-000000000001';
const KEY = '00000000-0000-4000-8000-000000000002';
const BASE = '/api/v1/admin/displays/multipart-uploads';
const PARTS = `${BASE}/${ID}/parts`;
const PUT_URL = 'https://upload.example.invalid/part?uploadId=fixture&partNumber=2';

const session: MultipartSession = {
  sessionId: ID,
  status: 'UPLOADING',
  contentLength: 6,
  contentType: 'image/png',
  partSize: 4,
  partCount: 2,
  expiresAt: '2099-01-01T00:00:00Z',
};
const file = new File(['ABCDEF'], 'test.png', { type: session.contentType });
const checksum = (text: string) => createHash('sha256').update(text).digest('base64');
const stored = {
  partNumber: 1,
  contentLength: 4,
  etag: '"stored"',
  checksumSha256: checksum('ABCD'),
};
const ticket = {
  partNumber: 2,
  contentLength: 2,
  method: 'PUT',
  uploadUrl: PUT_URL,
  headers: { 'x-amz-checksum-sha256': checksum('EF') },
};

function envelope(dataBody: unknown, status = 200) {
  return Response.json(
    {
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody,
    },
    { status },
  );
}

describe('멀티파트 검증 요청', () => {
  it('시간이 지나면 풀리는 요청 제한과 조각 발급 예산 소진을 구분한다', () => {
    expect(
      multipartUploadMessage(new ApiError('rateLimited', 429, 'MULTIPART_UPLOAD_011', null)),
    ).toContain('세션을 취소하고 새로 시작');
    expect(multipartUploadMessage(new ApiError('rateLimited', 429, 'GATEWAY_006', null))).toContain(
      '잠시 후 다시 시도',
    );
  });
  it('세션 생성·조회·취소는 같은 출처의 BFF를 거치며 생성 키를 보낸다', async () => {
    const signal = new AbortController().signal;
    const canceled = { ...session, status: 'CANCELED' };
    const request = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(session, 201))
      .mockResolvedValueOnce(envelope(session))
      .mockResolvedValueOnce(envelope(canceled));
    const api = createMultipartClient(request);

    await expect(api.start(file, KEY, signal)).resolves.toEqual(session);
    await expect(api.get(ID, signal)).resolves.toEqual(session);
    await expect(api.cancel(ID, signal)).resolves.toEqual(canceled);
    const first = request.mock.calls[0]?.[1];
    expect(new Headers(first?.headers).get('Idempotency-Key')).toBe(KEY);
    expect(first?.body).toBe(
      JSON.stringify({ contentType: session.contentType, contentLength: 6 }),
    );
    expect(request).toHaveBeenNthCalledWith(
      1,
      BASE,
      expect.objectContaining({ method: 'POST', signal, credentials: 'same-origin' }),
    );
    expect(request).toHaveBeenNthCalledWith(
      2,
      `${BASE}/${ID}`,
      expect.objectContaining({ signal, credentials: 'same-origin' }),
    );
    expect(request).toHaveBeenNthCalledWith(
      3,
      `${BASE}/${ID}`,
      expect.objectContaining({ method: 'DELETE', signal }),
    );
  });

  it('저장된 조각은 건너뛰고 남은 바이트만 전송한 뒤 ETag를 번호순으로 완료에 사용한다', async () => {
    const signal = new AbortController().signal;
    const request = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope({ parts: [stored] }))
      .mockResolvedValueOnce(envelope(ticket))
      .mockResolvedValueOnce(new Response(null, { headers: { ETag: '"uploaded"' } }))
      .mockResolvedValueOnce(envelope({ ...session, status: 'UPLOADED' }));
    const progress = vi.fn();
    const api = createMultipartClient(request);

    const parts = await api.uploadParts(session, file, signal, progress);
    expect(parts).toEqual([
      { partNumber: 1, etag: '"stored"' },
      { partNumber: 2, etag: '"uploaded"' },
    ]);
    expect(progress.mock.calls).toEqual([[1], [2]]);
    expect(request).toHaveBeenNthCalledWith(
      2,
      `${PARTS}/2`,
      expect.objectContaining({
        body: JSON.stringify({ checksumSha256: checksum('EF') }),
        method: 'POST',
        signal,
      }),
    );
    expect(request).toHaveBeenNthCalledWith(3, PUT_URL, {
      body: expect.any(Blob),
      method: 'PUT',
      headers: ticket.headers,
      credentials: 'omit',
      redirect: 'error',
      cache: 'no-store',
      referrerPolicy: 'no-referrer',
      signal,
    });
    expect(await (request.mock.calls[2]?.[1]?.body as Blob).text()).toBe('EF');
    await expect(api.complete(ID, parts, signal)).resolves.toMatchObject({ status: 'UPLOADED' });
    expect(request).toHaveBeenNthCalledWith(
      4,
      `${BASE}/${ID}/complete`,
      expect.objectContaining({ body: JSON.stringify({ parts }) }),
    );
  });

  it('건너뛸 조각의 해시가 다르면 새 주소를 발급하거나 전송하지 않는다', async () => {
    const request = vi.fn<typeof fetch>().mockResolvedValue(
      envelope({
        parts: [
          { partNumber: 2, contentLength: 2, etag: '"existing"', checksumSha256: checksum('XX') },
        ],
      }),
    );

    await expect(
      createMultipartClient(request).uploadParts(
        session,
        file,
        new AbortController().signal,
        vi.fn(),
      ),
    ).rejects.toThrow('저장된 조각과 파일이 다릅니다.');
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('크기나 형식이 기존 세션과 다르거나 조각 상한을 넘으면 업로드 요청을 시작하지 않는다', async () => {
    const request = vi.fn<typeof fetch>();
    const api = createMultipartClient(request);
    const signal = new AbortController().signal;
    const other = new File(['other'], 'other.png', { type: 'image/png' });

    await expect(api.uploadParts(session, other, signal, vi.fn())).rejects.toThrow(
      '파일 크기와 형식',
    );
    await expect(
      api.uploadParts({ ...session, partSize: 32 * 1024 * 1024 + 1 }, file, signal, vi.fn()),
    ).rejects.toThrow('조각 크기');
    expect(request).not.toHaveBeenCalled();
  });

  it('HTTPS가 아닌 티켓은 스토리지로 전송하지 않는다', async () => {
    const request = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope({ parts: [stored] }))
      .mockResolvedValueOnce(
        envelope({ ...ticket, uploadUrl: PUT_URL.replace('https:', 'http:') }),
      );
    await expect(
      createMultipartClient(request).uploadParts(
        session,
        file,
        new AbortController().signal,
        vi.fn(),
      ),
    ).rejects.toThrow('서명된 조각 전송 주소');
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('ETag가 없으면 완료 목록을 만들지 않는다', async () => {
    const request = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope({ parts: [stored] }))
      .mockResolvedValueOnce(envelope(ticket))
      .mockResolvedValueOnce(new Response(null));
    await expect(
      createMultipartClient(request).uploadParts(
        session,
        file,
        new AbortController().signal,
        vi.fn(),
      ),
    ).rejects.toThrow('ETag를 읽지 못했습니다.');
    expect(request).toHaveBeenCalledTimes(3);
  });

  it('전송 연결 실패는 주소를 숨기고 자동으로 재시도하지 않는다', async () => {
    const request = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope({ parts: [stored] }))
      .mockResolvedValueOnce(envelope(ticket))
      .mockRejectedValueOnce(new Error(PUT_URL));
    await expect(
      createMultipartClient(request)
        .uploadParts(session, file, new AbortController().signal, vi.fn())
        .catch(multipartUploadMessage),
    ).resolves.toBe('저장소에 연결하지 못했습니다. 같은 파일로 재개해 주세요.');
    expect(request).toHaveBeenCalledTimes(3);
  });

  it('주소 발급 중 중단하면 발급 응답이 도착해도 PUT을 보내지 않는다', async () => {
    const controller = new AbortController();
    const request = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope({ parts: [stored] }))
      .mockImplementationOnce(async () => {
        controller.abort();
        return envelope(ticket);
      });
    await expect(
      createMultipartClient(request).uploadParts(session, file, controller.signal, vi.fn()),
    ).rejects.toMatchObject({ name: 'AbortError' });
    expect(request).toHaveBeenCalledTimes(2);
  });
});
