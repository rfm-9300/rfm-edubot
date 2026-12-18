/* A project's purchasing (/app → Projects → a project → Purchasing): what the job has to buy, split into packages; the
   suppliers asked for a price and what each answered, set side by side; the award, with the company's approval limit
   and its rule about expired papers; and the orders an award issues, with the deliveries and invoices set against what
   was ordered. The server numbers everything, issues the orders, adds up what arrived and was invoiced and says what
   doesn't agree; this page asks the questions and shows the answers. The project's record (projects.js) draws the pane
   and wires it; a package, an order and their forms open through the drawer's trail. */

const prcT = (key, params) => bt(`procurement.${key}`, params);
const prcOr = (key, fallback) => btOr(`procurement.${key}`, fallback);
const prcBase = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}/purchasing`;
const PRC_API = '/app/api/building/purchasing';
const prcUrl = (kind, id, tail = '') => `${PRC_API}/${kind}/${encodeURIComponent(id)}${tail}`;
const prcOptional = () => `<span class="opt">${escapeHTML(STR.optional)}</span>`;
const PRC_REQ = ' <span class="req">●</span>';
const prcEur = cents => fmtEUR((Number(cents) || 0) / 100);
const PRC_KINDS = ['PURCHASE', 'SUBCONTRACT'];
const PRC_STAGES = ['ORDERED', 'DRAWINGS', 'MEASURES_CHECK', 'MANUFACTURING', 'DISPATCHED'];
const PRC_PACKAGE_TONES = { TO_CONSULT: '', CONSULTING: 'info', OFFERS_IN: 'accent', IN_APPROVAL: 'warn', AWARDED: 'ok', CLOSED: '' };
const PRC_ORDER_TONES = {
  ORDERED: 'info', DRAWINGS: 'info', MEASURES_CHECK: 'info', MANUFACTURING: 'info', DISPATCHED: 'accent',
  PART_DELIVERED: 'warn', DELIVERED: 'ok', INSTALLED: 'ok', CLOSED: '', CANCELLED: '',
};
const PRC_FLAG_TONES = { matched: 'ok', to_invoice: 'warn', invoice_over_delivered: 'bad', invoice_over_order: 'bad' };

// The overview of the project last looked at: undefined until fetched, null when that failed. It survives the record being
// drawn again after a form saved, which fetches it again before it closes, so the record comes back with the change in it.
const prcData = { projectId: null, overview: undefined, busy: false };

const prcPackageStatusLabel = status => prcOr(`status.${status}`, status);
const prcPackageStatusPill = status => bldPill(prcPackageStatusLabel(status), PRC_PACKAGE_TONES[status]);
const prcKindLabel = kind => prcOr(`kind.${kind}`, kind);
const prcOrderStateLabel = state => prcOr(`state.${state}`, state);
const prcOrderStatePill = state => bldPill(prcOrderStateLabel(state), PRC_ORDER_TONES[state]);
const prcFlagPill = flag => bldPill(prcOr(`flag.${flag}`, flag), PRC_FLAG_TONES[flag]);
const prcQty = (quantity, unit) => `${fmtQty(quantity)}${unit ? ` ${unit}` : ''}`;

/** What a refused request says: the codes purchasing has of its own first, then the Building page's. [names] turns the ids a refusal names into words. */
function prcErrorText(err, fallback, names = {}) {
  const code = err?.code || '';
  const detail = String(err?.detail || '').split(',').filter(Boolean).map(id => names[id] || id).join(', ');
  const own = code ? prcOr(`err.${code}`, '') : '';
  return own ? own.replace('{detail}', detail) : buildingErrorText(err, fallback);
}

/** Opens a drawer at its top: the drawer keeps the scroll of the one it replaces, and a long record opened from a scrolled one would start part-way down. */
function prcDrawer(title, body, wide, opts) {
  const gen = openDrawer(title, body, wide, opts);
  const scroller = $('#drawer-body');
  if (scroller) scroller.scrollTop = 0;
  return gen;
}

function prcSlot(projectId) {
  if (prcData.projectId !== projectId) Object.assign(prcData, { projectId, overview: undefined, busy: false });
  return prcData;
}

/** What the tab counts: the packages still waiting for a decision, once the overview is known. */
const prcOpenCount = r => {
  const totals = prcData.projectId === r.project.id ? prcData.overview?.totals : null;
  return totals ? totals.toAward + totals.inApproval : 0;
};

/** Fetches the overview for the record and draws it again; a failure leaves a retry. */
async function prcFetch(projectId) {
  const d = prcSlot(projectId);
  if (d.busy) return;
  d.busy = true;
  let value;
  try {
    value = await api(prcBase(projectId));
  } catch (err) {
    d.busy = false;
    if (err?.message === 'unauthorized') return;
    value = null;
  }
  d.busy = false;
  if (prcData.projectId !== projectId) return;
  d.overview = value;
  if (projectRecord?.project.id === projectId) renderProjectRecord();
}

/** Fetches the overview again after a write, so the record the drawers go back to shows it. A failure leaves it to be fetched when drawn. */
async function prcRefresh(projectId) {
  const overview = await api(prcBase(projectId)).catch(() => undefined);
  prcSlot(projectId).overview = overview;
}

/** The overview of [projectId], from what is known or fetched now. */
async function prcOverview(projectId) {
  const d = prcSlot(projectId);
  if (!d.overview) d.overview = await api(prcBase(projectId));
  return d.overview;
}

// ── The Purchasing tab ───────────────────────────────────────────────────────────────────────────

function prcKpis(o) {
  const c = o.coverage;
  const t = o.totals;
  return [
    {
      label: prcT('kpi.coverage'), value: c.lines ? `${Math.round(c.pct)}%` : '—',
      sub: c.lines ? prcT('kpi.coverageSub', { done: c.coveredLines, total: c.lines }) : prcT('kpi.noContract'),
    },
    {
      label: prcT('kpi.toAward'), value: String(t.toAward + t.inApproval), tone: t.inApproval || t.deadlines ? 'warn' : '',
      sub: [t.inApproval ? prcT('kpi.toAwardApproval', { n: t.inApproval }) : '', t.deadlines ? prcT('kpi.toAwardDue', { n: t.deadlines }) : ''].filter(Boolean).join(' · ') || prcT('kpi.toAwardSub'),
    },
    { label: prcT('kpi.ordered'), value: prcEur(t.orderedCents), sub: prcT('kpi.orderedSub', { delivered: prcEur(t.deliveredCents) }) },
    {
      label: prcT('kpi.late'), value: String(t.lateOrders), tone: t.lateOrders ? 'bad' : '',
      sub: t.lateOrders ? prcT('kpi.lateSub') : prcT('kpi.noneLate'),
    },
  ];
}

/** The pill that says a package is close to the day the plan needs it awarded by, or past it; nothing for one in time, awarded or without a day. */
function prcTimingPill(timing, days) {
  if (timing === 'NEAR') return bldPill(prcT('row.awardIn', { n: days }), 'warn');
  if (timing === 'OVERDUE') return bldPill(prcT('row.awardLate'), 'bad');
  return '';
}

/** What the plan says of a package in words: the activity it supplies and, while unawarded, the day its award is due. */
function prcPlanText(activity, awardBy, timing) {
  if (!activity) return '';
  const date = awardBy ? fmtDay(awardBy) : '';
  let when = '';
  if (timing === 'OVERDUE') when = date ? prcT('row.awardWas', { date }) : prcT('row.workBegun');
  else if (timing === 'OK' || timing === 'NEAR') when = prcT('row.awardBy', { date });
  return [prcT('row.supplies', { activity }), when].filter(Boolean).join(' · ');
}

/** The "Award by" field of a package's record: the day with where it stands, or why the plan has none. */
function prcAwardByHtml(pack) {
  if (pack.awardTiming === 'DONE') return pack.awardBy ? escapeHTML(fmtDay(pack.awardBy)) : '<span class="muted">—</span>';
  if (!pack.awardBy) return `<span class="muted">${escapeHTML(prcT(pack.awardTiming === 'OVERDUE' ? 'row.workBegun' : 'noLead'))}</span>`;
  const pill = prcTimingPill(pack.awardTiming, pack.awardDays);
  return `${escapeHTML(fmtDay(pack.awardBy))}${pill ? ` ${pill}` : ''}`;
}

/** The plan changed, so what the Purchasing tab says of award days is out of date: fetch it again, keeping what is shown until it arrives. */
function prcPlanChanged(projectId) {
  if (prcData.projectId === projectId && prcData.overview) prcRefresh(projectId);
}

function prcPackageRowHtml(p) {
  const sub = [p.number, prcKindLabel(p.kind), p.needBy ? prcT('row.needBy', { date: fmtDay(p.needBy) }) : ''].filter(Boolean).join(' · ');
  const plan = prcPlanText(p.activity, p.awardBy, p.awardTiming);
  const offers = p.asked ? prcT('row.offers', { done: p.offers, total: p.asked }) : prcT('row.noRequests');
  const awarded = p.awardCents != null;
  const shown = awarded ? p.awardCents : p.budgetCents;
  return `<tr class="conversation-row${p.awardTiming === 'OVERDUE' ? ' is-overdue' : ''}" data-prc-package="${escapeHTML(p.id)}" tabindex="0">
    <td class="name long">${escapeHTML(p.name)}<div class="sub">${escapeHTML(sub)}</div>${plan ? `<div class="sub">${escapeHTML(plan)}</div>` : ''}</td>
    <td${cellLabel(prcT('th.status'))}><div class="tbl__pills">${prcPackageStatusPill(p.status)}${prcTimingPill(p.awardTiming, p.awardDays)}</div></td>
    <td${cellLabel(prcT('th.offers'))}>${escapeHTML(offers)}<div class="sub">${escapeHTML(prcT('row.items', { n: p.items }))}</div></td>
    <td class="num nowrap"${cellLabel(prcT('th.value'))}>${shown ? `${prcEur(shown)}<div class="sub">${escapeHTML(prcT(awarded ? 'row.awarded' : 'row.budget'))}</div>` : '—'}</td>
  </tr>`;
}

/** The pills of an order: stacked in a table cell (`.tbl__pills`), side by side (`.pill-group`) in a record's field. */
const prcOrderPills = o => [
  prcOrderStatePill(o.state),
  o.late ? bldPill(prcT('late'), 'bad') : '',
  ...(o.status === 'CANCELLED' ? [] : o.flags.map(prcFlagPill)),
].join('');

function prcOrderRowHtml(o) {
  const sub = [o.packageNumber, o.packageName].filter(Boolean).join(' · ');
  return `<tr class="conversation-row${o.late ? ' is-overdue' : ''}" data-prc-order="${escapeHTML(o.id)}" tabindex="0">
    <td class="name long">${escapeHTML(`${o.number} · ${o.supplierName}`)}<div class="sub">${escapeHTML(sub)}</div></td>
    <td${cellLabel(prcT('th.status'))}><div class="tbl__pills">${prcOrderPills(o)}</div></td>
    <td class="num"${cellLabel(prcT('th.amount'))}>${prcEur(o.totalCents)}<div class="sub">${escapeHTML(prcT('row.arrived', { delivered: prcEur(o.deliveredCents), invoiced: prcEur(o.invoicedCents) }))}</div></td>
    <td class="nowrap"${cellLabel(prcT('th.expected'))}>${o.expectedOn ? escapeHTML(fmtDay(o.expectedOn)) : '<span class="muted">—</span>'}</td>
  </tr>`;
}

/** The contract's lines no package buys yet, with the way to make a package of them. */
function prcCoverageHtml(o) {
  const c = o.coverage;
  if (!c.uncovered.length) return c.lines ? `<p class="hint">${escapeHTML(prcT('covered'))}</p>` : '';
  const rows = c.uncovered.map(l => `<li>${escapeHTML(`${l.description} · ${prcQty(l.quantity, l.unit)}`)} · ${prcEur(l.totalCents)}</li>`).join('');
  return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(prcT('uncovered'))} <span class="tag">${c.uncovered.length}</span></h2>
    <div class="panel__tools"><button class="btn btn--sm btn--ghost" type="button" data-record-act="from-contract">${escapeHTML(prcT('fromContract'))}</button></div></header>
    <div class="panel__body"><ul class="plain-list">${rows}</ul><p class="hint">${escapeHTML(prcT('uncoveredHint'))}</p></div></section>`;
}

