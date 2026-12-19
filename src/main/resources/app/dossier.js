/* A project's final dossier (/app → Projects → a project → Handover): the papers the client is owed when the work is handed over
   (as-built drawings, test reports, certificates, datasheets, declarations of performance, manuals, warranties, photographs). Each
   paper is missing or received, says who is to give it, and keeps its file here when the team has it (a PDF or a picture). The
   papers a final dossier usually holds can be added in one go, and the list exports as an index PDF and as a ZIP with every file.
   handover.js draws the tab and calls this for its dossier section; a paper's form opens through the drawer's trail. */

const dzT = (key, params) => bt(`dossier.${key}`, params);
const dzOr = (key, fallback) => btOr(`dossier.${key}`, fallback);
const DZ_CATEGORIES = ['AS_BUILT', 'TESTS', 'CERTIFICATES', 'DATASHEETS', 'DECLARATIONS', 'MANUALS', 'WARRANTIES', 'PHOTOS', 'OTHER'];
const dzBase = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}/dossier`;
const dzItemUrl = id => `/app/api/building/dossier/${encodeURIComponent(id)}`;
const dzOptional = () => `<span class="opt">${escapeHTML(STR.optional)}</span>`;
const dzCategoryLabel = category => dzOr(`category.${category}`, category);

// The dossier of the project last looked at: undefined until fetched, null when that failed (see hoData).
const dzData = { projectId: null, dossier: undefined, busy: false };

/** What a refused request says: the codes the dossier has of its own first, then the Building page's. */
function dzErrorText(err, fallback) {
  const own = err?.code ? dzOr(`err.${err.code}`, '') : '';
  return own || buildingErrorText(err, fallback);
}

/** The dossier that came with the project's record: what the tab shows is never older than the record. */
function dzAdopt(projectId, dossier) {
  Object.assign(dzData, { projectId, dossier, busy: false });
}

function dzSlot(projectId) {
  if (dzData.projectId !== projectId) Object.assign(dzData, { projectId, dossier: undefined, busy: false });
  return dzData;
}

/** Fetches the dossier for the record and draws it again; a failure leaves a retry. */
async function dzFetch(projectId) {
  const d = dzSlot(projectId);
  if (d.busy) return;
  d.busy = true;
  let value;
  try {
    value = await api(dzBase(projectId));
  } catch (err) {
    d.busy = false;
    if (err?.message === 'unauthorized') return;
    value = null;
  }
  d.busy = false;
  if (dzData.projectId !== projectId) return;
  d.dossier = value;
  if (projectRecord?.project.id === projectId) renderProjectRecord();
}

/** Fetches it again after a write, so the record the drawers go back to shows it. */
async function dzRefresh(projectId) {
  const dossier = await api(dzBase(projectId)).catch(() => undefined);
  dzSlot(projectId).dossier = dossier;
}

/** The required papers still not received: what the Handover tab counts. */
const dzMissingCount = r => {
  const dossier = dzData.projectId === r.project.id ? dzData.dossier : null;
  return dossier ? dossier.counts.missing : 0;
};

// ── The dossier's section of the Handover tab ────────────────────────────────────────────────────

function dzRowHtml(item) {
  const missing = item.required && !item.received;
  const status = item.received ? bldPill(dzT('status.received'), 'ok') : item.required ? bldPill(dzT('status.missing'), 'bad') : bldPill(dzT('status.optional'), '');
  const sub = [item.supplierName, item.notes].filter(Boolean).join(' · ');
  const file = item.hasFile
    ? `<button class="btn btn--sm btn--ghost" type="button" data-dz-view="${escapeHTML(item.id)}">${escapeHTML(dzT('open'))}</button>
       <div class="sub">${escapeHTML([item.fileName, sdocSize(item.fileBytes)].filter(Boolean).join(' · '))}</div>`
    : '—';
  return `<tr class="conversation-row${missing ? ' is-overdue' : ''}" data-dz-open="${escapeHTML(item.id)}" tabindex="0">
    <td class="name long">${escapeHTML(item.title)}${sub ? `<div class="sub">${escapeHTML(sub)}</div>` : ''}</td>
    <td${cellLabel(dzT('th.status'))}><div class="tbl__pills">${status}</div>${item.receivedOn ? `<div class="sub">${escapeHTML(fmtDay(item.receivedOn))}</div>` : ''}</td>
    <td${cellLabel(dzT('th.file'))}>${file}</td>
  </tr>`;
}

/** The dossier: how much of it is in, its exports, and the papers by kind. The pane has loaded it before calling this. */
function dzSectionHtml(r) {
  const { items, counts } = dzSlot(r.project.id).dossier;
  const tools = `<button class="btn btn--sm btn--ghost" type="button" data-dz-usual>${escapeHTML(dzT('usual'))}</button>
    ${pdfUrlButton(`${dzBase(r.project.id)}/pdf`, dzT('indexPdf'))}
    <button class="btn btn--sm" type="button" data-dz-zip>${escapeHTML(dzT('zip'))}</button>`;
  let body;
  if (!items.length) {
    body = bldEmptyHtml(dzT('empty'), dzT('emptyDesc'));
  } else if (!counts.required) {
    body = `<div class="panel__body"><p class="hint">${escapeHTML(dzT('noneRequired'))}</p></div>`;
  } else {
    const pct = Math.round((counts.requiredReceived / counts.required) * 100);
    const text = dzT('progress', { received: counts.requiredReceived, required: counts.required });
    body = `<div class="panel__body"><div class="progress-cell">
      <div class="progress" role="img" aria-label="${escapeHTML(text)}"><span class="progress__fill" data-tone="${counts.complete ? 'ok' : 'accent'}" style="width:${pct}%"></span></div>
      <span class="progress-cell__label"><strong>${escapeHTML(text)}</strong>${counts.complete ? ` · ${escapeHTML(dzT('complete'))}` : ` · ${escapeHTML(dzT('missing', { n: counts.missing }))}`}</span>
    </div></div>`;
  }
  const head = bldPanel({ title: dzT('title'), tag: counts.total, tools, body });
  const th = key => `<th>${escapeHTML(dzT(`th.${key}`))}</th>`;
  const byKind = DZ_CATEGORIES.map(category => [category, items.filter(i => i.category === category)]).filter(([, list]) => list.length);
  const panels = byKind.map(([category, list]) => bldPanel({
    title: dzCategoryLabel(category),
    tag: list.length,
    head: `<tr>${th('paper')}${th('status')}${th('file')}</tr>`,
    rows: list.map(dzRowHtml).join(''),
    tableClass: 'tbl--dossier',
  })).join('');
  return head + panels;
}

/** Wires the dossier's part of a drawn Handover pane. */
function wireProjectDossier(body, r) {
  wirePdfButtons(body);
  const project = r.project;
  const open = id => {
    const item = dzSlot(project.id).dossier?.items.find(i => i.id === id);
    if (item) openFromProject(() => openDossierForm(project, item));
  };
  $$('[data-dz-open]', body).forEach(row => {
    row.addEventListener('click', () => open(row.dataset.dzOpen));
    row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) open(row.dataset.dzOpen); });
  });
  $$('[data-dz-view]', body).forEach(b => b.addEventListener('click', async e => {
    e.stopPropagation();
    b.disabled = true;
    try { await openPdf(`${dzItemUrl(b.dataset.dzView)}/file`); } catch (err) { if (err?.message !== 'unauthorized') toast(dzT('openFailed')); }
    b.disabled = false;
  }));
  $('[data-dz-usual]', body)?.addEventListener('click', async e => {
    const btn = e.currentTarget;
    btn.disabled = true;
    try {
      const result = await api(`${dzBase(project.id)}/usual`, { method: 'POST' });
      dzAdopt(project.id, result.dossier);
      toast(result.added ? dzT('usualAdded', { n: result.added }) : dzT('usualNone'));
      renderProjectRecord();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(dzErrorText(err, BLD.saveFailed));
    }
  });
  $('[data-dz-zip]', body)?.addEventListener('click', async e => {
    const btn = e.currentTarget;
    btn.disabled = true;
    try { await downloadFile(`${dzBase(project.id)}/zip`, `dossier-${project.number}.zip`); } catch (err) { if (err?.message !== 'unauthorized') toast(dzErrorText(err, STR.loadFailed)); }
    btn.disabled = false;
  });
}

// ── A paper's form ───────────────────────────────────────────────────────────────────────────────

/** The form that adds a paper to the dossier of [project], or edits [item]: its kind, who gives it, the day it came and its file. */
async function openDossierForm(project, item = null) {
  const suppliers = hasModule('suppliers') ? await api('/app/api/crm/suppliers').catch(() => []) : [];
  const d = item || {};
  const f = (key, params) => dzT(`form.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="dz-title">${escapeHTML(f('title'))} <span class="req">●</span></label>
        <input class="inp" id="dz-title" maxlength="160" required value="${escapeHTML(d.title || '')}" placeholder="${escapeHTML(f('titlePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="dz-category">${escapeHTML(f('category'))}</label>
        <select class="sel" id="dz-category">${DZ_CATEGORIES.map(c => `<option value="${c}"${c === (d.category || 'OTHER') ? ' selected' : ''}>${escapeHTML(dzCategoryLabel(c))}</option>`).join('')}</select></div>
      ${suppliers.length ? `<div class="form__row"><label class="lbl" for="dz-supplier">${escapeHTML(f('supplier'))} ${dzOptional()}</label>
        <select class="sel" id="dz-supplier"><option value="">—</option>${suppliers.map(s => `<option value="${escapeHTML(s.id)}"${s.id === d.supplierId ? ' selected' : ''}>${escapeHTML(s.name)}</option>`).join('')}</select></div>` : ''}
      <div class="form__row"><label class="lbl" for="dz-received">${escapeHTML(f('receivedOn'))} ${dzOptional()}</label>
        <input class="inp inp--mono" id="dz-received" type="date" value="${escapeHTML(d.receivedOn || '')}" /></div>
      <div class="form__row"><span class="lbl">${escapeHTML(f('required'))}</span>
        <label class="form__check"><input type="checkbox" id="dz-required"${d.required === false ? '' : ' checked'} /> ${escapeHTML(f('requiredLabel'))}</label></div>
      <div class="form__row form__row--full"><p class="hint">${escapeHTML(f('receivedHint'))}</p></div>
      <div class="form__row form__row--full"><label class="lbl" for="dz-notes">${escapeHTML(f('notes'))} ${dzOptional()}</label>
        <textarea class="txt" id="dz-notes" maxlength="1000">${escapeHTML(d.notes || '')}</textarea></div>
      <div class="form__row form__row--full"><label class="lbl" for="dz-file">${escapeHTML(d.hasFile ? f('replaceFile') : f('file'))} ${dzOptional()}</label>
        ${d.hasFile ? `<div class="file-row"><span class="file-row__name">${escapeHTML(d.fileName)}<span class="file-row__size">${escapeHTML(sdocSize(d.fileBytes))}</span></span>
          <button class="btn btn--sm btn--ghost" type="button" data-dz-view>${escapeHTML(dzT('open'))}</button></div>` : ''}
        <input class="inp" id="dz-file" type="file" accept="${SDOC_ACCEPT}" />
        <p class="hint">${escapeHTML(f('fileHint', { size: sdocSize(SDOC_MAX_BYTES) }))}</p>
        ${d.hasFile ? `<label class="form__check"><input type="checkbox" id="dz-remove" /> ${escapeHTML(f('removeFile'))}</label>` : ''}</div>
    </div>
    <div class="drawer__foot">
      ${item ? `<button class="btn btn--ghost" type="button" data-dz-delete>${escapeHTML(BLD.delete)}</button>` : ''}
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  $('[data-dz-view]', form)?.addEventListener('click', async e => {
    const btn = e.currentTarget;
    btn.disabled = true;
    try { await openPdf(`${dzItemUrl(d.id)}/file`); } catch (err) { if (err?.message !== 'unauthorized') toast(dzT('openFailed')); }
    btn.disabled = false;
  });
  // Choosing a file to replace the stored one cancels taking it away, and the other way round.
  $('#dz-file', form).addEventListener('change', () => { if ($('#dz-file', form).files[0] && $('#dz-remove', form)) $('#dz-remove', form).checked = false; });
  $('#dz-remove', form)?.addEventListener('change', e => { if (e.target.checked) $('#dz-file', form).value = ''; });
  $('[data-dz-delete]', form)?.addEventListener('click', async () => {
    if (!await confirmDialog({ title: f('deleteTitle', { title: d.title }), body: f('deleteBody'), okLabel: BLD.delete })) return;
    try {
      await api(dzItemUrl(d.id), { method: 'DELETE' });
      await dzRefresh(project.id);
      toast(dzT('deleted'));
      closeDrawer();
      refreshBuildingPage();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(dzErrorText(err, BLD.saveFailed));
    }
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const title = $('#dz-title', form).value.trim();
    if (!title) return toast(dzErrorText({ code: 'title_required' }, BLD.saveFailed));
    const file = $('#dz-file', form).files[0];
    if (file && file.size > SDOC_MAX_BYTES) return toast(dzErrorText({ code: 'file_too_large' }, BLD.saveFailed));
    const data = new FormData();
    data.append('title', title);
    data.append('category', $('#dz-category', form).value);
    data.append('required', $('#dz-required', form).checked ? 'true' : 'false');
    data.append('supplierId', $('#dz-supplier', form)?.value || '');
    data.append('receivedOn', $('#dz-received', form).value);
    data.append('notes', $('#dz-notes', form).value.trim());
    if (file) data.append('file', file, file.name);
    else if ($('#dz-remove', form)?.checked) data.append('removeFile', 'true');
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(item ? dzItemUrl(d.id) : dzBase(project.id), { method: item ? 'PATCH' : 'POST', body: data });
      await dzRefresh(project.id);
      toast(dzT(item ? 'saved' : 'created'));
      closeDrawer();
      refreshBuildingPage();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(dzErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(item ? f('editTitle', { title: d.title }) : f('newTitle'), form, true, { eyebrow: projectLabel(project) });
}
