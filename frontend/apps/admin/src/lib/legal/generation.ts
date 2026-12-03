import { placeholdersOf, type LegalForm } from './form';
import type { LegalQuery } from './query';
import { LIMITS } from './types';

export const LEGAL_GENERATION_PATH = '/api/v1/admin/store/legal-document-drafts/generations';
export const LEGAL_GENERATION_OPERATOR_HEADER = 'x-cf-legal-operator';
export const LEGAL_GENERATION_SESSION_CHANGED = 'LEGAL_DRAFT_SESSION_CHANGED';
export const FACT_LIMIT = 600;

export type FactField = { key: string; label: string; question?: string };
export type TemplateSource = { templateId: string; version: number };
export type GenerationTemplate = TemplateSource & { fields: FactField[] };
export type GenerationInput = LegalQuery & {
  templateVersion: number;
  confirmedFacts: Record<string, string>;
};

export const GENERATION_STATUS = {
  QUEUED: '대기 중',
  RUNNING: '생성 중',
  SUCCEEDED: '생성 성공',
  FAILED: '생성 실패',
  CANCELLED: '작업 취소됨',
} as const;
export type DraftCandidate = LegalForm & {
  templateId: string;
  templateVersion: number;
  unresolvedItems: string[];
  reviewChecklist: string[];
};

export type GenerationJob = {
  status: keyof typeof GENERATION_STATUS;
  cancelRequested: boolean;
  candidate: DraftCandidate | null;
  reviewedAt: string | null;
};

export type ComparisonBase = {
  form: LegalForm;
  version: number | null;
  editRevision: number;
};

export function sameComparisonBase(a: ComparisonBase, b: ComparisonBase) {
  return (
    a.editRevision === b.editRevision &&
    a.version === b.version &&
    a.form.title === b.form.title &&
    a.form.body === b.form.body
  );
}

export function sameCandidate(a: DraftCandidate, b: DraftCandidate) {
  return (
    a.title === b.title &&
    a.body === b.body &&
    a.templateId === b.templateId &&
    a.templateVersion === b.templateVersion &&
    a.unresolvedItems.length === b.unresolvedItems.length &&
    a.unresolvedItems.every((item, index) => item === b.unresolvedItems[index]) &&
    a.reviewChecklist.length === b.reviewChecklist.length &&
    a.reviewChecklist.every((item, index) => item === b.reviewChecklist[index])
  );
}

function boundedText(value: unknown, max: number): value is string {
  return typeof value === 'string' && value.length <= max && value.trim() !== '';
}

function boundedItems(value: unknown, maxItems: number, maxLength: number): value is string[] {
  return (
    Array.isArray(value) &&
    value.length <= maxItems &&
    value.every((item) => boundedText(item, maxLength))
  );
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

// 템플릿 자체의 제목과 본문에서만 키를 얻는다. 체크리스트의 예시 빈칸은 입력 키가 아니다.
export function readGenerationTemplate(value: unknown, query: LegalQuery): GenerationTemplate {
  if (
    !isObject(value) ||
    value.type !== query.type ||
    value.locale !== query.locale ||
    !boundedText(value.templateId, 200) ||
    typeof value.version !== 'number' ||
    !Number.isSafeInteger(value.version) ||
    value.version < 1 ||
    typeof value.title !== 'string' ||
    typeof value.body !== 'string'
  ) {
    throw new Error('Invalid legal generation template');
  }
  const { tokens, strayMarks } = placeholdersOf({ title: value.title, body: value.body });
  if (strayMarks || tokens.length === 0 || tokens.length > 6) {
    throw new Error('Invalid legal generation fields');
  }
  const sections = new Map<string, { label: string; question: string }>();
  for (const [, label, key, question] of value.body.matchAll(
    /^\d+\. (.+)\r?\n\{\{([A-Z_]+)\}\}: (.+)$/gm,
  )) {
    if (key && label && question) sections.set(key, { label, question });
  }
  const fields = tokens.map((token): FactField => {
    const key = token.slice(2, -2);
    if (key === 'COMPANY_NAME') return { key, label: '공개 사업자명' };
    const section = sections.get(key);
    if (!section) throw new Error('Unsupported legal generation field');
    return { key, ...section };
  });
  return { templateId: value.templateId, version: value.version, fields };
}

/** BE LegalDraftInput의 한 줄 운영 정보 문자·UTF-16 길이 제한. 빈 입력은 미확인이다. */
export function isFactValue(value: string): boolean {
  const outsideAllowed = /[^\p{L}\p{M}\p{N}\p{Zs}.,;:/@'’()·%&+_–—~!?-]/u;
  return value.length <= FACT_LIMIT && !outsideAllowed.test(value);
}

export function readAcceptedJob(value: unknown): string {
  if (!isObject(value) || typeof value.jobId !== 'string' || !/^[1-9]\d{0,18}$/.test(value.jobId)) {
    throw new Error('Invalid legal generation receipt');
  }
  return value.jobId;
}

export function readGenerationJob(
  value: unknown,
  jobId: string,
  query: LegalQuery,
  source: TemplateSource,
): GenerationJob {
  if (!isObject(value) || value.jobId !== jobId || !isObject(value.status)) {
    throw new Error('Invalid legal generation job');
  }
  const code = value.status.code;
  if (typeof code !== 'string' || !Object.hasOwn(GENERATION_STATUS, code)) {
    throw new Error('Invalid legal generation status');
  }
  const status = code as GenerationJob['status'];
  const reviewedAt = value.reviewedAt ?? null;
  if (
    reviewedAt !== null &&
    (typeof reviewedAt !== 'string' ||
      !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(reviewedAt) ||
      !Number.isFinite(Date.parse(reviewedAt)))
  ) {
    throw new Error('Invalid legal review timestamp');
  }

  // 법률 API의 고정 취소 안내만 인식한다. 서버의 자유 형식 안내는 화면에 전달하지 않는다.
  const cancelRequested =
    (status === 'QUEUED' || status === 'RUNNING') && value.notice === '취소를 요청했습니다.';
  const candidate = value.candidate ?? null;
  if (candidate === null) return { status, cancelRequested, candidate, reviewedAt };
  if (
    status !== 'SUCCEEDED' ||
    !isObject(candidate) ||
    !isObject(candidate.type) ||
    candidate.type.code !== query.type ||
    candidate.locale !== query.locale ||
    candidate.templateId !== source.templateId ||
    candidate.templateVersion !== source.version ||
    !boundedText(candidate.title, LIMITS.title) ||
    !boundedText(candidate.body, LIMITS.body) ||
    !boundedItems(candidate.unresolvedItems, 6, 100) ||
    !candidate.unresolvedItems.every((item) => /^[A-Z_]+$/.test(item)) ||
    !boundedItems(candidate.reviewChecklist, 30, 1000)
  ) {
    throw new Error('Invalid legal candidate');
  }
  return {
    status,
    cancelRequested,
    reviewedAt,
    candidate: {
      title: candidate.title,
      body: candidate.body,
      templateId: source.templateId,
      templateVersion: source.version,
      unresolvedItems: candidate.unresolvedItems,
      reviewChecklist: candidate.reviewChecklist,
    },
  };
}
