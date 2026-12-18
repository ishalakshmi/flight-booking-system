/* Dark / light mode for all pages. Choice kept per browser (localStorage);
   default follows the operating system. Adds a toggle button to .aero-nav / .site-header. */
(() => {
  const KEY = 'aeroTheme';
  const root = document.documentElement;
  const stored = (() => { try { return localStorage.getItem(KEY); } catch { return null; } })();
  const prefersDark = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
  root.dataset.theme = stored || (prefersDark ? 'dark' : 'light');
  function addToggle() {
    const host = document.querySelector('.aero-nav .links, .aero-nav, .site-header .inner');
    if (!host || document.getElementById('theme-toggle')) return;
    const b = document.createElement('button');
    b.type = 'button';
    b.id = 'theme-toggle';
    b.className = 'theme-toggle';
    const label = () => {
      const dark = root.dataset.theme === 'dark';
      b.textContent = dark ? '☀' : '☾';
      b.title = b.ariaLabel = dark ? 'Switch to light mode' : 'Switch to dark mode';
    };
    b.addEventListener('click', () => {
      root.dataset.theme = root.dataset.theme === 'dark' ? 'light' : 'dark';
      try { localStorage.setItem(KEY, root.dataset.theme); } catch { /* storage unavailable */ }
      label();
    });
    label();
    host.appendChild(b);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', addToggle); else addToggle();
})();
