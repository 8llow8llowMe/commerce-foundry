import { readAcceptedJob, type TemplateSource } from './generation';
import type { LegalQuery } from './query';

export type RememberedReceipt = {
  jobId: string;
  source: TemplateSource;
  documentVersion: number | null;
};

function receiptKey(operatorId: string, query: LegalQuery): string {
  return `cf-legal-generation:${operatorId}:${query.type}:${query.locale}`;
}

export function readRememberedReceipt(
  operatorId: string,
  query: LegalQuery,
): RememberedReceipt | null {
  try {
    const stored = window.sessionStorage.getItem(receiptKey(operatorId, query));
    if (stored === null) return null;
    const value = JSON.parse(stored) as Partial<RememberedReceipt> | null;
    const source = value?.source;
    const documentVersion = value?.documentVersion;
    if (
      !value ||
      !source ||
      typeof source.templateId !== 'string' ||
      !source.templateId.trim() ||
      source.templateId.length > 200 ||
      !Number.isSafeInteger(source.version) ||
      source.version < 1 ||
      (documentVersion !== null &&
        (typeof documentVersion !== 'number' ||
          !Number.isSafeInteger(documentVersion) ||
          documentVersion < 0))
    ) {
      return null;
    }
    return {
      jobId: readAcceptedJob(value),
      source: { templateId: source.templateId, version: source.version },
      documentVersion,
    };
  } catch {
    return null;
  }
}

export function rememberReceipt(
  operatorId: string,
  query: LegalQuery,
  { jobId, source, documentVersion }: RememberedReceipt,
) {
  try {
    // 이 탭에 접수 식별 정보만 보관한다. 상태와 후보는 본인 전용 API에서 읽는다.
    window.sessionStorage.setItem(
      receiptKey(operatorId, query),
      JSON.stringify({
        jobId,
        source: { templateId: source.templateId, version: source.version },
        documentVersion,
      }),
    );
  } catch {
    // 브라우저가 저장을 제한해도 열린 화면에서 작업을 조회할 수 있다.
  }
}

export function forgetReceipt(operatorId: string, query: LegalQuery) {
  try {
    window.sessionStorage.removeItem(receiptKey(operatorId, query));
  } catch {
    // 브라우저가 저장을 제한해도 화면의 작업은 별도로 폐기한다.
  }
}
