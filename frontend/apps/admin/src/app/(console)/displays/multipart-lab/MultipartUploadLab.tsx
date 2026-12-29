'use client';

import { ApiError, createIdempotencyKey } from '@cf/api-client';
import { Button, TextField } from '@cf/ui';
import { useEffect, useRef, useState } from 'react';
import { formatWait } from '@/lib/auth/login-cooldown';
import { useLoginCooldown } from '@/lib/auth/use-login-cooldown';
import {
  type CompletedPart,
  createMultipartClient,
  MULTIPART_MEDIA_TYPES,
  multipartSessionId,
  type MultipartSession,
  multipartUploadMessage,
} from '@/lib/upload/multipart-upload';

const SESSION_STATUS: Record<MultipartSession['status'], string> = {
  CREATING: '세션 생성 중',
  UPLOADING: '전송 가능',
  COMPLETING: '저장소 조립 중',
  CANCELING: '서버 취소 중',
  UPLOADED: '비공개 격리 완료',
  CANCELED: '취소 완료',
  EXPIRED: '만료',
};

const SCAN_STATUS = {
  READY: '검사 통과 (READY)',
  REJECTED: '검사 거부 (REJECTED)',
};

export function MultipartUploadStatus({ session }: { session: MultipartSession }) {
  const { status, scanStatus } = session;
  return (
    <>
      <p>{SESSION_STATUS[status]}</p>
      {status === 'UPLOADED' && (
        <p>
          {scanStatus === 'READY' || scanStatus === 'REJECTED'
            ? SCAN_STATUS[scanStatus]
            : '검사 결과 미확인'}
        </p>
      )}
    </>
  );
}

