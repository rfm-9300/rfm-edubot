/* Suppliers and Employees (/app), the people the company pays ("payees"): both lists and their columns,
   the record they share (what is owed to them and when), and the supplier and employee forms. */

const supplierServiceNames = s => (s.services || []).map(x => x.description).join(', ');

function supplierColumns() {
  const t = CRM.suppliers;
  const name = s => {
    const services = supplierServiceNames(s);
    return services ? `<div class="col">${nameWithInitials(s.name, true)}<span class="sub">${escapeHTML(services)}</span></div>` : nameWithInitials(s.name, true);
  };
  return [
    selectColumn('suppliers'),
    { id: 'name', label: t.thName, fixed: true, cell: s => `<td class="name long">${name(s)}</td>` },
    { id: 'type', label: t.thType, default: true, cell: s => `<td class="muted">${escapeHTML(s.type || '')}</td>` },
    { id: 'address', label: t.thAddress, default: true, cell: s => `<td class="muted long">${escapeHTML(s.address || '')}</td>` },
    { id: 'contactPerson', label: t.formContact, cell: s => `<td class="muted">${escapeHTML(s.contactPerson || '')}</td>` },
    { id: 'phone', label: t.thPhone, default: true, cell: s => `<td class="mono muted nowrap">${escapeHTML(s.phone)}</td>` },
    ...sdocColumn(),
    tagsColumn('suppliers'),
    { id: 'createdAt', label: t.thCreated, default: true, cell: s => `<td class="mono muted nowrap">${fmtDay(s.createdAt)}</td>` },
    { id: 'number', label: t.thNo, head: 'right', cell: s => `<td class="id right">${escapeHTML(s.number)}</td>` },
  ];
}

function employeeColumns() {
  const t = CRM.employees;
  const toApprove = new Map();
  for (const s of state.pendingSubmissions) toApprove.set(s.employeeId, (toApprove.get(s.employeeId) || 0) + 1);
  // Inactive (archived), services waiting for approval, or active.
  const statusPill = e => (e.archivedAt ? `<span class="pill">${escapeHTML(t.viewInactive)}</span>`
    : toApprove.get(e.id) ? `<span class="pill pill--warn">${escapeHTML(SUB.toApproveN({ n: toApprove.get(e.id) }))}</span>`
    : `<span class="pill pill--ok">${escapeHTML(t.viewActive)}</span>`);
  return [
    selectColumn('employees'),
    { id: 'name', label: t.thName, fixed: true, cell: e => `<td class="name long">${nameWithInitials(e.name, true)}</td>` },
    { id: 'role', label: t.thRole, default: true, cell: e => `<td class="muted">${escapeHTML(e.role || '')}</td>` },
    { id: 'phone', label: t.thPhone, default: true, cell: e => `<td class="mono muted nowrap">${escapeHTML(e.phone)}</td>` },
    { id: 'email', label: t.formEmail, default: true, cell: e => `<td class="muted">${escapeHTML(e.email || '')}</td>` },
    { id: 'status', label: t.thStatus, default: true, cell: e => `<td>${statusPill(e)}</td>` },
    tagsColumn('employees'),
    { id: 'taxId', label: t.formTaxId, cell: e => `<td class="mono muted nowrap">${escapeHTML(e.taxId || '')}</td>` },
    { id: 'birthDate', label: t.formBirthDate, cell: e => `<td class="mono muted nowrap">${escapeHTML(e.birthDate ? fmtDay(e.birthDate) : '')}</td>` },
    { id: 'address', label: t.formAddress, cell: e => `<td class="muted long">${escapeHTML(e.address || '')}</td>` },
    { id: 'createdAt', label: t.thCreated, default: true, cell: e => `<td class="mono muted nowrap">${fmtDay(e.createdAt)}</td>` },
    { id: 'number', label: t.thNo, head: 'right', cell: e => `<td class="id right">${escapeHTML(e.number)}</td>` },
  ];
}

const supplierTypeKey = type => String(type || '').trim().toLocaleLowerCase();

// Types differing only in case or spacing are one type, shown as first spelled.
function supplierTypes(suppliers) {
  const byKey = new Map();
  for (const s of suppliers) {
    const key = supplierTypeKey(s.type);
    if (key && !byKey.has(key)) byKey.set(key, s.type.trim());
  }
  return [...byKey.values()].sort((a, b) => a.localeCompare(b, uiLocale(), { sensitivity: 'base' }));
}

function renderSuppliers(root) {
  const t = CRM.suppliers;
  const archived = state.archivedView === 'suppliers';
  const source = archived ? state.archivedRows : (state.suppliers || []);
  const q = state.search.toLowerCase();
  const types = supplierTypes(source);
  const typeKey = supplierTypeKey(state.filterSupplierType);
  if (typeKey && !types.some(v => supplierTypeKey(v) === typeKey)) state.filterSupplierType = '';
  const columns = shownColumns('suppliers', supplierColumns());
  const ids = new Set(columns.map(c => c.id));
  const shown = source.filter(s => (!state.filterSupplierType || supplierTypeKey(s.type) === typeKey) && matchesTagFilter('suppliers', s.id));
  const rows = shown
    .filter(s => !q || `${s.number || ''} ${s.name || ''} ${s.type || ''} ${s.phone || ''} ${s.address || ''} ${s.contactPerson || ''} ${supplierServiceNames(s)} ${tagsText('suppliers', s.id)}`.toLowerCase().includes(q))
    .map(s => `<tr class="conversation-row" data-supplier="${escapeHTML(s.id)}">${columnCells(columns, s, ids)}</tr>`)
    .join('');
  const typeFilter = types.length
    ? `<select class="sel" data-filter-supplier-type aria-label="${escapeHTML(t.filterTypeAria)}"><option value="">${escapeHTML(t.filterTypeAll)}</option>${types.map(v => `<option value="${escapeHTML(v)}" ${supplierTypeKey(v) === supplierTypeKey(state.filterSupplierType) ? 'selected' : ''}>${escapeHTML(v)}</option>`).join('')}</select>`
    : '';
  const filtered = Boolean(state.filterSupplierType || tagFilterOf('suppliers') || q);
  const tab = (key, label, n, on) => `<button class="chip ${on ? 'is-on' : ''}" type="button" data-directory-view="${key}">${escapeHTML(label)}${n == null ? '' : chipCount(n)}</button>`;
  const tabs = tab('', t.filterAll, (state.suppliers || []).length, !archived) + tab('suppliers', STR.directoryArchived, archived ? source.length : null, archived);
  pageCount(shown.length);
  root.innerHTML = hero(labels.suppliers, CRM.tabs.fornecedores.desc) + crmPanel({
    title: '',
    tools: `${tabs}<span class="panel__tools-end">${typeFilter}${tagFilterHtml('suppliers')}${columnsButton('suppliers')}${columnOrderButton('suppliers')}</span>`,
    bar: selectionBar('suppliers'),
    head: columnsHead(columns, 'suppliers'),
    rows,
    empty: archived ? STR.directoryArchivedEmpty : (filtered ? t.emptyFiltered : t.emptyTitle),
    emptyDesc: archived ? STR.directoryArchivedEmptyDesc : (filtered ? t.emptyFilteredDesc : t.emptyDesc),
  });
  $$('[data-supplier]', root).forEach(r => r.addEventListener('click', () => openPayeeDrawer('supplier', source.find(s => s.id === r.dataset.supplier) || r.dataset.supplier)));
  $('[data-filter-supplier-type]', root)?.addEventListener('change', e => { state.filterSupplierType = e.target.value; render(); });
  wireTagFilter(root, 'suppliers');
  $('[data-columns]', root)?.addEventListener('click', () => openColumnPicker('suppliers', supplierColumns(), labels.suppliers));
  wireColumnOrder(root, 'suppliers', supplierColumns());
  wireSelection(root, 'suppliers', shown.map(s => s.id));
  wireDirectoryView(root);
}

