/* A supplier's documents (/app → Suppliers → a supplier → Documents): the papers a supplier gave the company
   (insurances, licences, certificates, clearances), each with the last day it is valid and, when there is one, its
   file. The server says which state each is in and tells the admins as a document nears its end (60, 30 and 15 days)
   or has ended; this page types them in and shows them. The supplier's record (payees.js) loads the list, draws the
   tab and the attention rows from it, and the form opens from the record through the drawer's trail. */

const sdocT = (key, params) => bt(`supplierDoc.${key}`, params);
const sdocOr = (key, fallback) => btOr(`supplierDoc.${key}`, fallback);
const sdocUrl = id => `/app/api/building/supplier-documents/${encodeURIComponent(id)}`;
const sdocOptional = () => `<span class="opt">${escapeHTML(STR.optional)}</span>`;
const SDOC_KINDS = ['INSURANCE', 'LICENCE', 'CERTIFICATE', 'TAX_CLEARANCE', 'SOCIAL_SECURITY_CLEARANCE', 'SAFETY', 'CONTRACT', 'OTHER'];
const SDOC_MAX_BYTES = 8 * 1024 * 1024;
const SDOC_ACCEPT = '.pdf,.jpg,.jpeg,.png,application/pdf,image/jpeg,image/png';

/** Supplier documents belong to the construction suite's purchasing: a supplier's record in a company with projects. */
const sdocOn = () => hasModule('suppliers') && hasModule('projects');
const sdocKindLabel = kind => sdocOr(`kind.${kind}`, kind);
/** A state as a word (what an agent's condition compares): "Expiring". The record says it in a sentence instead (sdocStateText). */
const sdocStatusLabel = status => sdocOr(`status.${status}`, status);

