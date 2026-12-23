// Dipakai halaman Analisa dan Deteksi: ambil frame dari HP kamera, muat model MediaPipe, suara, log.
export const $ = (id) => document.getElementById(id);
const VENDOR = "/static/vendor/mediapipe";
let voiceOn = true;
if (new URLSearchParams(location.search).has("embed")) document.body.classList.add("embed");

export function setText(id, text, cls) { const el = $(id); el.textContent = text; el.className = cls || ""; }
export function banner(text, cls) { const b = $("banner"); b.textContent = text || ""; b.className = "banner" + (text ? " show " + cls : ""); }
function sleep(ms) { return new Promise((r) => setTimeout(r, ms)); }

export function clientEvent(kind, detail) {
  fetch("/api/client-event", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ kind, detail }), keepalive: true,
  }).catch(() => {});
}

export function say(text) {
  if (!voiceOn || !text) return;
  if (window.CamLabApp) { window.CamLabApp.say(text); return; } // WebView di APK tidak punya speechSynthesis
  if (!("speechSynthesis" in window)) return;
  const u = new SpeechSynthesisUtterance(text);
  u.lang = "id-ID";
  u.rate = 1.1;
  speechSynthesis.cancel();
  speechSynthesis.speak(u);
}

export function voiceButton(on) {
  voiceOn = on;
  const show = () => { $("voice").textContent = "🔊 Suara: " + (voiceOn ? "ON" : "OFF"); };
  show();
  $("voice").addEventListener("click", () => { voiceOn = !voiceOn; show(); say("Suara aktif"); });
}

export function showDevice() {
  fetch("/api/status", { cache: "no-store" }).then((r) => r.json())
    .then((st) => { $("device").textContent = `kamera: ${st.device} · v${st.version}`; }).catch(() => {});
}

/** Muat satu task MediaPipe; mencoba tiap delegate berurutan. Mengembalikan { task, vision }. */
export async function loadTask(className, modelFile, label, delegates, options) {
  let vision;
  try {
    vision = await import(`${VENDOR}/vision_bundle.mjs`);
  } catch (err) {
    setText("a-engine", "model belum diunduh", "bad");
    banner("Model AI belum ada di HP kamera. Di Termux HP kamera jalankan: bash bin/fetch-models.sh", "bad");
    throw err;
  }
  const fileset = await vision.FilesetResolver.forVisionTasks(VENDOR);
  for (const delegate of delegates) {
    try {
      const task = await vision[className].createFromOptions(fileset, {
        baseOptions: { modelAssetPath: `${VENDOR}/${modelFile}`, delegate }, runningMode: "VIDEO", ...options,
      });
      setText("a-engine", `${label} · ${delegate}`, "ok");
      return { task, vision, delegate };
    } catch (err) {
      console.warn("delegate gagal", delegate, err);
    }
  }
  setText("a-engine", "gagal memuat model", "bad");
  throw new Error(`${className} gagal dibuat`);
}

let lastTs = 0, analysed = [];

/** Gambar frame ke canvas, lalu jalankan detect(bitmap, timestamp); mencatat FPS dan waktu deteksi. */
export async function runOnFrame(blob, view, detect) {
  const bmp = await createImageBitmap(blob);
  try {
    if (view.width !== bmp.width || view.height !== bmp.height) { view.width = bmp.width; view.height = bmp.height; }
    view.getContext("2d").drawImage(bmp, 0, 0);
    if (!detect) return null;
    lastTs = Math.max(performance.now(), lastTs + 1);
    const t0 = performance.now();
    const res = detect(bmp, lastTs);
    setText("a-ms", `${Math.round(performance.now() - t0)} ms`);
    analysed.push(Date.now());
    analysed = analysed.filter((t) => Date.now() - t < 5000);
    setText("a-fps", (analysed.length / 5).toFixed(1));
    return res;
  } finally {
    bmp.close();
  }
}

export function showAge(ageMs) {
  setText("a-age", `${(ageMs / 1000).toFixed(1)} dtk`, ageMs < 1500 ? "ok" : ageMs < 5000 ? "warn" : "bad");
}

/** Long-poll frame terbaru selamanya; onFrame(blob, umurMs). */
export async function frameLoop(onFrame) {
  let lastSeq = 0, failures = 0;
  for (;;) {
    try {
      const res = await fetch(`/api/frame?after=${lastSeq}&wait=2`, { cache: "no-store" });
      if (res.status === 401) { setText("conn", "401 — buka link dengan ?token=", "bad"); await sleep(5000); continue; }
      failures = 0;
      setText("conn", "terhubung", "ok");
      if (res.status === 200) {
        lastSeq = Number(res.headers.get("X-Server-Seq"));
        const age = Number(res.headers.get("X-Age-Ms"));
        banner(age > 5000 ? `Frame basi ${Math.round(age / 1000)} dtk — kamera di HP kamera berhenti?` : "", "bad");
        await onFrame(await res.blob(), age);
      } else {
        banner("Belum ada frame baru. Nyalakan kamera di HP kamera.", "warn");
      }
    } catch (err) {
      console.error(err);
      failures++;
      setText("conn", `server tidak terjangkau (percobaan ${failures})`, "bad");
      await sleep(Math.min(10000, 500 * failures));
    }
  }
}
