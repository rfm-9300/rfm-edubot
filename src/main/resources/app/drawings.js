/* A project's drawings (/app → Projects → a project → Drawings): plans, sections, site surveys and building models,
   each with every revision sent. A file is a PDF, a picture, a DXF, a DWG or an IFC; the server tells them apart by their
   first bytes. Opening one shows it in drawing-viewer.js: a sheet to pan and zoom, a DXF in two dimensions (and three
   when it has heights), an IFC as a plan per storey or a model to turn around. A DWG is kept and downloaded, not shown.
   Files can be large (a building's model), so they go up with a progress bar instead of through api(). */

const dwgT = (key, params) => bt(`drawings.${key}`, params);
const dwgOr = (key, fallback) => btOr(`drawings.${key}`, fallback);
const DWG_DISCIPLINES = ['ARCHITECTURE', 'STRUCTURE', 'MEP', 'SURVEY', 'OTHER'];
const DWG_ACCEPT = '.pdf,.png,.jpg,.jpeg,.dxf,.dwg,.ifc,application/pdf,image/png,image/jpeg';
const dwgBase = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}/drawings`;
const dwgUrl = id => `/app/api/building/drawings/${encodeURIComponent(id)}`;
const dwgFileUrl = (id, revisionId) => `${dwgUrl(id)}/revisions/${encodeURIComponent(revisionId)}/file`;
const dwgDisciplineLabel = d => dwgOr(`discipline.${d}`, d);
const dwgFormatLabel = f => dwgOr(`format.${f}`, f);
const dwgViewable = format => window.DrawingViewer?.modes(format).length > 0;
const dwgTitle = d => [d.code, d.title].filter(Boolean).join(' · ');

// The drawings of the project last looked at: undefined until fetched, null when that failed.
const dwgData = { projectId: null, list: undefined, busy: false };

/** What a refused request says: the drawings' own codes first, then the Building page's. */
function dwgErrorText(err, fallback) {
  const own = err?.code ? dwgOr(`err.${err.code}`, '') : '';
  return own ? own.replace('{size}', sdocSize(dwgData.list?.maxBytes)) : buildingErrorText(err, fallback);
}

function dwgSlot(projectId) {
  if (dwgData.projectId !== projectId) Object.assign(dwgData, { projectId, list: undefined, busy: false });
  return dwgData;
}

/** Fetches the list for the record's pane and draws it again; a failure leaves a retry. */
async function dwgFetch(projectId) {
  const d = dwgSlot(projectId);
  if (d.busy) return;
  d.busy = true;
  let value;
  try {
    value = await api(dwgBase(projectId));
  } catch (err) {
    if (err?.message === 'unauthorized') { d.busy = false; return; }
    value = null;
  }
  d.busy = false;
  if (dwgData.projectId !== projectId) return;
  d.list = value;
  if (projectRecord?.project.id === projectId) renderProjectRecord();
}

/** Fetches it again after a write, so the record the drawers go back to shows it. */
async function dwgRefresh(projectId) {
  const list = await api(dwgBase(projectId)).catch(() => undefined);
  dwgSlot(projectId).list = list;
  return list;
}

/** How many drawings the tab counts, once they have loaded. */
const dwgCount = r => (dwgData.projectId === r.project.id && dwgData.list ? dwgData.list.items.length : 0);

/**
 * Sends [data] to [url] as a multipart form with the session's token, telling [onProgress] how much of it went (0 to
 * 1). Resolves with the JSON answer; throws as api() does (`unauthorized`, or an error with the server's code).
 */
function dwgSend(method, url, data, onProgress) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open(method, url);
    xhr.setRequestHeader('Authorization', `Bearer ${token}`);
    xhr.upload.onprogress = e => { if (e.lengthComputable) onProgress?.(e.loaded / e.total); };
    xhr.onload = () => {
      if (xhr.status === 401) { signOut(); reject(new Error('unauthorized')); return; }
      let body = null;
      try { body = JSON.parse(xhr.responseText); } catch { body = null; }
      if (xhr.status >= 200 && xhr.status < 300) { resolve(body); return; }
      reject(Object.assign(new Error(`HTTP ${xhr.status}`), { status: xhr.status, code: body?.error || '', detail: body?.detail || '', body }));
    };
    xhr.onerror = () => reject(new Error('network'));
    xhr.send(data);
  });
}

// ── The Drawings tab ─────────────────────────────────────────────────────────────────────────────

function dwgOpenButton(d) {
  const rev = d.current;
  return dwgViewable(rev.format)
    ? `<button class="btn btn--sm btn--ghost" type="button" data-dwg-view="${escapeHTML(d.id)}">${escapeHTML(dwgT('view'))}</button>`
    : `<button class="btn btn--sm btn--ghost" type="button" data-dwg-download="${escapeHTML(d.id)}">${escapeHTML(dwgT('download'))}</button>`;
}

function dwgRowHtml(d) {
  const rev = d.current;
  const sub = [dwgDisciplineLabel(d.discipline), d.notes].filter(Boolean).join(' · ');
  return `<tr class="conversation-row" data-dwg-open="${escapeHTML(d.id)}" tabindex="0">
    <td class="name long"><div class="tbl__title"><span>${d.code ? `<span class="mono">${escapeHTML(d.code)}</span> · ` : ''}${escapeHTML(d.title)}</span></div>${sub ? `<div class="sub">${escapeHTML(sub)}</div>` : ''}</td>
    <td${cellLabel(dwgT('th.revision'))}><span class="mono">${escapeHTML(rev.label)}</span><div class="sub">${escapeHTML(fmtDate(rev.uploadedAt))}${d.revisions.length > 1 ? ` · ${escapeHTML(dwgT('revisionsN', { n: d.revisions.length }))}` : ''}</div></td>
    <td${cellLabel(dwgT('th.file'))}><div class="tbl__pills">${bldPill(dwgFormatLabel(rev.format))}</div><div class="sub">${escapeHTML(sdocSize(rev.fileBytes))}</div></td>
    <td class="right"${cellLabel(dwgT('th.open'))}>${dwgOpenButton(d)}</td>
  </tr>`;
}

/** The record's pane for the Drawings tab: loads the list the first time it is shown. */
function projectDrawingsPane(r) {
  const d = dwgSlot(r.project.id);
  if (d.list === undefined) {
    dwgFetch(r.project.id);
    return ptkLoading();
  }
  if (d.list === null) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p>
      <div class="empty__actions"><button class="btn btn--sm" type="button" data-dwg-retry>${escapeHTML(ptkT('retry'))}</button></div></div></div>`;
  }
  const items = d.list.items;
  if (!items.length) return ptkEmpty(dwgT('empty'), dwgT('emptyDesc'), 'drawing', dwgT('add'));
  const th = (key, cls = '') => `<th${cls ? ` class="${cls}"` : ''}>${escapeHTML(dwgT(`th.${key}`))}</th>`;
  const panel = bldPanel({
    title: dwgT('title'),
    tag: items.length,
    head: `<tr>${th('drawing')}${th('revision')}${th('file')}${th('open', 'right')}</tr>`,
    rows: items.map(dwgRowHtml).join(''),
  });
  return `<div class="record__stack">${panel}<p class="hint">${escapeHTML(dwgT('hint'))}</p>${ptkFoot('drawing', dwgT('add'))}</div>`;
}

