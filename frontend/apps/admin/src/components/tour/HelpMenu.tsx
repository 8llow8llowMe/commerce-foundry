'use client';

import Link from 'next/link';
import { usePathname } from 'next/navigation';
import { useId, useRef, useState, useSyncExternalStore, type Ref } from 'react';
import { HeaderMenu } from '@/components/HeaderMenu';
import type { OperatorRole } from '@/lib/auth/permissions';
import {
  guideIndexOf,
  screenHelpFor,
  searchGuides,
  type GuideFeatures,
  type GuideMenuItem,
  type ScreenHelp,
} from '@/lib/tour/guide-index';
import { hasNewerGuide, isTourDone, serverTourState, tourProgress } from '@/lib/tour/progress';
import { ALL_TOURS, CONSOLE_TOUR } from '@/lib/tour/tours';

const TOUR_IDS = ALL_TOURS.map((tour) => tour.id);
const PRACTICE_GUIDE = {
  key: 'sample-order-practice',
  href: '/practice',
  label: '샘플 주문으로 연습하기',
  keywords: ['송장', '취소', '환불'],
};
const linkClass =
  'rounded-md px-2 py-1.5 text-left hover:bg-muted focus-visible:outline-2 focus-visible:outline-primary';

function focusOnMount(node: HTMLElement | null) {
  node?.focus();
}

type HelpMenuProps = {
  menu: readonly GuideMenuItem[];
  role: OperatorRole | null;
  features: GuideFeatures;
  quickReferenceHref: string | null;
};

export function HelpMenu(props: HelpMenuProps) {
  const pathname = usePathname();
  return <HelpMenuPanel key={pathname} pathname={pathname} {...props} />;
}

function HelpMenuPanel({
  pathname,
  menu,
  role,
  features,
  quickReferenceHref,
}: HelpMenuProps & { pathname: string }) {
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState(false);
  const [query, setQuery] = useState('');
  const searchId = useId();
  const helpIcon = useRef<SVGSVGElement>(null);
  const state = useSyncExternalStore(tourProgress.subscribe, tourProgress.get, serverTourState);
  const topic = screenHelpFor(pathname, menu, role);
  const screenTour = topic?.tour;

  const onOpenChange = (next: boolean) => {
    setOpen(next);
    setSearch(false);
    setQuery('');
  };
  const closeToTrigger = () => {
    helpIcon.current?.closest('button')?.focus();
    onOpenChange(false);
  };
  const replay = (tourId: string) => {
    closeToTrigger();
    tourProgress.request(tourId);
  };
  const guides = search ? guideIndexOf(menu, role, features) : [];
  if (
    search &&
    pathname !== PRACTICE_GUIDE.href &&
    query
      .normalize('NFC')
      .split(/\s+/)
      .some((word) => word === '연습' || word === '연습하기')
  ) {
    guides.push(PRACTICE_GUIDE);
  }
  const matches = search ? searchGuides(guides, query) : [];

  return (
    <div
      onBlur={(event) => {
        if (
          event.relatedTarget instanceof Node &&
          !event.currentTarget.contains(event.relatedTarget)
        ) {
          onOpenChange(false);
        }
      }}
    >
      <HeaderMenu
        title="도움말"
        buttonLabel="도움말"
        open={open}
        onOpenChange={onOpenChange}
        label={<HelpIcon iconRef={helpIcon} />}
      >
        {() =>
          open && (
            <div className="flex max-h-[min(70dvh,calc(100dvh-5rem))] flex-col gap-4 overflow-y-auto p-4 text-sm">
              {search ? (
                <div className="flex flex-col gap-3">
                  <MenuButton onClick={() => setSearch(false)}>
                    현재 화면 도움말로 돌아가기
                  </MenuButton>
                  <div>
                    <label htmlFor={searchId} className="font-semibold">
                      업무별 가이드 검색
                    </label>
                    <input
                      id={searchId}
                      ref={focusOnMount}
                      type="search"
                      maxLength={100}
                      value={query}
                      onChange={(event) => setQuery(event.target.value)}
                      className="mt-1 block w-full rounded-md border border-border bg-bg px-3 py-2 focus-visible:outline-2 focus-visible:outline-primary"
                    />
                  </div>
                  <p role="status" className="text-xs text-muted-fg">
                    {matches.length > 0 ? `${matches.length}개 가이드` : '찾은 가이드가 없습니다.'}
                  </p>
                  <ul className="flex flex-col gap-1">
                    {matches.map(({ key, href, label }) => (
                      <li key={key}>
                        <Link
                          href={href}
                          prefetch={false}
                          onNavigate={closeToTrigger}
                          className={`block ${linkClass}`}
                        >
                          {label}
                        </Link>
                      </li>
                    ))}
                  </ul>
                </div>
              ) : (
                <>
                  <div>
                    <h2 ref={focusOnMount} tabIndex={-1} className="font-semibold">
                      {topic?.title ?? '현재 화면 도움말'}
                    </h2>
                    {topic ? (
                      <CurrentScreenHelp topic={topic} />
                    ) : (
                      <p className="mt-1 text-muted-fg">이 화면에서 제공하는 도움말이 없습니다.</p>
                    )}
                  </div>
                  {screenTour && (
                    <MenuButton onClick={() => replay(screenTour.id)}>
                      {isTourDone(screenTour.id, state)
                        ? '이 화면 안내 다시 보기'
                        : '이 화면 안내 시작'}
                    </MenuButton>
                  )}
                  <MenuButton onClick={() => setSearch(true)}>업무별 가이드 찾기</MenuButton>
                  <div className="flex flex-col gap-1 border-t border-border pt-3">
                    <h3 className="font-semibold">첫 사용 안내</h3>
                    <Link
                      href="/#start-checklist"
                      onNavigate={closeToTrigger}
                      className={linkClass}
                    >
                      홈의 시작 체크리스트로 이동
                    </Link>
                    <MenuButton onClick={() => replay(CONSOLE_TOUR.id)}>
                      처음 안내 다시 보기
                    </MenuButton>
                    <MenuButton
                      onClick={() => {
                        closeToTrigger();
                        tourProgress.reset(TOUR_IDS);
                      }}
                    >
                      모든 화면 안내 다시 켜기
                    </MenuButton>
                    <PracticeEntry pathname={pathname} onNavigate={closeToTrigger} />
                    {quickReferenceHref && (
                      <>
                        <a
                          href={quickReferenceHref}
                          target="_blank"
                          rel="noopener noreferrer"
                          className={linkClass}
                        >
                          빠른 참조 PDF 열기 (새 탭)
                        </a>
                        <a href={quickReferenceHref} download className={linkClass}>
                          빠른 참조 PDF 다운로드
                        </a>
                      </>
                    )}
                    {hasNewerGuide(TOUR_IDS, state) && (
                      <p className="text-xs text-muted-fg">
                        안내가 새로 바뀌었습니다. 페이지를 새로 고치면 바뀐 안내를 볼 수 있습니다.
                      </p>
                    )}
                  </div>
                </>
              )}
            </div>
          )
        }
      </HeaderMenu>
    </div>
  );
}

