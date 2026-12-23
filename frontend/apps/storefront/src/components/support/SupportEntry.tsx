'use client';

import { useSupportMode } from '@/components/auth/SessionProvider';
import { Link } from '@/components/i18n/Link';
import { useDictionary } from '@/components/i18n/LocaleProvider';
import { fill } from '@/lib/i18n/format';

export const SUPPORT_OPEN_EVENT = 'storefront:support-open';

export function SupportEntry({
  returnPath,
  contactId,
  guide,
}: {
  returnPath: string;
  contactId: string;
  guide?: string;
}) {
  const mode = useSupportMode();
  const labels = useDictionary().customerCare;
  const className = 'inline-flex min-h-11 items-center px-2 underline underline-offset-4';

  if (mode === null) {
    return (
      <Link href={`/login?next=${encodeURIComponent(returnPath)}`} className={className}>
        {guide ? fill(labels.signInToAskAboutGuide, { guide }) : labels.signInForSupport}
      </Link>
    );
  }
  return (
    <button
      type="button"
      aria-haspopup="dialog"
      className={className}
      onClick={() => {
        if (window.dispatchEvent(new Event(SUPPORT_OPEN_EVENT, { cancelable: true }))) {
          document.getElementById(contactId)?.focus();
        }
      }}
    >
      {guide ? fill(labels.askAboutGuide, { guide }) : labels.openSupport}
    </button>
  );
}
