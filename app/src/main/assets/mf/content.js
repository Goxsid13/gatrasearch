// Judul/gambar halaman dan sumber <video>, dikirim ke aplikasi.
(function () {
  if (window.__mf) return; window.__mf = 1;
  const send = (m) => { try { browser.runtime.sendNativeMessage("browser", m); } catch (e) {} };
  const q = (s) => { const e = document.querySelector(s); return e ? (e.content || "") : ""; };
  let last = "";
  setInterval(() => {
    if (window !== window.top) return;
    try {
      const v = document.querySelector("video[poster]");
      const t = q('meta[property="og:title"]') || document.title || "";
      const p = (v && v.poster) || q('meta[property="og:image"]') || q('meta[name="twitter:image"]');
      const k = t + "|" + p;
      if (k !== last) { last = k; send({ k: "m", t: t, p: p }); }
    } catch (e) {}
  }, 2000);
  setInterval(() => {
    document.querySelectorAll("video").forEach((v) => {
      const s = v.currentSrc || v.src;
      if (s && s.indexOf("http") === 0) send({ k: "v", u: s });
    });
  }, 1500);
})();
