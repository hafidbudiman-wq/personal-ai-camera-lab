"use strict";
const $ = (id) => document.getElementById(id);
const video = $("video"), canvas = $("canvas"), thumb = $("thumb");
const ctx = canvas.getContext("2d"), tctx = thumb.getContext("2d", { willReadFrequently: true });

const session = (crypto.randomUUID ? crypto.randomUUID() : String(Math.random()).slice(2)).slice(0, 18);
let stream = null, running = false, inflight = false, inflightSince = 0, seq = 0, videoFrames = 0;
let sentTimes = [], wakeLock = null, wantWake = false;
const ticker = new Worker("/static/ticker.js");
// Only one camera tab may send: a tab that starts tells older tabs to stop.
const channel = "BroadcastChannel" in window ? new BroadcastChannel("camlab-camera") : null;
if (channel) channel.onmessage = (e) => {
  if (e.data && e.data.type === "takeover" && e.data.session !== session && running) {
    stopCamera();
    banner("Kamera dipakai tab lain. Tab ini dihentikan, boleh ditutup.", "warn");
  }
};

function setText(id, text, cls) { const el = $(id); el.textContent = text; el.className = cls || ""; }
function banner(text, cls) { const b = $("banner"); b.textContent = text || ""; b.className = "banner" + (text ? " show " + cls : ""); }

function clientEvent(kind, detail) {
  const body = JSON.stringify({ kind, detail });
  if (kind === "pagehide" && navigator.sendBeacon) {
    navigator.sendBeacon("/api/client-event", new Blob([body], { type: "application/json" }));
    return;
  }
  fetch("/api/client-event", { method: "POST", headers: { "Content-Type": "application/json" }, body, keepalive: true }).catch(() => {});
}

// Count frames the camera actually delivers (detects a frozen camera even if the page keeps sending).
function countVideoFrames() {
  if (!video.requestVideoFrameCallback) return;
  const cb = () => { videoFrames++; video.requestVideoFrameCallback(cb); };
  video.requestVideoFrameCallback(cb);
}

// 16x9 average hash of the picture (before the overlay text is drawn).
function contentHash() {
  tctx.drawImage(video, 0, 0, 16, 9);
  const d = tctx.getImageData(0, 0, 16, 9).data;
  const g = [];
  for (let i = 0; i < d.length; i += 4) g.push((d[i] * 3 + d[i + 1] * 6 + d[i + 2]) / 10);
  const avg = g.reduce((a, b) => a + b, 0) / g.length;
  let hex = "", nib = 0;
  g.forEach((v, i) => { nib = (nib << 1) | (v > avg ? 1 : 0); if (i % 4 === 3) { hex += nib.toString(16); nib = 0; } });
  return hex;
}

