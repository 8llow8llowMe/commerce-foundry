import { apiFetch } from '@cf/api-client';
import { jobApiPath } from '@/lib/job/detail';
import { PREFLIGHT_OPERATOR_HEADER } from './contract';

const MAX_RESULT_BYTES = 10 * 1024 * 1024;

export async function preparePreflightDownload(
  jobId: string,
  operatorId: string,
  signal: AbortSignal,
): Promise<URL> {
  const result = await apiFetch<unknown>(`${jobApiPath(jobId)}/result-download`, {
    method: 'POST',
    headers: { [PREFLIGHT_OPERATOR_HEADER]: operatorId },
    cache: 'no-store',
    signal,
  });
  const url = readDownloadUrl(result, window.location.protocol);
  if (!url) throw new Error('Invalid preflight download response');
  return url;
}

function readDownloadUrl(value: unknown, pageProtocol: string): URL | null {
  if (typeof value !== 'object' || value === null) return null;
  const { url, expiresAt, fileName, contentType, sizeBytes } = value as Record<string, unknown>;
  if (
    typeof url !== 'string' ||
    !/^https?:\/\//.test(url) ||
    typeof expiresAt !== 'string' ||
    !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(expiresAt) ||
    !(Date.parse(expiresAt) > Date.now()) ||
    fileName !== 'cafe24-product-preflight.json' ||
    contentType !== 'application/json' ||
    typeof sizeBytes !== 'number' ||
    !Number.isSafeInteger(sizeBytes) ||
    sizeBytes < 1 ||
    sizeBytes > MAX_RESULT_BYTES
  ) {
    return null;
  }
  try {
    const parsed = new URL(url);
    if (parsed.username || parsed.password || parsed.hash) return null;
    return parsed.protocol === 'https:' || (pageProtocol === 'http:' && parsed.protocol === 'http:')
      ? parsed
      : null;
  } catch {
    return null;
  }
}

export function startPreflightDownload(url: URL): void {
  const link = document.createElement('a');
  link.href = url.href;
  link.download = '';
  link.rel = 'noopener noreferrer';
  link.referrerPolicy = 'no-referrer';
  document.body.append(link);
  try {
    link.click();
  } finally {
    link.remove();
  }
}
