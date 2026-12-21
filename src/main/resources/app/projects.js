/* Projects (/app → Projects): the company's projects as a list or a timeline, a project's record (schedule,
   diary, photos, issues, changes, measurements and contract), its form, the phases editor, progress updates
   and the link the client follows the project from. */

const PROJECT_FILTERS = {
  active: p => p.status === 'ACTIVE' || p.status === 'ON_HOLD',
  planning: p => p.status === 'PLANNING',
  done: p => p.status === 'COMPLETED' || p.status === 'CANCELLED',
  all: () => true,
};

// While it runs a project shows its health; otherwise its status.
const projectStatePill = p => (p.status === 'ACTIVE' ? projectHealthPill(p.health) : projectStatusPill(p.status));

function projectColumns() {
  return [
    {
      id: 'name', label: BLD.thProject,
      cell: p => `<td class="name long"><div class="tbl__title"><span>${escapeHTML(p.name)}</span><span class="tbl__aside">${projectStatePill(p)}</span></div><div class="sub">${escapeHTML([p.number, p.clientName].filter(Boolean).join(' · '))}</div></td>`,
    },
    { id: 'progress', label: BLD.thProgress, cell: p => `<td${cellLabel(BLD.thProgress)}>${progressCellHtml(p.progressPct, p.status === 'ACTIVE' ? p.plannedPct : null, projectTone(p))}</td>` },
    { id: 'schedule', label: BLD.thSchedule, cell: p => `<td class="nowrap"${cellLabel(BLD.thSchedule)}>${p.status === 'ACTIVE' ? scheduleHtml(p.scheduleDays) : '<span class="muted">—</span>'}</td>` },
    {
      id: 'end', label: BLD.thEnd,
      cell: p => {
        const end = p.actualEnd || p.revisedEnd;
        const when = !p.actualEnd && end && p.status !== 'CANCELLED' ? `<div class="sub">${escapeHTML(relDay(end))}</div>` : '';
        return `<td class="mono nowrap"${cellLabel(BLD.thEnd)}>${escapeHTML(end ? fmtDay(end) : '—')}${when}</td>`;
      },
    },
    { id: 'contract', label: BLD.thContract, head: 'right', cell: p => `<td class="num nowrap"${cellLabel(BLD.thContract)}>${fmtEUR(p.currentContractEur)}</td>` },
    { id: 'status', label: BLD.thStatus, cell: p => `<td class="tbl__stack-hide"${cellLabel(BLD.thStatus)}>${projectStatePill(p)}</td>` },
    ...tagsColumnIfUsed('projects'),
  ];
}

function renderProjects(root) {
  const all = state.projects;
  const filter = PROJECT_FILTERS[state.projectsFilter] ? state.projectsFilter : 'active';
  const q = foldText(state.search);
  // The filter chips' counts follow the tag picked; the figures above and the empty state read every project.
  const tagged = all.filter(p => matchesTagFilter('projects', p.id));
  const shown = tagged.filter(PROJECT_FILTERS[filter])
    .filter(p => !q || foldText(`${p.number} ${p.name} ${p.clientName || ''} ${p.address || ''} ${p.managerName || ''} ${tagsText('projects', p.id)}`).includes(q));
  const active = all.filter(p => p.status === 'ACTIVE');
  const behind = active.filter(p => p.health === 'AT_RISK' || p.health === 'DELAYED');
  const stats = [
    { label: BLD.statActive, value: active.length },
    { label: BLD.statBehind, value: behind.length },
    hasModule('site-issues') ? { label: BLD.statOpenIssues, value: all.reduce((n, p) => n + (p.openIssues || 0), 0) } : null,
    hasModule('measurements')
      ? { label: BLD.statToInvoice, value: fmtEUR(all.reduce((n, p) => n + Number(p.toInvoiceEur || 0), 0)) }
      : { label: BLD.statContracts, value: fmtEUR(active.reduce((n, p) => n + Number(p.currentContractEur || 0), 0)) },
  ].filter(Boolean);
  const view = state.projectsView === 'timeline' ? 'timeline' : 'list';
  const views = ['list', 'timeline'].map(v => `<button class="btn btn--sm${view === v ? ' btn--primary' : ''}" type="button" data-projects-view="${v}">${escapeHTML(bt(`view.${v}`))}</button>`).join('');
  const chips = Object.keys(PROJECT_FILTERS).map(f => {
    const n = tagged.filter(PROJECT_FILTERS[f]).length;
    return `<button class="chip${filter === f ? ' is-on' : ''}" type="button" data-projects-filter="${f}">${escapeHTML(bt(`filter.${f}`))}${n ? `<span class="chip__count">${n}</span>` : ''}</button>`;
  }).join('') + tagFilterHtml('projects') + (view === 'list' ? columnOrderButton('projects') : '');
  let panel;
  if (view === 'timeline') {
    // A bar is the plan, moved by approved changes, which the progress and today are read against; a finished
    // project's is the time it took.
    const rows = shown.map(p => {
      const took = p.status === 'COMPLETED' && p.actualStart && p.actualEnd;
      return {
        label: p.name,
        sub: [p.number, p.clientName].filter(Boolean).join(' · '),
        start: took ? p.actualStart : (p.plannedStart || p.actualStart),
        end: took ? p.actualEnd : (p.revisedEnd || p.actualEnd),
        pct: p.progressPct,
        tone: projectTone(p),
        open: p.id,
      };
    });
    const gantt = ganttHtml(rows, BLD.thProject);
    panel = bldPanel({ title: BLD.portfolio, tag: shown.length, views, tools: chips, body: gantt ? `<div class="panel__body">${gantt}</div>` : bldEmptyHtml(BLD.timelineEmpty, BLD.timelineEmptyDesc) });
  } else {
    const columns = orderedColumns('projects', projectColumns());
    panel = bldPanel({
      title: BLD.portfolio,
      tag: shown.length,
      views,
      tools: chips,
      head: columnsHead(columns, 'projects'),
      rows: shown.map(p => `<tr class="conversation-row${p.health === 'DELAYED' ? ' is-overdue' : p.status === 'COMPLETED' ? ' is-paid' : ''}" data-project="${escapeHTML(p.id)}" tabindex="0">${columnCells(columns, p)}</tr>`).join(''),
      empty: all.length ? BLD.emptyFilter : BLD.empty,
      emptyDesc: all.length ? '' : (hasModule('quotes') ? BLD.emptyDescQuote : BLD.emptyDesc),
    });
  }
  root.innerHTML = hero(labels.projects, BLD.desc, statCards(stats)) + panel;
  if (view === 'list') wireColumnOrder(root, 'projects', projectColumns());
  wireTagFilter(root, 'projects');
  $$('[data-projects-view]', root).forEach(b => b.addEventListener('click', () => { state.projectsView = b.dataset.projectsView; render(); }));
  $$('[data-projects-filter]', root).forEach(b => b.addEventListener('click', () => { state.projectsFilter = b.dataset.projectsFilter; render(); }));
  $$('[data-project]', root).forEach(row => {
    row.addEventListener('click', () => openProjectDrawer(row.dataset.project));
    row.addEventListener('keydown', e => { if (e.key === 'Enter') openProjectDrawer(row.dataset.project); });
  });
  $$('[data-gantt-open]', root).forEach(b => b.addEventListener('click', () => openProjectDrawer(b.dataset.ganttOpen)));
}

// ── A project's record ───────────────────────────────────────────────────────────────────────────

let projectRecord = null;

// A project's costs are its bills (payments) and its hours (the time clock), and what its orders commit (purchasing).
const projectCostsOn = () => hasModule('payments') || hasModule('timesheets') || hasModule('suppliers');

async function loadProjectRecord(id) {
  const base = '/app/api/building';
  const q = `projectId=${encodeURIComponent(id)}`;
  const [project, diary, photos, issues, changes, measurements, costs, reports, snags, handovers, dossier] = await Promise.all([
    api(`${base}/projects/${encodeURIComponent(id)}`),
    hasModule('site-diary') ? api(`${base}/diary?${q}`).catch(() => []) : [],
    api(`${base}/projects/${encodeURIComponent(id)}/photos`).catch(() => []),
    hasModule('site-issues') ? api(`${base}/issues?${q}`).catch(() => []) : [],
    hasModule('change-orders') ? api(`${base}/changes?${q}`).catch(() => []) : [],
    hasModule('measurements') ? api(`${base}/measurements?${q}`).catch(() => []) : [],
    projectCostsOn() ? api(`${base}/projects/${encodeURIComponent(id)}/costs`).catch(() => null) : null,
    api(`${base}/projects/${encodeURIComponent(id)}/reports`).catch(() => []),
    hasModule('site-issues') ? api(`${base}/projects/${encodeURIComponent(id)}/walkthroughs`).catch(() => undefined) : undefined,
    api(`${base}/projects/${encodeURIComponent(id)}/handovers`).catch(() => undefined),
    api(`${base}/projects/${encodeURIComponent(id)}/dossier`).catch(() => undefined),
  ]);
  return { project, diary, photos, issues, changes, measurements, costs, reports, snags, handovers, dossier };
}

async function openProjectDrawer(id, tab) {
  const known = state.projects.find(p => p.id === id);
  const body = document.createElement('div');
  body.className = 'record';
  body.innerHTML = `<p class="hint">${escapeHTML(CRM.loading)}</p>`;
  const eyebrow = p => [BLD.eyebrow, p?.number].filter(Boolean).join(' · ');
  const gen = openDrawer(known?.name || CRM.loading, body, true, { page: true, eyebrow: eyebrow(known), tags: { kind: 'projects', id } });
  let record;
  try { record = await loadProjectRecord(id); } catch { record = null; }
  if (gen !== drawerGen) return;
  if (!record?.project) { closeDrawer({ dismissed: true }); return toast(STR.loadFailed); }
  const keep = projectRecord?.project?.id === id ? projectRecord.tab : null;
  projectRecord = { ...record, el: body, tab: tab || keep || 'schedule' };
  sgAdopt(id, record.snags);
  hoAdopt(id, record.handovers);
  dzAdopt(id, record.dossier);
  $('#drawer-title').textContent = record.project.name;
  renderDrawerEyebrow(eyebrow(record.project));
  renderProjectRecord();
}

// Opens [open] from the record, so it comes back here (same tab, fresh data) once it saves.
function openFromProject(open) {
  const r = projectRecord;
  openFrom(r ? projectTrailEntry(r.project, r.tab) : null, open);
}

