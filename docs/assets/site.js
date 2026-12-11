// Shared by the pages of the site (not the Mod Studio app, which has its own shell):
// - the theme button: follow the system, light, dark. Saved as the Mod Studio saves it (localStorage
//   "sb3ums.theme", a JSON string), so the site and the studio keep one choice. Each page's <head> applies the saved
//   theme before the first paint; this only wires the button.
// - a link to the id of a closed <details> (or of something inside one) opens it.
// Icons: Lucide 0.460.0 (ISC), the same set as docs/modstudio/vendor/lucide-0.460.0.
(function () {
  const KEY = 'sb3ums.theme';
  const A = 'viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"';
  const THEMES = [
    ['', 'Tema: ikuti sistem', `<svg ${A}><rect width="20" height="14" x="2" y="3" rx="2"/><line x1="8" x2="16" y1="21" y2="21"/><line x1="12" x2="12" y1="17" y2="21"/></svg>`],
    ['light', 'Tema: terang', `<svg ${A}><circle cx="12" cy="12" r="4"/><path d="M12 2v2"/><path d="M12 20v2"/><path d="m4.93 4.93 1.41 1.41"/><path d="m17.66 17.66 1.41 1.41"/><path d="M2 12h2"/><path d="M20 12h2"/><path d="m6.34 17.66-1.41 1.41"/><path d="m19.07 4.93-1.41 1.41"/></svg>`],
    ['dark', 'Tema: gelap', `<svg ${A}><path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z"/></svg>`],
  ];
  let current = '';
  try { const v = JSON.parse(localStorage.getItem(KEY) || '""'); if (v === 'light' || v === 'dark') current = v; } catch (_) { /* no storage */ }
  const apply = (t) => { if (t) document.documentElement.dataset.theme = t; else delete document.documentElement.dataset.theme; };
  const buttons = document.querySelectorAll('[data-theme-btn]');
  const paint = () => buttons.forEach((b) => {
    const k = THEMES.find((x) => x[0] === current) || THEMES[0];
    b.innerHTML = k[2];
    b.setAttribute('aria-label', k[1] + ' (klik untuk mengganti)');
    b.title = k[1];
  });
  apply(current);
  paint();
  buttons.forEach((b) => b.addEventListener('click', () => {
    current = THEMES[(THEMES.findIndex((x) => x[0] === current) + 1) % THEMES.length][0];
    try { localStorage.setItem(KEY, JSON.stringify(current)); } catch (_) { /* this visit only */ }
    apply(current);
    paint();
  }));

  const openFor = (hash) => {
    if (!hash || hash.length < 2) return;
    let el = null;
    try { el = document.getElementById(decodeURIComponent(hash.slice(1))); } catch (_) { return; }
    for (let d = el && el.closest('details'); d; d = d.parentElement && d.parentElement.closest('details')) d.open = true;
  };
  openFor(location.hash);
  window.addEventListener('hashchange', () => openFor(location.hash));
  document.addEventListener('click', (e) => {
    const a = e.target.closest && e.target.closest('a[href^="#"]');
    if (a) openFor(a.getAttribute('href'));
  });
})();
