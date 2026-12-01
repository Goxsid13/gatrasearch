// Deteksi aliran video (HLS/DASH/mp4) + cookie, dan rute proxy/DNS aman dari aplikasi.
const rx = /\.(mp4|webm|mkv|mov|m3u8|mpd)(\?|$)/i;
const send = (m) => { try { return browser.runtime.sendNativeMessage("browser", m); } catch (e) { return Promise.reject(e); } };

browser.webRequest.onHeadersReceived.addListener((d) => {
  try {
    let ct = "";
    for (const h of d.responseHeaders || []) { if (h.name.toLowerCase() === "content-type") { ct = h.value || ""; break; } }
    if (!(rx.test(d.url) || /mpegurl|dash\+xml/i.test(ct) || /^video\//i.test(ct))) return;
    const fa = d.frameAncestors || [];
    const top = fa.length ? fa[fa.length - 1].url : (d.documentUrl || d.originUrl || "");
    const go = (ck) => send({ k: "s", u: d.url, ct: ct, top: top, ck: ck, ua: navigator.userAgent }).catch(() => {});
    browser.cookies.getAll({ url: d.url }).then((cs) => go(cs.map((c) => c.name + "=" + c.value).join("; ")), () => go(""));
  } catch (e) {}
}, { urls: ["<all_urls>"] }, ["responseHeaders"]);

let cfg = "", ab = true, al = [];
const poll = () => send({ k: "cfg" }).then((r) => { cfg = (r && r.p) || ""; ab = !r || r.ab !== false; al = (r && r.al) || []; }, () => {});
poll(); setInterval(poll, 3000);

// ---- Pemblokir iklan ----
const hostOf = (u) => { try { return new URL(u).hostname.toLowerCase().replace(/^www\./, ""); } catch (e) { return ""; } };
const inSet = (h, set) => { while (h) { if (set.has(h)) return true; const i = h.indexOf("."); if (i < 0) return false; h = h.slice(i + 1); } return false; };
const allowed = (top) => { const t = (top || "").toLowerCase().replace(/^www\./, ""); return !!t && al.some((a) => String(a).toLowerCase().replace(/^www\./, "") === t); };
let hit = 0;
setInterval(() => { if (hit > 0) { const n = hit; hit = 0; send({ k: "b", n: n }).catch(() => {}); } }, 1500);

browser.webRequest.onBeforeRequest.addListener((d) => {
  try {
    if (!ab || d.type === "main_frame") return;
    const fa = d.frameAncestors || [];
    const top = hostOf(fa.length ? fa[fa.length - 1].url : (d.documentUrl || d.originUrl || ""));
    if (allowed(top)) return;
    const h = hostOf(d.url);
    if (h === "127.0.0.1" || h === "localhost") return;
    if (inSet(h, AD_HOSTS) || AD_RX.some((r) => r.test(d.url))) { hit++; return { cancel: true }; }
  } catch (e) {}
}, { urls: ["<all_urls>"] }, ["blocking"]);

browser.runtime.onMessage.addListener((m) => {
  if (m && m.k === "cos") return Promise.resolve({ on: ab && !allowed(hostOf("https://" + (m.top || ""))), css: COSMETIC });
});

browser.proxy.onRequest.addListener((info) => {
  try {
    if (!cfg) return { type: "direct" };
    const h = new URL(info.url).hostname;
    if (h === "127.0.0.1" || h === "localhost") return { type: "direct" };
    const t = /^socks/i.test(cfg) ? "socks" : "http";
    const c = cfg.replace(/^[a-z0-9+]+:\/\//i, "");
    const i = c.lastIndexOf(":");
    return { type: t, host: c.slice(0, i), port: parseInt(c.slice(i + 1), 10) };
  } catch (e) { return { type: "direct" }; }
}, { urls: ["<all_urls>"] });