function renderEmployees(root) {
  const t = CRM.employees;
  const archived = state.archivedView === 'employees';
  const source = archived ? state.archivedRows : (state.employees || []);
  const q = state.search.toLowerCase();
  const columns = shownColumns('employees', employeeColumns());
  const ids = new Set(columns.map(c => c.id));
  // Tabs: everyone active, those with services to approve (with the employee portal), the inactive ones.
  const waiting = new Set(state.pendingSubmissions.map(s => s.employeeId));
  const toApproveTab = !archived && state.filterEmployeeView === 'toApprove';
  const tagged = list => list.filter(e => matchesTagFilter('employees', e.id));
  const shown = tagged(toApproveTab ? source.filter(e => waiting.has(e.id)) : source);
  const rows = shown
    .filter(e => !q || `${e.number || ''} ${e.name || ''} ${e.phone || ''} ${e.email || ''} ${e.role || ''} ${e.taxId || ''} ${tagsText('employees', e.id)}`.toLowerCase().includes(q))
    .map(e => `<tr class="conversation-row" data-employee="${escapeHTML(e.id)}">${columnCells(columns, e, ids)}</tr>`)
    .join('');
  const active = state.employees || [];
  const tab = (key, label, n, on) => `<button class="chip ${on ? 'is-on' : ''}" type="button" data-employee-tab="${key}">${escapeHTML(label)}${n == null ? '' : chipCount(n)}</button>`;
  const tabs = tab('', t.tabAll, tagged(active).length, !archived && !toApproveTab)
    + (state.fetched.submissions ? tab('toApprove', SUB.kpiToApprove, tagged(active).filter(e => waiting.has(e.id)).length, toApproveTab) : '')
    + tab('inactive', t.viewInactive, archived ? source.length : null, archived);
  pageCount(shown.length);
  root.innerHTML = hero(labels.employees, CRM.tabs.colaboradores.desc) + crmPanel({
    title: '',
    tools: `${tabs}<span class="panel__tools-end">${tagFilterHtml('employees')}${columnsButton('employees')}${columnOrderButton('employees')}</span>`,
    bar: selectionBar('employees'),
    head: columnsHead(columns, 'employees'),
    rows,
    empty: archived ? t.inactiveEmpty : t.emptyTitle,
    emptyDesc: archived ? t.inactiveEmptyDesc : t.emptyDesc,
  });
  $$('[data-employee]', root).forEach(r => r.addEventListener('click', () => openPayeeDrawer('employee', source.find(e => e.id === r.dataset.employee) || r.dataset.employee)));
  wireTagFilter(root, 'employees');
  $('[data-columns]', root)?.addEventListener('click', () => openColumnPicker('employees', employeeColumns(), labels.employees));
  wireColumnOrder(root, 'employees', employeeColumns());
  wireSelection(root, 'employees', shown.map(e => e.id));
  $$('[data-employee-tab]', root).forEach(b => b.addEventListener('click', () => {
    const key = b.dataset.employeeTab;
    if (key === 'inactive') return showDirectoryView('employees');
    state.filterEmployeeView = key;
    if (archived) return showDirectoryView('');
    render();
  }));
}

// ── Supplier and employee records ──────────────────────────────────────────────
// Same record as a client, from the other side of the money: what the tenant owes them and when.
let payeeRecord = null;
const PAYEE_KINDS = {
  supplier: {
    module: 'suppliers', path: 'suppliers', filter: 'supplierId', t: () => CRM.suppliers,
    eyebrow: () => STR.recordSupplier, since: date => STR.supplierSince({ date }), list: () => state.suppliers || [],
    edit: p => openSupplierForm(p), pay: p => openPaymentForm(p.id),
  },
  employee: {
    module: 'employees', path: 'employees', filter: 'employeeId', t: () => CRM.employees,
    eyebrow: () => STR.recordEmployee, since: date => STR.employeeSince({ date }), list: () => state.employees || [],
    edit: p => openEmployeeForm(p), pay: p => openPaymentForm(null, p.id),
  },
};
// A record opened from this one comes back to the tab it was on.
const payeeTrailEntry = (kind, p, tab) => ({ key: `${kind}:${p.id}`, label: p.name, open: () => openPayeeDrawer(kind, p.id, { tab }) });

async function openPayeeDrawer(kind, ref, opts = {}) {
  const cfg = PAYEE_KINDS[kind];
  const id = typeof ref === 'string' ? ref : ref?.id;
  if (!cfg || !id) return;
  const known = (typeof ref === 'object' && ref) || cfg.list().find(p => p.id === id) || null;
  const body = document.createElement('div');
  body.className = 'record';
  body.innerHTML = `<p class="hint">${escapeHTML(CRM.loading)}</p>`;
  const eyebrow = p => [cfg.eyebrow(), p?.number].filter(Boolean).join(' · ');
  const gen = openDrawer(known?.name || CRM.loading, body, false, { page: true, eyebrow: eyebrow(known), tags: { kind: `${kind}s`, id } });
  const q = encodeURIComponent(id);
  const work = kind === 'employee' && submissionsOn();
  const signIn = kind === 'employee' && employeePortalOn();
  const assigned = kind === 'employee' && hasModule('services');
  const [payee, payments, submissions, access, time, services, documents] = await Promise.all([
    api(`/app/api/crm/${cfg.path}/${q}`).catch(() => known),
    hasModule('payments') ? api(`/app/api/crm/payments?${cfg.filter}=${q}`).catch(() => []) : Promise.resolve([]),
    work ? api(`/app/api/crm/service-submissions?employeeId=${q}`).catch(() => []) : Promise.resolve([]),
    signIn ? api(`/app/api/crm/employees/${q}/access`).catch(() => null) : Promise.resolve(null),
    kind === 'employee' && window.TimesheetsUI ? window.TimesheetsUI.loadRecord(id) : Promise.resolve(null),
    assigned ? api(`/app/api/crm/services?employeeId=${q}`).catch(() => []) : Promise.resolve(null),
    kind === 'supplier' ? sdocLoad(id) : Promise.resolve(undefined),
  ]);
  if (gen !== drawerGen) return;
  if (!payee) { closeDrawer({ dismissed: true }); return toast(STR.loadFailed); }
  payeeRecord = { kind, payee, payments: payments || [], submissions: submissions || [], access, time, services, documents, el: body, tab: opts.tab };
  $('#drawer-title').textContent = payee.name;
  renderDrawerEyebrow(eyebrow(payee));
  renderPayeeRecord();
}

