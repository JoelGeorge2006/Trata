// Trata base dashboard. Vanilla JS, no build step, no network beyond this laptop.
"use strict";

const UI = {
  en: { base: "Base station", mute: "Mute", unmute: "Unmute", queue: "Alert queue", empty: "No alerts yet. Waiting for packets…",
        serial: "Serial log", confirmed: "✓ victim confirmed", life: "🫀 Signs of life", nolife: "no signs of life",
        heard: "last heard", ago: "ago", eta: "ETA", min: "min", send: "Send rescue ACK", clear: "Stop ACK",
        notSent: "Rescue ACK not sent", sent: "Queued – rides on the next packet…", delivered: "✓ Rescue ACK delivered",
        cleared: "Rescue ACK stopped", received: "Board auto-ACK (received) ✓", board: "board", connected: "connected",
        disconnected: "disconnected", live: "live", offline: "dashboard offline", basePin: "Base station",
        viaSms: "✉ via SMS", viaLora: "📡 via LoRa", copies: "copies received", phoneTime: "sent at",
        sendSms: "Send rescue ACK by SMS", closeSos: "Close SOS", smsNoReply: "No reply sent yet",
        smsRcvdSent: "✓ Auto-reply 'received' sent by SMS", smsAckSent: "✓ Rescue ACK sent by SMS",
        smsFailed: "✗ SMS send failed – send it by hand", smsManual: "No SMS modem – send this reply by hand",
        closedTxt: "SOS closed (victim told by SMS)", sendTo: "Send to", copy: "Copy", signal: "signal",
        smsNoModem: "SMS: no modem (webhook / paste)", smsEmpty: "No SMS yet.", confirmClose: "Close this SOS and tell the victim by SMS?",
        smsTitle: "SMS (mobile network, no internet)", smsPaste: "Add an SMS received on another phone", smsFrom: "From (+91…)", smsAdd: "Add SMS" },
  hi: { base: "बेस स्टेशन", mute: "आवाज़ बंद", unmute: "आवाज़ चालू", queue: "अलर्ट कतार", empty: "अभी कोई अलर्ट नहीं। पैकेट का इंतज़ार…",
        serial: "सीरियल लॉग", confirmed: "✓ पीड़ित ने पुष्टि की", life: "🫀 जीवन के संकेत", nolife: "जीवन के संकेत नहीं",
        heard: "आख़िरी बार सुना", ago: "पहले", eta: "पहुँचने का समय", min: "मिनट", send: "बचाव ACK भेजें", clear: "ACK रोकें",
        notSent: "बचाव ACK नहीं भेजा", sent: "कतार में – अगले पैकेट पर जाएगा…", delivered: "✓ बचाव ACK पहुँचा",
        cleared: "बचाव ACK रोका", received: "बोर्ड ने स्वतः ACK किया ✓", board: "बोर्ड", connected: "जुड़ा",
        disconnected: "कटा हुआ", live: "लाइव", offline: "डैशबोर्ड ऑफ़लाइन", basePin: "बेस स्टेशन",
        viaSms: "✉ SMS से", viaLora: "📡 LoRa से", copies: "प्रतियाँ मिलीं", phoneTime: "भेजा",
        sendSms: "SMS से बचाव ACK भेजें", closeSos: "SOS बंद करें", smsNoReply: "अभी कोई जवाब नहीं भेजा",
        smsRcvdSent: "✓ 'मिल गया' जवाब SMS से भेजा", smsAckSent: "✓ बचाव ACK SMS से भेजा",
        smsFailed: "✗ SMS नहीं गया – हाथ से भेजें", smsManual: "SMS मॉडेम नहीं – यह जवाब हाथ से भेजें",
        closedTxt: "SOS बंद (पीड़ित को SMS से बताया)", sendTo: "भेजें", copy: "कॉपी", signal: "सिग्नल",
        smsNoModem: "SMS: मॉडेम नहीं (वेबहुक / पेस्ट)", smsEmpty: "अभी कोई SMS नहीं।", confirmClose: "यह SOS बंद करें और पीड़ित को SMS से बताएँ?",
        smsTitle: "SMS (मोबाइल नेटवर्क, इंटरनेट नहीं)", smsPaste: "दूसरे फ़ोन पर आया SMS जोड़ें", smsFrom: "किससे (+91…)", smsAdd: "SMS जोड़ें" },
};
const URG_COLOR = { 3: "#c8102e", 2: "#e06c00", 1: "#2f7d32", 0: "#6b7280" };

