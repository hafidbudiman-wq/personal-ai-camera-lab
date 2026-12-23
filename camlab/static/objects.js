// Logika Deteksi Benda tanpa DOM: nama Indonesia, hitung jumlah, dan kapan benda dianggap muncul / hilang.
export const NAMES = {
  person: "orang", bicycle: "sepeda", car: "mobil", motorcycle: "motor", airplane: "pesawat", bus: "bus", train: "kereta",
  truck: "truk", boat: "perahu", "traffic light": "lampu lalu lintas", "fire hydrant": "hidran", "stop sign": "rambu stop",
  "parking meter": "meteran parkir", bench: "bangku", bird: "burung", cat: "kucing", dog: "anjing", horse: "kuda",
  sheep: "domba", cow: "sapi", elephant: "gajah", bear: "beruang", zebra: "zebra", giraffe: "jerapah", backpack: "ransel",
  umbrella: "payung", handbag: "tas tangan", tie: "dasi", suitcase: "koper", frisbee: "frisbee", skis: "ski",
  snowboard: "papan salju", "sports ball": "bola", kite: "layang-layang", "baseball bat": "tongkat bisbol",
  "baseball glove": "sarung bisbol", skateboard: "skateboard", surfboard: "papan selancar", "tennis racket": "raket",
  bottle: "botol", "wine glass": "gelas anggur", cup: "cangkir", fork: "garpu", knife: "pisau", spoon: "sendok",
  bowl: "mangkuk", banana: "pisang", apple: "apel", sandwich: "roti isi", orange: "jeruk", broccoli: "brokoli",
  carrot: "wortel", "hot dog": "hot dog", pizza: "pizza", donut: "donat", cake: "kue", chair: "kursi", couch: "sofa",
  "potted plant": "tanaman pot", bed: "kasur", "dining table": "meja", toilet: "toilet", tv: "TV", laptop: "laptop",
  mouse: "mouse", remote: "remote", keyboard: "keyboard", "cell phone": "HP", microwave: "microwave", oven: "oven",
  toaster: "pemanggang roti", sink: "wastafel", refrigerator: "kulkas", book: "buku", clock: "jam", vase: "vas",
  scissors: "gunting", "teddy bear": "boneka beruang", "hair drier": "pengering rambut", toothbrush: "sikat gigi",
};
export const VEHICLES = ["bicycle", "car", "motorcycle", "bus", "truck"];
export const ANIMALS = ["bird", "cat", "dog", "horse", "sheep", "cow"];
export const FILTERS = { all: null, person: ["person"], vehicle: VEHICLES, animal: ANIMALS };

export function count(labels) {
  const c = new Map();
  for (const l of labels) c.set(l, (c.get(l) || 0) + 1);
  return [...c].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));
}

/** Tebakan ragu yang kotaknya menutupi hampir seluruh gambar biasanya salah (jendela, dinding). */
export function plausible(box, score, width, height) {
  return score >= 0.6 || (box.width * box.height) / (width * height) < 0.85;
}

/** Benda "muncul" setelah terlihat di 3 frame berturut-turut dan "hilang" setelah 3 dtk tidak terlihat (anti kedip). */
export class Presence {
  constructor(minHits = 3, goneMs = 3000) { this.minHits = minHits; this.goneMs = goneMs; this.seen = new Map(); }

  update(labels, now) {
    const current = new Set(labels), appeared = [], gone = [];
    for (const l of current) {
      const s = this.seen.get(l) || { hits: 0, on: false };
      s.hits++; s.last = now;
      if (!s.on && s.hits >= this.minHits) { s.on = true; appeared.push(l); }
      this.seen.set(l, s);
    }
    for (const [l, s] of this.seen) {
      if (current.has(l)) continue;
      if (!s.on) this.seen.delete(l);
      else if (now - s.last > this.goneMs) { this.seen.delete(l); gone.push(l); }
    }
    return { appeared, gone };
  }
}