function renderPayeeRecord() {
  const r = payeeRecord;
  const body = r?.el;
  if (!body || !body.isConnected) return;
  const { kind, payee: p } = r;
  const cfg = PAYEE_KINDS[kind];
  const t = cfg.t();
  const pt = CRM.payments;
  const today = todayKey();
  const live = r.payments.filter(x => x.status !== 'CANCELLED');
  const unpaid = live.filter(x => x.status === 'PENDING' || x.status === 'OVERDUE')
    .sort((a, b) => String(a.dueDate).localeCompare(String(b.dueDate)));
  const overdue = unpaid.filter(x => isPastDue(x, today));
  const paid = live.filter(x => x.status === 'PAID');
  const next = unpaid.find(x => !isPastDue(x, today));
  const lastPaid = paid.map(x => x.paidAt).filter(Boolean).sort().pop();
  const subs = r.submissions || [];
  const pendingSubs = subs.filter(s => s.status === 'PENDING');
  const work = kind === 'employee' && submissionsOn();
  const assigned = r.services ? employeeServiceSplit(r.services, today) : null;
  const since = [
    cfg.since(fmtDay(p.createdAt)),
    live.length ? STR.payeePayments({ n: live.length }) : '',
    subs.length ? SUB.registeredN({ n: subs.length }) : '',
    assigned && assigned.live.length ? t.servicesN({ n: assigned.live.length }) : '',
    lastPaid ? STR.payeeLastPaid({ when: relTime(lastPaid) }) : '',
  ].filter(Boolean).join(' · ');
  const workCells = !work ? [] : [{
    label: SUB.kpiToApprove,
    value: String(pendingSubs.length),
    sub: pendingSubs.length ? fmtEUR(sumBy(pendingSubs, 'totalEur')) : SUB.kpiNothingToApprove,
    tone: pendingSubs.length ? 'warn' : '',
  }];
  if (assigned) {
    const next = assigned.toDo[0];
    workCells.push({
      label: t.kpiToDo,
      value: String(assigned.toDo.length),
      sub: next ? t.kpiNextOn({ date: fmtDayKey(next.performedAt.slice(0, 10), { day: 'numeric', month: 'short' }) }) : t.kpiNothingToDo,
      tone: assigned.toDo.length ? 'info' : '',
    });
  }
  const cells = [...workCells, ...(!hasModule('payments') ? [] : [
    {
      label: STR.payeeKpiToPay,
      value: fmtEUR(sumBy(unpaid, 'totalEur')),
      sub: overdue.length ? STR.clientKpiOverdue({ amount: fmtEUR(sumBy(overdue, 'totalEur')) })
        : unpaid.length ? STR.payeeKpiUnpaid({ n: unpaid.length }) : STR.payeeKpiNothingDue,
      tone: overdue.length ? 'bad' : unpaid.length ? 'warn' : '',
    },
    ...(assigned ? [] : [{
      label: STR.payeeKpiNextDue,
      value: next ? fmtDayKey(next.dueDate.slice(0, 10), { day: 'numeric', month: 'short' }) : '—',
      sub: next ? `${fmtEUR(next.totalEur)} · ${next.number}` : STR.payeeKpiNoneDue,
    }]),
    { label: STR.payeeKpiPaid, value: fmtEUR(sumBy(paid, 'totalEur')), sub: STR.payeePayments({ n: paid.length }) },
  ])];
  const soon = addDayKey(today, 7);
  const attention = [
    ...overdue.map(x => ({
      tone: 'bad', title: STR.payeeAttnOverdue({ number: x.number }), detail: dueWhenText(x.dueDate, true), amount: x.totalEur, open: `payment:${x.id}`,
    })),
    ...pendingSubs.map(s => ({
      tone: 'warn', title: SUB.attnPending({ name: s.name }), detail: [s.clientName, fmtDay(s.performedAt)].filter(Boolean).join(' · '),
      amount: s.totalEur, open: `submission:${s.id}`,
    })),
    ...unpaid.filter(x => !isPastDue(x, today) && x.dueDate.slice(0, 10) <= soon).map(x => ({
      tone: 'warn', title: STR.clientAttnDueSoon({ number: x.number }), detail: dueWhenText(x.dueDate, false), amount: x.totalEur, open: `payment:${x.id}`,
    })),
    ...(kind === 'supplier' ? sdocAttention(r) : []),
  ];
  const inUse = r.payments.length > 0 || subs.length > 0 || (r.services || []).length > 0 || sdocCount(r) > 0;
  // An employee's Services and Payments tabs can show one month (payments by their due date).
  const month = kind === 'employee' ? (r.month || '') : '';
  const monthName = month ? capFirst(periodLabel(month, 'month')) : '';
  const monthBar = kind === 'employee' && (hasModule('payments') || assigned) ? employeeMonthBarHtml(month) : '';
  const listed = month ? r.payments.filter(x => String(x.dueDate).slice(0, 7) === month) : r.payments;
  const rows = [...listed].sort((a, b) => String(b.dueDate).localeCompare(String(a.dueDate))).map(x => {
    const status = effectiveStatus(x);
    const marker = { PAID: ' is-paid', OVERDUE: ' is-overdue', CANCELLED: ' is-draft' }[status] || '';
    return `<tr class="conversation-row${marker}" data-record-open="payment:${escapeHTML(x.id)}">
      <td class="id">${escapeHTML(x.number)}</td><td class="mono muted">${escapeHTML(fmtDay(x.dueDate))}</td>
      <td>${paymentPill(status)}</td><td class="num right">${fmtEUR(x.totalEur)}</td></tr>`;
  }).join('');
  const monthLive = listed.filter(x => x.status !== 'CANCELLED');
  const monthNote = month && listed.length
    ? `<p class="hint">${escapeHTML(t.monthPaymentsSummary({ month: monthName, n: monthLive.length, total: fmtEUR(sumBy(monthLive, 'totalEur')) }))}</p>` : '';
  const payments = !hasModule('payments') ? ''
    : listed.length
      ? monthBar + monthNote + recordTable([[pt.thNumber], [pt.thDueDate], [pt.thStatus], [pt.thTotal, 'right']], rows, { title: labels.payments, count: listed.length })
      : month ? monthBar + recordEmpty(t.monthPaymentsNone({ month: monthName }), null, '')
      : recordEmpty(STR.payeeNoPayments, p.archivedAt ? null : 'payment', t.addPayment);
  body.innerHTML = kind === 'employee'
    ? employeeRecordHtml(r, { since, cells, attention, inUse, payments, pendingSubs, work, assigned, today, month: { key: month, name: monthName, bar: monthBar } })
    : supplierRecordHtml(r, { since, cells, attention, payments });
  const here = () => payeeTrailEntry(kind, p, r.tab);
  $('[data-record-edit]', body)?.addEventListener('click', () => openFrom(here(), () => cfg.edit(p)));
  $$('[data-record-tab]', body).forEach(b => b.addEventListener('click', () => {
    r.tab = b.dataset.recordTab;
    renderPayeeRecord();
    $('[data-record-tab].is-on', body)?.focus();
  }));
  const setArchivedAt = archivedAt => { r.payee = { ...p, archivedAt }; renderPayeeRecord(); refreshDirectory(cfg.path); };
  $('[data-record-remove]', body)?.addEventListener('click', () => removeDirectoryRecord(cfg.path, p, {
    inUse,
    ...(kind === 'employee'
      ? { archiveBody: t.deactivateBody, archiveTitle: t.deactivateTitle({ name: p.name }), archiveOk: t.deactivate, archivedToast: t.deactivated }
      : { archiveBody: STR.payeeArchiveBody }),
    onDeleted: () => { closeDrawer({ dismissed: true }); refreshDirectory(cfg.path); },
    onArchived: setArchivedAt,
  }));
  $('[data-record-restore]', body)?.addEventListener('click', () => restoreDirectoryRecord(cfg.path, p, () => setArchivedAt(null)));
  $('[data-employee-deactivate]', body)?.addEventListener('click', () => setEmployeeActive(p, false, setArchivedAt));
  $('[data-employee-reactivate]', body)?.addEventListener('click', () => setEmployeeActive(p, true, setArchivedAt));
  $$('[data-record-open]', body).forEach(el => el.addEventListener('click', () => {
    const [type, id] = el.dataset.recordOpen.split(':');
    openFrom(here(), () => {
      if (type === 'document') {
        const doc = r.documents?.documents.find(d => d.id === id);
        return doc ? openSupplierDocumentForm(p, doc) : undefined;
      }
      return type === 'submission' ? openSubmissionDetail(id) : type === 'service' ? openServiceDetail(id) : openPaymentDetail(id);
    });
  }));
  $$('[data-record-act]', body).forEach(b => b.addEventListener('click', () => openFrom(here(), () => {
    const act = b.dataset.recordAct;
    if (act === 'services') return cfg.edit(p);
    if (act === 'employee-service') return openServiceForm(null, undefined, p.id);
    if (act === 'document') return openSupplierDocumentForm(p);
    return cfg.pay(p);
  })));
  if (kind === 'supplier' && r.tab === 'documents') wireSupplierDocuments(body, r, here);
  $('[data-employee-access]', body)?.addEventListener('click', () => openFrom(here(), () => openEmployeeAccessForm(p, r.access)));
  $('[data-employee-report]', body)?.addEventListener('click', () => openFrom(here(), () => openEmployeeReportForm(p)));
  $$('[data-record-month-mode]', body).forEach(b => b.addEventListener('click', () => {
    setRecordMonth(r, b.dataset.recordMonthMode === 'month' ? currentPeriodKey('month') : '', `[data-record-month-mode="${b.dataset.recordMonthMode}"]`);
  }));
  $$('[data-record-month-nav]', body).forEach(b => b.addEventListener('click', () => {
    const dir = b.dataset.recordMonthNav;
    setRecordMonth(r, dir === 'current' ? currentPeriodKey('month') : shiftPeriodKey(r.month, 'month', dir === 'prev' ? -1 : 1), `[data-record-month-nav="${dir}"]:not([disabled])`);
  }));
  if (kind === 'employee' && r.time) {
    window.TimesheetsUI.wireRecord(body, p, here(), async () => {
      r.time = await window.TimesheetsUI.loadRecord(p.id);
      renderPayeeRecord();
    });
  }
}

