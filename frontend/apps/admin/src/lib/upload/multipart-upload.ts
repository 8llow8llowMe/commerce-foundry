import { ApiError, apiFetch } from '@cf/api-client';

const SESSION_PATH = '/api/v1/admin/displays/multipart-uploads';
const MAX_PART_SIZE = 32 * 1024 * 1024;
const MAX_PART_COUNT = 128;
const CHECKSUM_HEADER = 'x-amz-checksum-sha256';
export const MULTIPART_MEDIA_TYPES = ['image/jpeg', 'image/png', 'image/webp', 'video/mp4'];

export type MultipartSession = {
  sessionId: string;
  status:
    'CREATING' | 'UPLOADING' | 'COMPLETING' | 'CANCELING' | 'UPLOADED' | 'CANCELED' | 'EXPIRED';
  contentType: string;
  contentLength: number;
  partSize: number;
  partCount: number;
  expiresAt: string;
  scanStatus?: 'READY' | 'REJECTED' | null;
};

export type CompletedPart = { partNumber: number; etag: string };
type StoredPart = CompletedPart & { contentLength: number; checksumSha256: string };
type PartTicket = {
  partNumber: number;
  contentLength: number;
  method: string;
  uploadUrl: string;
  headers: Record<string, string>;
};

class MultipartUploadError extends Error {}

export function multipartUploadMessage(cause: unknown): string {
  if (cause instanceof MultipartUploadError) return cause.message;
  // 저장소 또는 중계 요청의 원문 오류에는 서명 URL이 들어갈 수 있다.
  if (cause instanceof ApiError) {
    if (cause.kind === 'unauthorized') return '로그인이 만료되었습니다. 다시 로그인해 주세요.';
    if (cause.kind === 'forbidden') return '업로드를 관리할 권한이 없습니다.';
    if (cause.kind === 'notFound') return '이 계정에서 조회할 수 있는 세션이 없습니다.';
    if (cause.code === 'MULTIPART_UPLOAD_005') {
      return '업로드 용량 또는 진행 중인 세션 한도에 도달했습니다.';
    }
    if (cause.code === 'MULTIPART_UPLOAD_010') {
      return '이전에 발급한 조각과 파일이 다릅니다. 처음 선택한 파일로 재개해 주세요.';
    }
    if (cause.code === 'MULTIPART_UPLOAD_011') {
      return '조각 주소의 발급 횟수를 모두 사용했습니다. 세션을 취소하고 새로 시작해 주세요.';
    }
    if (cause.kind === 'conflict') return '세션 상태가 바뀌었습니다. 상태를 다시 확인해 주세요.';
    if (cause.kind === 'rateLimited')
      return '요청 한도에 도달했습니다. 잠시 후 다시 시도해 주세요.';
    if (cause.kind === 'unavailable') return '업로드 API 또는 저장소를 사용할 수 없습니다.';
    if (cause.status === 400) return '서버의 파일 형식 및 크기 제한을 확인해 주세요.';
  }
  return '업로드 요청을 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.';
}

export function multipartSessionId(value: string): string | null {
  const normalized = value.trim().toLowerCase();
  return /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(normalized) ? normalized : null;
}

function checkedSession(session: MultipartSession, expectedId?: string): MultipartSession {
  const id = multipartSessionId(session.sessionId);
  if (!id || id !== session.sessionId || (expectedId !== undefined && id !== expectedId)) {
    throw new MultipartUploadError('서버의 업로드 세션 ID를 확인할 수 없습니다.');
  }
  return session;
}

