const sessionEvent = 'cf-storefront-session';
type SessionChange = 'changing' | 'changed';

let currentChannel: BroadcastChannel | null = null;
let watchers = 0;

function openChannel() {
  try {
    return typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel(sessionEvent);
  } catch {
    // 채널을 열 수 없는 브라우저에서도 현재 탭의 세션 변경은 전달한다.
    return null;
  }
}

export function announceSessionChange(change: SessionChange = 'changed') {
  // 수신 중인 채널에서 발행해야 같은 탭은 아래 이벤트만 받는다.
  window.dispatchEvent(new CustomEvent(sessionEvent, { detail: change }));
  announceToOtherTabs(change);
}

/** 이 탭은 스스로 정리했고 다른 탭만 따라오면 될 때 쓴다 */
export function announceToOtherTabs(change: SessionChange = 'changed') {
  const channel = currentChannel ?? openChannel();
  try {
    channel?.postMessage(change);
  } catch {
    // 다른 탭으로의 전달 실패는 인증 요청의 결과를 바꾸지 않는다.
  } finally {
    if (channel !== currentChannel) channel?.close();
  }
}

export async function withSessionChange<T>(request: () => Promise<T>): Promise<T> {
  announceSessionChange('changing');
  try {
    return await request();
  } finally {
    announceSessionChange();
  }
}

export function watchSessionChanges(receive: (change: SessionChange) => void) {
  function notify(value: unknown) {
    if (value === 'changing' || value === 'changed') receive(value);
  }
  function local(event: Event) {
    notify((event as CustomEvent<unknown>).detail);
  }
  function remote(event: MessageEvent<unknown>) {
    notify(event.data);
  }

  window.addEventListener(sessionEvent, local);
  const channel = (currentChannel ??= openChannel());
  channel?.addEventListener('message', remote);
  watchers += 1;
  return () => {
    window.removeEventListener(sessionEvent, local);
    channel?.removeEventListener('message', remote);
    if (--watchers === 0) {
      currentChannel?.close();
      currentChannel = null;
    }
  };
}