// The employee's record, as the design draws it: a bar (call, edit, deactivate), then tabs: Profile (the fields,
// the app sign-in and what needs attention), then services, timesheet, registered services and payments, as the
// company's modules have them.
function employeeRecordHtml(r, { since, cells, attention, inUse, payments, pendingSubs, work, assigned, today, month }) {
  const p = r.payee;
  const t = CRM.employees;
  const tabs = [['profile', t.recordProfile, 0]];
  if (assigned) tabs.push(['services', labels.services, r.services.length]);
  if (r.time) tabs.push(['time', labels.timesheets, 0]);
  if (work) tabs.push(['work', SUB.registeredTitle, r.submissions.length]);
  if (hasModule('payments')) tabs.push(['payments', labels.payments, r.payments.length]);
  if (!tabs.some(([id]) => id === r.tab)) r.tab = 'profile';
  const status = p.archivedAt ? `<span class="pill">${escapeHTML(t.viewInactive)}</span>`
    : pendingSubs.length ? `<span class="pill pill--warn">${escapeHTML(SUB.toApproveN({ n: pendingSubs.length }))}</span>`
    : `<span class="pill pill--ok">${escapeHTML(t.viewActive)}</span>`;
  const profile = `<div class="record__stack">
    ${recordFieldsHtml([
      [t.thStatus, status],
      p.role ? [t.thRole, escapeHTML(p.role)] : null,
      [t.thPhone, `<span class="mono">${escapeHTML(p.phone)}</span>`],
      p.email ? [t.formEmail, `<a href="mailto:${escapeHTML(p.email)}">${escapeHTML(p.email)}</a>`] : null,
      p.birthDate ? [t.formBirthDate, escapeHTML(STR.employeeBorn({ date: fmtDayKey(p.birthDate.slice(0, 10), { dateStyle: 'medium' }), age: ageOn(p.birthDate) }))] : null,
      p.address ? [t.formAddress, `<a href="${escapeHTML(mapsHref(p.address))}" target="_blank" rel="noopener">${escapeHTML(p.address)}</a>`] : null,
      p.taxId ? [t.formTaxId, `<span class="mono">${escapeHTML(p.taxId)}</span>`] : null,
      ...kpiFieldRows(cells),
    ])}
    <p class="record-card__since">${escapeHTML(since)}</p>
    ${employeePortalOn() ? employeeAccessHtml(p, r.access) : ''}
    ${recordAttentionHtml(attention)}
  </div>`;
  const pane = {
    services: () => employeeServicesHtml(r.services, today, !p.archivedAt, { month: month.key, monthName: month.name, rows: r.monthRows, bar: month.bar }),
    time: () => window.TimesheetsUI.recordHtml(p, r.time),
    // With nothing registered and no sign-in yet, that section draws nothing; its tab says so instead.
    work: () => employeeWorkHtml(r.submissions, r.access) || recordEmpty(SUB.noneYet, null, ''),
    payments: () => payments,
  }[r.tab]?.() ?? profile;
  // The services tab has its own foot (add a service, the report).
  const foot = hasModule('payments') && !p.archivedAt && r.tab !== 'services' ? recordFootHtml([['payment', t.addPayment]]) : '';
  return `
    ${recordBarHtml({
      name: p.name,
      contact: contactButtons(p.phone, p.email ? `<a class="btn btn--sm" href="mailto:${escapeHTML(p.email)}">${escapeHTML(t.formEmail)}</a>` : ''),
      end: `<button class="btn btn--sm btn--ghost" type="button" data-record-edit>${escapeHTML(STR.clientEditAction)}</button>${employeeStateButtons(p, inUse)}`,
    })}
    ${p.archivedAt ? `<p class="hint hint--warn">${escapeHTML(t.inactiveSince({ date: fmtDay(p.archivedAt) }))}</p>` : ''}
    ${recordTabsHtml(tabs, r.tab)}
    <div class="record__pane" role="tabpanel">${pane}</div>
    ${foot}`;
}

// The supplier's record, like the employee's: the bar, then Profile (the fields and what needs attention), the
// services they usually do and their payments.
function supplierRecordHtml(r, { since, cells, attention, payments }) {
  const p = r.payee;
  const t = CRM.suppliers;
  const tabs = [['profile', CRM.employees.recordProfile, 0], ['services', t.servicesLabel, (p.services || []).length]];
  if (sdocOn()) tabs.push(['documents', sdocT('tab'), sdocCount(r)]);
  if (hasModule('payments')) tabs.push(['payments', labels.payments, r.payments.length]);
  if (!tabs.some(([id]) => id === r.tab)) r.tab = 'profile';
  const profile = `<div class="record__stack">
    ${recordFieldsHtml([
      p.type ? [t.thType, escapeHTML(p.type)] : null,
      [t.thPhone, `<span class="mono">${escapeHTML(p.phone)}</span>`],
      p.contactPerson ? [t.formContact, escapeHTML(p.contactPerson)] : null,
      p.address ? [t.thAddress, `<a href="${escapeHTML(mapsHref(p.address))}" target="_blank" rel="noopener">${escapeHTML(p.address)}</a>`] : null,
      p.taxId ? [CRM.employees.formTaxId, `<span class="mono">${escapeHTML(p.taxId)}</span>`] : null,
      ...kpiFieldRows(cells),
    ])}
    <p class="record-card__since">${escapeHTML(since)}</p>
    ${recordAttentionHtml(attention)}
  </div>`;
  const pane = {
    services: () => supplierServicesPanel(p) || recordEmpty(t.servicesEmpty, null, ''),
    documents: () => supplierDocumentsPane(r),
    payments: () => payments,
  }[r.tab]?.() ?? profile;
  return `
    ${recordBarHtml({
      name: p.name,
      contact: contactButtons(p.phone),
      end: `<button class="btn btn--sm btn--ghost" type="button" data-record-edit>${escapeHTML(STR.clientEditAction)}</button>${recordRemovalButton(p)}`,
    })}
    ${p.archivedAt ? `<p class="hint hint--warn">${escapeHTML(STR.recordArchivedOn({ date: fmtDay(p.archivedAt) }))}</p>` : ''}
    ${recordTabsHtml(tabs, r.tab)}
    <div class="record__pane" role="tabpanel">${pane}</div>
    ${p.archivedAt ? '' : recordFootHtml([...(hasModule('payments') ? [['payment', CRM.employees.addPayment]] : []), ...(sdocOn() ? [['document', sdocT('add')]] : [])])}`;
}

// An employee's services: to do is open work dated today or later (soonest first), done is the rest
// that isn't cancelled (latest first).
function employeeServiceSplit(services, today) {
  const day = s => (s.performedAt || s.createdAt || '').slice(0, 10);
  const live = services.filter(s => s.status !== 'CANCELLED');
  const toDo = live.filter(s => s.status === 'OPEN' && s.performedAt && day(s) >= today).sort((a, b) => day(a).localeCompare(day(b)));
  const done = live.filter(s => !toDo.includes(s)).sort((a, b) => day(b).localeCompare(day(a)));
  return { live, toDo, done };
}

