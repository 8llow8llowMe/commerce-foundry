'use client';

import { Button } from '@cf/ui';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useId, useState, type FormEvent } from 'react';
import {
  DEFAULT_FINDING_QUERY,
  findingsHref,
  hasFindingFilter,
  type FindingQuery,
} from '@/lib/assistant/findings/query';
import {
  FINDING_STATUS_LABELS,
  FINDING_STATUSES,
  FINDING_TYPE_LABELS,
  FINDING_TYPES,
} from '@/lib/assistant/findings/types';

/**
 * 탐지 결과 조건 — 상태(기본 확인 필요) · 종류. 고친 조건은 "검색" 을 눌러야 주소로 간다(주소가 조건의 정본이다).
 * 부모가 `key` 로 지금 주소를 넘겨, 주소가 바뀌면 폼을 새로 시작한다.
 */
export function FindingFilters({ query }: { query: FindingQuery }) {
  const id = useId();
  const router = useRouter();
  const [status, setStatus] = useState<string>(query.status);
  const [type, setType] = useState<string>(query.type ?? '');

  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    router.push(
      findingsHref({
        status: FINDING_STATUSES.find((item) => item === status) ?? 'OPEN',
        type: FINDING_TYPES.find((item) => item === type) ?? null,
        page: 0,
      }),
    );
  };

  return (
    <form
      role="search"
      aria-label="탐지 결과 조건"
      noValidate
      onSubmit={submit}
      className="flex flex-col gap-4 rounded-md bg-muted/50 p-4 sm:flex-row sm:items-end"
    >
      <div className="flex min-w-0 flex-col gap-1 sm:w-36">
        <label htmlFor={`${id}-status`} className="text-sm font-medium">
          상태
        </label>
        <select
          id={`${id}-status`}
          value={status}
          onChange={(event) => setStatus(event.currentTarget.value)}
          className="h-10 min-w-0 rounded-md border border-border bg-bg px-3"
        >
          {FINDING_STATUSES.map((value) => (
            <option key={value} value={value}>
              {FINDING_STATUS_LABELS[value]}
            </option>
          ))}
        </select>
      </div>
      <div className="flex min-w-0 flex-col gap-1 sm:w-48">
        <label htmlFor={`${id}-type`} className="text-sm font-medium">
          종류
        </label>
        <select
          id={`${id}-type`}
          value={type}
          onChange={(event) => setType(event.currentTarget.value)}
          className="h-10 min-w-0 rounded-md border border-border bg-bg px-3"
        >
          <option value="">전체</option>
          {FINDING_TYPES.map((value) => (
            <option key={value} value={value}>
              {FINDING_TYPE_LABELS[value]}
            </option>
          ))}
        </select>
      </div>
      <div className="flex items-center gap-4">
        <Button type="submit">검색</Button>
        {hasFindingFilter(query) && (
          <Link
            href={findingsHref(DEFAULT_FINDING_QUERY)}
            className="text-sm underline-offset-4 hover:underline"
          >
            조건 초기화
          </Link>
        )}
      </div>
    </form>
  );
}
