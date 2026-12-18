/* A project's tasks and meetings (/app → Projects → a project → Tasks, Meetings): what each person owes the project,
   and the minutes of its meetings, whose decisions become tasks in one click. The server numbers them, says what is
   overdue and keeps what each decision became; this page types them in and shows them. The project's record
   (projects.js) draws the panes and wires them; the forms and the minutes open from it through the drawer's trail. */

const ptkT = (key, params) => bt(`task.${key}`, params);
const ptkOr = (key, fallback) => btOr(`task.${key}`, fallback);
const mtgT = (key, params) => bt(`meeting.${key}`, params);
const mtgOr = (key, fallback) => btOr(`meeting.${key}`, fallback);
const ptkBase = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}`;
const ptkOptional = () => `<span class="opt">${escapeHTML(STR.optional)}</span>`;
const PTK_PRIORITIES = ['CRITICAL', 'HIGH', 'NORMAL'];

// The lists of the project last looked at: undefined until fetched, null when that failed. They survive the record being
// drawn again after a form saved, which refreshes them before it closes, so the record comes back with the change in it.
const ptkData = { projectId: null, tasks: undefined, meetings: undefined, busy: {} };
// What the Tasks pane shows; it survives the record being drawn again.
const ptkUi = { filter: 'open' };

const PTK_FILTERS = {
  open: t => t.status === 'OPEN',
  overdue: t => t.overdue,
  done: t => t.status === 'DONE',
  all: () => true,
};

const ptkPriorityPill = p => (p === 'NORMAL' ? '' : bldPill(btOr(`task.priority.${p}`, p), p === 'CRITICAL' ? 'bad' : 'warn'));
const ptkStatusLabel = s => btOr(`task.status.${s}`, s);

/** What a refused request says: the codes tasks and meetings have of their own first, then the Building page's. */
function ptkErrorText(err, fallback) {
  const code = err?.code || '';
  const detail = err?.detail || '';
  const own = code ? ptkOr(`err.${code}`, '') || mtgOr(`err.${code}`, '') : '';
  return own ? own.replace('{detail}', detail) : buildingErrorText(err, fallback);
}

function ptkSlot(projectId) {
  if (ptkData.projectId !== projectId) Object.assign(ptkData, { projectId, tasks: undefined, meetings: undefined, busy: {} });
  return ptkData;
}

/** What the tabs count: what is known of the lists, else what the project said when it was loaded. */
const ptkOpenCount = r => (ptkData.projectId === r.project.id && ptkData.tasks ? ptkData.tasks.open : r.project.openTaskCount ?? 0);
const mtgCount = r => (ptkData.projectId === r.project.id && ptkData.meetings ? ptkData.meetings.length : r.project.meetingCount ?? 0);

/** Fetches one list for the record and draws it again; a failure leaves a retry. */
async function ptkFetch(projectId, kind) {
  const d = ptkSlot(projectId);
  if (d.busy[kind]) return;
  d.busy[kind] = true;
  let value;
  try {
    value = await api(`${ptkBase(projectId)}/${kind}`);
  } catch (err) {
    d.busy[kind] = false;
    if (err?.message === 'unauthorized') return;
    value = null;
  }
  d.busy[kind] = false;
  if (ptkData.projectId !== projectId) return;
  d[kind] = value;
  if (projectRecord?.project.id === projectId) renderProjectRecord();
}

/** Fetches both lists again after a write, so the record the form goes back to shows it. A failure leaves them to be fetched when drawn. */
async function ptkRefresh(projectId) {
  const [tasks, meetings] = await Promise.all([
    api(`${ptkBase(projectId)}/tasks`).catch(() => undefined),
    api(`${ptkBase(projectId)}/meetings`).catch(() => undefined),
  ]);
  const d = ptkSlot(projectId);
  d.tasks = tasks;
  d.meetings = meetings;
}

/** An empty pane: what it is for, and the one thing to do first (wired through the record's [data-record-act]). */
const ptkEmpty = (title, desc, act, actLabel) => `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(title)}</p><p class="empty__desc">${escapeHTML(desc)}</p>
  <div class="empty__actions"><button class="btn btn--sm btn--primary" type="button" data-record-act="${act}"><span class="btn__plus">+</span> ${escapeHTML(actLabel)}</button></div></div></div>`;
/** The pane's foot, where the one thing to add goes (the Activities pane's place for it too). */
const ptkFoot = (act, label) => `<div class="record__pane-foot"><button class="btn btn--sm btn--primary" type="button" data-record-act="${act}"><span class="btn__plus">+</span> ${escapeHTML(label)}</button></div>`;
const ptkLoading = () => `<p class="hint">${escapeHTML(CRM.loading)}</p>`;
const ptkFailed = act => `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p>
  <div class="empty__actions"><button class="btn btn--sm" type="button" data-ptk-act="${act}">${escapeHTML(ptkT('retry'))}</button></div></div></div>`;

// ── Tasks ────────────────────────────────────────────────────────────────────────────────────────

/** The record's pane for the Tasks tab: loads the list the first time it is shown. */
function projectTasksPane(r) {
  const d = ptkSlot(r.project.id);
  if (d.tasks === undefined) {
    ptkFetch(r.project.id, 'tasks');
    return ptkLoading();
  }
  if (d.tasks === null) return ptkFailed('retry-tasks');
  const list = d.tasks;
  if (!list.tasks.length) return ptkEmpty(ptkT('empty'), ptkT('emptyDesc'), 'task', ptkT('add'));
  const filter = PTK_FILTERS[ptkUi.filter] ? ptkUi.filter : 'open';
  const shown = list.tasks.filter(PTK_FILTERS[filter]);
  const chips = ['open', 'overdue', 'done', 'all'].map(f => {
    const n = list.tasks.filter(PTK_FILTERS[f]).length;
    return `<button class="chip${filter === f ? ' is-on' : ''}" type="button" data-ptk-filter="${f}">${escapeHTML(ptkT(`filter.${f}`))}${n ? `<span class="chip__count">${n}</span>` : ''}</button>`;
  }).join('');
  const th = key => `<th>${escapeHTML(ptkT(`th.${key}`))}</th>`;
  const panel = bldPanel({
    title: ptkT('title'),
    tag: shown.length,
    tools: chips,
    head: `<tr>${th('task')}${th('owner')}${th('due')}${th('priority')}<th></th></tr>`,
    rows: shown.map(ptkRowHtml).join(''),
    empty: ptkT('filterEmpty'),
  });
  return `<div class="record__stack">${recordKpisHtml(ptkKpis(list))}${panel}<p class="hint">${escapeHTML(ptkT('hint'))}</p>${ptkFoot('task', ptkT('add'))}</div>`;
}

function ptkKpis(list) {
  const open = list.tasks.filter(PTK_FILTERS.open);
  const late = open.filter(t => t.overdue);
  // The server lists what is open by its day, so the first one not late that has a day is the next to fall due.
  const next = open.find(t => t.dueDate && !t.overdue);
  return [
    { label: ptkT('kpi.open'), value: String(list.open), sub: ptkT('kpi.openSub', { n: list.done }) },
    { label: ptkT('kpi.overdue'), value: String(list.overdue), sub: late.length ? ptkT('kpi.oldest', { n: Math.max(...late.map(t => t.daysLate)) }) : ptkT('kpi.noneLate'), tone: late.length ? 'bad' : '' },
    { label: ptkT('kpi.next'), value: next ? fmtDay(next.dueDate) : '—', sub: next ? next.title : ptkT('kpi.noNext') },
  ];
}

function ptkRowHtml(t) {
  const done = t.status === 'DONE';
  const sub = [t.number, t.meetingNumber ? ptkT('fromMeeting', { number: t.meetingNumber }) : ''].filter(Boolean).join(' · ');
  const pill = t.overdue ? bldPill(BLD.overdue, 'bad') : bldPill(ptkStatusLabel(t.status), done ? 'ok' : '');
  let due = `<span class="muted">${escapeHTML(ptkT('noDate'))}</span>`;
  if (t.dueDate) {
    const note = t.overdue ? ptkT('daysLate', { n: t.daysLate }) : done ? ptkT('doneOn', { date: fmtDay(t.completedAt) }) : relDay(t.dueDate);
    due = `<span class="nowrap">${escapeHTML(fmtDay(t.dueDate))}</span><div class="sub${t.overdue ? ' schedule--behind' : ''}">${escapeHTML(note)}</div>`;
  } else if (done) {
    due += `<div class="sub">${escapeHTML(ptkT('doneOn', { date: fmtDay(t.completedAt) }))}</div>`;
  }
  return `<tr class="conversation-row${t.overdue ? ' is-overdue' : done ? ' is-paid' : ''}" data-ptk-open="${escapeHTML(t.id)}" tabindex="0">
    <td class="name long"><div class="tbl__title"><span>${escapeHTML(t.title)}</span><span class="tbl__aside">${pill}</span></div><div class="sub">${escapeHTML(sub)}</div></td>
    <td${cellLabel(ptkT('th.owner'))}>${t.ownerName ? escapeHTML(t.ownerName) : `<span class="muted">${escapeHTML(ptkT('noOwner'))}</span>`}</td>
    <td class="nowrap"${cellLabel(ptkT('th.due'))}>${due}</td>
    <td${cellLabel(ptkT('th.priority'))}>${ptkPriorityPill(t.priority)}</td>
    <td class="right nowrap"><button class="btn btn--sm btn--ghost" type="button" data-ptk-toggle="${escapeHTML(t.id)}">${escapeHTML(ptkT(done ? 'reopen' : 'markDone'))}</button></td>
  </tr>`;
}

/** Wires the Tasks pane of a drawn record. */
function wireProjectTasks(body, r) {
  $$('[data-ptk-filter]', body).forEach(b => b.addEventListener('click', () => { ptkUi.filter = b.dataset.ptkFilter; renderProjectRecord(); }));
  $$('[data-ptk-act]', body).forEach(b => b.addEventListener('click', () => { ptkSlot(r.project.id).tasks = undefined; renderProjectRecord(); }));
  $$('[data-ptk-toggle]', body).forEach(b => b.addEventListener('click', e => { e.stopPropagation(); ptkToggle(r, b); }));
  const open = id => {
    const task = ptkData.tasks?.tasks.find(t => t.id === id);
    if (task) openFromProject(() => openProjectTaskForm(r.project, task));
  };
  $$('[data-ptk-open]', body).forEach(row => {
    row.addEventListener('click', () => open(row.dataset.ptkOpen));
    row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) open(row.dataset.ptkOpen); });
  });
}

/** Marks a task done, or open again, from its row. */
async function ptkToggle(r, btn) {
  const task = ptkData.tasks?.tasks.find(t => t.id === btn.dataset.ptkToggle);
  if (!task) return;
  const to = task.status === 'DONE' ? 'OPEN' : 'DONE';
  btn.disabled = true;
  try {
    const saved = await api(`/app/api/building/tasks/${encodeURIComponent(task.id)}`, { method: 'PATCH', body: JSON.stringify({ status: to }) });
    toast(ptkT(to === 'DONE' ? 'nowDone' : 'nowOpen', { number: saved.number }));
    await ptkRefresh(r.project.id);
    renderProjectRecord();
  } catch (err) {
    btn.disabled = false;
    if (err?.message !== 'unauthorized') toast(ptkErrorText(err, BLD.saveFailed));
  }
}

/**
 * The task form: a new task of [project], an edit of [task], or, with [decision] ({ meetingId, decisionId, text }), the
 * task a decision of a meeting turns into, which has the decision's words to start with.
 */
async function openProjectTaskForm(project, task = null, decision = null) {
  const employees = hasModule('employees') ? await api('/app/api/crm/employees').catch(() => []) : [];
  const t = task || {};
  const f = (key, params) => ptkT(`form.${key}`, params);
  const fromText = decision ? (decision.text.length > 160 ? `${decision.text.slice(0, 159).trimEnd()}…` : decision.text) : '';
  const pick = (list, current) => list.map(x => `<option value="${escapeHTML(x.id)}"${x.id === current ? ' selected' : ''}>${escapeHTML(x.name)}</option>`).join('');
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    ${decision ? `<div class="form__row"><span class="lbl">${escapeHTML(f('decision'))}</span><p class="panel__text">${escapeHTML(decision.text)}</p></div>` : ''}
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="pt-title">${escapeHTML(f('title'))} <span class="req">●</span></label>
        <input class="inp" id="pt-title" maxlength="160" required value="${escapeHTML(t.title || fromText)}" placeholder="${escapeHTML(f('titlePh'))}" /></div>
      ${employees.length ? `<div class="form__row"><label class="lbl" for="pt-owner">${escapeHTML(f('owner'))} ${ptkOptional()}</label>
        <select class="sel" id="pt-owner"><option value="">—</option>${pick(employees, t.ownerId)}</select></div>` : ''}
      <div class="form__row"><label class="lbl" for="pt-due">${escapeHTML(f('due'))} ${ptkOptional()}</label>
        <input class="inp inp--mono" id="pt-due" type="date" value="${escapeHTML(t.dueDate || '')}" /></div>
      <div class="form__row"><label class="lbl" for="pt-priority">${escapeHTML(f('priority'))}</label>
        <select class="sel" id="pt-priority">${PTK_PRIORITIES.map(p => `<option value="${p}"${p === (t.priority || 'NORMAL') ? ' selected' : ''}>${escapeHTML(btOr(`task.priority.${p}`, p))}</option>`).join('')}</select></div>
      ${task ? `<div class="form__row"><label class="lbl" for="pt-status">${escapeHTML(f('status'))}</label>
        <select class="sel" id="pt-status">${['OPEN', 'DONE'].map(s => `<option value="${s}"${s === t.status ? ' selected' : ''}>${escapeHTML(ptkStatusLabel(s))}</option>`).join('')}</select></div>` : ''}
      <div class="form__row form__row--full"><label class="lbl" for="pt-notes">${escapeHTML(f('notes'))} ${ptkOptional()}</label>
        <textarea class="txt" id="pt-notes" maxlength="4000">${escapeHTML(t.notes || '')}</textarea></div>
    </div>
    ${task?.meetingNumber ? `<p class="hint">${escapeHTML(ptkT('fromMeeting', { number: task.meetingNumber }))}${task.meetingTitle ? ` · ${escapeHTML(task.meetingTitle)}` : ''}</p>` : ''}
    <div class="drawer__foot">
      ${task ? `<button class="btn btn--ghost" type="button" data-ptk-delete>${escapeHTML(BLD.delete)}</button>` : ''}
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  $('[data-ptk-delete]', form)?.addEventListener('click', async () => {
    if (!await confirmDialog({ title: f('deleteTitle', { number: t.number }), body: f('deleteBody'), okLabel: BLD.delete })) return;
    try {
      await api(`/app/api/building/tasks/${encodeURIComponent(t.id)}`, { method: 'DELETE' });
      await ptkRefresh(project.id);
      toast(ptkT('deleted'));
      closeDrawer();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(ptkErrorText(err, BLD.saveFailed));
    }
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const title = $('#pt-title', form).value.trim();
    if (!title) return toast(ptkErrorText({ code: 'title_required' }, BLD.saveFailed));
    const payload = {
      title,
      ownerId: $('#pt-owner', form)?.value || '',
      dueDate: $('#pt-due', form).value,
      priority: $('#pt-priority', form).value,
      notes: $('#pt-notes', form).value.trim(),
    };
    if (task) payload.status = $('#pt-status', form).value;
    // A decision's task keeps the decision's whole words in its notes when they were too long for a title, unless some were typed.
    if (decision && !payload.notes) delete payload.notes;
    const url = task ? `/app/api/building/tasks/${encodeURIComponent(t.id)}`
      : decision ? `/app/api/building/meetings/${encodeURIComponent(decision.meetingId)}/decisions/${encodeURIComponent(decision.decisionId)}/task`
        : `${ptkBase(project.id)}/tasks`;
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(url, { method: task ? 'PATCH' : 'POST', body: JSON.stringify(payload) });
      await ptkRefresh(project.id);
      toast(ptkT(task ? 'saved' : 'created'));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(ptkErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(task ? f('editTitle', { number: t.number }) : decision ? f('fromDecisionTitle') : f('newTitle'), form, true, { eyebrow: projectLabel(project) });
}

// ── Meetings ─────────────────────────────────────────────────────────────────────────────────────

/** The record's pane for the Meetings tab: loads the list the first time it is shown. */
function projectMeetingsPane(r) {
  const d = ptkSlot(r.project.id);
  if (d.meetings === undefined) {
    ptkFetch(r.project.id, 'meetings');
    return ptkLoading();
  }
  if (d.meetings === null) return ptkFailed('retry-meetings');
  if (!d.meetings.length) return ptkEmpty(mtgT('empty'), mtgT('emptyDesc'), 'meeting', mtgT('add'));
  const th = key => `<th>${escapeHTML(mtgT(`th.${key}`))}</th>`;
  const rows = d.meetings.map(m => {
    const withTask = m.decisions.filter(x => x.task).length;
    return `<tr class="conversation-row" data-mtg-open="${escapeHTML(m.id)}" tabindex="0">
      <td class="mono nowrap"${cellLabel(mtgT('th.date'))}>${escapeHTML(fmtDay(m.date))}</td>
      <td class="name long"><div class="tbl__title"><span>${escapeHTML(m.title)}</span></div><div class="sub">${escapeHTML([m.number, m.location].filter(Boolean).join(' · '))}</div></td>
      <td${cellLabel(mtgT('th.attendees'))}>${m.attendees.length || '<span class="muted">—</span>'}</td>
      <td${cellLabel(mtgT('th.decisions'))}>${m.decisions.length ? `${m.decisions.length}<div class="sub">${escapeHTML(mtgT('withTask', { n: withTask }))}</div>` : '<span class="muted">—</span>'}</td>
    </tr>`;
  }).join('');
  const panel = bldPanel({ title: mtgT('title'), tag: d.meetings.length, head: `<tr>${th('date')}${th('meeting')}${th('attendees')}${th('decisions')}</tr>`, rows });
  return `<div class="record__stack">${panel}<p class="hint">${escapeHTML(mtgT('hint'))}</p>${ptkFoot('meeting', mtgT('add'))}</div>`;
}

/** Wires the Meetings pane of a drawn record. */
function wireProjectMeetings(body, r) {
  $$('[data-ptk-act]', body).forEach(b => b.addEventListener('click', () => { ptkSlot(r.project.id).meetings = undefined; renderProjectRecord(); }));
  const open = id => {
    const meeting = ptkData.meetings?.find(m => m.id === id);
    if (meeting) openFromProject(() => openMeetingDetail(meeting));
  };
  $$('[data-mtg-open]', body).forEach(row => {
    row.addEventListener('click', () => open(row.dataset.mtgOpen));
    row.addEventListener('keydown', e => { if (e.key === 'Enter') open(row.dataset.mtgOpen); });
  });
}

/** A meeting's minutes by id: the activity log and an agent's run open it from where they only know the id. */
async function openMeetingById(id) {
  let meeting;
  try { meeting = await api(`/app/api/building/meetings/${encodeURIComponent(id)}`); } catch { return toast(STR.loadFailed); }
  openMeetingDetail(meeting);
}

/** A task by id (an agent's run is about one): its project's record, on the Tasks tab. */
async function openProjectTaskById(id) {
  let task;
  try { task = await api(`/app/api/building/tasks/${encodeURIComponent(id)}`); } catch { return toast(STR.loadFailed); }
  await ensureBuildingProjects().catch(() => {});
  openProjectDrawer(task.projectId, 'tasks');
}

/** The minutes: who came, what was discussed, what was decided and what each decision became. */
function openMeetingDetail(meeting) {
  const here = { key: `meeting:${meeting.id}`, label: meeting.number, open: () => openMeetingById(meeting.id) };
  const project = { id: meeting.projectId, number: meeting.projectNumber, name: meeting.projectName };
  const body = document.createElement('div');
  body.className = 'record';
  const taskLine = d => {
    const t = d.task;
    const pill = t.overdue ? bldPill(BLD.overdue, 'bad') : bldPill(ptkStatusLabel(t.status), t.status === 'DONE' ? 'ok' : '');
    const detail = [t.ownerName, t.dueDate ? fmtDay(t.dueDate) : ''].filter(Boolean).join(' · ');
    return `<button class="decision__task" type="button" data-mtg-task="${escapeHTML(t.id)}">${pill}<span class="decision__task-text"><strong>${escapeHTML(t.number)}</strong>${detail ? ` · ${escapeHTML(detail)}` : ''}</span></button>`;
  };
  const points = meeting.points.length
    ? `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(mtgT('points'))} <span class="tag">${meeting.points.length}</span></h2></header>
        <div class="panel__body"><ol class="plain-list plain-list--steps">${meeting.points.map(p => `<li>${escapeHTML(p)}</li>`).join('')}</ol></div></section>`
    : '';
  const decisions = `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(mtgT('decisions'))} <span class="tag">${meeting.decisions.length}</span></h2></header>
    ${meeting.decisions.length
      ? `<ul class="decisions">${meeting.decisions.map(d => `<li class="decision"><p class="decision__text">${escapeHTML(d.text)}</p>
          <div class="decision__side">${d.task ? taskLine(d) : `<button class="btn btn--sm" type="button" data-mtg-make="${escapeHTML(d.id)}">${escapeHTML(mtgT('makeTask'))}</button>`}</div></li>`).join('')}</ul>`
      : `<div class="panel__body"><p class="dash-empty">${escapeHTML(mtgT('noDecisions'))}</p></div>`}</section>`;
  body.innerHTML = `
    ${recordFieldsHtml([
      [mtgT('date'), escapeHTML(fmtDay(meeting.date))],
      meeting.location ? [mtgT('location'), escapeHTML(meeting.location)] : null,
      [BLD.project, docClientHtml(project.name, !linksBackTo(`project:${project.id}`))],
      meeting.attendees.length ? [mtgT('attendees'), escapeHTML(meeting.attendees.map(a => a.name).join(', '))] : null,
      [STR.detailCreated, escapeHTML(`${fmtDay(meeting.createdAt)} · ${meeting.createdBy}`)],
    ])}
    ${points}
    ${decisions}
    ${textPanel(mtgT('notes'), meeting.notes)}
    ${docFootHtml(`
      <button class="btn btn--sm btn--ghost" type="button" data-mtg-delete>${escapeHTML(BLD.delete)}</button>
      <button class="btn btn--sm btn--primary" type="button" data-mtg-edit>${escapeHTML(BLD.edit)}</button>`)}`;
  $('[data-detail-link]', body)?.addEventListener('click', async () => {
    await ensureBuildingProjects().catch(() => {});
    openFrom(here, () => openProjectDrawer(project.id, 'meetings'));
  });
  $('[data-mtg-edit]', body).addEventListener('click', () => openFrom(here, () => openMeetingForm(project, meeting)));
  $$('[data-mtg-make]', body).forEach(b => b.addEventListener('click', () => {
    const decision = meeting.decisions.find(d => d.id === b.dataset.mtgMake);
    if (decision) openFrom(here, () => openProjectTaskForm(project, null, { meetingId: meeting.id, decisionId: decision.id, text: decision.text }));
  }));
  $$('[data-mtg-task]', body).forEach(b => b.addEventListener('click', async () => {
    let task;
    try { task = await api(`/app/api/building/tasks/${encodeURIComponent(b.dataset.mtgTask)}`); } catch { return toast(STR.loadFailed); }
    openFrom(here, () => openProjectTaskForm(project, task));
  }));
  $('[data-mtg-delete]', body).addEventListener('click', async () => {
    if (!await confirmDialog({ title: mtgT('form.deleteTitle', { number: meeting.number }), body: mtgT('form.deleteBody'), okLabel: BLD.delete })) return;
    try {
      await api(`/app/api/building/meetings/${encodeURIComponent(meeting.id)}`, { method: 'DELETE' });
      await ptkRefresh(project.id);
      toast(mtgT('deleted'));
      closeDrawer();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(ptkErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(meeting.title, body, true, { page: true, eyebrow: [meeting.number, projectLabel(project)].filter(Boolean).join(' · ') });
}

/** The minutes' form: a new meeting of [project], or an edit of [meeting]. */
async function openMeetingForm(project, meeting = null) {
  const staff = hasModule('employees') ? await api('/app/api/crm/employees').catch(() => []) : [];
  const m = meeting || {};
  const f = (key, params) => mtgT(`form.${key}`, params);
  const row = (kind, value = '', id = '') => `<div class="list-editor__row" data-row="${kind}"${id ? ` data-id="${escapeHTML(id)}"` : ''}>
    <input class="inp" data-row-text maxlength="1000" value="${escapeHTML(value)}" placeholder="${escapeHTML(f(`${kind}Ph`))}" aria-label="${escapeHTML(f(kind))}" />
    <button class="iconbtn iconbtn--danger" type="button" data-row-remove title="${escapeHTML(f('remove'))}" aria-label="${escapeHTML(f('remove'))}">×</button></div>`;
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="mt-title">${escapeHTML(f('title'))} <span class="req">●</span></label>
        <input class="inp" id="mt-title" maxlength="160" required value="${escapeHTML(m.title || '')}" placeholder="${escapeHTML(f('titlePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="mt-date">${escapeHTML(f('date'))} <span class="req">●</span></label>
        <input class="inp inp--mono" id="mt-date" type="date" required value="${escapeHTML(m.date || todayKey())}" /></div>
      <div class="form__row"><label class="lbl" for="mt-location">${escapeHTML(f('location'))} ${ptkOptional()}</label>
        <input class="inp" id="mt-location" maxlength="160" value="${escapeHTML(m.location || '')}" placeholder="${escapeHTML(f('locationPh'))}" /></div>
      <div class="form__row form__row--full"><label class="lbl" for="mt-attendees">${escapeHTML(f('attendees'))} ${ptkOptional()}</label>
        <textarea class="txt" id="mt-attendees" rows="4" placeholder="${escapeHTML(f('attendeesPh'))}">${escapeHTML((m.attendees || []).map(a => a.name).join('\n'))}</textarea>
        ${staff.length ? `<select class="sel" id="mt-member" aria-label="${escapeHTML(f('addMember'))}"><option value="">${escapeHTML(f('addMember'))}</option>${staff.map(x => `<option value="${escapeHTML(x.name)}">${escapeHTML(x.name)}</option>`).join('')}</select>` : ''}
        <p class="hint">${escapeHTML(f('attendeesHint'))}</p></div>
    </div>
    <div class="form__row"><div class="form__row-head"><span class="lbl">${escapeHTML(f('points'))} ${ptkOptional()}</span>
      <div class="actions"><button class="btn btn--sm btn--ghost" type="button" data-row-add="point">${escapeHTML(f('pointAdd'))}</button></div></div>
      <div class="list-editor" data-rows="point">${(m.points || []).map(p => row('point', p)).join('')}</div></div>
    <div class="form__row"><div class="form__row-head"><span class="lbl">${escapeHTML(f('decisions'))} ${ptkOptional()}</span>
      <div class="actions"><button class="btn btn--sm btn--ghost" type="button" data-row-add="decision">${escapeHTML(f('decisionAdd'))}</button></div></div>
      <div class="list-editor" data-rows="decision">${(m.decisions || []).map(d => row('decision', d.text, d.id)).join('')}</div>
      <p class="hint">${escapeHTML(f('decisionsHint'))}</p></div>
    <div class="form__row"><label class="lbl" for="mt-notes">${escapeHTML(f('notes'))} ${ptkOptional()}</label>
      <textarea class="txt" id="mt-notes" maxlength="4000">${escapeHTML(m.notes || '')}</textarea></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  const bindRow = el => $('[data-row-remove]', el).addEventListener('click', () => el.remove());
  $$('.list-editor__row', form).forEach(bindRow);
  $$('[data-row-add]', form).forEach(b => b.addEventListener('click', () => {
    const list = $(`[data-rows="${b.dataset.rowAdd}"]`, form);
    list.insertAdjacentHTML('beforeend', row(b.dataset.rowAdd));
    bindRow(list.lastElementChild);
    $('[data-row-text]', list.lastElementChild).focus();
  }));
  // A team member picked from the list goes on a line of their own, unless they are already there.
  const people = $('#mt-attendees', form);
  $('#mt-member', form)?.addEventListener('change', e => {
    const name = e.target.value;
    e.target.value = '';
    if (!name || people.value.split('\n').some(line => line.trim().toLowerCase() === name.toLowerCase())) return;
    people.value = `${people.value.replace(/\s+$/, '')}${people.value.trim() ? '\n' : ''}${name}`;
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const title = $('#mt-title', form).value.trim();
    if (!title) return toast(ptkErrorText({ code: 'title_required' }, BLD.saveFailed));
    // A person already in the minutes keeps the employee they were; a new line that is a team member's name becomes that employee.
    const known = new Map((m.attendees || []).filter(a => a.employeeId).map(a => [a.name.toLowerCase(), a.employeeId]));
    const team = new Map(staff.map(x => [x.name.trim().toLowerCase(), x.id]));
    const attendees = people.value.split('\n').map(line => line.trim()).filter(Boolean).map(name => {
      const employeeId = known.get(name.toLowerCase()) || team.get(name.toLowerCase());
      return employeeId ? { name, employeeId } : { name };
    });
    const texts = kind => $$(`[data-row="${kind}"]`, form).map(el => ({ id: el.dataset.id || '', text: $('[data-row-text]', el).value.trim() })).filter(x => x.text);
    const payload = {
      title,
      date: $('#mt-date', form).value,
      location: $('#mt-location', form).value.trim(),
      attendees,
      points: texts('point').map(x => x.text),
      decisions: texts('decision').map(x => (x.id ? x : { text: x.text })),
      notes: $('#mt-notes', form).value.trim(),
    };
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = await api(meeting ? `/app/api/building/meetings/${encodeURIComponent(m.id)}` : `${ptkBase(project.id)}/meetings`, { method: meeting ? 'PATCH' : 'POST', body: JSON.stringify(payload) });
      await ptkRefresh(project.id);
      toast(mtgT(meeting ? 'saved' : 'created'));
      // A meeting just recorded opens its minutes, where the decisions are turned into tasks; an edit goes back to them.
      if (meeting) closeDrawer();
      else openMeetingDetail(saved);
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(ptkErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(meeting ? f('editTitle', { number: m.number }) : f('newTitle'), form, true, { eyebrow: projectLabel(project) });
}