/** The company's rules for buying, in a sentence. */
function prcRulesHint(o) {
  const limit = o.settings.approvalLimitCents;
  const parts = [limit != null ? prcT('rules.limit', { limit: prcEur(limit) }) : prcT('rules.noLimit')];
  if (o.settings.blockExpiredDocuments) parts.push(prcT('rules.blocking'));
  return `<p class="hint">${escapeHTML(parts.join(' '))}</p>`;
}

/** The record's pane for the Purchasing tab: loads the overview the first time it is shown. */
function projectPurchasingPane(r) {
  const d = prcSlot(r.project.id);
  if (d.overview === undefined) {
    prcFetch(r.project.id);
    return ptkLoading();
  }
  if (d.overview === null) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(STR.loadFailed)}</p>
      <div class="empty__actions"><button class="btn btn--sm" type="button" data-prc-retry>${escapeHTML(prcT('retry'))}</button></div></div></div>`;
  }
  const o = d.overview;
  const fromContract = o.coverage.uncovered.length ? `<button class="btn btn--sm" type="button" data-record-act="from-contract">${escapeHTML(prcT('fromContract'))}</button>` : '';
  if (!o.packages.length) {
    return `<div class="panel"><div class="empty"><p class="empty__title">${escapeHTML(prcT('empty'))}</p><p class="empty__desc">${escapeHTML(prcT('emptyDesc'))}</p>
      <div class="empty__actions"><button class="btn btn--sm btn--primary" type="button" data-record-act="package"><span class="btn__plus">+</span> ${escapeHTML(prcT('add'))}</button>${fromContract}</div></div></div>`;
  }
  const th = key => `<th>${escapeHTML(prcT(`th.${key}`))}</th>`;
  const rules = o.admin ? `<button class="btn btn--sm btn--ghost" type="button" data-record-act="purchasing-rules">${escapeHTML(prcT('rules.edit'))}</button>` : '';
  const packages = bldPanel({
    title: prcT('packages'), tag: o.packages.length, tools: rules,
    head: `<tr>${th('package')}${th('status')}${th('offers')}${th('value')}</tr>`,
    rows: o.packages.map(prcPackageRowHtml).join(''),
  });
  const orders = o.orders.length
    ? bldPanel({
      title: prcT('orders'), tag: o.orders.length,
      head: `<tr>${th('order')}${th('status')}${th('amount')}${th('expected')}</tr>`,
      rows: o.orders.map(prcOrderRowHtml).join(''),
    })
    : '';
  return `<div class="record__stack">${recordKpisHtml(prcKpis(o))}${packages}${orders}${prcCoverageHtml(o)}${prcRulesHint(o)}
    <div class="record__pane-foot">${fromContract}<button class="btn btn--sm btn--primary" type="button" data-record-act="package"><span class="btn__plus">+</span> ${escapeHTML(prcT('add'))}</button></div></div>`;
}

/** Wires the Purchasing pane of a drawn record. */
function wireProjectPurchasing(body, r) {
  $$('[data-prc-retry]', body).forEach(b => b.addEventListener('click', () => { prcSlot(r.project.id).overview = undefined; renderProjectRecord(); }));
  const rows = (selector, attr, open) => $$(selector, body).forEach(row => {
    row.addEventListener('click', () => openFromProject(() => open(row.dataset[attr])));
    row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) openFromProject(() => open(row.dataset[attr])); });
  });
  rows('[data-prc-package]', 'prcPackage', openPackageById);
  rows('[data-prc-order]', 'prcOrder', openOrderById);
}

// ── The items of a package (a form's editor) ─────────────────────────────────────────────────────

/** An item as a line of a form: its words, the quantity, the unit, what it is budgeted at, remove. */
function prcItemRowHtml(item = {}) {
  const label = key => escapeHTML(prcT(`form.${key}`));
  return `<div class="list-editor__row list-editor__row--item" data-row${item.id ? ` data-id="${escapeHTML(item.id)}"` : ''}>
    <input class="inp" data-row-text maxlength="300" value="${escapeHTML(item.description || '')}" placeholder="${label('itemPh')}" aria-label="${label('item')}" />
    <input class="inp inp--mono inp--right" data-row-qty type="number" min="0" step="any" value="${item.quantity ?? ''}" placeholder="0" aria-label="${label('qty')}" />
    <input class="inp" data-row-unit maxlength="20" value="${escapeHTML(item.unit || '')}" placeholder="${label('unit')}" aria-label="${label('unit')}" />
    <input class="inp inp--mono inp--right" data-row-budget type="number" min="0" step="0.01" value="${item.budgetUnitCents != null ? item.budgetUnitCents / 100 : ''}" placeholder="${label('budgetPh')}" aria-label="${label('budget')}" />
    <button class="iconbtn iconbtn--danger" type="button" data-row-remove title="${label('remove')}" aria-label="${label('remove')}">×</button></div>`;
}

/** The editor of the items inside [form] (its `[data-rows="item"]` list and `[data-row-add]` button); reads them. */
function prcItemsEditor(form, items) {
  const list = $('[data-rows="item"]', form);
  list.innerHTML = (items.length ? items : [{}]).map(prcItemRowHtml).join('');
  const add = () => {
    list.insertAdjacentHTML('beforeend', prcItemRowHtml());
    const input = $('[data-row-text]', list.lastElementChild);
    input.focus();
    return input;
  };
  list.addEventListener('click', e => {
    const row = e.target.closest('.list-editor__row');
    if (row && e.target.closest('[data-row-remove]')) row.remove();
  });
  // Enter in an item's words goes on to the next one (a new line after the last) instead of sending the form.
  list.addEventListener('keydown', e => {
    if (e.key !== 'Enter' || !e.target.matches('[data-row-text]')) return;
    e.preventDefault();
    const next = e.target.closest('.list-editor__row').nextElementSibling;
    if (next) $('[data-row-text]', next).focus();
    else add();
  });
  $('[data-row-add]', form).addEventListener('click', add);
  return {
    read: () => $$('.list-editor__row', list)
      .map(row => {
        const budget = $('[data-row-budget]', row).value;
        return {
          id: row.dataset.id || undefined,
          description: $('[data-row-text]', row).value.trim(),
          quantity: Number($('[data-row-qty]', row).value),
          unit: $('[data-row-unit]', row).value.trim(),
          budgetUnitEur: budget === '' ? undefined : Number(budget),
        };
      })
      // A line left empty is not an item.
      .filter(item => item.description || item.quantity > 0 || item.budgetUnitEur > 0),
  };
}

const prcItemsField = () => `<div class="form__row"><div class="form__row-head"><span class="lbl">${escapeHTML(prcT('form.items'))}${PRC_REQ}</span>
    <div class="actions"><button class="btn btn--sm btn--ghost" type="button" data-row-add>${escapeHTML(prcT('form.itemAdd'))}</button></div></div>
    <div class="list-editor__head list-editor__head--item" aria-hidden="true"><span>${escapeHTML(prcT('form.item'))}</span><span>${escapeHTML(prcT('form.qty'))}</span><span>${escapeHTML(prcT('form.unit'))}</span><span>${escapeHTML(prcT('form.budget'))}</span><span></span></div>
    <div class="list-editor" data-rows="item"></div><p class="hint">${escapeHTML(prcT('form.itemsHint'))}</p></div>`;

const prcKindOptions = current => PRC_KINDS.map(k => `<option value="${k}"${k === current ? ' selected' : ''}>${escapeHTML(prcKindLabel(k))}</option>`).join('');

// ── A package's form ─────────────────────────────────────────────────────────────────────────────

/** The form of a new package of [project], or the edit of [pack]. Once awarded, its lines and type are the award's and don't change. */
async function openPackageForm(project, pack = null) {
  const p = pack || {};
  const locked = !!pack && (!!pack.award || pack.orders.length > 0);
  const f = (key, params) => prcT(`form.${key}`, params);
  // The activities of the project's plan it can supply; the form works without them if they can't be fetched.
  const activities = (await prcOverview(project.id).catch(() => null))?.activities || [];
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="prc-name">${escapeHTML(f('name'))}${PRC_REQ}</label>
        <input class="inp" id="prc-name" maxlength="160" required value="${escapeHTML(p.name || '')}" placeholder="${escapeHTML(f('namePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="prc-kind">${escapeHTML(f('kind'))}</label>
        <select class="sel" id="prc-kind"${locked ? ' disabled' : ''}>${prcKindOptions(p.kind || 'PURCHASE')}</select></div>
      <div class="form__row"><label class="lbl" for="prc-need">${escapeHTML(f('needBy'))} ${prcOptional()}</label>
        <input class="inp inp--mono" id="prc-need" type="date" value="${escapeHTML(p.needBy || '')}" /></div>
    </div>
    <p class="hint" data-prc-kind-hint></p>
    <div class="form__row"><label class="lbl" for="prc-activity">${escapeHTML(f('activity'))} ${prcOptional()}</label>
      <select class="sel" id="prc-activity"${activities.length ? '' : ' disabled'}><option value="">${escapeHTML(f('activityNone'))}</option>${activities.map(a => `<option value="${escapeHTML(a.id)}"${a.id === p.activityId ? ' selected' : ''}>${escapeHTML(`${a.code} · ${a.name}`)}</option>`).join('')}</select>
      <p class="hint" data-prc-activity-hint></p></div>
    ${locked ? `<p class="hint hint--warn">${escapeHTML(f('lockedHint'))}</p>` : prcItemsField()}
    <div class="form__row"><label class="lbl" for="prc-notes">${escapeHTML(f('notes'))} ${prcOptional()}</label>
      <textarea class="txt" id="prc-notes" maxlength="1000">${escapeHTML(p.notes || '')}</textarea></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  const items = locked ? null : prcItemsEditor(form, p.items || []);
  const kind = $('#prc-kind', form);
  const showHint = () => { $('[data-prc-kind-hint]', form).textContent = prcT(`kindHint.${kind.value}`); };
  kind.addEventListener('change', showHint);
  showHint();
  // What the plan says of the activity chosen: the day the award is due, or why it has none.
  const activity = $('#prc-activity', form);
  const showActivity = () => {
    const a = activities.find(x => x.id === activity.value);
    let key = 'activityHint';
    if (!activities.length) key = 'activityNoPlan';
    else if (a && a.state !== 'NOT_STARTED') key = 'activityBegun';
    else if (a && a.awardBy) key = a.awardDays < 0 ? 'activityPast' : 'activityDue';
    else if (a) key = 'activityNoLead';
    $('[data-prc-activity-hint]', form).textContent = f(key, { date: a?.awardBy ? fmtDay(a.awardBy) : '' });
  };
  activity.addEventListener('change', showActivity);
  showActivity();
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const name = $('#prc-name', form).value.trim();
    if (!name) return toast(prcErrorText({ code: 'name_required' }, BLD.saveFailed));
    const payload = { name, needBy: $('#prc-need', form).value, notes: $('#prc-notes', form).value.trim() };
    // Sent only when changed, so an edit never takes away a link the form could not show; empty takes it away.
    if (activity.value !== (p.activityId || '')) payload.activityId = activity.value;
    if (!locked) {
      payload.kind = kind.value;
      payload.items = items.read();
      if (!payload.items.length) return toast(prcErrorText({ code: 'items_required' }, BLD.saveFailed));
    }
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = await api(pack ? prcUrl('packages', pack.id) : `${prcBase(project.id)}/packages`, { method: pack ? 'PATCH' : 'POST', body: JSON.stringify(payload) });
      await prcRefresh(project.id);
      toast(pack ? prcT('saved') : prcT('created', { number: saved.number }));
      // A package just made opens, to ask suppliers for prices; an edit goes back to the package it came from.
      if (pack) closeDrawer();
      else openPackageDetail(saved);
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
    }
  });
  prcDrawer(pack ? f('editTitle', { number: p.number }) : f('newTitle'), form, true, { eyebrow: projectLabel(project) });
}

/** The form that makes a package of contract lines no package buys yet. */
async function openFromContractForm(project) {
  let overview;
  try { overview = await prcOverview(project.id); } catch { return toast(STR.loadFailed); }
  const lines = overview.coverage.uncovered;
  if (!lines.length) return toast(prcT('covered'));
  const f = (key, params) => prcT(`fromContractForm.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="form__row"><span class="lbl" id="prc-lines-label">${escapeHTML(f('lines'))}${PRC_REQ}</span>
      <div class="choices choices--wide" role="group" aria-labelledby="prc-lines-label">${lines.map(l => `<label class="choice"><input type="checkbox" value="${escapeHTML(l.id)}" checked />
        <span class="choice__title">${escapeHTML(l.description)}</span><span class="choice__eg">${escapeHTML(prcQty(l.quantity, l.unit))} · ${prcEur(l.totalCents)}</span></label>`).join('')}</div></div>
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="prc-name">${escapeHTML(f('name'))} ${prcOptional()}</label>
        <input class="inp" id="prc-name" maxlength="160" placeholder="${escapeHTML(f('namePh'))}" /></div>
      <div class="form__row"><label class="lbl" for="prc-kind">${escapeHTML(prcT('form.kind'))}</label>
        <select class="sel" id="prc-kind">${prcKindOptions('PURCHASE')}</select></div>
    </div>
    <p class="hint" data-prc-kind-hint></p>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  const kind = $('#prc-kind', form);
  const showHint = () => { $('[data-prc-kind-hint]', form).textContent = prcT(`kindHint.${kind.value}`); };
  kind.addEventListener('change', showHint);
  showHint();
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const lineIds = $$('input[type=checkbox]:checked', form).map(box => box.value);
    if (!lineIds.length) return toast(prcErrorText({ code: 'lines_required' }, BLD.saveFailed));
    const payload = { lineIds, kind: kind.value };
    const name = $('#prc-name', form).value.trim();
    if (name) payload.name = name;
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = await api(`${prcBase(project.id)}/packages/from-contract`, { method: 'POST', body: JSON.stringify(payload) });
      await prcRefresh(project.id);
      toast(prcT('created', { number: saved.number }));
      openPackageDetail(saved);
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed, Object.fromEntries(lines.map(l => [l.id, l.description]))));
    }
  });
  prcDrawer(f('title'), form, true, { eyebrow: projectLabel(project) });
}

