/* A project's quality checks (/app → Projects → a project → Quality): the inspections a site goes through, started from
   the company's own templates or typed on the spot. Each point is answered Conform, Non-conform or Not applicable, with
   photos as proof; a non-conform point becomes an issue with an owner and a due date; and a signed-off check is locked,
   changed afterwards only by a correction that says why. The server numbers the checks, says what stands in the way of a
   signature (the blockers it sends) and keeps the history; this page asks the questions and shows the answers. The
   project's record (projects.js) draws the pane and wires it; the check and its forms open through the drawer's trail. */

const qcT = (key, params) => bt(`quality.${key}`, params);
const qcOr = (key, fallback) => btOr(`quality.${key}`, fallback);
const qcBase = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}`;
const QC_API = '/app/api/building/quality';
const qcOptional = () => `<span class="opt">${escapeHTML(STR.optional)}</span>`;
const QC_RESULTS = ['CONFORM', 'NON_CONFORM', 'NOT_APPLICABLE'];
const QC_TONES = { CONFORM: 'ok', NON_CONFORM: 'bad', NOT_APPLICABLE: 'neutral', PENDING: 'warn' };
const QC_KINDS = ['CHECKLIST', 'HIDDEN_WORK'];

// The list of the project last looked at: undefined until fetched, null when that failed. It survives the record being
// drawn again after a form saved, which fetches it again before it closes, so the record comes back with the change in it.
const qcData = { projectId: null, list: undefined, busy: false };

const qcResultLabel = result => qcOr(`result.${result}`, result);
const qcResultPill = result => bldPill(qcResultLabel(result), result === 'PENDING' ? 'warn' : QC_TONES[result] === 'neutral' ? '' : QC_TONES[result]);
const qcBlockerText = code => qcOr(`blocker.${code}`, code);

/** What a refused request says: the codes quality has of its own first, then the Building page's. */
function qcErrorText(err, fallback) {
  const code = err?.code || '';
  let detail = err?.detail || '';
  // A refusal to sign (or to keep a correction) comes with the codes of what stands in the way.
  if (code === 'sign_off_blocked' || code === 'correction_blocked') detail = String(detail).split(',').filter(Boolean).map(qcBlockerText).join('; ');
  const own = code ? qcOr(`err.${code}`, '') : '';
  return own ? own.replace('{detail}', detail) : buildingErrorText(err, fallback);
}

function qcSlot(projectId) {
  if (qcData.projectId !== projectId) Object.assign(qcData, { projectId, list: undefined, busy: false });
  return qcData;
}

/** What the tab counts: what is known of the list, else what the project said when it was loaded. */
const qcOpenCount = r => (qcData.projectId === r.project.id && qcData.list ? qcData.list.open : r.project.openCheckCount ?? 0);

/** Fetches the list for the record and draws it again; a failure leaves a retry. */
async function qcFetch(projectId) {
  const d = qcSlot(projectId);
  if (d.busy) return;
  d.busy = true;
  let value;
  try {
    value = await api(`${qcBase(projectId)}/quality`);
  } catch (err) {
    d.busy = false;
    if (err?.message === 'unauthorized') return;
    value = null;
  }
  d.busy = false;
  if (qcData.projectId !== projectId) return;
  d.list = value;
  if (projectRecord?.project.id === projectId) renderProjectRecord();
}

/** Fetches the list again after a write, so the record the drawers go back to shows it. A failure leaves it to be fetched when drawn. */
async function qcRefresh(projectId) {
  const list = await api(`${qcBase(projectId)}/quality`).catch(() => undefined);
  qcSlot(projectId).list = list;
}

// ── The Quality tab ──────────────────────────────────────────────────────────────────────────────

const qcTemplatesButton = () => `<button class="btn btn--sm btn--ghost" type="button" data-record-act="templates">${escapeHTML(qcT('templates.manage'))}</button>`;

/** The record's pane for the Quality tab: loads the list the first time it is shown. */
function projectQualityPane(r) {
  const d = qcSlot(r.project.id);
  if (d.list === undefined) {
    qcFetch(r.project.id);
    return ptkLoading();
  }
  if (d.list === null) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p>
      <div class="empty__actions"><button class="btn btn--sm" type="button" data-qc-retry>${escapeHTML(qcT('retry'))}</button></div></div></div>`;
  }
  const list = d.list;
  if (!list.checks.length) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(qcT('empty'))}</p><p class="empty__desc">${escapeHTML(qcT('emptyDesc'))}</p>
      <div class="empty__actions"><button class="btn btn--sm btn--primary" type="button" data-record-act="check"><span class="btn__plus">+</span> ${escapeHTML(qcT('add'))}</button>${qcTemplatesButton()}</div></div></div>`;
  }
  const th = key => `<th>${escapeHTML(qcT(`th.${key}`))}</th>`;
  const panel = bldPanel({
    title: qcT('title'),
    tag: list.checks.length,
    tools: qcTemplatesButton(),
    head: `<tr>${th('check')}${th('date')}${th('status')}${th('result')}</tr>`,
    rows: list.checks.map(qcRowHtml).join(''),
  });
  return `<div class="record__stack">${recordKpisHtml(qcKpis(list))}${panel}<p class="hint">${escapeHTML(qcT('hint'))}</p>${ptkFoot('check', qcT('add'))}</div>`;
}

function qcKpis(list) {
  const conform = list.checks.reduce((n, c) => n + c.conform, 0);
  const answered = conform + list.checks.reduce((n, c) => n + c.nonConform, 0);
  return [
    { label: qcT('kpi.open'), value: String(list.open), sub: qcT('kpi.openSub', { n: list.signedOff }) },
    {
      label: qcT('kpi.nonConformities'), value: String(list.openNonConformities), tone: list.openNonConformities ? 'bad' : '',
      sub: list.openNonConformities ? qcT('kpi.nonConformitiesSub') : qcT('kpi.noneOpen'),
    },
    {
      label: qcT('kpi.conformity'), value: answered ? `${Math.round((100 * conform) / answered)}%` : '—',
      sub: answered ? qcT('kpi.conformitySub', { n: answered }) : qcT('kpi.noAnswers'),
    },
  ];
}

const qcStatusPill = check => bldPill(qcT(`status.${check.status}`), check.status === 'SIGNED_OFF' ? 'ok' : 'info');

function qcRowHtml(c) {
  const signed = c.status === 'SIGNED_OFF';
  const pills = [
    qcStatusPill(c),
    c.kind === 'HIDDEN_WORK' ? bldPill(qcT('kind.HIDDEN_WORK'), 'accent') : '',
    c.corrected ? bldPill(qcT('corrected'), 'warn') : '',
  ].join('');
  const sub = [c.number, c.location, c.inspectorName].filter(Boolean).join(' · ');
  const notes = [
    c.nonConform ? qcT('row.nonConform', { n: c.nonConform }) : '',
    c.pending ? qcT('row.pending', { n: c.pending }) : '',
    c.notApplicable ? qcT('row.notApplicable', { n: c.notApplicable }) : '',
  ].filter(Boolean).join(' · ');
  return `<tr class="conversation-row${c.openNonConformities ? ' is-overdue' : signed ? ' is-paid' : ''}" data-qc-open="${escapeHTML(c.id)}" tabindex="0">
    <td class="name long">${escapeHTML(c.title)}<div class="sub">${escapeHTML(sub)}</div></td>
    <td class="nowrap"${cellLabel(qcT('th.date'))}>${escapeHTML(fmtDay(c.date))}${signed && c.signedOffAt ? `<div class="sub">${escapeHTML(qcT('row.signedOn', { date: fmtDay(c.signedOffAt) }))}</div>` : ''}</td>
    <td${cellLabel(qcT('th.status'))}><div class="tbl__pills">${pills}</div></td>
    <td${cellLabel(qcT('th.result'))}>${escapeHTML(qcT('row.conformOf', { done: c.conform, total: c.items }))}${notes ? `<div class="sub${c.nonConform ? ' schedule--behind' : ''}">${escapeHTML(notes)}</div>` : ''}</td>
  </tr>`;
}

/** Wires the Quality pane of a drawn record. */
function wireProjectQuality(body, r) {
  $$('[data-qc-retry]', body).forEach(b => b.addEventListener('click', () => { qcSlot(r.project.id).list = undefined; renderProjectRecord(); }));
  const open = id => openFromProject(() => openCheckById(id));
  $$('[data-qc-open]', body).forEach(row => {
    row.addEventListener('click', () => open(row.dataset.qcOpen));
    row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) open(row.dataset.qcOpen); });
  });
}

/** A check by id: the activity log, an agent's run and an issue raised from it open it from where they only know the id. */
async function openCheckById(id) {
  let check;
  try { check = await api(`${QC_API}/checks/${encodeURIComponent(id)}`); } catch { return toast(STR.loadFailed); }
  openCheckDetail(check);
}

// ── A check ──────────────────────────────────────────────────────────────────────────────────────

/** The reasons a check can't be signed yet, or the word that it can. */
function qcBlockersHtml(check) {
  if (!check.blockers.length) return `<p class="hint">${escapeHTML(qcT('blockers.ready'))}</p>`;
  return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(qcT('blockers.title'))} <span class="tag">${check.blockers.length}</span></h2></header>
    <div class="panel__body"><ul class="plain-list">${check.blockers.map(code => `<li>${escapeHTML(qcBlockerText(code))}</li>`).join('')}</ul></div></section>`;
}

