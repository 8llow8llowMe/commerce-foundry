import { describe, expect, it } from 'vitest';
import {
  applySupportAnswerFrame,
  isSupportAnswerPast,
  type SupportAnswerDraft,
  type SupportAnswerFrame,
} from './support-answer';

const delta = (index: number, text: string, source = '7'): SupportAnswerFrame => ({
  type: 'answer.delta',
  sourceCustomerMessageId: source,
  index,
  text,
});
const apply = (...frames: SupportAnswerFrame[]) =>
  frames.reduce<SupportAnswerDraft | null>(applySupportAnswerFrame, null);

describe('applySupportAnswerFrame', () => {
  it('문장 사이가 붙지 않게 순서대로 잇고 이미 있는 공백은 늘리지 않는다', () => {
    expect(
      apply(delta(0, 'One.'), delta(1, 'Two.'), delta(2, '\nThree. '), delta(3, 'Four.')),
    ).toMatchObject({ text: 'One. Two.\nThree. Four.', ended: false });
  });

  it.each([
    ['빈틈', [0, 2, 3]],
    ['중복', [0, 1, 1, 2]],
    ['역행', [0, 1, 0, 1]],
  ])('%s이 있으면 지우고 뒤의 조각도 붙이지 않는다', (_name, indexes) => {
    expect(apply(...indexes.map((index) => delta(index, 'Sentence.')))).toMatchObject({
      text: '',
      ended: true,
    });
  });

  it('앞부분을 놓친 답변은 만들지 않고, 다른 원본의 늦은 조각은 진행 중인 답변을 건드리지 않는다', () => {
    expect(apply(delta(1, 'Two.'))).toBeNull();
    expect(
      apply(delta(0, 'New.', '9'), delta(3, 'Old.'), {
        type: 'answer.discarded',
        sourceCustomerMessageId: '7',
      }),
    ).toMatchObject({ sourceId: '9', text: 'New.', ended: false });
  });
});

it('원본 뒤에 메시지가 있을 때만 지나간 질문으로 본다', () => {
  const messages = [
    { id: '7', seq: 1, authorType: 'CUSTOMER', content: 'Question' },
    { id: '8', seq: 2, authorType: 'AI', content: 'Answer' },
  ];
  expect(isSupportAnswerPast('7', messages)).toBe(true);
  expect(isSupportAnswerPast('8', messages)).toBe(false);
  expect(isSupportAnswerPast('9', messages)).toBe(false);
});
