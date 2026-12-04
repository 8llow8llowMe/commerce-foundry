import type { MetadataRoute } from 'next';
import { crawlerOrigin } from '@/lib/i18n/crawler';

export default async function robots(): Promise<MetadataRoute.Robots> {
  return {
    rules: { userAgent: '*', allow: '/' },
    sitemap: `${await crawlerOrigin()}/sitemap.xml`,
  };
}