/** One point: its words, the answer (three buttons while the check is open), a note, and what backs it up. */
function qcPointHtml(check, item, open) {
  const photos = check.photos.filter(p => p.checkItemId === item.id);
  const issue = item.issue;
  const answers = open
    ? `<div class="point__answers" role="group" aria-label="${escapeHTML(qcT('answer'))}">${QC_RESULTS.map(res => `<button class="chip${item.result === res ? ' is-on' : ''}" type="button" aria-pressed="${item.result === res}" data-tone="${QC_TONES[res]}" data-qc-answer="${res}">${escapeHTML(qcResultLabel(res))}</button>`).join('')}</div>`
    : `<div class="point__answers">${qcResultPill(item.result)}</div>`;
  let note = '';
  if (open) note = `<input class="inp point__note" maxlength="1000" data-qc-note="${escapeHTML(item.id)}" value="${escapeHTML(item.note || '')}" placeholder="${escapeHTML(qcT('notePh'))}" aria-label="${escapeHTML(qcT('note'))}" />`;
  else if (item.note) note = `<p class="point__note-text">${escapeHTML(item.note)}</p>`;
  const issueDetail = issue ? [issue.assigneeName, issue.dueDate ? fmtDay(issue.dueDate) : ''].filter(Boolean).join(' · ') : '';
  const followUp = issue
    ? `<button class="point__issue" type="button" data-qc-issue="${escapeHTML(issue.id)}">${issueStatusPill(issue.status, issue.overdue)}<span class="point__issue-text"><strong>${escapeHTML(issue.number)}</strong>${issueDetail ? ` · ${escapeHTML(issueDetail)}` : ''}</span></button>`
    : item.result === 'NON_CONFORM' ? `<button class="btn btn--sm" type="button" data-qc-raise="${escapeHTML(item.id)}">${escapeHTML(qcT('raise'))}</button>` : '';
  return `<li class="point" data-point="${escapeHTML(item.id)}">
    <div class="point__head"><p class="point__text">${escapeHTML(item.text)}</p>${item.requirePhoto ? bldPill(qcT('photoRequired'), '') : ''}</div>
    ${answers}
    ${note}
    ${photos.length ? photoGridHtml(photos, { flags: false }) : ''}
    <div class="point__evidence"><button class="btn btn--sm btn--ghost" type="button" data-qc-photo="${escapeHTML(item.id)}">${escapeHTML(BLD.photosAdd)}</button>${followUp}</div>
  </li>`;
}

