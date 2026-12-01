import { siteUrl } from '@/lib/env';
import { localeRouting } from '@/lib/i18n/config';
import {
  normalizedCampaignValue,
  safeHost,
  type ApprovedCampaign,
  type AttributionCatalogue,
} from './attribution';

/** 서버 컴포넌트 전용. 허용 목록은 기본 비어 있으며 배포 설정과 별도로 검토한다. */
export function configuredAttribution(): AttributionCatalogue | undefined {
  const ownHosts = Object.values(localeRouting.hosts);
  try {
    ownHosts.push(new URL(siteUrl).hostname);
  } catch {
    // 기본 사이트 주소를 확인할 수 없으면 외부 유입을 분류하지 않는다.
    return;
  }
  return parseAttributionCatalogue(process.env.VISIT_ANALYTICS_ATTRIBUTION_ALLOWLIST, ownHosts);
}

const MAX_ENTRIES = 100;

export function parseAttributionCatalogue(
  input: string | undefined,
  ownHosts: readonly (string | undefined)[],
): AttributionCatalogue | undefined {
  if (!input || input.length > 24000) return;
  try {
    const json: unknown = JSON.parse(input);
    if (!record(json)) return;
    const internalHosts = ownHosts.flatMap((host) =>
      host ? [host.toLowerCase().replace(/\.$/, '')] : [],
    );
    const hosts = boundedArray(json.hosts).flatMap((value) =>
      typeof value === 'string' && safeHost(value) && !internalHosts.includes(value) ? [value] : [],
    );
    const campaigns = boundedArray(json.campaigns).flatMap(readCampaign);
    if (hosts.length === 0 && campaigns.length === 0) return;
    return { hosts: Array.from(new Set(hosts)), campaigns, internalHosts };
  } catch {
    return;
  }
}

const record = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

const boundedArray = (value: unknown): unknown[] =>
  Array.isArray(value) && value.length <= MAX_ENTRIES ? value : [];

function readCampaign(value: unknown): ApprovedCampaign[] {
  if (!record(value)) return [];
  const { utmSource, utmMedium, utmCampaign } = value;
  if (
    typeof utmSource !== 'string' ||
    typeof utmMedium !== 'string' ||
    typeof utmCampaign !== 'string' ||
    normalizedCampaignValue(utmSource) !== utmSource ||
    normalizedCampaignValue(utmMedium) !== utmMedium ||
    normalizedCampaignValue(utmCampaign) !== utmCampaign
  )
    return [];
  return [{ utmSource, utmMedium, utmCampaign }];
}