function projectSinceLine(p) {
  const end = p.actualEnd || p.revisedEnd;
  if (p.status === 'COMPLETED') return bt('record.finished', { date: fmtDay(p.actualEnd || end) });
  if (p.status === 'CANCELLED') return projectStatusLabel(p.status);
  const parts = [];
  if (p.actualStart) parts.push(bt('record.started', { date: fmtDay(p.actualStart) }));
  else if (p.plannedStart) parts.push(bt('record.starts', { date: fmtDay(p.plannedStart) }));
  if (end) parts.push(bt('record.ends', { date: fmtDay(end), when: relDay(end) }));
  if (p.changeDays) parts.push(bt('record.changeDays', { n: p.changeDays }));
  return parts.join(' · ') || bt('record.noDates');
}

function projectKpiCells(r) {
  const p = r.project;
  const cells = [{
    label: BLD.kpiProgress,
    value: `${p.progressPct}%`,
    sub: p.status === 'ACTIVE' && p.plannedPct != null ? bt('planPct', { pct: p.plannedPct }) : projectStatusLabel(p.status),
    tone: { AT_RISK: 'warn', DELAYED: 'bad' }[p.health] || '',
  }];
  if (p.status === 'ACTIVE' && p.scheduleDays != null) {
    cells.push({ label: BLD.kpiSchedule, value: scheduleText(p.scheduleDays), sub: p.revisedEnd ? bt('record.endsShort', { date: fmtDay(p.revisedEnd) }) : '', tone: p.scheduleDays < 0 ? (p.health === 'DELAYED' ? 'bad' : 'warn') : '' });
  }
  cells.push({
    label: BLD.kpiContract,
    value: fmtEUR(p.currentContractEur),
    sub: p.changesEur ? bt('record.withChanges', { amount: fmtEUR(p.changesEur) }) : (p.contractEur ? bt('record.baseContract') : bt('record.noContract')),
  });
  if (hasModule('measurements')) {
    const pct = p.currentContractEur ? Math.round((p.measuredEur / p.currentContractEur) * 100) : 0;
    cells.push({ label: BLD.kpiMeasured, value: fmtEUR(p.measuredEur), sub: p.toInvoiceEur ? bt('record.toInvoice', { amount: fmtEUR(p.toInvoiceEur) }) : bt('record.ofContract', { pct }), tone: p.toInvoiceEur ? 'info' : '' });
  } else if (hasModule('site-issues')) {
    cells.push({ label: BLD.kpiIssues, value: String(p.openIssues), sub: p.overdueIssues ? bt('record.overdueN', { n: p.overdueIssues }) : bt('record.noneOverdue'), tone: p.overdueIssues ? 'bad' : '' });
  }
  return cells;
}

function projectAttention(r) {
  const p = r.project;
  const items = [];
  p.phases.filter(ph => ph.state === 'LATE').forEach(ph => items.push({
    tone: 'bad', title: bt('attn.latePhase', { name: ph.name }), detail: bt('attn.latePhaseDetail', { done: ph.progressPct, plan: ph.plannedPct ?? 100 }), open: `phase:${ph.id}`,
  }));
  r.issues.filter(i => i.overdue).forEach(i => items.push({ tone: 'bad', title: bt('attn.overdueIssue', { title: i.title }), detail: [i.number, i.assigneeName].filter(Boolean).join(' · '), when: relDay(i.dueDate), open: `issue:${i.id}` }));
  r.changes.filter(c => c.status === 'SENT').forEach(c => items.push({ tone: 'warn', title: bt('attn.changeWaiting', { title: c.title }), detail: c.number, amount: c.signedEur, open: `change:${c.id}` }));
  r.measurements.filter(m => m.status === 'APPROVED').forEach(m => items.push({ tone: 'info', title: bt('attn.measurementToInvoice', { n: m.number }), detail: fmtDay(m.periodEnd), amount: m.netEur, open: `measurement:${m.id}` }));
  if (p.status === 'COMPLETED' && p.retentionHeldEur > 0 && hasModule('invoices') && p.clientId) {
    items.push({ tone: 'info', title: bt('attn.retention'), detail: bt('attn.retentionDetail'), amount: p.retentionHeldEur, open: 'act:retention' });
  }
  if (hasModule('site-diary') && p.status === 'ACTIVE') {
    const last = p.lastDiaryDay;
    const quiet = !last || Math.round((dayKeyDate(todayKey()) - dayKeyDate(last)) / 86400000) >= DIARY_QUIET_DAYS;
    if (quiet) items.push({ tone: 'warn', title: bt('attn.noDiary'), detail: last ? bt('attn.lastDiary', { when: relDay(last) }) : bt('attn.noDiaryYet'), open: 'act:diary' });
  }
  return items;
}

// A project's record has up to eighteen sections, too many for one strip that scrolls sideways. They sit in groups:
// the first row names the groups, the second the tabs of the open one. A group left with one tab (a module is off,
// or History) shows as that tab, with no second row. Labels and counts are functions: they read the company's
// labels and the loaded record when the tabs are drawn, and `projectTrailEntry` asks for a tab's label when a page
// opened from it needs to say where its way back goes.
const PROJECT_TABS = {
  schedule: { label: () => bt('tab.schedule'), n: r => r.project.phaseCount },
  activities: { label: () => bt('tab.activities'), n: r => planCount(r) },
  tasks: { label: () => bt('tab.tasks'), n: r => ptkOpenCount(r) },
  meetings: { label: () => bt('tab.meetings'), n: r => mtgCount(r) },
  drawings: { label: () => dwgT('tab'), n: r => dwgCount(r) },
  diary: { label: () => labels['site-diary'], on: () => hasModule('site-diary'), n: r => r.diary.length },
  photos: { label: () => bt('tab.photos'), n: r => r.photos.length },
  reports: { label: () => bt('tab.reports'), n: r => r.reports.length },
  issues: { label: () => labels['site-issues'], on: () => hasModule('site-issues'), n: r => r.issues.filter(i => i.status === 'OPEN' || i.status === 'IN_PROGRESS').length },
  quality: { label: () => bt('quality.tab'), on: () => hasModule('site-issues'), n: r => qcOpenCount(r) },
  snags: { label: () => sgT('tab'), on: () => hasModule('site-issues'), n: r => sgOpenCount(r) },
  handover: { label: () => hoT('tab'), n: r => hoTabCount(r) },
  purchasing: { label: () => bt('procurement.tab'), on: () => hasModule('suppliers'), n: r => prcOpenCount(r) },
  changes: { label: () => labels['change-orders'], on: () => hasModule('change-orders'), n: r => r.changes.length },
  measurements: { label: () => labels.measurements, on: () => hasModule('measurements'), n: r => r.measurements.length },
  costs: { label: () => bt('tab.costs'), on: () => projectCostsOn(), n: () => 0 },
  contract: { label: () => bt('tab.contract'), n: r => r.project.contract.length },
  history: { label: () => ACT.historyTitle, n: () => 0 },
};
const PROJECT_TAB_GROUPS = [
  { id: 'plan', label: () => bt('tab.group.plan'), tabs: ['schedule', 'activities', 'tasks', 'meetings', 'drawings'] },
  { id: 'site', label: () => bt('tab.group.site'), tabs: ['diary', 'photos', 'reports'] },
  { id: 'quality', label: () => bt('tab.group.quality'), tabs: ['issues', 'quality', 'snags', 'handover'] },
  { id: 'money', label: () => bt('tab.group.money'), tabs: ['purchasing', 'changes', 'measurements', 'costs', 'contract'] },
  { id: 'history', label: () => ACT.historyTitle, tabs: ['history'] },
];
const projectTabLabel = id => PROJECT_TABS[id]?.label() || '';

// The groups with at least one tab this company has, each with the ids of those tabs.
function projectTabGroups() {
  return PROJECT_TAB_GROUPS.map(g => ({ ...g, ids: g.tabs.filter(id => PROJECT_TABS[id].on?.() ?? true) })).filter(g => g.ids.length);
}

function projectTabs(r) {
  const groups = projectTabGroups();
  if (!groups.some(g => g.ids.includes(r.tab))) r.tab = 'schedule';
  const open = groups.find(g => g.ids.includes(r.tab));
  const tab = id => [id, projectTabLabel(id), PROJECT_TABS[id].n(r)];
  const chip = (attr, label, n, on) => `<button class="chip${on ? ' is-on' : ''}" type="button" role="tab" aria-selected="${on}" ${attr}>${escapeHTML(label)}${n ? `<span class="chip__count">${n}</span>` : ''}</button>`;
  const top = groups.map(g => {
    if (g.ids.length === 1) { const [id, label, n] = tab(g.ids[0]); return chip(`data-record-tab="${id}"`, label, n, g === open); }
    return chip(`data-record-group="${g.id}"`, g.label(), 0, g === open);
  }).join('');
  const sub = open.ids.length > 1 ? recordTabsHtml(open.ids.map(tab), r.tab, { cls: 'chip-tabs--sub', label: open.label() }) : '';
  return `<div class="record__tabs"><div class="chip-tabs chip-tabs--groups" role="tablist" aria-label="${escapeHTML(bt('tab.sectionsAria'))}">${top}</div>${sub}</div>`;
}

