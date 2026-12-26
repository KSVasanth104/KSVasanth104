/* Free public services, called straight from the browser. Each one can fail without breaking the rest. */
var Api = (() => {
  async function get(url, ms = 20000, body) {
    const c = new AbortController(), t = setTimeout(() => c.abort(), ms);
    try { const r = await fetch(url, { signal: c.signal, ...(body && { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }) }); if (!r.ok) throw new Error('HTTP ' + r.status); return await r.json(); }
    finally { clearTimeout(t); }
  }
  /* Places: Photon (OpenStreetMap) */
  async function places(q) {
    const url = 'https://photon.komoot.io/api/?limit=6&lang=en&lat=52.5&lon=-1.5&location_bias_scale=0.6&q=' + encodeURIComponent(q);
    const j = await get(url, 8000).catch(() => new Promise(r => setTimeout(r, 900)).then(() => get(url, 8000))); // it briefly refuses rapid requests
    return j.features.map(f => {
      const p = f.properties, street = [p.housenumber, p.street].filter(Boolean).join(' ');
      return { name: p.name || street || p.postcode, detail: [...new Set([p.name ? street : '', p.district, p.city, p.county, p.postcode, p.country])].filter(x => x && x !== p.name).join(', '),
        cc: p.countrycode || '', at: [f.geometry.coordinates[1], f.geometry.coordinates[0]] };
    });
  }
  /* Backup for when Photon is down. Nominatim forbids search-as-you-type, so only call this when Compare is pressed. */
  async function find(q) {
    try { const r = await places(q); if (r.length) return r; } catch {}
    const j = await get('https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=1&accept-language=en&limit=1&q=' + encodeURIComponent(q), 10000);
    return j.map(x => { const parts = x.display_name.split(', '); return { name: x.name || parts[0], detail: parts.filter(p => p !== x.name).slice(-3).join(', '), cc: (x.address?.country_code || '').toUpperCase(), at: [+x.lat, +x.lon] }; });
  }
  /* Driving: Valhalla on the FOSSGIS server, OSRM if that fails */
  const inGB = p => p[0] > 49.8 && p[1] < 1.77 && !(p[0] < 51.05 && p[1] > 1.5);
  function roadsFrom(line, steps) { // steps: {name, km, i}
    const out = []; let n = Math.max(1, line.length - 1);
    for (const s of steps) if (s.name) { const at = line[Math.min(s.i, n)], q = line[Math.min(s.i + 5, n)]; out.push({ name: s.name, km: s.km, at, frac: s.i / n, ns: q[0] > at[0] ? 'N' : 'S', ew: q[1] > at[1] ? 'E' : 'W' }); }
    return out;
  }
  function fromValhalla(trip) {
    const line = [], steps = []; let tollKmAbroad = 0;
    for (const l of trip.legs) {
      const pts = Engine.decode(l.shape), off = line.length; line.push(...pts);
      for (const m of l.maneuvers) {
        steps.push({ name: [...(m.street_names || []), ...(m.begin_street_names || [])].join(' / '), km: m.length, i: off + m.begin_shape_index });
        if (m.toll && !inGB(pts[m.begin_shape_index])) tollKmAbroad += m.length;
      }
    }
    return finish({ line, steps, km: trip.summary.length, sec: trip.summary.time, ferry: !!trip.summary.has_ferry, tollKmAbroad });
  }
  function finish(r) {
    const roads = roadsFrom(r.line, r.steps || []);
    const by = {}; roads.forEach(x => { const k = x.name.split(' / ').find(n => /^[AM]\d/.test(n)) || x.name.split(' / ')[0]; if (!/^E \d/.test(k)) by[k] = (by[k] || 0) + x.km; });
    r.via = Object.entries(by).sort((a, b) => b[1] - a[1]).slice(0, 3).filter(x => x[1] > r.km * 0.06).map(x => x[0]);
    r.hits = Engine.touch(r.line, roads);
    return r;
  }
  async function valhalla(a, b, avoid = [], alternates = 2) {
    const q = { locations: [a, b].map(p => ({ lat: p[0], lon: p[1] })), costing: 'auto', units: 'kilometers', alternates };
    if (avoid.length) { q.exclude_polygons = avoid.map(p => Engine.block(p)); q.alternates = 0; }
    const j = await get('https://valhalla1.openstreetmap.de/route?json=' + encodeURIComponent(JSON.stringify(q)), 25000);
    return [j.trip, ...(j.alternates || []).map(x => x.trip)].map(fromValhalla);
  }
  async function osrm(a, b) {
    const j = await get(`https://router.project-osrm.org/route/v1/driving/${a[1]},${a[0]};${b[1]},${b[0]}?alternatives=2&overview=full&geometries=polyline6&steps=true`, 25000);
    return j.routes.map(r => {
      const line = Engine.decode(r.geometry), steps = []; let run = 0;
      for (const l of r.legs) for (const s of l.steps) { steps.push({ name: [s.ref, s.name].filter(Boolean).join(' / '), km: s.distance / 1000, i: Math.round(run / r.distance * (line.length - 1)) }); run += s.distance; }
      return finish({ line, steps, km: r.distance / 1000, sec: r.duration, tollKmAbroad: 0 });
    });
  }
  /* Optional: live traffic, roadworks and closures with a free TomTom key */
  async function tomtom(a, b, start, key, avoid = []) {
    const corner = ([longitude, latitude]) => ({ latitude, longitude });
    const body = avoid.length ? { avoidAreas: { rectangles: avoid.map(p => { const q = Engine.block(p); return { southWestCorner: corner(q[0]), northEastCorner: corner(q[2]) }; }) } } : undefined;
    const at = start - Date.now() > 6e5 ? '&departAt=' + encodeURIComponent(new Date(start).toISOString()) : '';
    const j = await get(`https://api.tomtom.com/routing/1/calculateRoute/${a.join(',')}:${b.join(',')}/json?key=${encodeURIComponent(key)}&traffic=true&maxAlternatives=${avoid.length ? 0 : 2}&sectionType=traffic&computeTravelTimeFor=all${at}`, 25000, body);
    return j.routes.map(r => {
      const line = r.legs.flatMap(l => l.points.map(p => [p.latitude, p.longitude])), s = r.summary;
      const jams = (r.sections || []).filter(x => x.sectionType === 'TRAFFIC' && (x.delayInSeconds > 60 || /ROAD_(WORK|CLOSURE)/.test(x.simpleCategory)))
        .map(x => ({ text: { ROAD_WORK: 'Roadworks', ROAD_CLOSURE: 'Road closed', JAM: 'Traffic jam' }[x.simpleCategory] || 'Delay', delay: x.delayInSeconds || 0, at: line[x.startPointIndex] }));
      return finish({ line, km: s.lengthInMeters / 1000, sec: s.travelTimeInSeconds, live: true, delay: s.trafficDelayInSeconds, jams, via: [], tollKmAbroad: 0 });
    });
  }
  /* London roadworks and closures: TfL, no key */
  async function tflWorks() {
    const j = await get('https://api.tfl.gov.uk/Road/all/Disruption?stripContent=false', 15000);
    return j.filter(d => d.point && d.status !== 'Cleared').map(d => { const [lon, lat] = JSON.parse(d.point);
      return { at: [lat, lon], what: d.category || 'Disruption', severity: d.severity || '', text: d.comments || [d.location, d.currentUpdate].filter(Boolean).join(': '), minor: /minimal|no impact/i.test(d.severity), from: Date.parse(d.startDateTime) || 0, to: Date.parse(d.endDateTime) || Infinity }; })
      .filter(d => !isNaN(d.at[0]));
  }
  const shape = l => { try { return JSON.parse(l.path.lineString); } catch { return []; } };
  /* London public transport with fares: TfL */
  async function tflJourney(a, b, t) {
    const s = new Date(t).toISOString();
    const j = await get(`https://api.tfl.gov.uk/Journey/JourneyResults/${a.join(',')}/to/${b.join(',')}?date=${s.slice(0, 10).replace(/-/g, '')}&time=${s.slice(11, 16).replace(':', '')}`, 20000);
    return (j.journeys || []).map(x => ({ sec: x.duration * 60, fare: x.fare ? x.fare.totalCost / 100 : null,
      legs: x.legs.map(l => ({ mode: l.mode.name, text: l.instruction.summary, walk: l.mode.name === 'walking', from: l.departurePoint.commonName, to: l.arrivalPoint.commonName, at: [l.departurePoint.lat, l.departurePoint.lon], end: [l.arrivalPoint.lat, l.arrivalPoint.lon], leave: (l.departureTime || '').slice(11, 16), arrive: (l.arrivalTime || '').slice(11, 16), pts: shape(l) })), start: x.startDateTime, end: x.arrivalDateTime }));
  }
  const hm = s => new Date(s).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: 'Europe/London' });
  /* Trains, coaches and buses across Britain and Europe: Transitous. `instant` is a real moment. */
  async function transit(a, b, instant, modes) {
    const j = await get(`https://api.transitous.org/api/v5/plan?fromPlace=${a.join(',')}&toPlace=${b.join(',')}&time=${encodeURIComponent(instant.toISOString())}&numItineraries=4${modes ? '&transitModes=' + modes : ''}`, 30000);
    return (j.itineraries || []).map(i => ({ start: i.startTime, end: i.endTime, sec: i.duration, changes: i.transfers,
      legs: i.legs.map(l => ({ mode: l.mode, agency: l.agencyName || '', km: l.from && l.to ? Engine.km([l.from.lat, l.from.lon], [l.to.lat, l.to.lon]) : 0,
        text: l.mode === 'WALK' ? `Walk ${Math.round(l.duration / 60)} min` : `${l.agencyName || l.mode} ${l.displayName || l.routeShortName || ''}: ${l.from.name} to ${l.to.name}`, walk: l.mode === 'WALK', from: l.from.name, to: l.to.name, platform: l.from.track || '',
        at: [l.from.lat, l.from.lon], end: [l.to.lat, l.to.lon], leave: hm(l.startTime), arrive: hm(l.endTime), pts: l.legGeometry && l.legGeometry.points ? Engine.decode(l.legGeometry.points, l.legGeometry.precision || 6) : [] })) }));
  }
  return { places, find, valhalla, osrm, tomtom, tflWorks, tflJourney, transit, fromValhalla };
})();
if (typeof module !== 'undefined') module.exports = Api;