const urlLang = new URLSearchParams(location.search).get("lang");  // ?lang=hi|en overrides the saved choice
let lang = (urlLang || localStorage.getItem("trata.lang")) === "hi" ? "hi" : "en";
let state = null;
let serverOffset = 0;          // server clock - browser clock
const cards = new Map();       // device_id -> {el, refs}
const pins = new Map();        // device_id -> marker
const seenUpdate = new Map();  // device_id -> last_seen (for flash)
let baseMarker = null;
const fitted = new Set();   // device ids already included in an auto-fit
let userMoved = false;

const $ = (id) => document.getElementById(id);
const t = (k) => UI[lang][k];
const L10n = (obj) => (obj ? obj[lang] || obj.en : "");
const esc = (s) => String(s ?? "").replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));

// ---- map -------------------------------------------------------------------
const map = L.map("map", { minZoom: 10, maxZoom: 17, zoomControl: true }).setView([12.9716, 77.5946], 13);
map.setMaxBounds([[12.70, 77.25], [13.30, 77.95]]);
for (const ev of ["mousedown", "wheel", "touchstart"]) map.getContainer().addEventListener(ev, () => { userMoved = true; }, { passive: true });
let tileLayer = null;
function ensureTiles(available) {
  if (tileLayer || !available) return;
  tileLayer = protomapsL.leafletLayer({
    url: "/tiles/{z}/{x}/{y}.mvt", flavor: "light", lang: "en", maxDataZoom: 15,
    attribution: '© <a href="https://openstreetmap.org/copyright">OpenStreetMap</a> contributors · Protomaps',
  });
  tileLayer.addTo(map);
}
map.attributionControl.setPrefix("Leaflet");

function pinFor(v, idx) {
  const { lat, lon } = v.location;
  if (v.location.known) return [lat, lon];
  // Unknown locations sit at the base. Fan them out on a small pixel ring around the
  // base marker so each one stays visible and clickable at any zoom.
  const a = -Math.PI / 2 + (idx * 2 * Math.PI) / 8, r = 22 + 14 * Math.floor(idx / 8);
  const z = map.getZoom();
  const p = map.project([lat, lon], z).add([r * Math.cos(a), r * Math.sin(a)]);
  const ll = map.unproject(p, z);
  return [ll.lat, ll.lng];
}

function renderMap(victims) {
  if (state && !baseMarker) {
    baseMarker = L.marker([state.base.lat, state.base.lon], {
      icon: L.divIcon({ className: "", html: '<div class="base-pin"></div>', iconSize: [16, 16] }),
      title: t("basePin"), zIndexOffset: -1000,
    }).addTo(map).bindTooltip(t("basePin"));
  }
  const keep = new Set();
  let unknownIdx = 0;
  for (const v of victims) {
    keep.add(v.key);
    const pos = pinFor(v, v.location.known ? 0 : unknownIdx++);
    const color = URG_COLOR[v.urgency] || URG_COLOR[0];
    let m = pins.get(v.key);
    const style = { radius: v.urgency === 3 ? 11 : 9, color: v.location.known ? "#fff" : "#7d0d1c",
                    weight: v.location.known ? 2 : 3, dashArray: v.location.known ? null : "3 3",
                    fillColor: color, fillOpacity: v.status.code === "signal_lost" ? 0.45 : 0.95 };
    if (!m) {
      m = L.circleMarker(pos, style).addTo(map);
      m.on("click", () => { const c = cards.get(v.key); if (c) c.el.scrollIntoView({ behavior: "smooth", block: "center" }); });
      pins.set(v.key, m);
    } else {
      m.setLatLng(pos); m.setStyle(style);
    }
    const label = `${v.source === "sms" ? "✉ SMS · " : ""}${esc(L10n(v.crisis_label))} · ${esc(v.dev_hex)}` +
      (v.location.known ? "" : ` · <b>${esc(L10n(v.location.badge))}</b>`);
    m.bindTooltip(label, { direction: "top", offset: [0, -8] });
  }
  for (const [id, m] of pins) if (!keep.has(id)) { map.removeLayer(m); pins.delete(id); }
  // Follow new victims until the operator moves the map by hand.
  const newcomer = victims.some((v) => !fitted.has(v.key));
  victims.forEach((v) => fitted.add(v.key));
  if (newcomer && !userMoved) {
    const known = victims.filter((v) => v.location.known).map((v) => [v.location.lat, v.location.lon]);
    if (known.length === 1) map.setView(known[0], 15);
    else if (known.length > 1) map.fitBounds(known, { padding: [40, 40], maxZoom: 15 });
  }
}

