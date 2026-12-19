/* A project's snag lists (/app → Projects → a project → Snag lists): visits of the finished work that list what is left to
   fix. An internal list is the team's own and is never shown to the client. A joint list is the one agreed with the client on a
   visit made together; the team can put it on a page of its own link, where the client follows it and says, item by item, that
   a fix is right or that it is not. The items are the project's issues (site-issues.js): a supplier fixes one from the link
   they already have, a critical one stands in the way of the handover, and the history of each keeps who said what. The
   project's record (projects.js) draws the pane and wires it; a list and its forms open through the drawer's trail. */

const sgT = (key, params) => bt(`snags.${key}`, params);
const sgOr = (key, fallback) => btOr(`snags.${key}`, fallback);
const SG_API = '/app/api/building/walkthroughs';
const sgBase = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}`;
const sgOptional = () => `<span class="opt">${escapeHTML(STR.optional)}</span>`;
const SG_KINDS = ['INTERNAL', 'JOINT'];
const sgClientUrl = token => `${location.origin}/app/share/snags/${encodeURIComponent(token)}`;

// The lists of the project last looked at: undefined until fetched, null when that failed. It survives the record being drawn
// again after a form saved, which fetches it again before it closes, so the record comes back with the change in it.
const sgData = { projectId: null, list: undefined, busy: false };

const sgKindLabel = kind => sgOr(`kind.${kind}`, kind);
const sgKindPill = kind => bldPill(sgOr(`kindShort.${kind}`, sgKindLabel(kind)), kind === 'JOINT' ? 'accent' : '');

/** What a refused request says: the codes snag lists have of their own first, then the Building page's. */
function sgErrorText(err, fallback) {
  const own = err?.code ? sgOr(`err.${err.code}`, '') : '';
  return own || buildingErrorText(err, fallback);
}

/** The lists that came with the project's record: what the tab shows is never older than the record. Left out, they are fetched when the tab is drawn. */
function sgAdopt(projectId, list) {
  Object.assign(sgData, { projectId, list, busy: false });
}

function sgSlot(projectId) {
  if (sgData.projectId !== projectId) Object.assign(sgData, { projectId, list: undefined, busy: false });
  return sgData;
}

/** What the tab counts: the items of the project's lists not closed yet. */
const sgOpenCount = r => {
  const list = sgData.projectId === r.project.id ? sgData.list : null;
  return list ? list.walkthroughs.reduce((n, w) => n + w.counts.open + w.counts.fixed, 0) : 0;
};

/** Fetches the lists for the record and draws it again; a failure leaves a retry. */
async function sgFetch(projectId) {
  const d = sgSlot(projectId);
  if (d.busy) return;
  d.busy = true;
  let value;
  try {
    value = await api(`${sgBase(projectId)}/walkthroughs`);
  } catch (err) {
    d.busy = false;
    if (err?.message === 'unauthorized') return;
    value = null;
  }
  d.busy = false;
  if (sgData.projectId !== projectId) return;
  d.list = value;
  if (projectRecord?.project.id === projectId) renderProjectRecord();
}

/** Fetches the lists again after a write, so the record the drawers go back to shows it. A failure leaves it to be fetched when drawn. */
async function sgRefresh(projectId) {
  const list = await api(`${sgBase(projectId)}/walkthroughs`).catch(() => undefined);
  sgSlot(projectId).list = list;
}

// ── The Snag lists tab ───────────────────────────────────────────────────────────────────────────

function sgStatePill(w) {
  if (!w.counts.total) return bldPill(sgT('state.empty'), '');
  return w.counts.done ? bldPill(sgT('state.done'), 'ok') : bldPill(sgT('state.inProgress'), 'info');
}

function sgRowHtml(w) {
  const c = w.counts;
  const breakdown = c.total ? [sgT('row.open', { n: c.open }), c.fixed ? sgT('row.fixed', { n: c.fixed }) : '', sgT('row.closed', { n: c.closed })].filter(Boolean).join(' · ') : '';
  return `<tr class="conversation-row${c.criticalOpen ? ' is-overdue' : c.done ? ' is-paid' : ''}" data-sg-open="${escapeHTML(w.id)}" tabindex="0">
    <td class="name long">${escapeHTML(w.title)}<div class="sub">${escapeHTML([w.number, fmtDay(w.date)].join(' · '))}</div></td>
    <td${cellLabel(sgT('th.kind'))}>${sgKindPill(w.kind)}</td>
    <td${cellLabel(sgT('th.items'))}>${c.total ? escapeHTML(sgT('row.of', { closed: c.closed, total: c.total })) : '—'}${breakdown ? `<div class="sub">${escapeHTML(breakdown)}</div>` : ''}</td>
    <td${cellLabel(sgT('th.state'))}><div class="tbl__pills">${sgStatePill(w)}${w.shared ? bldPill(sgT('shared'), 'accent') : ''}${c.criticalOpen ? bldPill(sgT('row.critical', { n: c.criticalOpen }), 'bad') : ''}</div></td>
  </tr>`;
}

function sgKpis(list) {
  const sum = key => list.walkthroughs.reduce((n, w) => n + w.counts[key], 0);
  const joint = list.walkthroughs.filter(w => w.kind === 'JOINT').length;
  const critical = list.criticalOpen.length;
  return [
    { label: sgT('kpi.lists'), value: String(list.walkthroughs.length), sub: sgT('kpi.listsSub', { internal: list.walkthroughs.length - joint, joint }) },
    { label: sgT('kpi.toFix'), value: String(sum('open')), tone: sum('overdue') ? 'warn' : '', sub: sum('fixed') ? sgT('kpi.toFixSub', { n: sum('fixed') }) : sgT('kpi.toFixNone') },
    { label: sgT('kpi.critical'), value: String(critical), tone: critical ? 'bad' : '', sub: critical ? sgT('kpi.criticalSub') : sgT('kpi.noneOpen') },
  ];
}

/** The critical items not closed, on a list or not: what the handover waits for. */
function sgCriticalHtml(items) {
  if (!items.length) return '';
  const rows = items.map(i => `<li><button class="worklist__item" type="button" data-sg-issue="${escapeHTML(i.id)}" data-tone="bad"><span class="worklist__dot" aria-hidden="true"></span>
    <span class="worklist__main"><span class="worklist__title">${escapeHTML(i.title)}</span><span class="worklist__detail">${escapeHTML([i.number, i.location, i.assigneeName].filter(Boolean).join(' · '))}</span></span>
    <span class="worklist__side">${issueStatusPill(i.status, i.overdue)}</span></button></li>`).join('');
  return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(sgT('criticalTitle'))} <span class="tag">${items.length}</span></h2></header>
    <ul class="worklist worklist--wrap">${rows}</ul></section>`;
}

