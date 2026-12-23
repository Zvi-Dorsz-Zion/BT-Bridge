'use strict';
// ההדגמה בראש הדף: לשונית אחת בכל פעם, גם בחיצים במקלדת.
(() => {
  const demo = document.getElementById('demo'), tabs = [...demo.querySelectorAll('[role=tab]')];
  function pick(tab, focus) {
    demo.dataset.scene = tab.dataset.to;
    for (const t of tabs) {
      t.setAttribute('aria-selected', t === tab);
      t.tabIndex = t === tab ? 0 : -1;
    }
    if (focus) tab.focus();
  }
  tabs.forEach((tab, i) => {
    tab.addEventListener('click', () => pick(tab));
    tab.addEventListener('keydown', e => {
      // מימין לשמאל: חץ שמאלה הוא הבא.
      const step = { ArrowLeft: 1, ArrowRight: -1 }[e.key];
      if (step) { e.preventDefault(); pick(tabs[(i + step + tabs.length) % tabs.length], true); }
    });
  });
  pick(tabs[0]);
})();