/** Wires the Drawings pane of a drawn record. */
function wireProjectDrawings(body, r) {
  const project = r.project;
  const find = id => dwgSlot(project.id).list?.items.find(d => d.id === id);
  $('[data-dwg-retry]', body)?.addEventListener('click', () => { dwgSlot(project.id).list = undefined; renderProjectRecord(); });
  $$('[data-dwg-open]', body).forEach(row => {
    const open = () => { const d = find(row.dataset.dwgOpen); if (d) openFromProject(() => openDrawingDetail(project, d)); };
    row.addEventListener('click', open);
    row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) open(); });
  });
  $$('[data-dwg-view]', body).forEach(b => b.addEventListener('click', e => {
    e.stopPropagation();
    const d = find(b.dataset.dwgView);
    if (d) openFromProject(() => openDrawingViewer(project, d, d.current));
  }));
  $$('[data-dwg-download]', body).forEach(b => b.addEventListener('click', e => {
    e.stopPropagation();
    const d = find(b.dataset.dwgDownload);
    if (d) dwgDownload(d, d.current, b);
  }));
}

async function dwgDownload(drawing, revision, button) {
  if (button) button.disabled = true;
  try { await downloadFile(dwgFileUrl(drawing.id, revision.id), revision.fileName); }
  catch (err) { if (err?.message !== 'unauthorized') toast(dwgErrorText(err, STR.loadFailed)); }
  if (button) button.disabled = false;
}

// ── A drawing's record: its fields and its revisions ─────────────────────────────────────────────

