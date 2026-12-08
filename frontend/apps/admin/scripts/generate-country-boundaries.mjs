import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';

const input = readFileSync(process.argv[2]);
assert.equal(
  createHash('sha256').update(input).digest('hex'),
  '6866c877d39cba9c357620878839b336d569f8c662d3cfab4cb1dbe2d39c977f',
  'Expected the pinned Natural Earth Admin 0 Countries GeoJSON',
);

const { features } = JSON.parse(input);
const countries = {};
const unassigned = {};

function ringPath(ring) {
  // Equirectangular projection, 20 SVG units per degree in a 7200×3600 viewBox.
  const points = ring.map(([longitude, latitude]) => [
    Math.round((longitude + 180) * 20),
    Math.round((90 - latitude) * 20),
  ]);
  const area = points.slice(1).reduce((sum, [x, y], index) => {
    const [previousX, previousY] = points[index];
    return sum + previousX * y - previousY * x;
  }, 0);
  if (area === 0) return '';

  const coordinates = points
    .slice(0, -1)
    .filter(
      ([x, y], index) => index === 0 || x !== points[index - 1][0] || y !== points[index - 1][1],
    )
    .map(([x, y]) => x + ' ' + y);
  return 'M' + coordinates.join(' ') + 'Z';
}

for (const { properties, geometry } of features) {
  assert.ok(geometry.type === 'Polygon' || geometry.type === 'MultiPolygon');
  const polygons = geometry.type === 'Polygon' ? [geometry.coordinates] : geometry.coordinates;
  const path = polygons.map((polygon) => polygon.map(ringPath).join('')).join('');
  assert.ok(path);
  const code = properties.ISO_A2_EH;
  // XK is a Natural Earth code and is outside the API's assigned ISO 3166-1 alpha-2 list.
  const matching = /^[A-Z]{2}$/.test(code) && code !== 'XK';
  const collection = matching ? countries : unassigned;
  const key = matching ? code : String(properties.NE_ID);
  assert.ok(!Object.hasOwn(collection, key), 'Duplicate boundary: ' + key);
  collection[key] = path;
}

const sorted = (collection) => Object.fromEntries(Object.entries(collection).sort());
const output = new URL(
  '../src/lib/analytics/data/natural-earth-country-paths.json',
  import.meta.url,
);
writeFileSync(
  output,
  JSON.stringify({ countries: sorted(countries), unassigned: sorted(unassigned) }, null, 2) + '\n',
);
