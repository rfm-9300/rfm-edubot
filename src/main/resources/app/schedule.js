/* A project's activities (/app → Projects → a project → Activities): the work in the order it happens, each with a
   duration in working days and the activities it follows. The server works out every date, the float and the
   critical path from that; this page types in the logic and shows what comes out, as a list or a Gantt, against a
   baseline once one is fixed. The plan comes in from Excel or Microsoft Project and goes out to both. The project's
   record (projects.js) draws the pane and wires it; the forms open from it through the drawer's trail. */

const planT = (key, params) => bt(`act.${key}`, params);
const planOr = (key, fallback) => btOr(`act.${key}`, fallback);
const planUrl = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}/schedule`;
const planDays = n => planT('days', { n });

// What the pane shows; it survives the record being drawn again.
const planUi = { view: 'list', filter: 'all' };
// The plan a form has just saved, so the record it goes back to doesn't fetch it again.
let planFresh = null;
// What an import did, shown on the pane until it is dismissed: { projectId, count, warnings }.
let planNotice = null;

/** Keeps the plan a form has just saved for the record it goes back to, and tells Purchasing, whose award days come from the plan. */
function planKeep(projectId, schedule) {
  planFresh = { projectId, schedule };
  prcPlanChanged(projectId);
}

const PLAN_FILTERS = {
  all: () => true,
  critical: a => a.critical && a.state !== 'DONE',
  running: a => a.state === 'IN_PROGRESS',
  behind: a => a.state !== 'DONE' && (a.finishVarianceDays || 0) > 0,
};
const planTone = a => (a.state === 'DONE' ? 'ok' : a.critical ? 'bad' : a.state === 'IN_PROGRESS' ? 'accent' : 'neutral');
// "+3 d" later than the baseline, "−2 d" earlier, nothing on it.
const planVariance = days => (days ? `${days > 0 ? '+' : '−'}${planDays(Math.abs(days))}` : '');

/**
 * What a refused request says. The codes the plan has of its own come first, since some are also words the other
 * Building forms use for something else ("no file" there is a photo); the rest are the Building page's.
 */
function planErrorText(err, fallback) {
  const code = err?.code || '';
  const detail = err?.detail || '';
  if (code.startsWith('row_')) {
    const [row, ...rest] = detail.split(': ');
    return planOr(`rowErrors.${code.slice(4)}`, fallback).replace('{row}', row || '?').replace('{value}', rest.join(': '));
  }
  // A code's text with what it is about ("_at": the code, the zone, the loop) when the server named one.
  const own = code ? (detail && planOr(`err.${code}_at`, '')) || planOr(`err.${code}`, '') : '';
  if (own) return own.replace('{detail}', detail);
  return buildingErrorText(err, fallback);
}

/** The plan the record holds: undefined until fetched, null when that failed. A record drawn anew after a form saved takes that form's plan. */
function planOf(r) {
  if (r.schedule === undefined && planFresh?.projectId === r.project.id) {
    r.schedule = planFresh.schedule;
    planFresh = null;
  }
  return r.schedule;
}

/** What the Activities tab counts: the plan's size, known from the project before the plan is fetched. */
const planCount = r => planOf(r)?.summary.activityCount ?? r.project.activityCount ?? 0;

/** The record's pane for the Activities tab: loads the plan the first time it is shown. */
function projectActivitiesPane(r) {
  planOf(r);
  if (r.schedule === undefined) {
    loadProjectPlan(r);
    return `<p class="hint">${escapeHTML(CRM.loading)}</p>`;
  }
  if (r.schedule === null) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p>
      <div class="empty__actions"><button class="btn btn--sm" type="button" data-plan-act="retry">${escapeHTML(planT('retry'))}</button></div></div></div>`;
  }
  const s = r.schedule;
  const notice = planNotice?.projectId === r.project.id ? planNoticeHtml(planNotice) : '';
  if (!s.activities.length) {
    return `<div class="record__stack">${notice}<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(planT('empty'))}</p><p class="empty__desc">${escapeHTML(planT('emptyDesc'))}</p>
      <div class="empty__actions"><button class="btn btn--sm btn--primary" type="button" data-plan-act="add"><span class="btn__plus">+</span> ${escapeHTML(planT('add'))}</button>
      <button class="btn btn--sm" type="button" data-plan-act="import">${escapeHTML(planT('import.open'))}</button></div></div></div></div>`;
  }
  const filter = PLAN_FILTERS[planUi.filter] && (planUi.filter !== 'behind' || s.baselineAt) ? planUi.filter : 'all';
  const shown = s.activities.filter(PLAN_FILTERS[filter]);
  const view = planUi.view === 'gantt' ? 'gantt' : 'list';
  const views = ['list', 'gantt'].map(v => `<button class="btn btn--sm${view === v ? ' btn--primary' : ''}" type="button" data-plan-view="${v}">${escapeHTML(planT(`view.${v}`))}</button>`).join('');
  const chips = ['all', 'critical', 'running', ...(s.baselineAt ? ['behind'] : [])].map(f => {
    const n = s.activities.filter(PLAN_FILTERS[f]).length;
    return `<button class="chip${filter === f ? ' is-on' : ''}" type="button" data-plan-filter="${f}">${escapeHTML(planT(`filter.${f}`))}${n ? `<span class="chip__count">${n}</span>` : ''}</button>`;
  }).join('');
  let panel;
  if (view === 'gantt') {
    const gantt = ganttHtml(shown.map(a => ({
      label: a.name,
      sub: `${a.code} · ${fmtDay(a.start)} – ${fmtDay(a.finish)}`,
      start: a.start,
      end: a.finish,
      pct: a.progressPct,
      tone: planTone(a),
      open: a.id,
      milestone: a.milestone,
      baseStart: a.baselineStart,
      baseEnd: a.baselineFinish,
    })), planT('th.activity'));
    panel = bldPanel({ title: planT('title'), tag: shown.length, views, tools: chips, body: gantt ? `<div class="panel__body">${gantt}</div>` : bldEmptyHtml(planT('filterEmpty')) });
  } else {
    const th = key => planT(`th.${key}`);
    panel = bldPanel({
      title: planT('title'),
      tag: shown.length,
      views,
      tools: chips,
      head: `<tr><th>${escapeHTML(th('activity'))}</th><th>${escapeHTML(th('follows'))}</th><th>${escapeHTML(th('duration'))}</th><th>${escapeHTML(th('start'))}</th><th>${escapeHTML(th('finish'))}</th><th>${escapeHTML(th('float'))}</th><th>${escapeHTML(th('progress'))}</th></tr>`,
      rows: shown.map(planRowHtml).join(''),
      empty: planT('filterEmpty'),
    });
  }
  const legend = view === 'gantt' ? planT('ganttHint') : planT('hint');
  return `<div class="record__stack">
    ${notice}
    ${recordKpisHtml(planKpis(s))}
    ${panel}
    <p class="hint">${escapeHTML(legend)}</p>
    ${planFootHtml(s)}
  </div>`;
}

