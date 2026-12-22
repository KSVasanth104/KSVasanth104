const test = require('node:test'), assert = require('node:assert/strict');
const E = require('../src/engine.js');
const car = { mpg: 40, fuelPence: 150, timeValue: 10, people: 1, accounts: false, dirty: false, ev: false, back: null };
const DART_N = [[51.44, 0.255], [51.455, 0.258], [51.475, 0.259], [51.49, 0.26]], DART_S = [...DART_N].reverse();
const BLACKWALL_N = [[51.49, 0.012], [51.5, 0.003], [51.512, -0.005], [51.52, -0.01]];
const CENTRAL = [[51.56, -0.12], [51.515, -0.12], [51.51, -0.12]];
const mk = (line, roads) => ({ km: 40, sec: 3600, live: true, line, hits: E.touch(line, roads) });
const run = (line, t, o = {}) => E.costDrive(mk(line), E.wall(t), { ...car, ...o });
const fee = (r, id) => r.fees.filter(f => f.id === id);

test('Dart Charge: day, night, account', () => {
  assert.equal(fee(run(DART_N, '2027-01-12T12:00'), 'dart')[0].cost, 3.5);
  assert.equal(fee(run(DART_S, '2027-01-12T12:00', { accounts: true }), 'dart')[0].cost, 2.8);
  assert.equal(fee(run(DART_N, '2027-01-12T23:00'), 'dart')[0].cost, 0);
});
test('Blackwall: peak only in the peak direction, off-peak only with Auto Pay', () => {
  const S = [...BLACKWALL_N].reverse(), acc = { accounts: true };
  assert.equal(fee(run(BLACKWALL_N, '2027-01-12T07:00', acc), 'blackwall')[0].cost, 4.2);
  assert.equal(fee(run(S, '2027-01-12T07:00', acc), 'blackwall')[0].cost, 1.55);
  assert.equal(fee(run(S, '2027-01-12T17:00', acc), 'blackwall')[0].cost, 4.2);
  assert.equal(fee(run(BLACKWALL_N, '2027-01-16T07:00', acc), 'blackwall')[0].cost, 1.55);
  assert.equal(fee(run(BLACKWALL_N, '2027-01-12T12:00'), 'blackwall')[0].cost, 4.2);
  assert.equal(fee(run(BLACKWALL_N, '2027-01-12T22:30'), 'blackwall')[0].cost, 0);
  assert.equal(fee(run(BLACKWALL_N, '2027-01-12T12:00'), 'dart').length, 0);
});
test('Roads that stay on the Greenwich Peninsula are not charged', () =>
  assert.equal(E.touch([[51.49, 0.012], [51.4985, 0.004], [51.503, 0.004]]).filter(h => h.c.id === 'blackwall').length, 0));
