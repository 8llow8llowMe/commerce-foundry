import type { NavItem } from '@cf/ui';
import type { LanguageLink } from '@/components/i18n/LanguageLinks';
import { Link } from '@/components/i18n/Link';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import type { BrandImage } from '@/lib/store-brand-assets';
import { BrandWordmark } from './BrandWordmark';
import { AccountIcon, BagIcon, SearchIcon } from './HeaderIcons';
import { MenuPanel } from './MenuPanel';
import { NavAnchor } from './NavAnchor';

export type SiteHeaderProps = {
  brandName: string;
  /** 어드민이 게시한 헤더 로고(#601). 없으면(미게시 · 장애 · 비움) 텍스트 워드마크 `brandName` */
  logo?: BrandImage | null;
  navigation: NavItem[];
  labels: Dictionary['header'];
  /** 언어 전환 링크. 하나뿐이면 보이지 않는다 */
  languages: LanguageLink[];
  /** 인증 쿠키가 있는가 — 계정 진입점(로그인 ↔ 마이페이지)만 바꾼다 */
  signedIn: boolean;
};

const NAV_LINK = 'text-xs tracking-[0.2em] uppercase hover:text-primary';

/**
 * 스토어프론트 공통 헤더. 좌: 전체 메뉴 / 가운데: 워드마크(게시한 로고, 없으면 텍스트 — #601) / 우: 검색 · 계정 · 장바구니.
 * 전체 메뉴 패널 제목은 로고가 있어도 텍스트 `brandName` 이다(대화 상자 이름 — 이미지 로드와 무관하게 읽혀야 한다).
 * 계정 아이콘은 로그아웃 상태면 로그인, 로그인 상태면 마이페이지로 간다. 로그아웃 · 회원가입은 전체 메뉴에 있다.
 * 아래 줄은 PC 에서 1차 메뉴(primary), 모바일에서 바로가기(shortcut)다. 메뉴는 어드민이 게시한 메뉴(#602), 없으면 브랜드 설정(@cf/brand)이다.
 * 링크 없는 묶음 제목(href null)은 아래 줄에 두지 않는다 — 눌러도 갈 곳이 없다. 아래 줄은 넘치면 가로로 스크롤한다(높이를 바꾸지 않는다).
 */
export function SiteHeader({
  brandName,
  logo = null,
  navigation,
  labels,
  languages,
  signedIn,
}: SiteHeaderProps) {
  const primary = navigation.filter((item) => item.primary && item.href !== null);
  const shortcuts = navigation.filter((item) => item.shortcut && item.href !== null);

  return (
    <header className="sticky top-0 z-40 border-b border-border bg-bg">
      <div className="mx-auto max-w-screen-xl px-4 lg:px-8">
        {/* 좁은 화면에서도 아이콘 폭을 확보하고 가운데 칸만 줄인다.
            공간이 있으면 양옆이 같은 폭이라 로고는 정가운데다 */}
        <div className="grid h-14 grid-cols-[minmax(max-content,1fr)_minmax(0,auto)_minmax(max-content,1fr)] items-center lg:h-16">
          <div className="flex items-center">
            <MenuPanel
              brandName={brandName}
              items={navigation}
              labels={labels}
              languages={languages}
              signedIn={signedIn}
            />
          </div>

          <Link
            href="/"
            className="min-w-0 max-w-full justify-self-center truncate font-display text-xl tracking-[0.25em] uppercase sm:text-2xl lg:text-3xl [&>img]:max-w-[min(100%,45vw)] lg:[&>img]:max-w-[min(100%,20rem)]"
          >
            <BrandWordmark brandName={brandName} logo={logo} />
          </Link>

          <div className="-mr-2 flex items-center justify-end">
            <Link
              href="/search"
              aria-label={labels.search}
              className="inline-flex size-10 items-center justify-center"
            >
              <SearchIcon />
            </Link>
            <Link
              href={signedIn ? '/mypage' : '/login'}
              aria-label={signedIn ? labels.account : labels.login}
              className="inline-flex size-10 items-center justify-center"
            >
              <AccountIcon />
            </Link>
            <Link
              href="/cart"
              aria-label={labels.cart}
              className="inline-flex size-10 items-center justify-center"
            >
              <BagIcon />
            </Link>
          </div>
        </div>

        {primary.length > 0 && (
          <nav
            aria-label={labels.primaryNav}
            className="relative hidden h-10 items-center overflow-x-auto lg:flex"
          >
            <ul className="mx-auto flex w-max gap-12 whitespace-nowrap">
              {primary.map((item, index) => (
                <li key={`${index}-${item.href}`}>
                  <NavAnchor
                    href={item.href}
                    external={item.external}
                    newWindowLabel={labels.newWindow}
                    className={NAV_LINK}
                  >
                    {item.label}
                  </NavAnchor>
                </li>
              ))}
            </ul>
          </nav>
        )}

        {shortcuts.length > 0 && (
          <nav
            aria-label={labels.shortcuts}
            className="relative flex h-9 items-center overflow-x-auto lg:hidden"
          >
            <ul className="mx-auto flex w-max gap-8 whitespace-nowrap">
              {shortcuts.map((item, index) => (
                <li key={`${index}-${item.href}`}>
                  <NavAnchor
                    href={item.href}
                    external={item.external}
                    newWindowLabel={labels.newWindow}
                    className={NAV_LINK}
                  >
                    {item.label}
                  </NavAnchor>
                </li>
              ))}
            </ul>
          </nav>
        )}
      </div>
    </header>
  );
}
