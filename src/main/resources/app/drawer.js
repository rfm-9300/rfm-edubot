/* The drawer every form and record opens in (#drawer): focus kept inside while open and given back on
   close, Escape, and the trail of drawers opened from one another that gives the head its way back.
   Settings → Appearance can have a feature's records and forms open as a page instead of at the side: the
   same drawer, laid over the page area with the menu and the top bar left usable (wiki/dashboard-ui.md). The browser's
   Back button steps back through the trail and closes the drawer: see "The browser's Back button" at the end. */

// Drawer content rendered after openDrawer() needs its own close buttons wired.
function bindDrawerClose(body) {
  $$('[data-close]', body).forEach(b => { b.onclick = () => closeDrawer({ dismissed: true }); });
}

// How a feature's records and forms open, chosen in Settings → Appearance and kept per browser, like the folded
// sidebar: 'side' is the drawer sliding in from the right (the default), 'page' lays it over the page area.
const DRAWER_MODE_KEY = 'ui:drawerMode';
let drawerModeNow = '';
function drawerMode() {
  if (!drawerModeNow) {
    try { drawerModeNow = localStorage.getItem(DRAWER_MODE_KEY) === 'page' ? 'page' : 'side'; } catch { drawerModeNow = 'side'; }
  }
  return drawerModeNow;
}
function setDrawerMode(mode) {
  drawerModeNow = mode === 'page' ? 'page' : 'side';
  try { localStorage.setItem(DRAWER_MODE_KEY, drawerModeNow); } catch { /* storage blocked: the choice lasts this visit */ }
}

// A page-style drawer starts under the top bar, which sticks to the window and wraps on narrow screens, so where
// it starts is measured, on opening and while the window resizes or scrolls. The menu's width is the CSS variable.
function placeDrawerPage() {
  const bar = $('.topbar');
  if (bar) $('#drawer').style.setProperty('--drawer-page-top', `${Math.max(0, Math.round(bar.getBoundingClientRect().bottom))}px`);
}
// A page-style drawer isn't modal: a click on blank space leaves focus on <body>, where Escape would never reach the
// drawer's own handler. So while one shows, Escape is heard on the whole document, unless it was already used (the
// drawer's handler, a tag being typed) or something above the page has it (the confirm dialog, the phone menu).
function pageEscape(e) {
  if (e.key !== 'Escape' || e.defaultPrevented || !drawerShowsPage()) return;
  if ($('#confirm')?.hidden === false || document.body.classList.contains('nav-open')) return;
  e.preventDefault();
  closeDrawer({ dismissed: true });
}
function watchDrawerPage(on) {
  const act = on ? 'addEventListener' : 'removeEventListener';
  window[act]('resize', placeDrawerPage);
  window[act]('scroll', placeDrawerPage, { passive: true });
  document[act]('keydown', pageEscape);
}
function drawerShowsPage() {
  const root = $('#drawer');
  return !!root && !root.hidden && root.classList.contains('drawer--page');
}
// A page-style drawer stands in for the page, so leaving by the menu or the search box closes it. Phones keep the
// full-screen drawer, which already covers the page.
function closePageDrawer() {
  if (drawerShowsPage()) closeDrawer({ dismissed: true, restoreFocus: false });
}

let drawerPrevFocus = null;
let drawerKeyHandler = null;
let drawerGen = 0;
// Drawers opened from another drawer (a client record, an invoice…) stack their opener here as
// { key, label, open }. The head shows the way back to the last one, and a drawer that closes itself
// after an action (save, mark paid, convert…) reopens it with fresh data. Closing by hand (×, scrim,
// Escape) clears the stack and goes back to the page.
let drawerTrail = [];
const trailTop = () => drawerTrail[drawerTrail.length - 1] || null;
// What a trail entry is called where it is a way back. `sub` says which part of the record it lands on (a project's tab).
const trailLabel = t => (t.sub ? `${t.label} · ${t.sub}` : t.label);
function openFrom(back, open) {
  if (back) drawerTrail.push(back);
  open();
}
// A link to the record the trail already goes back to would just loop.
const linksBackTo = key => trailTop()?.key === key;

function drawerFocusables(panel) {
  return [...panel.querySelectorAll('a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])')]
    .filter(el => !el.hidden && el.offsetParent !== null);
}

function closeDrawer(opts = {}) {
  const root = $('#drawer');
  if (root) {
    root.hidden = true;
    watchDrawerPage(false);
    if (drawerKeyHandler) {
      root.removeEventListener('keydown', drawerKeyHandler);
      drawerKeyHandler = null;
    }
  }
  if (opts.dismissed) drawerTrail = [];
  const back = drawerTrail.pop();
  if (back) {
    // The caller may open another drawer right after closing this one; only come back if it didn't.
    const gen = drawerGen;
    setTimeout(() => { if (drawerGen === gen && $('#drawer')?.hidden) back.open(); }, 0);
    // Asked for after the timer above, so the check runs once the opener has had its turn.
    settleDrawerHistory();
    return;
  }
  settleDrawerHistory();
  const prev = drawerPrevFocus;
  drawerPrevFocus = null;
  if (opts.restoreFocus !== false && prev && typeof prev.focus === 'function') prev.focus();
}

