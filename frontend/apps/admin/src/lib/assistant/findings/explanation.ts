import {
  isCodeName,
  isCount,
  isText,
  listOf,
  readJobView,
  readReceiptId,
  type AssistantJob,
} from '@/lib/assistant/job-request';
import { isInstant, isRecord } from '@/lib/assistant/question-result';
import type { AdminReadPermission } from '@/lib/auth/permissions';
import type { CodeName } from '@/lib/product/detail';
import { FINDING_TYPES, type FindingTypeCode } from './types';

/** 탐지 결과의 AI 설명(#224). 계약 정본은 `backend/docs/operations-assistant.md` "탐지 결과 설명"이다. */
export const FINDING_EXPLANATION_PATH = '/api/v1/admin/assistant/finding-explanations';

export type FindingExplanationBody = Readonly<{ type: FindingTypeCode }>;

type SeverityCount = { severity: CodeName; count: number };
type Sentence = { code: string; text: string };
export type FindingExplanation = {
  type: CodeName;
  countedAt: string;
  scanState: CodeName;
  /** 끝까지 실행한 적이 없을 때만 null */
  lastCompleteScanAt: string | null;
  /** 저장된 결과가 있는 심각도만. 비어도 "0건"이라는 뜻이 아니다 — 건수는 `sentences` 가 말한다 */
  severityCounts: SeverityCount[];
  sentences: Sentence[];
  notices: string[];
};

/** 종류별 조회 권한 — BE `AssistantFindingTypePolicy.readPermission` 과 같다. 서버가 다시 거른다. */
const TYPE_PERMISSIONS: Record<FindingTypeCode, AdminReadPermission> = {
  OVERDUE_FULFILLMENT: 'FULFILLMENT_READ',
  UNRESOLVED_RETURN: 'ORDER_READ',
  PAYMENT_UNKNOWN_STUCK: 'SETTLEMENT_READ',
  REPEATED_CANCELLATION: 'ORDER_READ',
  HIGH_VALUE_ORDER: 'ORDER_READ',
  SHARED_SHIPPING_ADDRESS: 'ORDER_READ',
  PAYMENT_FAILURE_SPIKE: 'SETTLEMENT_READ',
};

export function explainableTypes(
  permissions: readonly AdminReadPermission[] | null,
): FindingTypeCode[] {
  return FINDING_TYPES.filter((type) => permissions?.includes(TYPE_PERMISSIONS[type]));
}

function isSeverityCount(value: unknown): value is SeverityCount {
  return isRecord(value) && isCodeName(value.severity) && isCount(value.count);
}

/** 모르는 문장 코드도 받는다 — 화면은 `text` 만 보인다. */
function isSentence(value: unknown): value is Sentence {
  return isRecord(value) && isText(value.code) && isText(value.text);
}

function readExplanation(type: CodeName, value: unknown): FindingExplanation | null {
  if (!isRecord(value)) return null;
  const { countedAt, scanState, lastCompleteScanAt, openCount, severityCounts } = value;
  const { sentences, notices } = value;
  if (
    !isInstant(countedAt) ||
    !isCodeName(scanState) ||
    !(lastCompleteScanAt === null || isInstant(lastCompleteScanAt)) ||
    (scanState.code === 'NEVER_COMPLETED') !== (lastCompleteScanAt === null) ||
    !isCount(openCount) ||
    !listOf(severityCounts, isSeverityCount) ||
    !listOf(sentences, isSentence) ||
    sentences.length === 0 ||
    !listOf(notices, isText)
  )
    return null;
  return {
    type,
    countedAt,
    scanState,
    lastCompleteScanAt,
    severityCounts: openCount > 0 ? severityCounts.filter(({ count }) => count > 0) : [],
    sentences,
    notices,
  };
}

export const FINDING_EXPLANATION_JOB: AssistantJob<FindingExplanationBody, FindingExplanation> = {
  path: FINDING_EXPLANATION_PATH,
  readReceipt: (value, body) =>
    isRecord(value) && isCodeName(value.type) && value.type.code === body.type
      ? readReceiptId(value, 'explanationId')
      : null,
  readView: (value, id) => {
    const type = isRecord(value) ? value.type : null;
    if (!isCodeName(type)) return null;
    return readJobView(value, { idField: 'explanationId', id, resultField: 'explanation' }, (raw) =>
      readExplanation(type, raw),
    );
  },
  copy: {
    sending: '설명을 요청하는 중입니다.',
    unknown: '설명 요청이 접수됐는지 확인하지 못했습니다. 접수 결과를 다시 확인해 주세요.',
    retry: '설명을 요청하지 못했습니다. 잠시 후 다시 요청해 주세요.',
    notFound:
      '설명을 찾을 수 없습니다. 요청한 계정이 아니거나, 지금 볼 수 없는 종류일 수 있습니다.',
    byCode: {
      ASSISTANT_FINDING_001: {
        kind: 'retry',
        message: '지금 볼 수 없는 종류입니다. 탐지가 꺼져 있거나 조회 권한이 없을 수 있습니다.',
      },
      ASSISTANT_FINDING_003: {
        kind: 'retry',
        message: '이전 요청과 종류가 달라 접수하지 않았습니다. 다시 누르면 새로 요청합니다.',
      },
      ASSISTANT_FINDING_502: {
        kind: 'disabled',
        message: '지금은 AI 설명을 쓸 수 없습니다. 아래 탐지 결과 목록은 그대로 볼 수 있습니다.',
      },
    },
  },
};
