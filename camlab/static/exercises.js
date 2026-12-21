// Logika latihan bodyweight: hitung repetisi + cek form dari 33 titik pose MediaPipe.
// Murni JS (tanpa DOM) supaya bisa dites dengan Node: node tests/test_exercises.mjs
//
// Titik pose (index MediaPipe): 11/12 bahu, 13/14 siku, 15/16 pergelangan,
// 23/24 pinggul, 25/26 lutut, 27/28 pergelangan kaki. Kiri = ganjil, kanan = genap.

export const LM = { shoulder: [11, 12], elbow: [13, 14], wrist: [15, 16], hip: [23, 24], knee: [25, 26], ankle: [27, 28] };

// Sudut di titik b (derajat), koordinat dinormalisasi; aspect = lebar/tinggi gambar.
export function angle(a, b, c, aspect = 1) {
  const abx = (a.x - b.x) * aspect, aby = a.y - b.y;
  const cbx = (c.x - b.x) * aspect, cby = c.y - b.y;
  const dot = abx * cbx + aby * cby;
  const n = Math.hypot(abx, aby) * Math.hypot(cbx, cby);
  if (!n) return 180;
  return (Math.acos(Math.max(-1, Math.min(1, dot / n))) * 180) / Math.PI;
}

// Sudut garis a->b terhadap garis vertikal (0 = tegak, 90 = mendatar).
export function fromVertical(a, b, aspect = 1) {
  const dx = Math.abs((b.x - a.x) * aspect), dy = Math.abs(b.y - a.y);
  return (Math.atan2(dx, dy) * 180) / Math.PI;
}

// Seberapa jauh pinggul keluar dari garis bahu->pergelangan kaki, relatif panjang badan.
// Positif = pinggul turun (melorot), negatif = pinggul terlalu naik. (y gambar ke bawah)
export function hipOffset(sh, hip, an, aspect = 1) {
  const len = Math.hypot((an.x - sh.x) * aspect, an.y - sh.y) || 1;
  const t = ((hip.x - sh.x) * aspect * (an.x - sh.x) * aspect + (hip.y - sh.y) * (an.y - sh.y)) / (len * len);
  const lineY = sh.y + t * (an.y - sh.y);
  return (hip.y - lineY) / len;
}

// Pilih sisi badan (kiri/kanan) yang paling jelas terlihat kamera.
export function pickSide(lm, names) {
  const vis = (i) => (lm[i] && lm[i].visibility != null ? lm[i].visibility : 1);
  let l = 0, r = 0;
  for (const n of names) { l += vis(LM[n][0]); r += vis(LM[n][1]); }
  const side = l >= r ? 0 : 1;
  const pts = {};
  let minVis = 1;
  for (const n of names) { const p = lm[LM[n][side]]; pts[n] = p; minVis = Math.min(minVis, vis(LM[n][side])); }
  return { side: side ? "kanan" : "kiri", pts, minVis };
}

export const EXERCISES = {
  squat: {
    name: "Squat", kind: "reps", parts: ["shoulder", "hip", "knee", "ankle"],
    metric: (p, a) => angle(p.hip, p.knee, p.ankle, a), metricName: "sudut lutut",
    down: 120, up: 160, // masuk fase bawah < down, rep dihitung saat kembali > up
    checks(p, a, s) {
      const f = [];
      if (s.min > 100) f.push("Turun lebih dalam (paha sejajar lantai)");
      if (s.lean > 50) f.push("Dada lebih tegak, jangan terlalu membungkuk");
      return f;
    },
    track(p, a, s) { s.lean = Math.max(s.lean || 0, fromVertical(p.hip, p.shoulder, a)); },
    tip: "Taruh kamera di SAMPING badan, seluruh badan kelihatan (kepala sampai kaki).",
  },
  pushup: {
    name: "Push-up", kind: "reps", parts: ["shoulder", "elbow", "wrist", "hip", "ankle"],
    metric: (p, a) => angle(p.shoulder, p.elbow, p.wrist, a), metricName: "sudut siku",
    down: 110, up: 150,
    pose: (p, a) => fromVertical(p.shoulder, p.ankle, a) > 50, // badan harus mendatar
    poseMsg: "Posisi push-up belum terlihat (badan harus mendatar)",
    checks(p, a, s) {
      const f = [];
      if (s.min > 95) f.push("Turun lebih dalam (siku ~90°)");
      if (s.sag > 0.07) f.push("Pinggul turun, kencangkan perut, badan lurus");
      if (s.sag < -0.09) f.push("Pinggul terlalu naik, badan lurus");
      return f;
    },
    track(p, a, s) {
      const o = hipOffset(p.shoulder, p.hip, p.ankle, a);
      if (s.sag == null || Math.abs(o) > Math.abs(s.sag)) s.sag = o;
    },
    tip: "Taruh kamera di SAMPING, setinggi lantai, kepala sampai kaki kelihatan.",
  },
  situp: {
    name: "Sit-up", kind: "reps", parts: ["shoulder", "hip", "knee"],
    metric: (p, a) => angle(p.shoulder, p.hip, p.knee, a), metricName: "sudut pinggul",
    // sit-up: sudut mengecil saat badan naik ke lutut; itu dihitung sebagai "fase bawah".
    down: 75, up: 110,
    checks(p, a, s) { return s.min > 65 ? ["Naik lebih tinggi, dada ke arah lutut"] : []; },
    tip: "Taruh kamera di SAMPING, lutut ditekuk.",
  },
  plank: {
    name: "Plank", kind: "hold", parts: ["shoulder", "hip", "ankle"],
    metric: (p, a) => angle(p.shoulder, p.hip, p.ankle, a), metricName: "garis badan",
    pose: (p, a) => fromVertical(p.shoulder, p.ankle, a) > 50,
    poseMsg: "Posisi plank belum terlihat (badan harus mendatar)",
    hold(p, a) {
      const o = hipOffset(p.shoulder, p.hip, p.ankle, a);
      if (o > 0.07) return { ok: false, msg: "Pinggul turun, kencangkan perut" };
      if (o < -0.09) return { ok: false, msg: "Pinggul terlalu naik" };
      return { ok: true, msg: "Bagus, tahan!" };
    },
    tip: "Taruh kamera di SAMPING, setinggi lantai.",
  },
};

