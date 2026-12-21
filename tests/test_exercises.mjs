// Tes logika hitung repetisi (tanpa browser):  node tests/test_exercises.mjs
import assert from "node:assert/strict";
import { Coach, angle } from "../camlab/static/exercises.js";

const P = (x, y, visibility = 0.99) => ({ x, y, visibility });

// 33 titik pose; hanya sisi kiri yang diisi jelas, sisi kanan samar.
function body(pts) {
  const lm = Array.from({ length: 33 }, () => P(0.5, 0.5, 0.1));
  for (const [i, p] of Object.entries(pts)) lm[i] = p;
  return lm;
}

// Squat dari samping: lutut ditekuk dengan sudut `knee` derajat (180 = berdiri).
function squat(knee, lean = 10) {
  const ankle = P(0.5, 0.9), kneeP = P(0.5, 0.7);
  const th = ((180 - knee) * Math.PI) / 180; // paha berputar dari vertikal
  const hip = P(kneeP.x - 0.2 * Math.sin(th), kneeP.y - 0.2 * Math.cos(th));
  const l = (lean * Math.PI) / 180;
  const sh = P(hip.x + 0.25 * Math.sin(l), hip.y - 0.25 * Math.cos(l));
  return body({ 11: sh, 13: P(sh.x + 0.1, sh.y + 0.1), 15: P(sh.x + 0.2, sh.y + 0.1), 23: hip, 25: kneeP, 27: ankle });
}

// Push-up dari samping: badan mendatar, siku `elbow` derajat, pinggul turun `sag` (0 = lurus).
function pushup(elbow, sag = 0) {
  const sh = P(0.3, 0.5), ankle = P(0.9, 0.6);
  const hip = P(0.6, 0.55 + sag);
  const wrist = P(0.3, 0.8);
  // siku di antara bahu & pergelangan, digeser ke samping supaya sudutnya = elbow
  const half = 0.15, off = half / Math.tan((elbow * Math.PI) / 360);
  const el = P(0.3 + off, 0.65);
  return body({ 11: sh, 13: el, 15: wrist, 23: hip, 27: ankle });
}

function run(coach, frames, start = 0, step = 100) {
  let t = start, out = null;
  const reps = [];
  for (const lm of frames) { out = coach.update(lm, t, 1); if (out.repDone) reps.push(out.repDone); t += step; }
  return { out, reps };
}
const cycle = (make, top, bottom, n = 6) => {
  const f = [];
  for (let i = 0; i <= n; i++) f.push(make(top + ((bottom - top) * i) / n));
  for (let i = n; i >= 0; i--) f.push(make(top + ((bottom - top) * i) / n));
  return f;
};

// sanity: geometri sintetis menghasilkan sudut yang diminta
{
  const lm = squat(90);
  assert.ok(Math.abs(angle(lm[23], lm[25], lm[27]) - 90) < 1);
}

// 1) 3 squat dalam -> 3 repetisi bagus
{
  const c = new Coach("squat");
  const { out, reps } = run(c, [].concat(cycle(squat, 175, 85), cycle(squat, 175, 85), cycle(squat, 175, 85)));
  assert.equal(out.reps, 3);
  assert.equal(out.good, 3);
  assert.equal(reps.length, 3);
}

// 2) squat dangkal (cuma 105°) -> dihitung, tapi dikoreksi "lebih dalam"
{
  const c = new Coach("squat");
  const { out, reps } = run(c, cycle(squat, 175, 105));
  assert.equal(out.reps, 1);
  assert.equal(out.good, 0);
  assert.match(reps[0].faults.join(), /lebih dalam/);
}

// 3) goyang kecil di posisi atas tidak dihitung
{
  const c = new Coach("squat");
  const { out } = run(c, cycle(squat, 175, 140));
  assert.equal(out.reps, 0);
}

// 4) gerakan terlalu cepat (< 0,5 dtk) dianggap noise
{
  const c = new Coach("squat");
  const { out } = run(c, cycle(squat, 175, 85, 1), 0, 100);
  assert.equal(out.reps, 0);
}

// 5) badan tidak kelihatan penuh -> pesan, tidak menghitung
{
  const c = new Coach("squat");
  const lm = squat(90);
  lm[27] = P(0.5, 0.9, 0.1);
  const out = c.update(lm, 0, 1);
  assert.equal(out.status, "partial");
  assert.equal(c.update(null, 100, 1).status, "nobody");
}

// 6) push-up lurus -> bagus; pinggul melorot -> koreksi
{
  const c = new Coach("pushup");
  let r = run(c, cycle((e) => pushup(e), 170, 80));
  assert.equal(r.out.reps, 1);
  assert.equal(r.out.good, 1, JSON.stringify(r.reps));
  r = run(c, cycle((e) => pushup(e, 0.08), 170, 80), 10000);
  assert.equal(r.out.reps, 2);
  assert.match(r.reps[0].faults.join(), /Pinggul turun/);
}

// 7) push-up: posisi berdiri ditolak
{
  const c = new Coach("pushup");
  assert.equal(c.update(squat(175), 0, 1).status, "pose");
}

// 8) plank: lurus dihitung waktu bagus, melorot tidak
{
  const c = new Coach("plank");
  let t = 0;
  for (let i = 0; i < 31; i++, t += 100) c.update(pushup(170), t, 1);
  for (let i = 0; i < 20; i++, t += 100) c.update(pushup(170, 0.1), t, 1);
  const out = c.update(pushup(170, 0.1), t, 1);
  assert.ok(Math.abs(out.holdGoodS - 3.0) < 0.15, out.holdGoodS);
  assert.ok(out.holdS > 5);
  assert.match(out.feedback[0], /Pinggul turun/);
}

console.log("test_exercises: semua OK");