// ── A package ────────────────────────────────────────────────────────────────────────────────────

/** A package by id: the activity log, a bell and an agent's run open it from where they only know the id. */
async function openPackageById(id) {
  let pack;
  try { pack = await api(prcUrl('packages', id)); } catch { return toast(STR.loadFailed); }
  openPackageDetail(pack);
}

/** What the award stands on: waiting for an admin, decided, or sent back. */
function prcApprovalHtml(pack, admin) {
  const a = pack.award;
  const suppliers = a ? [...new Set(a.choices.map(c => pack.requests.find(q => q.id === c.requestId)?.supplierName).filter(Boolean))].join(', ') : '';
  if (a?.status === 'PROPOSED') {
    const tools = admin
      ? `<div class="panel__tools"><button class="btn btn--sm btn--ghost" type="button" data-prc-reject>${escapeHTML(prcT('approval.reject'))}</button>
        <button class="btn btn--sm btn--primary" type="button" data-prc-approve>${escapeHTML(prcT('approval.approve'))}</button></div>`
      : '';
    return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(prcT('approval.title'))}</h2>${tools}</header>
      <div class="panel__body"><p class="panel__text">${escapeHTML(prcT('approval.proposed', { by: a.proposedBy, total: prcEur(a.totalCents), suppliers }))}</p>
      ${a.note ? `<p class="hint">${escapeHTML(a.note)}</p>` : ''}<p class="hint">${escapeHTML(prcT(admin ? 'approval.adminHint' : 'approval.waitHint'))}</p></div></section>`;
  }
  if (a) {
    return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(prcT('award.panel'))}</h2></header>
      <div class="panel__body"><p class="panel__text">${escapeHTML(prcT('award.summary', { total: prcEur(a.totalCents), suppliers, by: a.decidedBy || a.proposedBy, date: fmtDay(a.decidedAt || a.proposedAt) }))}</p>
      ${a.note ? `<p class="hint">${escapeHTML(a.note)}</p>` : ''}
      ${a.acknowledged.length ? `<p class="hint hint--warn">${escapeHTML(prcT('award.expiredAck', { suppliers: a.acknowledged.join(', ') }))}</p>` : ''}</div></section>`;
  }
  const x = pack.rejection;
  if (!x) return '';
  return `<p class="hint hint--warn">${escapeHTML(prcT('rejection.text', { by: x.by, date: fmtDay(x.at), total: prcEur(x.totalCents), proposedBy: x.proposedBy }))}${x.reason ? ` ${escapeHTML(prcT('rejection.reason', { reason: x.reason }))}` : ''}</p>`;
}

