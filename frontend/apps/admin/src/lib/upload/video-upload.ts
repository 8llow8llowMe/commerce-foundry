import {
  CONFIRM_CHANGED,
  CONFIRM_GONE,
  confirmFailureWith,
  confirmUpload,
  IMAGE_EMPTY,
  issueAndPut,
  issueFailureWith,
  type DisplayUploadResult,
  type UploadResult,
} from './image-upload';

// 메인 전시 영상 업로드(#71 · BE #796). 흐름은 전시 이미지와 같다 — ① BFF 로 발급 ② 받은 주소로 스토리지에 직접 PUT(쿠키 없음 · 리다이렉트 금지)
// ③ 확정이 검증한 사본의 `publicUrl` 을 준다. 뼈대(`issueAndPut` · `confirmUpload`)는 `image-upload.ts` 와 같이 쓰고, 형식 · 크기 · 오류 문구만 영상 것이다.
// 영상 공개 주소는 전시 VIDEO 의 `pcUrl` 에만 넣는다. 대표 사진(포스터)은 이미지 업로드(`uploadDisplayImage`)로 올린다 —
// 서버는 주소의 확장자와 mediaType 을 대조하지 않으므로 칸마다 맞는 API 결과만 넣는 것이 화면의 몫이다(BE `display-media-upload-guide.md`).

export const DISPLAY_VIDEO_UPLOAD_PATH = '/api/v1/admin/displays/video-uploads';

/** BE `MediaFormat` 영상 — MP4 만. QuickTime(.mov) · webm 은 받지 않는다 */
export const VIDEO_CONTENT_TYPE = 'video/mp4';
/** 파일 고르기 창의 `accept` — 형식을 모르는 PC 에서도 .mp4 가 보이게 확장자를 함께 둔다 */
export const VIDEO_ACCEPT = `${VIDEO_CONTENT_TYPE},.mp4`;
/** BE 영상 상한(100MiB) */
export const VIDEO_MAX_BYTES = 100 * 1024 * 1024;

export const VIDEO_FORMAT_NOT_ALLOWED =
  'MP4 영상만 올릴 수 있습니다. 아이폰으로 찍은 영상은 MP4 로 내보낸 뒤 올려 주세요.';
export const VIDEO_SIZE_NOT_ALLOWED =
  '100MB 이하의 영상만 올릴 수 있습니다. 길이를 줄이거나 화질을 낮춰 내보낸 뒤 올려 주세요.';
export const VIDEO_EMPTY = IMAGE_EMPTY;
export const VIDEO_UPLOAD_UNAVAILABLE =
  '지금은 영상을 올릴 수 없습니다. 잠시 후 다시 시도해 주세요.';
export const VIDEO_UPLOAD_DISABLED =
  '영상 저장소가 아직 연결되지 않았습니다. 지금은 영상 대신 이미지를 넣어 주세요.';
/** 발급 401 — 화면을 지킨다. 다시 로그인한 뒤 같은 칸에서 다시 고르면 된다 */
export const VIDEO_UPLOAD_SESSION_EXPIRED =
  '로그인이 만료되어 영상을 올리지 못했습니다. 입력한 값은 그대로 두었습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 골라 주세요.';
/**
 * ② 실패 — 큰 파일은 올리는 동안 연결이 끊기기 쉽지만, 서명이 만료됐거나 저장소가 거절한 경우도 같은 문구다(원인을 가리지 못한다).
 * 키 하나는 한 번 올리는 자리라 발급부터 다시 한다
 */
export const VIDEO_UPLOAD_FAILED =
  '영상을 올리지 못했습니다. 인터넷 연결이 안정적인 곳에서 파일을 다시 골라 주세요.';
/** ③ 결과 모름 · 저장소 장애(012) — 큰 파일은 마무리(사본 만들기)가 늦을 수 있다. 같은 키로 확정만 다시 한다 */
export const VIDEO_CONFIRM_UNKNOWN =
  '영상을 올렸지만 마무리를 확인하지 못했습니다. 잠시 후 "다시 확인"을 눌러 주세요. 파일을 다시 고를 필요는 없습니다.';
/** ③ 401 — 키는 하루 동안 남아 있어 다시 로그인한 뒤 확정만 다시 하면 된다 */
export const VIDEO_CONFIRM_SESSION_EXPIRED =
  '로그인이 만료되어 영상을 마무리하지 못했습니다. 새 탭에서 어드민에 다시 로그인한 뒤 "다시 확인"을 눌러 주세요.';

/**
 * 발급 본문에 실을 형식. MP4 가 아니면 null.
 * 형식 칸이 비어 있으면 이름이 .mp4 일 때만 MP4 로 본다 — 브라우저는 운영체제의 확장자 → 형식 표로 `type` 을 채우는데,
 * 그 표에 mp4 가 없는 PC(일부 Windows · Linux 설정)는 빈 글자를 준다. 이름만 바꾼 다른 형식(.mov 등)은
 * 확정이 파일 앞부분(ftyp)을 다시 보아 거절한다(`MEDIA_UPLOAD_009`) — 여기서 너그러워도 공개되지 않는다.
 * 형식이 비어 있지 않은데 MP4 가 아니면(QuickTime 등) 이름과 관계없이 받지 않는다.
 */
export function videoContentType(
  file: Pick<File, 'type' | 'name'>,
): typeof VIDEO_CONTENT_TYPE | null {
  const type = file.type.trim().toLowerCase();
  if (type === VIDEO_CONTENT_TYPE) return VIDEO_CONTENT_TYPE;
  if (type === '' && /\.mp4$/i.test(file.name.trim())) return VIDEO_CONTENT_TYPE;
  return null;
}

