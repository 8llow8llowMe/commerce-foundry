import type { FooterLink, HomeMediaSlot } from '@cf/ui';
import { cx, FooterChannelIcon } from '@cf/ui';
import { AnalyticsSettingsButton } from '@/components/analytics/AnalyticsSettingsButton';
import { Link } from '@/components/i18n/Link';
import { businessVerificationUrl, registrationLabel } from '@/lib/business-info';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import type { StoreFooterLink, StoreFooterState } from '@/lib/store-footer';
import type { StoreProfile, StoreProfileState } from '@/lib/store-profile';
import { FooterSurface } from './FooterSurface';
import { Wordmark } from './Wordmark';

export type SiteFooterProps = {
  /** 워드마크(브랜드 패키지 — 로고와 같은 층) */
  brandName: string;
  links: FooterLink[];
  /** 쇼핑몰 공개 정보(#566). 저작권 표시 이름은 등록된 쇼핑몰 이름, 없으면 brandName */
  store: StoreProfileState;
  /** 게시한 채널 · 링크 · 저작권 문구(#600). 게시본이 아니면(미등록 · 장애) 그 부분만 숨긴다 */
  channels?: StoreFooterState;
  labels: Dictionary['footer'];
  /** 메인에서만 까는 전폭 화보(브랜드 설정). null 이면 어디서나 muted 면 */
  backdrop?: HomeMediaSlot | null;
  /** 저작권 연도. 테스트에서 고정하려고 받는다 */
  year?: number;
  /** 방문 분석을 켰는가(서버 런타임 플래그, #227). 꺼져 있으면 "방문 분석 설정" 을 그리지 않는다. 기본 꺼짐 */
  analyticsEnabled?: boolean;
};

/**
 * 스토어프론트 공통 푸터(#59 푸터). 위 줄: 고객 안내 링크(브랜드 설정) · 고객센터 연락처,
 * 가운데: 화면 폭 가득 워드마크, 아래: 법정 표시 정보(쇼핑몰 공개 정보 API, #568) 13px. 모바일은 링크 1열 → 워드마크 → 법정 정보.
 * 미등록이면 사업자 · 고객센터 블록을 그리지 않고, 장애면 지난 값 대신 안내 한 줄만 둔다 — 어느 쪽도 푸터가 깨지지 않는다.
 * 등록번호 이름 · 확인 링크는 국가 코드로 고른다(`lib/business-info.ts`).
 * 채널 · 링크와 저작권 문구는 어드민이 게시한 푸터(#600)다. 미게시 · 장애면 채널 줄을 숨기고 기본 저작권 표기(© 연도 이름)를 둔다.
 * 보조 글자는 바탕을 따라 바뀐다 — muted 면에선 muted-fg, 화보 위에선 Porcelain 을 조금 낮춘 불투명도.
 */
