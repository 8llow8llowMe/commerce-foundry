import type { MetadataRoute } from 'next';
import { siteUrl } from '@/lib/env';
import { localeRouting } from '@/lib/i18n/config';
import { crawlerOrigin } from '@/lib/i18n/crawler';
import { localeLanguageUrls, localeUrl } from '@/lib/i18n/routing';

const PUBLIC_PATHS = ['/', '/shop'];

/** loc은 같은 호스트만, alternates는 전용 호스트가 있는 언어까지 포함한다. */
export default async function sitemap(): Promise<MetadataRoute.Sitemap> {
  const origin = await crawlerOrigin();
  return PUBLIC_PATHS.flatMap((path) => {
    const languages = localeLanguageUrls(localeRouting, path, siteUrl);
    return localeRouting.locales
      .map((locale) => localeUrl(localeRouting, locale, path, siteUrl))
      .filter((url) => new URL(url).origin === origin)
      .map((url) => ({ url, ...(languages && { alternates: { languages } }) }));
  });
}
