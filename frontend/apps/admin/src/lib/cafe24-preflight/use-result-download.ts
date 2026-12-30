import { useEffect, useRef, useState } from 'react';
import { preparePreflightDownload, startPreflightDownload } from './download';
import { downloadIssue } from './request';

/** 카페24 작업 결과 파일 내려받기. 누를 때만 주소를 발급하고 주소는 상태에 두지 않는다 */
export function useResultDownload({
  jobId,
  operatorId,
  fileName,
  resultName,
}: {
  jobId: string;
  operatorId: string;
  fileName: string;
  resultName?: string;
}) {
  const pending = useRef<AbortController | null>(null);
  const [busy, setBusy] = useState(false);
  const [issue, setIssue] = useState<ReturnType<typeof downloadIssue> | null>(null);
  useEffect(() => () => pending.current?.abort(), []);
  useEffect(() => {
    if (issue?.kind !== 'limited') return;
    const timer = window.setTimeout(() => setIssue(null), issue.waitMs);
    return () => window.clearTimeout(timer);
  }, [issue]);
  const blocked =
    issue?.kind === 'limited' || issue?.kind === 'blocked' || issue?.kind === 'expired';

  async function download() {
    if (pending.current || blocked) return;
    const controller = new AbortController();
    pending.current = controller;
    setBusy(true);
    setIssue(null);
    try {
      const url = await preparePreflightDownload(jobId, operatorId, controller.signal, fileName);
      if (!controller.signal.aborted) startPreflightDownload(url);
    } catch (cause) {
      if (!controller.signal.aborted) setIssue(downloadIssue(cause, resultName));
    } finally {
      pending.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  return { busy, blocked, issue, download };
}
