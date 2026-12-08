import { useId } from 'react';
import type { CountryBreakdown } from '@/lib/analytics/breakdowns';
import boundaries from '@/lib/analytics/data/natural-earth-country-paths.json';
import { formatCount } from '@/lib/analytics/series';

const countryPaths = Object.entries(boundaries.countries);
const unassignedPaths = Object.entries(boundaries.unassigned);
const mappedCodes = new Set(countryPaths.map(([code]) => code));
const bands = {
  none: { label: '집계 행 없음', fill: 'fill-muted', swatch: 'bg-muted' },
  low: { label: '10% 미만', fill: 'fill-primary/30', swatch: 'bg-primary/30' },
  middle: { label: '10% 이상 25% 미만', fill: 'fill-primary/60', swatch: 'bg-primary/60' },
  high: { label: '25% 이상', fill: 'fill-primary', swatch: 'bg-primary' },
};

function bandOf(share: number): keyof typeof bands {
  if (share === 0) return 'none';
  if (share < 0.1) return 'low';
  return share < 0.25 ? 'middle' : 'high';
}

export function CountryVisitMap({ data }: { data: CountryBreakdown }) {
  const heading = useId();
  if (data.rows.length === 0) return null;

  const visitsByCountry = new Map<string, number>();
  const unmatchedCodes: string[] = [];
  let unmatchedVisits = 0;
  let unclassifiedVisits = 0;
  for (const { countryCode, visits } of data.rows) {
    if (countryCode === null) {
      unclassifiedVisits = visits;
    } else if (mappedCodes.has(countryCode)) {
      visitsByCountry.set(countryCode, visits);
    } else {
      unmatchedCodes.push(countryCode);
      unmatchedVisits += visits;
    }
  }

  return (
    <figure aria-labelledby={heading} className="mb-4 min-w-0 rounded-md border border-border p-3">
      <figcaption>
        <h3 id={heading} className="text-sm font-semibold">
          국가별 유입 지도
        </h3>
      </figcaption>
      {visitsByCountry.size > 0 ? (
        <>
          <svg
            viewBox="0 0 7200 3600"
            aria-hidden="true"
            className="mt-2 h-auto w-full stroke-muted-fg/60"
            fillRule="evenodd"
            strokeWidth="0.5"
          >
            {unassignedPaths.map(([id, path]) => (
              <path
                key={id}
                d={path}
                className={bands.none.fill}
                vectorEffect="non-scaling-stroke"
              />
            ))}
            {countryPaths.map(([code, path]) => {
              const band = bandOf((visitsByCountry.get(code) ?? 0) / data.totalVisits);
              return (
                <path
                  key={code}
                  d={path}
                  data-country-code={code}
                  data-band={band}
                  className={bands[band].fill}
                  vectorEffect="non-scaling-stroke"
                />
              );
            })}
          </svg>
          <p className="mt-2 text-sm text-muted-fg">
            색은 미분류를 포함한 국가별 유입 합계 대비 비중입니다. 정확한 건수는 아래 표에서 확인할
            수 있습니다.
          </p>
          <ul aria-label="지도 범례" className="mt-2 flex flex-wrap gap-x-4 gap-y-1 text-sm">
            {Object.values(bands).map(({ label, swatch }) => (
              <li key={label} className="flex items-center gap-1.5">
                <span
                  aria-hidden="true"
                  className={'size-3 rounded-sm border border-border ' + swatch}
                />
                {label}
              </li>
            ))}
          </ul>
          <p className="mt-2 text-xs text-muted-fg">경계 출처 Natural Earth · 1:110m</p>
        </>
      ) : (
        <p className="mt-2 text-sm text-muted-fg">
          이 기간에 지도에 표시할 수 있는 국가 경계가 없습니다.
        </p>
      )}
      {unclassifiedVisits > 0 && (
        <p className="mt-2 text-sm text-muted-fg">
          미분류 {formatCount(unclassifiedVisits)}건은 국가 경계에 표시할 수 없습니다.
        </p>
      )}
      {unmatchedCodes.length > 0 && (
        <p className="mt-2 text-sm text-muted-fg">
          지도에 경계가 없는 국가 코드 {unmatchedCodes.join(', ')} · {formatCount(unmatchedVisits)}
          건
        </p>
      )}
    </figure>
  );
}