/** 올리기 전 검사(형식 · 크기 1B ~ 100MB). 판정은 서버가 다시 한다 */
export function checkVideoFile(file: Pick<File, 'type' | 'size' | 'name'>): string | null {
  if (videoContentType(file) === null) return VIDEO_FORMAT_NOT_ALLOWED;
  if (file.size <= 0) return VIDEO_EMPTY;
  if (file.size > VIDEO_MAX_BYTES) return VIDEO_SIZE_NOT_ALLOWED;
  return null;
}

/**
 * 영상 발급 실패 → 화면 처리. 형식(009 · 요청 107 · 108) · 크기(010 · 요청 109) · 빈 파일(104)은 검사를 지나친 경우다.
 * 103(길이 없음)은 파일 크기를 읽지 못한 것이라 다시 고르게 한다.
 */
export const videoUploadFailure = issueFailureWith({
  codes: {
    MEDIA_UPLOAD_009: VIDEO_FORMAT_NOT_ALLOWED,
    MEDIA_UPLOAD_107: VIDEO_FORMAT_NOT_ALLOWED,
    MEDIA_UPLOAD_108: VIDEO_FORMAT_NOT_ALLOWED,
    MEDIA_UPLOAD_010: VIDEO_SIZE_NOT_ALLOWED,
    MEDIA_UPLOAD_109: VIDEO_SIZE_NOT_ALLOWED,
    MEDIA_UPLOAD_104: VIDEO_EMPTY,
    MEDIA_UPLOAD_103: VIDEO_UPLOAD_FAILED,
    MEDIA_UPLOAD_011: VIDEO_UPLOAD_DISABLED,
    MEDIA_UPLOAD_012: VIDEO_UPLOAD_UNAVAILABLE,
  },
  sessionExpired: VIDEO_UPLOAD_SESSION_EXPIRED,
  unavailable: VIDEO_UPLOAD_UNAVAILABLE,
});

/**
 * 영상 확정 실패 → 화면 처리. 없는 원본(008) · 잘못된 키(002 · 110)는 다시 고르게, 형식(009) · 크기(010)도 다시 고르게,
 * 저장소 미연결(011)은 안내만 한다. 원본이 바뀜(005, 409) · 저장소 장애(012) · 401 · 결과 모름은 같은 키로 "다시 확인"이다.
 */
export const videoConfirmFailure = confirmFailureWith({
  final: {
    MEDIA_UPLOAD_008: CONFIRM_GONE,
    MEDIA_UPLOAD_002: CONFIRM_GONE,
    MEDIA_UPLOAD_110: CONFIRM_GONE,
    MEDIA_UPLOAD_009: VIDEO_FORMAT_NOT_ALLOWED,
    MEDIA_UPLOAD_010: VIDEO_SIZE_NOT_ALLOWED,
    MEDIA_UPLOAD_011: VIDEO_UPLOAD_DISABLED,
  },
  retry: {
    MEDIA_UPLOAD_005: CONFIRM_CHANGED,
    MEDIA_UPLOAD_012: VIDEO_CONFIRM_UNKNOWN,
  },
  sessionExpired: VIDEO_CONFIRM_SESSION_EXPIRED,
  unknown: VIDEO_CONFIRM_UNKNOWN,
});

/** 영상 ①② 만 — 검사 뒤 발급 · PUT 하고 `uploadKey` 를 돌려준다. 실패는 결과로, 취소만 던진다 */
export function uploadVideo(
  file: File,
  { signal }: { signal?: AbortSignal } = {},
  fetchImpl: typeof fetch = fetch,
): Promise<UploadResult> {
  const invalid = checkVideoFile(file);
  if (invalid) return Promise.resolve({ ok: false, kind: 'error', message: invalid });
  return issueAndPut(
    file,
    {
      issuePath: DISPLAY_VIDEO_UPLOAD_PATH,
      contentType: VIDEO_CONTENT_TYPE,
      signal,
      issueFailure: videoUploadFailure,
      unavailable: VIDEO_UPLOAD_UNAVAILABLE,
      failed: VIDEO_UPLOAD_FAILED,
    },
    fetchImpl,
  );
}

/** 영상 ③ 만 — 처음 확정과 "다시 확인"이 같이 쓴다. 같은 키로 다시 불러도 같은 주소를 준다 */
export function confirmDisplayVideo(
  uploadKey: string,
  { signal }: { signal?: AbortSignal } = {},
  fetchImpl: typeof fetch = fetch,
): Promise<DisplayUploadResult> {
  return confirmUpload(
    `${DISPLAY_VIDEO_UPLOAD_PATH}/${encodeURIComponent(uploadKey)}/confirm`,
    uploadKey,
    { signal, failure: videoConfirmFailure },
    fetchImpl,
  );
}

/** 전시 영상 하나 — ①② 뒤 ③ 확정까지 해 공개 주소를 돌려준다 */
export async function uploadDisplayVideo(
  file: File,
  { signal }: { signal?: AbortSignal } = {},
  fetchImpl: typeof fetch = fetch,
): Promise<DisplayUploadResult> {
  const uploaded = await uploadVideo(file, { signal }, fetchImpl);
  if (!uploaded.ok) return uploaded;
  return confirmDisplayVideo(uploaded.uploadKey, { signal }, fetchImpl);
}