function projectSchedulePane(r) {
  const p = r.project;
  if (!p.phases.length) {
    return `<div class="record__stack"><div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(BLD.phasesEmpty)}</p><p class="empty__desc">${escapeHTML(BLD.phasesEmptyDesc)}</p>
      <div class="empty__actions"><button class="btn btn--sm btn--primary" type="button" data-project-act="phases"><span class="btn__plus">+</span> ${escapeHTML(BLD.phasesAdd)}</button><button class="btn btn--sm" type="button" data-project-act="progress">${escapeHTML(BLD.progressUpdate)}</button></div></div></div></div>`;
  }
  const gantt = ganttHtml(p.phases.map(ph => ({
    label: ph.name,
    sub: `${phaseStateLabel(ph.state)} · ${ph.progressPct}%`,
    start: ph.plannedStart,
    end: ph.plannedEnd,
    pct: ph.progressPct,
    tone: PHASE_TONES[ph.state],
    open: ph.id,
  })), BLD.thPhase);
  const rows = p.phases.map(ph => `<tr class="conversation-row${ph.state === 'DONE' ? ' is-paid' : ph.state === 'LATE' ? ' is-overdue' : ''}" data-phase="${escapeHTML(ph.id)}" tabindex="0">
    <td class="name long">${escapeHTML(ph.name)}<div class="sub mono">${escapeHTML(ph.plannedStart && ph.plannedEnd ? `${fmtDay(ph.plannedStart)} – ${fmtDay(ph.plannedEnd)}` : BLD.noDates)}</div></td>
    <td${cellLabel(BLD.thProgress)}>${progressCellHtml(ph.progressPct, ph.state === 'DONE' ? null : ph.plannedPct, PHASE_TONES[ph.state])}</td>
    <td${cellLabel(BLD.thStatus)}>${phaseStatePill(ph.state)}</td>
  </tr>`).join('');
  return `<div class="record__stack">
    <section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(BLD.scheduleTitle)} <span class="tag">${p.phases.length}</span></h2>
      <div class="panel__tools"><button class="btn btn--sm btn--ghost" type="button" data-project-act="phases">${escapeHTML(BLD.phasesEdit)}</button></div></header>
      ${gantt ? `<div class="panel__body">${gantt}</div>` : ''}
    </section>
    <div class="panel"><div class="tbl-wrap"><table class="tbl tbl--stack"><thead><tr><th>${escapeHTML(BLD.thPhase)}</th><th>${escapeHTML(BLD.thProgress)}</th><th>${escapeHTML(BLD.thStatus)}</th></tr></thead><tbody>${rows}</tbody></table></div></div>
    <p class="hint">${escapeHTML(BLD.scheduleHint)}</p>
  </div>`;
}

const marginText = (eur, pct) => (pct == null ? fmtEUR(eur) : `${fmtEUR(eur)} · ${fmtPct(pct)}%`);

// What the project earns, costs and leaves: the bills linked to it and the hours clocked at its sites.
function projectCostsPane(r) {
  const c = r.costs;
  if (!c) return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p></div></div>`;
  const used = c.budgetUsedPct;
  const budget = c.costBudgetEur != null
    ? `<div class="progress-cell">${progressBarHtml(Math.min(100, used ?? 0), null, used > 100 ? 'bad' : used > 90 ? 'warn' : 'accent')}<span class="progress-cell__label">${escapeHTML(bt('costs.ofBudget', { pct: fmtPct(used ?? 0), budget: fmtEUR(c.costBudgetEur) }))}</span></div>`
    : `<p class="hint">${escapeHTML(bt('costs.noBudget'))}</p>`;
  const summary = `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(bt('costs.marginTitle'))}</h2>
      <div class="panel__tools"><button class="btn btn--sm btn--ghost" type="button" data-project-act="edit">${escapeHTML(bt('costs.setUp'))}</button></div></header>
    <div class="panel__body record__stack">
      ${dashFacts([
        [bt('costs.contract'), fmtEUR(c.currentContractEur)],
        [bt('costs.total'), fmtEUR(c.totalCostEur)],
        [bt('costs.expected'), marginText(c.expectedMarginEur, c.expectedMarginPct)],
        [bt('costs.toDate'), marginText(c.marginToDateEur, c.marginToDatePct)],
      ], true)}
      ${budget}
      ${dashFacts([[bt('costs.measured'), fmtEUR(c.measuredEur)], [bt('costs.invoiced'), fmtEUR(c.invoicedEur)], [bt('costs.received'), fmtEUR(c.receivedEur)]], true)}
    </div></section>`;
  return `<div class="record__stack">${summary}${projectForecastHtml(c.forecast)}${projectBillsHtml(c.bills)}${projectHoursHtml(c.labour)}<p class="hint">${escapeHTML(bt('costs.hint'))}</p></div>`;
}

function projectBillsHtml(bills) {
  if (!bills) return '';
  const add = `<button class="btn btn--sm" type="button" data-project-act="bill"><span class="btn__plus">+</span> ${escapeHTML(bt('costs.billNew'))}</button>`;
  if (!bills.payments.length) {
    return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(bt('costs.billsTitle'))}</h2></header>
      <div class="empty"><p class="empty__title">${escapeHTML(bt('costs.billsEmpty'))}</p><p class="empty__desc">${escapeHTML(bt('costs.billsEmptyDesc'))}</p><div class="empty__actions">${add}</div></div></section>`;
  }
  const payees = bills.byPayee.map(x => `<tr><td class="name long">${escapeHTML(x.name || '—')}</td><td class="num">${x.count}</td>
    <td class="num nowrap">${fmtEUR(x.paidEur)}</td><td class="num nowrap">${fmtEUR(x.totalEur - x.paidEur)}</td><td class="num nowrap">${fmtEUR(x.totalEur)}</td></tr>`).join('');
  const rows = bills.payments.map(pay => `<tr class="conversation-row${pay.status === 'PAID' ? ' is-paid' : pay.status === 'OVERDUE' ? ' is-overdue' : ''}" data-record-open="payment:${escapeHTML(pay.id)}">
    <td class="id">${escapeHTML(pay.number)}</td><td class="long">${escapeHTML(pay.payeeName || '—')}</td><td class="mono nowrap">${escapeHTML(fmtDay(pay.dueDate))}</td>
    <td>${paymentPill(pay.status)}</td><td class="num nowrap">${fmtEUR(pay.totalEur)}</td></tr>`).join('');
  return recordTable([[bt('costs.thPayee')], [bt('costs.thBills'), 'right'], [bt('costs.thPaid'), 'right'], [bt('costs.thToPay'), 'right'], [bt('costs.thTotal'), 'right']], payees, { title: bt('costs.billsTitle'), count: bills.byPayee.length })
    + recordTable([[CRM.payments.thNumber], [CRM.payments.thPayee], [CRM.payments.thDueDate], [CRM.payments.thStatus], [CRM.payments.thTotal, 'right']], rows, { title: bt('costs.billsList'), count: bills.payments.length })
    + `<div class="record__pane-foot">${add}</div>`;
}

function projectHoursHtml(labour) {
  if (!labour) return '';
  const head = `<header class="panel__head"><h2 class="panel__title">${escapeHTML(bt('costs.hoursTitle'))}${labour.hours ? ` <span class="tag">${escapeHTML(bt('costs.hoursN', { n: fmtQty(labour.hours) }))}</span>` : ''}</h2></header>`;
  if (!labour.sites.length) {
    return `<section class="panel">${head}<div class="empty"><p class="empty__title">${escapeHTML(bt('costs.noSites'))}</p><p class="empty__desc">${escapeHTML(bt('costs.noSitesDesc'))}</p>
      <div class="empty__actions"><button class="btn btn--sm" type="button" data-project-act="edit">${escapeHTML(bt('costs.chooseSites'))}</button></div></div></section>`;
  }
  const facts = [bt('costs.sitesLine', { names: labour.sites.map(s => s.name).join(', ') }), labour.rateEur != null ? bt('costs.rateLine', { rate: fmtEUR(labour.rateEur) }) : bt('costs.noRate')].join(' · ');
  const rows = labour.byEmployee.map(e => `<tr><td class="name long">${escapeHTML(e.name || '—')}</td><td class="num">${escapeHTML(bt('costs.hoursN', { n: fmtQty(e.hours) }))}</td>
    <td class="num nowrap">${e.costEur != null ? fmtEUR(e.costEur) : '—'}</td></tr>`).join('');
  return `<section class="panel">${head}<div class="panel__body"><p class="hint">${escapeHTML(facts)}</p></div>
    ${rows ? `<div class="tbl-wrap"><table class="tbl"><thead><tr><th>${escapeHTML(bt('costs.thEmployee'))}</th><th class="right">${escapeHTML(bt('costs.thHours'))}</th><th class="right">${escapeHTML(bt('costs.thCost'))}</th></tr></thead><tbody>${rows}</tbody></table></div>`
      : `<div class="empty"><p class="empty__title">${escapeHTML(bt('costs.hoursEmpty'))}</p></div>`}</section>`;
}

const reportPeriod = rep => bt('reports.period', { from: fmtDay(rep.from), to: fmtDay(rep.to) });

// The updates posted to the client's page, newest first.
function projectReportsPane(r) {
  const add = `<button class="btn btn--sm btn--primary" type="button" data-project-act="report"><span class="btn__plus">+</span> ${escapeHTML(bt('reports.new'))}</button>`;
  if (!r.reports.length) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(bt('reports.empty'))}</p><p class="empty__desc">${escapeHTML(bt('reports.emptyDesc'))}</p><div class="empty__actions">${add}</div></div></div>`;
  }
  const rows = r.reports.map(rep => {
    const text = rep.text.replace(/\s+/g, ' ');
    return recordRowHtml({ tone: 'info', title: reportPeriod(rep), detail: text.length > 160 ? `${text.slice(0, 159)}…` : text, when: relDay(rep.postedAt.slice(0, 10)), open: `report:${rep.id}` });
  }).join('');
  return `<div class="record__stack"><section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(bt('reports.title'))} <span class="tag">${r.reports.length}</span></h2></header>
    <ul class="worklist worklist--wrap">${rows}</ul></section>
    ${r.project.shareEnabled ? '' : `<p class="hint">${escapeHTML(bt('reports.shareOff'))}</p>`}
    <div class="record__pane-foot">${add}</div></div>`;
}

// Writes an update for the client, the AI's draft of a period or the team's own words, and posts it to their page.
function openReportForm(project, report = null) {
  const to = todayKey();
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    ${report ? `<p class="hint">${escapeHTML(reportPeriod(report))}</p>` : `<div class="form__grid">
      <div class="form__row"><label class="lbl" for="rp-from">${escapeHTML(bt('reports.from'))}</label><input class="inp inp--mono" id="rp-from" type="date" value="${addDayKey(to, -6)}" max="${to}" /></div>
      <div class="form__row"><label class="lbl" for="rp-to">${escapeHTML(bt('reports.to'))}</label><input class="inp inp--mono" id="rp-to" type="date" value="${to}" max="${to}" /></div>
    </div>
    <div class="actions"><button class="btn btn--sm" type="button" data-report-draft>${escapeHTML(bt('reports.draft'))}</button></div>
    <p class="hint" data-report-drafted hidden></p>`}
    <div class="form__row form__row--full"><label class="lbl" for="rp-text">${escapeHTML(bt('reports.text'))} <span class="req">●</span></label>
      <textarea class="txt" id="rp-text" rows="10" maxlength="4000" placeholder="${escapeHTML(bt('reports.textPh'))}">${escapeHTML(report?.text || '')}</textarea></div>
    <p class="hint">${escapeHTML(project.shareEnabled ? bt('reports.hint') : bt('reports.shareOff'))}</p>
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button><button class="btn btn--accent" type="submit">${escapeHTML(report ? BLD.save : bt('reports.post'))}</button></div>`;
  const period = () => ({ from: $('#rp-from', form)?.value || '', to: $('#rp-to', form)?.value || '' });
  $('[data-report-draft]', form)?.addEventListener('click', async e => {
    const btn = e.currentTarget;
    const { from, to: until } = period();
    if (!from || !until || until < from) return toast(bt('errors.invalid_range'));
    btn.disabled = true;
    btn.textContent = bt('reports.drafting');
    try {
      const draft = await api(`/app/api/building/projects/${encodeURIComponent(project.id)}/reports/draft`, { method: 'POST', body: JSON.stringify({ from, to: until }) });
      $('#rp-text', form).value = draft.text;
      const note = $('[data-report-drafted]', form);
      note.textContent = bt('reports.drafted', { n: draft.sharedDays });
      note.hidden = false;
    } catch (err) { toast(buildingErrorText(err, BLD.saveFailed)); }
    btn.disabled = false;
    btn.textContent = bt('reports.draft');
  });
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const text = $('#rp-text', form).value.trim();
    if (!text) return toast(bt('reports.needText'));
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      if (report) await api(`/app/api/building/reports/${encodeURIComponent(report.id)}`, { method: 'PATCH', body: JSON.stringify({ text }) });
      else await api(`/app/api/building/projects/${encodeURIComponent(project.id)}/reports`, { method: 'POST', body: JSON.stringify({ ...period(), text }) });
      toast(report ? bt('reports.saved') : bt('reports.posted'));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      toast(buildingErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(report ? bt('reports.editTitle') : bt('reports.formTitle'), form, true, { eyebrow: projectLabel(project) });
}