// `view` is the month filter: its key ('' for all), its name, the month's rows (null while they load) and the bar.
function employeeServicesHtml(all, today, canAdd, view = {}) {
  const t = CRM.employees;
  if (!all.length) return recordEmpty(t.servicesNone, canAdd ? 'employee-service' : null, t.addService);
  const month = view.month || '';
  const services = month ? (view.rows || []) : all;
  const s = CRM.services;
  const add = canAdd ? `<button class="btn btn--sm" type="button" data-record-act="employee-service"><span class="btn__plus">+</span> ${escapeHTML(t.addService)}</button>` : '';
  const foot = `<div class="drawer__foot record__foot">${add}<button class="btn btn--sm btn--ghost" type="button" data-employee-report>${escapeHTML(t.report)}</button></div>`;
  if (month && !view.rows) return `${view.bar}<p class="hint">${escapeHTML(CRM.loading)}</p>${foot}`;
  if (month && !services.length) return `${view.bar}${recordEmpty(t.monthServicesNone({ month: view.monthName }), null, '')}${foot}`;
  const { toDo, done } = employeeServiceSplit(services, today);
  const cancelled = services.filter(s => s.status === 'CANCELLED');
  const row = (s, pill) => `<tr class="conversation-row${s.status === 'INVOICED' ? ' is-paid' : s.status === 'CANCELLED' ? ' is-draft' : ''}" data-record-open="service:${escapeHTML(s.id)}">
      <td class="mono muted">${escapeHTML(fmtDay(s.performedAt || s.createdAt))}</td><td class="name">${escapeHTML(s.clientName || '')}</td><td><span class="svc-name" title="${escapeHTML(serviceRowText(s))}">${escapeHTML(serviceRowText(s))}</span></td>
      <td>${pill}</td><td class="num right">${fmtEUR(s.totalEur)}</td></tr>`;
  const rows = [
    ...toDo.map(s => row(s, `<span class="pill pill--info">${escapeHTML(t.scheduled)}</span>`)),
    ...[...done, ...cancelled].map(s => row(s, servicePill(s.status))),
  ].join('');
  const live = services.filter(x => x.status !== 'CANCELLED');
  const note = month ? `<p class="hint">${escapeHTML(t.monthServicesSummary({ month: view.monthName, n: live.length, total: fmtEUR(sumBy(live, 'totalEur')) }))}</p>` : '';
  return (view.bar || '') + note
    + recordTable([[s.thWhen], [s.thClient], [s.thService], [s.thStatus], [s.thTotal, 'right']], rows, { title: t.servicesTitle, count: services.length })
    + foot;
}

// All or one month, for the Services and Payments tabs. Unlike the lists' period arrows these go past the current
// month, because an employee has work scheduled and payments falling due ahead (CRM.services has the arrows' labels).
function employeeMonthBarHtml(month) {
  const t = CRM.employees;
  const s = CRM.services;
  const chip = (mode, label, on) => `<button class="chip${on ? ' is-on' : ''}" type="button" aria-pressed="${on}" data-record-month-mode="${mode}">${escapeHTML(label)}</button>`;
  const nav = month ? `<div class="period-nav">
      <button class="btn btn--sm" type="button" aria-label="${escapeHTML(s.periodPrev)}" data-record-month-nav="prev">‹</button>
      <span class="period-nav__label mono">${escapeHTML(periodLabel(month, 'month'))}</span>
      <button class="btn btn--sm" type="button" aria-label="${escapeHTML(s.periodNext)}" data-record-month-nav="next">›</button>
      ${month === currentPeriodKey('month') ? '' : `<button class="btn btn--sm" type="button" data-record-month-nav="current">${escapeHTML(s.periodCurrent)}</button>`}
    </div>` : '';
  return `<div class="record__filter" role="group" aria-label="${escapeHTML(t.monthFilterAria)}">${chip('all', t.monthAll, !month)}${chip('month', t.monthMonthly, !!month)}${nav}</div>`;
}

// Picks the month ('' for all). Only the newest services load with the record, so a month's are read from the server.
function setRecordMonth(r, month, focus) {
  r.month = month;
  r.monthRows = null;
  renderPayeeRecord();
  $(focus, r.el)?.focus();
  if (!month || !r.services) return;
  const [year, mon] = month.split('-').map(Number);
  const last = String(new Date(Date.UTC(year, mon, 0)).getUTCDate()).padStart(2, '0');
  const stale = () => payeeRecord !== r || r.month !== month;
  api(`/app/api/crm/services?employeeId=${encodeURIComponent(r.payee.id)}&from=${month}-01&to=${month}-${last}`)
    .then(rows => { if (!stale()) { r.monthRows = rows || []; renderPayeeRecord(); $(focus, r.el)?.focus(); } })
    .catch(() => { if (!stale()) { r.monthRows = []; renderPayeeRecord(); toast(CRM.employees.monthLoadFailed); } });
}

// ── An employee's services report ───────────────────────────────────────────────
// The services an employee did in a week, a month or any days up to a year, printed from the browser
// (or saved as a PDF from its print dialog). The rows come from GET /crm/services?employeeId=&from=&to=.
const EMPLOYEE_REPORT_MAX_DAYS = 366;

// [from, to] of a preset period, in tenant-local day keys. Weeks start on Monday.
function employeeReportRange(preset, today = todayKey()) {
  const monday = addDayKey(today, -((dayKeyDate(today).getUTCDay() + 6) % 7));
  const monthStart = `${today.slice(0, 7)}-01`;
  const lastMonthEnd = addDayKey(monthStart, -1);
  const monthEnd = addDayKey(`${addDayKey(monthStart, 31).slice(0, 7)}-01`, -1);
  return {
    thisWeek: [monday, addDayKey(monday, 6)],
    lastWeek: [addDayKey(monday, -7), addDayKey(monday, -1)],
    thisMonth: [monthStart, monthEnd],
    lastMonth: [`${lastMonthEnd.slice(0, 7)}-01`, lastMonthEnd],
  }[preset] || null;
}