export function MultipartUploadLab() {
  const [file, setFile] = useState<File | null>(null);
  const [idInput, setIdInput] = useState('');
  const [session, setSession] = useState<MultipartSession | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [activity, setActivity] = useState('');
  const [error, setError] = useState('');
  const request = useRef<AbortController | null>(null);
  const createAttempt = useRef<string | null>(null);
  const pendingComplete = useRef<{ id: string; parts: CompletedPart[] } | null>(null);
  const id = multipartSessionId(idInput);
  const startCooldown = useLoginCooldown();
  const resumeCooldown = useLoginCooldown();

  useEffect(() => () => request.current?.abort(), []);

  function stop(message: string) {
    request.current?.abort();
    request.current = null;
    setActivity('');
    setError(message);
  }

  function changeSessionId(value: string) {
    setIdInput(value);
    if (multipartSessionId(value) === id) return;
    stop('');
    setSession(null);
    setProgress(null);
    pendingComplete.current = null;
  }

  function showSession(next: MultipartSession, signal: AbortSignal) {
    signal.throwIfAborted();
    setIdInput(next.sessionId);
    setSession(next);
  }

  async function run(
    task: (signal: AbortSignal) => Promise<void>,
    applyCooldown?: (cause: unknown) => boolean,
  ) {
    if (request.current) return;
    const controller = new AbortController();
    request.current = controller;
    setActivity('세션 확인 중');
    setError('');
    try {
      await task(controller.signal);
    } catch (cause) {
      if (controller.signal.aborted) return;
      if (!(cause instanceof ApiError && cause.code === 'MULTIPART_UPLOAD_011')) {
        applyCooldown?.(cause);
      }
      setError(multipartUploadMessage(cause));
    } finally {
      if (request.current === controller) {
        request.current = null;
        setActivity('');
      }
    }
  }

  async function continueUpload(
    current: MultipartSession,
    selected: File | null,
    signal: AbortSignal,
  ) {
    showSession(current, signal);
    const api = createMultipartClient();
    let pending = pendingComplete.current;
    if (current.status === 'UPLOADING' && selected) {
      setActivity('저장된 조각 확인 및 전송 중');
      setProgress(0);
      const parts = await api.uploadParts(current, selected, signal, setProgress);
      signal.throwIfAborted();
      pending = { id: current.sessionId, parts };
      pendingComplete.current = pending;
    } else if (current.status !== 'COMPLETING') {
      return;
    } else if (pending?.id !== current.sessionId) {
      setError(
        '완료 요청을 보낸 원래 탭에서 다시 시도하거나, 잠시 후 이 세션의 상태를 확인해 주세요.',
      );
      return;
    }
    setActivity('비공개 격리 공간에서 조립 중');
    const completed = await api.complete(current.sessionId, pending.parts, signal);
    showSession(completed, signal);
    if (completed.status === 'UPLOADED') pendingComplete.current = null;
  }

  function start() {
    if (!file) return;
    if (startCooldown.remainingSec > 0) return;
    void run(async (signal) => {
      createAttempt.current ??= createIdempotencyKey();
      const api = createMultipartClient();
      let created: MultipartSession;
      try {
        created = await api.start(file, createAttempt.current, signal);
      } catch (cause) {
        // 응답을 잃었거나 처리 중이면 같은 멱등 키로만 재시도한다.
        if (
          cause instanceof ApiError &&
          cause.status !== null &&
          cause.status >= 400 &&
          cause.status < 500 &&
          cause.status !== 409 &&
          cause.status !== 429
        ) {
          createAttempt.current = null;
        }
        throw cause;
      }
      signal.throwIfAborted();
      createAttempt.current = null;
      pendingComplete.current = null;
      setProgress(null);
      await continueUpload(created, file, signal);
    }, startCooldown.startFrom);
  }

  function resume() {
    if (!id || resumeCooldown.remainingSec > 0) return;
    void run(async (signal) => {
      const current = await createMultipartClient().get(id, signal);
      await continueUpload(current, file, signal);
    }, resumeCooldown.startFrom);
  }

  function cancel() {
    if (!session || id !== session.sessionId) return;
    void run(async (signal) => {
      setActivity('서버 세션 취소 중');
      const canceled = await createMultipartClient().cancel(session.sessionId, signal);
      showSession(canceled, signal);
      if (canceled.status === 'CANCELED' || canceled.status === 'EXPIRED') {
        pendingComplete.current = null;
        setProgress(null);
      }
    });
  }

  const canCancel =
    session && ['CREATING', 'UPLOADING', 'COMPLETING', 'CANCELING'].includes(session.status);

  return (
    <div className="max-w-3xl space-y-6">
      <header className="space-y-2">
        <h1 className="text-2xl font-semibold text-fg">멀티파트 업로드 검증</h1>
        <p className="text-sm text-muted-fg">
          JPEG, PNG, WebP, MP4를 검증할 수 있습니다. 조립을 마친 파일은 비공개 격리 공간에
          보관됩니다.
        </p>
      </header>
      <div className="space-y-4 rounded-md bg-muted p-4">
        <TextField
          label="검증 파일"
          type="file"
          accept={MULTIPART_MEDIA_TYPES.join(',')}
          disabled={Boolean(activity)}
          onChange={(event) => {
            setFile(event.target.files?.item(0) ?? null);
            createAttempt.current = null;
          }}
        />
        <Button
          disabled={!file || Boolean(activity) || startCooldown.remainingSec > 0}
          onClick={start}
        >
          {startCooldown.remainingSec > 0
            ? `${formatWait(startCooldown.remainingSec)} 후 업로드`
            : '새 세션으로 업로드'}
        </Button>
      </div>
      <div className="space-y-4">
        <TextField
          label="업로드 세션 ID"
          value={idInput}
          onChange={(event) => changeSessionId(event.target.value)}
          autoComplete="off"
          spellCheck={false}
        />
        <p className="text-sm text-muted-fg">
          재개하려면 세션 ID를 입력하고 처음 전송한 파일을 다시 선택해 주세요.
        </p>
        <div className="flex flex-wrap gap-2">
          <Button
            variant="secondary"
            disabled={!id || Boolean(activity) || resumeCooldown.remainingSec > 0}
            onClick={resume}
          >
            {resumeCooldown.remainingSec > 0
              ? `${formatWait(resumeCooldown.remainingSec)} 후 세션 확인`
              : file
                ? '세션 확인 및 재개'
                : '세션 상태 확인'}
          </Button>
          {activity && (
            <Button
              variant="secondary"
              onClick={() => stop('브라우저의 요청을 중단했습니다. 세션 상태를 확인해 주세요.')}
            >
              브라우저 전송 중단
            </Button>
          )}
          {canCancel && (
            <Button variant="secondary" disabled={Boolean(activity)} onClick={cancel}>
              서버 세션 취소
            </Button>
          )}
        </div>
      </div>
      <div aria-live="polite" className="space-y-2 text-sm text-fg">
        {session && <MultipartUploadStatus session={session} />}
        {activity && <p>{activity}</p>}
        {session && progress !== null && (
          <p>
            확인한 조각 {progress} / {session.partCount}
          </p>
        )}
      </div>
      {error && (
        <p role="alert" className="text-sm text-danger">
          {error}
        </p>
      )}
    </div>
  );
}
