/* A project's handover (/app → Projects → a project → Handover): the record of giving the finished work to the client. A handover is
   a draft the team writes (what the client reserves, which keys and papers are delivered, how long the warranty runs) and then has
   signed on the screen by the client's representative and by the company; once signed it never changes. The signature is kept with
   the day, the device and the pending items the client agreed to. A critical issue not closed stands in the way: an administrator can
   sign anyway by saying why, and the reason stays on the record. The tab also holds the project's final dossier (dossier.js). The
   project's record (projects.js) draws the pane and wires it; a handover and its forms open through the drawer's trail. */

const hoT = (key, params) => bt(`handover.${key}`, params);
const hoOr = (key, fallback) => btOr(`handover.${key}`, fallback);
const HO_API = '/app/api/building/handovers';
const hoBase = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}`;
const hoOptional = () => `<span class="opt">${escapeHTML(STR.optional)}</span>`;
const HO_KINDS = ['PROVISIONAL', 'DEFINITIVE'];

// The handovers of the project last looked at: undefined until fetched, null when that failed. It survives the record being drawn
// again after a form saved, which fetches it again before it closes, so the record comes back with the change in it.
const hoData = { projectId: null, list: undefined, busy: false };

const hoKindLabel = kind => hoOr(`kind.${kind}`, kind);
const hoStatePill = h => (h.signed ? bldPill(hoT('state.signed'), 'ok') : bldPill(hoT('state.draft'), 'warn'));

/** What a refused request says: the codes handovers have of their own first, then the Building page's. */
function hoErrorText(err, fallback) {
  if (err?.code === 'critical_open') return hoT('err.critical_open', { n: err.detail || '' });
  const own = err?.code ? hoOr(`err.${err.code}`, '') : '';
  return own || buildingErrorText(err, fallback);
}

/** The handovers that came with the project's record: what the tab shows is never older than the record. Left out, they are fetched when the tab is drawn. */
function hoAdopt(projectId, list) {
  Object.assign(hoData, { projectId, list, busy: false });
}

function hoSlot(projectId) {
  if (hoData.projectId !== projectId) Object.assign(hoData, { projectId, list: undefined, busy: false });
  return hoData;
}

/** Fetches the handovers for the record and draws it again; a failure leaves a retry. */
async function hoFetch(projectId) {
  const d = hoSlot(projectId);
  if (d.busy) return;
  d.busy = true;
  let value;
  try {
    value = await api(`${hoBase(projectId)}/handovers`);
  } catch (err) {
    d.busy = false;
    if (err?.message === 'unauthorized') return;
    value = null;
  }
  d.busy = false;
  if (hoData.projectId !== projectId) return;
  d.list = value;
  if (projectRecord?.project.id === projectId) renderProjectRecord();
}

/** Fetches them again after a write, so the record the drawers go back to shows it. A failure leaves it to be fetched when drawn. */
async function hoRefresh(projectId) {
  const list = await api(`${hoBase(projectId)}/handovers`).catch(() => undefined);
  hoSlot(projectId).list = list;
}

// ── The Handover tab ─────────────────────────────────────────────────────────────────────────────

/** What the tab counts: the papers the final dossier still waits for. */
const hoTabCount = r => dzMissingCount(r);

function hoRowHtml(h) {
  const sig = h.signature;
  const pending = sig ? hoT('row.pending', { n: sig.openTotal }) : '—';
  return `<tr class="conversation-row${h.signed ? ' is-paid' : ''}" data-ho-open="${escapeHTML(h.id)}" tabindex="0">
    <td class="name long">${escapeHTML(`${h.number} · ${hoKindLabel(h.kind)}`)}<div class="sub">${escapeHTML([fmtDay(h.date), h.clientRepName].filter(Boolean).join(' · '))}</div></td>
    <td${cellLabel(hoT('th.state'))}><div class="tbl__pills">${hoStatePill(h)}${sig?.override ? bldPill(hoT('row.override'), 'bad') : ''}</div></td>
    <td${cellLabel(hoT('th.pending'))}>${escapeHTML(pending)}</td>
    <td${cellLabel(hoT('th.warranty'))}>${h.warrantyEnds ? escapeHTML(hoT('row.warrantyUntil', { date: fmtDay(h.warrantyEnds) })) : '—'}</td>
  </tr>`;
}

function hoKpis(list, dossier) {
  const signed = list.handovers.filter(h => h.signed).length;
  const critical = list.criticalOpen.length;
  const c = dossier.counts;
  return [
    { label: hoT('kpi.handovers'), value: String(list.handovers.length), sub: hoT('kpi.handoversSub', { signed, drafts: list.handovers.length - signed }) },
    { label: hoT('kpi.critical'), value: String(critical), tone: critical ? 'bad' : '', sub: critical ? hoT('kpi.criticalSub') : hoT('kpi.noneOpen') },
    {
      label: hoT('kpi.dossier'),
      value: c.required ? hoT('kpi.dossierValue', { received: c.requiredReceived, required: c.required }) : '—',
      tone: c.complete ? 'ok' : c.missing ? 'warn' : '',
      sub: c.complete ? hoT('kpi.dossierComplete') : c.missing ? hoT('kpi.dossierMissing', { n: c.missing }) : hoT('kpi.dossierNone'),
    },
  ];
}

/** The record's pane for the Handover tab: the handovers and the final dossier. Both load the first time it is shown. */
function projectHandoverPane(r) {
  const h = hoSlot(r.project.id);
  const d = dzSlot(r.project.id);
  if (h.list === undefined) hoFetch(r.project.id);
  if (d.dossier === undefined) dzFetch(r.project.id);
  if (h.list === undefined || d.dossier === undefined) return ptkLoading();
  if (h.list === null || d.dossier === null) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p>
      <div class="empty__actions"><button class="btn btn--sm" type="button" data-ho-retry>${escapeHTML(hoT('retry'))}</button></div></div></div>`;
  }
  const list = h.list;
  const th = key => `<th>${escapeHTML(hoT(`th.${key}`))}</th>`;
  const panel = bldPanel({
    title: hoT('title'),
    tag: list.handovers.length,
    head: `<tr>${th('handover')}${th('state')}${th('pending')}${th('warranty')}</tr>`,
    rows: list.handovers.map(hoRowHtml).join(''),
    empty: hoT('noHandovers'),
    emptyDesc: hoT('noHandoversDesc'),
  });
  const foot = `<div class="record__pane-foot">
    <button class="btn btn--sm" type="button" data-record-act="paper"><span class="btn__plus">+</span> ${escapeHTML(dzT('add'))}</button>
    <button class="btn btn--sm btn--primary" type="button" data-record-act="handover"><span class="btn__plus">+</span> ${escapeHTML(hoT('add'))}</button>
  </div>`;
  return `<div class="record__stack">${recordKpisHtml(hoKpis(list, d.dossier))}${sgCriticalHtml(list.criticalOpen)}${panel}<p class="hint">${escapeHTML(hoT('hint'))}</p>${dzSectionHtml(r)}${foot}</div>`;
}