function openEmployeeReportForm(p) {
  const t = CRM.employees;
  const presets = ['thisWeek', 'lastWeek', 'thisMonth', 'lastMonth', 'custom'];
  const [from, to] = employeeReportRange('thisMonth');
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `<p class="hint">${escapeHTML(t.reportIntro)}</p>
    <div class="form__row"><label class="lbl" for="er-period">${escapeHTML(t.reportPeriod)}</label>
      <select class="sel" id="er-period">${presets.map(k => `<option value="${k}"${k === 'thisMonth' ? ' selected' : ''}>${escapeHTML(t.reportPeriods[k])}</option>`).join('')}</select></div>
    <div class="form__grid">
      <div class="form__row"><label class="lbl" for="er-from">${escapeHTML(t.reportFrom)}</label><input class="inp inp--mono" id="er-from" type="date" required value="${from}" /></div>
      <div class="form__row"><label class="lbl" for="er-to">${escapeHTML(t.reportTo)}</label><input class="inp inp--mono" id="er-to" type="date" required value="${to}" /></div>
    </div>
    <label class="form__check"><input type="checkbox" id="er-todo" /> ${escapeHTML(t.reportScheduled)}</label>
    <label class="form__check"><input type="checkbox" id="er-values" checked /> ${escapeHTML(t.reportValues)}</label>
    <div class="report-preview">
      <p class="lbl">${escapeHTML(t.reportPreview)}</p>
      <iframe class="report-preview__frame" title="${escapeHTML(t.reportPreview)}" sandbox></iframe>
      <p class="hint report-preview__status" role="status" aria-live="polite"></p>
    </div>
    <div class="drawer__foot"><button class="btn btn--ghost" type="button" data-close>${escapeHTML(STR.cancel)}</button><button class="btn btn--accent" type="submit" disabled>${escapeHTML(t.reportPrint)}</button></div>`;
  bindDrawerClose(form);
  const period = $('#er-period', form);
  const frame = $('.report-preview__frame', form);
  const status = $('.report-preview__status', form);
  const printBtn = $('button[type=submit]', form);
  let shown = null;      // the document in the preview, which is what Print prints
  let loaded = null;     // { start, end, rows }: the last range read, so the options redraw without asking again
  let latest = 0;
  const say = text => { status.textContent = text; status.hidden = !text; };
  // The preview follows the options: the services of a new range are read, the checkboxes redraw what was read.
  const refresh = async () => {
    const start = $('#er-from', form).value;
    const end = $('#er-to', form).value;
    const mine = ++latest;
    shown = null;
    printBtn.disabled = true;
    if (!start || !end || end < start) return say(t.reportBadRange);
    if ((dayKeyDate(end) - dayKeyDate(start)) / 86400000 >= EMPLOYEE_REPORT_MAX_DAYS) return say(t.reportTooLong);
    if (!loaded || loaded.start !== start || loaded.end !== end) {
      say(t.reportPreparing);
      try {
        const rows = await api(`/app/api/crm/services?employeeId=${encodeURIComponent(p.id)}&from=${start}&to=${end}`);
        if (mine !== latest) return;
        loaded = { start, end, rows: rows || [] };
      } catch {
        if (mine === latest) say(t.reportFailed);
        return;
      }
    }
    shown = employeeReportHtml(p, loaded.rows, start, end, { toDo: $('#er-todo', form).checked, values: $('#er-values', form).checked });
    frame.srcdoc = shown;
    say('');
    printBtn.disabled = false;
  };
  let wait = 0;
  const refreshSoon = () => { clearTimeout(wait); wait = setTimeout(refresh, 300); };
  period.addEventListener('change', () => {
    const range = employeeReportRange(period.value);
    if (!range) return;
    [$('#er-from', form).value, $('#er-to', form).value] = range;
    refresh();
  });
  ['#er-from', '#er-to'].forEach(sel => $(sel, form).addEventListener('input', () => { period.value = 'custom'; refreshSoon(); }));
  ['#er-todo', '#er-values'].forEach(sel => $(sel, form).addEventListener('change', refresh));
  form.addEventListener('submit', e => {
    e.preventDefault();
    if (shown) printHtmlDocument(shown);
  });
  openDrawer(t.reportTitle, form, true, { eyebrow: p.name });
  refresh();
}

// The printable page: who, when, the figures, the services by title, and every service day by day.
// The report is its own document, outside the amounts blur: its amounts carry no marks.
const reportEur = n => plainMoney(fmtEUR(n));

function employeeReportHtml(p, services, from, to, opts) {
  const t = CRM.employees;
  const s = CRM.services;
  const today = todayKey();
  const day = x => (x.performedAt ? x.performedAt.slice(0, 10) : localDay(x.createdAt));
  const { toDo, done } = employeeServiceSplit(services, today);
  const rows = [...done, ...(opts.toDo ? toDo : [])].sort((a, b) => day(a).localeCompare(day(b)));
  const scheduled = new Set(toDo);
  const total = sumBy(rows, 'totalEur');
  const byTitle = new Map();
  for (const x of rows) {
    // Lines grouped by title (the part before " - "), as Home's Service insights count them.
    const lines = x.items && x.items.length ? x.items : [{ description: x.name, quantity: 1, unitPriceEur: x.totalEur }];
    for (const line of lines) {
      const title = String(line.description || x.name).split(' - ')[0].trim() || x.name;
      const key = foldText(title);
      const group = byTitle.get(key) || { title, times: 0, eur: 0 };
      group.times += 1;
      group.eur += Math.round(Number(line.quantity || 0) * Number(line.unitPriceEur || 0) * 100) / 100;
      byTitle.set(key, group);
    }
  }
  const groups = [...byTitle.values()].sort((a, b) => b.times - a.times || b.eur - a.eur);
  const long = { day: 'numeric', month: 'long', year: 'numeric' };
  const period = from === to ? fmtDayKey(from, long) : `${fmtDayKey(from, long)} – ${fmtDayKey(to, long)}`;
  const status = x => (scheduled.has(x) ? t.scheduled : serviceStatusLabel(x.status));
  const money = opts.values;
  const facts = [
    [t.reportServices, String(rows.length)],
    ...(money ? [[t.reportValue, reportEur(total)]] : []),
    [t.reportClients, String(new Set(rows.map(x => x.clientId)).size)],
    [t.reportDays, String(new Set(rows.map(day)).size)],
  ];
  const who = [p.role, p.taxId ? STR.clientTaxIdShort({ id: p.taxId }) : ''].filter(Boolean).join(' · ');
  const body = !rows.length ? `<p class="none">${escapeHTML(t.reportNone)}</p>` : `
    <h2>${escapeHTML(t.reportByService)}</h2>
    <table><thead><tr><th>${escapeHTML(s.thService)}</th><th class="num">${escapeHTML(t.reportTimes)}</th>${money ? `<th class="num">${escapeHTML(s.thTotal)}</th>` : ''}</tr></thead>
      <tbody>${groups.map(g => `<tr><td>${escapeHTML(g.title)}</td><td class="num">${g.times}</td>${money ? `<td class="num">${reportEur(g.eur)}</td>` : ''}</tr>`).join('')}</tbody></table>
    <h2>${escapeHTML(t.reportDetail)}</h2>
    <table><thead><tr><th>${escapeHTML(s.thWhen)}</th><th>${escapeHTML(s.thClient)}</th><th>${escapeHTML(s.thService)}</th><th>${escapeHTML(s.thStatus)}</th>${money ? `<th class="num">${escapeHTML(s.thTotal)}</th>` : ''}</tr></thead>
      <tbody>${rows.map(x => `<tr><td class="nowrap">${escapeHTML(fmtDay(day(x)))}</td><td>${escapeHTML(x.clientName || '')}</td><td>${escapeHTML(serviceRowText(x))}</td><td>${escapeHTML(status(x))}</td>${money ? `<td class="num">${reportEur(x.totalEur)}</td>` : ''}</tr>`).join('')}</tbody>
      ${money ? `<tfoot><tr><td colspan="4">${escapeHTML(t.reportTotal)}</td><td class="num">${reportEur(total)}</td></tr></tfoot>` : ''}</table>`;
  return `<!doctype html><html lang="${escapeHTML(uiLocale())}"><head><meta charset="utf-8" />
    <title>${escapeHTML(t.reportDocTitle({ name: p.name, period }))}</title>
    <style>
      :root { --ink: #111318; --soft: #475467; --muted: #667085; --rule: #e4e7ec; --surface: #f4f6f8; }
      @page { size: A4; margin: 16mm 14mm; }
      @media screen { body { padding: 10mm 12mm; } }
      * { box-sizing: border-box; }
      body { margin: 0; font: 10pt/1.45 system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif; color: var(--ink); background: #fff; }
      header { display: flex; justify-content: space-between; gap: 16px; border-bottom: 1.5pt solid var(--ink); padding-bottom: 8px; }
      .company { font-weight: 700; font-size: 12pt; }
      .printed { color: var(--muted); font-size: 8.5pt; text-align: right; }
      h1 { font-size: 17pt; margin: 18px 0 2px; }
      .who { margin: 0; font-size: 11pt; }
      .meta { margin: 2px 0 0; color: var(--soft); }
      .facts { display: grid; grid-template-columns: repeat(${facts.length}, 1fr); gap: 8px; margin: 16px 0 8px; }
      .fact { background: var(--surface); border-radius: 6px; padding: 8px 10px; }
      .fact span { display: block; color: var(--muted); font-size: 7.5pt; text-transform: uppercase; letter-spacing: .04em; }
      .fact b { font-size: 13pt; }
      h2 { font-size: 10.5pt; margin: 18px 0 6px; }
      table { width: 100%; border-collapse: collapse; }
      th { text-align: left; font-size: 7.5pt; text-transform: uppercase; letter-spacing: .04em; color: var(--soft); background: var(--surface); padding: 5px 6px; }
      td { padding: 5px 6px; border-bottom: .5pt solid var(--rule); vertical-align: top; }
      tr { break-inside: avoid; }
      tfoot td { font-weight: 700; border-bottom: 0; border-top: 1pt solid var(--ink); }
      .num { text-align: right; white-space: nowrap; font-variant-numeric: tabular-nums; }
      .nowrap { white-space: nowrap; }
      .none { color: var(--muted); margin-top: 24px; }
      .sign { display: flex; gap: 32px; margin-top: 48px; break-inside: avoid; }
      .sign div { flex: 1; border-top: .75pt solid var(--ink); padding-top: 4px; color: var(--soft); font-size: 8.5pt; }
    </style></head><body>
    <header><span class="company">${escapeHTML(state.me?.tenant?.name || '')}</span><span class="printed">${escapeHTML(t.reportPrinted({ date: fmtDayKey(today, long) }))}</span></header>
    <h1>${escapeHTML(t.reportTitle)}</h1>
    <p class="who"><b>${escapeHTML(p.name)}</b>${who ? ` · ${escapeHTML(who)}` : ''}</p>
    <p class="meta">${escapeHTML(t.reportPeriod)}: ${escapeHTML(period)}</p>
    <div class="facts">${facts.map(([label, value]) => `<div class="fact"><span>${escapeHTML(label)}</span><b>${escapeHTML(value)}</b></div>`).join('')}</div>
    ${body}
    <div class="sign"><div>${escapeHTML(t.reportSignEmployee)}</div><div>${escapeHTML(t.reportSignCompany)}</div></div>
  </body></html>`;
}

