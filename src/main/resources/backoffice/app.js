/* The backoffice's shell, loaded last: loadAll() fetches the tenants and their stats for the sidebar,
   setView() switches between Tenants, Admins, Board, Passwords, Backups and Platform settings, and init()
   wires the top bar and starts it all. */

async function loadAll() {
  const [tenants, whatsAppSignup] = await Promise.all([
    api('/admin/api/tenants'),
    api('/admin/api/whatsapp/embedded-signup/config').catch(() => ({ enabled: false })),
  ]);
  state.tenants = tenants;
  state.whatsAppSignup = whatsAppSignup;
  state.stats = await statsFor(state.tenants.filter(t => t.status !== 'DELETED' || state.filter === 'DELETED'));
  renderSidebarStats();
}

// The sidebar's tenant count and KPIs show on every view, not only Tenants.
function renderSidebarStats() {
  const live = state.tenants.filter(t => t.status !== 'DELETED');
  $('#tenant-count').textContent = live.length;
  $('#kpi-active').textContent = state.tenants.filter(t => t.status === 'ACTIVE').length;
  $('#kpi-messages').textContent = live.reduce((sum, t) => sum + Number(state.stats[t.slug]?.messages || 0), 0);
  $('#meta-clock').textContent = new Date().toLocaleString(I18N.locale(), { hour: '2-digit', minute: '2-digit' });
}

async function statsFor(tenants) {
  const stats = await Promise.all(tenants.map(t => api(`/admin/api/tenants/${encodeURIComponent(t.slug)}/stats`).catch(() => null)));
  return Object.fromEntries(tenants.map((t, i) => [t.slug, stats[i] || {}]));
}

// Deleted tenants' stats are only fetched once their list is opened. Returns whether anything loaded.
async function loadDeletedStats() {
  const missing = state.tenants.filter(t => t.status === 'DELETED' && !state.stats[t.slug]);
  if (!missing.length) return false;
  Object.assign(state.stats, await statsFor(missing));
  return true;
}

const VIEWS = ['tenants', 'admins', 'board', 'vault', 'backups', 'settings'];

function setView(view) {
  if (!token) return;
  currentView = VIEWS.includes(view) ? view : 'tenants';
  stopBackupPolling();
  stopBoardRefresh();
  if (location.hash !== `#${currentView}`) location.hash = currentView;
  $$('.nav__item').forEach(a => {
    const active = a.dataset.view === currentView;
    a.classList.toggle('is-active', active);
    if (active) a.setAttribute('aria-current', 'page');
    else a.removeAttribute('aria-current');
  });
  const leaf = $('.crumb__leaf');
  if (leaf) {
    leaf.textContent = { settings: T.platformSettings.nav, admins: T.admins.nav, board: T.board.nav, vault: T.vault.nav, backups: T.backups.nav }[currentView] || T.heroTitle;
    const icon = getComputedStyle($(`.nav__item[data-view="${currentView}"]`)).getPropertyValue('--nav-icon');
    if (icon) leaf.style.setProperty('--nav-icon', icon);
  }
  updateWorkspace(leaf.textContent, currentView === 'tenants');
  window.scrollTo(0, 0);
  const btnNew = $('#btn-new');
  if (btnNew) btnNew.hidden = currentView !== 'tenants';
  if (currentView === 'settings') renderPlatformSettings();
  else if (currentView === 'admins') renderAdmins();
  else if (currentView === 'board') renderBoard();
  else if (currentView === 'vault') renderVault();
  else if (currentView === 'backups') renderBackups();
  else renderTenants();
}

// The desktop platform shell folds to the same compact icon rail as /app. Its state stays separate
// so an operator can keep the data-rich dashboard open while using a narrow backoffice rail.
const BACKOFFICE_SIDEBAR_COLLAPSED_KEY = 'ui:backofficeSidebarCollapsed';
function paintSidebarCollapsed(collapsed) {
  document.body.classList.toggle('sidebar-collapsed', collapsed);
  const button = $('#btn-sidebar');
  const label = collapsed ? T.sidebarExpand : T.sidebarCollapse;
  button.setAttribute('aria-expanded', String(!collapsed));
  button.setAttribute('aria-label', label);
  button.title = label;
  $$('.nav__item').forEach(item => {
    const navLabel = $('.nav__label', item)?.textContent?.trim();
    if (navLabel) item.title = navLabel;
  });
}
function wireSidebarToggle() {
  let collapsed = false;
  try { collapsed = localStorage.getItem(BACKOFFICE_SIDEBAR_COLLAPSED_KEY) === '1'; } catch { /* storage blocked: start open */ }
  paintSidebarCollapsed(collapsed);
  $('#btn-sidebar').addEventListener('click', () => {
    collapsed = !collapsed;
    try { localStorage.setItem(BACKOFFICE_SIDEBAR_COLLAPSED_KEY, collapsed ? '1' : '0'); } catch { /* keep it for this page only */ }
    paintSidebarCollapsed(collapsed);
  });
}

async function init() {
  if (handleOAuthPopup()) return;
  I18N.applyDom(document);
  wireSidebarToggle();
  initWorkspace({
    actions: () => [{ id: 'tenants', label: T.newTenant, run: () => tenantForm() }],
    searches: query => [{ id: 'tenants', label: `${T.heroTitle} · ${query}`, run: () => {
      $('#search').value = state.search = query;
      state.filter = 'all';
      setView('tenants');
    } }],
  });
  $('#btn-new').addEventListener('click', () => tenantForm());
  // Phones log out from the menu (#nav-logout); the top bar's button is for wider screens.
  $('#btn-logout').addEventListener('click', () => signOut());
  $('#nav-logout').addEventListener('click', () => signOut());
  $('#search').addEventListener('input', e => { state.search = e.target.value; if (currentView === 'tenants') renderTenants(); });
  $$('.nav__item[data-view]').forEach(a => a.addEventListener('click', e => {
    e.preventDefault();
    setView(a.dataset.view);
  }));
  window.addEventListener('hashchange', () => {
    if (!token) return;
    const view = location.hash.replace(/^#/, '') || 'tenants';
    if (view !== currentView) setView(view);
  });
  document.addEventListener('keydown', e => {
    if ($('dialog[open]')) return;
    // A confirm opened from a drawer closes alone, as a cancel, so the drawer behind it stays.
    if (e.key === 'Escape') {
      const confirm = $('#confirm');
      if (!confirm.hidden) $('[data-confirm-cancel]', confirm).click();
      else closeDrawer();
    }
  });
  if (!token) return renderLogin();
  try {
    await loadAll();
    const view = location.hash.replace(/^#/, '') || 'tenants';
    setView(view);
  } catch (e) {
    if (token) workspaceFailure(T.heroTitle, () => location.reload());
  }
}

init();
