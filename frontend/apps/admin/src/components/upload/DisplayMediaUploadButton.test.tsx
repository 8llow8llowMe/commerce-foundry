import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { IMAGE_ACCEPT } from '@/lib/upload/image-upload';
import {
  createMediaUploadSession,
  IDLE_UPLOAD_STATE,
  type MediaUploadState,
} from '@/lib/upload/media-upload-session';
import {
  DISPLAY_VIDEO_UPLOAD_PATH,
  VIDEO_ACCEPT,
  VIDEO_CONFIRM_UNKNOWN,
} from '@/lib/upload/video-upload';
import {
  DisplayMediaUploadButton,
  DisplayMediaUploadView,
  mediaKindConfig,
} from './DisplayMediaUploadButton';

describe('DisplayMediaUploadButton', () => {
  it('기본은 이미지 칸이다', () => {
    const html = renderToStaticMarkup(
      <DisplayMediaUploadButton label="파일" onUploaded={() => {}} />,
    );
    expect(html).toContain(`accept="${IMAGE_ACCEPT}"`);
    expect(html).toContain('JPG · PNG · WebP, 10MB 이하');
  });

  it('영상 칸은 MP4 · 100MB 안내와 accept 를 그리고, 처음에는 다시 확인이 없다', () => {
    const html = renderToStaticMarkup(
      <DisplayMediaUploadButton
        kind="video"
        label="1번째 영상 파일 올리기"
        onUploaded={() => {}}
      />,
    );
    expect(html).toContain('1번째 영상 파일 올리기');
    expect(html).toContain(`accept="${VIDEO_ACCEPT}"`);
    expect(html).toContain('MP4, 100MB 이하. 올리면 영상 주소 칸이 채워집니다.');
    expect(html).toMatch(/<p[^>]*aria-live="polite"/);
    expect(html).not.toMatch(/<input[^>]*disabled=/);
    expect(html).not.toContain('다시 확인');
  });

  it('꺼 두면 영상 고르기도 막는다', () => {
    const html = renderToStaticMarkup(
      <DisplayMediaUploadButton kind="video" label="파일" onUploaded={() => {}} disabled />,
    );
    expect(html).toMatch(/<input[^>]*disabled=""/);
  });
});

// 저장소 테스트는 node 환경(브라우저 DOM 없음)이라, 화면(`DisplayMediaUploadView`)은 상태별로 그려 보고
// 올리기 · 다시 확인 · 취소 흐름은 화면이 쓰는 진행 상태(`createMediaUploadSession`)에 실제 영상 단계(가짜 fetch)를 물려 시험한다.
describe('DisplayMediaUploadView', () => {
  const view = (state: MediaUploadState, disabled = false) =>
    renderToStaticMarkup(
      <DisplayMediaUploadView
        label="파일"
        accept={VIDEO_ACCEPT}
        hint="안내 문구"
        state={state}
        disabled={disabled}
        onPick={() => {}}
        onRetry={() => {}}
      />,
    );

  it('올리는 중에는 고르기를 막고 단계 안내를 보인다', () => {
    const html = view({ ...IDLE_UPLOAD_STATE, uploading: true, status: '마무리 확인 중…' });
    expect(html).toMatch(/<input[^>]*disabled=""/);
    expect(html).toContain('마무리 확인 중…');
    expect(html).not.toContain('안내 문구');
  });

  it('쉬는 중에는 안내 문구를 보이고 고를 수 있다', () => {
    const html = view(IDLE_UPLOAD_STATE);
    expect(html).toContain('안내 문구');
    expect(html).not.toMatch(/<input[^>]*disabled=/);
    expect(html).not.toContain('다시 확인');
  });

  it('확정만 실패했으면 오류와 다시 확인을 보인다', () => {
    const html = view({
      ...IDLE_UPLOAD_STATE,
      error: '마무리를 확인하지 못했습니다',
      retryKey: 'k',
    });
    expect(html).toContain('마무리를 확인하지 못했습니다');
    expect(html).toContain('aria-invalid="true"');
    expect(html).toContain('다시 확인');
  });

  it('올리는 중에는 다시 확인을 두지 않고, 꺼 두면 다시 확인도 막는다', () => {
    const uploading = view({ ...IDLE_UPLOAD_STATE, uploading: true, retryKey: 'k' });
    expect(uploading).not.toContain('다시 확인');
    const off = view({ ...IDLE_UPLOAD_STATE, retryKey: 'k' }, true);
    expect(off).toMatch(/<button[^>]*disabled=""[^>]*>다시 확인/);
  });
});

