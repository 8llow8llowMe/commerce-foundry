import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import { CustomerCareHelp } from '@/components/support/CustomerCareHelp';
import { SupportEntry } from '@/components/support/SupportEntry';
import { loadCustomerCareShippingLines } from '@/lib/catalog/load-shipping-notice';
import { loadCustomerCareGuide } from '@/lib/customer-care-guide';
import { CUSTOMER_CARE_PATH, customerCareContact } from '@/lib/customer-care';
import { supportWidgetEnabled } from '@/lib/env';
import { getI18n, localeAlternates } from '@/lib/i18n/server';
import { loadStoreProfile } from '@/lib/store-profile';

export async function generateMetadata(): Promise<Metadata> {
  const [{ dict }, store] = await Promise.all([getI18n(), loadStoreProfile()]);
  const title = dict.customerCare.title;
  if (!customerCareContact(store)) return { title, robots: { index: false } };
  return { title, alternates: await localeAlternates(CUSTOMER_CARE_PATH) };
}

export default async function CustomerCarePage() {
  const [{ locale, dict }, store] = await Promise.all([getI18n(), loadStoreProfile()]);
  const contact = customerCareContact(store);
  if (!contact) notFound();
  const labels = dict.customerCare;
  const [shipping, guide] = await Promise.all([
    loadCustomerCareShippingLines(locale, dict),
    loadCustomerCareGuide(locale),
  ]);
  const contactId = 'customer-care-contact';
  const support = supportWidgetEnabled ? { returnPath: CUSTOMER_CARE_PATH, contactId } : undefined;

  return (
    <main className="mx-auto max-w-screen-md px-4 pt-12 pb-20 sm:px-6 lg:pt-20">
      <h1 className="font-display text-3xl sm:text-4xl">{labels.title}</h1>
      <dl
        id={contactId}
        tabIndex={-1}
        className="mt-8 scroll-mt-28 divide-y divide-border border-y border-border"
      >
        <div className="grid gap-2 py-5 sm:grid-cols-[9rem_minmax(0,1fr)]">
          <dt className="text-sm text-muted-fg">{labels.email}</dt>
          <dd className="min-w-0">
            <a href={contact.email.href} className="wrap-anywhere underline underline-offset-4">
              {contact.email.label}
            </a>
          </dd>
        </div>
        {contact.phone && (
          <div className="grid gap-2 py-5 sm:grid-cols-[9rem_minmax(0,1fr)]">
            <dt className="text-sm text-muted-fg">{labels.phone}</dt>
            <dd>
              <a href={contact.phone.href} className="underline underline-offset-4">
                {contact.phone.label}
              </a>
            </dd>
          </div>
        )}
      </dl>
      {shipping.length > 0 && (
        <section className="mt-10" aria-labelledby="customer-care-shipping">
          <h2 id="customer-care-shipping" className="font-display text-2xl">
            {labels.shippingHeading}
          </h2>
          <ul className="mt-4 space-y-2 text-sm leading-relaxed">
            {shipping.map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ul>
        </section>
      )}
      <CustomerCareHelp key={locale} guide={guide} labels={labels} support={support}>
        <a href={`#${contactId}`} className="underline underline-offset-4">
          {labels.viewContact}
        </a>
        {support && <SupportEntry {...support} />}
      </CustomerCareHelp>
    </main>
  );
}