// Full page: the head's eyebrow is a breadcrumb saying where this page sits. First the list it opened over, whose
// link is the way back (closing the page); then each record it was opened from, a click on one going back to it;
// then what this is (the eyebrow's text: the kind and number), plain. The drawer's title stays the heading.
function renderDrawerCrumbs(el, text) {
  // A record redraws its eyebrow once it has loaded; a link the keyboard is on must not vanish from under it.
  const focused = el.contains(document.activeElement) ? document.activeElement.dataset.crumb : undefined;
  const ancestors = [labels[state.active] || STR.dashboardWord, ...drawerTrail.map(trailLabel)];
  const link = (label, i) => `<li><button class="drawer__crumb${i === 0 ? ' drawer__crumb--back' : ''}" type="button" data-crumb="${i}" title="${escapeHTML(label)}" aria-label="${escapeHTML(STR.clientBackAria({ name: label }))}">${escapeHTML(label)}</button></li>`;
  el.innerHTML = `<nav aria-label="${escapeHTML(STR.drawerCrumbsAria)}"><ol class="drawer__crumbs">${ancestors.map(link).join('')}${text ? `<li aria-current="page">${escapeHTML(text)}</li>` : ''}</ol></nav>`;
  $$('[data-crumb]', el).forEach(b => b.addEventListener('click', () => {
    const i = Number(b.dataset.crumb);
    if (i === 0) return closeDrawer({ dismissed: true });
    // The trail's entry i - 1 is the record to go back to; what was opened from it after goes with this page.
    const back = drawerTrail[i - 1];
    drawerTrail = drawerTrail.slice(0, i - 1);
    back.open();
  }));
  if (focused !== undefined) $(`[data-crumb="${focused}"]`, el)?.focus();
}

// Full page: one clear step back, an arrow beside the title. It goes to the record this page was opened from (the
// project's Issues tab, say), or to the list when it was opened from the list. The breadcrumb above can go further
// back, but it is small and says where you are; this says where one step goes. It is kept between redraws of the
// eyebrow, so the keyboard stays on it.
function renderDrawerUp(page) {
  const head = $('#drawer .drawer__head');
  let up = $('.drawer__up', head);
  if (!page) { up?.remove(); return; }
  if (!up) {
    up = document.createElement('button');
    up.type = 'button';
    up.className = 'iconbtn drawer__up';
    up.textContent = '←';
    up.addEventListener('click', () => {
      const back = trailTop();
      if (!back) return closeDrawer({ dismissed: true });
      drawerTrail.pop();
      back.open();
    });
    head.prepend(up);
  }
  const name = trailTop() ? trailLabel(trailTop()) : (labels[state.active] || STR.dashboardWord);
  const text = STR.clientBackAria({ name });
  up.title = text;
  up.setAttribute('aria-label', text);
}

function renderDrawerEyebrow(text) {
  const el = $('#drawer .drawer__eyebrow');
  if (!el) return;
  // The class is set before the drawer is shown, and records redraw their eyebrow once loaded, so ask the class, not `hidden`.
  const page = $('#drawer').classList.contains('drawer--page');
  renderDrawerUp(page);
  if (page) return renderDrawerCrumbs(el, text);
  const back = trailTop();
  if (!back) { el.textContent = text || STR.dashboardWord; return; }
  el.innerHTML = `<button class="drawer__back" type="button" aria-label="${escapeHTML(STR.clientBackAria({ name: trailLabel(back) }))}">${escapeHTML(trailLabel(back))}</button>`;
  $('.drawer__back', el).addEventListener('click', () => { drawerTrail.pop(); back.open(); });
}