describe('영상 올리기 진행(createMediaUploadSession + 영상 단계)', () => {
  // 가짜 주소 · 키 — 실데이터를 쓰지 않는다(공개 저장소)
  const ticket = {
    uploadKey: '3f2a1c4e-8b7d-4e2a-9c1f-5a6b7c8d9e0f.mp4',
    uploadUrl: 'https://storage.example.com/bucket/uploads/x.mp4?X-Amz-Signature=abc',
    method: 'PUT',
    headers: { 'Content-Type': 'video/mp4' },
    expiresAt: '2026-11-01T03:05:00Z',
  };
  const confirmPath = `${DISPLAY_VIDEO_UPLOAD_PATH}/${ticket.uploadKey}/confirm`;
  const publicUrl = 'https://cdn.example.test/products/media/1/3f2a/abc.mp4';

  const envelope = (status: number, body: unknown) =>
    new Response(
      JSON.stringify({
        dataHeader: {
          success: status < 400,
          resultCode: null,
          resultMessage: null,
          fieldErrors: null,
        },
        dataBody: body,
      }),
      { status, headers: { 'content-type': 'application/json' } },
    );
  const file = () => new File([new Uint8Array(2048)], 'a.mp4', { type: 'video/mp4' });

  /** 발급 · 스토리지 PUT · 확정을 주소로 가려 답하는 가짜 fetch. `confirms` 는 확정 호출 순서대로의 응답이다 */
  function fakeFetch(
    confirms: (() => Promise<Response>)[],
    put: () => Promise<Response> = () => Promise.resolve(new Response(null, { status: 200 })),
  ) {
    let confirmCalls = 0;
    return vi.fn<typeof fetch>((input) => {
      const url = String(input);
      if (url === DISPLAY_VIDEO_UPLOAD_PATH) return Promise.resolve(envelope(201, ticket));
      if (url === ticket.uploadUrl) return put();
      if (url === confirmPath) return confirms[confirmCalls++]!();
      return Promise.reject(new Error(`unexpected ${url}`));
    });
  }
  const confirmed = () => Promise.resolve(envelope(200, { publicUrl }));

  function setup(fetchImpl: typeof fetch) {
    const config = mediaKindConfig('video', fetchImpl);
    const onUploaded = vi.fn();
    const onUploadingChange = vi.fn();
    const session = createMediaUploadSession(config, { onUploaded, onUploadingChange });
    const seen: MediaUploadState[] = [];
    session.subscribe(() => seen.push(session.getState()));
    return { session, onUploaded, onUploadingChange, seen };
  }

  it('성공하면 올리는 중 → 마무리 확인 중으로 바뀌고 공개 주소를 넘긴다', async () => {
    const fetchImpl = fakeFetch([confirmed]);
    const { session, onUploaded, onUploadingChange, seen } = setup(fetchImpl);
    await session.upload(file());

    const statuses = seen.filter((state) => state.uploading).map((state) => state.status);
    expect(statuses[0]).toContain('을 올리는 중');
    expect(statuses).toContain('다 올렸습니다. 마무리 확인 중…');
    expect(statuses.indexOf('다 올렸습니다. 마무리 확인 중…')).toBeGreaterThan(0);
    expect(onUploaded).toHaveBeenCalledExactlyOnceWith(publicUrl);
    expect(onUploadingChange.mock.calls).toEqual([[true], [false]]);
    expect(session.getState()).toMatchObject({ uploading: false, error: null, retryKey: null });
    // 발급 → PUT → 확정 순서
    expect(fetchImpl.mock.calls.map(([input]) => String(input))).toEqual([
      DISPLAY_VIDEO_UPLOAD_PATH,
      ticket.uploadUrl,
      confirmPath,
    ]);
  });

  it('확정만 실패하면 오류와 키를 남기고, 다시 확인은 같은 키로 확정만 다시 해 성공한다', async () => {
    const fetchImpl = fakeFetch([
      () => Promise.reject(new TypeError('Failed to fetch')),
      confirmed,
    ]);
    const { session, onUploaded, onUploadingChange } = setup(fetchImpl);
    await session.upload(file());

    expect(onUploaded).not.toHaveBeenCalled();
    expect(session.getState()).toMatchObject({
      uploading: false,
      error: VIDEO_CONFIRM_UNKNOWN,
      retryKey: ticket.uploadKey,
    });
    // 발급 · PUT 은 한 번뿐이다 — 파일을 다시 고르지 않는다
    expect(fetchImpl).toHaveBeenCalledTimes(3);

    await session.retry();
    expect(onUploaded).toHaveBeenCalledExactlyOnceWith(publicUrl);
    expect(session.getState()).toMatchObject({ uploading: false, error: null, retryKey: null });
    const urls = fetchImpl.mock.calls.map(([input]) => String(input));
    expect(urls).toEqual([DISPLAY_VIDEO_UPLOAD_PATH, ticket.uploadUrl, confirmPath, confirmPath]);
    // 올리는 칸 수를 세는 부모에게는 처음 올릴 때와 다시 확인할 때 각각 시작 · 끝이 간다
    expect(onUploadingChange.mock.calls).toEqual([[true], [false], [true], [false]]);
  });

  it('확정 실패 키가 없으면 다시 확인은 아무것도 하지 않는다', async () => {
    const fetchImpl = fakeFetch([confirmed]);
    const { session } = setup(fetchImpl);
    await session.retry();
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('올리는 동안 올리는 중으로 알리고 고르기를 막으며, 끝나면 푼다', async () => {
    let finishPut!: () => void;
    let putStarted!: () => void;
    const started = new Promise<void>((resolve) => (putStarted = resolve));
    const fetchImpl = fakeFetch([confirmed], () => {
      putStarted();
      return new Promise((resolve) => {
        finishPut = () => resolve(new Response(null, { status: 200 }));
      });
    });
    const { session, onUploadingChange } = setup(fetchImpl);
    const done = session.upload(file());
    await started;

    expect(onUploadingChange.mock.calls).toEqual([[true]]);
    const middle = session.getState();
    expect(middle.uploading).toBe(true);
    const html = renderToStaticMarkup(
      <DisplayMediaUploadView
        label="파일"
        accept={VIDEO_ACCEPT}
        hint="안내"
        state={middle}
        onPick={() => {}}
        onRetry={() => {}}
      />,
    );
    expect(html).toMatch(/<input[^>]*disabled=""/);

    finishPut();
    await done;
    expect(onUploadingChange.mock.calls).toEqual([[true], [false]]);
    expect(session.getState().uploading).toBe(false);
  });

  it('올리는 중에 칸이 사라지면(dispose) 취소하고 끝났다고 알리며 결과는 버린다', async () => {
    let finishPut!: () => void;
    let putStarted!: () => void;
    const started = new Promise<void>((resolve) => (putStarted = resolve));
    const fetchImpl = fakeFetch([confirmed], () => {
      putStarted();
      return new Promise((resolve) => {
        finishPut = () => resolve(new Response(null, { status: 200 }));
      });
    });
    const { session, onUploaded, onUploadingChange } = setup(fetchImpl);
    const done = session.upload(file());
    await started;

    session.dispose();
    expect(onUploadingChange.mock.calls).toEqual([[true], [false]]);

    finishPut();
    await done;
    expect(onUploaded).not.toHaveBeenCalled();
    // 이미 끝났다고 알렸으므로 다시 알리지 않는다
    expect(onUploadingChange.mock.calls).toEqual([[true], [false]]);
  });

  it('올리지 않았으면 dispose 는 아무것도 알리지 않는다', () => {
    const { session, onUploadingChange } = setup(fakeFetch([]));
    session.dispose();
    expect(onUploadingChange).not.toHaveBeenCalled();
  });

  it('이 칸만의 추가 검사에 걸리면(reject) 오류만 보이고 서버를 부르지 않는다', () => {
    const fetchImpl = fakeFetch([]);
    const { session } = setup(fetchImpl);
    session.reject('장당 5MB 이하만 올릴 수 있습니다.');
    expect(session.getState()).toMatchObject({
      error: '장당 5MB 이하만 올릴 수 있습니다.',
      retryKey: null,
      uploading: false,
    });
    expect(fetchImpl).not.toHaveBeenCalled();
  });
});