function sdocSize(bytes) {
  if (!bytes) return '';
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${new Intl.NumberFormat(uiLocale(), { maximumFractionDigits: 1 }).format(bytes / (1024 * 1024))} MB`;
}

/** What a refused request says: the codes this page has of its own first, then the Building page's. */
function sdocErrorText(err, fallback) {
  const code = err?.code || '';
  const own = code ? sdocOr(`err.${code}`, '') : '';
  return own ? own.replace('{detail}', err?.detail || '').replace('{size}', sdocSize(SDOC_MAX_BYTES)) : buildingErrorText(err, fallback);
}

/** A supplier's documents as the record shows them; null when they couldn't be loaded, or the company has none to show. */
async function sdocLoad(supplierId) {
  if (!sdocOn()) return undefined;
  return api(`/app/api/building/suppliers/${encodeURIComponent(supplierId)}/documents`).catch(() => null);
}

/** How a document stands, in words: "12 days left", "Expired 3 days ago". */
function sdocStateText(d) {
  switch (d.state) {
    case 'EXPIRED': return sdocT('state.expired', { n: -d.daysLeft });
    case 'EXPIRING': return d.daysLeft === 0 ? sdocT('state.lastDay') : sdocT('state.expiring', { n: d.daysLeft });
    case 'VALID': return sdocT('state.valid');
    default: return sdocT('state.noExpiry');
  }
}

const SDOC_TONES = { EXPIRED: 'bad', EXPIRING: 'warn', VALID: 'ok' };
const sdocStatePill = d => bldPill(sdocStateText(d), SDOC_TONES[d.state] || '');

/** The tab's count: what is known of the list. */
const sdocCount = r => (r.documents ? r.documents.total : 0);

/** What needs the team's eye on the supplier's profile: the documents that ended or are about to. */
function sdocAttention(r) {
  return (r.documents?.documents || []).filter(d => d.state === 'EXPIRED' || d.state === 'EXPIRING').map(d => ({
    tone: SDOC_TONES[d.state],
    title: sdocT(d.state === 'EXPIRED' ? 'attn.expired' : 'attn.expiring', { title: d.title }),
    detail: sdocStateText(d),
    when: d.expiresOn ? fmtDay(d.expiresOn) : '',
    open: `document:${d.id}`,
  }));
}

/** The suppliers' list column: what a supplier's documents add up to; nothing for a company without them. */
function sdocColumn() {
  if (!sdocOn()) return [];
  return [{
    id: 'documents',
    label: sdocT('column'),
    default: true,
    cell: s => {
      const sum = state.supplierDocs?.get(s.id);
      if (!sum) return '<td class="muted"></td>';
      const pill = sum.expired ? bldPill(sdocT('cell.expired', { n: sum.expired }), 'bad')
        : sum.expiring ? bldPill(sdocT('cell.expiring', { n: sum.expiring }), 'warn')
          : bldPill(sdocT('cell.valid', { n: sum.total }), 'ok');
      return `<td class="nowrap">${pill}</td>`;
    },
  }];
}

/** Loads what the suppliers' list shows beside each supplier; the old figures stay when it fails. */
async function sdocLoadSummary() {
  if (!sdocOn()) return;
  const rows = await api('/app/api/building/supplier-documents/summary').catch(() => null);
  if (rows) state.supplierDocs = new Map(rows.map(row => [row.supplierId, row]));
}

/** After a document was added, changed or deleted: the suppliers' list, if it is the page behind the record, shows the new figures. */
async function sdocChanged() {
  await sdocLoadSummary();
  if (state.active === 'suppliers') render();
}

// ── The record's tab ─────────────────────────────────────────────────────────────────────────────

/** An empty pane: what the tab is for and, unless the supplier is archived, the one thing to do first (wired through the record's [data-record-act]). */
const sdocEmpty = act => `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(sdocT('empty'))}</p><p class="empty__desc">${escapeHTML(sdocT('emptyDesc'))}</p>${act
  ? `<div class="empty__actions"><button class="btn btn--sm btn--primary" type="button" data-record-act="${act}"><span class="btn__plus">+</span> ${escapeHTML(sdocT('add'))}</button></div>` : ''}</div></div>`;

/** The record's pane for the Documents tab. */
function supplierDocumentsPane(r) {
  const list = r.documents;
  if (!list) return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p></div></div>`;
  if (!list.documents.length) return sdocEmpty(r.payee.archivedAt ? null : 'document');
  const th = key => `<th>${escapeHTML(sdocT(`th.${key}`))}</th>`;
  const panel = bldPanel({
    title: sdocT('title'),
    tag: list.total,
    head: `<tr>${th('document')}${th('expires')}${th('status')}<th></th></tr>`,
    rows: list.documents.map(sdocRowHtml).join(''),
  });
  return `<div class="record__stack">${recordKpisHtml(sdocKpis(list))}${panel}<p class="hint">${escapeHTML(sdocT('hint'))}</p></div>`;
}

function sdocKpis(list) {
  // The server lists what ends first on top, so the first one that hasn't ended and has a day is the next to end.
  const next = list.documents.find(d => d.state !== 'EXPIRED' && d.expiresOn);
  return [
    { label: sdocT('kpi.documents'), value: String(list.total), sub: sdocT('kpi.withFile', { n: list.documents.filter(d => d.hasFile).length }) },
    { label: sdocT('kpi.expiring'), value: String(list.expiring), sub: next ? sdocT('kpi.nextOn', { date: fmtDay(next.expiresOn) }) : sdocT('kpi.noneExpiring'), tone: list.expiring ? 'warn' : '' },
    { label: sdocT('kpi.expired'), value: String(list.expired), sub: list.expired ? sdocT('kpi.expiredSub') : sdocT('kpi.noneExpired'), tone: list.expired ? 'bad' : '' },
  ];
}

function sdocRowHtml(d) {
  const sub = [sdocKindLabel(d.kind), d.reference].filter(Boolean).join(' · ');
  return `<tr class="conversation-row${d.state === 'EXPIRED' ? ' is-overdue' : ''}" data-sdoc-open="${escapeHTML(d.id)}" tabindex="0">
    <td class="name long"><div class="tbl__title"><span>${escapeHTML(d.title)}</span></div><div class="sub">${escapeHTML(sub)}</div></td>
    <td class="nowrap"${cellLabel(sdocT('th.expires'))}>${d.expiresOn ? escapeHTML(fmtDay(d.expiresOn)) : '<span class="muted">—</span>'}</td>
    <td${cellLabel(sdocT('th.status'))}>${sdocStatePill(d)}</td>
    <td class="right nowrap">${d.hasFile ? `<button class="btn btn--sm btn--ghost" type="button" data-sdoc-file="${escapeHTML(d.id)}" aria-label="${escapeHTML(sdocT('openFile', { name: d.fileName }))}">${escapeHTML(sdocT('open'))}</button>` : ''}</td>
  </tr>`;
}

