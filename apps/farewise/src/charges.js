/* Every road charge the app knows about. Prices are for a private car, in pounds.
 * CHECKED is the date they were last checked: update it whenever you edit a price.
 * sure: true  = figure appeared on the operator's own site when checked
 * sure: false = only reported by third parties; the app tells the user to confirm it
 *
 * gate: a line drawn across the crossing, as [lat, lon] points. A route that cuts it uses the crossing.
 * zone: an area, as [lat, lon] points or {c: centre, r: km}.
 * names: road names that also prove the crossing was used. */
var CHECKED = '2026-12-22';

var CHARGES = [
  { id: 'dart', name: 'Dartford Crossing (Dart Charge)', kind: 'crossing', sure: true, remote: true,
    gate: [[51.4645, 0.240], [51.4645, 0.275]], names: /dartford (crossing|tunnel)|queen elizabeth ii bridge/i,
    hours: { all: [6, 22] }, price: 3.5, account: 2.8, accountName: 'Dart Charge pre-pay account',
    pay: 'by midnight the day after you cross', penalty: '£70 (£35 if paid within 14 days)',
    note: 'No barriers or booths. Free 10pm to 6am.',
    url: 'https://www.gov.uk/pay-dartford-crossing-charge' },

  { id: 'blackwall', name: 'Blackwall / Silvertown Tunnel', kind: 'crossing', sure: true, remote: true,
    gate: [[51.4960, -0.0075], [51.5035, -0.0050], [51.5075, 0.0010], [51.5055, 0.0085], [51.5005, 0.0130], [51.4965, 0.0220]],
    names: /(blackwall|silvertown) tunnel/i,
    hours: { all: [6, 22] }, holiday: 'xmasDay', price: 4.2, account: 1.55, accountName: 'TfL Auto Pay',
    peak: { price: 4.2, N: [6, 10], S: [16, 19] },
    pay: 'by midnight on the third day after', penalty: '£180 (£90 if paid within 14 days)',
    note: 'The cheaper off-peak price needs Auto Pay. Free 10pm to 6am.',
    url: 'https://tfl.gov.uk/modes/driving/silvertown-blackwall-tunnels-charge' },

  { id: 'cc', name: 'London Congestion Charge', kind: 'zone', daily: true, sure: true, remote: true,
    zone: [[51.5192, -0.1655], [51.5215, -0.1500], [51.5255, -0.1320], [51.5290, -0.1220], [51.5300, -0.1070],
      [51.5243, -0.0885], [51.5215, -0.0790], [51.5140, -0.0755], [51.5060, -0.0775], [51.4960, -0.0870],
      [51.4965, -0.1015], [51.4885, -0.1210], [51.4965, -0.1405], [51.5030, -0.1495], [51.5125, -0.1560]],
    hours: { weekday: [7, 18], weekend: [12, 18] }, holiday: 'xmasWeek',
    price: 18, ev: 13.5, evNeedsAccount: true, accountName: 'TfL Auto Pay',
    pay: 'by midnight the same day (£21 up to midnight on the third day after)', penalty: '£180 (£90 if paid within 14 days)',
    note: 'One charge covers the whole day.', url: 'https://tfl.gov.uk/modes/driving/congestion-charge' },

  { id: 'ulez', name: 'London ULEZ', kind: 'zone', daily: true, sure: true, remote: true, dirtyOnly: true,
    zone: 'LONDON', holiday: 'xmasDay', price: 12.5,
    pay: 'by midnight on the third day after', penalty: '£180 (£90 if paid within 14 days)',
    note: 'Runs 24 hours. Charging days are midnight to midnight.', url: 'https://tfl.gov.uk/modes/driving/ultra-low-emission-zone' },

  { id: 'bham', name: 'Birmingham Clean Air Zone', kind: 'zone', daily: true, sure: true, remote: true, dirtyOnly: true,
    zone: { c: [52.4800, -1.8990], r: 1.25 }, price: 8, pay: 'by 11:59pm on the sixth day after', penalty: '£120 (£60 if paid within 14 days)',
    note: 'Runs 24 hours, every day.', url: 'https://www.gov.uk/clean-air-zones' },

  { id: 'bristol', name: 'Bristol Clean Air Zone', kind: 'zone', daily: true, sure: true, remote: true, dirtyOnly: true,
    zone: { c: [51.4520, -2.5980], r: 0.9 }, price: 9, pay: 'by 11:59pm on the sixth day after', penalty: '£120 (£60 if paid within 14 days)',
    note: 'Runs 24 hours, every day.', url: 'https://www.gov.uk/clean-air-zones' },

  { id: 'glez', name: 'Glasgow Low Emission Zone', kind: 'ban', zone: { c: [55.8610, -4.2560], r: 0.75 }, dirtyOnly: true, sure: false, price: 0,
    penalty: 'from £60, doubling for repeats', note: 'You cannot pay to enter: non-compliant cars are simply fined.', url: 'https://www.lowemissionzones.scot' },
  { id: 'elez', name: 'Edinburgh Low Emission Zone', kind: 'ban', zone: { c: [55.9490, -3.1950], r: 0.8 }, dirtyOnly: true, sure: false, price: 0,
    penalty: 'from £60, doubling for repeats', note: 'You cannot pay to enter: non-compliant cars are simply fined.', url: 'https://www.lowemissionzones.scot' },
  { id: 'dlez', name: 'Dundee Low Emission Zone', kind: 'ban', zone: { c: [56.4610, -2.9710], r: 0.45 }, dirtyOnly: true, sure: false, price: 0,
    penalty: 'from £60, doubling for repeats', note: 'You cannot pay to enter: non-compliant cars are simply fined.', url: 'https://www.lowemissionzones.scot' },
  { id: 'alez', name: 'Aberdeen Low Emission Zone', kind: 'ban', zone: { c: [57.1470, -2.1010], r: 0.5 }, dirtyOnly: true, sure: false, price: 0,
    penalty: 'from £60, doubling for repeats', note: 'You cannot pay to enter: non-compliant cars are simply fined.', url: 'https://www.lowemissionzones.scot' },

  { id: 'merseygw', name: 'Mersey Gateway / Silver Jubilee Bridge', kind: 'crossing', sure: true, remote: true,
    gate: [[53.3420, -2.7560], [53.3463, -2.7380], [53.3500, -2.7140], [53.3560, -2.6980]], names: /mersey gateway|silver jubilee/i,
    price: 2.4, pay: 'by 11:59pm the day after', penalty: '£40 (£20 if paid within 14 days) plus the toll',
    note: 'No barriers or booths.', url: 'https://merseyflow.co.uk' },
  { id: 'merseytun', name: 'Mersey Tunnel (Queensway / Kingsway)', kind: 'crossing', sure: true,
    gate: [[53.3850, -2.9930], [53.4015, -3.0060], [53.4200, -3.0200], [53.4400, -3.0350]], names: /(queensway|kingsway) tunnel|mersey tunnel/i,
    price: 2.4, pay: 'at the barrier', note: '', url: 'https://www.merseytravel.gov.uk/tunnels' },
  { id: 'tyne', name: 'Tyne Tunnel', kind: 'crossing', sure: false, remote: true,
    gate: [[54.9840, -1.5050], [54.9880, -1.4870], [54.9930, -1.4700]], names: /tyne tunnel/i,
    price: 2.6, account: 2.34, accountName: 'Tyne Tunnels pre-paid account', pay: 'by midnight the day after', penalty: 'a fine on top of the toll',
    note: 'No barriers or booths.', url: 'https://www.tynetunnels.co.uk' },
  { id: 'humber', name: 'Humber Bridge', kind: 'crossing', sure: false,
    gate: [[53.7065, -0.4700], [53.7065, -0.4300]], names: /humber bridge/i, price: 1.5, pay: 'at the booth', note: '', url: 'https://www.humberbridge.co.uk' },
  { id: 'tamar', name: 'Tamar Bridge', kind: 'crossing', sure: false, only: 'E',
    gate: [[50.4000, -4.2033], [50.4160, -4.2033]], names: null, price: 3, pay: 'at the booth', note: 'Only charged when leaving Cornwall.', url: 'https://www.tamarcrossings.org.uk' },
  { id: 'itchen', name: 'Itchen Bridge, Southampton', kind: 'crossing', sure: false,
    gate: [[50.8940, -1.3855], [50.9005, -1.3855]], names: /itchen bridge/i, price: 1, pay: 'at the barrier', note: '', url: 'https://www.southampton.gov.uk' },
  { id: 'm6toll', name: 'M6 Toll', kind: 'road', sure: false, 
    bands: [[10, 6.7], [22, 9.1], [999, 11.6]], price: 11.6, pay: 'at the plaza', note: 'Priced by zones: this is judged from the distance you drive on it.', url: 'https://www.m6toll.co.uk/pricing/' },
  { id: 'channel', name: 'Channel crossing with a car', kind: 'crossing', sure: false, estimate: true,
    gate: [[48.0, -9.0], [49.45, -5.8], [49.95, -2.5], [50.4500, -0.6000], [50.6000, 0.6000], [51.0000, 1.4500], [51.2500, 2.0000], [52.2000, 2.9000], [54.0000, 3.0000], [62.0, 3.0]], names: /eurotunnel|le shuttle|channel tunnel/i,
    price: 130, pay: 'when you book', note: 'Ferry or LeShuttle. Varies a lot by date, so check the price before you decide.', url: 'https://www.directferries.co.uk' },
  { id: 'irish', name: 'Irish Sea ferry with a car', kind: 'crossing', sure: false, estimate: true,
    gate: [[51.0, -6.3], [52.2, -5.7], [53.3, -5.2], [54.3, -5.15], [54.85, -5.35], [55.25, -5.9]], names: null,
    price: 150, pay: 'when you book', note: 'Varies a lot by date, so check the price before you decide.', url: 'https://www.directferries.co.uk' }
];

/* What an airport charges a car to stop outside the terminal: [price, minutes].
 * Reported July 2026. Airports not listed here may still charge. */
var DROPOFF = { LGW: [10, 10], STN: [10, 15], LHR: [7, 10], LTN: [7, 10], BHX: [7, 10], GLA: [7, 0], ABZ: [7, 0], SOU: [7, 0], MAN: [5.5, 5] };
var DROPOFF_BY_MIDNIGHT = ['LHR', 'LGW', 'MAN', 'STN', 'LTN'];

if (typeof module !== 'undefined') module.exports = { CHECKED, CHARGES, DROPOFF, DROPOFF_BY_MIDNIGHT };
