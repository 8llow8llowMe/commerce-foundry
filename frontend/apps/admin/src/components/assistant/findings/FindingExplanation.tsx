'use client';

import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { IntakeButton, IntakeStatus, JobProgress } from '@/components/assistant/JobRequestStatus';
import {
  FINDING_EXPLANATION_JOB,
  type FindingExplanation as Explanation,
} from '@/lib/assistant/findings/explanation';
import { FINDING_TYPE_LABELS, type FindingTypeCode } from '@/lib/assistant/findings/types';
import { useAssistantJobRequest } from '@/lib/assistant/use-job-request';
import { formatFindingTime } from './FindingTable';

const count = new Intl.NumberFormat('ko-KR');

/**
 * 탐지 종류 하나의 확인 필요 결과를 AI 설명으로 받는다(#224). 목록과 따로 움직인다 —
 * 요청이 실패하거나 기능이 꺼져 있어도 목록은 그대로고, 목록의 조건이 바뀌어도 만든 설명은 남는다.
 */
export function FindingExplanation({
  operatorId,
  types,
  listType,
  returnTo,
}: {
  operatorId: string;
  /** 지금 역할로 볼 수 있는 종류 */
  types: readonly FindingTypeCode[];
  /** 목록 조건의 종류. 직접 고르기 전까지 따라간다 */
  listType: FindingTypeCode | null;
  returnTo: string;
}) {
  const { state, accepted, poll, edit, send } = useAssistantJobRequest(
    FINDING_EXPLANATION_JOB,
    operatorId,
  );
  const [picked, setPicked] = useState<FindingTypeCode | '' | null>(null);
  const select = useRef<HTMLSelectElement>(null);
  const id = useId();
  // 접수 결과를 모르는 요청이 있으면 목록 조건이 바뀌어도 그 요청의 종류를 보인다.
  const held = 'body' in state ? state.body?.type : undefined;
  const type = held ?? picked ?? (listType !== null && types.includes(listType) ? listType : '');
  const inputError = state.kind === 'editable' && state.input ? state.message : undefined;

  useEffect(() => {
    if (inputError) select.current?.focus();
  }, [state, inputError]);

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void send(() => (type === '' ? '설명할 종류를 골라 주세요.' : { type }));
  }

  return (
    <section
      aria-labelledby={`${id}-title`}
      className="flex flex-col gap-3 rounded-md border border-border p-4 text-sm"
    >
      <h2 id={`${id}-title`} className="text-base font-semibold">
        AI 설명
      </h2>
      <p className="text-muted-fg">
        고른 종류에서 ‘확인 필요’ 상태인 결과를 짧은 문장으로 설명합니다. 해소되거나 만료된 결과는
        설명하지 않습니다.
      </p>
      {state.kind === 'locked' ? (
        <div className="flex flex-col items-start gap-1">
          <IntakeStatus state={state} sending="" returnTo={returnTo} />
        </div>
      ) : (
        <form onSubmit={submit} aria-label="AI 설명 요청" className="flex flex-col gap-3">
          <div className="flex min-w-0 flex-col gap-1 sm:w-60">
            <label htmlFor={`${id}-type`} className="font-medium">
              설명할 종류
            </label>
            <select
              ref={select}
              id={`${id}-type`}
              value={type}
              aria-disabled={state.kind === 'sending' || undefined}
              aria-invalid={inputError ? true : undefined}
              aria-describedby={inputError ? `${id}-error` : undefined}
              onChange={(event) => {
                const next = event.currentTarget.value;
                if (edit()) setPicked(types.find((item) => item === next) ?? '');
              }}
              className="h-10 min-w-0 rounded-md border border-border bg-bg px-3 aria-disabled:opacity-50"
            >
              <option value="">종류 선택</option>
              {types.map((value) => (
                <option key={value} value={value}>
                  {FINDING_TYPE_LABELS[value]}
                </option>
              ))}
            </select>
            {inputError && (
              <p id={`${id}-error`} role="alert" className="text-danger">
                {inputError}
              </p>
            )}
          </div>
          <IntakeStatus
            state={state}
            sending={FINDING_EXPLANATION_JOB.copy.sending}
            returnTo={returnTo}
          />
          <IntakeButton state={state} poll={poll} label="설명 요청" describedBy={`${id}-note`} />
        </form>
      )}
      {accepted && (
        <div className="flex flex-col gap-3 border-t border-border pt-3">
          {/* 위의 선택 칸은 그 사이 바뀔 수 있어, 어느 종류의 진행 · 실패인지 따로 적는다. */}
          {accepted.body && !poll.view?.result && (
            <p className="font-medium">요청한 종류: {FINDING_TYPE_LABELS[accepted.body.type]}</p>
          )}
          <JobProgress poll={poll} copy={FINDING_EXPLANATION_JOB.copy} returnTo={returnTo} />
          {poll.view?.result && <ExplanationResult explanation={poll.view.result} />}
        </div>
      )}
    </section>
  );
}

function ExplanationResult({ explanation }: { explanation: Explanation }) {
  const { type, sentences, notices, severityCounts, scanState } = explanation;
  return (
    <div className="flex flex-col gap-3">
      <h3 className="font-medium">{type.name} 설명</h3>
      <ul className="space-y-1">
        {sentences.map((sentence, index) => (
          <li key={index} className="wrap-anywhere">
            {sentence.text}
          </li>
        ))}
      </ul>
      <ul className="list-disc space-y-1 pl-5 text-muted-fg">
        {notices.map((notice, index) => (
          <li key={index}>{notice}</li>
        ))}
      </ul>
      <dl className="space-y-2">
        {severityCounts.length > 0 && (
          <div>
            <dt className="text-muted-fg">심각도별 건수</dt>
            <dd>
              {severityCounts
                .map((item) => `${item.severity.name} ${count.format(item.count)}건`)
                .join(' · ')}
            </dd>
          </div>
        )}
        <div>
          <dt className="text-muted-fg">마지막 탐지</dt>
          <dd>{scanState.name}</dd>
        </div>
        <div>
          <dt className="text-muted-fg">마지막으로 끝까지 실행한 시각</dt>
          <dd>
            <ScanTime value={explanation.lastCompleteScanAt} />
          </dd>
        </div>
        <div>
          <dt className="text-muted-fg">건수를 읽은 시각</dt>
          <dd>
            <ScanTime value={explanation.countedAt} />
          </dd>
        </div>
      </dl>
    </div>
  );
}

function ScanTime({ value }: { value: string | null }) {
  return value === null ? '없음' : <time dateTime={value}>{formatFindingTime(value)}</time>;
}
