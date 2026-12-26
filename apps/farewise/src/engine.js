/* Pure calculations: no network, no page. Tested by test/engine.test.js.
 * Times are UK wall-clock times held in Date's UTC fields, so the phone's time zone never shifts a charge. */
if (typeof require !== 'undefined' && typeof CHARGES === 'undefined') {
  var { CHARGES, DROPOFF, DROPOFF_BY_MIDNIGHT } = require('./charges.js');
  var { AIRPORTS, LONDON, M6TOLL } = require('./geodata.js');
}
var Engine = (() => {
  const RAD = Math.PI / 180, HOUR = 3600e3;
  const km = (a, b) => {
    const x = Math.sin((b[0] - a[0]) * RAD / 2) ** 2 + Math.cos(a[0] * RAD) * Math.cos(b[0] * RAD) * Math.sin((b[1] - a[1]) * RAD / 2) ** 2;
    return 12742 * Math.asin(Math.min(1, Math.sqrt(x)));
  };
  const wall = s => new Date(s + (s.length === 16 ? ':00Z' : 'Z'));
  const plus = (t, sec) => new Date(+t + sec * 1000);
  const dayKey = t => t.toISOString().slice(0, 10);
  const hourOf = t => t.getUTCHours() + t.getUTCMinutes() / 60;
  const money = n => Math.round(n * 100) / 100;

  function decode(str, precision = 6) {
    const out = [], f = 10 ** precision; let i = 0, lat = 0, lon = 0;
    const next = () => { let r = 0, s = 0, b; do { b = str.charCodeAt(i++) - 63; r |= (b & 31) << s; s += 5; } while (b >= 32); return r & 1 ? ~(r >> 1) : r >> 1; };
    while (i < str.length) { lat += next(); lon += next(); out.push([lat / f, lon / f]); }
    return out;
  }

  /* ---- UK bank holidays (England and Wales) ---- */
  function easter(y) {
    const a = y % 19, b = y / 100 | 0, c = y % 100, d = b >> 2, e = b % 4, g = (8 * b + 13) / 25 | 0, h = (19 * a + b - d - g + 15) % 30,
      i = c >> 2, k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7, m = (a + 11 * h + 22 * l) / 451 | 0, n = h + l - 7 * m + 114;
    return Date.UTC(y, (n / 31 | 0) - 1, n % 31 + 1);
  }
  const holidayCache = {};
  function bankHolidays(y) {
    if (holidayCache[y]) return holidayCache[y];
    const D = 864e5, key = t => dayKey(new Date(t)), dow = t => new Date(t).getUTCDay();
    const firstMon = m => { let t = Date.UTC(y, m, 1); while (dow(t) !== 1) t += D; return t; };
    const lastMon = m => { let t = Date.UTC(y, m + 1, 0); while (dow(t) !== 1) t -= D; return t; };
    const roll = t => { while (dow(t) === 0 || dow(t) === 6) t += D; return t; };
    const e = easter(y), xmas = Date.UTC(y, 11, 25);
    const wd = dow(xmas), xm = wd === 6 ? xmas + 2 * D : wd === 0 ? xmas + 2 * D : xmas;
    const box = wd === 5 ? xmas + 3 * D : wd === 6 ? xmas + 3 * D : xmas + D;
    const ny = roll(Date.UTC(y, 0, 1));
    return holidayCache[y] = { newYear: key(ny), all: new Set([ny, e - 2 * D, e + D, firstMon(4), lastMon(4), lastMon(7), xm, box].map(key)) };
  }
  const isWeekendOrHoliday = t => [0, 6].includes(t.getUTCDay()) || bankHolidays(t.getUTCFullYear()).all.has(dayKey(t));
  function chargeFreeDay(c, t) {
    const md = dayKey(t).slice(5);
    if (c.holiday && md === '12-25') return true;
    return c.holiday === 'xmasWeek' && (md > '12-25' || dayKey(t) <= bankHolidays(t.getUTCFullYear()).newYear);
  }

  /* ---- geometry ---- */
  function cut(p, q, a, b) { // where segment p-q crosses a-b, as a fraction of p-q, or null
    const rx = q[1] - p[1], ry = q[0] - p[0], sx = b[1] - a[1], sy = b[0] - a[0], d = rx * sy - ry * sx;
    if (!d) return null;
    const t = ((a[1] - p[1]) * sy - (a[0] - p[0]) * sx) / d, u = ((a[1] - p[1]) * ry - (a[0] - p[0]) * rx) / d;
    return t >= 0 && t < 1 && u >= 0 && u <= 1 ? t : null;
  }
  function inRing(p, ring) {
    let inside = false;
    for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
      const a = ring[i], b = ring[j];
      if (a[0] > p[0] !== b[0] > p[0] && p[1] < (b[1] - a[1]) * (p[0] - a[0]) / (b[0] - a[0]) + a[1]) inside = !inside;
    }
    return inside;
  }
  const inZone = (p, z) => z === 'LONDON' ? inRing(p, LONDON) : Array.isArray(z) ? inRing(p, z) : km(p, z.c) <= z.r;
  function measure(line) { const d = [0]; for (let i = 1; i < line.length; i++) d.push(d[i - 1] + km(line[i - 1], line[i])); return d; }

  /* Which charges a route touches, where, and how far along. */
  function touch(line, roads = []) {
    const dist = measure(line), total = dist[dist.length - 1] || 1, hits = [];
    for (const c of CHARGES) {
      if (c.gate) {
        let found = false;
        for (let i = 1; i < line.length; i++) for (let g = 1; g < c.gate.length; g++) {
          const t = cut(line[i - 1], line[i], c.gate[g - 1], c.gate[g]);
          if (t === null) continue;
          const p = line[i - 1], q = line[i], before = line[Math.max(0, i - 4)], after = line[Math.min(line.length - 1, i + 3)];
          hits.push({ c, at: [p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t], frac: (dist[i - 1] + (dist[i] - dist[i - 1]) * t) / total,
            ns: after[0] > before[0] ? 'N' : 'S', ew: after[1] > before[1] ? 'E' : 'W' });
          found = true;
        }
        if (!found && c.names) { // the router names the road even if our line is slightly off
          const r = roads.find(r => c.names.test(r.name));
          if (r) hits.push({ c, at: r.at, frac: r.frac, ns: r.ns || 'N', ew: r.ew || 'E' });
        }
      } else if (c.zone) {
        for (let i = 0; i < line.length; i++) if (inZone(line[i], c.zone)) {
          let j = line.length - 1; while (!inZone(line[j], c.zone)) j--;
          hits.push({ c, at: line[i], frac: dist[i] / total, out: dist[j] / total, startsIn: i === 0, endsIn: j === line.length - 1 });
          break;
        }
      } else {
        /* How far the route runs along the toll road itself (45 m tolerance, so the A5 beside it does not count) */
        let on = 0, first = -1; const path = M6TOLL;
        for (let i = 1; i < line.length; i++) {
          const m = [(line[i][0] + line[i - 1][0]) / 2, (line[i][1] + line[i - 1][1]) / 2];
          if (m[0] < 52.5 || m[0] > 52.8 || m[1] < -2.15 || m[1] > -1.7 || !nearLine(m, path, 0.045)) continue;
          on += dist[i] - dist[i - 1]; if (first < 0) first = i;
        }
        if (on > 2) hits.push({ c, at: line[first], frac: dist[first] / total, km: on });
      }
    }
    return hits.sort((a, b) => a.frac - b.frac);
  }

  const within = (h, w) => h >= w[0] && h < w[1];
  /* Price one hit at one moment. o = {ev, dirty, accounts} */
  function price(hit, when, o, leave = when) {
    const c = hit.c, base = { id: c.id, name: c.name, when, pay: c.pay, penalty: c.penalty, note: c.note, url: c.url, remote: !!c.remote, sure: c.sure, estimate: !!c.estimate };
    if (c.dirtyOnly && !o.dirty) return null;
    if (c.only && hit.ew !== c.only) return null;
    if (c.kind === 'ban') return { ...base, cost: 0, ban: true, why: 'Your car is not allowed in' };
    if (chargeFreeDay(c, when)) return { ...base, cost: 0, free: true, why: 'Free on this day' };
    const h = hourOf(when), win = c.hours && (c.hours.all || (isWeekendOrHoliday(when) ? c.hours.weekend : c.hours.weekday));
    if (win) {
      const end = dayKey(leave) === dayKey(when) ? hourOf(leave) : 24;
      if (c.kind === 'zone' ? !(h < win[1] && Math.max(end, h + 0.01) > win[0]) : !within(h, win)) return { ...base, cost: 0, free: true, why: 'Free at this time' };
    }
    let cost = c.price, why = '', tip = '';
    if (c.bands) cost = c.bands.find(b => hit.km <= b[0])[1];
    if (c.peak) {
      const pk = !isWeekend(when) && c.peak[hit.ns] && within(h, c.peak[hit.ns]);
      if (pk) { cost = c.peak.price; why = 'Peak price'; }
      else if (o.accounts) { cost = c.account; why = 'Off-peak with ' + c.accountName; }
      else { why = 'Off-peak, but you pay the peak price without ' + c.accountName; tip = `${c.accountName} would cut this to £${c.account.toFixed(2)}`; }
    } else if (c.account) {
      if (o.accounts) { cost = c.account; why = 'With ' + c.accountName; } else tip = `A ${c.accountName} would cut this to £${c.account.toFixed(2)}`;
    }
    if (c.ev && o.ev) { if (o.accounts) { cost = c.ev; why = 'Electric car discount with Auto Pay'; } else tip = `Electric cars pay £${c.ev.toFixed(2)} with Auto Pay`; }
    return { ...base, cost, why, tip };
  }
  const isWeekend = t => [0, 6].includes(t.getUTCDay());

  /* ---- traffic: typical slow-down by time of day, used only when no live traffic is available ---- */
  function rush(t) {
    const h = hourOf(t), bump = (c, w) => Math.exp(-(((h - c) / w) ** 2));
    if (isWeekendOrHoliday(t)) return 0.45 * bump(13.5, 3);
    return Math.max(bump(8, 1.2), bump(17.2, 1.5), 0.35 * bump(12.5, 4));
  }
  const slow = (t, kms, town) => 1 + rush(t) * (town ? 0.45 : 0.45 - 0.2 * Math.min(1, kms / 80));
  /* Drive the route in slices so a long trip meets the rush hour only where it is due. */
  function driveTime(route, start) {
    if (route.live) return route.sec;
    let t = 0; const n = Math.max(1, Math.round(route.sec / 1200));
    for (let i = 0; i < n; i++) t += route.sec / n * slow(plus(start, t), route.km);
    return t;
  }

  function fuel(kms, o) {
    if (o.ev) return kms / 1.609344 / o.miPerKwh * o.elecPence / 100;
    return kms / 1.609344 / o.mpg * 4.54609 * o.fuelPence / 100;
  }
  const flip = hit => ({ ...hit, frac: 1 - (hit.out ?? hit.frac), out: hit.out === undefined ? undefined : 1 - hit.frac,
    ns: hit.ns === 'N' ? 'S' : 'N', ew: hit.ew === 'E' ? 'W' : 'E' });

  /* Full out-of-pocket cost of one driving route. o.back = return departure, or null. */
  function costDrive(route, start, o) {
    const fees = [], days = new Set(), trips = [[start, route.hits]];
    if (o.back) trips.push([o.back, route.hits.map(flip)]);
    let sec = 0;
    trips.forEach(([t0, hits], n) => {
      const d = driveTime(route, t0); sec += d;
      for (const h of hits) {
        const at = plus(t0, d * h.frac), f = price(h, at, o, h.out === undefined ? at : plus(t0, d * h.out));
        if (!f) continue;
        if (h.c.daily || f.ban) { // one payment a day; an overnight or multi-day stay is not driven, so not charged
          const k = f.id + dayKey(at); if (days.has(k) && f.cost) continue; if (f.cost || f.ban) days.add(k);
        }
        fees.push({ ...f, at: h.at, leg: n ? 'return' : 'out' });
      }
    });
    const legs = trips.length, f = fuel(route.km, o) * legs, tolls = fees.reduce((s, x) => s + x.cost, 0);
    const abroad = (route.tollKmAbroad || 0) * 0.1 * legs;
    const parts = [[o.ev ? 'Electricity' : 'Fuel', f]];
    if (tolls) parts.push(['Tolls and charges', tolls]);
    if (abroad) parts.push(['Tolls abroad (estimate)', abroad]);
    if (o.parking) parts.push(['Parking', o.parking]);
    return { cost: money(f + tolls + abroad + (o.parking || 0)), sec, fees, parts };
  }

  /* Cheapest-and-quickest departure around the chosen time (never earlier than `now`). */
  function bestDeparture(route, start, o, now) {
    const score = r => r.cost + r.sec / 3600 * o.timeValue, one = { ...o, back: null, parking: 0 };
    const base = costDrive(route, start, one); let best = null;
    for (let m = -240; m <= 240; m += 15) {
      const t = plus(start, m * 60); if (!m || (now && t < now)) continue;
      const r = costDrive(route, t, one), gain = score(base) - score(r) - Math.abs(m) / 60 * 0.3; // small nudge towards the time asked for
      if (!best || gain > best.gain) best = { gain, leave: t, saveCost: money(base.cost - r.cost), saveSec: base.sec - r.sec, live: !!route.live };
    }
    return best && best.gain > 1 ? best : null;
  }

  /* A box about 300 m across: tells the router to stay off the road at this point. */
  const block = ([lat, lon], r = 0.15) => { const a = r / 111, b = a / Math.cos(lat * RAD); return [[lon - b, lat - a], [lon + b, lat - a], [lon + b, lat + a], [lon - b, lat + a], [lon - b, lat - a]]; };

  function arc(a, b, n = 40) { // the curve a plane follows (great circle)
    const v = ([la, lo]) => [Math.cos(la * RAD) * Math.cos(lo * RAD), Math.cos(la * RAD) * Math.sin(lo * RAD), Math.sin(la * RAD)], p = v(a), q = v(b), w = km(a, b) / 6371, out = [];
    for (let i = 0; i <= n; i++) { const s = Math.sin((1 - i / n) * w) / Math.sin(w), t = Math.sin(i / n * w) / Math.sin(w), [x, y, z] = p.map((c, k) => s * c + t * q[k]); out.push([Math.atan2(z, Math.hypot(x, y)) / RAD, Math.atan2(y, x) / RAD]); }
    for (let i = 1; i < out.length; i++) while (Math.abs(out[i][1] - out[i - 1][1]) > 180) out[i][1] += out[i][1] < out[i - 1][1] ? 360 : -360; // do not jump back across the date line
    return out;
  }

  /* ---- things we can only estimate ---- */
  function estimateTransit(a, b) {
    const d = km(a, b), rail = 3 + 0.2 * d, coach = 5 + 0.05 * d;
    return { d, rail: { cost: Math.round(rail), sec: (d * 1.25 / (d > 100 ? 120 : 60) + 0.6) * 3600 }, coach: { cost: Math.round(coach), sec: (d * 1.3 / 72 + 0.6) * 3600 } };
  }
  function transitFare(it, d) { // public-transport itinerary with no published fare
    let cost = 0, bus = 0;
    for (const l of it.legs) {
      const k = l.km || d / it.legs.length;
      if (/^(WALK|BIKE)/.test(l.mode)) continue;
      if (l.mode === 'COACH') cost += 5 + 0.05 * k;
      else if (l.mode === 'BUS') bus += 3;
      else if (/TRAM|SUBWAY|METRO/.test(l.mode)) cost += 3;
      else if (/FERRY/.test(l.mode)) cost += 10 + 0.2 * k;
      else if (/eurostar/i.test(l.agency || '')) cost += 90;
      else cost += 3 + 0.2 * k;
    }
    return Math.max(2, Math.round(cost + bus));
  }
  const airport = a => ({ code: a[0], name: a[1], city: a[2], cc: a[3], at: [a[4], a[5]], big: !!a[6] });
  function nearAirports(p, n, max = 200) {
    const all = AIRPORTS.map(airport).map(a => ({ ...a, km: km(p, a.at) })).sort((x, y) => x.km - y.km);
    const big = all.filter(a => a.big && a.km <= max).slice(0, n), small = all.find(a => !a.big && a.km <= 60);
    if (small && (!big.length || small.km < big[0].km - 40)) big.push(small);
    return big.length ? big : all.filter(a => a.big).slice(0, 1);
  }
  function flights(a, b, o) {
    const out = [];
    for (const x of nearAirports(a, 6, 160)) for (const y of nearAirports(b, 2)) {
      const d = km(x.at, y.at); if (x.code === y.code || d < 200) continue;
      const stop = d > 9000 || !x.big || !y.big, long = d > 4000;
      const fare = (long ? 60 + 0.035 * d : 35 + 0.055 * d) + (o.bag && !long ? 30 : 0);
      const access = k => ({ cost: k < 3 ? 0 : 3 + 0.18 * k, sec: (0.35 + k / 55) * 3600 });
      const g = access(x.km), h = access(y.km), air = (0.5 + d / 800 + (stop ? 3 : 0)) * 3600;
      const n = o.people, legs = o.back ? 2 : 1, ground = money((g.cost + h.cost) * n * legs);
      out.push({ from: x, to: y, km: d, stop, long, fareEach: Math.round(fare), ground, sec: (g.sec + (long ? 3 : 2) * 3600 + air + 2700 + h.sec) * legs,
        cost: money(fare * n * legs + ground), drop: DROPOFF[x.code] || null, dropMidnight: DROPOFF_BY_MIDNIGHT.includes(x.code) });
    }
    return out.sort((p, q) => p.cost + p.sec / 3600 * o.timeValue - q.cost - q.sec / 3600 * o.timeValue).slice(0, 3);
  }

  /* ---- ranking: cost plus what the traveller says an hour is worth ---- */
  function rank(options, timeValue) {
    const usable = options.filter(o => !(o.fees || []).some(f => f.ban)), pool = usable.length ? usable : options;
    options.forEach(o => { o.score = o.cost + o.sec / 3600 * timeValue; o.tags = []; });
    if (!options.length) return options;
    const min = k => pool.reduce((a, b) => b[k] < a[k] ? b : a);
    min('score').tags.push('Best balance'); min('cost').tags.push('Cheapest'); min('sec').tags.push('Fastest');
    return options.sort((a, b) => (pool.includes(b) - pool.includes(a)) || a.score - b.score);
  }
  function nearLine(p, line, max = 0.35) { // is a roadworks point on this route?
    for (let i = 1; i < line.length; i++) {
      const a = line[i - 1], b = line[i], kx = Math.cos(p[0] * RAD) * 111, ax = (a[1] - p[1]) * kx, ay = (a[0] - p[0]) * 111, bx = (b[1] - p[1]) * kx, by = (b[0] - p[0]) * 111;
      const dx = bx - ax, dy = by - ay, L = dx * dx + dy * dy, t = L ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / L)) : 0;
      if (Math.hypot(ax + t * dx, ay + t * dy) <= max) return true;
    }
    return false;
  }
  return { km, wall, plus, dayKey, decode, bankHolidays, touch, price, costDrive, driveTime, bestDeparture, block, fuel, rush, estimateTransit, transitFare,
    nearAirports, flights, rank, nearLine, arc, inZone, money };
})();
if (typeof module !== 'undefined') module.exports = Engine;