/** What was corrected after the signature: who, when, why, and each answer that changed. */
function qcCorrectionsHtml(check) {
  if (!check.corrections.length) return '';
  const change = c => (c.from === c.to
    ? qcT('corrections.noteOnly', { text: c.text })
    : qcT('corrections.changed', { text: c.text, from: qcResultLabel(c.from), to: qcResultLabel(c.to) }));
  const rows = [...check.corrections].reverse().map(c => `<li><button class="worklist__item" type="button" disabled data-tone="warn"><span class="worklist__dot"></span>
      <span class="worklist__main"><span class="worklist__title">${escapeHTML(c.reason)}</span><span class="worklist__detail">${escapeHTML(c.changes.map(change).join(' · '))}</span></span>
      <span class="worklist__side"><span class="worklist__when">${escapeHTML(`${fmtDate(c.at)} · ${c.by}`)}</span></span></button></li>`).join('');
  return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(qcT('corrections.title'))} <span class="tag">${check.corrections.length}</span></h2></header>
    <ul class="worklist worklist--wrap">${rows}</ul></section>`;
}

/** The check's record: its facts, what stops a signature, its points with their evidence, and the corrections after it. */
function openCheckDetail(first) {
  let check = first;
  const here = { key: `quality_check:${check.id}`, label: check.number, open: () => openCheckById(check.id) };
  const project = { id: check.projectId, number: check.projectNumber, name: check.projectName };
  const body = document.createElement('div');
  body.className = 'record';
  // Answers are saved one after the other, so the last one given is the one kept.
  let chain = Promise.resolve();

  const reload = async () => {
    try { check = await api(`${QC_API}/checks/${encodeURIComponent(check.id)}`); } catch { return; }
    if (body.isConnected) draw();
    qcRefresh(check.projectId);
  };
  const answer = (itemId, patch) => {
    chain = chain.then(async () => {
      try {
        check = await api(`${QC_API}/checks/${encodeURIComponent(check.id)}/items/${encodeURIComponent(itemId)}`, { method: 'PATCH', body: JSON.stringify(patch) });
        qcRefresh(check.projectId);
        if (body.isConnected) draw();
      } catch (err) {
        if (err?.message === 'unauthorized') return;
        toast(qcErrorText(err, BLD.saveFailed));
        await reload();
      }
    });
    return chain;
  };

  const draw = () => {
    const open = check.status === 'OPEN';
    const signed = !open;
    const projectLink = !linksBackTo(`project:${check.projectId}`);
    const loose = check.photos.filter(p => !p.checkItemId);
    const hidden = check.kind === 'HIDDEN_WORK';
    body.innerHTML = `
      ${recordFieldsHtml([
        [qcT('field.number'), `<span class="mono">${escapeHTML(check.number)}</span>`],
        [qcT('field.status'), `${qcStatusPill(check)}${check.corrections.length ? ` ${bldPill(qcT('corrected'), 'warn')}` : ''}`],
        [qcT('field.kind'), escapeHTML(qcT(`kind.${check.kind}`))],
        [BLD.project, docClientHtml(check.projectName, projectLink)],
        [qcT('field.date'), escapeHTML(fmtDay(check.date))],
        check.location ? [qcT('field.location'), escapeHTML(check.location)] : null,
        check.phaseName ? [BLD.thPhase, escapeHTML(check.phaseName)] : null,
        check.inspectorName ? [qcT('field.inspector'), escapeHTML(check.inspectorName)] : null,
        check.templateName ? [qcT('field.template'), escapeHTML(check.templateName)] : null,
        signed ? [qcT('field.signedOff'), escapeHTML(`${fmtDate(check.signedOffAt)} · ${check.signedOffBy || ''}`)] : null,
        [STR.detailCreated, escapeHTML(`${fmtDay(check.createdAt)} · ${check.createdBy}`)],
      ])}
      ${open ? qcBlockersHtml(check) : `<p class="hint">${escapeHTML(qcT('lockedHint'))}</p>`}
      <section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(qcT('points'))} <span class="tag">${check.items.length}</span></h2></header>
        <ul class="points">${check.items.map(item => qcPointHtml(check, item, open)).join('')}</ul></section>
      <section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(qcT('checkPhotos'))} <span class="tag">${loose.length}</span></h2>
        <div class="panel__tools"><button class="btn btn--sm btn--ghost" type="button" data-qc-photo-all>${escapeHTML(BLD.photosAdd)}</button></div></header>
        <div class="panel__body">${loose.length ? photoGridHtml(loose, { flags: false }) : `<p class="dash-empty">${escapeHTML(qcT(hidden ? 'checkPhotosHidden' : 'checkPhotosNone'))}</p>`}</div></section>
      ${textPanel(qcT('notes'), check.notes)}
      ${qcCorrectionsHtml(check)}
      ${docFootHtml(open
        ? `<button class="btn btn--sm btn--ghost" type="button" data-qc-delete>${escapeHTML(BLD.delete)}</button>
           <button class="btn btn--sm btn--ghost" type="button" data-qc-edit>${escapeHTML(BLD.edit)}</button>
           <button class="btn btn--sm btn--primary" type="button" data-qc-sign${check.blockers.length ? ` disabled title="${escapeHTML(check.blockers.map(qcBlockerText).join('\n'))}"` : ''}>${escapeHTML(qcT('sign.action'))}</button>`
        : `<button class="btn btn--sm btn--primary" type="button" data-qc-correct>${escapeHTML(qcT('correct.action'))}</button>`)}`;
    wireCheck();
  };

  const wireCheck = () => {
    $('[data-detail-link]', body)?.addEventListener('click', async () => {
      await ensureBuildingProjects().catch(() => {});
      openFrom(here, () => openProjectDrawer(check.projectId, 'quality'));
    });
    $$('[data-qc-answer]', body).forEach(b => b.addEventListener('click', () => {
      const itemId = b.closest('[data-point]').dataset.point;
      const item = check.items.find(i => i.id === itemId);
      // Pressing the answer given again takes it back.
      answer(itemId, { result: b.dataset.qcAnswer === item?.result ? 'PENDING' : b.dataset.qcAnswer });
    }));
    $$('[data-qc-note]', body).forEach(input => input.addEventListener('change', () => answer(input.dataset.qcNote, { note: input.value.trim() })));
    $$('[data-qc-photo]', body).forEach(b => b.addEventListener('click', () => addPhotosTo(check.projectId, { checkId: check.id, checkItemId: b.dataset.qcPhoto }, reload)));
    $('[data-qc-photo-all]', body).addEventListener('click', () => addPhotosTo(check.projectId, { checkId: check.id }, reload));
    $$('[data-qc-issue]', body).forEach(b => b.addEventListener('click', () => openFrom(here, () => openIssueDetail(b.dataset.qcIssue))));
    $$('[data-qc-raise]', body).forEach(b => b.addEventListener('click', () => {
      const item = check.items.find(i => i.id === b.dataset.qcRaise);
      if (item) openFrom(here, () => openNonConformityForm(check, item));
    }));
    wirePhotoGrid(body, check.photos, here, reload);
    $('[data-qc-edit]', body)?.addEventListener('click', () => openFrom(here, () => openCheckForm(project, check)));
    $('[data-qc-correct]', body)?.addEventListener('click', () => openFrom(here, () => openCorrectionForm(check)));
    $('[data-qc-sign]', body)?.addEventListener('click', async e => {
      const hiddenWork = check.kind === 'HIDDEN_WORK';
      if (!await confirmDialog({ title: qcT('sign.title', { number: check.number }), body: qcT(hiddenWork ? 'sign.bodyHidden' : 'sign.body'), okLabel: qcT('sign.action'), danger: false })) return;
      e.target.disabled = true;
      try {
        check = await api(`${QC_API}/checks/${encodeURIComponent(check.id)}/sign-off`, { method: 'POST' });
        await qcRefresh(check.projectId);
        toast(qcT('sign.done', { number: check.number }));
        draw();
      } catch (err) {
        if (err?.message !== 'unauthorized') toast(qcErrorText(err, BLD.saveFailed));
        await reload();
      }
    });
    $('[data-qc-delete]', body)?.addEventListener('click', async () => {
      if (!await confirmDialog({ title: qcT('form.deleteTitle', { number: check.number }), body: qcT('form.deleteBody'), okLabel: BLD.delete })) return;
      try {
        await api(`${QC_API}/checks/${encodeURIComponent(check.id)}`, { method: 'DELETE' });
        await qcRefresh(check.projectId);
        toast(qcT('deleted'));
        closeDrawer();
      } catch (err) {
        if (err?.message !== 'unauthorized') toast(qcErrorText(err, BLD.saveFailed));
      }
    });
  };

  draw();
  openDrawer(check.title, body, true, { page: true, eyebrow: [check.number, projectLabel(project)].filter(Boolean).join(' · ') });
}

// ── The points editor (a check's form and a template's form) ─────────────────────────────────────

/** A point as a line of a form: its words, whether it asks for a photo, remove. */
function qcPointRowHtml(point = {}) {
  const on = !!point.requirePhoto;
  return `<div class="list-editor__row list-editor__row--point" data-row${point.id ? ` data-id="${escapeHTML(point.id)}"` : ''}>
    <input class="inp" data-row-text maxlength="300" value="${escapeHTML(point.text || '')}" placeholder="${escapeHTML(qcT('form.pointPh'))}" aria-label="${escapeHTML(qcT('form.point'))}" />
    <button class="chip${on ? ' is-on' : ''}" type="button" aria-pressed="${on}" data-row-photo title="${escapeHTML(qcT('form.photoHint'))}">${escapeHTML(qcT('form.photo'))}</button>
    <button class="iconbtn iconbtn--danger" type="button" data-row-remove title="${escapeHTML(qcT('form.remove'))}" aria-label="${escapeHTML(qcT('form.remove'))}">×</button></div>`;
}

/** The editor of the points inside [form] (its `[data-rows="point"]` list and `[data-row-add]` button); reads and sets them. */
function qcPointsEditor(form, points) {
  const list = $('[data-rows="point"]', form);
  // A form with no points yet starts with one line to type in.
  list.innerHTML = (points.length ? points : [{}]).map(qcPointRowHtml).join('');
  const add = () => {
    list.insertAdjacentHTML('beforeend', qcPointRowHtml());
    const input = $('[data-row-text]', list.lastElementChild);
    input.focus();
    return input;
  };
  list.addEventListener('click', e => {
    const row = e.target.closest('.list-editor__row');
    if (!row) return;
    if (e.target.closest('[data-row-remove]')) return row.remove();
    const toggle = e.target.closest('[data-row-photo]');
    if (toggle) {
      const on = !toggle.classList.contains('is-on');
      toggle.classList.toggle('is-on', on);
      toggle.setAttribute('aria-pressed', String(on));
    }
  });
  // Enter in a point goes on to the next one (a new line after the last) instead of sending the form.
  list.addEventListener('keydown', e => {
    if (e.key !== 'Enter' || !e.target.matches('[data-row-text]')) return;
    e.preventDefault();
    const next = e.target.closest('.list-editor__row').nextElementSibling;
    if (next) $('[data-row-text]', next).focus();
    else add();
  });
  $('[data-row-add]', form).addEventListener('click', add);
  return {
    set: next => { list.innerHTML = (next.length ? next : [{}]).map(qcPointRowHtml).join(''); },
    read: () => $$('.list-editor__row', list)
      .map(row => ({ id: row.dataset.id || '', text: $('[data-row-text]', row).value.trim(), requirePhoto: $('[data-row-photo]', row).classList.contains('is-on') }))
      .filter(point => point.text),
  };
}

const qcPointsField = () => `<div class="form__row"><div class="form__row-head"><span class="lbl">${escapeHTML(qcT('form.points'))} <span class="req">●</span></span>
    <div class="actions"><button class="btn btn--sm btn--ghost" type="button" data-row-add>${escapeHTML(qcT('form.pointAdd'))}</button></div></div>
    <div class="list-editor" data-rows="point"></div><p class="hint">${escapeHTML(qcT('form.pointsHint'))}</p></div>`;

const qcKindOptions = current => QC_KINDS.map(k => `<option value="${k}"${k === current ? ' selected' : ''}>${escapeHTML(qcT(`kind.${k}`))}</option>`).join('');

// ── A check's form ───────────────────────────────────────────────────────────────────────────────

/** The form of a new check of [project], or the edit of an open [check] (its facts and its points; the answers are given on the check). */
async function openCheckForm(project, check = null) {
  const [templates, employees, phases] = await Promise.all([
    check ? [] : api(`${QC_API}/templates`).catch(() => []),
    hasModule('employees') ? api('/app/api/crm/employees').catch(() => []) : [],
    project.phases ? project.phases : api(`/app/api/building/projects/${encodeURIComponent(project.id)}`).then(p => p.phases || []).catch(() => []),
  ]);
  const c = check || {};
  const f = (key, params) => qcT(`form.${key}`, params);
  const pick = (list, current) => list.map(x => `<option value="${escapeHTML(x.id)}"${x.id === current ? ' selected' : ''}>${escapeHTML(x.name)}</option>`).join('');
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      ${check ? '' : `<div class="form__row form__row--full"><label class="lbl" for="qc-template">${escapeHTML(f('template'))} ${qcOptional()}</label>
        <select class="sel" id="qc-template"><option value="">${escapeHTML(f('noTemplate'))}</option>${pick(templates, '')}</select>
        ${templates.length ? '' : `<p class="hint">${escapeHTML(f('noTemplates'))}</p>`}</div>`}
      <div class="form__row form__row--full"><label class="lbl" for="qc-title">${escapeHTML(f('title'))} <span class="req">●</span></label>
        <input class="inp" id="qc-title" maxlength="160" required value="${escapeHTML(c.title || '')}" placeholder="${escapeHTML(f('titlePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="qc-kind">${escapeHTML(f('kind'))}</label>
        <select class="sel" id="qc-kind">${qcKindOptions(c.kind || 'CHECKLIST')}</select></div>
      <div class="form__row"><label class="lbl" for="qc-date">${escapeHTML(f('date'))} <span class="req">●</span></label>
        <input class="inp inp--mono" id="qc-date" type="date" required value="${escapeHTML(c.date || todayKey())}" /></div>
      <div class="form__row"><label class="lbl" for="qc-location">${escapeHTML(f('location'))} ${qcOptional()}</label>
        <input class="inp" id="qc-location" maxlength="160" value="${escapeHTML(c.location || '')}" placeholder="${escapeHTML(f('locationPh'))}" /></div>
      ${phases.length ? `<div class="form__row"><label class="lbl" for="qc-phase">${escapeHTML(BLD.thPhase)} ${qcOptional()}</label>
        <select class="sel" id="qc-phase"><option value="">—</option>${pick(phases, c.phaseId)}</select></div>` : ''}
      ${employees.length ? `<div class="form__row"><label class="lbl" for="qc-inspector">${escapeHTML(f('inspector'))} ${qcOptional()}</label>
        <select class="sel" id="qc-inspector"><option value="">—</option>${pick(employees, c.inspectorId)}</select></div>` : ''}
    </div>
    <p class="hint" data-qc-kind-hint>${escapeHTML(qcT('kindHint.CHECKLIST'))}</p>
    ${qcPointsField()}
    <div class="form__row"><label class="lbl" for="qc-notes">${escapeHTML(f('notes'))} ${qcOptional()}</label>
      <textarea class="txt" id="qc-notes" maxlength="4000">${escapeHTML(c.notes || '')}</textarea></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  const points = qcPointsEditor(form, (c.items || []).map(i => ({ id: i.id, text: i.text, requirePhoto: i.requirePhoto })));
  const kindSelect = $('#qc-kind', form);
  const titleInput = $('#qc-title', form);
  const showKindHint = () => { $('[data-qc-kind-hint]', form).textContent = qcT(`kindHint.${kindSelect.value}`); };
  kindSelect.addEventListener('change', showKindHint);
  showKindHint();
  // A template picked gives its points (to change here), its kind and, to a title not typed yet, its name.
  let titledBy = '';
  $('#qc-template', form)?.addEventListener('change', e => {
    const template = templates.find(t => t.id === e.target.value);
    if (!template) return;
    points.set(template.items.map(({ text, requirePhoto }) => ({ text, requirePhoto })));
    kindSelect.value = template.kind;
    showKindHint();
    if (!titleInput.value.trim() || titleInput.value === titledBy) titleInput.value = titledBy = template.name;
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const title = titleInput.value.trim();
    if (!title) return toast(qcErrorText({ code: 'title_required' }, BLD.saveFailed));
    const items = points.read();
    if (!items.length) return toast(qcErrorText({ code: 'items_required' }, BLD.saveFailed));
    const payload = {
      title,
      kind: kindSelect.value,
      date: $('#qc-date', form).value,
      location: $('#qc-location', form).value.trim(),
      phaseId: $('#qc-phase', form)?.value || '',
      inspectorId: $('#qc-inspector', form)?.value || '',
      items: items.map(p => (p.id ? p : { text: p.text, requirePhoto: p.requirePhoto })),
      notes: $('#qc-notes', form).value.trim(),
    };
    const templateId = $('#qc-template', form)?.value;
    if (templateId) payload.templateId = templateId;
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = await api(check ? `${QC_API}/checks/${encodeURIComponent(c.id)}` : `${qcBase(project.id)}/quality`, { method: check ? 'PATCH' : 'POST', body: JSON.stringify(payload) });
      await qcRefresh(project.id);
      toast(check ? qcT('saved') : qcT('created', { number: saved.number }));
      // A check just made opens, to be answered; an edit goes back to the check it came from.
      if (check) closeDrawer();
      else openCheckDetail(saved);
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(qcErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(check ? f('editTitle', { number: c.number }) : f('newTitle'), form, true, { eyebrow: projectLabel(project) });
}

// ── A correction ─────────────────────────────────────────────────────────────────────────────────

/** The form that corrects a signed-off [check]: what was wrong, and why; the change and the reason stay in the record. */
function openCorrectionForm(check) {
  const f = (key, params) => qcT(`correct.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  const point = item => `<li class="point" data-point="${escapeHTML(item.id)}">
    <p class="point__text">${escapeHTML(item.text)}</p>
    <div class="point__answers" role="group" aria-label="${escapeHTML(qcT('answer'))}">${QC_RESULTS.map(res => `<button class="chip${item.result === res ? ' is-on' : ''}" type="button" aria-pressed="${item.result === res}" data-tone="${QC_TONES[res]}" data-qc-answer="${res}">${escapeHTML(qcResultLabel(res))}</button>`).join('')}</div>
    <input class="inp point__note" maxlength="1000" data-qc-note="${escapeHTML(item.id)}" value="${escapeHTML(item.note || '')}" placeholder="${escapeHTML(qcT('notePh'))}" aria-label="${escapeHTML(qcT('note'))}" /></li>`;
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="form__row"><label class="lbl" for="qc-reason">${escapeHTML(f('reason'))} <span class="req">●</span></label>
      <textarea class="txt" id="qc-reason" maxlength="500" required placeholder="${escapeHTML(f('reasonPh'))}"></textarea></div>
    <section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(qcT('points'))} <span class="tag">${check.items.length}</span></h2></header>
      <ul class="points">${check.items.map(point).join('')}</ul></section>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  // The answers as they are chosen here; only those that differ from what was signed are sent.
  const chosen = new Map(check.items.map(i => [i.id, { result: i.result, note: i.note || '' }]));
  $$('[data-qc-answer]', form).forEach(b => b.addEventListener('click', () => {
    const row = b.closest('[data-point]');
    chosen.get(row.dataset.point).result = b.dataset.qcAnswer;
    $$('[data-qc-answer]', row).forEach(x => {
      const on = x === b;
      x.classList.toggle('is-on', on);
      x.setAttribute('aria-pressed', String(on));
    });
  }));
  $$('[data-qc-note]', form).forEach(input => input.addEventListener('input', () => { chosen.get(input.dataset.qcNote).note = input.value.trim(); }));
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const reason = $('#qc-reason', form).value.trim();
    if (!reason) return toast(qcErrorText({ code: 'reason_required' }, BLD.saveFailed));
    const items = check.items.flatMap(item => {
      const now = chosen.get(item.id);
      const patch = { id: item.id };
      if (now.result !== item.result) patch.result = now.result;
      if (now.note !== (item.note || '')) patch.note = now.note;
      return Object.keys(patch).length > 1 ? [patch] : [];
    });
    if (!items.length) return toast(qcErrorText({ code: 'nothing_to_correct' }, BLD.saveFailed));
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(`${QC_API}/checks/${encodeURIComponent(check.id)}/correct`, { method: 'POST', body: JSON.stringify({ reason, items }) });
      await qcRefresh(check.projectId);
      toast(f('done', { number: check.number }));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(qcErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(f('title', { number: check.number }), form, true, { eyebrow: [check.number, projectLabel({ number: check.projectNumber, name: check.projectName })].join(' · ') });
}

