// Halaman Deteksi Benda: EfficientDet-Lite0 (MediaPipe, lokal di browser), 80 jenis benda sehari-hari.
import { NAMES, FILTERS, count, plausible, Presence } from "/static/objects.js";
import { $, setText, clientEvent, say, voiceButton, showDevice, loadTask, runOnFrame, showAge, frameLoop } from "/static/vision.js";

const view = $("view"), vctx = view.getContext("2d");
const COLORS = ["#3ecf8e", "#f5a524", "#5aa9ff", "#ff7ab6", "#c792ea", "#ffd866"];
let detector = null, presence = new Presence();
const name = (label) => NAMES[label] || label;

async function loadModel() {
  const { task, delegate } = await loadTask("ObjectDetector", "efficientdet_lite0.tflite", "EfficientDet-Lite0", ["CPU"], {
    scoreThreshold: 0.3, maxResults: 20,
  });
  detector = task;
  clientEvent("deteksi_start", `model deteksi benda siap (${delegate})`);
}

function drawBox(d) {
  const { originX: x, originY: y, width: w, height: h } = d.box;
  const color = COLORS[Object.keys(NAMES).indexOf(d.label) % COLORS.length] || COLORS[0];
  const size = Math.max(14, Math.round(view.width / 32));
  const text = `${name(d.label)} ${Math.round(d.score * 100)}%`;
  vctx.strokeStyle = color; vctx.lineWidth = Math.max(2, view.width / 200);
  vctx.strokeRect(x, y, w, h);
  vctx.font = `600 ${size}px sans-serif`;
  const tx = Math.max(0, x), ty = Math.max(0, y - size * 1.4);
  vctx.fillStyle = color; vctx.fillRect(tx, ty, vctx.measureText(text).width + size * 0.6, size * 1.4);
  vctx.fillStyle = "#000"; vctx.fillText(text, tx + size * 0.3, ty + size * 1.05);
}

async function onFrame(blob, ageMs) {
  const res = await runOnFrame(blob, view, detector && ((bmp, ts) => detector.detectForVideo(bmp, ts)));
  if (!res) return;
  const min = Number($("score").value), only = FILTERS[$("filter").value];
  const found = res.detections
    .map((d) => ({ box: d.boundingBox, label: d.categories[0].categoryName, score: d.categories[0].score }))
    .filter((d) => d.score >= min && NAMES[d.label] && (!only || only.includes(d.label))
      && plausible(d.box, d.score, view.width, view.height));
  found.forEach(drawBox);

  const labels = found.map((d) => d.label), counts = count(labels);
  $("h-reps").textContent = found.length;
  $("found").replaceChildren(...counts.map(([l, n]) => { const li = document.createElement("li"); li.textContent = `${n} × ${name(l)}`; return li; }));
  setText("feedback", counts.length ? counts.map(([l, n]) => `${n} ${name(l)}`).join(", ") : "Belum ada benda yang dikenali", "feedback " + (counts.length ? "ok" : "muted"));
  showAge(ageMs);

  const { appeared, gone } = presence.update(labels, Date.now());
  if (appeared.length) {
    const names = appeared.map(name).join(", ");
    clientEvent("detect_on", `terlihat: ${names}`);
    say(`Ada ${names}`);
    history(`muncul: ${names}`);
  }
  if (gone.length) {
    const names = gone.map(name).join(", ");
    clientEvent("detect_off", `hilang: ${names}`);
    history(`hilang: ${names}`);
  }
}

function history(text) {
  const li = document.createElement("li");
  li.textContent = `${new Date().toTimeString().slice(0, 8)} · ${text}`;
  $("history").prepend(li);
  while ($("history").children.length > 30) $("history").lastChild.remove();
}

$("filter").addEventListener("change", () => { presence = new Presence(); });
voiceButton(false);
showDevice();
loadModel().catch((err) => console.error(err)).finally(() => frameLoop(onFrame));
