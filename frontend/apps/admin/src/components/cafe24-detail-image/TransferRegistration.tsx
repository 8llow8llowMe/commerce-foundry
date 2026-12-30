'use client';

import { Button, TextField } from '@cf/ui';
import { useRef, useState, type FormEvent } from 'react';
import { flushSync } from 'react-dom';
import { TRANSFER_JOBS_HREF } from '@/lib/cafe24-detail-image/contract';
import { registerTransfer } from '@/lib/cafe24-detail-image/request';
import { useJobRequest } from '@/lib/cafe24-detail-image/use-job-request';
import { isJobId } from '@/lib/job/detail';
import { IssueMessage, RequestStatus, UnknownOutcome } from './RequestNotice';

/** 상품 본문의 외부 이미지를 비공개로 가져오는 작업을 요청한다(#678). 상품은 바뀌지 않는다 */
export function TransferRegistration({ operatorId }: { operatorId: string }) {
  const [productId, setProductId] = useState('');
  const [invalid, setInvalid] = useState(false);
  const request = useJobRequest({
    storageKey: `cf.admin.cafe24-detail-image-transfer.unresolved.${operatorId}`,
    send: (attempt) => registerTransfer(attempt, operatorId),
  });
  const { view } = request;
  const formRef = useRef<HTMLFormElement>(null);
  const limited = view?.kind === 'limited' ? view : null;
  const locked = view !== null && view.kind !== 'error';
  const editing = view?.kind !== 'accepted' && view?.kind !== 'unknown';

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (limited) return request.resend();
    const id = productId.trim();
    setInvalid(!isJobId(id));
    if (isJobId(id)) request.start(id);
  }

  return (
    <form ref={formRef} noValidate onSubmit={submit} className="flex flex-col items-start gap-4">
      {editing && (
        <>
          <p id="detail-image-help" className="text-sm text-muted-fg">
            상품 본문에 있는 카페24 이미지를 비공개로 가져옵니다. 이 단계에서는 상품이 바뀌지
            않습니다. 상품 목록에서 상품을 열면 주소 끝의 숫자가 상품 아이디입니다.
          </p>
          <TextField
            label="상품 아이디"
            required
            inputMode="numeric"
            autoComplete="off"
            maxLength={19}
            className="w-full"
            value={productId}
            disabled={locked}
            aria-describedby="detail-image-help"
            errors={invalid ? ['상품 아이디를 확인해 주세요. 숫자만 입력할 수 있습니다.'] : []}
            onChange={(event) => setProductId(event.currentTarget.value)}
          />
        </>
      )}
      <RequestStatus
        view={view}
        acceptedText="이미지 가져오기를 요청했습니다. 끝나면 작업 상세에서 이미지를 확인해 주세요."
      />
      {view?.kind === 'unknown' && (
        <UnknownOutcome
          view={view}
          jobs={{ href: TRANSFER_JOBS_HREF, label: '상세 이미지 가져오기 작업 확인' }}
          closed={view.refused !== undefined && view.refused.kind !== 'error'}
          onResend={request.resend}
          onDismiss={() => {
            flushSync(request.dismiss);
            formRef.current?.querySelector('input')?.focus();
          }}
        />
      )}
      {view && 'message' in view && <IssueMessage issue={view} />}
      {editing && (
        <Button type="submit" disabled={limited ? limited.waiting : locked}>
          {view?.kind === 'submitting'
            ? '요청하는 중…'
            : limited
              ? '같은 요청 다시 보내기'
              : '이미지 가져오기'}
        </Button>
      )}
    </form>
  );
}
