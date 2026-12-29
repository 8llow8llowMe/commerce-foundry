import { createSignUpEmailVerificationHandler } from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';
import { signUpEmailVerificationEnabled } from '@/lib/env';

const options = { ...bffOptions, signUpEmailVerificationEnabled };

export const POST = createSignUpEmailVerificationHandler(options, 'request');
export const dynamic = 'force-dynamic';