function CurrentScreenHelp({ topic }: { topic: ScreenHelp }) {
  return (
    <div className="mt-2 flex flex-col gap-3">
      {topic.summary && (
        <div>
          <h3 className="font-medium">화면의 용도</h3>
          <p className="mt-1 text-muted-fg">{topic.summary}</p>
        </div>
      )}
      {topic.actions.length > 0 && (
        <div>
          <h3 className="font-medium">해야 할 일</h3>
          <ol className="mt-1 list-decimal ps-4 text-muted-fg">
            {topic.actions.map((action) => (
              <li key={action}>{action}</li>
            ))}
          </ol>
        </div>
      )}
      {topic.result && (
        <div>
          <h3 className="font-medium">결과 확인 위치</h3>
          <p className="mt-1 text-muted-fg">{topic.result}</p>
        </div>
      )}
      {topic.faq.length > 0 && (
        <div>
          <h3 className="font-medium">자주 막히는 상황</h3>
          <ul className="mt-1 flex flex-col">
            {topic.faq.map(({ question, answer }) => (
              <li key={question}>
                <details>
                  <summary className="cursor-pointer py-1.5 font-medium">{question}</summary>
                  <p className="pb-2 text-muted-fg">{answer}</p>
                </details>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}

/** 샘플 주문 업무 연습(#365) 입구. 연습 화면 안에서는 숨긴다. */
export function PracticeEntry({
  pathname,
  onNavigate,
}: {
  pathname: string;
  onNavigate: () => void;
}) {
  if (pathname === PRACTICE_GUIDE.href) return null;
  return (
    <Link href={PRACTICE_GUIDE.href} onNavigate={onNavigate} className={linkClass}>
      {PRACTICE_GUIDE.label}
    </Link>
  );
}

function MenuButton({ onClick, children }: { onClick: () => void; children: string }) {
  return (
    <button type="button" onClick={onClick} className={linkClass}>
      {children}
    </button>
  );
}

function HelpIcon({ iconRef }: { iconRef: Ref<SVGSVGElement> }) {
  return (
    <svg
      ref={iconRef}
      aria-hidden
      viewBox="0 0 24 24"
      className="size-5"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.8"
      strokeLinecap="round"
      strokeLinejoin="round"
    >
      <circle cx="12" cy="12" r="9" />
      <path d="M9.5 9.5a2.5 2.5 0 1 1 3.5 2.3c-.6.3-1 .9-1 1.6v.6" />
      <path d="M12 17h.01" />
    </svg>
  );
}
