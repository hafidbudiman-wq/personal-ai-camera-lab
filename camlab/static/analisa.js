// Halaman Analisa: ambil frame terbaru dari HP kamera, deteksi pose (MediaPipe, lokal di browser),
// hitung repetisi + koreksi form. Bisa dibuka di HP lain lewat Tailscale (tidak butuh kamera sendiri).
import { Coach, EXERCISES, LM } from "/static/exercises.js";

const $ = (id) => document.getElementById(id);
const view = $("view"), vctx = view.getContext("2d");
const VENDOR = "/static/vendor/mediapipe";

let landmarker = null, connections = [], lastSeq = 0, lastTs = 0, failures = 0;
let analysed = [], voiceOn = true, lastSpoken = "";
const coach = new Coach($("exercise").value);

function setText(id, text, cls) { const el = $(id); el.textContent = text; el.className = cls || ""; }
function banner(text, cls) { const b = $("banner"); b.textContent = text || ""; b.className = "banner" + (text ? " show " + cls : ""); }
function hud(reps, sub) { $("h-reps").textContent = reps; $("h-sub").textContent = sub; }
function sleep(ms) { return new Promise((r) => setTimeout(r, ms)); }

function clientEvent(kind, detail) {
  fetch("/api/client-event", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ kind, detail }), keepalive: true,
  }).catch(() => {});
}

function say(text) {
  if (!voiceOn || !("speechSynthesis" in window) || !text) return;
  const u = new SpeechSynthesisUtterance(text);
  u.lang = "id-ID";
  u.rate = 1.1;
  speechSynthesis.cancel();
  speechSynthesis.speak(u);
}

async function loadModel() {
  let vision;
  try {
    vision = await import(`${VENDOR}/vision_bundle.mjs`);
  } catch (err) {
    setText("a-engine", "model belum diunduh", "bad");
    banner("Model AI belum ada di HP kamera. Di Termux HP kamera jalankan: bash bin/fetch-models.sh", "bad");
    throw err;
  }
  const fileset = await vision.FilesetResolver.forVisionTasks(VENDOR);
  connections = vision.PoseLandmarker.POSE_CONNECTIONS || [];
  for (const delegate of ["GPU", "CPU"]) {
    try {
      landmarker = await vision.PoseLandmarker.createFromOptions(fileset, {
        baseOptions: { modelAssetPath: `${VENDOR}/pose_landmarker_lite.task`, delegate },
        runningMode: "VIDEO", numPoses: 1,
        minPoseDetectionConfidence: 0.5, minPosePresenceConfidence: 0.5, minTrackingConfidence: 0.5,
      });
      setText("a-engine", `MediaPipe Pose lite · ${delegate}`, "ok");
      clientEvent("analisa_start", `model pose siap (${delegate})`);
      return;
    } catch (err) {
      console.warn("delegate gagal", delegate, err);
    }
  }
  setText("a-engine", "gagal memuat model", "bad");
  throw new Error("PoseLandmarker gagal dibuat");
}

function drawPose(lm, w, h) {
  const used = new Set(EXERCISES[coach.key].parts.flatMap((n) => LM[n]));
  vctx.lineWidth = Math.max(2, w / 200);
  vctx.strokeStyle = "rgba(255,255,255,0.75)";
  for (const c of connections) {
    const a = lm[c.start], b = lm[c.end];
    if (!a || !b || (a.visibility ?? 1) < 0.3 || (b.visibility ?? 1) < 0.3) continue;
    vctx.beginPath(); vctx.moveTo(a.x * w, a.y * h); vctx.lineTo(b.x * w, b.y * h); vctx.stroke();
  }
  lm.forEach((p, i) => {
    if (i < 11 || (p.visibility ?? 1) < 0.3) return; // lewati titik wajah
    vctx.fillStyle = used.has(i) ? "#3ecf8e" : "#f5a524";
    vctx.beginPath(); vctx.arc(p.x * w, p.y * h, Math.max(3, w / 120), 0, Math.PI * 2); vctx.fill();
  });
}