// ---- cards -----------------------------------------------------------------
function ago(sec) {
  sec = Math.max(0, Math.floor(sec));
  if (sec < 60) return lang === "hi" ? `${sec} सेकंड` : `${sec}s`;
  const m = Math.floor(sec / 60);
  if (m < 60) return lang === "hi" ? `${m} मिनट` : `${m}m`;
  return lang === "hi" ? `${Math.floor(m / 60)} घंटे ${m % 60} मिनट` : `${Math.floor(m / 60)}h ${m % 60}m`;
}

function instrOptions(selected) {
  const ins = (state && state.instructions) || {};
  return Object.keys(ins).map((k) => `<option value="${k}"${String(selected) === k ? " selected" : ""}>${k} · ${esc(L10n(ins[k]))}</option>`).join("");
}

function makeCard(v) {
  const el = document.createElement("div");
  el.className = "card";
  el.innerHTML = `
    <div class="row1"><span class="urg"></span><span class="crisis"></span><span class="dev"></span>
      <span class="src"></span><span class="confirmed" hidden></span></div>
    <div class="smsline" hidden><a class="tel"></a> <span class="raw"></span></div>
    <div class="counts"></div>
    <div class="med" hidden></div>
    <div class="status"><span class="st"></span><span class="life"></span><span class="badge-loc" hidden></span></div>
    <div class="meta"></div>
    <div class="ackp">
      <label><span class="l-eta"></span> <input type="number" min="0" max="254" value="15" class="eta"> <span class="l-min"></span></label>
      <select class="instr">${instrOptions(1)}</select>
      <button class="send"></button><button class="clr" hidden></button>
      <span class="ackstate"></span>
      <div class="manual" hidden><span class="l-manual"></span> <code class="mtext"></code> <button class="copy clr">Copy</button></div>
    </div>`;
  const q = (s) => el.querySelector(s);
  const refs = { urg: q(".urg"), crisis: q(".crisis"), dev: q(".dev"), confirmed: q(".confirmed"), counts: q(".counts"),
                 med: q(".med"), st: q(".st"), life: q(".life"), badge: q(".badge-loc"), meta: q(".meta"),
                 eta: q(".eta"), instr: q(".instr"), send: q(".send"), clr: q(".clr"), ackstate: q(".ackstate"),
                 leta: q(".l-eta"), lmin: q(".l-min"), error: null, instrLang: lang,
                 src: q(".src"), smsline: q(".smsline"), tel: q(".tel"), raw: q(".raw"),
                 manual: q(".manual"), lmanual: q(".l-manual"), mtext: q(".mtext"), copy: q(".copy") };
  const sms = v.source === "sms";
  refs.instr.addEventListener("click", (e) => e.stopPropagation());
  refs.send.addEventListener("click", () => (sms ? sendSmsAck(v.sid, refs) : sendAck(v.device_id, refs)));
  refs.clr.addEventListener("click", () => (sms ? closeSms(v.sid, refs) : clearAck(v.device_id, refs)));
  refs.copy.addEventListener("click", () => { navigator.clipboard && navigator.clipboard.writeText(refs.mtext.textContent); });
  el.addEventListener("click", (e) => {
    if (e.target.closest(".ackp") || e.target.closest("a")) return;
    const m = pins.get(v.key); if (m) { map.panTo(m.getLatLng()); m.openTooltip(); }
  });
  return { el, refs };
}

