/* Pump prices reported by UK stations under the government's Fuel Finder scheme (Open Government Licence v3.0),
 * read from the hourly public archive github.com/matthewgall/fuelfinder-archive. About 1.3 MB, kept for 3 hours. */
if (typeof require !== 'undefined' && typeof Engine === 'undefined') var Engine = require('./engine.js');
var Fuel = (() => {
  const URL_ALL = 'https://raw.githubusercontent.com/matthewgall/fuelfinder-archive/main/data.csv';
  const URL_AVG = 'https://raw.githubusercontent.com/iamburny/uk-fuel-prices/main/data/uk-fuel-prices-daily.csv';
  const KEY = 'farewise.fuel.v1', HOUR = 3600e3, GRADE = { petrol: 2, diesel: 3 };
  let memory = null;

  function rows(text) {
    const out = []; let row = [], cell = '', q = false;
    for (let i = 0; i < text.length; i++) {
      const c = text[i];
      if (q) { if (c === '"') { if (text[i + 1] === '"') { cell += '"'; i++; } else q = false; } else cell += c; }
      else if (c === '"') q = true;
      else if (c === ',') { row.push(cell); cell = ''; }
      else if (c === '\n') { row.push(cell); out.push(row); row = []; cell = ''; }
      else if (c !== '\r') cell += c;
    }
    if (cell || row.length) { row.push(cell); out.push(row); }
    return out;
  }
  /* -> [lat, lon, petrol E10 pence, diesel B7 pence, name, postcode]; closed stations and prices over 30 days old are dropped */
  function parse(text, now = Date.now()) {
    const [head, ...body] = rows(text), at = n => { const i = head.indexOf('forecourts.' + n); if (i < 0) throw new Error('Fuel data changed: ' + n); return i; };
    const c = { lat: at('location.latitude'), lon: at('location.longitude'), name: at('trading_name'), brand: at('brand_name'), pc: at('location.postcode'), shut: at('temporary_closure'), gone: at('permanent_closure'),
      E10: at('fuel_price.E10'), E10t: at('price_submission_timestamp.E10'), B7S: at('fuel_price.B7S'), B7St: at('price_submission_timestamp.B7S') };
    const pence = (r, g) => { const p = +r[c[g]], t = Date.parse(r[c[g + 't']]); return p >= 80 && p <= 280 && now - t < 30 * 24 * HOUR ? Math.round(p * 10) / 10 : 0; };
    const tidy = s => s.toLowerCase().replace(/(^|[\s\-/(])[a-z]/g, m => m.toUpperCase()).slice(0, 34);
    return body.filter(r => r.length > c.B7St && r[c.shut] !== 'true' && r[c.gone] !== 'true' && r[c.lat] && r[c.lon])
      .map(r => [+(+r[c.lat]).toFixed(4), +(+r[c.lon]).toFixed(4), pence(r, 'E10'), pence(r, 'B7S'), tidy(r[c.name] || r[c.brand]), r[c.pc]]).filter(s => s[2] || s[3]);
  }
  const median = v => { const s = [...v].sort((a, b) => a - b), n = s.length; return n % 2 ? s[n >> 1] : (s[n / 2 - 1] + s[n / 2]) / 2; };
  /* The usual price near a place, and the cheapest station there. Widens the circle until there are enough stations. */
  function near(stations, p, fuel) {
    const g = GRADE[fuel], all = stations.filter(s => s[g] && Math.abs(s[0] - p[0]) < 0.6 && Math.abs(s[1] - p[1]) < 1).map(s => ({ s, km: Engine.km(p, [s[0], s[1]]) }));
    for (const [r, need] of [[8, 5], [20, 4], [50, 1]]) {
      const here = all.filter(x => x.km <= r); if (here.length < need) continue;
      const mid = median(here.map(x => x.s[g])), open = here.filter(x => x.s[g] > mid * 0.85 && !/costco/i.test(x.s[4])), ok = open.length ? open : here; // far below everyone else is a typing error; Costco is for members only
      const best = ok.reduce((a, b) => b.s[g] < a.s[g] || (b.s[g] === a.s[g] && b.km < a.km) ? b : a);
      return { pence: Math.round(mid * 10) / 10, count: here.length, km: r, best: { name: best.s[4], postcode: best.s[5], pence: best.s[g], km: best.km, at: [best.s[0], best.s[1]] } };
    }
    return null;
  }
  async function get(url, ms) { const c = new AbortController(), t = setTimeout(() => c.abort(), ms); try { const r = await fetch(url, { signal: c.signal }); if (!r.ok) throw new Error('HTTP ' + r.status); return await r.text(); } finally { clearTimeout(t); } }
  async function stations() {
    if (!memory) try { memory = JSON.parse(localStorage.getItem(KEY)); } catch {}
    const age = memory ? Date.now() - memory.t : Infinity;
    if (age < 3 * HOUR) return memory;
    try { const s = parse(await get(URL_ALL, 30000)); if (s.length < 1000) throw new Error('Too few stations'); memory = { t: Date.now(), s }; try { localStorage.setItem(KEY, JSON.stringify(memory)); } catch {} return memory; }
    catch (e) { if (age < 72 * HOUR) return memory; throw e; }
  }
  async function average(fuel) {
    const code = fuel === 'petrol' ? 'E10' : 'B7_STANDARD', r = rows(await get(URL_AVG, 10000)).filter(x => x[1] === code).pop();
    if (!r || !(+r[3] > 80 && +r[3] < 280)) throw new Error('No average');
    return { pence: Math.round(+r[3] * 10) / 10, average: true, day: r[0] };
  }
  async function price(p, fuel) { // null when nothing live is available
    try { const d = await stations(), n = near(d.s, p, fuel); if (n) return { ...n, t: d.t }; } catch (e) { console.warn('Fuel prices', e); }
    try { return await average(fuel); } catch (e) { console.warn('Fuel average', e); return null; }
  }
  const mpg = (miles, litres) => Math.round(miles / (litres / 4.54609) * 10) / 10;
  return { rows, parse, near, price, mpg };
})();
if (typeof module !== 'undefined') module.exports = Fuel;