/** The offers side by side: a row for each line, a column for each supplier that answered, the lowest price of a line marked. */
function prcCompareHtml(pack) {
  const offers = pack.requests.filter(q => q.offer);
  const choice = new Map((pack.award?.choices || []).map(c => [c.itemId, c.requestId]));
  const priceOf = (q, item) => q.offer.lines.find(l => l.itemId === item.id)?.unitPriceCents;
  const head = `<tr><th>${escapeHTML(prcT('th.item'))}</th>${offers.map(q => `<th class="num">${escapeHTML(q.supplierName)}</th>`).join('')}</tr>`;
  const rows = pack.items.map(item => {
    const cells = offers.map(q => {
      const cents = priceOf(q, item);
      if (cents == null) return `<td class="num compare__none" data-label="${escapeHTML(q.supplierName)}">—</td>`;
      const best = pack.cheapest[item.id] === q.id;
      const won = choice.get(item.id) === q.id;
      const tag = won ? bldPill(prcT('compare.chosen'), 'ok') : best ? bldPill(prcT('compare.lowest'), 'accent') : '';
      return `<td class="num compare__cell${best ? ' is-best' : ''}${won ? ' is-chosen' : ''}" data-label="${escapeHTML(q.supplierName)}"><span class="compare__price">${prcEur(cents)}</span>
        <span class="compare__line">${escapeHTML(prcT('compare.line', { total: prcEur(Math.round(cents * item.quantity)) }))}</span>${tag}</td>`;
    }).join('');
    const budget = item.budgetUnitCents != null ? ` · ${prcT('compare.budget', { price: prcEur(item.budgetUnitCents) })}` : '';
    return `<tr><td class="name long">${escapeHTML(item.description)}<div class="sub">${escapeHTML(prcQty(item.quantity, item.unit))}${escapeHTML(budget)}</div></td>${cells}</tr>`;
  }).join('');
  const totals = offers.map(q => `<td class="num" data-label="${escapeHTML(q.supplierName)}"><strong>${prcEur(q.offer.totalCents)}</strong>${q.offer.complete ? '' : `<div class="sub schedule--behind">${escapeHTML(prcT('compare.partial', { n: q.offer.priced, total: pack.items.length }))}</div>`}</td>`).join('');
  const lowest = pack.items.every(item => pack.cheapest[item.id])
    ? pack.items.reduce((sum, item) => sum + Math.round(priceOf(pack.requests.find(q => q.id === pack.cheapest[item.id]), item) * item.quantity), 0)
    : null;
  return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(prcT('compare.title'))} <span class="tag">${offers.length}</span></h2></header>
    <div class="tbl-wrap"><table class="tbl compare"><thead>${head}</thead><tbody>${rows}</tbody>
      <tfoot><tr><td>${escapeHTML(prcT('compare.total'))}</td>${totals}</tr></tfoot></table></div>
    <div class="panel__body">${lowest != null ? `<p class="hint">${escapeHTML(prcT('compare.lowestSum', { total: prcEur(lowest) }))}${pack.budgetCents ? ` ${escapeHTML(prcT('compare.budgetSum', { total: prcEur(pack.budgetCents) }))}` : ''}</p>` : ''}
    ${offers.length < pack.recommendedOffers && pack.status !== 'AWARDED' && pack.status !== 'CLOSED' ? `<p class="hint hint--warn">${escapeHTML(prcT('compare.fewOffers', { n: pack.recommendedOffers }))}</p>` : ''}</div></section>`;
}

/** The lines of a package, with what each was budgeted at, while no offer has come in to set them against. */
function prcItemsPanelHtml(pack) {
  const th = key => `<th${key === 'qty' || key === 'budget' ? ' class="num"' : ''}>${escapeHTML(prcT(`th.${key}`))}</th>`;
  const rows = pack.items.map(i => `<tr>
    <td class="name long">${escapeHTML(i.description)}${i.contractLineId ? `<div class="sub">${escapeHTML(prcT('fromContractLine'))}</div>` : ''}</td>
    <td class="num nowrap"${cellLabel(prcT('th.qty'))}>${escapeHTML(prcQty(i.quantity, i.unit))}</td>
    <td class="num nowrap"${cellLabel(prcT('th.budget'))}>${i.budgetUnitCents != null ? prcEur(i.budgetUnitCents) : '<span class="muted">—</span>'}</td></tr>`).join('');
  return bldPanel({ title: prcT('items'), tag: pack.items.length, head: `<tr>${th('item')}${th('qty')}${th('budget')}</tr>`, rows });
}

/** What a supplier's answer came with when they gave it on their own link: who said it, and the address and browser it came from. */
function prcViaLinkText(q) {
  const proof = (ip, device) => (ip || device ? bt('proofLine', { ip: ip || '—', device: deviceLabel(device) || '—' }) : '');
  const o = q.offer;
  if (o?.via === 'SUPPLIER_LINK') return [prcT('request.viaLink', { by: o.receivedBy }), proof(o.ip, o.device)].filter(Boolean).join(' · ');
  if (q.status === 'DECLINED' && q.declinedVia === 'SUPPLIER_LINK') return [prcT('request.declinedViaLink', { by: q.declinedBy }), proof(q.declinedIp, q.declinedDevice)].filter(Boolean).join(' · ');
  return '';
}

const prcRequestPill = q => bldPill(prcT(`request.${q.status}`), q.status === 'RECEIVED' ? 'ok' : q.status === 'DECLINED' ? 'neutral' : 'info');

/** The suppliers asked: when, what they answered, and the papers of theirs an award should know about. */
function prcRequestsPanelHtml(pack, editable) {
  if (!pack.requests.length) {
    return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(prcT('requests'))}</h2></header>
      <div class="empty"><p class="empty__title">${escapeHTML(prcT('noRequests'))}</p><p class="empty__desc">${escapeHTML(prcT('noRequestsDesc', { n: pack.recommendedOffers }))}</p></div></section>`;
  }
  const th = key => `<th>${escapeHTML(prcT(`th.${key}`))}</th>`;
  const rows = pack.requests.map(q => {
    const o = q.offer;
    const pills = [
      prcRequestPill(q),
      q.overdue ? bldPill(prcT('request.overdue'), 'bad') : '',
      q.expiredDocuments ? bldPill(prcT('request.expired', { n: q.expiredDocuments }), 'bad') : q.expiringDocuments ? bldPill(prcT('request.expiring', { n: q.expiringDocuments }), 'warn') : '',
    ].join('');
    let answer;
    if (o) {
      answer = [
        `${prcEur(o.totalCents)}${o.complete ? '' : ` (${prcT('request.partial', { n: o.priced, total: pack.items.length })})`}`,
        o.leadTimeDays != null ? prcT('request.lead', { n: o.leadTimeDays }) : '',
        o.validUntil ? prcT('request.validUntil', { date: fmtDay(o.validUntil) }) : '',
      ].filter(Boolean).join(' · ');
    } else if (q.status === 'DECLINED') answer = q.declinedNote || prcT('request.declinedNone');
    else answer = q.replyBy ? prcT('request.replyBy', { date: fmtDay(q.replyBy) }) : prcT('request.waiting');
    const extra = [...(o ? [o.exclusions ? prcT('request.exclusions', { text: o.exclusions }) : '', o.notes || ''] : []), prcViaLinkText(q)].filter(Boolean).join(' · ');
    return `<tr class="conversation-row"${editable ? ` data-prc-request="${escapeHTML(q.id)}" tabindex="0"` : ''}>
      <td class="name long">${escapeHTML(q.supplierName)}<div class="sub">${escapeHTML(prcT('request.sent', { date: fmtDay(q.sentAt), by: q.sentBy }))}</div></td>
      <td${cellLabel(prcT('th.status'))}><div class="tbl__pills">${pills}</div></td>
      <td${cellLabel(prcT('th.offer'))}>${escapeHTML(answer)}${extra ? `<div class="sub">${escapeHTML(extra)}</div>` : ''}</td></tr>`;
  }).join('');
  const tools = editable ? `<button class="btn btn--sm" type="button" data-prc-links>${escapeHTML(prcT('links.action'))}</button>` : '';
  return bldPanel({ title: prcT('requests'), tag: pack.requests.length, tools, head: `<tr>${th('supplier')}${th('status')}${th('offer')}</tr>`, rows })
    + (editable ? `<p class="hint">${escapeHTML(prcT('requestsHint'))}</p>` : '');
}

/** The package's record: its facts, the offers side by side, the suppliers asked, the award and the orders it issued. */
function openPackageDetail(first) {
  let pack = first;
  const here = { key: `purchase_package:${pack.id}`, label: pack.number, open: () => openPackageById(pack.id) };
  const project = { id: pack.projectId, number: pack.projectNumber, name: pack.projectName };
  const body = document.createElement('div');
  body.className = 'record';
  const admin = isCompanyAdmin();
  // What the ids a refusal names are called.
  const names = () => Object.fromEntries([...pack.items.map(i => [i.id, i.description]), ...pack.requests.map(q => [q.supplierId, q.supplierName])]);

  const draw = () => {
    const open = !pack.award;
    const hasOffers = pack.requests.some(q => q.offer);
    const projectLink = !linksBackTo(`project:${pack.projectId}`);
    body.innerHTML = `
      ${recordFieldsHtml([
        [prcT('field.number'), `<span class="mono">${escapeHTML(pack.number)}</span>`],
        [prcT('field.status'), prcPackageStatusPill(pack.status)],
        [prcT('field.kind'), escapeHTML(prcKindLabel(pack.kind))],
        [BLD.project, docClientHtml(pack.projectName, projectLink)],
        pack.needBy ? [prcT('field.needBy'), escapeHTML(fmtDay(pack.needBy))] : null,
        pack.activityId ? [prcT('field.activity'), escapeHTML(`${pack.activityCode} · ${pack.activityName}`)] : null,
        pack.activityId ? [prcT('field.awardBy'), prcAwardByHtml(pack)] : null,
        pack.budgetCents ? [prcT('field.budget'), prcEur(pack.budgetCents)] : null,
        [STR.detailCreated, escapeHTML(`${fmtDay(pack.createdAt)} · ${pack.createdBy}`)],
      ])}
      ${prcApprovalHtml(pack, admin)}
      ${hasOffers ? prcCompareHtml(pack) : prcItemsPanelHtml(pack)}
      ${prcRequestsPanelHtml(pack, open)}
      ${pack.orders.length ? bldPanel({
        title: prcT('orders'), tag: pack.orders.length,
        head: `<tr><th>${escapeHTML(prcT('th.order'))}</th><th>${escapeHTML(prcT('th.status'))}</th><th>${escapeHTML(prcT('th.amount'))}</th><th>${escapeHTML(prcT('th.expected'))}</th></tr>`,
        rows: pack.orders.map(prcOrderRowHtml).join(''),
      }) : ''}
      ${textPanel(prcT('notes'), pack.notes)}
      ${docFootHtml(`${!pack.orders.length ? `<button class="btn btn--sm btn--ghost" type="button" data-prc-delete>${escapeHTML(BLD.delete)}</button>` : ''}
        <button class="btn btn--sm btn--ghost" type="button" data-prc-edit>${escapeHTML(BLD.edit)}</button>
        ${open ? `<button class="btn btn--sm${hasOffers ? '' : ' btn--primary'}" type="button" data-prc-ask>${escapeHTML(prcT('ask.action'))}</button>` : ''}
        ${open && hasOffers ? `<button class="btn btn--sm btn--primary" type="button" data-prc-award>${escapeHTML(prcT('award.action'))}</button>` : ''}`)}`;
    wire();
  };

  const wire = () => {
    $('[data-detail-link]', body)?.addEventListener('click', async () => {
      await ensureBuildingProjects().catch(() => {});
      openFrom(here, () => openProjectDrawer(pack.projectId, 'purchasing'));
    });
    const request = id => {
      const q = pack.requests.find(x => x.id === id);
      if (q) openFrom(here, () => openOfferForm(pack, q));
    };
    $$('[data-prc-request]', body).forEach(row => {
      row.addEventListener('click', () => request(row.dataset.prcRequest));
      row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) request(row.dataset.prcRequest); });
    });
    $$('[data-prc-order]', body).forEach(row => {
      const open = () => openFrom(here, () => openOrderById(row.dataset.prcOrder));
      row.addEventListener('click', open);
      row.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === row) open(); });
    });
    $('[data-prc-links]', body)?.addEventListener('click', () => openFrom(here, () => openRequestLinks(pack)));
    $('[data-prc-edit]', body)?.addEventListener('click', () => openFrom(here, () => openPackageForm(project, pack)));
    $('[data-prc-ask]', body)?.addEventListener('click', () => openFrom(here, () => openAskForm(pack)));
    $('[data-prc-award]', body)?.addEventListener('click', () => openFrom(here, () => openAwardForm(pack)));
    $('[data-prc-reject]', body)?.addEventListener('click', () => openFrom(here, () => openAwardRejectForm(pack)));
    $('[data-prc-approve]', body)?.addEventListener('click', async e => {
      if (!await confirmDialog({ title: prcT('approval.approveTitle', { number: pack.number }), body: prcT('approval.approveBody', { total: prcEur(pack.award.totalCents) }), okLabel: prcT('approval.approve'), danger: false })) return;
      e.target.disabled = true;
      try {
        pack = await api(prcUrl('packages', pack.id, '/approve'), { method: 'POST' });
        await prcRefresh(pack.projectId);
        toast(prcT('approval.approved', { n: pack.orders.length }));
        draw();
      } catch (err) {
        e.target.disabled = false;
        if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed, names()));
      }
    });
    $('[data-prc-delete]', body)?.addEventListener('click', async () => {
      if (!await confirmDialog({ title: prcT('form.deleteTitle', { number: pack.number }), body: prcT('form.deleteBody'), okLabel: BLD.delete })) return;
      try {
        await api(prcUrl('packages', pack.id), { method: 'DELETE' });
        await prcRefresh(pack.projectId);
        toast(prcT('deleted'));
        closeDrawer();
      } catch (err) {
        if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
      }
    });
  };

  draw();
  prcDrawer(pack.name, body, true, { page: true, eyebrow: [pack.number, projectLabel(project)].filter(Boolean).join(' · ') });
}

