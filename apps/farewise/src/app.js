{
  const $ = id => document.getElementById(id), KEY = 'farewise.v1';
  const esc = s => String(s ?? '').replace(/[&<>"']/g, c => '&#' + c.charCodeAt(0) + ';');
  const gbp = n => '£' + (n >= 100 && Number.isInteger(n) ? n : n.toFixed(2));
  const dur = s => { const m = Math.round(s / 60); return m < 60 ? m + ' min' : `${m / 60 | 0} h ${String(m % 60).padStart(2, '0')} min`; };
  const clock = t => t.toISOString().slice(11, 16);
  const day = t => t.toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' });
  const nowUK = () => { const p = Object.fromEntries(new Intl.DateTimeFormat('en-GB', { timeZone: 'Europe/London', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).formatToParts(new Date()).map(x => [x.type, x.value])); return `${p.year}-${p.month}-${p.day}T${p.hour}:${p.minute}`; };
  /* UK wall-clock time to the real instant, for timetable and traffic services */
  const instant = t => { const p = new Intl.DateTimeFormat('en-GB', { timeZone: 'Europe/London', hour: '2-digit', hourCycle: 'h23' }).format(t); return new Date(+t - ((+p - t.getUTCHours() + 24) % 24) * 3600e3); };
  const FIELDS = ['fuel', 'range', 'tank', 'mpg', 'pence', 'livefuel', 'clean', 'accounts', 'people', 'bag', 'parking', 'value', 'tomtom'];
  const PENCE = { petrol: 149.4, diesel: 183, electric: 27 }, EFF = { petrol: 35.5, diesel: 50, electric: 3.5 };
  const place = { from: null, to: null };
  let trip = null, run = 0;

  /* ---- form ---- */
  const val = e => e.type === 'checkbox' ? e.checked : e.value;
  function save() { try { localStorage.setItem(KEY, JSON.stringify({ f: Object.fromEntries(FIELDS.map(i => [i, val($(i))])), place })); } catch {} }
  function fuelLabels() { const ev = $('fuel').value === 'electric'; for (const i of ['rangeRow', 'tankRow', 'liveRow']) $(i).hidden = ev; $('pence').disabled = !ev && $('livefuel').checked; $('mpgL').textContent = ev ? 'Miles per kWh' : 'Miles per gallon'; $('penceL').textContent = ev ? 'Pence per kWh' : $('livefuel').checked ? 'Pence per litre (live)' : 'Pence per litre'; }
  function setPlace(k, p) { place[k] = p; $(k).value = p ? p.name + (p.detail ? ', ' + p.detail.split(', ')[0] : '') : ''; $(k + 'List').hidden = true; $(k).setAttribute('aria-expanded', 'false'); save(); }
  for (const k of ['from', 'to']) {
    const inp = $(k), list = $(k + 'List'); let timer, found = [], hot = -1, seq = 0, pickedAt = 0, shown = '';
    /* Phone keyboards finish the half-typed word just after a tap on the list: put the chosen place back when they do. */
    const pick = p => { seq++; clearTimeout(timer); found = []; inp.blur(); setPlace(k, p); shown = inp.value; pickedAt = Date.now(); };
    const draw = () => { list.innerHTML = found.map((p, i) => `<li role="option" id="${k}o${i}" aria-selected="${i === hot}" data-i="${i}"><b>${esc(p.name)}</b> <span>${esc(p.detail)}</span></li>`).join(''); list.hidden = !found.length; inp.setAttribute('aria-expanded', String(!!found.length)); hot >= 0 ? inp.setAttribute('aria-activedescendant', k + 'o' + hot) : inp.removeAttribute('aria-activedescendant'); };
    inp.addEventListener('input', () => { if (Date.now() - pickedAt < 700) { inp.value = shown; return; } place[k] = null; clearTimeout(timer); const q = inp.value.trim(), n = ++seq; if (q.length < 3) { found = []; return draw(); }
      timer = setTimeout(async () => { try { const r = await Api.places(q); if (n === seq) { found = r; hot = -1; draw(); if (!$('go').disabled) say(''); } } catch { if (n === seq) say('Suggestions are not loading. Type the full place or postcode and press Compare.'); } }, 350); });
    inp.addEventListener('keydown', e => { if (list.hidden) return; if (e.key === 'ArrowDown' || e.key === 'ArrowUp') { e.preventDefault(); hot = (hot + (e.key === 'ArrowDown' ? 1 : found.length) + (hot < 0 && e.key === 'ArrowUp' ? 1 : 0)) % found.length; draw(); } else if (e.key === 'Enter' && hot >= 0) { e.preventDefault(); pick(found[hot]); } else if (e.key === 'Escape') { found = []; draw(); } });
    list.addEventListener('pointerdown', e => { const li = e.target.closest('li'); if (li) { e.preventDefault(); pick(found[li.dataset.i]); } });
    inp.addEventListener('blur', () => setTimeout(() => { list.hidden = true; }, 150));
  }
  $('swap').onclick = () => { const { from, to } = place; setPlace('from', to); setPlace('to', from); };
  $('fuel').onchange = () => { const f = $('fuel').value; $('pence').value = PENCE[f]; $('mpg').value = EFF[f]; if (f !== 'electric') tankMpg(); fuelLabels(); };
  function tankMpg() { const r = +$('range').value, t = +$('tank').value; if (r > 0 && t > 0) $('mpg').value = Fuel.mpg(r, t); }
  $('range').oninput = $('tank').oninput = tankMpg;
  $('mpg').oninput = () => { $('range').value = ''; }; // a typed mpg wins over the tank figures
  $('livefuel').onchange = fuelLabels;
  $('return').onchange = () => { $('backRow').hidden = !$('return').checked; if (!$('back').value) $('back').value = $('when').value.slice(0, 11) + '18:00'; };
  $('value').oninput = () => { $('valueOut').textContent = '£' + $('value').value + ' an hour'; if (trip) render(); };
  $('form').addEventListener('change', save);
  const opts = () => ({ ev: $('fuel').value === 'electric', mpg: +$('mpg').value || 40, miPerKwh: +$('mpg').value || 3.5, fuelPence: (liveFuel() || {}).pence || +$('pence').value || 0, elecPence: +$('pence').value || 0,
    dirty: !$('clean').checked, accounts: $('accounts').checked, people: Math.max(1, +$('people').value || 1), bag: $('bag').checked, parking: Math.max(0, +$('parking').value || 0),
    timeValue: +$('value').value, back: $('return').checked && $('back').value ? Engine.wall($('back').value) : null });
  const liveFuel = () => trip && trip.pump && $('livefuel').checked && trip.pump.fuel === $('fuel').value ? trip.pump : null;
  const say = s => { $('status').textContent = s; };

  /* ---- search ---- */
  $('form').addEventListener('submit', async e => {
    e.preventDefault(); if ($('go').disabled) return; const me = ++run;
    try { for (const k of ['from', 'to']) if (!place[k] && $(k).value.trim().length > 2) { say('Finding places…'); $('go').disabled = true; const r = await Api.find($(k).value.trim()); if (me !== run) return; if (r[0]) setPlace(k, r[0]); } }
    catch { return say('Place search is not answering. Check your connection and try again.'); }
    finally { $('go').disabled = false; }
    if (!place.from || !place.to) return say('Choose a start and a destination from the list.');
    if (Engine.km(place.from.at, place.to.at) < 0.1) return say('The start and destination are the same place.');
    const start = Engine.wall($('when').value || nowUK()), o = opts();
    if (o.back && o.back <= start) return say('The return has to be after you set off.');
    $('go').disabled = true; $('results').innerHTML = ''; RouteMap.clear(); for (const k in openMaps) delete openMaps[k];
    trip = { a: place.from, b: place.to, start, routes: [], other: [], works: [], failed: [] };
    const T = trip, live = () => me === run, step = () => { if (live()) { render(); say('Still checking more ways to travel…'); } };
    say('Checking roads, timetables and charges…');
    try { await Promise.all([drive(T, live, step), ground(T, start, step), air(T), pump(T, live)]); if (live()) { $('go').disabled = false; render(); say(''); } }
    catch (err) { console.error(err); if (live()) say('Something went wrong with that search. Try again.'); }
    finally { if (live()) $('go').disabled = false; }
  });

  async function pump(T, live) {
    const fuel = $('fuel').value; if (fuel === 'electric' || !$('livefuel').checked || T.a.cc !== 'GB' && T.a.cc !== '') return;
    const p = await Fuel.price(T.a.at, fuel); if (!live()) return;
    if (p) { T.pump = { ...p, fuel }; $('pence').value = p.pence; save(); } else T.failed.push('live pump prices (using your last known price)');
  }
  const tryIt = async (T, what, f) => { try { return await f(); } catch (e) { console.warn(what, e); if (what && !T.failed.includes(what)) T.failed.push(what); return null; } };
  const sameRoute = (r, s) => Math.abs(r.km - s.km) < Math.max(0.5, s.km * 0.01) && Math.abs(r.sec - s.sec) < Math.max(60, s.sec * 0.03) && r.hits.map(h => h.c.id).join() === s.hits.map(h => h.c.id).join();
  async function drive(T, live, step) {
    const a = T.a.at, b = T.b.at, key = $('tomtom').value.trim(); if (Engine.km(a, b) > 1800) return;
    const add = rs => (rs || []).forEach(r => { if (!T.routes.some(s => sameRoute(r, s))) T.routes.push(r); });
    const works = tryIt(T, '', Api.tflWorks).then(w => { T.works = w || []; });
    if (key) add(await tryIt(T, 'live traffic (check your TomTom key)', () => Api.tomtom(a, b, instant(T.start), key)));
    const hasLive = T.routes.length > 0; let base = null;
    if (!hasLive) { base = await tryIt(T, '', () => Api.valhalla(a, b)) || await tryIt(T, 'driving routes', () => Api.osrm(a, b)); add(base); }
    if (!live()) return; step();
    /* For each charge on the best route, ask for a route that dodges it. Not possible when you start or end inside the zone. */
    const first = T.routes[0];
    if (first) {
      const ids = new Set(first.hits.filter(h => h.c.id !== 'ulez' && !h.c.estimate && !h.startsIn && !h.endsIn && (!h.c.dirtyOnly || !$('clean').checked)).map(h => h.c.id));
      for (const id of [...ids].slice(0, 3)) {
        const avoid = []; let r = first;
        for (let i = 0; i < 3 && r; i++) { // block where the route meets the charge, up to three times (e.g. Blackwall, then Silvertown)
          const h = r.hits.find(h => h.c.id === id); if (!h) break; avoid.push(h.at);
          const res = await tryIt(T, '', () => hasLive ? Api.tomtom(a, b, instant(T.start), key, avoid) : Api.valhalla(a, b, avoid)); r = res && res[0];
        }
        if (r && r !== first && !r.hits.some(h => h.c.id === id)) { r.avoids = first.hits.find(h => h.c.id === id).c.name; add([r]); }
        if (!live()) return;
      }
    }
    await works;
  }
  async function ground(T, start, step) {
    const a = T.a.at, b = T.b.at, d = Engine.km(a, b), gb = T.a.cc === 'GB' && T.b.cc === 'GB', local = Engine.inZone(a, 'LONDON') && Engine.inZone(b, 'LONDON');
    if (d < 6) T.other.push({ kind: 'Walk', title: 'Walk', each: 0, sec: d * 1.25 / 4.8 * 3600, approxTime: true });
    if (d < 10) T.other.push({ kind: 'Cycle', title: 'Cycle', each: 0, sec: d * 1.25 / 15 * 3600, approxTime: true });
    if (d > 2500) return;
    if (local) {
      const js = await tryIt(T, 'London public transport', () => Api.tflJourney(a, b, start));
      (js || []).slice(0, 3).forEach(j => T.other.push({ kind: 'Public transport', title: [...new Set(j.legs.map(l => l.mode).filter(m => m !== 'walking'))].join(' + ').replace(/-/g, ' ').replace(/^./, c => c.toUpperCase()) || 'Walk', each: j.fare ?? Engine.transitFare({ legs: j.legs.map(l => ({ mode: l.mode === 'bus' ? 'BUS' : l.mode === 'walking' ? 'WALK' : 'SUBWAY' })) }, d), estimate: j.fare === null, sec: j.sec, legs: j.legs, depart: j.start && j.start.slice(11, 16), arrive: j.end && j.end.slice(11, 16), timetable: true }));
      if (js && js.length) return step();
    }
    const est = Engine.estimateTransit(a, b), at = instant(start);
    const [all, coach] = await Promise.all([tryIt(T, 'train and coach timetables', () => Api.transit(a, b, at)), d > 40 ? tryIt(T, '', () => Api.transit(a, b, at, 'COACH,BUS')) : null]);
    const seen = new Set(), hm = s => new Date(s).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: 'Europe/London' });
    for (const i of [...(all || []).sort((x, y) => x.sec - y.sec).slice(0, 2), ...(coach || []).sort((x, y) => x.sec - y.sec).slice(0, 1)]) {
      const modes = [...new Set(i.legs.map(l => l.mode).filter(m => m !== 'WALK'))]; if (!modes.length || modes.includes('AIRPLANE')) continue;
      const k = i.start + i.end; if (seen.has(k)) continue; seen.add(k);
      const rail = modes.some(m => !/^(BUS|COACH|FERRY|ODM|FLEX|CAR|BIKE|RENTAL)/.test(m));
      T.other.push({ kind: rail ? 'Train' : 'Coach or bus', title: rail ? 'Train' : modes.includes('COACH') ? 'Coach' : 'Bus', each: Engine.transitFare(i, d), estimate: true, sec: (new Date(i.end) - new Date(i.start)) / 1000, legs: i.legs, depart: hm(i.start), arrive: hm(i.end), changes: i.changes, timetable: true, links: links(rail, gb) });
    }
    if (!seen.size && d > 5 && T.a.cc === T.b.cc) {
      T.other.push({ kind: 'Train', title: 'Train', each: est.rail.cost, estimate: true, sec: est.rail.sec, approxTime: true, links: links(true, gb) });
      if (d > 30) T.other.push({ kind: 'Coach or bus', title: 'Coach', each: est.coach.cost, estimate: true, sec: est.coach.sec, approxTime: true, links: links(false, gb) });
    }
    step();
  }
  const links = (rail, gb) => !gb ? [['Check fares on Omio', 'https://www.omio.co.uk/']] : rail ? [['Check fares on National Rail', 'https://www.nationalrail.co.uk/journey-planner/']] : [['National Express', 'https://www.nationalexpress.com/'], ['Megabus', 'https://uk.megabus.com/'], ['FlixBus', 'https://www.flixbus.co.uk/']];
  async function air(T) {
    const d = Engine.km(T.a.at, T.b.at); if (d < 300 && T.a.cc === T.b.cc || d < 200) return;
    T.fly = true;
  }

  /* ---- results ---- */
  const real = {}; // prices the person typed in, by option
  function options() {
    const T = trip, o = opts(), now = Engine.wall(nowUK()), legs = o.back ? 2 : 1, out = [];
    for (const r of T.routes) {
      const c = Engine.costDrive(r, T.start, o);
      out.push({ id: 'car' + r.km.toFixed(1) + (r.avoids || ''), kind: 'Drive', title: r.avoids ? 'Drive, avoiding ' + r.avoids : 'Drive' + (r.via && r.via.length ? ' via ' + r.via.join(', ') : ''), ...c, route: r, tip: Engine.bestDeparture(r, T.start, o, now), estimate: c.fees.some(f => f.estimate),
        works: T.works.filter(w => w.from < +T.start + 864e5 && w.to > +T.start && Engine.nearLine(w.at, r.line, 0.1)).sort((p, q) => p.minor - q.minor) });
    }
    for (const x of T.other) { const n = x.each * o.people * legs; out.push({ ...x, id: x.title + (x.depart || '') + x.sec, cost: n, sec: x.sec * legs, parts: x.each ? [[`Fare × ${o.people * legs}`, n]] : [] }); }
    if (T.fly) for (const f of Engine.flights(T.a.at, T.b.at, o)) out.push({ ...f, id: 'fly' + f.from.code + f.to.code, kind: 'Fly', title: `Fly ${f.from.name} to ${f.to.name}`, estimate: true, flight: f, parts: [[`Air fare × ${o.people * legs}`, f.fareEach * o.people * legs], ['Getting to and from airports', f.ground]] });
    for (const x of out) if (real[x.id] !== undefined) { const add = x.flight ? x.flight.ground : 0; x.cost = Engine.money(real[x.id] + add); x.estimate = false; x.parts = [['Fare you entered', real[x.id]], ...(add ? [['Getting to and from airports', add]] : [])]; }
    return Engine.rank(out, o.timeValue);
  }

  const ICON = { Drive: 'M3 13l2-6h14l2 6v5h-3v-2H6v2H3zM6 12h12l-1-3H7z', Fly: 'M22 13l-8-3V4a2 2 0 0 0-4 0v6l-8 3v2l8-1v4l-2 2v1l4-1 4 1v-1l-2-2v-4l8 1z', Train: 'M6 3h12v13l-2 2 2 3h-2l-2-3h-4l-2 3H6l2-3-2-2zM8 6v5h8V6zM8 13h2v2H8zM14 13h2v2h-2z', 'Coach or bus': 'M4 4h16v13h-2v3h-3v-3H9v3H6v-3H4zM6 7v5h12V7z', 'Public transport': 'M6 3h12v13l-2 2 2 3h-2l-2-3h-4l-2 3H6l2-3-2-2zM8 6v5h8V6z', Walk: 'M12 2a2 2 0 1 1 0 4 2 2 0 0 1 0-4zM9 8h5l3 5-2 1-2-3v4l3 7h-2l-4-6-2 6H6l3-8z', Cycle: 'M6 12a5 5 0 1 0 .1 0zM18 12a5 5 0 1 0 .1 0zM9 6h4l4 8-2 1-3-6-3 5 4 2v5h-2v-4l-5-3z' };
  function fuelLine(x, T, o) {
    const p = liveFuel(), litres = x.route.km / 1.609344 / o.mpg * 4.54609 * (o.back ? 2 : 1), kind = $('fuel').value, tank = +$('tank').value || 0;
    if (o.ev) return '';
    const share = tank ? litres / tank : 0, use = `Uses about ${litres.toFixed(1)} litres at ${o.fuelPence.toFixed(1)}p, on ${o.mpg} mpg${share ? share < 1 ? ` (${Math.max(1, Math.round(share * 100))}% of a full tank)` : ` (${share.toFixed(1)} full tanks)` : ''}.`;
    if (!p) return `<p class="small">${use}</p>`;
    if (p.average) return `<p class="small">${use} That is the UK average ${kind} price on ${esc(p.day)}.</p>`;
    const save = (p.pence - p.best.pence) / 100 * (tank || 40), old = Date.now() - p.t > 6 * 3600e3;
    return `<p class="small">${use} That is the usual ${kind} price at ${p.count} station${p.count > 1 ? 's' : ''} within ${Math.round(p.km / 1.609)} miles of your start${old ? ', from an earlier check' : ', as last reported by them'}.
      ${save >= 1 ? `<b>Cheapest nearby: ${esc(p.best.name)}, ${esc(p.best.postcode)}, ${p.best.pence.toFixed(1)}p</b>, ${(p.best.km / 1.609).toFixed(1)} miles away. Filling up there saves about ${gbp(save)} a tank.` : ''}</p>`;
  }
  /* What goes on an option's map */
  const openMaps = {};
  let shownOptions = [];
  function mapData(x, T, o) {
    const pins = [], lines = [], r = x.route, a = T.a.at, b = T.b.at;
    if (r) {
      lines.push({ pts: r.line });
      x.fees.filter(f => f.leg === 'out' && f.at && (f.cost || f.ban)).forEach(f => pins.push({ at: f.at, kind: 'charge', label: f.ban ? '✕' : '£', title: f.name, text: f.ban ? 'Your car is not allowed in.' : `${gbp(f.cost)}. Pay ${f.pay}.` }));
      (r.jams || []).filter(j => j.at).slice(0, 12).forEach(j => pins.push({ at: j.at, kind: 'works', label: '!', title: j.text, text: j.delay ? dur(j.delay) + ' delay' : '' }));
      (x.works || []).slice(0, 12).forEach(w => pins.push({ at: w.at, kind: 'works', label: '!', title: w.what, text: w.text.replace(/<[^>]+>/g, '').slice(0, 220) }));
      const p = liveFuel(); if (p && p.best && p.best.at) pins.push({ at: p.best.at, kind: 'fuel', label: 'F', title: 'Cheapest fuel near your start', text: `${p.best.name}, ${p.best.postcode}: ${p.best.pence.toFixed(1)}p a litre` });
    } else if (x.flight) {
      const f = x.flight;
      lines.push({ pts: [a, f.from.at], dash: true }, { pts: Engine.arc(f.from.at, f.to.at) }, { pts: [f.to.at, b], dash: true });
      pins.push({ at: f.from.at, kind: 'step', label: '1', title: 'Fly from ' + f.from.name, text: `${f.from.code}. Be there ${f.long ? 3 : 2} hours before.` }, { at: f.to.at, kind: 'step', label: '2', title: 'Land at ' + f.to.name, text: f.to.code });
    } else if (x.legs) {
      let n = 0;
      for (const l of x.legs) {
        lines.push({ pts: l.pts.length > 1 ? l.pts : [l.at, l.end], dash: l.walk });
        if (!l.walk) pins.push({ at: l.at, kind: 'step', label: String(++n), title: `${l.leave} ${l.from}${l.platform ? ', platform ' + l.platform : ''}`, text: `${l.text}. Arrives ${l.arrive}.` });
      }
      const last = x.legs.filter(l => !l.walk).pop();
      if (last && Engine.km(last.end, b) > 0.15) pins.push({ at: last.end, kind: 'step', label: '↓', title: `${last.arrive} Get off${last.to ? ' at ' + last.to : ' here'}`, text: 'Then walk to your destination.' });
    } else lines.push({ pts: [a, b], dash: true });
    pins.unshift({ at: a, kind: 'start', label: 'A', title: 'Start: ' + T.a.name, text: x.depart ? 'Leave ' + x.depart : '' });
    pins.push({ at: b, kind: 'end', label: 'B', title: 'Destination: ' + T.b.name, text: x.arrive ? 'Arrive ' + x.arrive : '' });
    return { pins, lines };
  }
  function showMap(d) { const x = shownOptions.find(x => x.id === d.dataset.map); if (x && d.open && !d.querySelector('.map')) RouteMap.show(d, x.id, mapData(x, trip, opts())); }
  $('results').addEventListener('toggle', e => { const d = e.target; if (!d.dataset || d.dataset.map === undefined || !d.isConnected) return; showMap(d); }, true);
  $('results').addEventListener('click', e => { const s = e.target.closest('summary'), d = s && s.parentElement; if (d && d.dataset.map !== undefined) openMaps[d.dataset.map] = !d.open; });
  function feeRow(f) {
    const due = f.ban ? '' : f.cost ? `Pay ${esc(f.pay)}.` : '';
    return `<li class="${f.ban ? 'ban' : f.cost ? 'owed' : 'free'}"><div><b>${esc(f.name)}</b><strong>${f.ban ? 'Not allowed' : f.cost ? gbp(f.cost) : 'Free'}</strong></div>
      <p>${esc([day(f.when) + ' around ' + clock(f.when) + (f.leg === 'return' ? ' (return)' : ''), f.why].filter(Boolean).join('. '))}. ${due}
      ${(f.cost && f.remote) || f.ban ? `<mark>Penalty: ${esc(f.penalty)}.</mark>` : ''} ${esc(f.note)} ${f.tip ? esc(f.tip) + '.' : ''} ${f.sure ? '' : 'Confirm this price with the operator.'} <a href="${esc(f.url)}" target="_blank" rel="noopener">${f.cost ? 'Pay or check' : 'Details'}</a></p></li>`;
  }
  function gmaps(T, x) {
    const L = x.route.line, pick = x.route.avoids ? [0.25, 0.5, 0.75].map(f => L[Math.round(f * (L.length - 1))]).map(p => p.map(n => n.toFixed(5)).join(',')).join('|') : '';
    return `https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=${T.a.at.join(',')}&destination=${T.b.at.join(',')}${pick ? '&waypoints=' + encodeURIComponent(pick) : ''}`;
  }
  function flyLinks(f, T, o) {
    const d = Engine.dayKey(T.start), b = o.back && Engine.dayKey(o.back), s = x => x.slice(2).replace(/-/g, '');
    return [['Live fares on Google Flights', 'https://www.google.com/travel/flights?q=' + encodeURIComponent(`Flights from ${f.from.code} to ${f.to.code} on ${d}` + (b ? ` through ${b}` : ' one way') + (o.people > 1 ? ` for ${o.people} adults` : ''))],
      ['Skyscanner', `https://www.skyscanner.net/transport/flights/${f.from.code}/${f.to.code}/${s(d)}/${b ? s(b) + '/' : ''}?adultsv2=${o.people}`.toLowerCase()]];
  }
  function card(x, best, T, o) {
    const fees = x.fees || [], f = x.flight, owed = fees.filter(y => y.cost && y.remote), r = x.route, links = f ? flyLinks(f, T, o) : x.links || [];
    const facts = [r ? `${Math.round(r.km / 1.609)} miles each way` : '', x.depart ? `${x.depart} to ${x.arrive}` : '', x.changes !== undefined ? (x.changes ? x.changes + (x.changes > 1 ? ' changes' : ' change') : 'Direct') : '', f ? (f.stop ? 'Probably one stop' : 'Direct if an airline flies it') : ''].filter(Boolean).join(' · ');
    const roads = [];
    if (r && r.live) roads.push(r.delay > 60 ? `Live traffic adds ${dur(r.delay)}.` : 'Live traffic is clear.');
    if (r && r.jams) r.jams.slice(0, 6).forEach(j => roads.push(`${j.text}${j.delay ? ': ' + dur(j.delay) + ' delay' : ''}`));
    (x.works || []).slice(0, 5).forEach(w => roads.push(`${w.what}${w.severity ? ' (' + w.severity.toLowerCase() + ')' : ''}: ${w.text.replace(/<[^>]+>/g, '').slice(0, 220)}`));
    const t = x.tip;
    return `<article class="${best ? 'best' : ''}"><header><svg viewBox="0 0 24 24" aria-hidden="true"><path fill-rule="evenodd" d="${ICON[x.kind] || ICON.Train}"/></svg>
      <div><h3>${esc(x.title)}</h3><p>${esc(facts)}</p></div>${x.tags.length ? `<ul class="tags">${x.tags.map(y => `<li>${y}</li>`).join('')}</ul>` : ''}</header>
      <div class="big"><div><b>${x.estimate ? 'about ' : ''}${gbp(x.cost)}</b><span>${o.people > 1 ? 'for everyone' : 'total'}${o.back ? ', return' : ''}</span></div><div><b>${dur(x.sec)}</b><span>${r && !r.live ? 'typical traffic' : f ? 'door to door' : x.approxTime ? 'rough time' : 'timetable'}${o.back ? ', both ways' : ''}</span></div></div>
      ${x.parts.length ? `<dl>${x.parts.map(([k, v]) => `<div><dt>${esc(k)}</dt><dd>${gbp(v)}</dd></div>`).join('')}</dl>` : ''}
      ${r ? fuelLine(x, T, o) : ''}
      ${owed.length ? `<p class="warn"><b>${owed.length > 1 ? owed.length + ' charges' : 'One charge'} you must pay yourself.</b> Nobody stops you to collect ${owed.length > 1 ? 'them' : 'it'}.</p>` : ''}
      ${fees.length ? `<ul class="fees">${fees.map(feeRow).join('')}</ul>` : ''}
      ${f && f.drop ? `<ul class="fees"><li class="owed"><div><b>${esc(f.from.name)} drop-off, if someone drives you</b><strong>${gbp(f.drop[0])}</strong></div><p>${f.drop[1] ? `For up to ${f.drop[1]} minutes. ` : ''}${f.dropMidnight ? 'Pay online by midnight the next day. <mark>Penalty: up to £100.</mark>' : 'Not in the total above.'} Confirm with the airport.</p></li></ul>` : ''}
      ${t ? `<p class="tip"><b>Leave at ${clock(t.leave)}${Engine.dayKey(t.leave) !== Engine.dayKey(T.start) ? ' on ' + day(t.leave) : ''} instead</b>: ${[t.saveCost >= 0.5 ? 'save ' + gbp(t.saveCost) : t.saveCost <= -0.5 ? 'costs ' + gbp(-t.saveCost) + ' more' : '', t.saveSec > 120 ? 'about ' + dur(t.saveSec) + ' quicker' : t.saveSec < -120 ? 'about ' + dur(-t.saveSec) + ' slower' : ''].filter(Boolean).join(', ')}${t.live ? '' : ', based on usual rush hours'}.</p>` : ''}
      ${roads.length ? `<div class="works"><h4>Roadworks and traffic on this route</h4><ul>${roads.map(w => `<li>${esc(w)}</li>`).join('')}</ul></div>` : ''}
      ${x.kind === 'Train' && x.estimate && x.cost > 20 ? '<p class="small">This assumes an advance ticket. Buying on the day at busy times can cost several times more.</p>' : ''}
      <details class="where" data-map="${esc(x.id)}"${(openMaps[x.id] ?? (best && !$('go').disabled)) ? ' open' : ''}><summary>Map</summary><p class="small">${x.legs ? 'Each numbered pin is a place you get on. ' : ''}Tap A, then Next, to follow the journey. Tap the map first to move it.</p></details>
      ${f ? `<p class="small">Allow for travel insurance, seat and bag extras${T.a.cc !== T.b.cc ? ', and any visa or travel permit: <a href="https://www.gov.uk/foreign-travel-advice" target="_blank" rel="noopener">check entry rules</a>' : ''}.</p>` : ''}
      <footer>${r ? `<a class="btn" href="${gmaps(T, x)}" target="_blank" rel="noopener">Open in Google Maps</a>` : ''}${links.map(([k, u]) => `<a class="btn" href="${esc(u)}" target="_blank" rel="noopener">${esc(k)}</a>`).join('')}
      ${(x.estimate || real[x.id] !== undefined) && !r ? `<label class="real">Real total fare £<input type="number" inputmode="decimal" min="0" step="0.01" data-real="${esc(x.id)}" value="${real[x.id] ?? ''}" placeholder="${Math.round(x.cost - (f ? f.ground : 0))}"></label>` : ''}</footer></article>`;
  }
  function render() {
    const T = trip, o = opts(), xs = shownOptions = options(); if (!xs.length) { $('results').innerHTML = T.failed.length ? `<p class="warn">Could not reach: ${esc(T.failed.join(', '))}. Check your connection and search again.</p>` : ''; return; }
    const top = Math.max(...xs.map(x => x.score)) || 1, best = xs[0], drives = xs.filter(x => x.route), plain = drives.find(x => !x.route.avoids);
    const verdicts = plain ? drives.filter(x => x.route.avoids).map(x => { const c = x.cost - plain.cost, s = x.sec - plain.sec;
      return `Avoiding ${x.route.avoids} ${c < 0 ? 'saves ' + gbp(-c) : 'costs ' + gbp(c) + ' more in fuel and charges'} and takes ${Math.abs(s) < 60 ? 'the same time' : dur(Math.abs(s)) + (s > 0 ? ' longer' : ' less')}. ${x.score < plain.score ? 'Worth it' : 'Not worth it'} at £${o.timeValue} an hour.`; }) : [];
    $('results').innerHTML = `<section class="verdict"><h2>${esc(best.title)}: ${best.estimate ? 'about ' : ''}${gbp(best.cost)}, ${dur(best.sec)}</h2>
      <p>The best balance of money and time from ${esc(T.a.name)} to ${esc(T.b.name)}, ${day(T.start)} at ${clock(T.start)}.</p>${verdicts.map(v => `<p>${esc(v)}</p>`).join('')}
      <div class="bars" role="list">${xs.map(x => `<div role="listitem"><span>${esc(x.kind)}${x.route && x.route.avoids ? ' (detour)' : x.flight ? ' ' + x.flight.from.code : x.depart ? ' ' + x.depart : ''}</span><i><u style="width:${x.cost / top * 100}%"></u><s style="width:${(x.score - x.cost) / top * 100}%"></s></i><b>${gbp(Math.round(x.cost))} · ${dur(x.sec)}</b></div>`).join('')}</div>
      <p class="key"><u></u> money <s></s> your time, at £${o.timeValue} an hour</p></section>
      ${T.failed.length ? `<p class="warn">Could not reach: ${esc(T.failed.join(', '))}. Those options are missing or estimated.</p>` : ''}
      <div class="cards">${xs.map((x, i) => card(x, !i, T, o)).join('')}</div>
      ${drives.length && !drives.some(x => x.route.live) ? `<p class="small">Driving times use usual rush hours, not live traffic. Roadworks are shown for London only. For live jams, roadworks and closures everywhere, add a free TomTom key under “Car and preferences”, or open the route in Google Maps before you set off.</p>` : ''}
      <p class="small">Charges last checked ${new Date(CHECKED).toLocaleDateString('en-GB', { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' })}. “About” means an estimate, not a quote. Local tolls and emission zones outside Britain are not listed.</p>`;
    $('results').querySelectorAll('[data-map][open]').forEach(showMap);
  }
  $('results').addEventListener('change', e => { const id = e.target.dataset.real; if (id === undefined) return; if (e.target.value === '') delete real[id]; else real[id] = Math.max(0, +e.target.value); render(); });

  /* ---- the Android app calls this with its version, and the build number of a newer one if there is one ---- */
  window.farewiseApp = (version, newer) => { $('about').hidden = false; $('version').textContent = version; $('update').hidden = !newer; };

  /* ---- start ---- */
  $('when').value = nowUK();
  try { const s = JSON.parse(localStorage.getItem(KEY)); if (s) { FIELDS.forEach(i => { const e = $(i); if (s.f[i] !== undefined) e.type === 'checkbox' ? e.checked = s.f[i] : e.value = s.f[i]; }); for (const k of ['from', 'to']) if (s.place[k]) setPlace(k, s.place[k]); } } catch {}
  if ($('fuel').value !== 'electric') tankMpg(); fuelLabels(); $('valueOut').textContent = '£' + $('value').value + ' an hour';
}