function updateCard(c, v, now) {
  const r = c.refs;
  c.el.className = `card u${v.urgency}` + (v.status.code === "signal_lost" ? " lost" : "");
  r.urg.textContent = L10n(v.urgency_label);
  r.crisis.textContent = L10n(v.crisis_label);
  r.dev.textContent = v.dev_hex;
  r.confirmed.hidden = !v.confirmed; r.confirmed.textContent = t("confirmed");
  r.counts.textContent = L10n(v.counts_line);
  r.med.hidden = !v.med_line; r.med.textContent = v.med_line ? L10n(v.med_line) : "";
  r.st.className = `st ${v.status.code}`; r.st.textContent = L10n(v.status);
  r.life.className = v.signs_of_life ? "life" : "life off";
  r.life.textContent = v.signs_of_life ? t("life") : t("nolife");
  r.badge.hidden = v.location.known; r.badge.textContent = v.location.known ? "" : L10n(v.location.badge);
  const heard = now - v.last_seen;
  const sms = v.source === "sms";
  r.src.className = `src ${v.source}`; r.src.textContent = sms ? t("viaSms") : t("viaLora");
  r.smsline.hidden = !sms;
  if (sms) {
    r.tel.textContent = `📞 ${v.phone || "?"}`; r.tel.href = v.phone ? `tel:${v.phone}` : "#";
    r.raw.textContent = v.raw || "";
    if (!v.location.known || v.location.badge) { r.badge.hidden = false; r.badge.textContent = L10n(v.location.badge); }
  }
  r.life.hidden = sms;
  const radio = sms ? `${t("copies")}: ${v.copies}${v.phone_time ? ` · ${t("phoneTime")} ${v.phone_time}` : ""}`
    : (v.rssi == null ? "RSSI ?" : `RSSI ${v.rssi} dBm`) + " · " + (v.snr == null ? "SNR ?" : `SNR ${v.snr} dB`);
  r.meta.textContent = `${radio} · ${t("heard")} ${ago(heard)} ${t("ago")}` +
    (v.location.known ? ` · ${L10n(v.location.age)}` : "");
  r.leta.textContent = t("eta"); r.lmin.textContent = t("min");
  r.send.textContent = t("send"); r.clr.textContent = t("clear");
  if (r.instrLang !== lang) { const sel = r.instr.value; r.instr.innerHTML = instrOptions(sel); r.instrLang = lang; }
  const a = v.ack;
  if (sms) { updateSmsAck(r, v); return; }
  r.clr.hidden = !(a.state === "sent" || a.state === "delivered");
  let txt = t("notSent"), cls = "ackstate";
  if (a.state === "sent") { txt = t("sent"); cls += " sent"; }
  else if (a.state === "delivered") { txt = t("delivered") + (a.eta != null ? ` · ${t("eta")} ${a.eta} ${t("min")}` : ""); cls += " delivered"; }
  else if (a.state === "cleared") { txt = t("cleared"); }
  else if (a.received) { txt = t("received"); }
  if (r.error) { txt = r.error; cls = "ackstate err"; }
  r.ackstate.className = cls; r.ackstate.textContent = txt;
}

function updateSmsAck(r, v) {
  const a = v.ack;
  r.send.textContent = t("sendSms"); r.clr.textContent = t("closeSos");
  r.clr.hidden = v.closed; r.send.disabled = v.closed;
  const rs = a.reply_status;
  let txt = t("smsNoReply"), cls = "ackstate";
  if (v.closed) txt = t("closedTxt");
  else if (a.state === "sms_sent") {
    txt = (rs === "sent" ? t("smsAckSent") : rs === "failed" ? t("smsFailed") : t("smsManual")) +
      (a.eta != null ? ` · ${t("eta")} ${a.eta} ${t("min")}` : "");
    cls += rs === "sent" ? " delivered" : " sent";
  } else if (rs === "sent") txt = t("smsRcvdSent");
  else if (rs === "manual" || rs === "failed") { txt = rs === "failed" ? t("smsFailed") : t("smsManual"); cls += " sent"; }
  if (r.error) { txt = r.error; cls = "ackstate err"; }
  r.ackstate.className = cls; r.ackstate.textContent = txt;
  const manual = (rs === "manual" || rs === "failed") && a.reply_text;
  r.manual.hidden = !manual;
  if (manual) { r.lmanual.textContent = `${t("sendTo")} ${v.phone || "?"}:`; r.mtext.textContent = a.reply_text; r.copy.textContent = t("copy"); }
}

