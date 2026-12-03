'use client';

import { Button } from '@cf/ui';
import { useEffect, useRef, useState } from 'react';
import { preparePreflightDownload, startPreflightDownload } from '@/lib/cafe24-preflight/download';
import { downloadIssue } from '@/lib/cafe24-preflight/request';

export function PreflightJobResult({ jobId, operatorId }: { jobId: string; operatorId: string }) {
  const pending = useRef<AbortController | null>(null);
  const [busy, setBusy] = useState(false);
  const [issue, setIssue] = useState<ReturnType<typeof downloadIssue> | null>(null);
  useEffect(() => () => pending.current?.abort(), []);
  useEffect(() => {
    if (issue?.kind !== 'limited') return;
    const timer = window.setTimeout(() => setIssue(null), issue.waitMs);
    return () => window.clearTimeout(timer);
  }, [issue]);
  const blocked = issue?.kind === 'limited' || issue?.kind === 'blocked';

  async function download() {
    if (pending.current || blocked) return;
    const controller = new AbortController();
    pending.current = controller;
    setBusy(true);
    setIssue(null);
    try {
      const url = await preparePreflightDownload(jobId, operatorId, controller.signal);
      if (!controller.signal.aborted) startPreflightDownload(url);
    } catch (cause) {
      if (!controller.signal.aborted) setIssue(downloadIssue(cause));
    } finally {
      pending.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  return (
    <section
      aria-label="상품 CSV 사전 검증 결과"
      className="flex flex-col items-start gap-3 rounded-md border border-border p-4"
    >
      <h2 className="font-semibold">사전 검증 결과</h2>
      <p className="text-sm text-muted-fg">
        결과는 작업이 끝난 뒤 최대 1시간 동안 다운로드할 수 있습니다.
      </p>
      <Button
        type="button"
        variant="secondary"
        disabled={busy || blocked}
        onClick={() => void download()}
      >
        {busy ? '다운로드 준비 중…' : '검증 결과 다운로드'}
      </Button>
      <p role="status" className="text-sm text-muted-fg empty:hidden">
        {issue?.kind === 'limited'
          ? '요청이 많습니다. 기다린 뒤 결과를 다시 요청할 수 있습니다.'
          : ''}
      </p>
      <p role="alert" className="text-sm text-danger empty:hidden">
        {issue?.kind !== 'limited' ? issue?.message : ''}
      </p>
    </section>
  );
}