// `opts.page: true` marks a feature's record, or its main form: with "Full page" chosen it fills the page area
// (except on phones, where every drawer is full screen). `page: false` keeps a drawer at the side whatever is
// chosen (the account, the bell, the company switcher). Left out, a drawer follows what is on screen: a quick
// action opened from a page-style record stays in the page instead of jumping to the side and back.
function openDrawer(title, body, wide = false, opts = {}) {
  const root = $('#drawer');
  const panel = $('.drawer__panel', root);
  const page = drawerMode() === 'page' && window.matchMedia('(min-width: 561px)').matches && (opts.page ?? drawerShowsPage());
  if (drawerKeyHandler) root.removeEventListener('keydown', drawerKeyHandler);
  if (root.hidden) drawerPrevFocus = document.activeElement;
  drawerGen += 1;
  panel.classList.toggle('drawer__panel--wide', wide);
  root.classList.toggle('drawer--page', page);
  // A quick action that only followed the page along (no `page` option) keeps its form to a comfortable width.
  root.classList.toggle('drawer--page-quick', page && opts.page === undefined);
  // A page-style drawer leaves the menu and the top bar usable, so it doesn't hold focus or hide the page from readers.
  panel.setAttribute('aria-modal', String(!page));
  if (page) placeDrawerPage();
  watchDrawerPage(page);
  renderDrawerEyebrow(opts.eyebrow);
  $('#drawer-title').textContent = title;
  $('#drawer-body').innerHTML = '';
  // A record's tags sit above its body, so they stay while the body redraws itself.
  if (opts.tags) $('#drawer-body').appendChild(tagStrip(opts.tags.kind, opts.tags.id));
  $('#drawer-body').appendChild(body);
  // The body is one element kept from drawer to drawer: without this a long record opens scrolled as far as the one before it was.
  $('#drawer-body').scrollTop = 0;
  root.hidden = false;
  $$('[data-close]', root).forEach(b => { b.onclick = () => closeDrawer({ dismissed: true }); });
  drawerKeyHandler = e => {
    if (e.key === 'Escape') { e.preventDefault(); closeDrawer({ dismissed: true }); return; }
    if (e.key !== 'Tab' || page) return;
    const list = drawerFocusables(panel);
    if (!list.length) return;
    const first = list[0];
    const last = list[list.length - 1];
    if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
    else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
  };
  root.addEventListener('keydown', drawerKeyHandler);
  requestAnimationFrame(() => {
    const preferred = body.querySelector('input, select, textarea, button');
    // Without scrolling: a record whose first button sits in its footer would otherwise open scrolled to the bottom.
    (preferred || drawerFocusables(panel)[0])?.focus({ preventScroll: true });
  });
  settleDrawerHistory();
  return drawerGen;
}

// ── The browser's Back button ─────────────────────────────────────────────────────────────────────────────────────
// While drawers are open the history holds one entry for each of them, on top of the entry they opened over, so Back
// steps back through the trail (the record a drawer was opened from) and, from the first drawer, closes it, instead of
// leaving for the view before. A record has no address of its own, so the entries carry the page's own URL and are
// told apart by their state:
//   { drawerBase: id }               the entry the first drawer opened over (level 0)
//   { drawerMarker: id, level: n }   the entry of the nth drawer of the trail (level n); the current one while it shows
// `id` is new each time a drawer opens over a view, so an entry left behind (a reload, Forward after Back closed its
// drawer) is never taken for a live one.
//
// Three rules come from the browser, and each cost a bug:
//  1. history.back() and go() are asynchronous, and a drawer is often closed and opened again in one go
//     (`closeDrawer(); openDrawer(…)`), so opening and closing never touch the history themselves: they ask for a
//     check (settleDrawerHistory), which runs after the tick, compares the drawers on screen with the entry the browser
//     is on and brings the history in line. Taking entries off waits a moment more (DRAWER_HISTORY_GRACE), so a drawer
//     closed and opened again after a short await doesn't make the browser travel back and forth.
//  2. Entries are added only on the click that opens a drawer. Chrome's history manipulation intervention marks an
//     entry skippable when the page adds it without a user action, and the Back button then jumps over every entry of
//     the page, leaving the app. A Back or Forward, ours too, cancels the user action for that purpose until the next
//     click, so nothing here may add an entry after travelling: going back only walks down the stack and reopens the
//     trail's drawer, and to swallow a Back (a confirmation is open) it goes forward again instead of pushing.
//  3. popstate also fires for a change of #view, so an entry counts only if its state names this drawer's id.
const DRAWER_HISTORY_GRACE = 300;
const drawerHist = { sid: '', seq: 0, popping: false, popTimer: 0, timer: 0, then: null };
const drawerIsOpen = () => { const root = $('#drawer'); return !!root && !root.hidden; };
// How deep the entry the browser is on is: 0 for the one the drawers opened over, n for the nth drawer's, -1 for any other.
const drawerHistLevel = (s = history.state) => {
  if (!drawerHist.sid || !s) return -1;
  if (s.drawerBase === drawerHist.sid) return 0;
  return s.drawerMarker === drawerHist.sid ? s.level : -1;
};
// How deep it should be: one for each drawer of the trail, and the one on screen.
const drawerWantLevel = () => (drawerIsOpen() ? drawerTrail.length + 1 : 0);