export function SiteFooter({
  brandName,
  links,
  store,
  channels = { kind: 'unpublished' },
  labels,
  backdrop = null,
  year = new Date().getFullYear(),
  analyticsEnabled = false,
}: SiteFooterProps) {
  const profile = store.kind === 'registered' ? store.profile : null;
  const rows: { label: string; value: string | null }[] = profile
    ? [
        { label: labels.businessName, value: profile.companyName },
        { label: labels.representative, value: profile.representativeName },
        {
          label: registrationLabel(labels, profile.countryCode),
          value: profile.businessRegistrationNumber,
        },
        { label: labels.mailOrderNumber, value: profile.mailOrderRegistrationNumber },
        { label: labels.address, value: profile.address },
      ]
    : [];
  const shown = rows.filter((row): row is { label: string; value: string } => row.value !== null);
  const verifyUrl =
    profile && businessVerificationUrl(profile.countryCode, profile.businessRegistrationNumber);
  const displayName = profile?.storeName ?? brandName;
  const subtle = 'text-muted-fg group-data-backdrop/footer:text-bg/85';
  const published = channels.kind === 'published' ? channels.footer : null;
  const channelLinks = published?.links ?? [];
  const copyright = published?.copyrightText ?? `© ${year} ${displayName}`;

  return (
    <FooterSurface backdrop={backdrop}>
      <div className="mx-auto flex max-w-screen-2xl flex-col gap-12 px-4 pt-14 pb-8 lg:gap-20 lg:px-8 lg:pt-24">
        {(links.length > 0 || analyticsEnabled || profile || channelLinks.length > 0) && (
          <div className="flex flex-col gap-8 lg:flex-row lg:items-start lg:justify-between">
            {/* 고객 안내 링크 끝에 "방문 분석 설정"(#227)을 둔다 — 푸터 맨 아래가 아니라 위쪽이라 모바일 하단 고정 바(구매 · 필터)에 가리지 않는다 */}
            {(links.length > 0 || analyticsEnabled) && (
              <nav aria-label={labels.customerLinks}>
                <ul className="flex flex-col gap-3 text-sm lg:flex-row lg:gap-x-8">
                  {links.map((link) => (
                    <li key={`${link.href}-${link.label}`}>
                      <Link
                        href={link.href}
                        className={cx('hover:underline', link.emphasis ? 'font-semibold' : subtle)}
                      >
                        {link.label}
                      </Link>
                    </li>
                  ))}
                  {analyticsEnabled && (
                    <AnalyticsSettingsButton
                      label={labels.analyticsSettings}
                      className={cx(
                        'text-left hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-current',
                        subtle,
                      )}
                    />
                  )}
                </ul>
              </nav>
            )}
            {(profile || channelLinks.length > 0) && (
              <div className="flex flex-col gap-6 lg:items-end">
                {profile && <CustomerService profile={profile} labels={labels} subtle={subtle} />}
                {channelLinks.length > 0 && <Channels links={channelLinks} labels={labels} />}
              </div>
            )}
          </div>
        )}

        <Link href="/" aria-label={brandName} className="block">
          <Wordmark text={brandName} />
        </Link>

        <div className={cx('flex flex-col gap-3 text-xs leading-6', subtle)}>
          {store.kind === 'unavailable' && <p role="status">{labels.businessUnavailable}</p>}
          {shown.length > 0 && (
            <section aria-label={labels.business}>
              <dl className="flex flex-wrap gap-x-4">
                {shown.map((row) => (
                  <div key={row.label} className="flex gap-1">
                    <dt>{row.label}</dt>
                    <dd>{row.value}</dd>
                  </div>
                ))}
              </dl>
              {verifyUrl && (
                <a
                  href={verifyUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="underline underline-offset-4 hover:opacity-80"
                >
                  {labels.verify}
                </a>
              )}
            </section>
          )}
          <p className="tracking-[0.15em] break-words">{copyright}</p>
        </div>
      </div>
    </FooterSurface>
  );
}

/**
 * 채널 · 외부 링크(#600). Instagram · 카카오톡 채널은 아이콘만 보이고 로케일 표시명이 접근 가능한 이름이다.
 * 기타 링크는 아이콘 + 표시명. 모두 새 창(`noopener noreferrer`)이며 스크린리더에 새 창 안내를 붙인다.
 * 모바일은 여러 줄로 감긴다.
 */
function Channels({ links, labels }: { links: StoreFooterLink[]; labels: Dictionary['footer'] }) {
  return (
    <nav aria-label={labels.channels}>
      <ul className="flex flex-wrap items-center gap-x-5 gap-y-3 text-sm">
        {links.map((link) => {
          const iconOnly = link.type !== 'CUSTOM';
          return (
            <li key={`${link.type}-${link.url}-${link.label}`}>
              {/* 스토어 밖 주소라 언어 접두어를 붙이는 i18n Link 가 아니라 <a> 다 */}
              <a
                href={link.url}
                target="_blank"
                rel="noopener noreferrer"
                title={iconOnly ? link.label : undefined}
                className={cx(
                  'flex min-h-6 items-center gap-1.5 break-all hover:opacity-70',
                  iconOnly && 'min-w-6 justify-center',
                )}
              >
                <FooterChannelIcon type={link.type} />
                <span className={cx(iconOnly && 'sr-only')}>{link.label}</span>
                <span className="sr-only"> ({labels.newWindow})</span>
              </a>
            </li>
          );
        })}
      </ul>
    </nav>
  );
}

/** 고객센터 — 전화(선택) · 이메일(필수) · 운영 시간(선택). 전화는 숫자와 + 만 남겨 tel 링크로 */
function CustomerService({
  profile,
  labels,
  subtle,
}: {
  profile: StoreProfile;
  labels: Dictionary['footer'];
  subtle: string;
}) {
  const phone = profile.customerServicePhone;
  const dial = phone?.replace(/[^\d+]/g, '');

  return (
    <section aria-label={labels.contact} className="flex flex-col gap-1 text-sm lg:items-end">
      <span className={subtle}>{labels.contact}</span>
      {phone &&
        (dial ? (
          <a href={`tel:${dial}`} className="text-lg">
            {phone}
          </a>
        ) : (
          <span className="text-lg">{phone}</span>
        ))}
      <a href={`mailto:${profile.customerServiceEmail}`} className="hover:underline">
        <span className="sr-only">{labels.email} </span>
        {profile.customerServiceEmail}
      </a>
      {profile.customerServiceHours && (
        <p className={subtle}>
          <span className="sr-only">{labels.hours} </span>
          {profile.customerServiceHours}
        </p>
      )}
    </section>
  );
}