function planKpis(s) {
  const sum = s.summary;
  const later = sum.finishVarianceDays || 0;
  return [
    {
      label: planT('kpi.finish'),
      value: sum.finish ? fmtDay(sum.finish) : '—',
      sub: s.baselineAt ? (later ? scheduleText(-later) : BLD.onPlan) : planT('kpi.noBaseline'),
      tone: later > 0 ? 'bad' : '',
    },
    { label: planT('kpi.progress'), value: `${fmtPct(sum.progressPct)}%`, sub: planT('kpi.doneOf', { done: sum.doneCount, total: sum.activityCount }) },
    { label: planT('kpi.critical'), value: String(sum.criticalPath.length), sub: planT('kpi.criticalSub') },
    {
      label: planT('kpi.baseline'),
      value: s.baselineAt ? fmtDay(localDay(s.baselineAt)) : '—',
      sub: s.baselineAt ? (s.baselineBy ? planT('kpi.baselineBy', { name: s.baselineBy }) : '') : planT('kpi.baselineNone'),
    },
  ];
}

function planRowHtml(a) {
  const th = key => planT(`th.${key}`);
  const group = a.group ? ` · ${a.group}` : '';
  const float = a.state === 'DONE' ? '<span class="muted">—</span>'
    : a.critical ? bldPill(planT('critical'), 'bad')
      : `<span class="mono">${escapeHTML(a.floatDays == null ? '—' : planDays(a.floatDays))}</span>`;
  const variance = a.baselineFinish && a.finishVarianceDays
    ? `<div class="sub ${a.finishVarianceDays > 0 ? 'schedule--behind' : 'schedule--ahead'}">${escapeHTML(planVariance(a.finishVarianceDays))}</div>` : '';
  return `<tr class="conversation-row${a.state === 'DONE' ? ' is-paid' : ''}" data-plan-open="${escapeHTML(a.id)}" tabindex="0">
    <td class="name long">${escapeHTML(a.name)}<div class="sub mono">${escapeHTML(`${a.code}${group}`)}</div></td>
    <td class="mono"${cellLabel(th('follows'))}>${a.predecessors ? escapeHTML(a.predecessors) : '<span class="muted">—</span>'}</td>
    <td class="nowrap"${cellLabel(th('duration'))}>${escapeHTML(a.milestone ? planT('milestone') : planDays(a.durationDays))}</td>
    <td class="mono nowrap"${cellLabel(th('start'))}>${escapeHTML(fmtDay(a.start))}</td>
    <td class="mono nowrap"${cellLabel(th('finish'))}>${escapeHTML(fmtDay(a.finish))}${variance}</td>
    <td${cellLabel(th('float'))}>${float}</td>
    <td${cellLabel(th('progress'))}>${progressCellHtml(a.progressPct, null, planTone(a))}</td>
  </tr>`;
}