/** Wires the Documents pane of a drawn supplier record; [here] is the record's entry in the drawer's trail. */
function wireSupplierDocuments(body, r, here) {
  const open = id => {
    const doc = r.documents?.documents.find(d => d.id === id);
    if (doc) openFrom(here(), () => openSupplierDocumentForm(r.payee, doc));
  };
  $$('[data-sdoc-file]', body).forEach(b => b.addEventListener('click', e => { e.stopPropagation(); sdocOpenFile(r.documents?.documents.find(d => d.id === b.dataset.sdocFile), b); }));
  $$('[data-sdoc-open]', body).forEach(row => {
    row.addEventListener('click', () => open(row.dataset.sdocOpen));
    row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) open(row.dataset.sdocOpen); });
  });
}

/** Shows the file of [doc] in a new tab, as the PDFs of quotes and invoices are (billing.js): a PDF or a picture opens in the browser's own viewer. */
async function sdocOpenFile(doc, btn) {
  if (!doc?.hasFile) return;
  if (btn) btn.disabled = true;
  try {
    await openPdf(`${sdocUrl(doc.id)}/file`);
  } catch (err) {
    if (err?.message !== 'unauthorized') toast(sdocT('openFailed'));
  } finally {
    if (btn) btn.disabled = false;
  }
}

/** Opens a document from outside its supplier's record (the bell, the activity log, an agent's run): its supplier's Documents tab. */
async function openSupplierDocumentById(id) {
  const doc = await api(sdocUrl(id)).catch(() => null);
  if (!doc) return toast(STR.loadFailed);
  return openPayeeDrawer('supplier', doc.supplierId, { tab: 'documents' });
}

// ── The form ─────────────────────────────────────────────────────────────────────────────────────