test('Congestion Charge: hours, weekend, Christmas closure, electric', () => {
  const c = (t, o) => fee(run(CENTRAL, t, o), 'cc')[0].cost;
  assert.equal(c('2027-01-12T10:00'), 18);
  assert.equal(c('2027-01-12T18:30'), 0);
  assert.equal(c('2027-01-16T09:30'), 0);
  assert.equal(c('2027-01-16T13:00'), 18);
  assert.equal(c('2026-12-24T10:00'), 18);
  assert.equal(c('2026-12-29T10:00'), 0);
  assert.equal(c('2027-01-01T13:00'), 0);
  assert.equal(c('2027-01-04T10:00'), 18);
  assert.equal(c('2027-01-12T10:00', { ev: true, accounts: true, miPerKwh: 3.5, elecPence: 27 }), 13.5);
});
test('Congestion Charge: entering before it starts but still driving inside when it does', () => {
  const r = mk(CENTRAL); r.hits.find(h => h.c.id === 'cc').out = 1; r.sec = 7200;
  assert.equal(fee(E.costDrive(r, E.wall('2027-01-12T05:30'), car), 'cc')[0].cost, 18);
});
test('Daily charges are paid once on a same-day return, crossings twice', () => {
  const back = E.wall('2027-01-12T15:00');
  assert.equal(fee(run(CENTRAL, '2027-01-12T10:00', { back }), 'cc').filter(f => f.cost).length, 1);
  assert.equal(fee(run(CENTRAL, '2027-01-12T10:00', { back: E.wall('2027-01-13T15:00') }), 'cc').filter(f => f.cost).length, 2);
  assert.equal(fee(run(DART_N, '2027-01-12T10:00', { back }), 'dart').length, 2);
});
test('ULEZ only for non-compliant cars', () => {
  assert.equal(fee(run(CENTRAL, '2027-01-12T10:00'), 'ulez').length, 0);
  assert.equal(fee(run(CENTRAL, '2027-01-12T03:00', { dirty: true }), 'ulez')[0].cost, 12.5);
});
test('Tamar Bridge charges eastbound only', () => {
  const W = [[50.408, -4.19], [50.408, -4.22]], Es = [...W].reverse();
  assert.equal(fee(run(W, '2027-01-12T10:00'), 'tamar').length, 0);
  assert.equal(fee(run(Es, '2027-01-12T10:00'), 'tamar')[0].cost, 3);
  assert.equal(fee(run(W, '2027-01-12T10:00', { back: E.wall('2027-01-12T16:00') }), 'tamar').length, 1);
});
test('M6 Toll by distance along it; driving across or beside it is free', () => {
  const { M6TOLL } = require('../src/geodata.js'), at = E.wall('2027-01-12T10:00'), cost = l => fee(E.costDrive(mk(l), at, car), 'm6toll').map(f => f.cost);
  assert.deepEqual(cost(M6TOLL), [11.6]); assert.deepEqual(cost(M6TOLL.slice(0, 45)), [6.7]);
  assert.deepEqual(cost([[52.6, -1.85], [52.6, -1.75]]), []); assert.deepEqual(cost(M6TOLL.map(([a, b]) => [a + 0.0015, b + 0.0015])), []);
});
test('The free M6 past Cannock is not billed as the M6 Toll', () => { // real M6 points, junctions 10 to 13
  const line = [[52.585, -2.01], [52.6, -2.02], [52.64, -2.057], [52.6664, -2.0687], [52.674, -2.0824], [52.6819, -2.0962], [52.7036, -2.1025], [52.7602, -2.104]];
  assert.equal(E.touch(line).filter(h => h.c.id === 'm6toll').length, 0);
});
test('Bank holidays', () => {
  const h = E.bankHolidays(2027).all;
  for (const d of ['2027-01-01', '2027-03-26', '2027-03-29', '2027-05-03', '2027-05-31', '2027-08-30', '2027-12-27', '2027-12-28']) assert.ok(h.has(d), d);
  assert.ok(E.bankHolidays(2026).all.has('2026-12-28'));
});
test('Fuel maths: 100 miles at 40 mpg and 150p is £17.05', () => assert.equal(E.money(E.fuel(160.9344, car)), 17.05));
test('Best departure dodges the peak tunnel price and never suggests the past', () => {
  const r = { ...mk(BLACKWALL_N), live: false };
  const b = E.bestDeparture(r, E.wall('2027-01-12T08:00'), { ...car, accounts: true }, E.wall('2027-01-12T08:00'));
  assert.ok(b.leave >= E.wall('2027-01-12T08:00') && b.saveCost > 2 && b.saveSec > 0);
});
test('Ranking follows the value of time, and never recommends a banned route', () => {
  const o = () => [{ n: 'coach', cost: 10, sec: 18000 }, { n: 'car', cost: 40, sec: 7200 }];
  assert.equal(E.rank(o(), 2)[0].n, 'coach'); assert.equal(E.rank(o(), 30)[0].n, 'car');
  const b = [{ n: 'banned', cost: 1, sec: 1, fees: [{ ban: true }] }, { n: 'ok', cost: 9, sec: 9 }];
  assert.equal(E.rank(b, 10)[0].n, 'ok');
});
test('Flights: London to Chennai uses MAA and a London airport', () => {
  const f = E.flights([51.5, -0.12], [13.08, 80.27], { ...car, bag: false });
  assert.ok(f.every(x => x.to.code === 'MAA')); assert.ok(['LHR', 'LGW', 'LTN', 'STN'].includes(f[0].from.code));
});
test('Decodes a polyline', () => assert.deepEqual(E.decode('_p~iF~ps|U_ulLnnqC_mqNvxq`@', 5), [[38.5, -120.2], [40.7, -120.95], [43.252, -126.453]]));
test('Every way off the island by car counts the sea crossing once', () => {
  const n = (l, id) => E.touch(l).filter(h => h.c.id === id).length;
  for (const l of [[[55.0, -1.45], [52.46, 4.55]], [[53.74, -0.3], [51.96, 4.1]], [[50.8, -1.1], [49.65, -1.6]], [[50.36, -4.15], [48.72, -3.97]], [[51.1, 1.13], [50.93, 1.8]]]) assert.equal(n(l, 'channel'), 1, String(l));
  for (const l of [[[53.31, -4.63], [53.35, -6.2]], [[54.97, -5.02], [54.64, -5.88]], [[51.7, -5.04], [52.25, -6.34]]]) assert.equal(n(l, 'irish'), 1, String(l));
  assert.equal(E.touch([[50.1, -5.5], [51.5, -0.1], [52.6, 1.7], [57.5, -4.2]]).filter(h => h.c.estimate).length, 0);
});
