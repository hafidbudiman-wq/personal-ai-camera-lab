// Halaman Analisa: ambil frame terbaru dari HP kamera, deteksi pose (MediaPipe, lokal di browser),
// hitung repetisi + koreksi form. Bisa dibuka di HP lain lewat Tailscale (tidak butuh kamera sendiri).
import { Coach, EXERCISES, LM } from "/static/exercises.js";

import { $, setText, clientEvent, say, voiceButton, showDevice, loadTask, runOnFrame, showAge, frameLoop } from "/static/vision.js";

const view = $("view"), vctx = view.getContext("2d");
let landmarker = null, connections = [], lastSpoken = "";
const coach = new Coach($("exercise").value);

function hud(reps, sub) { $("h-reps").textContent = reps; $("h-sub").textContent = sub; }

async function loadModel() {
  const { task, vision, delegate } = await loadTask("PoseLandmarker", "pose_landmarker_lite.task", "MediaPipe Pose lite", ["GPU", "CPU"], {
    numPoses: 1, minPoseDetectionConfidence: 0.5, minPosePresenceConfidence: 0.5, minTrackingConfidence: 0.5,
  });
  connections = vision.PoseLandmarker.POSE_CONNECTIONS || [];
  landmarker = task;
  clientEvent("analisa_start", `model pose siap (${delegate})`);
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
  showAge(ageMs);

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
  const res = await runOnFrame(blob, view, landmarker && ((bmp, ts) => landmarker.detectForVideo(bmp, ts)));
  if (!res) return;
  const lm = res.landmarks && res.landmarks[0];
  if (lm) drawPose(lm, view.width, view.height);
  showResult(coach.update(lm || null, Date.now(), view.width / view.height), ageMs);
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
window.addEventListener("pagehide", () => saveSet("halaman ditutup"));

voiceButton(true);
showDevice();
showTip();
loadModel().catch((err) => console.error(err)).finally(() => frameLoop(analyse));