// ── Asking suppliers for a price ─────────────────────────────────────────────────────────────────

/** The form that asks suppliers of the company for a price on [pack]: those not asked yet, picked from the directory. */
async function openAskForm(pack) {
  let suppliers;
  try { suppliers = await api('/app/api/crm/suppliers'); } catch { return toast(STR.loadFailed); }
  const asked = new Set(pack.requests.map(q => q.supplierId));
  const free = suppliers.filter(s => !s.archivedAt && !asked.has(s.id));
  const f = (key, params) => prcT(`ask.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint', { n: pack.recommendedOffers }))}</p>
    ${free.length ? `<div class="form__row"><label class="lbl" for="prc-find">${escapeHTML(f('find'))}</label>
        <input class="inp" id="prc-find" type="search" autocomplete="off" placeholder="${escapeHTML(f('findPh'))}" /></div>
      <div class="form__row"><span class="lbl" id="prc-suppliers-label">${escapeHTML(f('suppliers'))}${PRC_REQ}</span>
        <div class="choices choices--wide" role="group" aria-labelledby="prc-suppliers-label">${free.map(s => `<label class="choice" data-find="${escapeHTML(foldText(`${s.name} ${s.type || ''} ${s.contactPerson || ''}`))}"><input type="checkbox" value="${escapeHTML(s.id)}" />
          <span class="choice__title">${escapeHTML(s.name)}</span><span class="choice__eg">${escapeHTML([s.type, s.phone].filter(Boolean).join(' · '))}</span></label>`).join('')}</div>
        <p class="hint" data-prc-picked></p></div>
      <div class="form__row"><label class="lbl" for="prc-reply">${escapeHTML(f('replyBy'))} ${prcOptional()}</label>
        <input class="inp inp--mono" id="prc-reply" type="date" min="${escapeHTML(todayKey())}" /></div>`
    : `<div class="empty"><p class="empty__title">${escapeHTML(f('none'))}</p><p class="empty__desc">${escapeHTML(f('noneDesc'))}</p></div>`}
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      ${free.length ? `<button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>` : ''}
    </div>`;
  bindDrawerClose(form);
  const boxes = () => $$('input[type=checkbox]', form);
  const picked = () => {
    const n = boxes().filter(b => b.checked).length;
    const hint = $('[data-prc-picked]', form);
    if (hint) hint.textContent = f('picked', { n, total: n + asked.size, want: pack.recommendedOffers });
  };
  form.addEventListener('change', picked);
  picked();
  $('#prc-find', form)?.addEventListener('input', e => {
    const q = foldText(e.target.value.trim());
    $$('.choice', form).forEach(c => { c.hidden = !!q && !c.dataset.find.includes(q); });
  });
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const supplierIds = boxes().filter(b => b.checked).map(b => b.value);
    if (!supplierIds.length) return toast(prcErrorText({ code: 'suppliers_required' }, BLD.saveFailed));
    const payload = { supplierIds };
    const replyBy = $('#prc-reply', form).value;
    if (replyBy) payload.replyBy = replyBy;
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(prcUrl('packages', pack.id, '/requests'), { method: 'POST', body: JSON.stringify(payload) });
      await prcRefresh(pack.projectId);
      toast(f('done', { n: supplierIds.length }));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
    }
  });
  prcDrawer(f('title'), form, true, { eyebrow: [pack.number, pack.name].join(' · ') });
}

/** A supplier's offer, as the team types it in from what came back: a price for each line, and the terms. */
function openOfferForm(pack, request) {
  const o = request.offer;
  const priced = new Map((o?.lines || []).map(l => [l.itemId, l.unitPriceCents / 100]));
  const f = (key, params) => prcT(`offer.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  const row = item => `<div class="offer-line" data-item="${escapeHTML(item.id)}" data-qty="${item.quantity}">
      <div class="offer-line__text"><span class="offer-line__name">${escapeHTML(item.description)}</span><span class="offer-line__qty">${escapeHTML(prcQty(item.quantity, item.unit))}${item.budgetUnitCents != null ? ` · ${escapeHTML(prcT('compare.budget', { price: prcEur(item.budgetUnitCents) }))}` : ''}</span></div>
      <input class="inp inp--mono inp--right" data-offer-price type="number" min="0" step="0.01" value="${priced.get(item.id) ?? ''}" placeholder="0.00" aria-label="${escapeHTML(f('priceFor', { item: item.description }))}" />
      <span class="offer-line__total mono" data-offer-total></span></div>`;
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint', { supplier: request.supplierName }))}</p>
    ${prcViaLinkText(request) ? `<p class="hint" title="${escapeHTML(o?.device || request.declinedDevice || '')}">${escapeHTML(prcViaLinkText(request))}</p>` : ''}
    <div class="form__row"><div class="form__row-head"><span class="lbl">${escapeHTML(f('prices'))}${PRC_REQ}</span>
      <span class="offer-total">${escapeHTML(f('total'))} <strong data-offer-sum></strong></span></div>
      <div class="offer-lines">${pack.items.map(row).join('')}</div><p class="hint">${escapeHTML(f('pricesHint'))}</p></div>
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="prc-lead">${escapeHTML(f('lead'))} ${prcOptional()}</label>
        <input class="inp inp--mono" id="prc-lead" type="number" min="0" max="3650" step="1" value="${o?.leadTimeDays ?? ''}" placeholder="${escapeHTML(f('leadPh'))}" /></div>
      <div class="form__row"><label class="lbl" for="prc-valid">${escapeHTML(f('validUntil'))} ${prcOptional()}</label>
        <input class="inp inp--mono" id="prc-valid" type="date" value="${escapeHTML(o?.validUntil || '')}" /></div>
      <div class="form__row form__row--full"><label class="lbl" for="prc-excl">${escapeHTML(f('exclusions'))} ${prcOptional()}</label>
        <textarea class="txt" id="prc-excl" maxlength="1000" placeholder="${escapeHTML(f('exclusionsPh'))}">${escapeHTML(o?.exclusions || '')}</textarea></div>
      <div class="form__row form__row--full"><label class="lbl" for="prc-onotes">${escapeHTML(f('notes'))} ${prcOptional()}</label>
        <textarea class="txt" id="prc-onotes" maxlength="1000">${escapeHTML(o?.notes || '')}</textarea></div>
    </div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-prc-remove>${escapeHTML(f('remove'))}</button>
      ${request.status === 'DECLINED' ? '' : `<button class="btn btn--ghost" type="button" data-prc-decline>${escapeHTML(f('declined'))}</button>`}
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  const recalc = () => {
    let sum = 0;
    $$('.offer-line', form).forEach(line => {
      const price = Number($('[data-offer-price]', line).value);
      const total = price > 0 ? price * Number(line.dataset.qty) : 0;
      sum += total;
      $('[data-offer-total]', line).textContent = total ? fmtEUR(total) : '';
    });
    $('[data-offer-sum]', form).textContent = fmtEUR(sum);
  };
  form.addEventListener('input', recalc);
  recalc();
  const names = Object.fromEntries(pack.items.map(i => [i.id, i.description]));
  $('[data-prc-remove]', form).addEventListener('click', async () => {
    if (!await confirmDialog({ title: f('removeTitle', { supplier: request.supplierName }), body: f('removeBody'), okLabel: f('remove') })) return;
    try {
      await api(prcUrl('requests', request.id), { method: 'DELETE' });
      await prcRefresh(pack.projectId);
      toast(f('removed'));
      closeDrawer();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed, names));
    }
  });
  // The decline form takes this one's place: the trail already leads back to the package, and pushing it again would
  // leave the package's head linking to itself.
  $('[data-prc-decline]', form)?.addEventListener('click', () => openDeclineForm(pack, request));
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const lines = $$('.offer-line', form)
      .map(line => ({ itemId: line.dataset.item, unitPriceEur: $('[data-offer-price]', line).value === '' ? null : Number($('[data-offer-price]', line).value) }))
      .filter(l => l.unitPriceEur != null);
    if (!lines.length) return toast(prcErrorText({ code: 'prices_required' }, BLD.saveFailed));
    const lead = $('#prc-lead', form).value;
    const payload = {
      lines,
      validUntil: $('#prc-valid', form).value,
      exclusions: $('#prc-excl', form).value.trim(),
      notes: $('#prc-onotes', form).value.trim(),
    };
    if (lead !== '') payload.leadTimeDays = Number(lead);
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(prcUrl('requests', request.id, '/offer'), { method: 'PUT', body: JSON.stringify(payload) });
      await prcRefresh(pack.projectId);
      toast(f('saved', { supplier: request.supplierName }));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed, names));
    }
  });
  prcDrawer(f('title', { supplier: request.supplierName }), form, true, { eyebrow: [pack.number, pack.name].join(' · ') });
}

/** The form that notes a supplier will not quote, with what they said. */
const prcSupplierUrl = token => `${location.origin}/app/share/issues/${encodeURIComponent(token)}`;

/**
 * The link each supplier asked answers from, to copy or send by WhatsApp or email. It is the link their site issues use,
 * one per supplier, made from the request so that Purchasing needs no other module.
 */
function openRequestLinks(pack) {
  const f = (key, params) => prcT(`links.${key}`, params);
  const body = document.createElement('div');
  body.className = 'record';
  const draw = () => {
    const asked = pack.requests.filter(q => !q.supplierArchived);
    body.innerHTML = `<p class="hint">${escapeHTML(f('intro'))}</p>${asked.map(q => {
      if (!q.supplierLinkToken) {
        return `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(q.supplierName)}</h2></header><div class="panel__body">
          <p class="hint">${escapeHTML(f('none'))}</p>
          <div class="actions"><button class="btn btn--sm btn--primary" type="button" data-prc-make-link="${escapeHTML(q.id)}">${escapeHTML(f('make'))}</button></div></div></section>`;
      }
      const url = prcSupplierUrl(q.supplierLinkToken);
      return linkPanelHtml({
        title: q.supplierName, intro: '', url,
        message: f('message', { package: `${pack.number} · ${pack.name}`, url }),
        phone: q.supplierPhone || '', name: q.supplierName,
        emailPath: `/app/api/building/purchasing/requests/${encodeURIComponent(q.id)}/link/email`,
      });
    }).join('')}`;
    wireLinkPanel(body);
    $$('[data-prc-make-link]', body).forEach(b => b.addEventListener('click', async () => {
      b.disabled = true;
      try {
        const made = await api(prcUrl('requests', b.dataset.prcMakeLink, '/link'), { method: 'POST' });
        const asked = pack.requests.find(x => x.id === b.dataset.prcMakeLink);
        // One link per supplier: every request of theirs has it now.
        pack.requests.filter(x => x.supplierId === asked.supplierId).forEach(x => { x.supplierLinkToken = made.token; });
        toast(f('made', { supplier: asked.supplierName }));
        draw();
      } catch (err) {
        b.disabled = false;
        if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
      }
    }));
  };
  draw();
  prcDrawer(f('title'), body, false, { eyebrow: [pack.number, pack.name].join(' · ') });
}

function openDeclineForm(pack, request) {
  const f = (key, params) => prcT(`decline.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint', { supplier: request.supplierName }))}</p>
    <div class="form__row"><label class="lbl" for="prc-why">${escapeHTML(f('note'))} ${prcOptional()}</label>
      <textarea class="txt" id="prc-why" maxlength="1000" placeholder="${escapeHTML(f('notePh'))}">${escapeHTML(request.declinedNote || '')}</textarea></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(prcUrl('requests', request.id, '/decline'), { method: 'POST', body: JSON.stringify({ note: $('#prc-why', form).value.trim() }) });
      await prcRefresh(pack.projectId);
      toast(f('done', { supplier: request.supplierName }));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
    }
  });
  prcDrawer(f('title', { supplier: request.supplierName }), form, false, { eyebrow: [pack.number, pack.name].join(' · ') });
}

