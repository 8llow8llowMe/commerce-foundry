import { readFileSync } from 'node:fs';

import { validateMappings } from './validate-mappings.ts';

const [file, ...extra] = process.argv.slice(2);
if (!file || extra.length > 0) {
  console.error('사용법: node validate.ts <합성 JSON 파일>');
  process.exit(1);
}

let input: unknown;
try {
  input = JSON.parse(readFileSync(file, 'utf8'));
} catch {
  console.error('합성 JSON 파일을 읽거나 해석할 수 없습니다.');
  process.exit(1);
}

const report = validateMappings(input);
console.log(JSON.stringify(report, null, 2));
if (report.issues.length > 0) process.exitCode = 1;