/** The drawing as the list has it now (after a write), or null when it is gone. */
async function dwgFresh(project, id) {
  const list = await dwgRefresh(project.id);
  return list?.items.find(d => d.id === id) || null;
}

function openDrawingDetail(project, drawing) {
  const d = drawing;
  const here = () => ({ key: `drawing:${d.id}`, label: d.code || d.title, open: async () => { const fresh = await dwgFresh(project, d.id); if (fresh) openDrawingDetail(project, fresh); } });
  const body = document.createElement('div');
  body.className = 'record';
  const facts = recordFieldsHtml([
    [dwgT('form.code'), d.code ? `<span class="mono">${escapeHTML(d.code)}</span>` : ''],
    [dwgT('form.discipline'), escapeHTML(dwgDisciplineLabel(d.discipline))],
    [dwgT('form.notes'), d.notes ? escapeHTML(d.notes) : ''],
  ]);
  const rows = d.revisions.map((rev, i) => `<tr>
    <td class="mono nowrap"${cellLabel(dwgT('th.revision'))}>${escapeHTML(rev.label)}${i === 0 ? ` ${bldPill(dwgT('current'), 'ok')}` : ''}</td>
    <td${cellLabel(dwgT('th.sent'))}>${escapeHTML(fmtDate(rev.uploadedAt))}<div class="sub">${escapeHTML(rev.uploadedBy)}</div></td>
    <td class="long"${cellLabel(dwgT('th.file'))}>${escapeHTML(rev.fileName)}<div class="sub">${escapeHTML([dwgFormatLabel(rev.format), sdocSize(rev.fileBytes), rev.note].filter(Boolean).join(' · '))}</div></td>
    <td class="right nowrap">
      ${dwgViewable(rev.format) ? `<button class="btn btn--sm btn--ghost" type="button" data-rev-view="${escapeHTML(rev.id)}">${escapeHTML(dwgT('view'))}</button>` : ''}
      <button class="btn btn--sm btn--ghost" type="button" data-rev-download="${escapeHTML(rev.id)}">${escapeHTML(dwgT('download'))}</button>
      ${d.revisions.length > 1 ? `<button class="btn btn--sm btn--ghost" type="button" data-rev-delete="${escapeHTML(rev.id)}" aria-label="${escapeHTML(dwgT('deleteRevisionAria', { label: rev.label }))}">×</button>` : ''}
    </td>
  </tr>`).join('');
  body.innerHTML = `
    <section class="panel"><div class="panel__body">${facts}</div></section>
    ${bldPanel({ title: dwgT('revisions'), tag: d.revisions.length, head: `<tr><th>${escapeHTML(dwgT('th.revision'))}</th><th>${escapeHTML(dwgT('th.sent'))}</th><th>${escapeHTML(dwgT('th.file'))}</th><th></th></tr>`, rows })}
    ${dwgViewable(d.current.format) ? '' : `<p class="hint">${escapeHTML(dwgT(d.current.format === 'DWG' ? 'dwgHint' : 'cantShow'))}</p>`}
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-dwg-delete>${escapeHTML(BLD.delete)}</button>
      <button class="btn btn--ghost" type="button" data-dwg-edit>${escapeHTML(dwgT('edit'))}</button>
      <button class="btn" type="button" data-dwg-revise>${escapeHTML(dwgT('newRevision'))}</button>
      ${dwgViewable(d.current.format) ? `<button class="btn btn--accent" type="button" data-dwg-show>${escapeHTML(dwgT('view'))}</button>` : ''}
    </div>`;
  const revision = id => d.revisions.find(rev => rev.id === id);
  $('[data-dwg-show]', body)?.addEventListener('click', () => openFrom(here(), () => openDrawingViewer(project, d, d.current)));
  $('[data-dwg-edit]', body).addEventListener('click', () => openFrom(here(), () => openDrawingForm(project, d)));
  $('[data-dwg-revise]', body).addEventListener('click', () => openFrom(here(), () => openRevisionForm(project, d)));
  $$('[data-rev-view]', body).forEach(b => b.addEventListener('click', () => openFrom(here(), () => openDrawingViewer(project, d, revision(b.dataset.revView)))));
  $$('[data-rev-download]', body).forEach(b => b.addEventListener('click', () => dwgDownload(d, revision(b.dataset.revDownload), b)));
  $$('[data-rev-delete]', body).forEach(b => b.addEventListener('click', async () => {
    const rev = revision(b.dataset.revDelete);
    if (!await confirmDialog({ title: dwgT('deleteRevisionTitle', { label: rev.label }), body: dwgT('deleteRevisionBody'), okLabel: BLD.delete })) return;
    try {
      const updated = await api(`${dwgUrl(d.id)}/revisions/${encodeURIComponent(rev.id)}`, { method: 'DELETE' });
      await dwgRefresh(project.id);
      toast(dwgT('revisionDeleted'));
      openDrawingDetail(project, updated);
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(dwgErrorText(err, BLD.saveFailed));
    }
  }));
  $('[data-dwg-delete]', body).addEventListener('click', async () => {
    if (!await confirmDialog({ title: dwgT('deleteTitle', { title: d.title }), body: dwgT('deleteBody', { n: d.revisions.length }), okLabel: BLD.delete })) return;
    try {
      await api(dwgUrl(d.id), { method: 'DELETE' });
      await dwgRefresh(project.id);
      toast(dwgT('deleted'));
      closeDrawer();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(dwgErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(dwgTitle(d), body, true, { eyebrow: [projectLabel(project), dwgT('revisionLabel', { label: d.current.label })].join(' · ') });
}

// ── Forms ────────────────────────────────────────────────────────────────────────────────────────

/** The file field of a form: what may be sent and how large, and the bar that shows the upload. */
function dwgFileFieldHtml(id, label) {
  const max = dwgData.list?.maxBytes;
  return `<div class="form__row form__row--full"><label class="lbl" for="${id}">${escapeHTML(label)} <span class="req">●</span></label>
    <input class="inp" id="${id}" type="file" accept="${DWG_ACCEPT}" required />
    <p class="hint">${escapeHTML(dwgT('form.fileHint', { size: max ? sdocSize(max) : '' }))}</p>
    <div class="progress dwg-upload" hidden><span class="progress__fill" data-tone="accent" style="width:0%"></span></div></div>`;
}

/** Sends a form with a file, showing its progress on the form's bar; null when it failed (the toast said why). */
async function dwgSubmit(form, method, url, data) {
  const file = data.get('file');
  const max = dwgData.list?.maxBytes;
  if (file && max && file.size > max) { toast(dwgErrorText({ code: 'file_too_large' }, BLD.saveFailed)); return null; }
  const btn = $('button[type=submit]', form);
  const bar = $('.dwg-upload', form);
  const fill = $('.progress__fill', bar);
  btn.disabled = true;
  bar.hidden = !file;
  try {
    return await dwgSend(method, url, data, share => { fill.style.width = `${Math.round(share * 100)}%`; });
  } catch (err) {
    btn.disabled = false;
    bar.hidden = true;
    if (err?.message !== 'unauthorized') toast(err?.message === 'network' ? dwgT('err.network') : dwgErrorText(err, BLD.saveFailed));
    return null;
  }
}

/** The form that adds a drawing to [project] with its first file, or edits [drawing]'s own fields. */
function openDrawingForm(project, drawing = null) {
  const d = drawing || {};
  const f = (key, params) => dwgT(`form.${key}`, params);
  const optional = `<span class="opt">${escapeHTML(STR.optional)}</span>`;
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      ${drawing ? '' : dwgFileFieldHtml('dwg-file', f('file'))}
      <div class="form__row"><label class="lbl" for="dwg-code">${escapeHTML(f('code'))} ${optional}</label>
        <input class="inp inp--mono" id="dwg-code" maxlength="40" value="${escapeHTML(d.code || '')}" placeholder="${escapeHTML(f('codePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="dwg-discipline">${escapeHTML(f('discipline'))}</label>
        <select class="sel" id="dwg-discipline">${DWG_DISCIPLINES.map(x => `<option value="${x}"${x === (d.discipline || 'ARCHITECTURE') ? ' selected' : ''}>${escapeHTML(dwgDisciplineLabel(x))}</option>`).join('')}</select></div>
      <div class="form__row form__row--full"><label class="lbl" for="dwg-title">${escapeHTML(f('title'))}${drawing ? ' <span class="req">●</span>' : ` ${optional}`}</label>
        <input class="inp" id="dwg-title" maxlength="160"${drawing ? ' required' : ''} value="${escapeHTML(d.title || '')}" placeholder="${escapeHTML(f(drawing ? 'titlePh' : 'titleFromFile'))}" /></div>
      ${drawing ? '' : `<div class="form__row"><label class="lbl" for="dwg-label">${escapeHTML(f('label'))} ${optional}</label>
        <input class="inp inp--mono" id="dwg-label" maxlength="20" placeholder="0" /></div>`}
      <div class="form__row form__row--full"><label class="lbl" for="dwg-notes">${escapeHTML(f('notes'))} ${optional}</label>
        <textarea class="txt" id="dwg-notes" maxlength="1000" placeholder="${escapeHTML(f('notesPh'))}">${escapeHTML(d.notes || '')}</textarea></div>
    </div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(drawing ? BLD.save : f('send'))}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const fields = { code: $('#dwg-code', form).value.trim(), title: $('#dwg-title', form).value.trim(), discipline: $('#dwg-discipline', form).value, notes: $('#dwg-notes', form).value.trim() };
    if (drawing) {
      if (!fields.title) return toast(dwgErrorText({ code: 'title_required' }, BLD.saveFailed));
      const btn = $('button[type=submit]', form);
      btn.disabled = true;
      try {
        await api(dwgUrl(d.id), { method: 'PATCH', body: fields });
        await dwgRefresh(project.id);
        toast(dwgT('saved'));
        closeDrawer();
      } catch (err) {
        btn.disabled = false;
        if (err?.message !== 'unauthorized') toast(dwgErrorText(err, BLD.saveFailed));
      }
      return;
    }
    const file = $('#dwg-file', form).files[0];
    if (!file) return toast(dwgErrorText({ code: 'file_required' }, BLD.saveFailed));
    const data = new FormData();
    Object.entries(fields).forEach(([k, v]) => data.append(k, v));
    data.append('label', $('#dwg-label', form).value.trim());
    data.append('file', file, file.name);
    const made = await dwgSubmit(form, 'POST', dwgBase(project.id), data);
    if (!made) return;
    await dwgRefresh(project.id);
    toast(dwgT('created'));
    closeDrawer();
  });
  openDrawer(drawing ? f('editTitle', { title: dwgTitle(d) }) : f('newTitle'), form, false, { eyebrow: projectLabel(project) });
}

/** The form that sends a new revision of [drawing]: the file, its label (the next one unless typed) and what changed. */
function openRevisionForm(project, drawing) {
  const f = (key, params) => dwgT(`form.${key}`, params);
  const optional = `<span class="opt">${escapeHTML(STR.optional)}</span>`;
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      ${dwgFileFieldHtml('rev-file', f('file'))}
      <div class="form__row"><label class="lbl" for="rev-label">${escapeHTML(f('label'))} ${optional}</label>
        <input class="inp inp--mono" id="rev-label" maxlength="20" placeholder="${escapeHTML(f('labelNext'))}" /></div>
      <div class="form__row form__row--full"><label class="lbl" for="rev-note">${escapeHTML(f('note'))} ${optional}</label>
        <textarea class="txt" id="rev-note" maxlength="1000" placeholder="${escapeHTML(f('notePh'))}"></textarea></div>
      <div class="form__row form__row--full"><p class="hint">${escapeHTML(f('revisionHint', { label: drawing.current.label }))}</p></div>
    </div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('send'))}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const file = $('#rev-file', form).files[0];
    if (!file) return toast(dwgErrorText({ code: 'file_required' }, BLD.saveFailed));
    const data = new FormData();
    data.append('label', $('#rev-label', form).value.trim());
    data.append('note', $('#rev-note', form).value.trim());
    data.append('file', file, file.name);
    const updated = await dwgSubmit(form, 'POST', `${dwgUrl(drawing.id)}/revisions`, data);
    if (!updated) return;
    await dwgRefresh(project.id);
    toast(dwgT('revisionAdded', { label: updated.current.label }));
    closeDrawer();
  });
  openDrawer(f('revisionTitle', { title: dwgTitle(drawing) }), form, false, { eyebrow: projectLabel(project) });
}

// ── The viewer ───────────────────────────────────────────────────────────────────────────────────

/** Shows [revision] of [drawing] in a page of its own: drawing-viewer.js draws it, this page only frames it. */
function openDrawingViewer(project, drawing, revision) {
  const body = document.createElement('div');
  body.className = 'dview-host';
  const gen = openDrawer(dwgTitle(drawing), body, true, { page: true, eyebrow: [projectLabel(project), dwgT('revisionLabel', { label: revision.label })].join(' · ') });
  window.DrawingViewer.open(body, {
    format: revision.format,
    load: async () => (await apiBlob(dwgFileUrl(drawing.id, revision.id))).arrayBuffer(),
    t: (key, params) => dwgT(key, params),
    alive: () => body.isConnected && gen === drawerGen && !$('#drawer').hidden,
  });
}