// Prints a whole HTML document from a hidden frame, so the dashboard stays as it is.
function printHtmlDocument(html) {
  const frame = document.createElement('iframe');
  frame.className = 'print-frame';
  frame.setAttribute('aria-hidden', 'true');
  frame.addEventListener('load', () => {
    const win = frame.contentWindow;
    win.addEventListener('afterprint', () => setTimeout(() => frame.remove(), 0));
    win.focus();
    win.print();
  }, { once: true });
  frame.srcdoc = html;
  document.body.appendChild(frame);
}

// Employees are deactivated rather than archived: off the lists and pickers, sign-in refused, history kept.
// One with history can only be deactivated, so Delete shows only when nothing refers to them.
function employeeStateButtons(p, inUse) {
  const t = CRM.employees;
  return p.archivedAt
    ? `<button class="btn btn--sm btn--ghost" type="button" data-employee-reactivate>${escapeHTML(t.reactivate)}</button>`
    : `<button class="btn btn--sm btn--ghost" type="button" data-employee-deactivate>${escapeHTML(t.deactivate)}</button>${inUse ? '' : recordRemovalButton(p)}`;
}

async function setEmployeeActive(p, active, onChanged) {
  const t = CRM.employees;
  if (!active && !await confirmDialog({ title: t.deactivateTitle({ name: p.name }), body: t.deactivateBody, okLabel: t.deactivate, danger: false })) return;
  try {
    const res = await api(`/app/api/crm/employees/${encodeURIComponent(p.id)}/${active ? 'restore' : 'archive'}`, { method: 'POST' });
    toast(active ? t.reactivated : t.deactivated);
    onChanged(active ? null : res.archivedAt);
  } catch (err) { if (err?.message !== 'unauthorized') toast(STR.recordRemoveFailed); }
}

// A supplier's usual services, which a new payment to them offers as lines.
function supplierServicesPanel(p) {
  const t = CRM.suppliers;
  const list = p.services || [];
  if (!list.length) return p.archivedAt ? '' : recordEmpty(t.servicesEmpty, 'services', t.servicesAddFromRecord);
  const rows = list.map(s => `<tr>
    <td class="name">${escapeHTML(s.description)}</td>
    <td class="mono muted">${escapeHTML(s.unit || '')}</td>
    <td class="num right">${s.unitPriceEur == null ? `<span class="muted">${escapeHTML(t.servicePriceVaries)}</span>` : fmtEUR(s.unitPriceEur)}</td>
  </tr>`).join('');
  return recordTable([[t.serviceCol], [STR.lineColUnit], [t.servicePriceCol, 'right']], rows, { title: t.servicesLabel, count: list.length });
}

// The services a supplier usually does: description, unit and price (empty when it changes from job to
// job). A new payment to the supplier offers them as lines.
function supplierServicesField(services) {
  const t = CRM.suppliers;
  const removeIcon = '<svg width="12" height="12" viewBox="0 0 16 16"><path d="M3 3 L13 13 M13 3 L3 13" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/></svg>';
  const html = `
    <div class="lines-field">
      <div class="lbl" id="sf-services-label">${escapeHTML(t.servicesLabel)} <span class="opt">${escapeHTML(STR.optional)}</span></div>
      <div class="lines lines--services" role="group" aria-labelledby="sf-services-label">
        <div class="lines__head"><span>${escapeHTML(t.serviceCol)}</span><span>${escapeHTML(STR.lineColUnit)}</span><span>${escapeHTML(t.servicePriceCol)}</span><span></span></div>
        <div id="sf-services"></div>
        <p class="lines__empty" id="sf-services-empty">${escapeHTML(t.servicesEmpty)}</p>
        <div class="lines__foot"><button class="btn btn--sm btn--ghost" type="button" id="sf-add-service">${escapeHTML(t.serviceAdd)}</button></div>
      </div>
      <p class="hint">${escapeHTML(t.servicesHint)}</p>
    </div>`;
  const collect = form => $$('#sf-services .line', form).map(row => {
    const price = $('[data-k="unitPriceEur"]', row).value;
    return {
      description: $('[data-k="description"]', row).value.trim(),
      unit: $('[data-k="unit"]', row).value.trim(),
      unitPriceEur: price === '' ? null : Number(price),
    };
  }).filter(s => s.description);
  const wire = form => {
    const body = $('#sf-services', form);
    const empty = () => { $('#sf-services-empty', form).hidden = !!body.children.length; };
    const addRow = (s = {}) => {
      const row = document.createElement('div');
      row.className = 'line';
      row.innerHTML = `
        <input type="text" data-k="description" maxlength="200" autocomplete="off" aria-label="${escapeHTML(t.serviceCol)}" placeholder="${escapeHTML(t.servicePh)}" value="${escapeHTML(s.description || '')}" />
        <input type="text" data-k="unit" class="num" maxlength="20" aria-label="${escapeHTML(STR.lineColUnit)}" placeholder="${escapeHTML(STR.lineUnitPh)}" value="${escapeHTML(s.unit || '')}" />
        <input type="number" data-k="unitPriceEur" class="num" min="0" step="0.01" aria-label="${escapeHTML(t.servicePriceCol)}" placeholder="${escapeHTML(t.servicePricePh)}" value="${s.unitPriceEur ?? ''}" />
        <button type="button" class="l-rm" title="${escapeHTML(STR.lineRemove)}" aria-label="${escapeHTML(STR.lineRemove)}">${removeIcon}</button>`;
      $('.l-rm', row).addEventListener('click', () => { row.remove(); empty(); });
      body.appendChild(row);
      empty();
      return row;
    };
    (services || []).forEach(addRow);
    empty();
    $('#sf-add-service', form).addEventListener('click', () => $('[data-k="description"]', addRow()).focus());
  };
  return { html, wire, collect };
}

