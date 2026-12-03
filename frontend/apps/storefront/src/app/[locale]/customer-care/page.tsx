import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import { loadCustomerCareShippingLines } from '@/lib/catalog/load-shipping-notice';
import { loadCustomerCareGuide } from '@/lib/customer-care-guide';
import { CUSTOMER_CARE_PATH, customerCareContact } from '@/lib/customer-care';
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
  const guideItems = [
    {
      id: 'delivery-period',
      heading: labels.deliveryPeriodHeading,
      text: guide?.deliveryPeriodText,
    },
    {
      id: 'exchange-return',
      heading: labels.exchangeReturnHeading,
      text: guide?.exchangeReturnText,
    },
  ].filter(({ text }) => text);

  return (
    <main className="mx-auto max-w-screen-md px-4 pt-12 pb-20 sm:px-6 lg:pt-20">
      <h1 className="font-display text-3xl sm:text-4xl">{labels.title}</h1>
      <dl className="mt-8 divide-y divide-border border-y border-border">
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
      {guideItems.length > 0 && (
        <ul className="mt-6 flex flex-wrap gap-x-6 gap-y-2 text-sm">
          {guideItems.map(({ id, heading }) => (
            <li key={id}>
              <a href={`#${id}`} className="underline underline-offset-4">
                {heading}
              </a>
            </li>
          ))}
        </ul>
      )}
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
      {guideItems.map(({ id, heading, text }) => (
        <section key={id} className="mt-10" aria-labelledby={id}>
          <h2 id={id} className="scroll-mt-24 font-display text-2xl">
            {heading}
          </h2>
          <p className="mt-4 text-sm leading-relaxed wrap-anywhere whitespace-pre-wrap">{text}</p>
        </section>
      ))}
    </main>
  );
}
