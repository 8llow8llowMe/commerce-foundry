import { flushSync } from 'react-dom';

export function isTabVisible() {
  return document.visibilityState === 'visible';
}

/**
 * 지금 화면이 결과를 보여도 되는 때를 알려 준다(`useSyncExternalStore` 용). 탭이 숨었거나 문서를 떠났으면 null,
 * 아니면 읽기 번호다. 숨었다 돌아오거나 BFCache 에서 복원되면 번호가 달라져 현재 세션으로 다시 읽게 한다.
 */
export function createPageReadStore() {
  let pageHidden = false;
  let readVersion = 0;
  return {
    getSnapshot: () => (pageHidden || !isTabVisible() ? null : readVersion),
    subscribe(onChange: () => void) {
      const changeVisibility = () => {
        if (!isTabVisible()) readVersion += 1;
        onChange();
      };
      const hidePage = () => {
        pageHidden = true;
        // Commit the removal before the browser can freeze the document in BFCache.
        flushSync(onChange);
      };
      const restorePage = (event: PageTransitionEvent) => {
        if (!event.persisted) return;
        pageHidden = false;
        readVersion += 1;
        onChange();
      };
      document.addEventListener('visibilitychange', changeVisibility);
      window.addEventListener('pagehide', hidePage);
      window.addEventListener('pageshow', restorePage);
      return () => {
        document.removeEventListener('visibilitychange', changeVisibility);
        window.removeEventListener('pagehide', hidePage);
        window.removeEventListener('pageshow', restorePage);
      };
    },
  };
}