function planFootHtml(s) {
  const btn = (act, label, extra = '') => `<button class="btn btn--sm${extra}" type="button" data-plan-act="${act}">${escapeHTML(label)}</button>`;
  return `<div class="record__pane-foot">
    ${btn('calendar', planT('calendar.open'))}
    ${s.baselineAt ? btn('clear', planT('baseline.clear')) : ''}
    ${btn('fix', s.baselineAt ? planT('baseline.refix') : planT('baseline.fix'))}
    ${btn('xlsx', planT('export.xlsx'))}
    ${btn('xml', planT('export.xml'))}
    ${btn('import', planT('import.open'))}
    <button class="btn btn--sm btn--primary" type="button" data-plan-act="add"><span class="btn__plus">+</span> ${escapeHTML(planT('add'))}</button>
  </div>`;
}

function planNoticeHtml(n) {
  const warnings = (n.warnings || []).map(code => `<li>${escapeHTML(planOr(`warn.${code}`, code))}</li>`).join('');
  return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(planT('import.done', { n: n.count }))}</h2>
    <div class="panel__tools"><button class="btn btn--sm btn--ghost" type="button" data-plan-act="dismiss">${escapeHTML(planT('import.dismiss'))}</button></div></header>
    ${warnings ? `<div class="panel__body"><p class="hint hint--warn">${escapeHTML(planT('import.warned'))}</p><ul class="plain-list">${warnings}</ul></div>` : ''}</section>`;
}

/** Fetches the plan for the record and draws it again; a failure leaves a retry. */
async function loadProjectPlan(r) {
  if (r.scheduleLoading) return;
  r.scheduleLoading = true;
  try {
    r.schedule = await api(planUrl(r.project.id));
  } catch (err) {
    if (err?.message === 'unauthorized') return;
    r.schedule = null;
  } finally {
    r.scheduleLoading = false;
  }
  if (projectRecord === r) renderProjectRecord();
}

/** Wires the Activities pane of a drawn record. */
function wireProjectActivities(body, r) {
  $$('[data-plan-view]', body).forEach(b => b.addEventListener('click', () => { planUi.view = b.dataset.planView; renderProjectRecord(); }));
  $$('[data-plan-filter]', body).forEach(b => b.addEventListener('click', () => { planUi.filter = b.dataset.planFilter; renderProjectRecord(); }));
  $$('[data-plan-act]', body).forEach(b => b.addEventListener('click', () => planAct(r, b.dataset.planAct, b)));
  const open = id => {
    const activity = r.schedule?.activities.find(a => a.id === id);
    if (activity) openFromProject(() => openPlanProgressForm(r, activity));
  };
  $$('[data-plan-open]', body).forEach(row => {
    row.addEventListener('click', () => open(row.dataset.planOpen));
    row.addEventListener('keydown', e => { if (e.key === 'Enter') open(row.dataset.planOpen); });
  });
  // The Gantt's labels are buttons the shared Gantt marks; here they open an activity, not a phase.
  $$('.gantt [data-gantt-open]', body).forEach(b => b.addEventListener('click', () => open(b.dataset.ganttOpen)));
}

async function planAct(r, kind, btn) {
  const p = r.project;
  if (kind === 'add') return openFromProject(() => openPlanActivityForm(r));
  if (kind === 'import') return openFromProject(() => openPlanImportForm(r));
  if (kind === 'calendar') return openFromProject(() => openPlanCalendarForm(r));
  if (kind === 'retry') { r.schedule = undefined; return renderProjectRecord(); }
  if (kind === 'dismiss') { planNotice = null; return renderProjectRecord(); }
  if (kind === 'xlsx' || kind === 'xml') return exportProjectPlan(p, kind);
  if (kind === 'fix' || kind === 'clear') {
    const fixing = kind === 'fix';
    const ok = await confirmDialog({
      title: planT(fixing ? 'baseline.fixTitle' : 'baseline.clearTitle'),
      body: planT(fixing ? (r.schedule.baselineAt ? 'baseline.refixBody' : 'baseline.fixBody') : 'baseline.clearBody'),
      okLabel: planT(fixing ? 'baseline.fix' : 'baseline.clear'),
      danger: !fixing,
    });
    if (!ok) return;
    btn.disabled = true;
    try {
      r.schedule = await api(`${planUrl(p.id)}/baseline`, { method: fixing ? 'POST' : 'DELETE' });
      toast(planT(fixing ? 'baseline.fixed' : 'baseline.cleared'));
      renderProjectRecord();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(planErrorText(err, BLD.saveFailed));
    }
  }
}

async function exportProjectPlan(project, format) {
  const name = `${String(project.number || project.name || 'project').replace(/[^A-Za-z0-9._-]+/g, '-')}-${planT('export.fileWord')}.${format}`;
  try {
    await downloadFile(`${planUrl(project.id)}/export?format=${format}`, name);
  } catch (err) {
    if (err?.message !== 'unauthorized') toast(planErrorText(err, planT('export.failed')));
  }
}

// ── The activity form ────────────────────────────────────────────────────────────────────────────

const planOptional = () => `<span class="opt">${escapeHTML(STR.optional)}</span>`;

async function openPlanActivityForm(r, activity = null) {
  const p = r.project;
  const [employees, suppliers] = await Promise.all([
    hasModule('employees') ? api('/app/api/crm/employees').catch(() => []) : Promise.resolve([]),
    hasModule('suppliers') ? api('/app/api/crm/suppliers').catch(() => []) : Promise.resolve([]),
  ]);
  const a = activity || {};
  const pick = (list, current) => list.map(x => `<option value="${escapeHTML(x.id)}"${x.id === current ? ' selected' : ''}>${escapeHTML(x.name)}</option>`).join('');
  const f = (key, params) => planT(`form.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="ac-name">${escapeHTML(f('name'))} <span class="req">●</span></label>
        <input class="inp" id="ac-name" maxlength="200" required value="${escapeHTML(a.name || '')}" placeholder="${escapeHTML(f('namePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="ac-code">${escapeHTML(f('code'))} ${planOptional()}</label>
        <input class="inp inp--mono" id="ac-code" maxlength="40" value="${escapeHTML(a.code || '')}" placeholder="${escapeHTML(f('codePh'))}" autocomplete="off" /></div>
      <div class="form__row"><label class="lbl" for="ac-group">${escapeHTML(f('group'))} ${planOptional()}</label>
        <input class="inp" id="ac-group" maxlength="120" value="${escapeHTML(a.group || '')}" placeholder="${escapeHTML(f('groupPh'))}" /></div>
      <div class="form__row"><label class="lbl" for="ac-duration">${escapeHTML(f('duration'))}</label>
        <div class="inp-unit"><input class="inp inp--mono inp--right" id="ac-duration" type="number" min="0" max="3650" step="1" required value="${a.durationDays ?? 1}" /><span class="inp-unit__label">${escapeHTML(f('durationUnit'))}</span></div>
        <p class="hint">${escapeHTML(f('durationHint'))}</p></div>
      <div class="form__row"><label class="lbl" for="ac-before">${escapeHTML(f('notBefore'))} ${planOptional()}</label>
        <input class="inp inp--mono" id="ac-before" type="date" value="${escapeHTML(a.startNoEarlierThan || '')}" />
        <p class="hint">${escapeHTML(f('notBeforeHint'))}</p></div>
      <div class="form__row form__row--full"><label class="lbl" for="ac-follows">${escapeHTML(f('follows'))} ${planOptional()}</label>
        <input class="inp inp--mono" id="ac-follows" value="${escapeHTML(a.predecessors || '')}" placeholder="${escapeHTML(f('followsPh'))}" autocomplete="off" spellcheck="false" />
        <p class="hint">${escapeHTML(f('followsHint'))}</p></div>
      ${p.phases.length ? `<div class="form__row"><label class="lbl" for="ac-phase">${escapeHTML(f('phase'))} ${planOptional()}</label>
        <select class="sel" id="ac-phase"><option value="">—</option>${pick(p.phases, a.phaseId)}</select><p class="hint">${escapeHTML(f('phaseHint'))}</p></div>` : ''}
      ${employees.length ? `<div class="form__row"><label class="lbl" for="ac-employee">${escapeHTML(f('employee'))} ${planOptional()}</label>
        <select class="sel" id="ac-employee"><option value="">—</option>${pick(employees, a.employeeId)}</select></div>` : ''}
      ${suppliers.length ? `<div class="form__row"><label class="lbl" for="ac-supplier">${escapeHTML(f('supplier'))} ${planOptional()}</label>
        <select class="sel" id="ac-supplier"><option value="">—</option>${pick(suppliers, a.supplierId)}</select></div>
      <div class="form__row"><label class="lbl" for="ac-lead">${escapeHTML(f('lead'))} ${planOptional()}</label>
        <div class="inp-unit"><input class="inp inp--mono inp--right" id="ac-lead" type="number" min="0" max="3650" step="1" value="${a.leadDays ?? ''}" /><span class="inp-unit__label">${escapeHTML(f('leadUnit'))}</span></div>
        <p class="hint">${escapeHTML(f('leadHint'))}</p></div>` : ''}
      <div class="form__row form__row--full"><label class="lbl" for="ac-notes">${escapeHTML(f('notes'))} ${planOptional()}</label>
        <textarea class="txt" id="ac-notes" maxlength="1000">${escapeHTML(a.notes || '')}</textarea></div>
    </div>
    <div class="drawer__foot">
      ${activity ? `<button class="btn btn--ghost" type="button" data-plan-delete>${escapeHTML(BLD.delete)}</button>` : ''}
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  const base = planUrl(p.id);
  $('[data-plan-delete]', form)?.addEventListener('click', async () => {
    if (!await confirmDialog({ title: planT('form.deleteTitle', { name: a.name }), body: f('deleteBody'), okLabel: BLD.delete })) return;
    try {
      planKeep(p.id, await api(`${base}/activities/${encodeURIComponent(a.id)}`, { method: 'DELETE' }));
      toast(f('deleted'));
      closeDrawer();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(planErrorText(err, BLD.saveFailed));
    }
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const name = $('#ac-name', form).value.trim();
    if (!name) return toast(planErrorText({ code: 'name_required' }, BLD.saveFailed));
    const payload = {
      code: $('#ac-code', form).value.trim(),
      name,
      group: $('#ac-group', form).value.trim(),
      phaseId: $('#ac-phase', form)?.value || '',
      durationDays: Math.max(0, Math.round(Number($('#ac-duration', form).value) || 0)),
      predecessors: $('#ac-follows', form).value.trim(),
      startNoEarlierThan: $('#ac-before', form).value,
      employeeId: $('#ac-employee', form)?.value || '',
      supplierId: $('#ac-supplier', form)?.value || '',
      leadDays: Math.round(Number($('#ac-lead', form)?.value) || 0),
      notes: $('#ac-notes', form).value.trim(),
    };
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      planKeep(p.id, await api(activity ? `${base}/activities/${encodeURIComponent(a.id)}` : `${base}/activities`, { method: activity ? 'PATCH' : 'POST', body: JSON.stringify(payload) }));
      toast(f(activity ? 'saved' : 'created'));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(planErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(activity ? f('editTitle') : f('newTitle'), form, true, { eyebrow: projectLabel(p) });
}

// ── Progress: the form a row opens ───────────────────────────────────────────────────────────────

function openPlanProgressForm(r, activity) {
  const p = r.project;
  const a = activity;
  const g = key => planT(`progress.${key}`);
  const zoneRow = (z = { name: '', progressPct: 0 }) => `<div class="plan-zone" data-zone>
    <input class="inp" data-zone-name maxlength="60" value="${escapeHTML(z.name)}" placeholder="${escapeHTML(g('zonePh'))}" aria-label="${escapeHTML(g('zoneName'))}" />
    <div class="inp-unit"><input class="inp inp--mono inp--right" data-zone-pct type="number" min="0" max="100" step="5" value="${clampPct(z.progressPct)}" aria-label="${escapeHTML(g('done'))}" /><span class="inp-unit__label">%</span></div>
    <button class="iconbtn iconbtn--danger" type="button" data-zone-remove title="${escapeHTML(g('zoneRemove'))}" aria-label="${escapeHTML(g('zoneRemove'))}">×</button></div>`;
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    ${dashFacts([
      [planT('th.start'), `${fmtDay(a.start)} – ${fmtDay(a.finish)}`],
      [planT('th.duration'), a.milestone ? planT('milestone') : planDays(a.durationDays)],
      a.predecessors ? [planT('th.follows'), a.predecessors] : null,
      a.state === 'DONE' ? null : [planT('th.float'), a.critical ? planT('critical') : (a.floatDays == null ? '—' : planDays(a.floatDays))],
      a.baselineStart ? [planT('baselineLabel'), `${fmtDay(a.baselineStart)} – ${fmtDay(a.baselineFinish)}${a.finishVarianceDays ? ` (${planVariance(a.finishVarianceDays)})` : ''}`] : null,
      a.awardBy ? [planT('progress.awardBy'), fmtDay(a.awardBy)] : null,
      a.employeeName ? [planT('form.employee'), a.employeeName] : null,
      a.supplierName ? [planT('form.supplier'), a.supplierName] : null,
    ])}
    <div class="form__row"><label class="lbl" for="ap-pct">${escapeHTML(g('done'))}</label>
      <div class="inp-unit"><input class="inp inp--mono inp--right" id="ap-pct" type="number" min="0" max="100" step="5" value="${clampPct(a.progressPct)}" /><span class="inp-unit__label">%</span></div></div>
    <div class="chip-picks" data-pcts>${[0, 25, 50, 75, 100].map(v => `<button class="chip" type="button" data-pct="${v}">${v}%</button>`).join('')}</div>
    <div class="form__row"><div class="form__row-head"><span class="lbl">${escapeHTML(g('zones'))} ${planOptional()}</span>
      <div class="actions"><button class="btn btn--sm btn--ghost" type="button" data-zone-add>${escapeHTML(g('zoneAdd'))}</button></div></div>
      <div class="plan-zones" data-zones>${a.zones.map(zoneRow).join('')}</div>
      <p class="hint">${escapeHTML(g('zonesHint'))}</p></div>
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="ap-start">${escapeHTML(g('actualStart'))} ${planOptional()}</label>
        <input class="inp inp--mono" id="ap-start" type="date" max="${escapeHTML(r.schedule.today)}" value="${escapeHTML(a.actualStart || '')}" /></div>
      <div class="form__row"><label class="lbl" for="ap-finish">${escapeHTML(g('actualFinish'))} ${planOptional()}</label>
        <input class="inp inp--mono" id="ap-finish" type="date" max="${escapeHTML(r.schedule.today)}" value="${escapeHTML(a.actualFinish || '')}" /></div>
    </div>
    <p class="hint">${escapeHTML(g('actualHint'))}</p>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-plan-edit>${escapeHTML(g('edit'))}</button>
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  const zones = $('[data-zones]', form);
  const pct = $('#ap-pct', form);
  // With zones, the activity's progress is their average and the field only shows it.
  const syncZones = () => {
    const rows = $$('[data-zone]', zones);
    const measured = rows.length > 0;
    pct.disabled = measured;
    $$('[data-pct]', form).forEach(b => { b.disabled = measured; });
    if (measured) pct.value = Math.round(rows.reduce((sum, row) => sum + clampPct($('[data-zone-pct]', row).value), 0) / rows.length);
  };
  const bindZone = row => {
    $('[data-zone-remove]', row).addEventListener('click', () => { row.remove(); syncZones(); });
    $('[data-zone-pct]', row).addEventListener('input', syncZones);
  };
  $$('[data-zone]', zones).forEach(bindZone);
  $('[data-zone-add]', form).addEventListener('click', () => {
    zones.insertAdjacentHTML('beforeend', zoneRow());
    bindZone(zones.lastElementChild);
    $('[data-zone-name]', zones.lastElementChild).focus();
    syncZones();
  });
  $$('[data-pct]', form).forEach(b => b.addEventListener('click', () => { pct.value = b.dataset.pct; }));
  syncZones();
  bindDrawerClose(form);
  // The edit form replaces this one; the record is still on the trail, so a save goes back to it.
  $('[data-plan-edit]', form).addEventListener('click', () => openPlanActivityForm(r, a));
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const rows = $$('[data-zone]', zones);
    const payload = {
      progressPct: clampPct(pct.value),
      zones: rows.map(row => ({ name: $('[data-zone-name]', row).value.trim(), progressPct: clampPct($('[data-zone-pct]', row).value) })),
      actualStart: $('#ap-start', form).value,
      actualFinish: $('#ap-finish', form).value,
    };
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      planKeep(p.id, await api(`${planUrl(p.id)}/activities/${encodeURIComponent(a.id)}/progress`, { method: 'POST', body: JSON.stringify(payload) }));
      toast(BLD.progressSaved);
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(planErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(`${a.code} · ${a.name}`, form, false, { eyebrow: projectLabel(p) });
}

// ── The working calendar ─────────────────────────────────────────────────────────────────────────

function openPlanCalendarForm(r) {
  const p = r.project;
  const s = r.schedule;
  const c = (key, params) => planT(`calendar.${key}`, params);
  // 2024-01-01 was a Monday: seven days from it name the week in the page's language.
  const weekday = n => new Date(Date.UTC(2024, 0, n)).toLocaleDateString(uiLocale(), { weekday: 'long', timeZone: 'UTC' });
  let holidays = [...s.holidays];
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(c('intro'))}</p>
    <div class="form__row"><label class="lbl" for="cal-start">${escapeHTML(c('start'))}</label>
      <input class="inp inp--mono" id="cal-start" type="date" required value="${escapeHTML(s.start)}" /><p class="hint">${escapeHTML(c('startHint'))}</p></div>
    <div class="form__row"><span class="lbl" id="cal-days-label">${escapeHTML(c('days'))}</span>
      <div class="form__checks" role="group" aria-labelledby="cal-days-label">${[1, 2, 3, 4, 5, 6, 7].map(n => `<label class="form__check"><input type="checkbox" data-work-day="${n}"${s.workDays.includes(n) ? ' checked' : ''} /> ${escapeHTML(weekday(n))}</label>`).join('')}</div></div>
    <div class="form__row"><label class="lbl" for="cal-holiday">${escapeHTML(c('holidays'))}</label>
      <div class="tokens" data-holidays><input class="tokens__input" id="cal-holiday" type="date" aria-label="${escapeHTML(c('holidayAdd'))}" /></div>
      <p class="hint">${escapeHTML(c('holidaysHint'))}</p></div>
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button><button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button></div>`;
  const box = $('[data-holidays]', form);
  const input = $('#cal-holiday', form);
  const drawHolidays = () => {
    $$('.token', box).forEach(t => t.remove());
    holidays.sort();
    input.insertAdjacentHTML('beforebegin', holidays.map(day => `<span class="token"><span class="token__text">${escapeHTML(fmtDay(day))}</span><button class="token__rm" type="button" data-holiday-remove="${escapeHTML(day)}" aria-label="${escapeHTML(c('holidayRemove', { date: fmtDay(day) }))}">×</button></span>`).join(''));
    $$('[data-holiday-remove]', box).forEach(b => b.addEventListener('click', () => { holidays = holidays.filter(d => d !== b.dataset.holidayRemove); drawHolidays(); input.focus(); }));
  };
  input.addEventListener('change', () => {
    // Typing a date is valid before its year is (25/12/2 is the year 2): the day is taken once the year looks real.
    const year = Number(input.value.slice(0, 4));
    if (!input.value || year < 1990 || year > 2200) return;
    if (!holidays.includes(input.value)) holidays.push(input.value);
    input.value = '';
    drawHolidays();
    input.focus();
  });
  drawHolidays();
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const workDays = $$('[data-work-day]', form).filter(b => b.checked).map(b => Number(b.dataset.workDay));
    if (!workDays.length) return toast(planErrorText({ code: 'invalid_work_days' }, BLD.saveFailed));
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      planKeep(p.id, await api(`${planUrl(p.id)}/calendar`, { method: 'PUT', body: JSON.stringify({ start: $('#cal-start', form).value, workDays, holidays }) }));
      toast(c('saved'));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(planErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(c('title'), form, false, { eyebrow: projectLabel(p) });
}

// ── Import ───────────────────────────────────────────────────────────────────────────────────────

function openPlanImportForm(r) {
  const p = r.project;
  const has = r.schedule?.activities.length > 0;
  const i = (key, params) => planT(`import.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(i('intro'))}</p>
    <div class="form__row"><label class="lbl" for="im-file">${escapeHTML(i('file'))} <span class="req">●</span></label>
      <input class="inp" id="im-file" type="file" accept=".xlsx,.xml,application/xml,text/xml,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" required />
      <p class="hint">${escapeHTML(i('fileHint'))}</p></div>
    ${has ? `<div class="form__row"><label class="lbl" for="im-mode">${escapeHTML(i('mode'))}</label>
      <select class="sel" id="im-mode"><option value="replace">${escapeHTML(i('replace'))}</option><option value="append">${escapeHTML(i('append'))}</option></select>
      <p class="hint" data-mode-hint>${escapeHTML(i('replaceHint'))}</p></div>` : ''}
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button><button class="btn btn--accent" type="submit">${escapeHTML(i('run'))}</button></div>`;
  $('#im-mode', form)?.addEventListener('change', e => { $('[data-mode-hint]', form).textContent = i(e.target.value === 'append' ? 'appendHint' : 'replaceHint'); });
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const file = $('#im-file', form).files[0];
    if (!file) return toast(i('chooseFile'));
    const mode = $('#im-mode', form)?.value || 'replace';
    if (has && mode === 'replace' && !await confirmDialog({ title: i('replaceTitle', { n: r.schedule.activities.length }), body: i('replaceBody'), okLabel: i('run') })) return;
    const body = new FormData();
    body.append('file', file, file.name);
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const schedule = await api(`${planUrl(p.id)}/import?mode=${mode}`, { method: 'POST', body });
      planKeep(p.id, schedule);
      planNotice = { projectId: p.id, count: schedule.activities.length, warnings: schedule.warnings || [] };
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(planErrorText(err, i('failed')));
    }
  });
  openDrawer(i('title'), form, false, { eyebrow: projectLabel(p) });
}