function renderQueue() {
  if (!state) return;
  const now = Date.now() / 1000 + serverOffset;
  const victims = state.victims;
  $("count").textContent = victims.length;
  $("empty").hidden = victims.length > 0;
  const queue = $("queue");
  const keep = new Set();
  victims.forEach((v, i) => {
    keep.add(v.key);
    let c = cards.get(v.key);
    if (!c) { c = makeCard(v); cards.set(v.key, c); }
    updateCard(c, v, now);
    if (queue.children[i] !== c.el) queue.insertBefore(c.el, queue.children[i] || null);
    const prev = seenUpdate.get(v.key);
    if (prev !== undefined && prev !== v.last_seen) { c.el.classList.remove("flash"); void c.el.offsetWidth; c.el.classList.add("flash"); }
    seenUpdate.set(v.key, v.last_seen);
  });
  for (const [id, c] of cards) if (!keep.has(id)) { c.el.remove(); cards.delete(id); }
}

function renderHeader() {
  if (!state) return;
  const b = state.board;
  const el = $("board");
  const hello = b.fw ? ` · fw ${b.fw} · sf ${b.sf}` : "";
  el.textContent = `${t("board")}: ${b.connected ? t("connected") : t("disconnected")}${hello}`;
  el.className = "tag " + (b.connected ? "good" : "bad");
  $("simtag").hidden = !(state.dev && b.fw && String(b.fw).startsWith("sim"));
  const m = $("mute");
  m.classList.toggle("muted", state.speech.muted);
  m.innerHTML = state.speech.muted ? `🔇 ${esc(t("unmute"))}` : `🔊 ${esc(t("mute"))}`;
  m.title = `speech: ${state.speech.backend}, voice ${state.speech.lang}` + (state.speech.hindi_available ? "" : " (no Hindi voice)");
  const last = state.speech.last;
  $("spoken").textContent = last ? `🗣 ${last.text}` : "";
  document.querySelectorAll("[data-i18n]").forEach((n) => { n.textContent = t(n.dataset.i18n); });
  $("lang-en").classList.toggle("on", lang === "en");
  $("lang-hi").classList.toggle("on", lang === "hi");
  document.documentElement.lang = lang;
  renderSmsPanel();
  $("log").textContent = (state.log || []).slice().reverse().map((e) => {
    const ts = new Date(e.at * 1000).toLocaleTimeString();
    const tag = e.kind === "rx" ? (e.valid ? (e.dup ? " [dup]" : "") : ` [invalid ${e.error}]`) : "";
    return `${ts}  ${e.line}${tag}`;
  }).join("\n");
}

function renderSmsPanel() {
  const sm = state.sms || {};
  $("smsbox").hidden = !sm.enabled;
  if (!sm.enabled) return;
  const md = sm.modem || {};
  const tag = $("smstag");
  tag.hidden = false;
  if (md.port) {
    tag.textContent = `SMS: ${md.connected ? t("connected") : t("disconnected")}` + (md.signal != null ? ` · ${t("signal")} ${md.signal}/31` : "");
    tag.className = "tag " + (md.connected ? "good" : "bad");
  } else { tag.textContent = t("smsNoModem"); tag.className = "tag"; }
  $("smslog").innerHTML = (sm.log || []).map((e) => {
    const ts = new Date(e.at * 1000).toLocaleTimeString();
    const dir = e.dir === "in" ? "⬇" : "⬆";
    return `<div class="sl ${e.dir} ${e.status}"><span class="ts">${ts}</span> ${dir} <b>${esc(e.phone || "?")}</b> <span class="st2">${esc(e.status)}</span><div>${esc(e.text)}</div></div>`;
  }).join("") || `<div class="meta">${esc(t("smsEmpty"))}</div>`;
}

