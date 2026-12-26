const test = require('node:test'), assert = require('node:assert/strict'), F = require('../src/fuel.js');
const now = Date.parse('2026-12-22T15:00Z'), D = 'Mon Dec 21 2026 11:50:24 GMT+0000 (Coordinated Universal Time)', OLD = D.replace('Dec 21', 'Oct 01');
const H = ['forecourt_update_timestamp', ...['trading_name', 'brand_name', 'temporary_closure', 'permanent_closure', 'location.postcode', 'location.latitude', 'location.longitude', 'fuel_price.E10', 'price_submission_timestamp.E10', 'fuel_price.B7S', 'price_submission_timestamp.B7S'].map(x => 'forecourts.' + x)].join(',');
const row = (n, lat, p, t = D, shut = 'false') => `x,"${n}",B,${shut},false,AB1 2CD,${lat},-1.5,${p},${t},179.9000,${D}`;
test('390 miles from a 50 litre tank is 35.5 mpg', () => { assert.equal(F.mpg(390, 50), 35.5); assert.equal(F.mpg(380, 50), 34.6); assert.equal(F.mpg(400, 50), 36.4); });
test('Reads station prices; drops closed stations, old and impossible prices', () => {
  const s = F.parse([H, row('SHELL, ""NORTH""', 53.8, '146.9000'), row('Shut', 53.8, '140', D, 'true'), row('Old', 53.8, '120', OLD), row('Typo', 53.8, '1.469')].join('\r\n'), now);
  assert.deepEqual(s.map(x => [x[4], x[2], x[3]]), [['Shell, "north"', 146.9, 179.9], ['Old', 0, 179.9], ['Typo', 0, 179.9]]);
});
test('Usual local price is the middle one; a wild low price is not called a bargain', () => {
  const s = [100, 142.9, 146.9, 147.9, 149.9, 159.9].map((p, i) => [53.8 + i / 1000, -1.5, p, 0, 'S' + i, 'P']);
  const n = F.near(s, [53.8, -1.5], 'petrol'); assert.equal(n.pence, 147.4); assert.equal(n.best.pence, 142.9);
  assert.equal(F.near([...s, [53.8, -1.5, 139.9, 0, 'Costco Wholesale Leeds', 'P']], [53.8, -1.5], 'petrol').best.pence, 142.9);
  assert.equal(F.near(s, [48.86, 2.35], 'petrol'), null);
});
test('Says so if the data layout changes', () => assert.throws(() => F.parse('a,b\n1,2'), /Fuel data changed/));