/** Wires the Handover pane of a drawn record. */
function wireProjectHandover(body, r) {
  $$('[data-ho-retry]', body).forEach(b => b.addEventListener('click', () => {
    hoSlot(r.project.id).list = undefined;
    dzSlot(r.project.id).dossier = undefined;
    renderProjectRecord();
  }));
  const open = id => openFromProject(() => openHandoverById(id));
  $$('[data-ho-open]', body).forEach(row => {
    row.addEventListener('click', () => open(row.dataset.hoOpen));
    row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) open(row.dataset.hoOpen); });
  });
  $$('[data-sg-issue]', body).forEach(b => b.addEventListener('click', () => openFromProject(() => openIssueDetail(b.dataset.sgIssue))));
  wireProjectDossier(body, r);
}

// ── A handover's form ────────────────────────────────────────────────────────────────────────────

/** One line per entry, as a textarea holds them. */
const hoLines = text => text.split('\n').map(line => line.trim()).filter(Boolean);

/** The form that writes a draft handover of [project], or edits [handover]. A handover just made opens, to be signed. */
function openHandoverForm(project, handover = null) {
  const h = handover || {};
  const f = (key, params) => hoT(`form.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="ho-kind">${escapeHTML(f('kind'))}</label>
        <select class="sel" id="ho-kind">${HO_KINDS.map(k => `<option value="${k}"${k === (h.kind || 'PROVISIONAL') ? ' selected' : ''}>${escapeHTML(hoKindLabel(k))}</option>`).join('')}</select></div>
      <div class="form__row"><label class="lbl" for="ho-date">${escapeHTML(f('date'))} <span class="req">●</span></label>
        <input class="inp inp--mono" id="ho-date" type="date" required value="${escapeHTML(h.date || todayKey())}" /></div>
      <div class="form__row"><label class="lbl" for="ho-client">${escapeHTML(f('clientRepName'))} ${hoOptional()}</label>
        <input class="inp" id="ho-client" maxlength="160" value="${escapeHTML(handover ? h.clientRepName || '' : project.clientName || '')}" /></div>
      <div class="form__row"><label class="lbl" for="ho-role">${escapeHTML(f('clientRepRole'))} ${hoOptional()}</label>
        <input class="inp" id="ho-role" maxlength="160" value="${escapeHTML(h.clientRepRole || '')}" placeholder="${escapeHTML(f('clientRepRolePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="ho-company">${escapeHTML(f('companyRepName'))} ${hoOptional()}</label>
        <input class="inp" id="ho-company" maxlength="160" value="${escapeHTML(h.companyRepName || '')}" /></div>
      <div class="form__row"><label class="lbl" for="ho-warranty">${escapeHTML(f('warranty'))} ${hoOptional()}</label>
        <input class="inp inp--mono" id="ho-warranty" type="number" inputmode="numeric" min="0" max="600" step="1" value="${h.warrantyMonths || ''}" /></div>
      <div class="form__row form__row--full"><p class="hint">${escapeHTML(f('warrantyHint'))}</p></div>
      <div class="form__row form__row--full"><label class="lbl" for="ho-reservations">${escapeHTML(f('reservations'))} ${hoOptional()}</label>
        <textarea class="txt" id="ho-reservations" rows="4">${escapeHTML((h.reservations || []).join('\n'))}</textarea>
        <p class="hint">${escapeHTML(f('reservationsHint'))}</p></div>
      <div class="form__row form__row--full"><label class="lbl" for="ho-delivered">${escapeHTML(f('delivered'))} ${hoOptional()}</label>
        <textarea class="txt" id="ho-delivered" rows="4">${escapeHTML((h.delivered || []).join('\n'))}</textarea>
        <p class="hint">${escapeHTML(f('deliveredHint'))}</p></div>
      <div class="form__row form__row--full"><label class="lbl" for="ho-notes">${escapeHTML(f('notes'))} ${hoOptional()}</label>
        <textarea class="txt" id="ho-notes" maxlength="4000">${escapeHTML(h.notes || '')}</textarea></div>
    </div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const months = $('#ho-warranty', form).value.trim();
    const payload = {
      kind: $('#ho-kind', form).value,
      date: $('#ho-date', form).value,
      clientRepName: $('#ho-client', form).value.trim(),
      clientRepRole: $('#ho-role', form).value.trim(),
      companyRepName: $('#ho-company', form).value.trim(),
      warrantyMonths: months ? Number(months) : 0,
      reservations: hoLines($('#ho-reservations', form).value),
      delivered: hoLines($('#ho-delivered', form).value),
      notes: $('#ho-notes', form).value.trim(),
    };
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = await api(handover ? `${HO_API}/${encodeURIComponent(h.id)}` : `${hoBase(project.id)}/handovers`, { method: handover ? 'PATCH' : 'POST', body: JSON.stringify(payload) });
      await hoRefresh(project.id);
      toast(handover ? hoT('saved') : hoT('created', { number: saved.number }));
      if (handover) closeDrawer();
      else openHandoverDetail(saved);
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(hoErrorText(err, BLD.saveFailed));
    }
  });
  openDrawer(handover ? f('editTitle', { number: h.number }) : f('newTitle'), form, true, { eyebrow: projectLabel(project) });
}

// ── A handover ───────────────────────────────────────────────────────────────────────────────────

/** A handover by id: the activity log and the record's own trail open it from where they only know the id. */
async function openHandoverById(id) {
  let detail;
  try { detail = await api(`${HO_API}/${encodeURIComponent(id)}`); } catch { return toast(STR.loadFailed); }
  openHandoverDetail(detail);
}

// A signature picture as a blob URL, kept for the visit: a signed one never changes.
const hoSignatureUrls = new Map();

/** Fills every signature picture under [root] once it arrives: they are the team's only, so they come with the session's token. */
function hoHydrateSignatures(root) {
  $$('img[data-ho-sig]:not([src])', root).forEach(img => {
    const path = img.dataset.hoSig;
    if (!hoSignatureUrls.has(path)) hoSignatureUrls.set(path, apiBlob(path).then(blob => URL.createObjectURL(blob)));
    hoSignatureUrls.get(path).then(src => { img.src = src; }).catch(() => { hoSignatureUrls.delete(path); });
  });
}

/** The pending items a signed handover agreed to, as they were the moment it was signed. */
function hoPendingPanel(sig) {
  if (!sig.openTotal) return `<p class="hint">${escapeHTML(hoT('detail.noPending'))}</p>`;
  const th = text => `<th>${escapeHTML(text)}</th>`;
  const rows = sig.openItems.map(i => `<tr>
    <td class="name long">${escapeHTML(i.title)}<div class="sub">${escapeHTML([i.number, i.location].filter(Boolean).join(' · '))}</div></td>
    <td${cellLabel(BLD.thPriority)}><div class="tbl__pills">${issuePriorityPill(i.priority)}${i.critical ? bldPill(sgT('critical'), 'bad') : ''}</div></td>
    <td${cellLabel(hoT('detail.due'))}>${i.dueDate ? escapeHTML(fmtDay(i.dueDate)) : '—'}</td>
    <td${cellLabel(BLD.thStatus)}><div class="tbl__pills">${issueStatusPill(i.status, false)}</div></td>
  </tr>`).join('');
  const more = sig.openTotal > sig.openItems.length ? `<p class="hint">${escapeHTML(hoT('detail.morePending', { n: sig.openTotal - sig.openItems.length }))}</p>` : '';
  return `${bldPanel({
    title: hoT('detail.pendingTitle'),
    tag: sig.openTotal,
    head: `<tr>${th(hoT('detail.item'))}${th(BLD.thPriority)}${th(hoT('detail.due'))}${th(BLD.thStatus)}</tr>`,
    rows,
  })}${more}`;
}

/** Who signed, when and from where, with the pictures they drew. */
function hoSignaturePanel(h) {
  const sig = h.signature;
  const picture = (who, name) => `<figure class="sigview__fig">
    <img class="sigview__img" data-ho-sig="${escapeHTML(`${HO_API}/${encodeURIComponent(h.id)}/signature/${who}`)}" alt="${escapeHTML(hoT(`detail.${who}Alt`, { name }))}" />
    <figcaption class="sigview__name">${escapeHTML(name)}<span class="sigview__role">${escapeHTML(hoT(`detail.${who}Role`))}</span></figcaption></figure>`;
  const company = sig.hasCompanySignature
    ? picture('company', sig.companyName)
    : `<figure class="sigview__fig"><div class="sigview__paper">${escapeHTML(hoT('detail.onPaper'))}</div><figcaption class="sigview__name">${escapeHTML(sig.companyName)}<span class="sigview__role">${escapeHTML(hoT('detail.companyRole'))}</span></figcaption></figure>`;
  const override = sig.override
    ? `<div class="notice notice--warn"><div class="notice__text"><strong>${escapeHTML(hoT('detail.overrideTitle'))}</strong>
        <span>${escapeHTML(hoT('detail.overrideText', { n: sig.override.count, by: sig.override.by }))}</span><span>${escapeHTML(sig.override.reason)}</span></div></div>`
    : '';
  return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(hoT('detail.signatureTitle'))}</h2></header><div class="panel__body">
    ${override}
    <div class="sigview">${picture('client', sig.clientName)}${company}</div>
    <p class="hint">${escapeHTML(hoT('detail.signedLine', { when: fmtDate(sig.at), by: sig.signedBy }))}</p>
    ${sig.ip || sig.device ? `<p class="hint">${escapeHTML(hoT('detail.proofLine', { device: sig.device || '—', ip: sig.ip || '—' }))}</p>` : ''}
    <p class="hint">${escapeHTML(hoT('notQualified'))}</p></div></section>`;
}

/** A handover's record: its facts, reservations and what is delivered, then either what to do to sign it or how it was signed. */
function openHandoverDetail(first) {
  let detail = first;
  const here = () => ({ key: `handover:${detail.id}`, label: detail.number, open: () => openHandoverById(detail.id) });
  const body = document.createElement('div');
  body.className = 'record';

  const draw = () => {
    const h = detail;
    const sig = h.signature;
    const project = { id: h.projectId, number: h.projectNumber, name: h.projectName };
    const criticalPending = sig ? sig.openItems.filter(i => i.critical).length : 0;
    const kpis = [
      { label: hoT('detail.reservationsKpi'), value: String(h.reservations.length), sub: h.reservations.length ? hoT('detail.reservationsSub') : hoT('detail.noReservationsSub') },
      {
        label: hoT('detail.pendingKpi'),
        value: sig ? String(sig.openTotal) : '—',
        tone: criticalPending ? 'bad' : '',
        sub: sig ? (criticalPending ? hoT('detail.pendingCritical', { n: criticalPending }) : hoT('detail.pendingAgreed')) : hoT('detail.pendingAtSigning'),
      },
      {
        label: hoT('detail.warrantyKpi'),
        value: h.warrantyEnds ? fmtDay(h.warrantyEnds) : '—',
        sub: h.warrantyMonths ? hoT('detail.warrantyMonths', { n: h.warrantyMonths }) : hoT('detail.noWarranty'),
      },
    ];
    body.innerHTML = `
      ${recordKpisHtml(kpis)}
      ${recordFieldsHtml([
        [hoT('form.kind'), `${escapeHTML(hoKindLabel(h.kind))} ${hoStatePill(h)}`],
        [hoT('form.date'), escapeHTML(fmtDay(h.date))],
        h.clientRepName ? [hoT('form.clientRepName'), escapeHTML([h.clientRepName, h.clientRepRole].filter(Boolean).join(', '))] : null,
        h.companyRepName ? [hoT('form.companyRepName'), escapeHTML(h.companyRepName)] : null,
        [BLD.project, escapeHTML(projectLabel(project))],
        [STR.detailCreated, escapeHTML(`${fmtDay(h.createdAt)} · ${h.createdBy}`)],
      ])}
      ${textPanel(hoT('detail.reservations'), h.reservations.join('\n') || hoT('detail.noReservations'))}
      ${textPanel(hoT('detail.delivered'), h.delivered.join('\n') || hoT('detail.noDelivered'))}
      ${textPanel(hoT('form.notes'), h.notes)}
      ${sig ? hoSignaturePanel(h) + hoPendingPanel(sig) : `<p class="hint">${escapeHTML(hoT('detail.draftHint'))}</p>`}
      ${docFootHtml(`
        ${h.signed ? '' : `<button class="btn btn--sm btn--ghost" type="button" data-ho-delete>${escapeHTML(BLD.delete)}</button>
          <button class="btn btn--sm btn--ghost" type="button" data-ho-edit>${escapeHTML(BLD.edit)}</button>`}
        ${pdfUrlButton(`${HO_API}/${encodeURIComponent(h.id)}/pdf`, hoT('detail.pdf'))}
        ${h.signed ? '' : `<button class="btn btn--sm btn--primary" type="button" data-ho-sign>${escapeHTML(hoT('detail.sign'))}</button>`}`)}`;
    wire(h, project);
  };

  const wire = (h, project) => {
    wirePdfButtons(body);
    hoHydrateSignatures(body);
    $('[data-ho-edit]', body)?.addEventListener('click', () => openFrom(here(), () => openHandoverForm(project, h)));
    $('[data-ho-sign]', body)?.addEventListener('click', () => openFrom(here(), () => openHandoverSign(h)));
    $('[data-ho-delete]', body)?.addEventListener('click', async () => {
      if (!await confirmDialog({ title: hoT('delete.title', { number: h.number }), body: hoT('delete.body'), okLabel: BLD.delete })) return;
      try {
        await api(`${HO_API}/${encodeURIComponent(h.id)}`, { method: 'DELETE' });
        await hoRefresh(h.projectId);
        toast(hoT('deleted'));
        closeDrawer();
        refreshBuildingPage();
      } catch (err) { toast(hoErrorText(err, BLD.saveFailed)); }
    });
  };

  draw();
  openDrawer(`${first.number} · ${hoKindLabel(first.kind)}`, body, true, { page: true, eyebrow: projectLabel({ number: first.projectNumber, name: first.projectName }) });
}

// ── The signature pad ────────────────────────────────────────────────────────────────────────────

/**
 * A pad to draw a signature on with a finger, a pen or the mouse, in [host]. Its picture is a PNG of the strokes on a transparent
 * ground (what the server keeps and prints on white paper), in the colour of `--sigpad-ink`. [label] says whose it is for a screen
 * reader. Resizing the window redraws the strokes to the new width. Returns `{ isEmpty, toPng, clear }`.
 */
function hoSigPad(host, label) {
  host.innerHTML = `<div class="sigpad"><canvas class="sigpad__canvas" role="img" aria-label="${escapeHTML(label)}"></canvas>
    <div class="sigpad__bar"><span class="sigpad__hint">${escapeHTML(hoT('sign.padHint'))}</span>
      <button class="btn btn--sm btn--ghost" type="button" data-sig-clear>${escapeHTML(hoT('sign.clear'))}</button></div></div>`;
  const canvas = $('canvas', host);
  const ctx = canvas.getContext('2d');
  let strokes = [];
  let current = null;
  let width = 0;
  let height = 0;
  let ratio = 1;

  const paint = () => {
    ctx.setTransform(ratio, 0, 0, ratio, 0, 0);
    ctx.clearRect(0, 0, width, height);
    const ink = getComputedStyle(canvas).color;
    ctx.strokeStyle = ink;
    ctx.fillStyle = ink;
    ctx.lineWidth = 2.4;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    for (const stroke of strokes) {
      if (stroke.length === 1) {
        ctx.beginPath();
        ctx.arc(stroke[0].x, stroke[0].y, 1.4, 0, Math.PI * 2);
        ctx.fill();
        continue;
      }
      ctx.beginPath();
      ctx.moveTo(stroke[0].x, stroke[0].y);
      for (let i = 1; i < stroke.length - 1; i++) {
        ctx.quadraticCurveTo(stroke[i].x, stroke[i].y, (stroke[i].x + stroke[i + 1].x) / 2, (stroke[i].y + stroke[i + 1].y) / 2);
      }
      const last = stroke[stroke.length - 1];
      ctx.lineTo(last.x, last.y);
      ctx.stroke();
    }
  };

  // The picture is at most twice the size it shows (the server takes up to 2000 × 1000 pixels), and the strokes keep their place when the width changes.
  const fit = () => {
    const rect = canvas.getBoundingClientRect();
    const w = Math.round(rect.width);
    const h = Math.round(rect.height);
    if (!w || !h) return;
    if (width && w !== width) strokes = strokes.map(stroke => stroke.map(p => ({ x: (p.x * w) / width, y: p.y })));
    width = w;
    height = h;
    ratio = Math.min(window.devicePixelRatio || 1, 2, 1800 / w);
    canvas.width = Math.round(w * ratio);
    canvas.height = Math.round(h * ratio);
    paint();
  };
  if (window.ResizeObserver) new ResizeObserver(fit).observe(canvas);
  else window.addEventListener('resize', fit);
  fit();

  const at = e => {
    const rect = canvas.getBoundingClientRect();
    return { x: e.clientX - rect.left, y: e.clientY - rect.top };
  };
  canvas.addEventListener('pointerdown', e => {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    e.preventDefault();
    try { canvas.setPointerCapture(e.pointerId); } catch { /* the pointer is gone already: the stroke is drawn all the same */ }
    current = [at(e)];
    strokes.push(current);
    paint();
  });
  canvas.addEventListener('pointermove', e => {
    if (!current) return;
    e.preventDefault();
    current.push(at(e));
    paint();
  });
  const lift = () => { current = null; };
  canvas.addEventListener('pointerup', lift);
  canvas.addEventListener('pointercancel', lift);
  $('[data-sig-clear]', host).addEventListener('click', () => { strokes = []; current = null; paint(); });

  // A dot or a scratch is no signature: it takes some length of line.
  const length = () => strokes.reduce((sum, s) => sum + s.slice(1).reduce((n, p, i) => n + Math.hypot(p.x - s[i].x, p.y - s[i].y), 0), 0);
  return {
    isEmpty: () => length() < 24,
    toPng: () => canvas.toDataURL('image/png'),
    reveal: () => host.scrollIntoView({ block: 'center', behavior: 'smooth' }),
  };
}

// ── Signing ──────────────────────────────────────────────────────────────────────────────────────

/** The form that signs a draft handover on the screen: both names, both pictures, and what stands in the way when critical items are open. */
async function openHandoverSign(handover) {
  let list;
  try { list = await api(`${hoBase(handover.projectId)}/handovers`); } catch { return toast(STR.loadFailed); }
  const critical = list.criticalOpen;
  const blocked = critical.length > 0 && !list.canOverride;
  const project = { id: handover.projectId, number: handover.projectNumber, name: handover.projectName };
  const openIssues = projectRecord?.project.id === project.id ? projectRecord.issues.filter(i => i.status !== 'CLOSED') : null;
  const s = (key, params) => hoT(`sign.${key}`, params);
  const required = ' <span class="req">●</span>';
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(s('intro'))}</p>
    ${critical.length ? `<div class="notice notice--warn" role="alert"><div class="notice__text">
        <strong>${escapeHTML(s(blocked ? 'blockedTitle' : 'overrideTitle'))}</strong><span>${escapeHTML(s(blocked ? 'blockedBody' : 'overrideBody'))}</span>
        <ul class="notice__list">${critical.map(i => `<li>${escapeHTML([i.number, i.title].join(' · '))}</li>`).join('')}</ul></div></div>` : ''}
    ${critical.length && !blocked ? `<div class="form__row"><label class="lbl" for="ho-reason">${escapeHTML(s('reason'))}${required}</label>
        <textarea class="txt" id="ho-reason" maxlength="1000" placeholder="${escapeHTML(s('reasonPh'))}"></textarea></div>` : ''}
    ${openIssues ? `<p class="hint">${escapeHTML(s('pending', { n: openIssues.length }))}</p>` : ''}
    <div class="form__row"><label class="lbl" for="ho-client-name">${escapeHTML(s('clientName'))}${required}</label>
      <input class="inp" id="ho-client-name" maxlength="160" required value="${escapeHTML(handover.clientRepName || '')}" /></div>
    <div class="form__row"><span class="lbl">${escapeHTML(s('clientSignature'))}${required}</span><div data-ho-pad="client"></div></div>
    <div class="form__row"><label class="lbl" for="ho-company-name">${escapeHTML(s('companyName'))}${required}</label>
      <input class="inp" id="ho-company-name" maxlength="160" required value="${escapeHTML(handover.companyRepName || '')}" /></div>
    <div class="form__row"><span class="lbl">${escapeHTML(s('companySignature'))} ${hoOptional()}</span><div data-ho-pad="company"></div>
      <p class="hint">${escapeHTML(s('companyHint'))}</p></div>
    <p class="hint">${escapeHTML(hoT('notQualified'))}</p>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit"${blocked ? ' disabled' : ''}>${escapeHTML(s('submit'))}</button>
    </div>`;
  bindDrawerClose(form);
  openDrawer(s('title', { number: handover.number }), form, true, { eyebrow: projectLabel(project) });
  const clientPad = hoSigPad($('[data-ho-pad=client]', form), s('padLabel', { who: s('clientSignature') }));
  const companyPad = hoSigPad($('[data-ho-pad=company]', form), s('padLabel', { who: s('companySignature') }));
  $('#ho-client-name', form).focus();

  form.addEventListener('submit', async e => {
    e.preventDefault();
    const clientName = $('#ho-client-name', form).value.trim();
    const companyName = $('#ho-company-name', form).value.trim();
    const reason = $('#ho-reason', form)?.value.trim() || '';
    // Says what is missing and takes the person to it: the pads and the reason can be out of sight.
    const refuse = (code, show) => { toast(hoErrorText({ code }, BLD.saveFailed)); show(); };
    if (!clientName) return refuse('client_name_required', () => $('#ho-client-name', form).focus());
    if (clientPad.isEmpty()) return refuse('signature_required', () => clientPad.reveal());
    if (!companyName) return refuse('company_name_required', () => $('#ho-company-name', form).focus());
    if (critical.length && !reason) return refuse('reason_required', () => $('#ho-reason', form).focus());
    if (!await confirmDialog({ title: s('confirmTitle', { number: handover.number }), body: s('confirmBody'), okLabel: s('confirmOk'), danger: false })) return;
    const payload = { clientName, clientSignature: clientPad.toPng(), companyName };
    if (!companyPad.isEmpty()) payload.companySignature = companyPad.toPng();
    if (reason) payload.overrideReason = reason;
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(`${HO_API}/${encodeURIComponent(handover.id)}/sign`, { method: 'POST', body: JSON.stringify(payload) });
      await hoRefresh(project.id);
      toast(s('done', { number: handover.number }));
      closeDrawer();
      refreshBuildingPage();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(hoErrorText(err, BLD.saveFailed));
    }
  });
}