/** The record's pane for the Snag lists tab: loads the lists the first time it is shown. */
function projectSnagsPane(r) {
  const d = sgSlot(r.project.id);
  if (d.list === undefined) {
    sgFetch(r.project.id);
    return ptkLoading();
  }
  if (d.list === null) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p>
      <div class="empty__actions"><button class="btn btn--sm" type="button" data-sg-retry>${escapeHTML(sgT('retry'))}</button></div></div></div>`;
  }
  const list = d.list;
  if (!list.walkthroughs.length && !list.criticalOpen.length) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(sgT('empty'))}</p><p class="empty__desc">${escapeHTML(sgT('emptyDesc'))}</p>
      <div class="empty__actions"><button class="btn btn--sm btn--primary" type="button" data-record-act="walkthrough"><span class="btn__plus">+</span> ${escapeHTML(sgT('add'))}</button></div></div></div>`;
  }
  const th = key => `<th>${escapeHTML(sgT(`th.${key}`))}</th>`;
  const panel = bldPanel({
    title: sgT('title'),
    tag: list.walkthroughs.length,
    head: `<tr>${th('list')}${th('kind')}${th('items')}${th('state')}</tr>`,
    rows: list.walkthroughs.map(sgRowHtml).join(''),
    empty: sgT('noLists'),
    emptyDesc: sgT('noListsDesc'),
  });
  return `<div class="record__stack">${recordKpisHtml(sgKpis(list))}${sgCriticalHtml(list.criticalOpen)}${panel}<p class="hint">${escapeHTML(sgT('hint'))}</p>${ptkFoot('walkthrough', sgT('add'))}</div>`;
}

/** Wires the Snag lists pane of a drawn record. */
function wireProjectSnags(body, r) {
  $$('[data-sg-retry]', body).forEach(b => b.addEventListener('click', () => { sgSlot(r.project.id).list = undefined; renderProjectRecord(); }));
  const open = id => openFromProject(() => openWalkthroughById(id));
  $$('[data-sg-open]', body).forEach(row => {
    row.addEventListener('click', () => open(row.dataset.sgOpen));
    row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) open(row.dataset.sgOpen); });
  });
  $$('[data-sg-issue]', body).forEach(b => b.addEventListener('click', () => openFromProject(() => openIssueDetail(b.dataset.sgIssue))));
}

