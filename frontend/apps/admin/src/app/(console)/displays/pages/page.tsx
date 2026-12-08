import type { Metadata } from 'next';
import { PageDraftEntry } from './PageDraftEntry';

export const metadata: Metadata = { title: '페이지 초안' };

export default function AdminPageDraftEntry() {
  return <PageDraftEntry />;
}
