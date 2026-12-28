/** 응답을 기다리는 한도를 둔 요청. 넘으면 `signal` 이 끊어 요청이 실패한다 — 서버가 처리했는지는 알 수 없다 */
export async function withTimeout<T>(
  ms: number,
  request: (signal: AbortSignal) => Promise<T>,
): Promise<T> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), ms);
  try {
    return await request(controller.signal);
  } finally {
    clearTimeout(timer);
  }
}