const MIN_VIS = 0.5;
const MIN_REP_MS = 500;

export class Coach {
  constructor(key) { this.setExercise(key); }

  setExercise(key) {
    this.key = key;
    this.ex = EXERCISES[key];
    this.reset();
  }

  reset() {
    this.reps = 0; this.good = 0; this.phase = "up"; this.smooth = null;
    this.rep = null; this.lastFeedback = []; this.holdMs = 0; this.holdGoodMs = 0;
    this.lastT = null; this.startT = null; this.lastValue = null;
  }

  // lm = 33 titik pose (x,y 0..1, visibility), t = waktu ms, aspect = lebar/tinggi.
  // Hasil: { status, value, reps, good, phase, feedback, repDone?: {n, good, faults} }
  update(lm, t, aspect = 1) {
    const ex = this.ex;
    const dt = this.lastT == null ? 0 : Math.min(500, Math.max(0, t - this.lastT));
    this.lastT = t;
    if (!lm) return this._out("nobody", "Tidak ada orang terdeteksi");
    const { pts, minVis, side } = pickSide(lm, ex.parts);
    this.side = side;
    if (minVis < MIN_VIS) return this._out("partial", "Badan belum kelihatan penuh, mundur sedikit / kamera dari samping");
    if (ex.pose && !ex.pose(pts, aspect)) return this._out("pose", ex.poseMsg);
    if (this.startT == null) this.startT = t;

    const raw = ex.metric(pts, aspect);
    this.smooth = this.smooth == null ? raw : this.smooth * 0.5 + raw * 0.5;
    const v = this.smooth;
    this.lastValue = v;

    if (ex.kind === "hold") {
      const h = ex.hold(pts, aspect);
      this.holdMs += dt;
      if (h.ok) this.holdGoodMs += dt;
      this.lastFeedback = [h.msg];
      return this._out(h.ok ? "good" : "fault", null);
    }

    const inBottom = v < ex.down, atTop = v > ex.up;
    let repDone = null;
    if (this.phase === "up" && inBottom) {
      this.phase = "down";
      this.rep = { start: t, min: v };
    } else if (this.phase === "down") {
      this.rep.min = Math.min(this.rep.min, v);
      if (ex.track) ex.track(pts, aspect, this.rep);
      if (atTop) {
        this.phase = "up";
        if (t - this.rep.start >= MIN_REP_MS) {
          const faults = ex.checks(pts, aspect, this.rep);
          this.reps += 1;
          if (!faults.length) this.good += 1;
          this.lastFeedback = faults.length ? faults : ["Bagus!"];
          repDone = { n: this.reps, good: !faults.length, faults, min: Math.round(this.rep.min) };
        }
        this.rep = null;
      }
    }
    return this._out("tracking", null, repDone);
  }

  _out(status, msg, repDone = null) {
    return {
      status, message: msg, value: this.lastValue == null ? null : Math.round(this.lastValue),
      reps: this.reps, good: this.good, phase: this.phase, feedback: this.lastFeedback,
      holdS: this.holdMs / 1000, holdGoodS: this.holdGoodMs / 1000, side: this.side, repDone,
    };
  }

  summary() {
    const ex = this.ex;
    if (ex.kind === "hold") return `${ex.name}: tahan ${Math.round(this.holdMs / 1000)} dtk (form bagus ${Math.round(this.holdGoodMs / 1000)} dtk)`;
    return `${ex.name}: ${this.reps} repetisi (bagus ${this.good})`;
  }
}
