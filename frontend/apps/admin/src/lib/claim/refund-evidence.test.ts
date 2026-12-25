import { describe, expect, it } from 'vitest';
import {
  EMPTY_REFUND_EVIDENCE,
  REFUNDED_ON_INVALID,
  REFUNDED_ON_REQUIRED,
  TRANSFER_REFERENCE_INVALID,
  TRANSFER_REFERENCE_REQUIRED,
  refundEvidenceBody,
  refundEvidenceErrors,
} from './refund-evidence';

const evidence = (refundedOn: string, transferReference: string) => ({
  refundedOn,
  transferReference,
});

describe('refundEvidenceErrors', () => {
  it('둘 다 비었거나 둘 다 맞으면 통과한다. 미래 날짜는 서버에 맡긴다', () => {
    expect(refundEvidenceErrors(EMPTY_REFUND_EVIDENCE)).toEqual({});
    expect(refundEvidenceErrors(evidence('', '  '))).toEqual({});
    expect(refundEvidenceErrors(evidence('2026-11-02', ' TEST-0001 '))).toEqual({});
    expect(refundEvidenceErrors(evidence('2999-12-31', 'a'.repeat(50)))).toEqual({});
  });

  it('한 칸만 채우면 빈 칸을 알려 준다', () => {
    expect(refundEvidenceErrors(evidence('', 'TEST-0001'))).toEqual({
      refundedOn: REFUNDED_ON_REQUIRED,
    });
    expect(refundEvidenceErrors(evidence('2026-11-02', ' '))).toEqual({
      transferReference: TRANSFER_REFERENCE_REQUIRED,
    });
  });

  it.each(['2026-02-30', '2026-2-3', '12026-11-02', '20261102'])(
    '없는 날짜 · 형식이 다른 날짜 %s 를 막는다',
    (date) => {
      expect(refundEvidenceErrors(evidence(date, 'TEST-0001'))).toEqual({
        refundedOn: REFUNDED_ON_INVALID,
      });
    },
  );

  it('치다 만 날짜는 두 칸이 비어 보여도 막는다', () => {
    expect(refundEvidenceErrors(EMPTY_REFUND_EVIDENCE, true).refundedOn).toBe(REFUNDED_ON_INVALID);
  });

  it.each(['---', 'TEST_1', 'TEST 1', '확인1', 'a'.repeat(51), 'TEST１'])(
    '확인번호 형식 %s 를 막는다',
    (reference) => {
      expect(refundEvidenceErrors(evidence('2026-11-02', reference))).toEqual({
        transferReference: TRANSFER_REFERENCE_INVALID,
      });
    },
  );
});

describe('refundEvidenceBody', () => {
  it('두 칸이 있을 때만 칸을 만들고 확인번호의 앞뒤 공백을 뺀다', () => {
    expect(refundEvidenceBody(evidence('2026-11-02', ' TEST-0001 '))).toEqual({
      refundedOn: '2026-11-02',
      transferReference: 'TEST-0001',
    });
    expect(refundEvidenceBody(EMPTY_REFUND_EVIDENCE)).toEqual({});
  });
});
