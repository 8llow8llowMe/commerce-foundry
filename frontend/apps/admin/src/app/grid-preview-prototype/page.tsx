import { notFound } from 'next/navigation';
import { GridPreviewPrototype } from '@/app/grid-preview-prototype/GridPreviewPrototype';

export default function GridPreviewPrototypePage() {
  // Next의 기본 실행 모드로 독립 개발 경로의 접근 조건을 정한다.
  if (process.env.NODE_ENV !== 'development') notFound();

  return <GridPreviewPrototype />;
}