// `opts.prefill` and `opts.onSaved(supplier)` work as on the client form.
async function openSupplierForm(supplier, opts = {}) {
  const t = CRM.suppliers;
  const editing = supplier && supplier.id ? supplier : null;
  const values = editing || opts.prefill || {};
  const services = supplierServicesField(editing?.services);
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__row"><label class="lbl" for="sf-name">${escapeHTML(t.formName)} <span class="req">●</span></label>
      <input class="inp" id="sf-name" required placeholder="${escapeHTML(t.phName)}" value="${escapeHTML(values.name || '')}" /></div>
    <div class="form__row"><label class="lbl" for="sf-type">${escapeHTML(t.formType)}</label>
      <input class="inp" id="sf-type" list="sf-type-options" maxlength="60" autocomplete="off" placeholder="${escapeHTML(t.phType)}" value="${escapeHTML(values.type || '')}" />
      <datalist id="sf-type-options">${supplierTypes(state.suppliers || []).map(v => `<option value="${escapeHTML(v)}"></option>`).join('')}</datalist></div>
    <div class="form__row"><label class="lbl" for="sf-phone">${escapeHTML(t.formPhone)} <span class="req">●</span></label>
      <input class="inp inp--mono" id="sf-phone" required placeholder="${escapeHTML(t.phPhone)}" value="${escapeHTML(values.phone || '')}" /></div>
    <div class="form__row"><label class="lbl" for="sf-contact">${escapeHTML(t.formContact)}</label>
      <input class="inp" id="sf-contact" maxlength="120" autocomplete="off" placeholder="${escapeHTML(t.phContact)}" value="${escapeHTML(values.contactPerson || '')}" /></div>
    <div class="form__row"><label class="lbl" for="sf-address">${escapeHTML(t.formAddress)}</label>
      <input class="inp" id="sf-address" placeholder="${escapeHTML(t.phAddress)}" value="${escapeHTML(values.address || '')}" /></div>
    ${services.html}
    <div class="actions">
      <button class="btn btn--primary" type="submit">${escapeHTML(editing ? STR.clientSaveChanges : t.save)}</button>
      ${editing ? `<button class="btn btn--ghost" type="button" data-form-cancel>${escapeHTML(STR.cancel)}</button>` : ''}
    </div>`;
  services.wire(form);
  $('[data-form-cancel]', form)?.addEventListener('click', () => closeDrawer());
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const name = $('#sf-name', form).value.trim();
    const phone = $('#sf-phone', form).value.trim();
    const address = $('#sf-address', form).value.trim() || undefined;
    const type = $('#sf-type', form).value.trim();
    const contactPerson = $('#sf-contact', form).value.trim();
    if (!name || !phone) return toast(t.validate);
    const payload = { name, phone, address, type, contactPerson, services: services.collect(form) };
    if (payload.services.some(s => !(s.unitPriceEur == null || s.unitPriceEur >= 0))) return toast(t.err_service_price_invalid);
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      if (editing) {
        await api(`/app/api/crm/suppliers/${encodeURIComponent(editing.id)}`, { method: 'PATCH', body: JSON.stringify(payload) });
        closeDrawer();
        await loadModule('suppliers');
        render();
        toast(t.updated);
      } else {
        const created = await api('/app/api/crm/suppliers', { method: 'POST', body: JSON.stringify(payload) });
        closeDrawer();
        if (opts.onSaved) { toast(t.created); return opts.onSaved(created); }
        await loadModule('suppliers');
        toast(t.created);
        if (hasModule('payments') && state.active === 'payments') return openPaymentForm(created.id);
        render();
        openPayeeDrawer('supplier', created);
      }
    } catch (err) {
      btn.disabled = false;
      // `t` is the catalog's own object, so an unknown key reads as undefined.
      toast(err?.code === 'phone_taken' ? STR.supplierPhoneTaken : (err?.code && t[`err_${err.code}`]) || t.saveFailed);
    }
  });
  openDrawer(editing ? t.editTitle : t.formTitle, form, false, { page: true });
}

async function openEmployeeForm(employee) {
  const t = CRM.employees;
  const editing = employee && employee.id ? employee : null;
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      <div class="form__row form__row--full"><label class="lbl" for="ef-name">${escapeHTML(t.formName)} <span class="req">●</span></label>
        <input class="inp" id="ef-name" required placeholder="${escapeHTML(t.phName)}" value="${escapeHTML(editing?.name || '')}" /></div>
      <div class="form__row"><label class="lbl" for="ef-phone">${escapeHTML(t.formPhone)} <span class="req">●</span></label>
        <input class="inp inp--mono" id="ef-phone" required placeholder="${escapeHTML(t.phPhone)}" value="${escapeHTML(editing?.phone || '')}" /></div>
      <div class="form__row"><label class="lbl" for="ef-role">${escapeHTML(t.formRole)}</label>
        <input class="inp" id="ef-role" placeholder="${escapeHTML(t.phRole)}" value="${escapeHTML(editing?.role || '')}" /></div>
      <div class="form__row form__row--full"><label class="lbl" for="ef-email">${escapeHTML(t.formEmail)}</label>
        <input class="inp" id="ef-email" type="email" maxlength="254" autocomplete="off" spellcheck="false" placeholder="${escapeHTML(t.phEmail)}" value="${escapeHTML(editing?.email || '')}" /></div>
      <div class="form__row"><label class="lbl" for="ef-birth">${escapeHTML(t.formBirthDate)}</label>
        <input class="inp inp--mono" id="ef-birth" type="date" min="1900-01-01" max="${todayKey()}" value="${escapeHTML((editing?.birthDate || '').slice(0, 10))}" /></div>
      <div class="form__row"><label class="lbl" for="ef-tax">${escapeHTML(t.formTaxId)}</label>
        <input class="inp inp--mono" id="ef-tax" maxlength="32" autocomplete="off" placeholder="${escapeHTML(STR.clientPhTaxId)}" value="${escapeHTML(editing?.taxId || '')}" /></div>
      <div class="form__row form__row--full"><label class="lbl" for="ef-address">${escapeHTML(t.formAddress)}</label>
        <input class="inp" id="ef-address" maxlength="300" autocomplete="off" placeholder="${escapeHTML(t.phAddress)}" value="${escapeHTML(editing?.address || '')}" /></div>
    </div>
    <div class="actions">
      <button class="btn btn--primary" type="submit">${escapeHTML(editing ? STR.clientSaveChanges : t.save)}</button>
      ${editing ? `<button class="btn btn--ghost" type="button" data-form-cancel>${escapeHTML(STR.cancel)}</button>` : ''}
    </div>`;
  $('[data-form-cancel]', form)?.addEventListener('click', () => closeDrawer());
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const val = sel => $(sel, form).value.trim();
    const payload = {
      name: val('#ef-name'), phone: val('#ef-phone'), role: val('#ef-role') || undefined,
      birthDate: val('#ef-birth'), taxId: val('#ef-tax'), address: val('#ef-address'), email: val('#ef-email'),
    };
    if (!payload.name || !payload.phone) return toast(t.validate);
    if (payload.email && !EMAIL_SHAPE.test(payload.email)) return toast(t.invalidEmail);
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      const saved = editing
        ? await api(`/app/api/crm/employees/${encodeURIComponent(editing.id)}`, { method: 'PATCH', body: JSON.stringify(payload) })
        : await api('/app/api/crm/employees', { method: 'POST', body: JSON.stringify(payload) });
      closeDrawer();
      await loadModule('employees');
      render();
      toast(editing ? t.updated : t.created);
      if (!editing) openPayeeDrawer('employee', saved);
    } catch (err) {
      btn.disabled = false;
      toast(err?.code === 'phone_taken' ? STR.employeePhoneTaken : err?.code === 'invalid_birth_date' ? t.invalidBirthDate : err?.code === 'invalid_email' ? t.invalidEmail : t.saveFailed);
    }
  });
  openDrawer(editing ? t.editTitle : t.formTitle, form, false, { page: true });
}
