import { localeUrl, type LocaleRouting } from '../../apps/storefront/src/lib/i18n/routing.ts';
import { approvedPublicProducts, approvedSources, routing, siteOrigin } from './approvals.ts';

const fields = [
  'sourceSite',
  'legacyPath',
  'sourceSystem',
  'sourceKey',
  'locale',
  'target',
] as const;
type Mapping = Record<(typeof fields)[number], string>;
type SourceKey = Pick<Mapping, 'sourceSystem' | 'sourceKey'>;
type SourceAddress = Pick<Mapping, 'sourceSite' | 'legacyPath' | 'locale'>;
type Issue = {
  row: number;
  code:
    | 'INVALID_INPUT'
    | 'INVALID_ROW'
    | 'INVALID_LEGACY_PATH'
    | 'CONFLICTING_LEGACY_PATH'
    | 'CONFLICTING_SOURCE_KEY'
    | 'UNAPPROVED_SOURCE'
    | 'UNAPPROVED_TARGET'
    | 'INVALID_LOCALE_PATH';
};
type Definition = { mapping: Mapping; row: number; productId: string | undefined };
type Report = {
  accepted: number;
  duplicates: { row: number; firstRow: number }[];
  issues: Issue[];
};
type ManifestReport = Omit<Report, 'issues'> & {
  targetOrigin: string;
  coverage: { expected: number; missing: SourceAddress[] };
  issues: (Issue | { row: 0; code: 'MISSING_APPROVED_MAPPINGS' | 'TARGET_STORE_MISMATCH' })[];
};

function isMapping(input: unknown): input is Mapping {
  if (typeof input !== 'object' || input === null || Array.isArray(input)) return false;
  const row = input as Record<string, unknown>;
  return fields.every((field) => typeof row[field] === 'string' && row[field] !== '');
}

function isLegacyPath(pathname: string): boolean {
  return (
    pathname.startsWith('/') &&
    pathname
      .slice(1)
      .split('/')
      .every((segment) => /^[a-zA-Z0-9._~-]+$/.test(segment) && segment !== '.' && segment !== '..')
  );
}

export function validateMappings(input: unknown, localeRouting = routing): Report {
  return reviewMappings(input, localeRouting).report;
}

export function validateManifest(input: unknown, targetOrigin = siteOrigin): ManifestReport {
  const { report, acceptedAddresses } = reviewMappings(input, routing);
  const expected = new Map<string, SourceAddress>();
  for (const source of approvedSources) {
    if (approvedProductIds(source).size !== 1) continue;
    const { sourceSite, legacyPath, locale } = source;
    expected.set(sourceIdentityOf(source), { sourceSite, legacyPath, locale });
  }
  const missing = [...expected]
    .filter(([address]) => !acceptedAddresses.has(address))
    .map(([, source]) => source);

  const issues: ManifestReport['issues'] = [];
  if (targetOrigin !== siteOrigin) issues.push({ row: 0, code: 'TARGET_STORE_MISMATCH' });
  if (missing.length > 0 && report.issues[0]?.code !== 'INVALID_INPUT') {
    issues.push({ row: 0, code: 'MISSING_APPROVED_MAPPINGS' });
  }
  return {
    ...report,
    issues: [...issues, ...report.issues],
    targetOrigin: siteOrigin,
    coverage: { expected: expected.size, missing },
  };
}

