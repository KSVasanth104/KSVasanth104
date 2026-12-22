// Drives the built page with canned service replies. Run: node build.mjs && node test/ui.mock.js [screenshot folder]
const { chromium } = require('playwright'), assert = require('node:assert/strict'), path = require('node:path');
const shots = process.argv[2];
const enc = pts => { let o = '', a = 0, b = 0; const e = v => { v = v < 0 ? ~(v << 1) : v << 1; while (v >= 32) { o += String.fromCharCode((32 | v & 31) + 63); v >>= 5; } o += String.fromCharCode(v + 63); }; for (const [x, y] of pts) { const p = Math.round(x * 1e6), q = Math.round(y * 1e6); e(p - a); e(q - b); a = p; b = q; } return o; };
const trip = (pts, km, sec, name) => ({ summary: { length: km, time: sec, has_ferry: false }, legs: [{ shape: enc(pts), maneuvers: [{ street_names: [name], length: km, begin_shape_index: 0 }] }] });
const PL = { bromley: ['Bromley', 51.406, .015, 'GB'], romford: ['Romford', 51.575, .18, 'GB'], chennai: ['Chennai', 13.08, 80.27, 'IN'] };
(async () => {
  const b = await chromium.launch(), p = await b.newPage({ viewport: { width: 390, height: 844 } }), errs = [], asked = [], tom = []; let tiles = 0;
  p.setDefaultTimeout(6000); p.on('pageerror', e => errs.push(e.message));
  await p.route(/^https:/, r => {
    const u = new URL(r.request().url()), json = x => r.fulfill({ json: x, headers: { 'access-control-allow-origin': '*' } });
    if (u.host.includes('tile.')) { tiles++; return r.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256"><rect width="255" height="255" fill="#dde6dd"/></svg>' }); }
    if (u.host.includes('photon')) { const h = PL[u.searchParams.get('q').toLowerCase()]; return json({ features: h ? [{ properties: { name: h[0], country: h[3], countrycode: h[3] }, geometry: { coordinates: [h[2], h[1]] } }] : [] }); }
    if (u.host.includes('valhalla')) { const q = JSON.parse(u.searchParams.get('json')); asked.push(q); const n = (q.exclude_polygons || []).length;
      return json(n === 0 ? { trip: trip([[51.406, .015], [51.49, .012], [51.5, .003], [51.512, -.005], [51.575, .18]], 32, 3000, 'A102') } : { trip: trip([[51.406, .015], [51.45, .257], [51.48, .259], [51.575, .18]], 55, 3300, 'M25') }); }
    if (u.pathname.includes('Disruption')) return json([{ point: '[0.0031,51.5]', category: 'Works', severity: 'Serious', currentUpdate: '<script>window.bad=1</script>Lane closed', startDateTime: '2020-01-01', endDateTime: '2099-01-01' }]);
    if (u.pathname.includes('Journey')) return json({ journeys: [{ duration: 85, startDateTime: '2027-01-12T08:02:00', arrivalDateTime: '2027-01-12T09:27:00', fare: { totalCost: 510 }, legs: [{ mode: { name: 'elizabeth-line' }, instruction: { summary: 'Elizabeth line to Romford' }, departureTime: '2027-01-12T08:05:00', arrivalTime: '2027-01-12T09:20:00', departurePoint: { commonName: 'Abbey <i>Wood', lat: 51.49, lon: .12 }, arrivalPoint: { commonName: 'Romford', lat: 51.5749, lon: .1833 }, path: { lineString: '[[51.49,0.12],[51.55,0.1],[51.5749,0.1833]]' } }] }] });
    if (u.pathname.includes('fuelfinder-archive')) { const D = new Date(Date.now() - 36e5).toString(); return r.fulfill({ body: ['trading_name', 'brand_name', 'temporary_closure', 'permanent_closure', 'location.postcode', 'location.latitude', 'location.longitude', 'fuel_price.E10', 'price_submission_timestamp.E10', 'fuel_price.B7S', 'price_submission_timestamp.B7S'].map(x => 'forecourts.' + x).join() + '\n' +
      Array.from({ length: 1200 }, (_, i) => `<b>S${i}</b>,B,false,false,BR1,${51.406 + i / 1e5},0.015,${i ? 146 : 136},${D},180,${D}`).join('\n'), headers: { 'access-control-allow-origin': '*' } }); }
    if (u.host.includes('tomtom')) { const area = r.request().postDataJSON(); tom.push(area); const pts = area ? [[51.406, .015], [51.45, .257], [51.48, .259], [51.575, .18]] : [[51.406, .015], [51.49, .012], [51.5, .003], [51.512, -.005], [51.575, .18]];
      return json({ routes: [{ summary: { lengthInMeters: area ? 55000 : 32000, travelTimeInSeconds: area ? 4000 : 3600, trafficDelayInSeconds: 600 }, legs: [{ points: pts.map(([latitude, longitude]) => ({ latitude, longitude })) }], sections: [{ sectionType: 'TRAFFIC', simpleCategory: 'ROAD_WORK', delayInSeconds: 300 }] }] }); }
    return r.abort();
  });
  await p.goto('file://' + path.resolve(__dirname, '../dist/farewise.html'));
  const go = async (to, when) => { await p.waitForTimeout(800); /* the app ignores typing for 700 ms after a pick */ await p.fill('#from', 'Bromley'); await p.click('#fromList li'); await p.fill('#to', to); await p.click('#toList li'); await p.evaluate(() => { const i = document.getElementById('to'); i.value += "'s"; i.dispatchEvent(new Event('input', { bubbles: true })); }); assert.doesNotMatch(await p.inputValue('#to'), /'s$/, 'late keyboard text must not undo the choice'); await p.fill('#when', when); await p.click('#go'); await p.waitForFunction(() => !document.getElementById('go').disabled && document.querySelector('.cards')).catch(async e => { throw new Error([to, await p.innerText('#status'), ...errs].join(' | ')); }); return p.innerText('#results'); };
  const shot = async n => shots && p.screenshot({ path: `${shots}/${n}.png`, fullPage: true });
  let t = await go('Romford', '2027-01-12T08:00'); await shot('phone');
  assert.match(t, /Blackwall \/ Silvertown Tunnel\s+£4\.20/); assert.match(t, /avoiding Blackwall/); assert.match(t, /Dartford Crossing \(Dart Charge\)\s+£3\.50/);
  assert.match(t, /£5\.10/); assert.match(t, /Lane closed/); assert.match(t, /Leave at/); assert.equal(await p.evaluate(() => window.bad), undefined);
  assert.match(t, /at 146\.0p, on 35\.5 mpg/); assert.match(t, /Cheapest nearby: <b>S0<\/b>, BR1, 136\.0p/i); assert.match(t, /Fuel\s+£3\.72/);
  const pins = i => p.locator('article').nth(i).locator('.pin'); assert.equal(await p.locator('.map').count(), 1, 'only the best option loads its map'); assert.ok(tiles > 0);
  assert.equal(await p.locator('.best .pin[title^="Blackwall"]').count(), 1); assert.equal(await p.locator('.best .pin[title="Start: Bromley"]').count(), 1);
  await p.locator('.best .pin[title^="Blackwall"]').click(); assert.match(await p.innerText('.leaflet-popup'), /£4\.20\. Pay by midnight/);
  const bus = p.locator('article', { hasText: 'Elizabeth line' }); await bus.locator('summary').click(); await bus.locator('.pin[title^="08:05 Abbey <i>Wood"]').click(); assert.match(await bus.locator('.leaflet-popup').innerText(), /Elizabeth line to Romford\. Arrives 09:20/);
  const title = () => bus.locator('.leaflet-popup b').last().innerText(); await bus.locator('.nav button', { hasText: 'Next' }).last().click(); await p.waitForTimeout(400); assert.match(await title(), /09:20 Get off at Romford/); await bus.locator('.nav button', { hasText: 'Back' }).last().click(); await p.waitForTimeout(400); assert.match(await title(), /08:05 Abbey/);
  await bus.locator('.map').scrollIntoViewIfNeeded(); if (shots) await bus.locator('.map').screenshot({ path: shots + '/popup.png' });
  assert.ok(await p.locator('.best').getByRole('button', { name: 'Start: Bromley' }).count(), 'pins are named for screen readers');
  assert.doesNotMatch(t, /\nSteps\n/); await p.fill('#value', '12'); assert.equal(await p.locator('.map').count(), 2, 'maps stay open when the ranking is redrawn');
  assert.equal(await p.isHidden('#update'), true); await p.evaluate(() => farewiseApp('1.2', true)); assert.equal(await p.isVisible('#update'), true); await p.evaluate(() => farewiseApp('1.2', false)); await p.fill('#value', '10');
  assert.equal(asked[1].exclude_polygons.length, 1);
  await p.locator('summary').first().click(); await p.check('#accounts'); await p.check('#return'); await p.fill('#back', '2027-01-12T12:00'); await p.click('#go');
  await p.waitForFunction(() => !document.getElementById('go').disabled); t = await p.innerText('#results'); assert.match(t, /£1\.55/); assert.match(t, /£2\.80/); assert.match(t, /\(return\)/);
  await p.uncheck('#return'); t = await go('Chennai', '2027-01-12T08:00'); assert.match(t, /Chennai/); assert.match(t, /Google Flights/);
  await p.locator('[data-real]').last().fill('301'); await p.locator('[data-real]').last().press('Tab'); assert.match(await p.innerText('#results'), /Fare you entered\s+£301/);
  await p.fill('#tomtom', 'k'); t = await go('Romford', '2027-01-12T08:00'); assert.match(t, /Live traffic adds 10 min/); assert.match(t, /Roadworks: 5 min delay/); assert.match(t, /avoiding Blackwall/); assert.ok(tom[1].avoidAreas.rectangles[0].southWestCorner.latitude < 51.52); await shot('live');
  await p.fill('#mpg', '40'); assert.equal(await p.inputValue('#range'), ''); await p.fill('#range', '400'); assert.equal(await p.inputValue('#mpg'), '36.4');
  await p.setViewportSize({ width: 1200, height: 900 }); await shot('desktop');
  await p.setViewportSize({ width: 360, height: 700 }); assert.ok(await p.evaluate(() => document.documentElement.scrollWidth <= 360), 'fits a 360px phone');
  assert.deepEqual(errs, []); await b.close(); console.log('UI checks passed');
})().catch(e => { console.error(e); process.exit(1); });