/** The document form: a new document of [supplier], or an edit of [doc]. */
function openSupplierDocumentForm(supplier, doc = null) {
  const d = doc || {};
  const f = (key, params) => sdocT(`form.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="sd-kind">${escapeHTML(f('kind'))}</label>
        <select class="sel" id="sd-kind">${SDOC_KINDS.map(k => `<option value="${k}"${k === (d.kind || 'INSURANCE') ? ' selected' : ''}>${escapeHTML(sdocKindLabel(k))}</option>`).join('')}</select></div>
      <div class="form__row"><label class="lbl" for="sd-title">${escapeHTML(f('title'))} ${sdocOptional()}</label>
        <input class="inp" id="sd-title" maxlength="160" value="${escapeHTML(d.title || '')}" /></div>
      <div class="form__row"><label class="lbl" for="sd-reference">${escapeHTML(f('reference'))} ${sdocOptional()}</label>
        <input class="inp inp--mono" id="sd-reference" maxlength="80" value="${escapeHTML(d.reference || '')}" /></div>
      <div class="form__row"><label class="lbl" for="sd-issuer">${escapeHTML(f('issuer'))} ${sdocOptional()}</label>
        <input class="inp" id="sd-issuer" maxlength="160" value="${escapeHTML(d.issuer || '')}" /></div>
      <div class="form__row"><label class="lbl" for="sd-issued">${escapeHTML(f('issuedOn'))} ${sdocOptional()}</label>
        <input class="inp inp--mono" id="sd-issued" type="date" value="${escapeHTML(d.issuedOn || '')}" /></div>
      <div class="form__row"><label class="lbl" for="sd-expires">${escapeHTML(f('expiresOn'))} ${sdocOptional()}</label>
        <input class="inp inp--mono" id="sd-expires" type="date" value="${escapeHTML(d.expiresOn || '')}" /></div>
      <div class="form__row form__row--full"><p class="hint">${escapeHTML(f('expiresHint'))}</p></div>
      <div class="form__row form__row--full"><label class="lbl" for="sd-notes">${escapeHTML(f('notes'))} ${sdocOptional()}</label>
        <textarea class="txt" id="sd-notes" maxlength="1000">${escapeHTML(d.notes || '')}</textarea></div>
      <div class="form__row form__row--full"><label class="lbl" for="sd-file">${escapeHTML(d.hasFile ? f('replaceFile') : f('file'))} ${sdocOptional()}</label>
        ${d.hasFile ? `<div class="file-row"><span class="file-row__name">${escapeHTML(d.fileName)}<span class="file-row__size">${escapeHTML(sdocSize(d.fileBytes))}</span></span>
          <button class="btn btn--sm btn--ghost" type="button" data-sdoc-view>${escapeHTML(sdocT('open'))}</button></div>` : ''}
        <input class="inp" id="sd-file" type="file" accept="${SDOC_ACCEPT}" />
        <p class="hint">${escapeHTML(f('fileHint', { size: sdocSize(SDOC_MAX_BYTES) }))}</p>
        ${d.hasFile ? `<label class="form__check"><input type="checkbox" id="sd-remove" /> ${escapeHTML(f('removeFile'))}</label>` : ''}</div>
    </div>
    <div class="drawer__foot">
      ${doc ? `<button class="btn btn--ghost" type="button" data-sdoc-delete>${escapeHTML(BLD.delete)}</button>` : ''}
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  // A document with no name of its own is called what it is: the title's placeholder says so.
  const syncTitle = () => { $('#sd-title', form).placeholder = sdocKindLabel($('#sd-kind', form).value); };
  $('#sd-kind', form).addEventListener('change', syncTitle);
  syncTitle();
  $('[data-sdoc-view]', form)?.addEventListener('click', e => sdocOpenFile(doc, e.currentTarget));
  // Choosing a file to replace the stored one cancels taking it away, and the other way round.
  $('#sd-file', form).addEventListener('change', () => { if ($('#sd-file', form).files[0] && $('#sd-remove', form)) $('#sd-remove', form).checked = false; });
  $('#sd-remove', form)?.addEventListener('change', e => { if (e.target.checked) $('#sd-file', form).value = ''; });
  $('[data-sdoc-delete]', form)?.addEventListener('click', async () => {
    if (!await confirmDialog({ title: f('deleteTitle', { title: d.title }), body: f('deleteBody'), okLabel: BLD.delete })) return;
    try {
      await api(sdocUrl(d.id), { method: 'DELETE' });
      toast(sdocT('deleted'));
      sdocChanged();
      closeDrawer();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(sdocErrorText(err, BLD.saveFailed));
    }
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const kind = $('#sd-kind', form).value;
    const file = $('#sd-file', form).files[0];
    if (file && file.size > SDOC_MAX_BYTES) return toast(sdocErrorText({ code: 'file_too_large' }, BLD.saveFailed));
    const body = new FormData();
    body.append('kind', kind);
    body.append('title', $('#sd-title', form).value.trim() || sdocKindLabel(kind));
    body.append('reference', $('#sd-reference', form).value.trim());
    body.append('issuer', $('#sd-issuer', form).value.trim());
    body.append('issuedOn', $('#sd-issued', form).value);
    body.append('expiresOn', $('#sd-expires', form).value);
    body.append('notes', $('#sd-notes', form).value.trim());
    if (file) body.append('file', file, file.name);
    else if ($('#sd-remove', form)?.checked) body.append('removeFile', 'true');
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(doc ? sdocUrl(d.id) : `/app/api/building/suppliers/${encodeURIComponent(supplier.id)}/documents`, { method: doc ? 'PATCH' : 'POST', body });
      toast(sdocT(doc ? 'saved' : 'created'));
      sdocChanged();
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(sdocErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(doc ? f('editTitle', { title: d.title }) : f('newTitle'), form, true, { eyebrow: supplier.name });
}
