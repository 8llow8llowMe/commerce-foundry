import type { Metadata } from 'next';
import { AssistantQuestionResult } from '@/components/assistant/AssistantQuestionResult';
import { isReportId as isQuestionId } from '@/lib/sales-report/query';

export const metadata: Metadata = { title: '운영 비서 질문 결과' };

export default async function AssistantQuestionPage({
  params,
}: PageProps<'/assistant/questions/[questionId]'>) {
  const { questionId } = await params;
  return (
    <div className="flex max-w-3xl flex-col gap-4">
      <h1 className="text-xl font-semibold">운영 비서 질문 결과</h1>
      {isQuestionId(questionId) ? (
        <AssistantQuestionResult key={questionId} questionId={questionId} />
      ) : (
        <p role="status" className="text-sm">
          질문 결과를 찾을 수 없습니다.
        </p>
      )}
    </div>
  );
}
