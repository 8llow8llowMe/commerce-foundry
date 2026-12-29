'use client';

import { Link } from '@/components/i18n/Link';
import { useDictionary, useLocale } from '@/components/i18n/LocaleProvider';
import { viewInNewTab } from './signup-legal-links.messages';

export function SignupLegalLink({ document }: { document: 'terms' | 'privacy' }) {
  const label = viewInNewTab[useLocale()];
  const title = useDictionary().legal[document];

  return (
    <Link
      href={`/${document}`}
      target="_blank"
      rel="noopener noreferrer"
      prefetch={false}
      aria-label={`${label} · ${title}`}
      className="inline-flex min-h-6 min-w-6 items-center whitespace-nowrap text-sm text-fg underline underline-offset-4 hover:text-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primary"
    >
      {label}
    </Link>
  );
}