// The update as stored now, after an edit, or the project's updates when it's gone.
async function reopenReport(project, id) {
  const fresh = (await api(`/app/api/building/projects/${encodeURIComponent(project.id)}/reports`).catch(() => [])).find(rep => rep.id === id);
  if (fresh) openReportDetail(project, fresh);
  else openProjectDrawer(project.id, 'reports');
}

// A posted update: its text as the client reads it, to copy or send by WhatsApp, edit or remove.
function openReportDetail(project, report) {
  const here = { key: `report:${report.id}`, label: reportPeriod(report), open: () => reopenReport(project, report.id) };
  const link = project.shareEnabled && project.shareToken ? projectShareUrl(project.shareToken) : '';
  const message = `${report.text}${link ? bt('reports.pageLink', { url: link }) : ''}`;
  const wa = project.clientPhone ? `${waHref(project.clientPhone)}?text=${encodeURIComponent(message)}` : `https://wa.me/?text=${encodeURIComponent(message)}`;
  const body = document.createElement('div');
  body.className = 'form';
  body.innerHTML = `
    ${recordFieldsHtml([
      [bt('reports.periodLabel'), escapeHTML(reportPeriod(report))],
      [bt('reports.postedOn'), escapeHTML(fmtDay(report.postedAt))],
    ])}
    ${report.text.split(/\n\s*\n/).map(part => part.trim()).filter(Boolean).map(part => `<p class="panel__text">${part.split('\n').map(escapeHTML).join('<br />')}</p>`).join('')}
    ${docFootHtml(`
      <button class="btn btn--sm btn--ghost" type="button" data-report-delete>${escapeHTML(BLD.delete)}</button>
      <button class="btn btn--sm btn--ghost" type="button" data-report-edit>${escapeHTML(BLD.edit)}</button>
      <a class="btn btn--sm" href="${escapeHTML(wa)}" target="_blank" rel="noopener">${escapeHTML(project.clientName ? bt('share.whatsappTo', { name: project.clientName }) : bt('share.whatsapp'))}</a>
      <button class="btn btn--sm btn--primary" type="button" data-report-copy>${escapeHTML(bt('reports.copy'))}</button>`)}`;
  $('[data-report-copy]', body).addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(message); toast(bt('reports.copied')); } catch { toast(BLD.saveFailed); }
  });
  $('[data-report-edit]', body).addEventListener('click', () => openFrom(here, () => openReportForm(project, report)));
  $('[data-report-delete]', body).addEventListener('click', async () => {
    if (!await confirmDialog({ title: bt('reports.deleteTitle'), body: bt('reports.deleteBody'), okLabel: BLD.delete })) return;
    try {
      await api(`/app/api/building/reports/${encodeURIComponent(report.id)}`, { method: 'DELETE' });
      toast(bt('reports.deleted'));
      closeDrawer();
    } catch (err) { toast(buildingErrorText(err, BLD.saveFailed)); }
  });
  openDrawer(bt('reports.formTitle'), body, false, { eyebrow: projectLabel(project) });
}

function projectPaneHtml(r) {
  const p = r.project;
  if (r.tab === 'schedule') return projectSchedulePane(r);
  if (r.tab === 'activities') return projectActivitiesPane(r);
  if (r.tab === 'tasks') return projectTasksPane(r);
  if (r.tab === 'meetings') return projectMeetingsPane(r);
  if (r.tab === 'drawings') return projectDrawingsPane(r);
  if (r.tab === 'quality') return projectQualityPane(r);
  if (r.tab === 'snags') return projectSnagsPane(r);
  if (r.tab === 'handover') return projectHandoverPane(r);
  if (r.tab === 'purchasing') return projectPurchasingPane(r);
  if (r.tab === 'costs') return projectCostsPane(r);
  if (r.tab === 'reports') return projectReportsPane(r);
  if (r.tab === 'history') return recordHistoryHtml('project', p.id);
  if (r.tab === 'diary') {
    if (!r.diary.length) return recordEmpty(BLD.diaryEmpty, 'diary', BLD.diaryNew);
    const rows = r.diary.map(e => `<tr class="conversation-row" data-record-open="diary:${escapeHTML(e.id)}">
      <td class="mono nowrap">${escapeHTML(fmtDay(e.day))}</td><td>${escapeHTML(weatherLabel(e.weather) || '—')}</td>
      <td class="num">${e.workers ?? '—'}</td><td class="long">${escapeHTML(e.workDone.length > 90 ? `${e.workDone.slice(0, 89)}…` : e.workDone)}</td>
      <td class="num">${e.photos.length || ''}</td></tr>`).join('');
    return `<div class="record__stack">${recordTable([[BLD.thDay], [BLD.thWeather], [BLD.thWorkers, 'right'], [BLD.thWorkDone], [BLD.thPhotos, 'right']], rows)}
      <div class="record__pane-foot"><button class="btn btn--sm" type="button" data-project-act="diary-pdf">${escapeHTML(BLD.diaryPdf)}</button></div></div>`;
  }
  if (r.tab === 'photos') {
    const add = `<button class="btn btn--sm" type="button" data-project-act="photos"><span class="btn__plus">+</span> ${escapeHTML(BLD.photosAdd)}</button>`;
    if (!r.photos.length) return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(BLD.photosEmpty)}</p><p class="empty__desc">${escapeHTML(BLD.photosEmptyDesc)}</p><div class="empty__actions">${add}</div></div></div>`;
    return `<div class="record__stack">${photoGridHtml(r.photos)}<div class="record__pane-foot">${add}</div></div>`;
  }
  if (r.tab === 'issues') {
    if (!r.issues.length) return recordEmpty(BLD.issuesEmpty, 'issue', BLD.issueNew);
    const rows = r.issues.map(i => `<tr class="conversation-row${i.overdue ? ' is-overdue' : i.status === 'CLOSED' ? ' is-paid' : ''}" data-record-open="issue:${escapeHTML(i.id)}">
      <td class="name long">${escapeHTML(i.title)}<div class="sub mono">${escapeHTML(i.number)}</div></td><td>${issuePriorityPill(i.priority)}</td>
      <td class="mono nowrap">${escapeHTML(i.dueDate ? fmtDay(i.dueDate) : '—')}</td><td>${issueStatusPill(i.status, i.overdue)}</td></tr>`).join('');
    return recordTable([[BLD.thIssue], [BLD.thPriority], [BLD.thDue], [BLD.thStatus]], rows);
  }
  if (r.tab === 'changes') {
    if (!r.changes.length) return recordEmpty(BLD.changesEmpty, 'change', BLD.changeNew);
    const rows = r.changes.map(c => `<tr class="conversation-row${c.status === 'APPROVED' ? ' is-paid' : c.status === 'REJECTED' ? ' is-draft' : ''}" data-record-open="change:${escapeHTML(c.id)}">
      <td class="name long">${escapeHTML(c.title)}<div class="sub mono">${escapeHTML(c.number)}</div></td><td>${escapeHTML(changeKindLabel(c.kind))}</td>
      <td class="num nowrap">${fmtEUR(c.signedEur)}</td><td class="num">${c.daysImpact || '—'}</td><td>${changeStatusPill(c.status)}</td></tr>`).join('');
    return recordTable([[BLD.thChange], [BLD.thKind], [BLD.thValue, 'right'], [BLD.thDays, 'right'], [BLD.thStatus]], rows);
  }
  if (r.tab === 'measurements') {
    const facts = dashFacts([
      [BLD.kpiContract, fmtEUR(p.currentContractEur)],
      [BLD.measuredToDate, fmtEUR(p.measuredEur)],
      [BLD.retainedToDate, fmtEUR(p.retainedEur)],
      [BLD.statToInvoice, fmtEUR(p.toInvoiceEur)],
    ], true);
    if (!r.measurements.length) return `<div class="record__stack">${facts}${recordEmpty(BLD.measurementsEmpty, 'measurement', BLD.measurementNew)}</div>`;
    const rows = r.measurements.map(m => `<tr class="conversation-row${m.status === 'INVOICED' ? ' is-paid' : m.status === 'DRAFT' ? ' is-draft' : ''}" data-record-open="measurement:${escapeHTML(m.id)}">
      <td class="id">${escapeHTML(bt('measurementN', { n: m.number }))}</td><td class="mono nowrap">${escapeHTML(fmtDay(m.periodEnd))}</td>
      <td class="num nowrap">${fmtEUR(m.grossEur)}</td><td class="num nowrap">${fmtEUR(m.netEur)}</td><td>${measurementStatusPill(m.status)}</td></tr>`).join('');
    return `<div class="record__stack">${facts}${recordTable([[BLD.thMeasurement], [BLD.thPeriodEnd], [BLD.thThisPeriod, 'right'], [BLD.thNet, 'right'], [BLD.thStatus]], rows)}${projectRetentionHtml(p)}</div>`;
  }
  // Contract
  const locked = p.contractLocked ? `<p class="hint">${escapeHTML(BLD.contractLocked)}</p>` : '';
  const from = p.quoteNumber ? `<p class="hint">${escapeHTML(bt('contractFromQuote', { number: p.quoteNumber }))}</p>` : '';
  if (!p.contract.length) return `<div class="record__stack">${from}${recordEmpty(BLD.contractEmpty, 'edit', BLD.contractAdd)}</div>`;
  const rows = p.contract.map(l => `<tr><td class="name long">${escapeHTML(l.description)}</td><td class="num nowrap">${fmtQty(l.quantity)}${l.unit ? ` ${escapeHTML(l.unit)}` : ''}</td>
    <td class="num nowrap">${fmtEUR(l.unitPriceEur)}</td><td class="num nowrap">${fmtEUR(l.totalEur)}</td>${hasModule('measurements') ? `<td class="num">${l.measuredPct}%</td>` : ''}</tr>`).join('');
  const head = [[BLD.thLine], [STR.lineColQty, 'right'], [STR.lineColPrice, 'right'], [STR.lineTotal, 'right']];
  if (hasModule('measurements')) head.push([BLD.thMeasuredPct, 'right']);
  const totals = dashFacts([
    [BLD.baseContract, fmtEUR(p.contractEur)],
    p.changesEur ? [BLD.approvedChanges, fmtEUR(p.changesEur)] : null,
    [BLD.currentContract, fmtEUR(p.currentContractEur)],
  ]);
  return `<div class="record__stack">${from}${recordTable(head, rows)}${totals}${locked}</div>`;
}

// The retention the invoiced measurements kept back, invoiced to the client once the project is finished.
function projectRetentionHtml(p) {
  if (!p.retentionHeldEur && !p.retentionReleases.length) return '';
  const held = p.retentionHeldEur > 0;
  const canInvoice = held && p.status === 'COMPLETED' && hasModule('invoices') && !!p.clientId;
  const hint = !held ? '' : p.status !== 'COMPLETED' ? BLD.retentionWaitHint : !p.clientId ? BLD.measurementNoClient : '';
  const rows = p.retentionReleases.map(rl => {
    const open = rl.invoiceId && hasModule('invoices') ? ` data-record-open="invoice:${escapeHTML(rl.invoiceId)}"` : '';
    return `<tr class="conversation-row"${open}><td class="id">${escapeHTML(rl.invoiceNumber || '—')}</td><td class="mono nowrap">${escapeHTML(fmtDay(rl.releasedAt))}</td><td class="num nowrap">${fmtEUR(rl.amountEur)}</td></tr>`;
  }).join('');
  return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(BLD.retentionTitle)}</h2>
      ${canInvoice ? `<div class="panel__tools"><button class="btn btn--sm btn--accent" type="button" data-project-act="retention">${escapeHTML(bt('retentionInvoice', { amount: fmtEUR(p.retentionHeldEur) }))}</button></div>` : ''}</header>
    <div class="panel__body">${dashFacts([[BLD.retentionHeld, fmtEUR(p.retentionHeldEur)], [BLD.retentionReleased, fmtEUR(p.retentionReleasedEur)]], true)}${hint ? `<p class="hint">${escapeHTML(hint)}</p>` : ''}</div>
    ${rows ? `<div class="tbl-wrap"><table class="tbl"><thead><tr><th>${escapeHTML(STR.detailInvoice)}</th><th>${escapeHTML(BLD.retentionReleasedOn)}</th><th class="right">${escapeHTML(BLD.thValue)}</th></tr></thead><tbody>${rows}</tbody></table></div>` : ''}
  </section>`;
}

