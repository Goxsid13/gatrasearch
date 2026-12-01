// Sembunyikan elemen iklan lebih awal (document_start); aktif bila Ad-Block menyala untuk situs ini.
(function () {
  let top = location.hostname;
  try { top = window.top.location.hostname; } catch (e) {}
  browser.runtime.sendMessage({ k: "cos", top: top }).then((r) => {
    if (!r || !r.on || !r.css) return;
    const st = document.createElement("style");
    st.textContent = r.css;
    (document.head || document.documentElement).appendChild(st);
  }, () => {});
})();