// ── The award ────────────────────────────────────────────────────────────────────────────────────

/** The form that awards a package: which supplier supplies each line, starting from the lowest price of each. */
function openAwardForm(pack) {
  const offers = pack.requests.filter(q => q.offer);
  const priceOf = (q, item) => q.offer.lines.find(l => l.itemId === item.id)?.unitPriceCents;
  const limit = pack.settings.approvalLimitCents;
  const admin = isCompanyAdmin();
  const f = (key, params) => prcT(`award.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  const options = item => offers.filter(q => priceOf(q, item) != null);
  const lineRow = item => {
    const choices = options(item);
    if (!choices.length) {
      return `<div class="award-line" data-item="${escapeHTML(item.id)}"><div class="award-line__text"><span class="award-line__name">${escapeHTML(item.description)}</span>
        <span class="award-line__qty">${escapeHTML(prcQty(item.quantity, item.unit))}</span></div><p class="hint hint--bad">${escapeHTML(f('nobody'))}</p></div>`;
    }
    const pick = pack.cheapest[item.id] || choices[0].id;
    return `<div class="award-line" data-item="${escapeHTML(item.id)}"><div class="award-line__text"><span class="award-line__name">${escapeHTML(item.description)}</span>
      <span class="award-line__qty">${escapeHTML(prcQty(item.quantity, item.unit))}</span></div>
      <select class="sel" data-award-pick aria-label="${escapeHTML(f('supplierFor', { item: item.description }))}">${choices.map(q => `<option value="${escapeHTML(q.id)}"${q.id === pick ? ' selected' : ''}>${escapeHTML(`${q.supplierName} · ${prcEur(priceOf(q, item))}${pack.cheapest[item.id] === q.id ? ` · ${f('lowest')}` : ''}`)}</option>`).join('')}</select></div>`;
  };
  const complete = offers.filter(q => q.offer.complete).sort((a, b) => a.offer.totalCents - b.offer.totalCents);
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="form__row"><label class="lbl" for="prc-preset">${escapeHTML(f('preset'))}</label>
      <select class="sel" id="prc-preset"><option value="lowest">${escapeHTML(f('presetLowest'))}</option>${complete.map(q => `<option value="${escapeHTML(q.id)}">${escapeHTML(f('presetAll', { supplier: q.supplierName, total: prcEur(q.offer.totalCents) }))}</option>`).join('')}</select></div>
    <div class="form__row"><div class="form__row-head"><span class="lbl">${escapeHTML(f('lines'))}</span><span class="offer-total">${escapeHTML(f('total'))} <strong data-award-sum></strong></span></div>
      <div class="award-lines">${pack.items.map(lineRow).join('')}</div></div>
    <p class="hint hint--warn" data-award-warn hidden></p>
    <p class="hint" data-award-approval hidden>${escapeHTML(f('needsApproval', { limit: limit != null ? prcEur(limit) : '' }))}</p>
    <div class="form__row"><label class="lbl" for="prc-anote">${escapeHTML(f('note'))} ${prcOptional()}</label>
      <textarea class="txt" id="prc-anote" maxlength="1000" placeholder="${escapeHTML(f('notePh'))}"></textarea></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  const picks = () => $$('.award-line', form).map(line => ({ itemId: line.dataset.item, requestId: $('[data-award-pick]', line)?.value || '' }));
  const chosenRequests = () => [...new Set(picks().map(p => p.requestId).filter(Boolean))].map(id => pack.requests.find(q => q.id === id)).filter(Boolean);
  const recalc = () => {
    const sum = picks().reduce((total, p) => {
      const item = pack.items.find(i => i.id === p.itemId);
      const q = pack.requests.find(x => x.id === p.requestId);
      const cents = q ? priceOf(q, item) : null;
      return total + (cents != null ? Math.round(cents * item.quantity) : 0);
    }, 0);
    $('[data-award-sum]', form).textContent = prcEur(sum);
    const expired = chosenRequests().filter(q => q.expiredDocuments);
    const warn = $('[data-award-warn]', form);
    warn.hidden = !expired.length;
    warn.textContent = expired.length ? f(pack.settings.blockExpiredDocuments ? 'expiredBlocked' : 'expiredWarn', { suppliers: expired.map(q => q.supplierName).join(', ') }) : '';
    const needsApproval = !(admin || limit == null || sum <= limit);
    $('[data-award-approval]', form).hidden = !needsApproval;
    $('button[type=submit]', form).textContent = f(needsApproval ? 'saveApproval' : 'save');
  };
  $('#prc-preset', form).addEventListener('change', e => {
    $$('.award-line', form).forEach(line => {
      const select = $('[data-award-pick]', line);
      if (!select) return;
      const item = pack.items.find(i => i.id === line.dataset.item);
      const want = e.target.value === 'lowest' ? pack.cheapest[item.id] : e.target.value;
      if (want && [...select.options].some(o => o.value === want)) select.value = want;
    });
    recalc();
  });
  form.addEventListener('change', e => { if (e.target.matches('[data-award-pick]')) recalc(); });
  recalc();
  const names = Object.fromEntries([...pack.items.map(i => [i.id, i.description]), ...pack.requests.map(q => [q.supplierId, q.supplierName])]);
  const submit = async (acknowledgeExpired, btn) => {
    const payload = { choices: picks(), note: $('#prc-anote', form).value.trim() };
    if (acknowledgeExpired) payload.acknowledgeExpired = true;
    btn.disabled = true;
    try {
      const saved = await api(prcUrl('packages', pack.id, '/award'), { method: 'POST', body: JSON.stringify(payload) });
      await prcRefresh(pack.projectId);
      toast(saved.award?.status === 'PROPOSED' ? f('proposed') : f('done', { n: saved.orders.length }));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message === 'unauthorized') return;
      // An expired paper is the company's to weigh: asked once, with the suppliers it concerns; the company's own rule can forbid it.
      if (err?.code === 'supplier_documents_expired') {
        const who = String(err.detail || '').split(',').filter(Boolean).map(id => names[id] || id).join(', ');
        if (await confirmDialog({ title: f('expiredTitle'), body: f('expiredBody', { suppliers: who }), okLabel: f('expiredOk'), danger: false })) return submit(true, btn);
        return;
      }
      toast(prcErrorText(err, BLD.saveFailed, names));
    }
  };
  form.addEventListener('submit', e => {
    e.preventDefault();
    if (picks().some(p => !p.requestId)) return toast(prcErrorText({ code: 'item_not_chosen' }, BLD.saveFailed));
    submit(false, $('button[type=submit]', form));
  });
  prcDrawer(f('title', { number: pack.number }), form, true, { eyebrow: [pack.number, pack.name].join(' · ') });
}

/** The form that sends a proposed award back, with the reason the person who proposed it will read. */
function openAwardRejectForm(pack) {
  const f = (key, params) => prcT(`reject.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="form__row"><label class="lbl" for="prc-reason">${escapeHTML(f('reason'))} ${prcOptional()}</label>
      <textarea class="txt" id="prc-reason" maxlength="500" placeholder="${escapeHTML(f('reasonPh'))}"></textarea></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(prcUrl('packages', pack.id, '/reject'), { method: 'POST', body: JSON.stringify({ reason: $('#prc-reason', form).value.trim() }) });
      await prcRefresh(pack.projectId);
      toast(f('done', { number: pack.number }));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
    }
  });
  prcDrawer(f('title', { number: pack.number }), form, false, { eyebrow: [pack.number, pack.name].join(' · ') });
}

// ── An order ─────────────────────────────────────────────────────────────────────────────────────