export function createMultipartClient(fetchImpl: typeof fetch = fetch) {
  return {
    async start(file: File, idempotencyKey: string, signal: AbortSignal) {
      if (!MULTIPART_MEDIA_TYPES.includes(file.type) || file.size === 0) {
        throw new MultipartUploadError('내용이 있는 JPEG, PNG, WebP 또는 MP4 파일을 골라 주세요.');
      }
      const session = await apiFetch<MultipartSession>(
        SESSION_PATH,
        {
          method: 'POST',
          json: { contentType: file.type, contentLength: file.size },
          idempotencyKey,
          signal,
        },
        fetchImpl,
      );
      return checkedSession(session);
    },
    async get(id: string, signal: AbortSignal) {
      const session = await apiFetch<MultipartSession>(
        `${SESSION_PATH}/${id}`,
        { signal },
        fetchImpl,
      );
      return checkedSession(session, id);
    },
    async cancel(id: string, signal: AbortSignal) {
      const session = await apiFetch<MultipartSession>(
        `${SESSION_PATH}/${id}`,
        { method: 'DELETE', signal },
        fetchImpl,
      );
      return checkedSession(session, id);
    },
    async complete(id: string, parts: CompletedPart[], signal: AbortSignal) {
      const session = await apiFetch<MultipartSession>(
        `${SESSION_PATH}/${id}/complete`,
        { method: 'POST', json: { parts }, signal },
        fetchImpl,
      );
      return checkedSession(session, id);
    },
    async uploadParts(
      session: MultipartSession,
      file: File,
      signal: AbortSignal,
      onProgress: (count: number) => void,
    ): Promise<CompletedPart[]> {
      const partFor = partSlicer(session, file);
      const path = `${SESSION_PATH}/${session.sessionId}/parts`;
      const { parts } = await apiFetch<{ parts: StoredPart[] }>(path, { signal }, fetchImpl);
      const complete = new Map<number, string>();

      // 이미 저장한 조각을 모두 대조한 뒤 새 조각을 보내야 다른 파일의 바이트가 섞이지 않는다.
      for (const part of parts) {
        const blob = partFor(part.partNumber);
        if (
          !part.etag?.trim() ||
          complete.has(part.partNumber) ||
          part.contentLength !== blob.size
        ) {
          throw new MultipartUploadError('저장된 조각 정보를 확인할 수 없습니다.');
        }
        if ((await sha256Base64(blob, signal)) !== part.checksumSha256) {
          throw new MultipartUploadError(
            '저장된 조각과 파일이 다릅니다. 처음 선택한 파일로 재개해 주세요.',
          );
        }
        complete.set(part.partNumber, part.etag);
      }
      signal.throwIfAborted();
      onProgress(complete.size);

      for (let partNumber = 1; partNumber <= session.partCount; partNumber++) {
        if (complete.has(partNumber)) continue;
        const blob = partFor(partNumber);
        const checksumSha256 = await sha256Base64(blob, signal);
        const ticket = await apiFetch<PartTicket>(
          `${path}/${partNumber}`,
          { method: 'POST', json: { checksumSha256 }, signal },
          fetchImpl,
        );
        signal.throwIfAborted();
        const etag = await putPart({ ticket, partNumber, blob, checksumSha256, signal, fetchImpl });
        signal.throwIfAborted();
        complete.set(partNumber, etag);
        onProgress(complete.size);
      }
      return [...complete]
        .sort(([left], [right]) => left - right)
        .map(([partNumber, etag]) => ({ partNumber, etag }));
    },
  };
}

function partSlicer(session: MultipartSession, file: File) {
  const { partSize, partCount } = session;
  if (
    !Number.isSafeInteger(partSize) ||
    partSize < 1 ||
    partSize > MAX_PART_SIZE ||
    !Number.isSafeInteger(partCount) ||
    partCount < 1 ||
    partCount > MAX_PART_COUNT ||
    partCount !== Math.ceil(session.contentLength / partSize)
  ) {
    throw new MultipartUploadError('서버가 준 조각 크기 또는 개수를 확인할 수 없습니다.');
  }
  if (session.contentLength !== file.size || session.contentType !== file.type) {
    throw new MultipartUploadError('기존 세션의 파일 크기와 형식에 맞는 파일을 골라 주세요.');
  }
  return (partNumber: number) => {
    if (!Number.isSafeInteger(partNumber) || partNumber < 1 || partNumber > partCount) {
      throw new MultipartUploadError('서버가 준 조각 번호를 확인할 수 없습니다.');
    }
    const offset = (partNumber - 1) * partSize;
    return file.slice(offset, offset + partSize);
  };
}

async function sha256Base64(blob: Blob, signal: AbortSignal): Promise<string> {
  signal.throwIfAborted();
  const bytes = await blob.arrayBuffer();
  signal.throwIfAborted();
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  signal.throwIfAborted();
  return btoa(String.fromCharCode(...new Uint8Array(digest)));
}

async function putPart({
  ticket,
  partNumber,
  blob,
  checksumSha256,
  signal,
  fetchImpl,
}: {
  ticket: PartTicket;
  partNumber: number;
  blob: Blob;
  checksumSha256: string;
  signal: AbortSignal;
  fetchImpl: typeof fetch;
}): Promise<string> {
  const url = new URL(ticket.uploadUrl);
  if (
    ticket.method !== 'PUT' ||
    ticket.partNumber !== partNumber ||
    ticket.contentLength !== blob.size ||
    Object.keys(ticket.headers).length !== 1 ||
    ticket.headers[CHECKSUM_HEADER] !== checksumSha256 ||
    url.protocol !== 'https:' ||
    url.username ||
    url.password ||
    url.hash
  ) {
    throw new MultipartUploadError('서명된 조각 전송 주소 또는 헤더를 확인할 수 없습니다.');
  }
  const response = await fetchImpl(ticket.uploadUrl, {
    method: 'PUT',
    body: blob,
    headers: { [CHECKSUM_HEADER]: checksumSha256 },
    credentials: 'omit',
    redirect: 'error',
    cache: 'no-store',
    referrerPolicy: 'no-referrer',
    signal,
  }).catch(() => {
    signal.throwIfAborted();
    throw new MultipartUploadError('저장소에 연결하지 못했습니다. 같은 파일로 재개해 주세요.');
  });
  if (!response.ok) {
    throw new MultipartUploadError(
      `조각 전송에 실패했습니다(${response.status}). 같은 파일로 재개해 주세요.`,
    );
  }
  const etag = response.headers.get('etag');
  if (!etag?.trim()) {
    throw new MultipartUploadError(
      '조각 응답의 ETag를 읽지 못했습니다. 저장소 CORS 설정을 확인해 주세요.',
    );
  }
  return etag;
}
