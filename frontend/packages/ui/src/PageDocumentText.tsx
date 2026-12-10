import { Fragment } from 'react';

type TextRuns = readonly { text: string; marks: readonly ('bold' | 'italic')[] }[];

/** 편집 미리보기와 공개 문서가 같은 본문과 강조 규칙을 사용한다. */
export function PageDocumentText({ runs }: { runs: TextRuns }) {
  return <p className="text-base leading-normal">{renderTextRuns(runs)}</p>;
}

function renderTextRuns(runs: TextRuns) {
  // 굵기가 바뀌어도 연속된 기울임꼴 구간을 한 구절로 판단한다(#57).
  const segments: { italic: boolean; runs: TextRuns[number][] }[] = [];
  for (const run of runs) {
    const italic = run.marks.includes('italic');
    const previous = segments.at(-1);
    if (previous?.italic === italic) {
      previous.runs.push(run);
    } else {
      segments.push({ italic, runs: [run] });
    }
  }

  return segments.map(({ italic, runs }, index) => {
    const emphasize =
      italic &&
      runs
        .map(({ text }) => text)
        .join('')
        .split(/\s+/)
        .filter((word) => /[\p{L}\p{N}]/u.test(word)).length >= 2;
    const content = runs.map(({ text, marks }, runIndex) =>
      marks.includes('bold') ? <strong key={runIndex}>{text}</strong> : text,
    );
    return <Fragment key={index}>{emphasize ? <em>{content}</em> : content}</Fragment>;
  });
}
