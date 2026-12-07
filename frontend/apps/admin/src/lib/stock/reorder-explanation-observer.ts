import { isJobId } from '@/lib/job/detail';
import { createJobDetailController, documentVisibility } from '@/lib/job/detail-controller';

export type ExplanationOutcome = 'SUCCEEDED' | 'FAILED' | 'CANCELLED' | 'unavailable';
export type ExplanationReceipt = { jobId: string; outcome?: ExplanationOutcome };
export type ExplanationObservation = ExplanationOutcome | 'unauthorized';

/** 이 행의 영수증만 작업 상세에서 관찰한다. 저장된 설명은 추천 목록에서 읽는다. */
export function observeReorderExplanation(
  jobId: string,
  onSettled: (outcome: ExplanationObservation) => void,
) {
  if (!isJobId(jobId) || documentVisibility.hidden()) return;
  const controller = createJobDetailController(jobId);
  const stop = () => {
    unsubscribeVisibility();
    unsubscribe();
    controller.stop();
  };
  const settle = (outcome: ExplanationObservation) => {
    stop();
    if (!documentVisibility.hidden()) onSettled(outcome);
  };
  const unsubscribe = controller.subscribe(() => {
    const { view } = controller.getState();
    if (view.kind === 'loading') return;
    if (view.kind !== 'ready') {
      settle(
        view.kind === 'denied' && view.denied === 'unauthorized' ? 'unauthorized' : 'unavailable',
      );
      return;
    }
    const { job } = view;
    if (job?.jobId !== jobId || job.type !== 'REORDER_EXPLANATION') {
      settle('unavailable');
      return;
    }
    const code = job.status?.code;
    if (code === 'QUEUED' || code === 'RUNNING') return;
    settle(
      code === 'SUCCEEDED' || code === 'FAILED' || code === 'CANCELLED' ? code : 'unavailable',
    );
  });
  const unsubscribeVisibility = documentVisibility.subscribe(() => {
    if (documentVisibility.hidden()) stop();
  });
  controller.start();
  return stop;
}