// ── A walkthrough's form ─────────────────────────────────────────────────────────────────────────

/** The form that makes a walkthrough of [project], or edits [walkthrough]; the kind is chosen once. A list just made opens, to be filled. */
function openWalkthroughForm(project, walkthrough = null) {
  const w = walkthrough || {};
  const f = (key, params) => sgT(`form.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      ${walkthrough ? '' : `<div class="form__row form__row--full"><label class="lbl" for="sg-kind">${escapeHTML(f('kind'))}</label>
        <select class="sel" id="sg-kind">${SG_KINDS.map(k => `<option value="${k}">${escapeHTML(sgKindLabel(k))}</option>`).join('')}</select>
        <p class="hint" data-sg-kind-hint></p></div>`}
      <div class="form__row form__row--full"><label class="lbl" for="sg-title">${escapeHTML(f('title'))} <span class="req">●</span></label>
        <input class="inp" id="sg-title" maxlength="160" required value="${escapeHTML(w.title || '')}" placeholder="${escapeHTML(f('titlePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="sg-date">${escapeHTML(f('date'))} <span class="req">●</span></label>
        <input class="inp inp--mono" id="sg-date" type="date" required value="${escapeHTML(w.date || todayKey())}" /></div>
      <div class="form__row"><label class="lbl" for="sg-participants">${escapeHTML(f('participants'))} ${sgOptional()}</label>
        <input class="inp" id="sg-participants" maxlength="1000" value="${escapeHTML(w.participants || '')}" placeholder="${escapeHTML(f('participantsPh'))}" /></div>
    </div>
    ${walkthrough ? `<p class="hint">${escapeHTML(sgT(`kindHint.${w.kind}`))}</p>` : ''}
    <div class="form__row"><label class="lbl" for="sg-notes">${escapeHTML(f('notes'))} ${sgOptional()}</label>
      <textarea class="txt" id="sg-notes" maxlength="4000">${escapeHTML(w.notes || '')}</textarea></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  const kindSelect = $('#sg-kind', form);
  const showHint = () => { if (kindSelect) $('[data-sg-kind-hint]', form).textContent = sgT(`kindHint.${kindSelect.value}`); };
  kindSelect?.addEventListener('change', showHint);
  showHint();
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const title = $('#sg-title', form).value.trim();
    if (!title) return toast(sgErrorText({ code: 'title_required' }, BLD.saveFailed));
    const payload = { title, date: $('#sg-date', form).value, participants: $('#sg-participants', form).value.trim(), notes: $('#sg-notes', form).value.trim() };
    if (kindSelect) payload.kind = kindSelect.value;
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = await api(walkthrough ? `${SG_API}/${encodeURIComponent(w.id)}` : `${sgBase(project.id)}/walkthroughs`, { method: walkthrough ? 'PATCH' : 'POST', body: JSON.stringify(payload) });
      await sgRefresh(project.id);
      toast(walkthrough ? sgT('saved') : sgT('created', { number: saved.walkthrough.number }));
      if (walkthrough) closeDrawer();
      else openWalkthroughDetail(saved);
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(sgErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(walkthrough ? f('editTitle', { number: w.number }) : f('newTitle'), form, true, { eyebrow: projectLabel(project) });
}

// ── A walkthrough ────────────────────────────────────────────────────────────────────────────────

/** A walkthrough by id: the activity log and an issue on a list open it from where they only know the id. */
async function openWalkthroughById(id) {
  let detail;
  try { detail = await api(`${SG_API}/${encodeURIComponent(id)}`); } catch { return toast(STR.loadFailed); }
  openWalkthroughDetail(detail);
}

/** What the client said last about an item, when that is the last thing that happened to it. */
function sgClientLine(issue) {
  const last = issue.history[issue.history.length - 1];
  if (!last || last.via !== 'CLIENT_LINK') return '';
  return sgT(last.to === 'CLOSED' ? 'item.accepted' : 'item.reopened', { name: last.by });
}

function sgItemRowHtml(i) {
  const fixed = i.status === 'RESOLVED';
  const who = [i.assigneeName, i.dueDate ? fmtDay(i.dueDate) : ''].filter(Boolean).join(' · ');
  const client = sgClientLine(i);
  return `<tr class="conversation-row${i.overdue ? ' is-overdue' : i.status === 'CLOSED' ? ' is-paid' : ''}" data-sg-item="${escapeHTML(i.id)}" tabindex="0">
    <td class="name long">${escapeHTML(i.title)}
      <div class="sub">${escapeHTML([i.number, i.location].filter(Boolean).join(' · '))}</div></td>
    <td${cellLabel(BLD.thAssignee)}>${escapeHTML(i.assigneeName || '—')}${i.dueDate ? `<div class="sub${i.overdue ? ' schedule--behind' : ''}">${escapeHTML(fmtDay(i.dueDate))}</div>` : ''}</td>
    <td${cellLabel(BLD.thPriority)}><div class="tbl__pills">${issuePriorityPill(i.priority)}${i.critical ? bldPill(sgT('critical'), 'bad') : ''}</div></td>
    <td${cellLabel(BLD.thStatus)}><div class="tbl__pills">${issueStatusPill(i.status, i.overdue)}</div>${client ? `<div class="sub">${escapeHTML(client)}</div>` : ''}
      ${fixed ? `<div class="actions"><button class="btn btn--sm btn--primary" type="button" data-sg-validate="${escapeHTML(i.id)}">${escapeHTML(sgT('item.validate'))}</button></div>` : ''}</td>
  </tr>`;
}

/** The client's page for a joint list: a way to turn it on, or its address with what to do with it. */
function sgSharePanel(w) {
  if (w.kind !== 'JOINT') return `<p class="hint">${escapeHTML(sgT('share.internal'))}</p>`;
  if (!w.shared || !w.clientToken) {
    return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(sgT('share.title'))}</h2></header><div class="panel__body">
      <p class="hint">${escapeHTML(sgT('share.intro'))}</p>
      <div class="actions"><button class="btn btn--sm btn--primary" type="button" data-sg-share="on">${escapeHTML(sgT('share.on'))}</button></div></div></section>`;
  }
  const url = sgClientUrl(w.clientToken);
  return linkPanelHtml({
    title: sgT('share.title'),
    intro: sgT('share.sharedIntro', { date: w.sharedAt ? fmtDay(w.sharedAt) : '', who: w.sharedBy || '—' }),
    url,
    message: sgT('share.message', { url, title: w.title }),
    phone: w.clientPhone || '',
    name: w.clientName || '',
    tools: `<button class="btn btn--sm btn--ghost" type="button" data-sg-share="rotate">${escapeHTML(sgT('share.rotate'))}</button>
      <button class="btn btn--sm btn--ghost" type="button" data-sg-share="off">${escapeHTML(sgT('share.off'))}</button>`,
  });
}

