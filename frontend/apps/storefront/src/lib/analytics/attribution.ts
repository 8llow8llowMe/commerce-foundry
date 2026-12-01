/** 유입 집계에 사용하기로 승인된 공개 값만 브라우저에 전달한다. */
export type AttributionCatalogue = {
  hosts: readonly string[];
  campaigns: readonly ApprovedCampaign[];
  internalHosts: readonly string[];
};

export type ApprovedCampaign = {
  utmSource: string;
  utmMedium: string;
  utmCampaign: string;
};

type SourceFields = Partial<ApprovedCampaign> & { referrerHost?: string };

const LABEL = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
const PRIVATE_TLD = new Set([
  'localhost',
  'local',
  'internal',
  'lan',
  'home',
  'onion',
  'test',
  'invalid',
  'arpa',
  'corp',
]);
const UTM_KEYS = ['utm_source', 'utm_medium', 'utm_campaign'] as const;

const phoneLike = (value: string) => /[0-9]{9,}/.test(value.replace(/[-._]/g, ''));

export function safeHost(host: string): boolean {
  if (host.length > 253 || /[^a-z0-9.-]/.test(host) || phoneLike(host)) return false;
  const labels = host.split('.');
  const tld = labels.at(-1) ?? '';
  return (
    labels.length > 1 &&
    !PRIVATE_TLD.has(tld) &&
    !/^[0-9]+$/.test(tld) &&
    labels.every((label) => LABEL.test(label))
  );
}

export function normalizedCampaignValue(value: string): string | null {
  if (
    /[^a-zA-Z0-9._-]/.test(value) ||
    value.length === 0 ||
    value.length > 50 ||
    phoneLike(value)
  ) {
    return null;
  }
  return value.toLowerCase();
}

/** URL 파서가 숫자 IP·문자 인코딩 등을 다른 호스트로 바꾸는 경우도 거른다. */
function sourceHost(raw: string): string | null {
  if (raw.length > 2048 || /[\s\\]/u.test(raw)) return null;
  const host = /^https?:\/\/([a-z0-9.-]+)(?::[0-9]+)?(?:[/?#]|$)/i.exec(raw)?.[1]?.toLowerCase();
  if (!host || !safeHost(host)) return null;
  try {
    const url = new URL(raw);
    return url.hostname === host ? host : null;
  } catch {
    return null;
  }
}

function approvedReferrer(
  catalogue: AttributionCatalogue,
  referrer: () => string,
  currentHost: string,
): string | null {
  if (catalogue.hosts.length === 0) return null;
  const host = sourceHost(referrer());
  if (
    !host ||
    host === currentHost.toLowerCase().replace(/\.$/, '') ||
    catalogue.internalHosts.includes(host) ||
    !catalogue.hosts.includes(host)
  )
    return null;
  return host;
}

function approvedCampaign(
  catalogue: AttributionCatalogue,
  search: () => string,
): ApprovedCampaign | undefined {
  if (catalogue.campaigns.length === 0) return;
  const query = search();
  if (query.length > 2048) return;
  const params = new URLSearchParams(query);
  const [source, medium, campaign] = UTM_KEYS.map((key) => {
    const values = params.getAll(key);
    return values.length === 1 ? normalizedCampaignValue(values[0]!) : null;
  });
  // 수집 input 값은 반환하지 않고 서버가 승인한 표준 조합만 선택한다.
  return catalogue.campaigns.find(
    (item) =>
      item.utmSource === source && item.utmMedium === medium && item.utmCampaign === campaign,
  );
}

export function landingSourceFields(
  catalogue: AttributionCatalogue,
  referrer: () => string,
  search: () => string,
  currentHost: string,
): SourceFields {
  let host: string | null = null;
  let campaign: ApprovedCampaign | undefined;
  try {
    host = approvedReferrer(catalogue, referrer, currentHost);
  } catch {
    // 브라우저가 값을 제공하지 않으면 해당 필드를 보낼 수 없다.
  }
  try {
    campaign = approvedCampaign(catalogue, search);
  } catch {
    // 유입 범위 실패는 페이지 조회 전송에 영향을 주지 않는다.
  }
  return { ...(host ? { referrerHost: host } : {}), ...campaign };
}