function showResult(r, ageMs) {
  const ex = EXERCISES[coach.key];
  if (ex.kind === "hold") {
    hud(String(Math.floor(r.holdGoodS)), `dtk form bagus · total ${Math.floor(r.holdS)} dtk`);
    setText("a-reps", `${Math.floor(r.holdS)} dtk / ${Math.floor(r.holdGoodS)} dtk`);
  } else {
    hud(String(r.reps), `repetisi · bagus ${r.good}`);
    setText("a-reps", `${r.reps} / ${r.good}`);
  }
  setText("a-metric", r.value == null ? "-" : `${r.value}°`);
  setText("a-phase", ex.kind === "hold" ? "tahan" : r.phase === "down" ? "bawah ⬇" : "atas ⬆");
  setText("a-side", r.side || "-");
  setText("a-age", `${(ageMs / 1000).toFixed(1)} dtk`, ageMs < 1500 ? "ok" : ageMs < 5000 ? "warn" : "bad");

  const fb = $("feedback");
  if (r.message) { fb.textContent = r.message; fb.className = "feedback warn"; }
  else {
    const good = r.status === "good" || (r.feedback.length === 1 && /Bagus/.test(r.feedback[0]));
    fb.textContent = r.feedback.join(" · ") || "Mulai gerakan…";
    fb.className = "feedback " + (r.feedback.length ? (good ? "ok" : "bad") : "muted");
  }

  if (r.repDone) {
    const d = r.repDone;
    say(d.good ? String(d.n) : `${d.n}. ${d.faults[0]}`);
    clientEvent("train_rep", `${ex.name} #${d.n} ${d.good ? "bagus" : d.faults.join("; ")} (${ex.metricName} min ${d.min}°)`);
  } else if (ex.kind === "hold" && r.feedback[0] && r.feedback[0] !== lastSpoken && r.status === "fault") {
    say(r.feedback[0]);
  }
  if (ex.kind === "hold") lastSpoken = r.feedback[0] || "";
}

async function analyse(blob, ageMs) {
  const bmp = await createImageBitmap(blob);
  try {
    if (view.width !== bmp.width || view.height !== bmp.height) { view.width = bmp.width; view.height = bmp.height; }
    vctx.drawImage(bmp, 0, 0);
    if (!landmarker) return;
    let ts = performance.now();
    if (ts <= lastTs) ts = lastTs + 1;
    lastTs = ts;
    const t0 = performance.now();
    const res = landmarker.detectForVideo(bmp, ts);
    const ms = performance.now() - t0;
    const lm = res.landmarks && res.landmarks[0];
    if (lm) drawPose(lm, bmp.width, bmp.height);
    const r = coach.update(lm || null, Date.now(), bmp.width / bmp.height);
    showResult(r, ageMs);
    setText("a-ms", `${Math.round(ms)} ms`);
    analysed.push(Date.now());
    analysed = analysed.filter((t) => Date.now() - t < 5000);
    setText("a-fps", (analysed.length / 5).toFixed(1));
  } finally {
    bmp.close();
  }
}

async function frameLoop() {
  for (;;) {
    try {
      const res = await fetch(`/api/frame?after=${lastSeq}&wait=2`, { cache: "no-store" });
      if (res.status === 401) { setText("conn", "401 — buka link dengan ?token=", "bad"); await sleep(5000); continue; }
      failures = 0;
      setText("conn", "terhubung", "ok");
      if (res.status === 200) {
        lastSeq = Number(res.headers.get("X-Server-Seq"));
        const age = Number(res.headers.get("X-Age-Ms"));
        banner(age > 5000 ? `Frame basi ${Math.round(age / 1000)} dtk — halaman Kamera di HP kamera berhenti?` : "", "bad");
        await analyse(await res.blob(), age);
      } else {
        banner("Belum ada frame baru. Buka halaman Kamera di HP kamera dan tekan ▶ Mulai.", "warn");
      }
    } catch (err) {
      failures++;
      setText("conn", `server tidak terjangkau (percobaan ${failures})`, "bad");
      await sleep(Math.min(10000, 500 * failures));
    }
  }
}

function saveSet(reason) {
  const ex = EXERCISES[coach.key];
  const nothing = ex.kind === "hold" ? coach.holdMs < 1000 : coach.reps === 0;
  if (nothing) return;
  const text = coach.summary();
  clientEvent("train_set", text + (reason ? ` [${reason}]` : ""));
  const li = document.createElement("li");
  li.textContent = `${new Date().toTimeString().slice(0, 5)} · ${text}`;
  $("sets").prepend(li);
  say(text);
}

function showTip() { $("tip").textContent = "📐 " + EXERCISES[coach.key].tip; setText("a-metric-name", EXERCISES[coach.key].metricName); }

$("exercise").addEventListener("change", () => { saveSet("ganti latihan"); coach.setExercise($("exercise").value); showTip(); });
$("save").addEventListener("click", () => { saveSet(); coach.reset(); });
$("reset").addEventListener("click", () => coach.reset());
$("voice").addEventListener("click", () => {
  voiceOn = !voiceOn;
  $("voice").textContent = "🔊 Suara: " + (voiceOn ? "ON" : "OFF");
  if (voiceOn) say("Suara aktif");
});
window.addEventListener("pagehide", () => saveSet("halaman ditutup"));

fetch("/api/status", { cache: "no-store" }).then((r) => r.json())
  .then((st) => { $("device").textContent = `kamera: ${st.device} · v${st.version}`; }).catch(() => {});
showTip();
loadModel().catch((err) => console.error(err)).finally(frameLoop);