/** An order by id: the activity log, a bell and an agent's run open it from where they only know the id. */
async function openOrderById(id) {
  let order;
  try { order = await api(prcUrl('orders', id)); } catch { return toast(STR.loadFailed); }
  openOrderDetail(order);
}

/** Ordered, delivered and invoiced side by side, and in words what doesn't agree. */
function prcMatchHtml(order) {
  const share = order.orderedCents ? Math.round((100 * order.deliveredCents) / order.orderedCents) : 0;
  const flags = order.status === 'CANCELLED' ? [] : order.flags;
  const tone = flags.some(x => PRC_FLAG_TONES[x] === 'bad') ? 'bad' : flags.includes('to_invoice') ? 'warn' : flags.includes('matched') ? 'ok' : '';
  const cells = [
    { label: prcT('match.ordered'), value: prcEur(order.orderedCents), sub: prcT('match.orderedSub', { n: order.lines.length }) },
    { label: prcT('match.delivered'), value: prcEur(order.deliveredCents), sub: prcT('match.deliveredSub', { pct: share }) },
    { label: prcT('match.invoiced'), value: prcEur(order.invoicedCents), sub: prcT('match.invoicedSub', { n: order.invoices.length }), tone },
  ];
  return `${recordKpisHtml(cells)}${flags.length ? `<ul class="plain-list">${flags.map(x => `<li>${escapeHTML(prcT(`flagText.${x}`))}</li>`).join('')}</ul>` : ''}`;
}

/** The order's record: its facts, what was ordered against what arrived and was invoiced, the deliveries and the invoices. */
function openOrderDetail(first) {
  let order = first;
  const here = { key: `purchase_order:${order.id}`, label: order.number, open: () => openOrderById(order.id) };
  const project = { id: order.projectId, number: order.projectNumber, name: order.projectName };
  const body = document.createElement('div');
  body.className = 'record';
  const lineNames = () => Object.fromEntries(order.lines.map(l => [l.id, l.description]));

  const reload = async () => {
    try { order = await api(prcUrl('orders', order.id)); } catch { return; }
    if (body.isConnected) draw();
    prcRefresh(order.projectId);
  };
  /** Runs a change of the order; what it answers is the order, drawn again. */
  const change = async (request, done) => {
    try {
      order = await request();
      await prcRefresh(order.projectId);
      if (done) toast(done);
      if (body.isConnected) draw();
    } catch (err) {
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed, lineNames()));
      await reload();
    }
  };

  const draw = () => {
    const open = order.status === 'OPEN';
    const cancelled = order.status === 'CANCELLED';
    const packageLink = !linksBackTo(`purchase_package:${order.packageId}`);
    const th = key => `<th>${escapeHTML(prcT(`th.${key}`))}</th>`;
    const lineRows = order.lines.map(l => `<tr>
      <td class="name long">${escapeHTML(l.description)}</td>
      <td class="num nowrap"${cellLabel(prcT('th.ordered'))}>${escapeHTML(prcQty(l.quantity, l.unit))}</td>
      <td class="num nowrap"${cellLabel(prcT('th.arrived'))}>${escapeHTML(fmtQty(l.delivered))}${l.pending > 0 ? `<div class="sub">${escapeHTML(prcT('line.pending', { n: fmtQty(l.pending) }))}</div>` : ''}</td>
      <td class="num nowrap"${cellLabel(prcT('th.unitPrice'))}>${prcEur(l.unitPriceCents)}</td>
      <td class="num nowrap"${cellLabel(prcT('th.total'))}>${prcEur(l.totalCents)}</td></tr>`).join('');
    const description = id => order.lines.find(l => l.id === id)?.description || '';
    const deliveryRows = [...order.deliveries].reverse().map(d => `<tr>
      <td${cellLabel(prcT('th.date'))}>${escapeHTML(fmtDay(d.date))}${d.reference ? `<div class="sub mono">${escapeHTML(d.reference)}</div>` : ''}</td>
      <td class="long"${cellLabel(prcT('th.arrived'))}>${escapeHTML(d.lines.map(l => `${fmtQty(l.quantity)} · ${description(l.lineId)}`).join('; '))}${d.notes ? `<div class="sub">${escapeHTML(d.notes)}</div>` : ''}</td>
      <td${cellLabel(prcT('th.by'))}>${escapeHTML(d.by)}</td>
      <td class="num">${open ? `<button class="iconbtn iconbtn--danger" type="button" data-prc-undo-delivery="${escapeHTML(d.id)}" title="${escapeHTML(prcT('delivery.remove'))}" aria-label="${escapeHTML(prcT('delivery.remove'))}">×</button>` : ''}</td></tr>`).join('');
    const invoiceRows = [...order.invoices].reverse().map(i => `<tr>
      <td${cellLabel(prcT('th.invoice'))}><span class="mono">${escapeHTML(i.number)}</span>${i.notes ? `<div class="sub">${escapeHTML(i.notes)}</div>` : ''}</td>
      <td class="nowrap"${cellLabel(prcT('th.date'))}>${escapeHTML(fmtDay(i.date))}</td>
      <td class="num nowrap"${cellLabel(prcT('th.amount'))}>${prcEur(i.amountCents)}</td>
      <td${cellLabel(prcT('th.by'))}>${escapeHTML(i.by)}</td>
      <td class="num">${!cancelled && open ? `<button class="iconbtn iconbtn--danger" type="button" data-prc-undo-invoice="${escapeHTML(i.id)}" title="${escapeHTML(prcT('invoice.remove'))}" aria-label="${escapeHTML(prcT('invoice.remove'))}">×</button>` : ''}</td></tr>`).join('');
    body.innerHTML = `
      ${recordFieldsHtml([
        [prcT('field.number'), `<span class="mono">${escapeHTML(order.number)}</span>`],
        [prcT('field.status'), `<span class="pill-group">${prcOrderPills(order)}</span>`],
        [prcT('field.supplier'), escapeHTML([order.supplierName, order.supplierPhone].filter(Boolean).join(' · '))],
        [prcT('field.package'), packageLink
          ? `<button class="record-fields__link" type="button" data-prc-package-link>${escapeHTML(`${order.packageNumber} · ${order.packageName}`)}</button>`
          : escapeHTML(`${order.packageNumber} · ${order.packageName}`)],
        [BLD.project, escapeHTML(projectLabel(project))],
        [prcT('field.kind'), escapeHTML(prcKindLabel(order.kind))],
        order.expectedOn ? [prcT('field.expected'), escapeHTML(fmtDay(order.expectedOn)), order.late ? 'bad' : ''] : null,
        order.installedOn ? [prcT('field.installed'), escapeHTML(fmtDay(order.installedOn))] : null,
        [prcT('field.issued'), escapeHTML(`${fmtDay(order.issuedAt)} · ${order.issuedBy}`)],
      ])}
      ${prcMatchHtml(order)}
      ${bldPanel({ title: prcT('lines'), tag: order.lines.length, head: `<tr>${th('item')}${th('ordered')}${th('arrived')}${th('unitPrice')}${th('total')}</tr>`, rows: lineRows })}
      ${bldPanel({
        title: prcT('deliveries'), tag: order.deliveries.length, head: `<tr>${th('date')}${th('arrived')}${th('by')}<th></th></tr>`,
        rows: deliveryRows, empty: prcT('delivery.none'), emptyDesc: prcT('delivery.noneDesc'),
      })}
      ${bldPanel({
        title: prcT('invoices'), tag: order.invoices.length, head: `<tr>${th('invoice')}${th('date')}${th('amount')}${th('by')}<th></th></tr>`,
        rows: invoiceRows, empty: prcT('invoice.none'), emptyDesc: prcT('invoice.noneDesc'),
      })}
      ${textPanel(prcT('notes'), order.notes)}
      ${docFootHtml(`${pdfUrlButton(prcUrl('orders', order.id, '/pdf'), prcT('order.pdf'))}
        ${open && !order.deliveries.length && !order.invoices.length ? `<button class="btn btn--sm btn--ghost" type="button" data-prc-cancel>${escapeHTML(prcT('order.cancel'))}</button>` : ''}
        ${open && order.deliveries.length ? `<button class="btn btn--sm btn--ghost" type="button" data-prc-close>${escapeHTML(prcT('order.close'))}</button>` : ''}
        ${order.status === 'CLOSED' ? `<button class="btn btn--sm btn--ghost" type="button" data-prc-reopen>${escapeHTML(prcT('order.reopen'))}</button>` : ''}
        ${open ? `<button class="btn btn--sm btn--ghost" type="button" data-prc-edit>${escapeHTML(BLD.edit)}</button>
          <button class="btn btn--sm" type="button" data-prc-invoice>${escapeHTML(prcT('invoice.add'))}</button>
          <button class="btn btn--sm btn--primary" type="button" data-prc-delivery>${escapeHTML(prcT('delivery.add'))}</button>` : ''}`)}`;
    wirePdfButtons(body);
    wire();
  };

  const wire = () => {
    $('[data-prc-package-link]', body)?.addEventListener('click', () => openFrom(here, () => openPackageById(order.packageId)));
    $('[data-prc-edit]', body)?.addEventListener('click', () => openFrom(here, () => openOrderForm(order)));
    $('[data-prc-delivery]', body)?.addEventListener('click', () => openFrom(here, () => openDeliveryForm(order)));
    $('[data-prc-invoice]', body)?.addEventListener('click', () => openFrom(here, () => openOrderInvoiceForm(order)));
    $$('[data-prc-undo-delivery]', body).forEach(b => b.addEventListener('click', async () => {
      if (!await confirmDialog({ title: prcT('delivery.removeTitle'), body: prcT('delivery.removeBody'), okLabel: prcT('delivery.remove') })) return;
      change(() => api(prcUrl('orders', order.id, `/deliveries/${encodeURIComponent(b.dataset.prcUndoDelivery)}`), { method: 'DELETE' }), prcT('delivery.removed'));
    }));
    $$('[data-prc-undo-invoice]', body).forEach(b => b.addEventListener('click', async () => {
      if (!await confirmDialog({ title: prcT('invoice.removeTitle'), body: prcT('invoice.removeBody'), okLabel: prcT('invoice.remove') })) return;
      change(() => api(prcUrl('orders', order.id, `/invoices/${encodeURIComponent(b.dataset.prcUndoInvoice)}`), { method: 'DELETE' }), prcT('invoice.removed'));
    }));
    $('[data-prc-close]', body)?.addEventListener('click', async () => {
      if (!await confirmDialog({ title: prcT('order.closeTitle', { number: order.number }), body: prcT('order.closeBody'), okLabel: prcT('order.close'), danger: false })) return;
      change(() => api(prcUrl('orders', order.id, '/close'), { method: 'POST' }), prcT('order.closed', { number: order.number }));
    });
    $('[data-prc-reopen]', body)?.addEventListener('click', () => change(() => api(prcUrl('orders', order.id, '/reopen'), { method: 'POST' }), prcT('order.reopened', { number: order.number })));
    $('[data-prc-cancel]', body)?.addEventListener('click', async () => {
      if (!await confirmDialog({ title: prcT('order.cancelTitle', { number: order.number }), body: prcT('order.cancelBody'), okLabel: prcT('order.cancel') })) return;
      change(() => api(prcUrl('orders', order.id, '/cancel'), { method: 'POST' }), prcT('order.cancelled', { number: order.number }));
    });
  };

  draw();
  prcDrawer(`${order.number} · ${order.supplierName}`, body, true, { page: true, eyebrow: [order.packageNumber, projectLabel(project)].filter(Boolean).join(' · ') });
}

