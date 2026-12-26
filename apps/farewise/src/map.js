/* The map on each option: the route, and numbered pins that hold the step-by-step details. Uses Leaflet and OpenStreetMap. */
var RouteMap = (() => {
  const kept = {}; // option id -> {el, map, layer}: kept so a map survives the page being redrawn
  const COLOUR = { start: '#00603a', end: '#b3131b', step: '#12304f', charge: '#ffd200', works: '#e8590c', fuel: '#6a3fb5' };
  function text(pin, i, marks) {
    const d = document.createElement('div'), b = document.createElement('b'), p = document.createElement('div'), nav = document.createElement('div');
    b.textContent = pin.title; p.textContent = pin.text || ''; nav.className = 'nav';
    for (const [word, to] of [['Back', i - 1], ['Next', i + 1]]) {
      const k = document.createElement('button'); k.type = 'button'; k.textContent = word; k.disabled = to < 0 || to >= marks.length;
      k.onclick = () => marks[to].openPopup(); nav.append(k);
    }
    d.append(b, p, nav); return d;
  }

  /* option: {lines: [{pts, dash}], pins: [{at, kind, label, title, text}]} */
  function draw(m, data) {
    m.layer.clearLayers();
    for (const l of data.lines) if (l.pts.length > 1) L.polyline(l.pts, { color: '#0a5cff', weight: l.dash ? 4 : 6, opacity: 0.8, dashArray: l.dash ? '2 9' : null, interactive: false }).addTo(m.layer);
    const marks = []; // in travelling order, so Back and Next walk through the journey
    data.pins.forEach((p, i) => {
      const s = document.createElement('span'); s.textContent = p.label; s.style.background = COLOUR[p.kind]; if (p.kind === 'charge') s.style.color = '#10201a';
      marks.push(L.marker(p.at, { icon: L.divIcon({ className: 'pin', html: s, iconSize: [30, 30], iconAnchor: [15, 34], popupAnchor: [0, -30] }), title: p.title, alt: p.title, riseOnHover: true, zIndexOffset: { charge: 9000, start: 6000, end: 6000, step: 3000 }[p.kind] || 0 })
        .bindPopup(() => text(p, i, marks), { minWidth: 170, maxWidth: 240, autoPanPadding: [16, 16] }).addTo(m.layer));
      marks[i].getElement().setAttribute('aria-label', p.title); // otherwise a screen reader only says "A"
    });
  }
  function show(box, id, data) {
    let m = kept[id];
    if (!m) {
      const el = document.createElement('div'); el.className = 'map'; box.append(el);
      const map = L.map(el, { preferCanvas: true, scrollWheelZoom: false, dragging: !matchMedia('(pointer: coarse)').matches });
      map.attributionControl.setPrefix(false);
      L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '© <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a>' }).addTo(map);
      map.on('click', () => map.dragging.enable()); // until then a finger scrolls the page, not the map
      m = kept[id] = { el, map, layer: L.layerGroup().addTo(map) };
      map.fitBounds(L.latLngBounds([...data.lines.flatMap(l => l.pts), ...data.pins.map(p => p.at)]), { padding: [34, 38], maxZoom: 16 });
      m.sig = '';
    } else { box.append(m.el); m.map.invalidateSize(); }
    const sig = JSON.stringify(data.pins) + data.lines.map(l => l.pts.length);
    if (sig !== m.sig) { m.sig = sig; draw(m, data); }
  }
  function clear() { for (const id in kept) { kept[id].map.remove(); delete kept[id]; } }
  return { show, clear };
})();