// One invoice to the client of the retention the finished project still holds.
function openRetentionInvoiceForm(p) {
  const due = new Date(Date.now() + 30 * 86400000).toISOString().slice(0, 10);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `<p class="hint">${escapeHTML(bt('retentionInvoiceIntro', { amount: fmtEUR(p.retentionHeldEur), client: p.clientName || '' }))}</p>
    <div class="form__row"><label class="lbl" for="rt-due">${escapeHTML(STR.quoteConvertDue)}</label><input class="inp inp--mono" id="rt-due" type="date" required value="${due}" /></div>
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button><button class="btn btn--accent" type="submit">${escapeHTML(bt('retentionInvoice', { amount: fmtEUR(p.retentionHeldEur) }))}</button></div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const dueDate = $('#rt-due', form).value;
    if (!dueDate) return toast(STR.invoiceEnterDueDate);
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const done = await api(`/app/api/building/projects/${encodeURIComponent(p.id)}/retention/invoice`, { method: 'POST', body: JSON.stringify({ dueDate }) });
      state.fetched.invoices = false;
      toast(bt('retentionInvoiced', { number: done.invoiceNumber }));
      closeDrawer();
      refreshBuildingPage();
    } catch (err) {
      btn.disabled = false;
      toast(buildingErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(BLD.retentionTitle, form, false, { eyebrow: projectLabel(p) });
}

function projectContactButtons(p) {
  const next = {
    PLANNING: [['ACTIVE', BLD.actStart, 'btn--primary']],
    ACTIVE: [['ON_HOLD', BLD.actHold, ''], ['COMPLETED', BLD.actComplete, '']],
    ON_HOLD: [['ACTIVE', BLD.actResume, 'btn--primary']],
    COMPLETED: [['ACTIVE', BLD.actReopen, '']],
    CANCELLED: [['PLANNING', BLD.actReopen, '']],
  }[p.status] || [];
  const status = next.map(([to, label, cls]) => `<button class="btn btn--sm ${cls}" type="button" data-project-status="${to}">${escapeHTML(label)}</button>`).join('');
  return [
    status,
    `<button class="btn btn--sm" type="button" data-project-act="share">${escapeHTML(p.shareEnabled ? BLD.shareOpen : BLD.shareStart)}</button>`,
    p.clientId && hasModule('clients') && !linksBackTo(`client:${p.clientId}`) ? `<button class="btn btn--sm btn--ghost" type="button" data-project-act="client">${escapeHTML(BLD.openClient)}</button>` : '',
    p.quoteNumber && hasModule('quotes') && !linksBackTo(`quote:${p.quoteId}`) ? `<button class="btn btn--sm btn--ghost" type="button" data-project-act="quote">${escapeHTML(STR.detailOpenDoc({ number: p.quoteNumber || '' }))}</button>` : '',
  ].join('');
}

function renderProjectRecord(focusTab = false) {
  const r = projectRecord;
  const body = r?.el;
  if (!body || !body.isConnected) return;
  const p = r.project;
  const lines = [
    p.clientName ? `<span class="record-card__line">${escapeHTML(p.clientName)}</span>` : '',
    p.address ? `<a class="record-card__line" href="${escapeHTML(mapsHref(p.address))}" target="_blank" rel="noopener">${escapeHTML(p.address)}</a>` : '',
    p.managerName ? `<span class="record-card__line">${escapeHTML(bt('record.manager', { name: p.managerName }))}</span>` : '',
  ].join('') || `<span class="record-card__line mono">${escapeHTML(p.number)}</span>`;
  const acts = [
    hasModule('site-diary') ? ['diary', BLD.diaryNew] : null,
    ['photos', BLD.photosAdd],
    hasModule('site-issues') ? ['issue', BLD.issueNew] : null,
    hasModule('change-orders') ? ['change', BLD.changeNew] : null,
    hasModule('measurements') ? ['measurement', BLD.measurementNew] : null,
  ].filter(Boolean);
  body.innerHTML = `
    ${recordCardHtml({
      name: p.name,
      lines,
      since: projectSinceLine(p),
      contact: projectContactButtons(p),
      notes: p.description || '',
      actions: isCompanyAdmin() ? `<button class="btn btn--sm btn--ghost" type="button" data-project-delete>${escapeHTML(BLD.delete)}</button>` : '',
    })}
    ${recordKpisHtml(projectKpiCells(r))}
    ${recordAttentionHtml(projectAttention(r))}
    ${projectTabs(r)}
    <div class="record__pane" role="tabpanel">${projectPaneHtml(r)}</div>
    ${recordFootHtml(acts)}`;
  $('[data-record-edit]', body)?.addEventListener('click', () => openFromProject(() => openProjectForm(p)));
  $('[data-project-delete]', body)?.addEventListener('click', () => deleteProject(p));
  $$('[data-project-status]', body).forEach(b => b.addEventListener('click', () => setProjectStatus(p, b.dataset.projectStatus, b)));
  $$('[data-record-tab]', body).forEach(b => b.addEventListener('click', () => { r.tab = b.dataset.recordTab; renderProjectRecord(true); }));
  // A group opens on its first tab.
  $$('[data-record-group]', body).forEach(b => b.addEventListener('click', () => { r.tab = projectTabGroups().find(g => g.id === b.dataset.recordGroup).ids[0]; renderProjectRecord('group'); }));
  $$('[data-record-open]', body).forEach(el => el.addEventListener('click', () => openProjectItem(el.dataset.recordOpen)));
  $$('[data-record-act], [data-project-act]', body).forEach(b => b.addEventListener('click', () => projectAct(b.dataset.recordAct || b.dataset.projectAct)));
  $$('[data-phase], [data-gantt-open]', body).forEach(el => {
    const open = () => { const phase = p.phases.find(ph => ph.id === (el.dataset.phase || el.dataset.ganttOpen)); if (phase) openFromProject(() => openPhaseProgressForm(p, phase)); };
    el.addEventListener('click', open);
    if (el.tagName === 'TR') el.addEventListener('keydown', e => { if (e.key === 'Enter') open(); });
  });
  if (r.tab === 'photos') wirePhotoGrid(body, r.photos, projectTrailEntry(p, 'photos'), () => {});
  if (r.tab === 'activities') wireProjectActivities(body, r);
  if (r.tab === 'tasks') wireProjectTasks(body, r);
  if (r.tab === 'meetings') wireProjectMeetings(body, r);
  if (r.tab === 'drawings') wireProjectDrawings(body, r);
  if (r.tab === 'quality') wireProjectQuality(body, r);
  if (r.tab === 'snags') wireProjectSnags(body, r);
  if (r.tab === 'handover') wireProjectHandover(body, r);
  if (r.tab === 'purchasing') wireProjectPurchasing(body, r);
  if (r.tab === 'history') hydrateRecordHistory(body, projectTrailEntry(p, 'history'));
  if (focusTab) $(focusTab === 'group' ? '[data-record-group].is-on' : '[data-record-tab].is-on', body)?.focus();
}

function openProjectItem(ref) {
  const r = projectRecord;
  if (!r) return;
  const [kind, id] = ref.split(':');
  if (kind === 'act') return projectAct(id);
  if (kind === 'phase') {
    const phase = r.project.phases.find(ph => ph.id === id);
    return phase && openFromProject(() => openPhaseProgressForm(r.project, phase));
  }
  if (kind === 'diary') return openFromProject(() => openDiaryEntry(id));
  if (kind === 'issue') return openFromProject(() => openIssueDetail(id));
  if (kind === 'change') return openFromProject(() => openChangeDetail(id));
  if (kind === 'measurement') return openFromProject(() => openMeasurementDetail(id));
  if (kind === 'invoice') return openFromProject(() => openInvoiceDetail(id));
  if (kind === 'payment') return openFromProject(() => openPaymentDetail(id));
  if (kind === 'report') {
    const report = r.reports.find(rep => rep.id === id);
    return report && openFromProject(() => openReportDetail(r.project, report));
  }
}

async function projectAct(kind) {
  const r = projectRecord;
  if (!r) return;
  const p = r.project;
  if (kind === 'edit') return openFromProject(() => openProjectForm(p));
  if (kind === 'phases') return openFromProject(() => openPhasesEditor(p));
  if (kind === 'progress') return openFromProject(() => openManualProgressForm(p));
  if (kind === 'share') return openFromProject(() => openProjectShare(p));
  if (kind === 'retention') return openFromProject(() => openRetentionInvoiceForm(p));
  if (kind === 'diary-pdf') return openFromProject(() => openDiaryPdfForm(p));
  if (kind === 'report') return openFromProject(() => openReportForm(p));
  if (kind === 'bill') {
    const client = p.clientId && hasModule('clients') ? { id: p.clientId, name: p.clientName || '' } : null;
    return openFromProject(() => openPaymentForm(null, null, client, { projectId: p.id }));
  }
  if (kind === 'client') return openFromProject(() => openClientDrawer(p.clientId));
  if (kind === 'quote') return openFromProject(() => openQuoteDetail(p.quoteId));
  if (kind === 'diary') {
    const today = r.diary.find(e => e.day === todayKey());
    return openFromProject(() => (today ? openDiaryForm(today) : openDiaryForm(null, { projectId: p.id })));
  }
  if (kind === 'issue') return openFromProject(() => openIssueForm(null, { projectId: p.id }));
  if (kind === 'task') return openFromProject(() => openProjectTaskForm(p));
  if (kind === 'meeting') return openFromProject(() => openMeetingForm(p));
  if (kind === 'drawing') return openFromProject(() => openDrawingForm(p));
  if (kind === 'check') return openFromProject(() => openCheckForm(p));
  if (kind === 'walkthrough') return openFromProject(() => openWalkthroughForm(p));
  if (kind === 'handover') return openFromProject(() => openHandoverForm(p));
  if (kind === 'paper') return openFromProject(() => openDossierForm(p));
  if (kind === 'templates') return openFromProject(() => openQualityTemplates(p));
  if (kind === 'package') return openFromProject(() => openPackageForm(p));
  if (kind === 'from-contract') return openFromProject(() => openFromContractForm(p));
  if (kind === 'purchasing-rules') return openFromProject(() => openPurchasingRules(p));
  if (kind === 'remaining' && r.costs?.forecast) return openFromProject(() => openRemainingCostForm(p, r.costs.forecast));
  if (kind === 'change') return openFromProject(() => openChangeForm(null, { projectId: p.id }));
  if (kind === 'measurement') return startMeasurement(p.id, projectTrailEntry(p, 'measurements'));
  if (kind === 'photos') {
    await addPhotosTo(p.id, {}, async () => {
      r.tab = 'photos';
      await reloadProjectRecord();
    });
  }
}

// The record drawn again with fresh data, when it is still the one on screen.
async function reloadProjectRecord() {
  const r = projectRecord;
  if (!r?.el?.isConnected) return;
  try {
    const fresh = await loadProjectRecord(r.project.id);
    if (projectRecord === r) {
      Object.assign(r, fresh);
      renderProjectRecord();
    }
  } catch { /* keep what is shown */ }
  refreshBuildingPage();
}

async function setProjectStatus(p, status, btn) {
  if (status === 'COMPLETED' && !await confirmDialog({ title: BLD.completeTitle, body: BLD.completeBody, okLabel: BLD.actComplete, danger: false })) return;
  btn.disabled = true;
  try {
    await api(`/app/api/building/projects/${encodeURIComponent(p.id)}`, { method: 'PATCH', body: JSON.stringify({ status }) });
    toast(bt('statusChanged', { status: projectStatusLabel(status) }));
    await reloadProjectRecord();
  } catch (err) {
    btn.disabled = false;
    toast(buildingErrorText(err, BLD.saveFailed));
  }
}

async function deleteProject(p) {
  if (!await confirmDialog({ title: bt('deleteTitle', { name: p.name }), body: BLD.deleteBody, okLabel: BLD.delete })) return;
  try {
    await api(`/app/api/building/projects/${encodeURIComponent(p.id)}`, { method: 'DELETE' });
    toast(BLD.deleted);
    closeDrawer({ dismissed: true });
    projectRecord = null;
    await ensureBuildingProjects(true).catch(() => {});
    refreshBuildingPage();
  } catch (err) {
    toast(buildingErrorText(err, BLD.saveFailed));
  }
}

// ── The project form ─────────────────────────────────────────────────────────────────────────────

function contractRows(form) {
  return $$('.line', form).map(row => {
    const get = k => $(`[data-k="${k}"]`, row).value;
    return { id: row.dataset.lineId || null, description: get('description').trim(), quantity: Number(get('quantity') || 0), unit: get('unit').trim(), unitPriceEur: Number(get('unitPriceEur') || 0) };
  }).filter(it => it.description && (it.quantity > 0 || it.unitPriceEur > 0));
}

// `opts.quote` starts a project from that quote: its client and its lines as the contract.
async function openProjectForm(project = null, opts = {}) {
  const quote = opts.quote || null;
  const [clients, employees, catalog, sites] = await Promise.all([
    hasModule('clients') ? api('/app/api/crm/clients').catch(() => state.clients) : Promise.resolve([]),
    hasModule('employees') ? api('/app/api/crm/employees').catch(() => state.employees) : Promise.resolve([]),
    hasModule('catalog') ? api('/app/api/crm/standard-items').catch(() => []) : Promise.resolve([]),
    hasModule('timesheets') ? api('/app/api/timesheets/sites').catch(() => []) : Promise.resolve([]),
    ensureBuildingProjects().catch(() => []),
  ]);
  const p = project || {};
  // A time clock site counts for one project: the ones another project has can't be ticked here.
  const siteOwner = new Map(state.projects.filter(x => x.id !== p.id).flatMap(x => (x.siteIds || []).map(id => [id, x.number])));
  const costFields = [
    hasModule('payments') || hasModule('timesheets') ? `<div class="form__row"><label class="lbl" for="pj-budget">${escapeHTML(bt('costs.budget'))} <span class="opt">${escapeHTML(STR.optional)}</span></label>
      <div class="inp-unit"><input class="inp inp--mono inp--right" id="pj-budget" type="number" min="0" step="0.01" value="${p.costBudgetEur ?? ''}" /><span class="inp-unit__label">€</span></div><p class="hint">${escapeHTML(bt('costs.budgetHint'))}</p></div>` : '',
    hasModule('timesheets') ? `<div class="form__row"><label class="lbl" for="pj-rate">${escapeHTML(bt('costs.rateLabel'))} <span class="opt">${escapeHTML(STR.optional)}</span></label>
      <div class="inp-unit"><input class="inp inp--mono inp--right" id="pj-rate" type="number" min="0" max="10000" step="0.01" value="${p.laborRateEur ?? ''}" /><span class="inp-unit__label">€/h</span></div><p class="hint">${escapeHTML(bt('costs.rateHint'))}</p></div>` : '',
    hasModule('timesheets') && sites.length ? `<div class="form__row form__row--full"><span class="lbl" id="pj-sites-label">${escapeHTML(bt('costs.sitesLabel'))}</span>
      <div class="form__checks form__checks--wide" role="group" aria-labelledby="pj-sites-label">${sites.map(s => {
        const owner = siteOwner.get(s.id);
        return `<label class="form__check"><input type="checkbox" data-site="${escapeHTML(s.id)}"${(p.siteIds || []).includes(s.id) ? ' checked' : ''}${owner ? ' disabled' : ''} />
          <span>${escapeHTML(s.name)}${owner ? ` <span class="muted">${escapeHTML(bt('costs.siteOf', { project: owner }))}</span>` : ''}</span></label>`;
      }).join('')}</div><p class="hint">${escapeHTML(bt('costs.sitesHint'))}</p></div>` : '',
  ].join('');
  const locked = !!p.contractLocked;
  const fromQuote = !!quote;
  const li = lineItemsField(catalog);
  const initial = (project ? p.contract : []).map(l => ({ id: l.id, description: l.description, quantity: l.quantity, unit: l.unit, unitPriceEur: l.unitPriceEur }));
  const statusOptions = PROJECT_STATUSES.map(s => `<option value="${s}"${(p.status || 'PLANNING') === s ? ' selected' : ''}>${escapeHTML(projectStatusLabel(s))}</option>`).join('');
  const clientId = quote?.clientId || p.clientId || opts.clientId || '';
  const clientOptions = [...clients].sort((a, b) => String(a.name).localeCompare(String(b.name), uiLocale(), { sensitivity: 'base' }))
    .map(c => `<option value="${escapeHTML(c.id)}"${c.id === clientId ? ' selected' : ''}>${escapeHTML(c.name)}</option>`).join('');
  const contract = fromQuote
    ? `<p class="hint">${escapeHTML(bt('contractFromQuote', { number: quote.number }))}</p>${itemsTable(quote.items)}`
    : locked ? `<div class="lines-field"><div class="lbl">${escapeHTML(bt('tab.contract'))}</div>${itemsTable(p.contract.map(l => ({ ...l, unitPriceEur: l.unitPriceEur })))}<p class="hint">${escapeHTML(BLD.contractLocked)}</p></div>` : li.html;
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="pj-name">${escapeHTML(BLD.formName)} <span class="req">●</span></label>
        <input class="inp" id="pj-name" maxlength="160" required value="${escapeHTML(p.name || '')}" placeholder="${escapeHTML(fromQuote ? serviceNameFrom(quote.items || []) || quote.number : BLD.formNamePh)}" /></div>
      ${hasModule('clients') ? `<div class="form__row"><label class="lbl" for="pj-client">${escapeHTML(STR.lineClient)} <span class="opt">${escapeHTML(STR.optional)}</span></label>
        <select class="sel" id="pj-client"${fromQuote ? ' disabled' : ''}><option value="">${escapeHTML(BLD.formNoClient)}</option>${clientOptions}</select></div>` : ''}
      <div class="form__row"><label class="lbl" for="pj-status">${escapeHTML(BLD.thStatus)}</label><select class="sel" id="pj-status">${statusOptions}</select></div>
      ${hasModule('employees') ? `<div class="form__row"><label class="lbl" for="pj-manager">${escapeHTML(BLD.formManager)} <span class="opt">${escapeHTML(STR.optional)}</span></label>
        <select class="sel" id="pj-manager"><option value="">${escapeHTML(BLD.formNoManager)}</option>${employees.map(e => `<option value="${escapeHTML(e.id)}"${e.id === p.managerId ? ' selected' : ''}>${escapeHTML(e.name)}</option>`).join('')}</select></div>` : ''}
      <div class="form__row form__row--full"><label class="lbl" for="pj-address">${escapeHTML(BLD.formAddress)} <span class="opt">${escapeHTML(STR.optional)}</span></label>
        <input class="inp" id="pj-address" maxlength="300" value="${escapeHTML(p.address || '')}" /></div>
      <div class="form__row"><label class="lbl" for="pj-start">${escapeHTML(BLD.formPlannedStart)}</label><input class="inp inp--mono" id="pj-start" type="date" value="${escapeHTML(p.projectStart || '')}" /></div>
      <div class="form__row"><label class="lbl" for="pj-end">${escapeHTML(BLD.formPlannedEnd)}</label><input class="inp inp--mono" id="pj-end" type="date" value="${escapeHTML(p.projectEnd || '')}" /></div>
      <div class="form__row" data-actual="start"><label class="lbl" for="pj-actual-start">${escapeHTML(BLD.formActualStart)}</label><input class="inp inp--mono" id="pj-actual-start" type="date" max="${todayKey()}" value="${escapeHTML(p.actualStart || '')}" /><p class="hint">${escapeHTML(BLD.formActualHint)}</p></div>
      <div class="form__row" data-actual="end"><label class="lbl" for="pj-actual-end">${escapeHTML(BLD.formActualEnd)}</label><input class="inp inp--mono" id="pj-actual-end" type="date" max="${todayKey()}" value="${escapeHTML(p.actualEnd || '')}" /></div>
      ${hasModule('measurements') ? `<div class="form__row"><label class="lbl" for="pj-retention">${escapeHTML(BLD.formRetention)}</label>
        <div class="inp-unit"><input class="inp inp--mono inp--right" id="pj-retention" type="number" min="0" max="20" step="0.5" value="${p.retentionPct ?? 0}" /><span class="inp-unit__label">%</span></div><p class="hint">${escapeHTML(BLD.formRetentionHint)}</p></div>` : ''}
      ${costFields}
      <div class="form__row form__row--full"><label class="lbl" for="pj-desc">${escapeHTML(BLD.formDescription)} <span class="opt">${escapeHTML(STR.optional)}</span></label>
        <textarea class="txt" id="pj-desc" maxlength="4000">${escapeHTML(p.description || '')}</textarea></div>
    </div>
    ${project && p.phaseCount ? `<p class="hint">${escapeHTML(BLD.formDatesFromPhases)}</p>` : ''}
    ${contract}
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button><button class="btn btn--accent" type="submit">${escapeHTML(project ? BLD.save : BLD.create)}</button></div>`;
  if (!fromQuote && !locked) {
    li.wire(form, { initial });
    $$('.line', form).forEach((row, i) => { if (initial[i]?.id) row.dataset.lineId = initial[i].id; });
  }
  // A project entered while it already runs keeps the day it really started; finished ones, the day they ended.
  const syncActualDates = () => {
    const status = $('#pj-status', form).value;
    $('[data-actual="start"]', form).hidden = status === 'PLANNING';
    $('[data-actual="end"]', form).hidden = status !== 'COMPLETED';
  };
  $('#pj-status', form).addEventListener('change', syncActualDates);
  syncActualDates();
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const payload = {
      name: $('#pj-name', form).value.trim(),
      status: $('#pj-status', form).value,
      address: $('#pj-address', form).value.trim(),
      description: $('#pj-desc', form).value.trim(),
    };
    if (!payload.name && !fromQuote) return toast(BLD.formNameRequired);
    if (!payload.name) delete payload.name;
    Object.assign(payload, { plannedStart: $('#pj-start', form).value, plannedEnd: $('#pj-end', form).value });
    if (payload.plannedStart && payload.plannedEnd && payload.plannedEnd < payload.plannedStart) return toast(bt('errors.invalid_dates'));
    if (!$('[data-actual="start"]', form).hidden) payload.actualStart = $('#pj-actual-start', form).value;
    if (!$('[data-actual="end"]', form).hidden) payload.actualEnd = $('#pj-actual-end', form).value;
    if (payload.actualStart && payload.actualEnd && payload.actualEnd < payload.actualStart) return toast(bt('errors.invalid_dates'));
    if ($('#pj-client', form) && !fromQuote) payload.clientId = $('#pj-client', form).value;
    if ($('#pj-manager', form)) payload.managerId = $('#pj-manager', form).value;
    if ($('#pj-retention', form)) payload.retentionPct = Number($('#pj-retention', form).value || 0);
    if ($('#pj-budget', form)) payload.costBudgetEur = Number($('#pj-budget', form).value || 0);
    if ($('#pj-rate', form)) payload.laborRateEur = Number($('#pj-rate', form).value || 0);
    if ($('[data-site]', form)) payload.siteIds = $$('[data-site]', form).filter(box => box.checked).map(box => box.dataset.site);
    if (fromQuote) payload.quoteId = quote.id;
    else if (!locked) payload.contract = contractRows(form);
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = await api(project ? `/app/api/building/projects/${encodeURIComponent(project.id)}` : '/app/api/building/projects', {
        method: project ? 'PATCH' : 'POST',
        body: JSON.stringify(payload),
      });
      toast(project ? BLD.saved : BLD.created);
      await ensureBuildingProjects(true).catch(() => {});
      if (project) {
        closeDrawer();
        refreshBuildingPage();
      } else {
        closeDrawer({ dismissed: true });
        refreshBuildingPage();
        openProjectDrawer(saved.id);
      }
    } catch (err) {
      btn.disabled = false;
      toast(buildingErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(project ? bt('formEditTitle', { name: p.name }) : (fromQuote ? bt('formFromQuoteTitle', { number: quote.number }) : BLD.formNewTitle), form, true, { page: true, eyebrow: BLD.eyebrow });
}

// ── Phases ───────────────────────────────────────────────────────────────────────────────────────

function phaseRowHtml(ph = {}) {
  return `<div class="line" data-phase-id="${escapeHTML(ph.id || '')}">
    <input data-k="name" maxlength="120" aria-label="${escapeHTML(BLD.thPhase)}" placeholder="${escapeHTML(BLD.phaseNamePh)}" value="${escapeHTML(ph.name || '')}" />
    <input type="date" class="mono" data-k="start" aria-label="${escapeHTML(BLD.phaseStart)}" value="${escapeHTML(ph.plannedStart || '')}" />
    <input type="date" class="mono" data-k="end" aria-label="${escapeHTML(BLD.phaseEnd)}" value="${escapeHTML(ph.plannedEnd || '')}" />
    <input type="number" class="num" data-k="weight" min="1" max="10000" step="1" aria-label="${escapeHTML(BLD.phaseWeight)}" placeholder="—" value="${ph.weight ?? ''}" />
    <input type="number" class="num" data-k="progress" min="0" max="100" step="5" aria-label="${escapeHTML(BLD.phaseDone)}" value="${ph.progressPct ?? 0}" />
    <button type="button" class="l-rm" aria-label="${escapeHTML(BLD.phaseRemove)}"><svg width="12" height="12" viewBox="0 0 16 16"><path d="M3 3 L13 13 M13 3 L3 13" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/></svg></button>
  </div>`;
}

// The typical sequence of a build, spread over the project's planned dates when it has them.
function typicalPhases(p) {
  const names = bt('phaseTemplates');
  const list = Array.isArray(names) ? names : [];
  const start = p.plannedStart;
  const end = p.plannedEnd;
  const days = start && end ? Math.round((dayKeyDate(end) - dayKeyDate(start)) / 86400000) + 1 : 0;
  return list.map((name, i) => {
    if (!days || days < list.length) return { name };
    const from = Math.floor((days * i) / list.length);
    const to = Math.floor((days * (i + 1)) / list.length) - 1;
    return { name, plannedStart: addDayKey(start, from), plannedEnd: addDayKey(start, to) };
  });
}

function openPhasesEditor(project) {
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(BLD.phasesIntro)}</p>
    <div class="form__row">
      <div class="form__row-head"><span class="lbl">${escapeHTML(bt('tab.schedule'))}</span><div class="actions"><button class="btn btn--sm btn--ghost" type="button" data-phases-typical>${escapeHTML(BLD.phasesTypical)}</button></div></div>
      <div class="lines lines--phases">
        <div class="lines__head"><span>${escapeHTML(BLD.thPhase)}</span><span>${escapeHTML(BLD.phaseStart)}</span><span>${escapeHTML(BLD.phaseEnd)}</span><span>${escapeHTML(BLD.phaseWeight)}</span><span>${escapeHTML(BLD.phaseDone)}</span><span></span></div>
        <div data-phase-rows>${project.phases.map(phaseRowHtml).join('')}</div>
        <p class="lines__empty"${project.phases.length ? ' hidden' : ''}>${escapeHTML(BLD.phasesNone)}</p>
        <div class="lines__foot"><button class="btn btn--sm btn--ghost" type="button" data-phase-add>${escapeHTML(BLD.phaseAdd)}</button></div>
      </div>
      <p class="hint">${escapeHTML(BLD.phasesWeightHint)}</p>
    </div>
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button><button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button></div>`;
  const rows = $('[data-phase-rows]', form);
  const sync = () => { $('.lines__empty', form).hidden = !!rows.children.length; };
  const wireRow = row => $('.l-rm', row).addEventListener('click', () => { row.remove(); sync(); });
  const add = ph => {
    rows.insertAdjacentHTML('beforeend', phaseRowHtml(ph));
    wireRow(rows.lastElementChild);
    sync();
    return rows.lastElementChild;
  };
  $$('.line', rows).forEach(wireRow);
  $('[data-phase-add]', form).addEventListener('click', () => {
    const last = $$('.line', rows).pop();
    const lastEnd = last ? $('[data-k="end"]', last).value : '';
    $('[data-k="name"]', add(lastEnd ? { plannedStart: addDayKey(lastEnd, 1) } : {})).focus();
  });
  $('[data-phases-typical]', form).addEventListener('click', () => typicalPhases(project).forEach(add));
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const phases = $$('.line', rows).map(row => {
      const get = k => $(`[data-k="${k}"]`, row).value.trim();
      return {
        id: row.dataset.phaseId || null,
        name: get('name'),
        plannedStart: get('start') || null,
        plannedEnd: get('end') || null,
        weight: get('weight') ? Number(get('weight')) : null,
        progressPct: clampPct(get('progress')),
      };
    }).filter(ph => ph.name || ph.plannedStart || ph.plannedEnd);
    if (phases.some(ph => !ph.name)) return toast(bt('errors.phase_name_required'));
    if (phases.some(ph => ph.plannedStart && ph.plannedEnd && ph.plannedEnd < ph.plannedStart)) return toast(bt('errors.invalid_dates'));
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(`/app/api/building/projects/${encodeURIComponent(project.id)}/phases`, { method: 'PUT', body: JSON.stringify({ phases }) });
      toast(BLD.phasesSaved);
      closeDrawer();
      refreshBuildingPage();
    } catch (err) {
      btn.disabled = false;
      toast(buildingErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(BLD.phasesEdit, form, true, { eyebrow: projectLabel(project) });
}

function progressFormHtml(value, idPrefix) {
  return `<div class="form__row"><label class="lbl" for="${idPrefix}-pct">${escapeHTML(BLD.phaseDone)}</label>
    <div class="inp-unit"><input class="inp inp--mono inp--right" id="${idPrefix}-pct" type="number" min="0" max="100" step="5" value="${clampPct(value)}" /><span class="inp-unit__label">%</span></div></div>
    <div class="chip-picks">${[0, 25, 50, 75, 100].map(v => `<button class="chip" type="button" data-pct="${v}">${v}%</button>`).join('')}</div>`;
}

function openPhaseProgressForm(project, phase) {
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    ${dashFacts([
      [BLD.phaseStart, phase.plannedStart ? fmtDay(phase.plannedStart) : '—'],
      [BLD.phaseEnd, phase.plannedEnd ? fmtDay(phase.plannedEnd) : '—'],
      phase.plannedPct != null && phase.state !== 'DONE' ? [BLD.phasePlannedByNow, `${phase.plannedPct}%`] : null,
      phase.actualStart ? [BLD.phaseStarted, fmtDay(phase.actualStart)] : null,
      phase.actualEnd ? [BLD.phaseFinished, fmtDay(phase.actualEnd)] : null,
    ])}
    ${progressFormHtml(phase.progressPct, 'pp')}
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button><button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button></div>`;
  $$('[data-pct]', form).forEach(b => b.addEventListener('click', () => { $('#pp-pct', form).value = b.dataset.pct; }));
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(`/app/api/building/projects/${encodeURIComponent(project.id)}/phases/${encodeURIComponent(phase.id)}`, { method: 'PATCH', body: JSON.stringify({ progressPct: clampPct($('#pp-pct', form).value) }) });
      toast(BLD.progressSaved);
      closeDrawer();
      refreshBuildingPage();
    } catch (err) {
      btn.disabled = false;
      toast(buildingErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(phase.name, form, false, { eyebrow: projectLabel(project) });
}

// A project without phases keeps a progress of its own.
function openManualProgressForm(project) {
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `<p class="hint">${escapeHTML(BLD.manualProgressHint)}</p>${progressFormHtml(project.manualProgressPct, 'mp')}
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button><button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button></div>`;
  $$('[data-pct]', form).forEach(b => b.addEventListener('click', () => { $('#mp-pct', form).value = b.dataset.pct; }));
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(`/app/api/building/projects/${encodeURIComponent(project.id)}`, { method: 'PATCH', body: JSON.stringify({ manualProgressPct: clampPct($('#mp-pct', form).value) }) });
      toast(BLD.progressSaved);
      closeDrawer();
      refreshBuildingPage();
    } catch (err) {
      btn.disabled = false;
      toast(buildingErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(BLD.progressUpdate, form, false, { eyebrow: projectLabel(project) });
}

// ── The client's link ────────────────────────────────────────────────────────────────────────────

const projectShareUrl = token => `${location.origin}/app/share/${encodeURIComponent(token)}`;

async function openProjectShare(project) {
  let p = project;
  try { p = await api(`/app/api/building/projects/${encodeURIComponent(project.id)}`); } catch { /* keep what we have */ }
  const body = document.createElement('div');
  body.className = 'form';
  const draw = () => {
    const on = p.shareEnabled && p.shareToken;
    const url = on ? projectShareUrl(p.shareToken) : '';
    const text = on ? bt('share.message', { name: p.name, url }) : '';
    const wa = p.clientPhone ? `${waHref(p.clientPhone)}?text=${encodeURIComponent(text)}` : `https://wa.me/?text=${encodeURIComponent(text)}`;
    // What the page shows follows the budget switch: with it, the money; never issues or internal notes.
    const sees = ['share.sees1', 'share.sees2', 'share.sees3', 'share.sees5', p.shareBudget ? 'share.sees4Budget' : 'share.sees4'];
    const seesHtml = `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(bt('share.seesTitle'))}</h2></header><div class="panel__body"><ul class="plain-list">${sees.map(k => `<li>${escapeHTML(bt(k))}</li>`).join('')}</ul></div></section>`;
    const budgetHtml = `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(bt('share.budgetTitle'))}</h2></header><div class="panel__body">
      <label class="form__check"><input type="checkbox" data-share-budget${p.shareBudget ? ' checked' : ''} /> ${escapeHTML(bt('share.budgetLabel'))}</label>
      <p class="hint">${escapeHTML(bt('share.budgetHint'))}</p></div></section>`;
    body.innerHTML = on
      ? `<p class="hint">${escapeHTML(bt('share.onIntro'))}</p>
        <div class="form__row"><label class="lbl" for="sh-url">${escapeHTML(bt('share.link'))}</label><input class="inp inp--mono" id="sh-url" readonly value="${escapeHTML(url)}" /></div>
        <div class="actions">
          <button class="btn btn--sm btn--primary" type="button" data-share-copy>${escapeHTML(bt('share.copy'))}</button>
          <a class="btn btn--sm" href="${escapeHTML(wa)}" target="_blank" rel="noopener">${escapeHTML(p.clientName ? bt('share.whatsappTo', { name: p.clientName }) : bt('share.whatsapp'))}</a>
          ${linkEmailButtonHtml(`/app/api/building/projects/${encodeURIComponent(p.id)}/share/email`)}
          <a class="btn btn--sm btn--ghost" href="${escapeHTML(url)}" target="_blank" rel="noopener">${escapeHTML(bt('share.preview'))}</a>
        </div>
        ${linkEmailSlotHtml(`/app/api/building/projects/${encodeURIComponent(p.id)}/share/email`)}
        ${budgetHtml}
        ${seesHtml}
        <div class="drawer__foot"><button class="btn btn--sm btn--ghost" type="button" data-share-rotate>${escapeHTML(bt('share.rotate'))}</button><button class="btn btn--sm btn--ghost" type="button" data-share-off>${escapeHTML(bt('share.off'))}</button></div>`
      : `<p class="hint">${escapeHTML(bt('share.offIntro'))}</p>
        ${seesHtml}
        <div class="actions"><button class="btn btn--primary" type="button" data-share-on>${escapeHTML(bt('share.turnOn'))}</button></div>`;
    $('[data-share-copy]', body)?.addEventListener('click', async () => {
      try { await navigator.clipboard.writeText(url); toast(bt('share.copied')); } catch { $('#sh-url', body).select(); }
    });
    wireLinkEmail(body);
    $('[data-share-on]', body)?.addEventListener('click', () => change('POST', '', bt('share.turnedOn')));
    $('[data-share-budget]', body)?.addEventListener('change', async e => {
      const show = e.target.checked;
      e.target.disabled = true;
      try {
        p = await api(`/app/api/building/projects/${encodeURIComponent(p.id)}/share`, { method: 'PATCH', body: JSON.stringify({ showBudget: show }) });
        toast(bt(show ? 'share.budgetShown' : 'share.budgetHidden'));
        draw();
        refreshBuildingPage();
      } catch (err) {
        e.target.checked = !show;
        e.target.disabled = false;
        toast(buildingErrorText(err, BLD.saveFailed));
      }
    });
    $('[data-share-off]', body)?.addEventListener('click', async () => {
      if (await confirmDialog({ title: bt('share.offTitle'), body: bt('share.offBody'), okLabel: bt('share.off') })) change('DELETE', '', bt('share.turnedOff'));
    });
    $('[data-share-rotate]', body)?.addEventListener('click', async () => {
      if (await confirmDialog({ title: bt('share.rotateTitle'), body: bt('share.rotateBody'), okLabel: bt('share.rotate') })) change('POST', '/rotate', bt('share.rotated'));
    });
  };
  const change = async (method, suffix, done) => {
    try {
      p = await api(`/app/api/building/projects/${encodeURIComponent(p.id)}/share${suffix}`, { method });
      toast(done);
      draw();
      refreshBuildingPage();
    } catch (err) { toast(buildingErrorText(err, BLD.saveFailed)); }
  };
  draw();
  openDrawer(bt('share.title'), body, false, { eyebrow: projectLabel(p) });
}