/** The form for how far the supplier has got: the stage, the day it is expected, the day it was put to use, a note. */
function openOrderForm(order) {
  const f = (key, params) => prcT(`orderForm.${key}`, params);
  const delivered = order.delivery !== 'NONE';
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="prc-stage">${escapeHTML(f('stage'))}</label>
        <select class="sel" id="prc-stage">${PRC_STAGES.map(s => `<option value="${s}"${s === order.stage ? ' selected' : ''}>${escapeHTML(prcOrderStateLabel(s))}</option>`).join('')}</select></div>
      <div class="form__row"><label class="lbl" for="prc-expected">${escapeHTML(f('expected'))} ${prcOptional()}</label>
        <input class="inp inp--mono" id="prc-expected" type="date" value="${escapeHTML(order.expectedOn || '')}" /></div>
      ${delivered ? `<div class="form__row"><label class="lbl" for="prc-installed">${escapeHTML(f('installed'))} ${prcOptional()}</label>
        <input class="inp inp--mono" id="prc-installed" type="date" max="${escapeHTML(todayKey())}" value="${escapeHTML(order.installedOn || '')}" /></div>` : ''}
      <div class="form__row form__row--full"><label class="lbl" for="prc-onotes">${escapeHTML(f('notes'))} ${prcOptional()}</label>
        <textarea class="txt" id="prc-onotes" maxlength="1000">${escapeHTML(order.notes || '')}</textarea></div>
    </div>
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    // Only what changed is sent, so an untouched field is never the one that is refused.
    const payload = {};
    const stage = $('#prc-stage', form).value;
    if (stage !== order.stage) payload.stage = stage;
    const expected = $('#prc-expected', form).value;
    if (expected !== (order.expectedOn || '')) payload.expectedOn = expected;
    const installed = $('#prc-installed', form)?.value;
    if (installed !== undefined && installed !== (order.installedOn || '')) payload.installedOn = installed;
    const notes = $('#prc-onotes', form).value.trim();
    if (notes !== (order.notes || '')) payload.notes = notes;
    if (!Object.keys(payload).length) return closeDrawer();
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(prcUrl('orders', order.id), { method: 'PATCH', body: JSON.stringify(payload) });
      await prcRefresh(order.projectId);
      toast(f('saved'));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
    }
  });
  prcDrawer(f('title', { number: order.number }), form, false, { eyebrow: `${order.supplierName} · ${order.packageNumber}` });
}

/** The form that records what arrived: the day, the delivery note's number, and the quantity of each line still to come. */
function openDeliveryForm(order) {
  const pending = order.lines.filter(l => l.pending > 0);
  const f = (key, params) => prcT(`delivery.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="prc-ddate">${escapeHTML(f('date'))}${PRC_REQ}</label>
        <input class="inp inp--mono" id="prc-ddate" type="date" required max="${escapeHTML(todayKey())}" value="${escapeHTML(todayKey())}" /></div>
      <div class="form__row"><label class="lbl" for="prc-dref">${escapeHTML(f('reference'))} ${prcOptional()}</label>
        <input class="inp" id="prc-dref" maxlength="80" placeholder="${escapeHTML(f('referencePh'))}" /></div>
    </div>
    <div class="form__row"><div class="form__row-head"><span class="lbl">${escapeHTML(f('lines'))}${PRC_REQ}</span>
      <div class="actions"><button class="btn btn--sm btn--ghost" type="button" data-prc-all>${escapeHTML(f('all'))}</button></div></div>
      <div class="offer-lines">${pending.map(l => `<div class="offer-line" data-line="${escapeHTML(l.id)}" data-pending="${l.pending}">
        <div class="offer-line__text"><span class="offer-line__name">${escapeHTML(l.description)}</span><span class="offer-line__qty">${escapeHTML(f('pending', { n: fmtQty(l.pending), unit: l.unit || '' }))}</span></div>
        <input class="inp inp--mono inp--right" data-delivery-qty type="number" min="0" max="${l.pending}" step="any" placeholder="0" aria-label="${escapeHTML(f('qtyFor', { item: l.description }))}" /></div>`).join('')}</div></div>
    <div class="form__row"><label class="lbl" for="prc-dnotes">${escapeHTML(f('notes'))} ${prcOptional()}</label>
      <textarea class="txt" id="prc-dnotes" maxlength="1000" placeholder="${escapeHTML(f('notesPh'))}"></textarea></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  $('[data-prc-all]', form).addEventListener('click', () => $$('.offer-line', form).forEach(line => { $('[data-delivery-qty]', line).value = line.dataset.pending; }));
  const names = Object.fromEntries(order.lines.map(l => [l.id, l.description]));
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const lines = $$('.offer-line', form)
      .map(line => ({ lineId: line.dataset.line, quantity: Number($('[data-delivery-qty]', line).value) }))
      .filter(l => l.quantity > 0);
    if (!lines.length) return toast(prcErrorText({ code: 'lines_required' }, BLD.saveFailed));
    const payload = { date: $('#prc-ddate', form).value, lines, reference: $('#prc-dref', form).value.trim(), notes: $('#prc-dnotes', form).value.trim() };
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(prcUrl('orders', order.id, '/deliveries'), { method: 'POST', body: JSON.stringify(payload) });
      await prcRefresh(order.projectId);
      toast(f('done'));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed, names));
    }
  });
  prcDrawer(f('title', { number: order.number }), form, true, { eyebrow: `${order.supplierName} · ${order.packageNumber}` });
}

/** The form that enters the supplier's invoice, which the platform sets against what was ordered and delivered. */
function openOrderInvoiceForm(order) {
  const f = (key, params) => prcT(`invoice.${key}`, params);
  const toBill = Math.max(0, order.deliveredCents - order.invoicedCents);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="prc-inumber">${escapeHTML(f('number'))}${PRC_REQ}</label>
        <input class="inp inp--mono" id="prc-inumber" maxlength="80" required placeholder="${escapeHTML(f('numberPh'))}" /></div>
      <div class="form__row"><label class="lbl" for="prc-idate">${escapeHTML(f('date'))}${PRC_REQ}</label>
        <input class="inp inp--mono" id="prc-idate" type="date" required value="${escapeHTML(todayKey())}" /></div>
      <div class="form__row"><label class="lbl" for="prc-iamount">${escapeHTML(f('amount'))}${PRC_REQ}</label>
        <input class="inp inp--mono inp--right" id="prc-iamount" type="number" min="0.01" step="0.01" required value="${toBill ? toBill / 100 : ''}" placeholder="0.00" /></div>
      <div class="form__row form__row--full"><label class="lbl" for="prc-inotes">${escapeHTML(f('notes'))} ${prcOptional()}</label>
        <input class="inp" id="prc-inotes" maxlength="1000" /></div>
    </div>
    ${toBill ? `<p class="hint">${escapeHTML(f('toBill', { amount: prcEur(toBill) }))}</p>` : ''}
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(f('save'))}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const payload = {
      number: $('#prc-inumber', form).value.trim(),
      date: $('#prc-idate', form).value,
      amountEur: Number($('#prc-iamount', form).value),
      notes: $('#prc-inotes', form).value.trim(),
    };
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(prcUrl('orders', order.id, '/invoices'), { method: 'POST', body: JSON.stringify(payload) });
      await prcRefresh(order.projectId);
      toast(f('done', { number: payload.number }));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
    }
  });
  prcDrawer(f('title', { number: order.number }), form, false, { eyebrow: `${order.supplierName} · ${order.packageNumber}` });
}

// ── The company's rules for buying ───────────────────────────────────────────────────────────────

/** The form of the company's rules: the value above which an admin approves an award, and whether expired papers stop one. */
async function openPurchasingRules(project) {
  let settings;
  try { settings = await api(`${PRC_API}/settings`); } catch { return toast(STR.loadFailed); }
  const f = (key, params) => prcT(`rules.${key}`, params);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(f('hint'))}</p>
    <div class="form__row"><label class="lbl" for="prc-limit">${escapeHTML(f('limitLabel'))} ${prcOptional()}</label>
      <input class="inp inp--mono inp--right" id="prc-limit" type="number" min="0" step="0.01" value="${settings.approvalLimitCents != null ? settings.approvalLimitCents / 100 : ''}" placeholder="${escapeHTML(f('limitPh'))}" />
      <p class="hint">${escapeHTML(f('limitHint'))}</p></div>
    <div class="form__row"><label class="form__check"><input type="checkbox" id="prc-block"${settings.blockExpiredDocuments ? ' checked' : ''} /> ${escapeHTML(f('blockLabel'))}</label>
      <p class="hint">${escapeHTML(f('blockHint'))}</p></div>
    ${settings.updatedBy ? `<p class="hint">${escapeHTML(f('updated', { by: settings.updatedBy, date: fmtDate(settings.updatedAt) }))}</p>` : ''}
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const limit = $('#prc-limit', form).value;
    const payload = { approvalLimitEur: limit === '' ? 0 : Number(limit), blockExpiredDocuments: $('#prc-block', form).checked };
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(`${PRC_API}/settings`, { method: 'PUT', body: JSON.stringify(payload) });
      await prcRefresh(project.id);
      toast(f('saved'));
      closeDrawer();
    } catch (err) {
      btn.disabled = false;
      if (err?.message !== 'unauthorized') toast(prcErrorText(err, BLD.saveFailed));
    }
  });
  prcDrawer(f('title'), form, false, { eyebrow: projectLabel(project) });
}