function reviewMappings(input: unknown, localeRouting: LocaleRouting) {
  const report: Report = { accepted: 0, duplicates: [], issues: [] };
  const acceptedAddresses = new Set<string>();
  if (!Array.isArray(input) || input.length === 0) {
    report.issues.push({ row: 0, code: 'INVALID_INPUT' });
    return { report, acceptedAddresses };
  }

  const byLegacyAddress = new Map<string, Map<string, Definition>>();
  const targetsBySourceKey = new Map<string, Set<string>>();
  for (const [index, mapping] of input.entries()) {
    const row = index + 1;
    if (!isMapping(mapping)) {
      report.issues.push({ row, code: 'INVALID_ROW' });
      continue;
    }
    if (!isLegacyPath(mapping.legacyPath)) {
      report.issues.push({ row, code: 'INVALID_LEGACY_PATH' });
      continue;
    }
    const address = JSON.stringify([mapping.sourceSite, mapping.legacyPath]);
    const definitions = byLegacyAddress.get(address) ?? new Map<string, Definition>();
    byLegacyAddress.set(address, definitions);
    const definition = JSON.stringify(fields.map((field) => mapping[field]));
    const first = definitions.get(definition);
    if (first) {
      report.duplicates.push({ row, firstRow: first.row });
    } else {
      const productId = /\/products\/([0-9]{1,19})$/.exec(mapping.target)?.[1];
      definitions.set(definition, { mapping, row, productId });
      if (productId) {
        const key = sourceKeyOf(mapping);
        const targets = targetsBySourceKey.get(key) ?? new Set<string>();
        targets.add(productId);
        targetsBySourceKey.set(key, targets);
      }
    }
  }

  for (const definitions of byLegacyAddress.values()) {
    for (const definition of definitions.values()) {
      const { mapping, row } = definition;
      const issuesBefore = report.issues.length;
      if (definitions.size > 1) {
        report.issues.push({ row, code: 'CONFLICTING_LEGACY_PATH' });
      }
      const targets = targetsBySourceKey.get(sourceKeyOf(mapping));
      if (targets && targets.size > 1) {
        report.issues.push({ row, code: 'CONFLICTING_SOURCE_KEY' });
      }
      validateDefinition(definition, localeRouting, report.issues);
      if (report.issues.length === issuesBefore) {
        report.accepted += 1;
        acceptedAddresses.add(sourceIdentityOf(mapping));
      }
    }
  }
  report.issues.sort((left, right) => left.row - right.row);
  return { report, acceptedAddresses };
}

function sourceIdentityOf({
  sourceSite,
  legacyPath,
  sourceSystem,
  sourceKey,
  locale,
}: SourceAddress & SourceKey) {
  return JSON.stringify([sourceSite, legacyPath, sourceSystem, sourceKey, locale]);
}

function sourceKeyOf({ sourceSystem, sourceKey }: SourceKey) {
  return JSON.stringify([sourceSystem, sourceKey]);
}

function sameSourceKey(left: SourceKey, right: SourceKey) {
  return left.sourceSystem === right.sourceSystem && left.sourceKey === right.sourceKey;
}

function approvedProductIds(key: SourceKey) {
  return new Set(
    approvedPublicProducts
      .filter((product) => sameSourceKey(key, product))
      .map((product) => product.productId),
  );
}

function validateDefinition(
  { mapping, productId, row }: Definition,
  localeRouting: LocaleRouting,
  issues: Issue[],
) {
  const sources = approvedSources.filter(
    (source) =>
      source.sourceSite === mapping.sourceSite &&
      source.legacyPath === mapping.legacyPath &&
      sameSourceKey(source, mapping),
  );
  if (sources.length === 0) issues.push({ row, code: 'UNAPPROVED_SOURCE' });

  const approvedIds = approvedProductIds(mapping);
  if (productId && (approvedIds.size !== 1 || !approvedIds.has(productId))) {
    issues.push({ row, code: 'UNAPPROVED_TARGET' });
  }

  const locale = localeRouting.locales.find((candidate) => candidate === mapping.locale);
  if (
    !productId ||
    !locale ||
    (sources.length > 0 && !sources.some((source) => source.locale === locale))
  ) {
    issues.push({ row, code: 'INVALID_LOCALE_PATH' });
    return;
  }
  const canonical = new URL(localeUrl(localeRouting, locale, `/products/${productId}`, siteOrigin));
  const expectedTarget = canonical.origin === siteOrigin ? canonical.pathname : canonical.href;
  if (mapping.target !== expectedTarget) issues.push({ row, code: 'INVALID_LOCALE_PATH' });
}
