import { Button, Checkbox } from '@cf/ui';
import { useState } from 'react';
import type { LegalForm } from '@/lib/legal/form';
import type { ComparisonBase, DraftCandidate } from '@/lib/legal/generation';

export function LegalDraftComparison({
  candidate,
  base,
  fieldLabels,
  busy,
  onApprove,
}: {
  candidate: DraftCandidate;
  base: ComparisonBase;
  fieldLabels: Readonly<Record<string, string>>;
  busy: boolean;
  onApprove: (fields: Partial<LegalForm>) => void;
}) {
  const [title, setTitle] = useState(false);
  const [body, setBody] = useState(false);
  const [confirmed, setConfirmed] = useState(false);

  return (
    <div className="flex flex-col gap-4">
      <p className="text-sm text-muted-fg">
        현재 편집기의 미저장 내용도 비교에 포함됩니다.{' '}
        {base.version === null ? '첫 초안 편집' : '수동 문서 버전 ' + base.version}. 선택한 내용은
        편집기에 반영됩니다. 초안 저장과 게시는 편집기에서 별도로 진행합니다.
      </p>
      <div className="grid gap-3 md:grid-cols-2">
        <DraftText label="현재 편집 내용" form={base.form} />
        <DraftText label="AI 초안 후보" form={candidate} />
      </div>
      <section aria-label="미확정 항목" className="flex flex-col gap-1 text-sm">
        <h3 className="font-medium">미확정 항목</h3>
        {candidate.unresolvedItems.length ? (
          <ul className="list-disc pl-5">
            {candidate.unresolvedItems.map((item, index) => (
              <li key={index}>{fieldLabels[item] ?? item}</li>
            ))}
          </ul>
        ) : (
          <p>서버가 표시한 미확정 항목이 없습니다.</p>
        )}
      </section>
      {candidate.reviewChecklist.length > 0 && (
        <section aria-label="검토 체크리스트" className="flex flex-col gap-1 text-sm">
          <h3 className="font-medium">검토 체크리스트</h3>
          <ul className="list-disc pl-5">
            {candidate.reviewChecklist.map((item, index) => (
              <li key={index}>{item}</li>
            ))}
          </ul>
        </section>
      )}
      <fieldset disabled={busy} className="flex flex-col gap-2">
        <legend className="mb-2 text-sm font-medium">편집기에 반영할 내용</legend>
        <Checkbox
          label="후보 제목"
          checked={title}
          onChange={(event) => setTitle(event.currentTarget.checked)}
        />
        <Checkbox
          label="후보 본문"
          checked={body}
          onChange={(event) => setBody(event.currentTarget.checked)}
        />
        <Checkbox
          label="후보와 현재 편집 내용, 미확정 사항을 검토했습니다."
          checked={confirmed}
          onChange={(event) => setConfirmed(event.currentTarget.checked)}
        />
        <Button
          disabled={(!title && !body) || !confirmed}
          onClick={() =>
            onApprove({
              ...(title && { title: candidate.title }),
              ...(body && { body: candidate.body }),
            })
          }
        >
          검토 확인 후 편집기에 반영
        </Button>
      </fieldset>
    </div>
  );
}

function DraftText({ label, form }: { label: string; form: LegalForm }) {
  return (
    <section aria-label={label} className="min-w-0 rounded-md border border-border p-3">
      <h3 className="mb-2 font-medium">{label}</h3>
      <p className="mb-2 text-sm font-medium whitespace-pre-wrap wrap-anywhere">{form.title}</p>
      <p className="text-sm whitespace-pre-wrap wrap-anywhere">{form.body}</p>
    </section>
  );
}
