// Darstellung sofort beim Laden anwenden (vor dem ersten Zeichnen, kein Aufblitzen).
// Gespeichert wird am Server pro Benutzer; hier liegt eine Kopie im Browser.
(function () {
  const KEY = 'radspur-ui';
  function onColor(hex) {
    const c = [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16) / 255)
      .map(v => v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
    const l = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    return l > 0.4 ? '#111111' : '#ffffff'; // Schrift auf der Buttonfarbe lesbar halten
  }
  function apply(s) {
    s = s || {};
    const html = document.documentElement;
    if (s.theme === 'light' || s.theme === 'dark') html.dataset.theme = s.theme; else delete html.dataset.theme;
    html.dataset.style = s.style === 'ios' ? 'ios' : 'standard';
    if (/^#[0-9a-f]{6}$/.test(s.accent || '')) {
      html.style.setProperty('--accent', s.accent);
      html.style.setProperty('--on-accent', onColor(s.accent));
    } else {
      html.style.removeProperty('--accent');
      html.style.removeProperty('--on-accent');
    }
  }
  window.radspurUI = {
    apply,
    save(s) { apply(s); try { localStorage.setItem(KEY, JSON.stringify(s)); } catch (e) { /* privat/gesperrt */ } },
  };
  try { apply(JSON.parse(localStorage.getItem(KEY) || 'null')); } catch (e) { apply(null); }
})();