// Our own traversal: until the browser has landed the history can't be read or added to. A timer covers one that never
// reports back. (go(0) would reload the page.)
function drawerHistoryGo(delta) {
  if (!delta) return;
  drawerHist.popping = true;
  clearTimeout(drawerHist.popTimer);
  drawerHist.popTimer = setTimeout(drawerHistoryLanded, 500);
  history.go(delta);
}
function drawerHistoryLanded() {
  drawerHist.popping = false;
  clearTimeout(drawerHist.popTimer);
  const then = drawerHist.then;
  drawerHist.then = null;
  if (then) then();
  settleDrawerHistory();
}

function reconcileDrawerHistory(settled) {
  drawerHist.timer = 0;
  if (drawerHist.popping) return; // the landing asks again
  const want = drawerWantLevel();
  if (!want && !drawerHist.sid) return;
  if (want && drawerHistLevel() < 0) {
    // The first drawer over this view: its entry is marked, and the drawers' entries go above it.
    drawerHist.sid = `${Date.now().toString(36)}${++drawerHist.seq}`;
    history.replaceState({ drawerBase: drawerHist.sid }, '');
  }
  const at = drawerHistLevel();
  if (at < 0) { drawerHist.sid = ''; return; } // the browser moved on from the drawers' entries, and none is open
  if (at < want) {
    for (let level = at + 1; level <= want; level++) history.pushState({ drawerMarker: drawerHist.sid, level }, '');
    return;
  }
  if (at === want) { if (!want) drawerHist.sid = ''; return; }
  if (!settled) { drawerHist.timer = setTimeout(() => reconcileDrawerHistory(true), DRAWER_HISTORY_GRACE); return; }
  if (!want) drawerHist.sid = '';
  drawerHistoryGo(want - at);
}
function settleDrawerHistory() {
  clearTimeout(drawerHist.timer);
  drawerHist.timer = setTimeout(reconcileDrawerHistory, 0);
}

// Back was pressed with `have` drawers showing: the browser is now on the entry of level `at`, below it.
function backFromDrawer(at, have) {
  // Something above the drawer takes the Back first: a confirmation (it has no Escape either) or the phone menu.
  if ($('#confirm')?.hidden === false) return drawerHistoryGo(have - at);
  if (document.body.classList.contains('nav-open')) { $('#nav-scrim')?.click(); return drawerHistoryGo(have - at); }
  if (!at) return closeDrawer({ dismissed: true });
  // The drawer of level `at` is the opener the trail kept at position `at - 1`; what was opened from it goes with the others.
  const back = drawerTrail[at - 1];
  drawerTrail = drawerTrail.slice(0, at - 1);
  back.open();
}

function onDrawerPopState() {
  const own = drawerHist.popping; // the landing of our own traversal
  if (own) drawerHistoryLanded();
  const s = history.state || {}; // read after landing: what it ran may have replaced the entry
  const at = drawerHistLevel(s);
  if (at < 0) {
    // A marker left behind (Forward after Back closed its drawer, a view change that left one under it): nothing to show, step over it.
    if (s.drawerMarker) return drawerHistoryGo(-1);
    // Any other entry: Back or Forward left the drawers' entries, so the drawers go.
    if (drawerHist.sid && !own) { drawerHist.sid = ''; if (drawerIsOpen()) closeDrawer({ dismissed: true, restoreFocus: false }); }
    return;
  }
  if (own) return;
  const have = drawerWantLevel();
  if (at < have) backFromDrawer(at, have);
  else if (at > have) drawerHistoryGo(have - at); // Forward onto a drawer that is gone: back to where the drawers are
  else settleDrawerHistory();
}

// A view change (a menu link) while a drawer's entry is the current one takes that entry's place, so the history keeps no
// entry for drawers that are gone: from the drawers' first level it replaces it, from deeper it walks down to the first
// level and replaces that; landing on the view already shown just walks down to the entry the drawers opened over.
function setViewHash(tab) {
  const here = (location.hash || '').replace('#', '');
  // Mid-walk the address is a stop on the way, not where it will be: write the view's once the walk has landed. Unless
  // the address already is the view's, which is the app following the address (a hashchange), not asking to change it.
  if (drawerHist.popping) { if (here !== tab) drawerHist.then = () => setViewHash(tab); return; }
  const at = drawerHistLevel();
  if (at < 1) { location.hash = tab; return; }
  drawerHist.sid = '';
  if (here === tab) return drawerHistoryGo(-at);
  if (at > 1) { drawerHist.then = () => location.replace(`#${tab}`); drawerHistoryGo(1 - at); return; }
  location.replace(`#${tab}`);
}

// Called once from app.js init().
function initDrawerHistory() {
  // A reload keeps the state of the entry it happened on: a marker whose drawer is gone.
  if (history.state?.drawerMarker) history.replaceState(null, '');
  window.addEventListener('popstate', onDrawerPopState);
}
