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

let cfg = "";
const poll = () => send({ k: "cfg" }).then((r) => { cfg = (r && r.p) || ""; }, () => {});
poll(); setInterval(poll, 3000);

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
