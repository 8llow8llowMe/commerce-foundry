import assert from 'node:assert/strict';
import { closeSync, openSync, readSync, readdirSync, realpathSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, isAbsolute, join, relative, sep } from 'node:path';
import { test } from 'node:test';

const TARGETS = new Map([
  ['linux/amd64', { cpu: 'x64', machine: 62 }],
  ['linux/arm64', { cpu: 'arm64', machine: 183 }],
]);

const [app, platform] = process.argv.slice(2);
assert.ok(app === 'storefront' || app === 'admin', '앱은 storefront 또는 admin이어야 합니다.');
const target = TARGETS.get(platform);
assert.ok(target, '대상은 linux/amd64 또는 linux/arm64이어야 합니다.');
assert.equal(process.platform, 'linux');
assert.equal(process.arch, target.cpu, `실행 CPU가 ${platform}과 일치해야 합니다.`);

const bundle = realpathSync(process.cwd());
const origin = 'http://127.0.0.1:3000';
const fixture = '/cf-standalone-sharp.png';

function bundledPath(path) {
  const file = realpathSync(path);
  const fromBundle = relative(bundle, file);
  assert.ok(
    fromBundle !== '..' && !fromBundle.startsWith(`..${sep}`) && !isAbsolute(fromBundle),
    `standalone 밖을 참조합니다: ${file}`,
  );
  return file;
}

function assertElf(path, machine) {
  const file = bundledPath(path);
  const header = Buffer.alloc(20);
  const fd = openSync(file, 'r');
  try {
    assert.equal(readSync(fd, header), header.length, file);
  } finally {
    closeSync(fd);
  }
  assert.deepEqual([...header.subarray(0, 6)], [0x7f, 0x45, 0x4c, 0x46, 2, 1], file);
  assert.equal(header.readUInt16LE(16), 3, `${file}: ELF shared object`);
  assert.equal(header.readUInt16LE(18), machine, `${file}: ELF e_machine`);
}

const server = createRequire(bundledPath(join(bundle, 'apps', app, 'server.js')));
const optimizer = createRequire(bundledPath(server.resolve('next/dist/server/image-optimizer')));
const sharpEntry = bundledPath(optimizer.resolve('sharp'));
const sharpDependencies = createRequire(sharpEntry);

function sharpLibraries(cpu) {
  const binding = bundledPath(sharpDependencies.resolve(`@img/sharp-linux-${cpu}/sharp.node`));
  const bindingRequire = createRequire(binding);
  const lib = binding.endsWith('.node') ? dirname(binding) : join(dirname(binding), 'lib');
  const native = binding.endsWith('.node')
    ? [binding]
    : readdirSync(lib)
        .filter((file) => file.endsWith('.node'))
        .map((file) => join(lib, file));
  assert.equal(native.length, 1, `${cpu} sharp 네이티브 파일`);
  return [
    bundledPath(native[0]),
    bundledPath(bindingRequire.resolve(`@img/sharp-libvips-linux-${cpu}/binary`)),
  ];
}

for (const [name, { cpu, machine }] of TARGETS) {
  test(`${app} standalone에 ${name} sharp와 libvips ELF가 포함된다`, () => {
    for (const file of sharpLibraries(cpu)) assertElf(file, machine);
  });
}

test(`${app} ${platform} /_next/image가 PNG를 64×48 WebP로 최적화한다`, async (t) => {
  const source = await fetch(new URL(fixture, origin), { signal: AbortSignal.timeout(15_000) });
  assert.equal(source.status, 200);
  assert.equal(source.headers.get('content-type'), 'image/png');

  const url = new URL('/_next/image', origin);
  url.search = new URLSearchParams({ url: fixture, w: '64', q: '75' });
  const response = await fetch(url, {
    headers: { Accept: 'image/webp' },
    signal: AbortSignal.timeout(15_000),
  });
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('content-type'), 'image/webp');
  const bytes = Buffer.from(await response.arrayBuffer());
  assert.equal(bytes.toString('ascii', 0, 4), 'RIFF');
  assert.equal(bytes.toString('ascii', 8, 12), 'WEBP');

  const sharp = optimizer(sharpEntry);
  const image = sharp(bytes);
  assert.equal((await image.metadata()).format, 'webp');
  const { data, info } = await image.raw().toBuffer({ resolveWithObject: true });
  assert.equal(info.width, 64);
  assert.equal(info.height, 48);
  assert.equal(data.length, info.width * info.height * info.channels);
  const loaded = process.report
    .getReport()
    .sharedObjects.filter((path) => path.endsWith('.node') || path.includes('/libvips-cpp.so'))
    .map((path) => realpathSync(path));
  for (const file of sharpLibraries(target.cpu)) {
    assert.ok(loaded.includes(file), `런타임에 로드되지 않은 파일: ${file}`);
  }
  t.diagnostic(`Node ${process.arch}, libvips ${sharp.versions.vips}, ${bytes.length} bytes`);
});
