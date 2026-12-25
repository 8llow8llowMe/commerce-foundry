import type { SupportMessage } from './support';

/** 자동 답변의 문장 한 조각. 저장되지 않아 이력과 스냅숏에 없고, 놓치면 다시 오지 않는다 */
export type SupportAnswerDelta = {
  type: 'answer.delta';
  sourceCustomerMessageId: string;
  index: number;
  text: string;
};
export type SupportAnswerFrame =
  SupportAnswerDelta | { type: 'answer.discarded'; sourceCustomerMessageId: string };

/** 작성 중인 자동 답변. 끝낸 답변은 원본만 기억해 뒤에 온 같은 원본의 조각을 버린다 */
export type SupportAnswerDraft = {
  sourceId: string;
  text: string;
  nextIndex: number;
  ended: boolean;
};

/** 이 대화의 답변 조각만 읽는다. 다른 대화이거나 형식이 다르면 undefined — 본문은 로그에 남기지 않는다 */
export function readSupportAnswerFrame(
  frame: Record<string, unknown>,
  conversationId: string,
): SupportAnswerFrame | undefined {
  const { type, sourceCustomerMessageId, index, text } = frame;
  if (
    frame.conversationId !== conversationId ||
    typeof sourceCustomerMessageId !== 'string' ||
    !sourceCustomerMessageId
  ) {
    return;
  }
  if (type === 'answer.discarded') return { type, sourceCustomerMessageId };
  if (
    type === 'answer.delta' &&
    typeof index === 'number' &&
    Number.isSafeInteger(index) &&
    index >= 0 &&
    typeof text === 'string' &&
    text
  ) {
    return { type, sourceCustomerMessageId, index, text };
  }
}

export function endedSupportAnswer(sourceId: string): SupportAnswerDraft {
  return { sourceId, text: '', nextIndex: 0, ended: true };
}

export function endSupportAnswer(draft: SupportAnswerDraft | null): SupportAnswerDraft | null {
  return draft && !draft.ended ? endedSupportAnswer(draft.sourceId) : draft;
}

export function applySupportAnswerFrame(
  draft: SupportAnswerDraft | null,
  frame: SupportAnswerFrame,
): SupportAnswerDraft | null {
  const sourceId = frame.sourceCustomerMessageId;
  const current = draft?.sourceId === sourceId ? draft : null;
  if (frame.type === 'answer.discarded') return current ? endSupportAnswer(current) : draft;
  if (current?.ended) return current;
  // 앞부분을 놓친 답변은 보이지 않는다. 서버는 처음부터 다시 보내지 않으므로 완성 답변을 기다린다.
  if (!current) {
    return frame.index === 0 ? { sourceId, text: frame.text, nextIndex: 1, ended: false } : draft;
  }
  if (frame.index !== current.nextIndex) return endSupportAnswer(current);
  // 조각은 완성 문장이라 이어 붙일 때 문장 사이가 붙지 않게 한다.
  const separator = /\s$/.test(current.text) || /^\s/.test(frame.text) ? '' : ' ';
  return {
    ...current,
    text: current.text + separator + frame.text,
    nextIndex: current.nextIndex + 1,
  };
}

/** 원본 뒤에 다른 메시지가 있으면 이미 답변했거나 지나간 질문이다. 아직 받지 못한 원본은 지나갔다고 보지 않는다 */
export function isSupportAnswerPast(sourceId: string, messages: readonly SupportMessage[]) {
  const position = messages.findIndex((message) => message.id === sourceId);
  return position !== -1 && position < messages.length - 1;
}
