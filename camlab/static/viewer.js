"use strict";
const $ = (id) => document.getElementById(id);
let lastSeq = 0, lastUrl = null, gotAt = 0, ageAtGet = null, shown = [], failures = 0, lastMeta = {};

function setText(id, text, cls) { const el = $(id); el.textContent = text; el.className = cls || ""; }
function banner(text, cls) { const b = $("banner"); b.textContent = text || ""; b.className = "banner" + (text ? " show " + cls : ""); }
function pad(n, w = 2) { return String(n).padStart(w, "0"); }
function stamp(ms) { const d = new Date(Number(ms)); return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`; }
function dur(s) { s = Math.round(s); const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60); return h ? `${h}j ${m}m` : m ? `${m}m ${s % 60}d` : `${s}d`; }

async function frameLoop() {
  for (;;) {
    try {
      const res = await fetch(`/api/frame?after=${lastSeq}&wait=2`, { cache: "no-store" });
      if (res.status === 401) { setText("conn", "401 — buka link dengan ?token=", "bad"); await sleep(5000); continue; }
      failures = 0;
      setText("conn", "terhubung", "ok");
      if (res.status === 200) {
        const h = res.headers;
        const blob = await res.blob();
        const url = URL.createObjectURL(blob);
        $("frame").src = url;
        if (lastUrl) URL.revokeObjectURL(lastUrl);
        lastUrl = url;
        lastSeq = Number(h.get("X-Server-Seq"));
        ageAtGet = Number(h.get("X-Age-Ms"));
        gotAt = performance.now();
        lastMeta = { stalled: h.get("X-Stalled") === "1", static: h.get("X-Static") === "1" };
        setText("v-seq", `${h.get("X-Client-Seq") || "?"} / ${lastSeq}`);
        setText("v-cts", h.get("X-Client-Ts") ? stamp(h.get("X-Client-Ts")) : "-");
        shown.push(Date.now());
        shown = shown.filter((t) => Date.now() - t < 5000);
        setText("v-fps", (shown.length / 5).toFixed(1));
      }
      await sleep(30);
    } catch (err) {
      failures++;
      setText("conn", `server tidak terjangkau (percobaan ${failures}) — mencoba lagi…`, "bad");
      await sleep(Math.min(10000, 500 * failures));
    }
  }
}

function sleep(ms) { return new Promise((r) => setTimeout(r, ms)); }

function tickAge() {
  if (ageAtGet === null) return;
  const age = (ageAtGet + (performance.now() - gotAt)) / 1000;
  setText("v-age", `${age.toFixed(1)} dtk`, age < 1.5 ? "big ok" : age < 5 ? "big warn" : "big bad");
  if (age >= 5) banner(`FRAME BASI: tidak ada frame baru selama ${age.toFixed(0)} dtk (kamera berhenti / koneksi putus)`, "bad");
  else if (lastMeta.stalled) banner("Kamera tidak menghasilkan frame baru (beku)", "warn");
  else if (lastMeta.static) banner("Gambar identik terus — mungkin beku (atau memang diam)", "warn");
  else banner("");
}

// Rekam: hanya ada di APK (status membawa "recording").
let recording = false, recFinished = -1;
function clock(s) { return `${Math.floor(s / 60)}:${pad(s % 60)}`; }

async function showRecording(r) {
  $("rec-card").hidden = !r;
  if (!r) return;
  recording = r.on;
  $("rec").textContent = r.on ? "■ Stop rekam" : "● Rekam";
  $("rec").className = r.on ? "recording" : "";
  setText("rec-info", r.on ? `merekam ${clock(r.seconds)}` : r.error || "", r.on || r.error ? "bad" : "muted");
  if (r.finished === recFinished) return;
  const { recordings } = await (await fetch("/api/recordings", { cache: "no-store" })).json();
  recFinished = r.finished;
  $("rec-list").replaceChildren(...recordings.map((v) => {
    const li = document.createElement("li"), play = document.createElement("a"), save = document.createElement("a");
    const when = new Date(v.time_ms).toLocaleString("id-ID", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
    play.href = save.href = `/rec/${v.id}.mp4`;
    play.textContent = `▶ ${when}`;
    play.addEventListener("click", (e) => { e.preventDefault(); $("player").hidden = false; $("player").src = play.href; $("player").play().catch(() => {}); });
    save.textContent = "simpan";
    save.download = v.name;
    li.append(play, ` · ${v.duration_ms ? clock(Math.round(v.duration_ms / 1000)) + " · " : ""}${(v.size / 1e6).toFixed(1)} MB · `, save);
    return li;
  }));
}

$("rec").addEventListener("click", async () => {
  $("rec").disabled = true;
  try {
    await fetch("/api/record", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ on: !recording }) });
    await showRecording((await (await fetch("/api/status", { cache: "no-store" })).json()).recording);
  } catch (err) { setText("rec-info", "gagal, coba lagi", "bad"); }
  $("rec").disabled = false;
});

// Dengar suara langsung: PCM 16-bit mono lewat satu respons yang tidak pernah selesai.
let listening = null;
$("listen").addEventListener("click", () => { if (listening) listening.abort(); else listen(); });

async function listen() {
  const stop = listening = new AbortController(), ctx = new AudioContext();
  $("listen").textContent = "🔊 Suara nyala";
  try {
    const res = await fetch("/api/audio", { cache: "no-store", signal: stop.signal });
    if (!res.ok) throw new Error("mikrofon di HP kamera mati");
    const rate = Number(res.headers.get("X-Sample-Rate")), reader = res.body.getReader();
    let rest = new Uint8Array(0), at = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      const all = new Uint8Array(rest.length + value.length);
      all.set(rest); all.set(value, rest.length);
      const n = all.length >> 1;
      rest = all.slice(n * 2);
      if (!n || at - ctx.currentTime > 1) continue; // tertinggal > 1 dtk: buang supaya tetap langsung
      const view = new DataView(all.buffer), buf = ctx.createBuffer(1, n, rate), out = buf.getChannelData(0);
      for (let i = 0; i < n; i++) out[i] = view.getInt16(i * 2, true) / 32768;
      const src = ctx.createBufferSource();
      src.buffer = buf; src.connect(ctx.destination);
      if (at < ctx.currentTime) at = ctx.currentTime + 0.2;
      src.start(at);
      at += n / rate;
    }
  } catch (err) { if (!stop.signal.aborted) setText("rec-info", `suara: ${err.message}`, "bad"); }
  ctx.close();
  listening = null;
  $("listen").textContent = "🔈 Dengar suara";
}

async function statusLoop() {
  for (;;) {
    try {
      const st = await (await fetch("/api/status", { cache: "no-store" })).json();
      const c = st.camera, s = st.system, b = s.battery;
      $("device").textContent = `${st.device} · v${st.version}`;
      setText("st-fps", c.fps_in_5s.toFixed(1));
      setText("st-total", String(c.frames_total));
      const vis = c.last.visibility;
      setText("st-vis", vis ? (vis === "visible" ? "terlihat" : "background / layar mati") : "-", vis === "visible" ? "ok" : "warn");
      setText("st-bat", b ? `${b.percent}% · ${b.status}` : "n/a (pasang termux-api)");
      const t1 = b && b.temperature_c != null ? `${b.temperature_c.toFixed(1)}°C` : "n/a";
      const t2 = s.thermal_max_c != null ? `${s.thermal_max_c}°C` : "n/a";
      setText("st-temp", `${t1} / ${t2}`, b && b.temperature_c >= 42 ? "bad" : "");
      setText("st-ram", s.memory ? `${s.memory.available_mb} / ${s.memory.total_mb} MB` : "n/a");
      setText("st-cpu", `${s.server_cpu_percent ?? "n/a"}% / ${s.loadavg_1m ?? "n/a"}`);
      setText("st-up", dur(st.uptime_s));
      setText("st-listen", st.listen.map((ip) => `${ip}:${st.port}`).join(", "));
      await showRecording(st.recording);
      $("listen").hidden = !st.audio?.mic;
      const ev = await (await fetch("/api/events", { cache: "no-store" })).json();
      const ul = $("events");
      ul.textContent = "";
      ev.events.slice(-25).reverse().forEach((e) => {
        const li = document.createElement("li");
        li.textContent = `${e.time.slice(11, 19)} ${e.kind}: ${e.message}`;
        if (/rejected|gap_start|stalled|static|error|ended|mute$/.test(e.kind)) li.className = "warn";
        ul.appendChild(li);
      });
    } catch (err) { /* frameLoop shows connection state */ }
    await sleep(2000);
  }
}

setInterval(tickAge, 250);
frameLoop();
statusLoop();