function render() { renderHeader(); renderQueue(); if (state) renderMap(state.victims); }

// ---- actions ---------------------------------------------------------------
async function post(path, body) {
  const r = await fetch(path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(j.detail || `HTTP ${r.status}`);
  return j;
}

async function sendAck(deviceId, refs) {
  const raw = refs.eta.value.trim();
  const eta = raw === "" ? null : Number(raw);
  if (eta !== null && !(Number.isInteger(eta) && eta >= 0 && eta <= 254)) { refs.error = "ETA 0–254"; renderQueue(); return; }
  refs.send.disabled = true; refs.error = null;
  try { await post("/api/ack", { device_id: deviceId, eta, instr: Number(refs.instr.value) }); }
  catch (e) { refs.error = `✗ ${e.message}`; }
  finally { refs.send.disabled = false; renderQueue(); }
}

async function sendSmsAck(sid, refs) {
  const raw = refs.eta.value.trim();
  const eta = raw === "" ? null : Number(raw);
  if (eta !== null && !(Number.isInteger(eta) && eta >= 0 && eta <= 254)) { refs.error = "ETA 0–254"; renderQueue(); return; }
  refs.send.disabled = true; refs.error = null;
  try { await post("/api/sms/ack", { sid, eta, instr: Number(refs.instr.value) }); }
  catch (e) { refs.error = `✗ ${e.message}`; }
  finally { refs.send.disabled = false; renderQueue(); }
}

async function closeSms(sid, refs) {
  if (!confirm(t("confirmClose"))) return;
  try { await post("/api/sms/close", { sid, reason: "resolved" }); refs.error = null; }
  catch (e) { refs.error = `✗ ${e.message}`; }
  renderQueue();
}

$("smsadd").addEventListener("click", async () => {
  const text = $("smstext").value.trim(), sender = $("smsfrom").value.trim();
  if (!text) return;
  try { await post("/api/sms/inbound", { text, sender }); $("smstext").value = ""; $("smserr").textContent = ""; }
  catch (e) { $("smserr").textContent = `✗ ${e.message}`; }
});

async function clearAck(deviceId, refs) {
  try { await post("/api/ackclr", { device_id: deviceId }); refs.error = null; }
  catch (e) { refs.error = `✗ ${e.message}`; }
  renderQueue();
}

$("mute").addEventListener("click", () => post("/api/mute", { value: !(state && state.speech.muted) }).catch(() => {}));
function setLang(l) {
  lang = l; localStorage.setItem("trata.lang", l);
  post("/api/lang", { lang: l }).catch(() => {});
  render();
}
$("lang-en").addEventListener("click", () => setLang("en"));
$("lang-hi").addEventListener("click", () => setLang("hi"));

// ---- live connection -------------------------------------------------------
function connect() {
  const ws = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/ws`);
  const ws_el = $("wsstate");
  let ka = null;
  ws.onopen = () => {
    ws_el.dataset.i18n = "live"; ws_el.textContent = t("live"); ws_el.className = "tag good";
    ka = setInterval(() => { try { ws.send("ping"); } catch (_) {} }, 15000);
    post("/api/lang", { lang }).catch(() => {});
  };
  ws.onmessage = (ev) => {
    const msg = JSON.parse(ev.data);
    if (msg.type !== "state") return;
    state = msg;
    serverOffset = msg.now - Date.now() / 1000;
    ensureTiles(msg.tiles);
    render();
  };
  ws.onclose = () => {
    clearInterval(ka);
    ws_el.dataset.i18n = "offline"; ws_el.textContent = t("offline"); ws_el.className = "tag bad";
    setTimeout(connect, 1000);
  };
}
connect();
setInterval(renderQueue, 1000);  // ticking "last heard" between server pushes
map.on("zoomend", () => { if (state) renderMap(state.victims); });  // keep unknown-location pins on their ring
