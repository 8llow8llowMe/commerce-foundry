import { describe, expect, it } from 'vitest';
import {
  isFactValue,
  readAcceptedJob,
  readGenerationJob,
  readGenerationTemplate,
} from './generation';

const query = { type: 'TERMS', locale: 'ko' } as const;

describe('법률 생성 응답과 사실 입력 확인', () => {
  it('일치하는 문서의 제목과 본문 빈칸만 사용한다', () => {
    const template = {
      ...query,
      templateId: 'legal-terms-ko',
      version: 1,
      title: '{{COMPANY_NAME}} 안내',
      body: '{{COMPANY_NAME}} 안내\r\n\r\n1. 운영\r\n{{SERVICE_SCOPE}}: 운영 정보를 확인한다.',
      checklist: ['예시 {{IGNORE_ME}}'],
    };
    expect(readGenerationTemplate(template, query)).toEqual({
      templateId: 'legal-terms-ko',
      version: 1,
      fields: [
        { key: 'COMPANY_NAME', label: '공개 사업자명' },
        { key: 'SERVICE_SCOPE', label: '운영', question: '운영 정보를 확인한다.' },
      ],
    });
    for (const invalid of [
      { ...template, locale: 'en' },
      { ...template, version: 0 },
      { ...template, body: '임의 문구 {{UNRECOGNIZED}}' },
      { ...template, title: '짝이 없는 {{ 표시' },
    ]) {
      expect(() => readGenerationTemplate(invalid, query)).toThrow();
    }
  });

  it('빈칸과 한 줄 운영 정보만 허용한다', () => {
    for (const value of ['', '공개 연락처 / Exámple Group', '가'.repeat(600)])
      expect(isFactValue(value)).toBe(true);
    for (const value of [
      '문자\n',
      '\t문자',
      '<b>본문</b>',
      '{{항목}}',
      '가'.repeat(601),
      '문자\u2028문자',
    ])
      expect(isFactValue(value)).toBe(false);
  });

  it('문자열 작업 ID와 같은 작업의 계약 범위 상태만 읽는다', () => {
    expect(readAcceptedJob({ jobId: '9007199254771005' })).toBe('9007199254771005');
    expect(() => readAcceptedJob({ jobId: '1/review' })).toThrow();
    expect(() => readAcceptedJob({ jobId: 123 })).toThrow();
    const source = { templateId: 'legal-terms-ko', version: 1 };
    const result = { jobId: '123', status: { code: 'SUCCEEDED' }, candidate: null };
    expect(readGenerationJob(result, '123', query, source)).toEqual({
      status: 'SUCCEEDED',
      cancelRequested: false,
      candidate: null,
      reviewedAt: null,
    });
    const running = { ...result, status: { code: 'RUNNING' } };
    expect(
      readGenerationJob({ ...running, notice: '취소를 요청했습니다.' }, '123', query, source)
        .cancelRequested,
    ).toBe(true);
    expect(
      readGenerationJob({ ...running, notice: '합성 안내 원문' }, '123', query, source)
        .cancelRequested,
    ).toBe(false);
    expect(() => readGenerationJob({ ...result, jobId: '456' }, '123', query, source)).toThrow();
    expect(() =>
      readGenerationJob({ ...result, status: { code: 'UNKNOWN' } }, '123', query, source),
    ).toThrow();

    const candidate = {
      type: { code: 'TERMS' },
      locale: 'ko',
      title: 'Synthetic title',
      body: 'Synthetic body',
      templateId: source.templateId,
      templateVersion: source.version,
      unresolvedItems: ['SERVICE_SCOPE'],
      reviewChecklist: ['Review synthetic facts'],
    };
    expect(readGenerationJob({ ...result, candidate }, '123', query, source).candidate?.body).toBe(
      candidate.body,
    );
    for (const invalid of [
      { locale: 'en' },
      { type: { code: 'PRIVACY' } },
      { templateVersion: 2 },
      { templateId: 'other' },
      { body: 'x'.repeat(50_001) },
      { unresolvedItems: ['bad item'] },
    ]) {
      expect(() =>
        readGenerationJob(
          { ...result, candidate: { ...candidate, ...invalid } },
          '123',
          query,
          source,
        ),
      ).toThrow();
    }
    expect(() =>
      readGenerationJob(
        { ...result, candidate, reviewedAt: 'not an instant' },
        '123',
        query,
        source,
      ),
    ).toThrow();
  });
});
