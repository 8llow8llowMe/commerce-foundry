import { headers } from 'next/headers';
import { siteUrl } from '@/lib/env';
import { localeRouting } from './config';

/** 요청 호스트는 선택에만 쓰고, 크롤러에 내보낼 origin은 설정에서 가져온다. */
export async function crawlerOrigin(): Promise<string> {
  const dedicatedHosts = Object.values(localeRouting.hosts);
  if (dedicatedHosts.length > 0) {
    const request = await headers();
    const host = request.get('x-forwarded-host') ?? request.get('host');
    const dedicated = dedicatedHosts.find(
      (candidate) => candidate === host?.split(':')[0]?.toLowerCase(),
    );
    if (dedicated) return `https://${dedicated}`;
  }
  return new URL(siteUrl).origin;
}