function pad(n, w = 2) { return String(n).padStart(w, "0"); }
function stamp(ms) { const d = new Date(ms); return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`; }

async function startCamera() {
  stopCamera();
  const [w, h] = $("res").value.split("x").map(Number);
  try {
    stream = await navigator.mediaDevices.getUserMedia({
      audio: false,
      video: { facingMode: { ideal: $("facing").value }, width: { ideal: w }, height: { ideal: h } },
    });
  } catch (err) {
    setText("s-err", `${err.name}: ${err.message}`, "bad");
    setText("s-state", "kamera gagal dibuka", "bad");
    clientEvent("camera_error", `${err.name}: ${err.message}`);
    return;
  }
  video.srcObject = stream;
  await video.play().catch(() => {});
  const track = stream.getVideoTracks()[0];
  const s = track.getSettings();
  setText("s-res", `${s.width}×${s.height} @ ${s.frameRate ? Math.round(s.frameRate) : "?"} fps`);
  track.addEventListener("mute", () => { clientEvent("track_mute", "Track kamera mute (dihentikan sistem?)"); banner("Kamera di-mute oleh sistem", "warn"); });
  track.addEventListener("unmute", () => { clientEvent("track_unmute", "Track kamera aktif lagi"); banner(""); });
  track.addEventListener("ended", () => { clientEvent("track_ended", "Track kamera berakhir"); banner("Kamera berhenti (track ended) — tekan Mulai lagi", "bad"); });
  countVideoFrames();
  running = true;
  if (channel) channel.postMessage({ type: "takeover", session });
  ticker.postMessage({ interval: Math.round(1000 / Number($("fps").value)) });
  setText("s-state", "mengirim", "ok");
  setText("s-err", "-");
  clientEvent("camera_start", `kamera ${$("facing").value} ${s.width}x${s.height}, target ${$("fps").value} fps`);
  if (wantWake) requestWake();
}

function stopCamera() {
  running = false;
  ticker.postMessage({ interval: 0 });
  if (stream) { stream.getTracks().forEach((t) => t.stop()); stream = null; clientEvent("camera_stop", "Kamera dihentikan dari tombol Stop"); }
  setText("s-state", "berhenti");
}

function withTimeout(promise, ms, what) {
  return Promise.race([promise, new Promise((_, rej) => setTimeout(() => rej(new Error(what + " timeout")), ms))]);
}

async function sendFrame() {
  // Watchdog: a fetch/toBlob frozen while the page was hidden must not block sending forever.
  if (inflight && Date.now() - inflightSince > 6000) {
    inflight = false;
    clientEvent("stuck_reset", "Pengiriman macet >6 dtk, di-reset otomatis");
  }
  if (!running || inflight || video.readyState < 2) return;
  inflight = true;
  inflightSince = Date.now();
  const w = video.videoWidth, h = video.videoHeight;
  if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h; }
  const hash = contentHash();
  ctx.drawImage(video, 0, 0, w, h);
  seq += 1;
  const ts = Date.now();
  const label = `#${seq}  ${stamp(ts)}`;
  const fs = Math.max(14, Math.round(h / 28));
  ctx.font = `bold ${fs}px monospace`;
  const tw = ctx.measureText(label).width;
  ctx.fillStyle = "rgba(0,0,0,0.6)";
  ctx.fillRect(8, h - fs - 16, tw + 16, fs + 12);
  ctx.fillStyle = "#fff";
  ctx.fillText(label, 16, h - 12);

  const t0 = performance.now();
  const ctrl = new AbortController();
  const abortTimer = setTimeout(() => ctrl.abort(), 5000);
  let blob = null;
  try {
    blob = await withTimeout(new Promise((r) => canvas.toBlob(r, "image/jpeg", Number($("quality").value))), 3000, "toBlob");
    const res = await fetch("/api/frame", {
      signal: ctrl.signal,
      method: "POST",
      headers: {
        "Content-Type": "image/jpeg", "X-Session": session, "X-Seq": String(seq), "X-Client-Ts": String(ts),
        "X-Video-Frames": String(videoFrames), "X-Hash": hash, "X-Width": String(w), "X-Height": String(h),
        "X-Visibility": document.visibilityState,
      },
      body: blob,
    });
    if (res.status === 401) { setText("s-err", "401: buka ulang link dengan ?token=", "bad"); stopCamera(); return; }
    const data = await res.json();
    const rtt = Math.round(performance.now() - t0);
    setText("s-rtt", `${stamp(ts)} · ${Math.round(blob.size / 1024)} KB · ${rtt} ms`);
    setText("s-seq", String(seq));
    banner(data.stalled ? "Frame kamera tidak bertambah — kamera beku?" : "", "warn");
    sentTimes.push(Date.now());
    sentTimes = sentTimes.filter((t) => Date.now() - t < 5000);
    setText("s-fps", (sentTimes.length / 5).toFixed(1));
    setText("s-vf", video.requestVideoFrameCallback ? String(videoFrames) : "tidak didukung");
    if ($("s-err").textContent.startsWith("server")) setText("s-err", "-");
  } catch (err) {
    setText("s-err", "server tidak terjangkau: " + err.message, "bad");
  } finally {
    clearTimeout(abortTimer);
    inflight = false;
  }
}

async function requestWake() {
  if (!("wakeLock" in navigator)) { $("wake").textContent = "Wake Lock tidak didukung"; return; }
  try {
    wakeLock = await navigator.wakeLock.request("screen");
    wakeLock.addEventListener("release", () => { wakeLock = null; });
  } catch (err) { setText("s-err", "Wake lock: " + err.message, "warn"); }
}

$("wake").addEventListener("click", async () => {
  wantWake = !wantWake;
  $("wake").textContent = "Layar tetap nyala: " + (wantWake ? "ON" : "OFF");
  if (wantWake) await requestWake(); else if (wakeLock) { await wakeLock.release(); wakeLock = null; }
});
$("start").addEventListener("click", startCamera);
$("stop").addEventListener("click", stopCamera);
ticker.onmessage = sendFrame;

function showVisibility() { setText("s-vis", document.visibilityState === "visible" ? "ya" : "TIDAK (background/layar mati)", document.visibilityState === "visible" ? "ok" : "warn"); }
document.addEventListener("visibilitychange", () => {
  showVisibility();
  clientEvent("visibility", "Halaman kamera: " + document.visibilityState);
  if (document.visibilityState === "visible") {
    inflight = false;
    if (wantWake && !wakeLock) requestWake();
    const track = stream && stream.getVideoTracks()[0];
    if (running && (!track || track.readyState === "ended")) {
      clientEvent("camera_restart", "Kamera mati saat background, dinyalakan ulang otomatis");
      startCamera();
    }
  }
});
window.addEventListener("pagehide", () => clientEvent("pagehide", "Halaman kamera ditutup/dibekukan browser"));
window.addEventListener("online", () => clientEvent("online", "Browser kamera: online"));
window.addEventListener("offline", () => clientEvent("offline", "Browser kamera: offline (server lokal tetap jalan)"));
showVisibility();
if (!window.isSecureContext) {
  setText("s-err", "Bukan secure context: buka lewat http://127.0.0.1:PORT/camera di HP kamera", "bad");
}
// ?autostart=1 -> langsung mulai kamera (praktis setelah reboot / untuk uji otomatis)
if (new URLSearchParams(location.search).get("autostart") === "1") startCamera();