// ── A non-conformity ─────────────────────────────────────────────────────────────────────────────

/** The form that turns a non-conform [item] of [check] into an issue: who fixes it and by when are asked for. */
async function openNonConformityForm(check, item) {
  const [employees, suppliers] = await Promise.all([
    hasModule('employees') ? api('/app/api/crm/employees').catch(() => []) : [],
    hasModule('suppliers') ? api('/app/api/crm/suppliers').catch(() => []) : [],
  ]);
  const f = (key, params) => qcT(`nc.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__row"><span class="lbl">${escapeHTML(f('point'))}</span><p class="panel__text">${escapeHTML(item.text)}</p>${item.note ? `<p class="hint">${escapeHTML(item.note)}</p>` : ''}</div>
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="nc-title">${escapeHTML(f('title'))} ${qcOptional()}</label>
        <input class="inp" id="nc-title" maxlength="160" placeholder="${escapeHTML(f('titlePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="nc-owner">${escapeHTML(f('owner'))} <span class="req">●</span></label>
        <select class="sel" id="nc-owner">${assigneeOptions(employees, suppliers, null, f('ownerPh'))}</select></div>
      <div class="form__row"><label class="lbl" for="nc-due">${escapeHTML(f('due'))} <span class="req">●</span></label>
        <input class="inp inp--mono" id="nc-due" type="date" required /></div>
      <div class="form__row"><label class="lbl" for="nc-priority">${escapeHTML(BLD.thPriority)}</label>
        <select class="sel" id="nc-priority">${ISSUE_PRIORITIES.map(p => `<option value="${p}"${p === 'MEDIUM' ? ' selected' : ''}>${escapeHTML(issuePriorityLabel(p))}</option>`).join('')}</select></div>
      <div class="form__row form__row--full"><label class="lbl" for="nc-description">${escapeHTML(BLD.formDescription)} ${qcOptional()}</label>
        <textarea class="txt" id="nc-description" maxlength="4000"></textarea></div>
    </div>
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const owner = $('#nc-owner', form).value;
    const due = $('#nc-due', form).value;
    if (!owner) return toast(qcErrorText({ code: 'owner_required' }, BLD.saveFailed));
    if (!due) return toast(qcErrorText({ code: 'due_date_required' }, BLD.saveFailed));
    const payload = {
      title: $('#nc-title', form).value.trim(),
      description: $('#nc-description', form).value.trim(),
      priority: $('#nc-priority', form).value,
      dueDate: due,
      employeeId: owner.startsWith('e:') ? owner.slice(2) : '',
      supplierId: owner.startsWith('s:') ? owner.slice(2) : '',
    };
    if (!payload.title) delete payload.title;
    if (!payload.description) delete payload.description;
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = await api(`${QC_API}/checks/${encodeURIComponent(check.id)}/items/${encodeURIComponent(item.id)}/issue`, { method: 'POST', body: JSON.stringify(payload) });
      await qcRefresh(check.projectId);
      refreshBuildingPage();
      toast(f('raised', { number: saved.items.find(i => i.id === item.id)?.issue?.number || '' }));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(qcErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(f('newTitle'), form, true, { eyebrow: [check.number, check.title].join(' · ') });
}

// ── Templates ────────────────────────────────────────────────────────────────────────────────────

/** The company's templates: the points it checks again and again, to start a check from. */
async function openQualityTemplates(project) {
  const here = { key: 'quality:templates', label: qcT('templates.title'), open: () => openQualityTemplates(project) };
  let templates;
  try { templates = await api(`${QC_API}/templates`); } catch { return toast(STR.loadFailed); }
  const t = (key, params) => qcT(`templates.${key}`, params);
  const body = document.createElement('div');
  body.className = 'record';
  const rows = templates.map(x => `<li><button class="worklist__item" type="button" data-qc-template="${escapeHTML(x.id)}" data-tone="${x.kind === 'HIDDEN_WORK' ? 'accent' : 'info'}"><span class="worklist__dot"></span>
      <span class="worklist__main"><span class="worklist__title">${escapeHTML(x.name)}</span><span class="worklist__detail">${escapeHTML([qcT(`kind.${x.kind}`), t('points', { n: x.items.length }), x.description || ''].filter(Boolean).join(' · '))}</span></span>
      <span class="worklist__side"><span class="worklist__when">${escapeHTML(BLD.edit)}</span></span></button></li>`).join('');
  body.innerHTML = `
    <p class="hint">${escapeHTML(t('hint'))}</p>
    ${templates.length
      ? `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(t('title'))} <span class="tag">${templates.length}</span></h2></header><ul class="worklist worklist--wrap">${rows}</ul></section>`
      : `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(t('empty'))}</p><p class="empty__desc">${escapeHTML(t('emptyDesc'))}</p></div></div>`}
    ${docFootHtml(`<button class="btn btn--sm btn--primary" type="button" data-qc-new-template><span class="btn__plus">+</span> ${escapeHTML(t('add'))}</button>`)}`;
  $('[data-qc-new-template]', body).addEventListener('click', () => openFrom(here, () => openTemplateForm(null)));
  $$('[data-qc-template]', body).forEach(b => b.addEventListener('click', () => {
    const template = templates.find(x => x.id === b.dataset.qcTemplate);
    if (template) openFrom(here, () => openTemplateForm(template));
  }));
  openDrawer(t('title'), body, true, { eyebrow: projectLabel(project) });
}

/** A template's form: a new one, or the edit of [template]. The checks already made from it keep the points they were made with. */
function openTemplateForm(template) {
  const x = template || {};
  const f = (key, params) => qcT(`templates.form.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="qt-name">${escapeHTML(f('name'))} <span class="req">●</span></label>
        <input class="inp" id="qt-name" maxlength="160" required value="${escapeHTML(x.name || '')}" placeholder="${escapeHTML(f('namePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="qt-kind">${escapeHTML(qcT('form.kind'))}</label>
        <select class="sel" id="qt-kind">${qcKindOptions(x.kind || 'CHECKLIST')}</select></div>
      <div class="form__row form__row--full"><label class="lbl" for="qt-description">${escapeHTML(f('description'))} ${qcOptional()}</label>
        <input class="inp" id="qt-description" maxlength="4000" value="${escapeHTML(x.description || '')}" placeholder="${escapeHTML(f('descriptionPh'))}" /></div>
    </div>
    <p class="hint" data-qc-kind-hint></p>
    ${qcPointsField()}
    <div class="drawer__foot">
      ${template ? `<button class="btn btn--ghost" type="button" data-qc-template-delete>${escapeHTML(BLD.delete)}</button>` : ''}
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  const points = qcPointsEditor(form, (x.items || []).map(i => ({ id: i.id, text: i.text, requirePhoto: i.requirePhoto })));
  const kindSelect = $('#qt-kind', form);
  const showKindHint = () => { $('[data-qc-kind-hint]', form).textContent = qcT(`kindHint.${kindSelect.value}`); };
  kindSelect.addEventListener('change', showKindHint);
  showKindHint();
  $('[data-qc-template-delete]', form)?.addEventListener('click', async () => {
    if (!await confirmDialog({ title: f('deleteTitle', { name: x.name }), body: f('deleteBody'), okLabel: BLD.delete })) return;
    try {
      await api(`${QC_API}/templates/${encodeURIComponent(x.id)}`, { method: 'DELETE' });
      toast(f('deleted'));
      closeDrawer();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(qcErrorText(err, BLD.saveFailed));
    }
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const name = $('#qt-name', form).value.trim();
    if (!name) return toast(qcErrorText({ code: 'name_required' }, BLD.saveFailed));
    const items = points.read();
    if (!items.length) return toast(qcErrorText({ code: 'items_required' }, BLD.saveFailed));
    const payload = {
      name,
      kind: kindSelect.value,
      description: $('#qt-description', form).value.trim(),
      items: items.map(p => (p.id ? p : { text: p.text, requirePhoto: p.requirePhoto })),
    };
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(template ? `${QC_API}/templates/${encodeURIComponent(x.id)}` : `${QC_API}/templates`, { method: template ? 'PATCH' : 'POST', body: JSON.stringify(payload) });
      toast(f(template ? 'saved' : 'created'));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(qcErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(template ? f('editTitle') : f('newTitle'), form, true, { eyebrow: qcT('templates.title') });
}