/** A walkthrough's record: its facts, its items (the project's issues on it) with what the client said, and its page for the client. */
function openWalkthroughDetail(first) {
  let detail = first;
  const here = () => ({ key: `walkthrough:${detail.walkthrough.id}`, label: detail.walkthrough.number, open: () => openWalkthroughById(detail.walkthrough.id) });
  const body = document.createElement('div');
  body.className = 'record';

  const reload = async () => {
    try { detail = await api(`${SG_API}/${encodeURIComponent(detail.walkthrough.id)}`); } catch { return; }
    if (body.isConnected) draw();
    sgRefresh(detail.walkthrough.projectId);
    refreshBuildingPage();
  };

  const draw = () => {
    const w = detail.walkthrough;
    const c = w.counts;
    const project = { id: w.projectId, number: w.projectNumber, name: w.projectName };
    const th = key => `<th>${escapeHTML(key)}</th>`;
    const kpis = [
      { label: sgT('detail.items'), value: String(c.total), sub: sgT('detail.itemsSub', { n: c.closed }) },
      { label: sgT('detail.toFix'), value: String(c.open), tone: c.overdue ? 'warn' : '', sub: c.overdue ? sgT('detail.overdue', { n: c.overdue }) : sgT('detail.fixedSub', { n: c.fixed }) },
      { label: sgT('kpi.critical'), value: String(c.criticalOpen), tone: c.criticalOpen ? 'bad' : '', sub: c.criticalOpen ? sgT('kpi.criticalSub') : sgT('kpi.noneOpen') },
    ];
    body.innerHTML = `
      ${recordKpisHtml(kpis)}
      ${recordFieldsHtml([
        [sgT('th.kind'), `${sgKindPill(w.kind)} ${sgStatePill(w)}${w.shared ? ` ${bldPill(sgT('shared'), 'accent')}` : ''}`],
        [sgT('form.date'), escapeHTML(fmtDay(w.date))],
        w.participants ? [sgT('form.participants'), escapeHTML(w.participants)] : null,
        [BLD.project, escapeHTML(projectLabel(project))],
        [STR.detailCreated, escapeHTML(`${fmtDay(w.createdAt)} · ${w.createdBy}`)],
      ])}
      ${textPanel(sgT('form.notes'), w.notes)}
      ${bldPanel({
        title: sgT('detail.itemsTitle'),
        tag: detail.items.length,
        tools: `<button class="btn btn--sm btn--ghost" type="button" data-sg-existing>${escapeHTML(sgT('detail.addExisting'))}</button>`,
        head: `<tr>${th(sgT('th.item'))}${th(BLD.thAssignee)}${th(BLD.thPriority)}${th(BLD.thStatus)}</tr>`,
        rows: detail.items.map(sgItemRowHtml).join(''),
        empty: sgT('detail.noItems'),
        emptyDesc: sgT('detail.noItemsDesc'),
      })}
      ${sgSharePanel(w)}
      ${docFootHtml(`
        <button class="btn btn--sm btn--ghost" type="button" data-sg-delete>${escapeHTML(BLD.delete)}</button>
        <button class="btn btn--sm btn--ghost" type="button" data-sg-edit>${escapeHTML(BLD.edit)}</button>
        ${pdfUrlButton(`${SG_API}/${encodeURIComponent(w.id)}/pdf`, sgT('detail.pdf'))}
        <button class="btn btn--sm" type="button" data-sg-xlsx>${escapeHTML(sgT('detail.xlsx'))}</button>
        <button class="btn btn--sm btn--primary" type="button" data-sg-add><span class="btn__plus">+</span> ${escapeHTML(sgT('detail.addItem'))}</button>`)}`;
    wire(w, project);
  };

  const wire = (w, project) => {
    wirePdfButtons(body);
    wireLinkPanel(body);
    const openIssue = id => openFrom(here(), () => openIssueDetail(id));
    $$('[data-sg-item]', body).forEach(row => {
      row.addEventListener('click', () => openIssue(row.dataset.sgItem));
      row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) openIssue(row.dataset.sgItem); });
    });
    $$('[data-sg-validate]', body).forEach(b => b.addEventListener('click', async e => {
      e.stopPropagation();
      b.disabled = true;
      try {
        await api(`/app/api/building/issues/${encodeURIComponent(b.dataset.sgValidate)}`, { method: 'PATCH', body: JSON.stringify({ status: 'CLOSED' }) });
        toast(sgT('item.validated'));
        await reload();
      } catch (err) { b.disabled = false; toast(sgErrorText(err, BLD.saveFailed)); }
    }));
    $('[data-sg-add]', body).addEventListener('click', () => openFrom(here(), () => openIssueForm(null, { projectId: w.projectId, walkthroughId: w.id })));
    $('[data-sg-existing]', body).addEventListener('click', () => openFrom(here(), () => openWalkthroughItems(w)));
    $('[data-sg-edit]', body).addEventListener('click', () => openFrom(here(), () => openWalkthroughForm(project, w)));
    $('[data-sg-xlsx]', body).addEventListener('click', async e => {
      const btn = e.currentTarget;
      btn.disabled = true;
      try { await downloadFile(`${SG_API}/${encodeURIComponent(w.id)}/xlsx`, `${w.number}.xlsx`); } catch (err) { toast(sgErrorText(err, STR.loadFailed)); }
      btn.disabled = false;
    });
    $('[data-sg-delete]', body).addEventListener('click', async () => {
      if (!await confirmDialog({ title: sgT('delete.title', { number: w.number }), body: sgT('delete.body', { n: w.counts.total }), okLabel: BLD.delete })) return;
      try {
        await api(`${SG_API}/${encodeURIComponent(w.id)}`, { method: 'DELETE' });
        await sgRefresh(w.projectId);
        toast(sgT('deleted'));
        closeDrawer();
        refreshBuildingPage();
      } catch (err) { toast(sgErrorText(err, BLD.saveFailed)); }
    });
    $$('[data-sg-share]', body).forEach(b => b.addEventListener('click', async () => {
      const action = b.dataset.sgShare;
      const ask = { on: ['share.onTitle', 'share.onBody', 'share.on', false], rotate: ['share.rotateTitle', 'share.rotateBody', 'share.rotate', true], off: ['share.offTitle', 'share.offBody', 'share.off', true] }[action];
      if (!await confirmDialog({ title: sgT(ask[0]), body: sgT(ask[1]), okLabel: sgT(ask[2]), danger: ask[3] })) return;
      b.disabled = true;
      try {
        detail = await api(`${SG_API}/${encodeURIComponent(w.id)}/share${action === 'rotate' ? '/rotate' : ''}`, { method: action === 'off' ? 'DELETE' : 'POST' });
        toast(sgT(`share.done.${action}`));
        draw();
        sgRefresh(w.projectId);
      } catch (err) { b.disabled = false; toast(sgErrorText(err, BLD.saveFailed)); }
    }));
  };

  draw();
  const w = first.walkthrough;
  openDrawer(w.title, body, true, { page: true, eyebrow: `${w.number} · ${sgKindLabel(w.kind)}` });
}

// ── Issues the project already has, put on a list ────────────────────────────────────────────────

/** The form that puts issues the project already has on [walkthrough]: what was found before the visit, or what was agreed from the internal list. */
async function openWalkthroughItems(walkthrough) {
  let issues;
  try { issues = await api(`/app/api/building/issues?projectId=${encodeURIComponent(walkthrough.projectId)}`); } catch { return toast(STR.loadFailed); }
  const free = issues.filter(i => i.walkthroughId !== walkthrough.id);
  const project = { id: walkthrough.projectId, number: walkthrough.projectNumber, name: walkthrough.projectName };
  const f = (key, params) => sgT(`existing.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(walkthrough.shared ? f('hintShared') : walkthrough.kind === 'JOINT' ? f('hintJoint') : f('hint'))}</p>
    ${free.length ? `<div class="form__row"><label class="lbl" for="sg-find">${escapeHTML(f('find'))}</label>
        <input class="inp" id="sg-find" type="search" autocomplete="off" placeholder="${escapeHTML(f('findPh'))}" /></div>
      <div class="form__row"><span class="lbl" id="sg-items-label">${escapeHTML(f('items'))} <span class="req">●</span></span>
        <div class="choices choices--wide" role="group" aria-labelledby="sg-items-label">${free.map(i => `<label class="choice" data-find="${escapeHTML(foldText(`${i.number} ${i.title} ${i.location || ''}`))}"><input type="checkbox" value="${escapeHTML(i.id)}" />
          <span class="choice__title">${escapeHTML(i.title)}</span><span class="choice__eg">${escapeHTML([i.number, i.location, issueStatusLabel(i.status), i.walkthroughNumber ? f('onList', { number: i.walkthroughNumber }) : ''].filter(Boolean).join(' · '))}</span></label>`).join('')}</div>
        <p class="hint" data-sg-picked></p></div>`
    : `<div class="empty"><p class="empty__title">${escapeHTML(f('none'))}</p><p class="empty__desc">${escapeHTML(f('noneDesc'))}</p></div>`}
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      ${free.length ? `<button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>` : ''}
    </div>`;
  bindDrawerClose(form);
  const boxes = () => $$('input[type=checkbox]', form);
  const picked = () => {
    const hint = $('[data-sg-picked]', form);
    if (hint) hint.textContent = f('picked', { n: boxes().filter(b => b.checked).length });
  };
  form.addEventListener('change', picked);
  picked();
  $('#sg-find', form)?.addEventListener('input', e => {
    const q = foldText(e.target.value.trim());
    $$('.choice', form).forEach(c => { c.hidden = !!q && !c.dataset.find.includes(q); });
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const issueIds = boxes().filter(b => b.checked).map(b => b.value);
    if (!issueIds.length) return toast(sgErrorText({ code: 'no_items' }, BLD.saveFailed));
    if (walkthrough.kind === 'JOINT' && walkthrough.shared && !await confirmDialog({ title: f('confirmTitle'), body: f('confirmBody', { n: issueIds.length }), okLabel: f('confirmOk'), danger: false })) return;
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const result = await api(`${SG_API}/${encodeURIComponent(walkthrough.id)}/items`, { method: 'POST', body: JSON.stringify({ issueIds }) });
      await sgRefresh(project.id);
      toast(f('done', { n: result.moved }));
      closeDrawer();
      refreshBuildingPage();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(sgErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(f('title', { number: walkthrough.number }), form, true, { eyebrow: projectLabel(project) });
}
