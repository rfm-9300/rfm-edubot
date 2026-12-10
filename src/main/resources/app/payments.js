/* Payments (/app → Payments): what the company pays its suppliers and employees. The list, the payment
   form, and a payment's detail: marking it paid, the client and project an expense was for, cancelling and
   deleting. A bill can repeat (weekly to yearly, 2 to 24 payments made at once as a series), and the list can be
   narrowed to the payments due in one month. */

// The statuses the list shows and filters by. Nothing flips a payment to OVERDUE on the server, so one past its due
// date is overdue here (as on Home), and one still to pay but due after next month is SCHEDULED: a repeating bill
// makes its payments upfront, and its later months would otherwise fill Pending.
const PAYMENT_LIST_STATUSES = ['PENDING', 'OVERDUE', 'SCHEDULED', 'PAID', 'CANCELLED'];
// The last month Pending covers ('YYYY-MM'): next month, in the company's calendar.
const paymentPendingUntil = () => shiftPeriodKey(todayKey().slice(0, 7), 'month', 1);
function paymentListStatus(p, until = paymentPendingUntil()) {
  const status = effectiveStatus(p);
  return status === 'PENDING' && String(p.dueDate || '').slice(0, 7) > until ? 'SCHEDULED' : status;
}

// How often a bill can repeat and how many payments it makes: the server's PaymentRecurrence says the same.
const REPEAT_EVERY = ['weekly', 'monthly', 'quarterly', 'yearly'];
const REPEAT_MIN = 2;
const REPEAT_MAX = 24;

// The due dates of a bill that repeats. Each is counted from the first, as the server does, so one due on
// the 31st falls on a short month's last day and goes back to the 31st after it.
function paymentDueDates(first, every, times) {
  const months = { monthly: 1, quarterly: 3, yearly: 12 }[every];
  return Array.from({ length: times }, (_, n) => (every === 'weekly' ? addDayKey(first, n * 7) : addMonthsKey(first, n * months)));
}

// `opts.items`, `opts.dueDate` and `opts.notes` start it from a bill someone received, `opts.projectId` for a
// project; `opts.onSaved(payment)` runs after it is created instead of showing the payments list.
async function openPaymentForm(presetSupplierId, presetEmployeeId, presetClient = null, opts = {}) {
  const t = CRM.payments;
  const employeesOn = hasModule('employees');
  const clientsOn = hasModule('clients');
  const projectsOn = hasModule('projects');
  let suppliers, employees, catalog, clients;
  try {
    suppliers = await api('/app/api/crm/suppliers');
    employees = employeesOn ? await api('/app/api/crm/employees').catch(() => state.employees || []) : [];
    catalog = hasModule('catalog') ? await api('/app/api/crm/standard-items').catch(() => state.catalog || []) : (state.catalog || []);
    clients = clientsOn ? withClient(await api('/app/api/crm/clients').catch(() => state.clients || []), presetClient) : [];
    if (projectsOn) await ensureBuildingProjects().catch(() => {});
  } catch { return toast(t.saveFailed); }
  state.suppliers = suppliers;
  if (employeesOn) state.employees = employees;
  if (!suppliers.length && !employees.length) {
    toast(employeesOn ? t.needPayee : t.needSupplier);
    return openSupplierForm();
  }
  let payee = presetEmployeeId ? 'employee' : 'supplier';
  if (!presetSupplierId && !presetEmployeeId && !suppliers.length && employees.length) payee = 'employee';
  const selectedSupplier = presetSupplierId || (!presetEmployeeId ? state.filterPaymentSupplier || '' : '');
  const li = lineItemsField(catalog);
  const due = opts.dueDate || new Date(Date.now() + 14 * 86400000).toISOString().slice(0, 10);
  const kindSwitch = employeesOn
    ? `<div class="form__row form__row--full"><span class="lbl">${escapeHTML(t.payee)}</span><div class="actions">
        <button class="chip ${payee === 'supplier' ? 'is-on' : ''}" type="button" data-payee="supplier">${escapeHTML(t.paySupplier)}</button>
        <button class="chip ${payee === 'employee' ? 'is-on' : ''}" type="button" data-payee="employee">${escapeHTML(t.payEmployee)}</button>
      </div></div>`
    : '';
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <div class="form__grid">
      ${kindSwitch}
      ${supplierSelect(suppliers, selectedSupplier)}
      ${employeesOn ? employeeSelect(employees, presetEmployeeId || '') : ''}
      <div class="form__row"><label class="lbl" for="p-due">${escapeHTML(t.thDueDate)} <span class="req">●</span></label>
        <input class="inp inp--mono" id="p-due" type="date" required value="${due}" /></div>
      <div class="form__row"><label class="lbl" for="p-repeat">${escapeHTML(t.repeat)}</label>
        <select class="sel" id="p-repeat"><option value="">${escapeHTML(t.repeatNone)}</option>${REPEAT_EVERY.map(v => `<option value="${v}">${escapeHTML(t[`repeat_${v}`])}</option>`).join('')}</select></div>
      <div class="form__row" id="p-times-row" hidden><label class="lbl" for="p-times">${escapeHTML(t.repeatTimes)}</label>
        <input class="inp inp--mono" id="p-times" type="number" inputmode="numeric" min="${REPEAT_MIN}" max="${REPEAT_MAX}" step="1" value="12" /></div>
      <p class="hint form__row--full" id="p-repeat-hint" aria-live="polite" hidden></p>
      ${clientsOn ? paymentClientSelect(clients, presetClient?.id || '') : ''}
      ${projectsOn ? paymentProjectSelect(opts.projectId || '') : ''}
      <div class="form__row form__row--full" id="payee-services" hidden></div>
    </div>
    <div id="payment-lines">${li.html}</div>
    ${employeesOn ? generalPaymentFields() : ''}
    <div class="form__row form__row--full"><label class="lbl" for="p-notes">${escapeHTML(t.notes)} <span class="opt">${escapeHTML(STR.optional)}</span></label>
      <textarea class="txt" id="p-notes" placeholder="${escapeHTML(t.notesPh)}">${escapeHTML(opts.notes || '')}</textarea></div>
    <button class="btn btn--primary" type="submit">${escapeHTML(t.save)}</button>`;
  // The picked supplier's usual services, as ticks. A ticked service adds a line tagged with it, so
  // unticking removes that line and removing the line unticks it.
  let lines = null;
  const supplierServices = () => (payee === 'supplier' ? suppliers.find(s => s.id === ($('#f-supplier', form)?.value || ''))?.services || [] : []);
  const paymentLines = () => $$('#payment-lines .line', form);
  const syncServices = () => $$('[data-supplier-service]', form).forEach(box => {
    box.checked = paymentLines().some(row => row.dataset.fromService === box.dataset.supplierService);
  });
  const blankLine = row => ['description', 'quantity', 'unitPriceEur'].every(k => !$(`[data-k="${k}"]`, row).value.trim());
  const toggleService = (i, on) => {
    const s = supplierServices()[i];
    if (!lines || !s) return;
    if (on) {
      const preset = { description: s.description, quantity: 1, unit: s.unit || '', unitPriceEur: s.unitPriceEur ?? '' };
      let row = paymentLines().find(blankLine);
      if (row) Object.entries(preset).forEach(([k, v]) => { $(`[data-k="${k}"]`, row).value = v; });
      else row = lines.addRow(preset);
      row.dataset.fromService = String(i);
    } else {
      paymentLines().filter(row => row.dataset.fromService === String(i)).forEach(row => row.remove());
      if (!paymentLines().length) lines.addRow();
    }
    lines.recalc();
  };
  const renderServices = () => {
    const row = $('#payee-services', form);
    const list = supplierServices();
    row.hidden = !list.length;
    row.innerHTML = !list.length ? '' : `
      <span class="lbl" id="ps-label">${escapeHTML(t.supplierServices)}</span>
      <div class="form__checks form__checks--wide" role="group" aria-labelledby="ps-label">
        ${list.map((s, i) => `<label class="form__check"><input type="checkbox" data-supplier-service="${i}" />
          <span>${escapeHTML(s.description)}${s.unitPriceEur != null ? ` <span class="muted mono">${escapeHTML(fmtEUR(s.unitPriceEur))}${s.unit ? `/${escapeHTML(s.unit)}` : ''}</span>` : ''}</span></label>`).join('')}
      </div>
      <p class="hint">${escapeHTML(t.supplierServicesHint)}</p>`;
    $$('[data-supplier-service]', row).forEach(box => box.addEventListener('change', () => toggleService(Number(box.dataset.supplierService), box.checked)));
    syncServices();
  };
  const showPayee = kind => {
    payee = kind;
    const supplierRow = $('#payee-supplier', form);
    const employeeRow = $('#payee-employee', form);
    const lineBox = $('#payment-lines', form);
    const general = $('#payment-general', form);
    if (supplierRow) supplierRow.hidden = kind !== 'supplier';
    if (employeeRow) employeeRow.hidden = kind !== 'employee';
    if (lineBox) lineBox.hidden = kind === 'employee';
    if (general) general.hidden = kind !== 'employee';
    $$('[data-payee]', form).forEach(btn => btn.classList.toggle('is-on', btn.dataset.payee === kind));
    renderServices();
  };
  showPayee(payee);
  $$('[data-payee]', form).forEach(btn => btn.addEventListener('click', () => {
    if (btn.dataset.payee === 'supplier' && !suppliers.length) return toast(t.needSupplier);
    if (btn.dataset.payee === 'employee' && !employees.length) {
      toast(t.needEmployee);
      return openEmployeeForm();
    }
    showPayee(btn.dataset.payee);
  }));
  lines = li.wire(form, { onChange: syncServices, initial: opts.items || [] });
  // Lines the previous supplier's services added go with it.
  $('#f-supplier', form)?.addEventListener('change', () => {
    paymentLines().filter(row => row.dataset.fromService).forEach(row => row.remove());
    if (!paymentLines().length) lines.addRow();
    lines.recalc();
    renderServices();
  });
  // A bill that repeats asks how many payments to make, and says when the first and the last fall due.
  const repeatTimes = () => {
    const raw = $('#p-times', form).value.trim();
    const n = Number(raw);
    return raw && Number.isInteger(n) && n >= REPEAT_MIN && n <= REPEAT_MAX ? n : 0;
  };
  const showRepeat = () => {
    const every = $('#p-repeat', form).value;
    const first = $('#p-due', form).value;
    const n = repeatTimes();
    const hint = $('#p-repeat-hint', form);
    $('#p-times-row', form).hidden = !every;
    hint.hidden = !every || !n || !first;
    hint.textContent = hint.hidden ? '' : t.repeatHint({
      n, every: t[`repeat_${every}`].toLocaleLowerCase(uiLocale()),
      first: fmtDay(first), last: fmtDay(paymentDueDates(first, every, n).at(-1)),
    });
  };
  ['#p-repeat', '#p-times', '#p-due'].forEach(sel => $(sel, form).addEventListener(sel === '#p-repeat' ? 'change' : 'input', showRepeat));
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const dueDate = $('#p-due', form).value;
    const supplierId = $('#f-supplier', form)?.value || '';
    const employeeId = $('#f-employee', form)?.value || '';
    if (payee === 'employee') {
      if (!employeeId) return toast(t.chooseEmployee);
    } else if (!supplierId) return toast(t.chooseSupplier);
    if (!dueDate) return toast(t.enterDueDate);
    const every = $('#p-repeat', form).value;
    const times = every ? repeatTimes() : 0;
    if (every && !times) return toast(t.repeatTimesInvalid({ min: REPEAT_MIN, max: REPEAT_MAX }));
    let items;
    if (payee === 'employee') {
      const amount = Number($('#p-amount', form).value || 0);
      if (!(amount > 0)) return toast(t.enterAmount);
      const description = $('#p-desc', form).value.trim() || t.generalEntryValue;
      items = [{ description, quantity: 1, unit: '', unitPriceEur: amount }];
    } else {
      items = li.collect(form);
      if (!items.length) return toast(t.addLine);
    }
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    const clientId = $('#p-client', form)?.value || null;
    const projectId = $('#p-project', form)?.value || null;
    const body = {
      ...(payee === 'employee' ? { employeeId } : { supplierId }),
      items, dueDate, notes: $('#p-notes', form).value.trim() || null, clientId, projectId,
      ...(every && { repeatEvery: every, repeatTimes: times }),
    };
    const created = times > 1 ? t.createdMany({ n: times }) : t.created;
    try {
      const saved = await api('/app/api/crm/payments', { method: 'POST', body: JSON.stringify(body) });
      closeDrawer();
      if (opts.onSaved) { toast(created); return opts.onSaved(saved); }
      await loadModule('payments');
      render();
      toast(created);
    } catch { btn.disabled = false; toast(t.saveFailed); }
  });
  openDrawer(t.formTitle, form, true, { page: true });
}

// "3 of 12 · every month" for a payment made as one of a repeating bill.
function paymentRepeatText(p) {
  const t = CRM.payments;
  return t.repeatDetail({ n: p.seriesPosition, total: p.seriesSize, every: (t[`repeat_${p.repeatEvery}`] || '').toLocaleLowerCase(uiLocale()) });
}

function paymentColumns() {
  const t = CRM.payments;
  const canMarkPaid = p => p.status === 'PENDING' || p.status === 'OVERDUE';
  return [
    { id: 'number', label: t.thNumber, cell: p => `<td class="id">${escapeHTML(p.number)}${p.seriesId ? ` <span class="muted" title="${escapeHTML(paymentRepeatText(p))}">↻ ${p.seriesPosition}/${p.seriesSize}</span>` : ''}</td>` },
    { id: 'payee', label: t.thPayee, cell: p => `<td class="name">${escapeHTML(payeeName(p))}${p.clientName ? ` <span class="muted">· ${escapeHTML(p.clientName)}</span>` : ''}</td>` },
    { id: 'status', label: t.thStatus, cell: p => `<td>${paymentPill(paymentListStatus(p))}</td>` },
    ...tagsColumnIfUsed('payments'),
    { id: 'dueDate', label: t.thDueDate, cell: p => `<td class="mono muted">${fmtDay(p.dueDate)}</td>` },
    { id: 'total', label: t.thTotal, head: 'right', cell: p => `<td class="num">${fmtEUR(p.totalEur)}</td>` },
    { id: 'actions', label: '', pin: 'end', cell: p => `<td class="right"><div class="actions">${canMarkPaid(p) ? `<button class="btn btn--sm btn--accent" type="button" data-mark-payment="${escapeHTML(p.id)}">${escapeHTML(t.markPaid)}</button>` : ''}</div></td>` },
  ];
}

function renderPayments(root) {
  const t = CRM.payments;
  const q = state.search.toLowerCase();
  const all = state.payments || [];
  const names = new Map();
  for (const s of state.suppliers || []) names.set(s.id, s.name);
  for (const e of state.employees || []) names.set(e.id, e.name);
  for (const p of all) {
    const id = payeeId(p);
    if (id && !names.has(id)) names.set(id, payeeName(p) || id);
  }
  if (state.filterPaymentSupplier && !names.has(state.filterPaymentSupplier)) state.filterPaymentSupplier = '';
  const supplierId = state.filterPaymentSupplier || '';
  // The months payments fall due in, with this one always there, so "this month" is one tap away.
  const nowMonth = currentPeriodKey('month');
  const months = [...new Set([...all.map(p => String(p.dueDate || '').slice(0, 7)).filter(Boolean), nowMonth])].sort();
  if (state.filterPaymentMonth && !months.includes(state.filterPaymentMonth)) state.filterPaymentMonth = '';
  const month = state.filterPaymentMonth || '';
  const monthAt = months.indexOf(month);
  const scoped = (supplierId ? all.filter(p => payeeId(p) === supplierId) : all)
    .filter(p => !month || String(p.dueDate || '').startsWith(month))
    .filter(p => matchesTagFilter('payments', p.id));
  const columns = orderedColumns('payments', paymentColumns());
  const until = paymentPendingUntil();
  const statusOf = new Map(scoped.map(p => [p.id, paymentListStatus(p, until)]));
  const rowClass = p => ({ PAID: 'is-paid', OVERDUE: 'is-overdue', CANCELLED: 'is-draft' }[statusOf.get(p.id)] || '');
  const shown = scoped.filter(p => !state.filterPaymentStatus || statusOf.get(p.id) === state.filterPaymentStatus);
  const rows = shown
    .filter(p => !q || `${p.number} ${payeeName(p)} ${p.clientName || ''} ${paymentStatusLabel(statusOf.get(p.id))} ${tagsText('payments', p.id)}`.toLowerCase().includes(q))
    .map(p => `<tr class="conversation-row ${rowClass(p)}" data-payment="${escapeHTML(p.id)}">${columnCells(columns, p)}</tr>`)
    .join('');
  const totalOf = status => sumEur(scoped.filter(p => statusOf.get(p.id) === status));
  const untilMonth = capFirst(periodLabel(until, 'month'));
  const statusHint = { PENDING: t.pendingHint({ month: untilMonth }), SCHEDULED: t.scheduledHint({ month: untilMonth }) };
  const supplierOptions = [...names.entries()].sort((a, b) => String(a[1]).localeCompare(String(b[1]), uiLocale()));
  const supplierFilter = supplierOptions.length
    ? `<select class="sel" data-filter-pay-supplier aria-label="${escapeHTML(t.thPayee)}"><option value="">${escapeHTML(t.filterPayeeAll)}</option>${supplierOptions.map(([id, name]) => `<option value="${escapeHTML(id)}" ${id === supplierId ? 'selected' : ''}>${escapeHTML(name)}</option>`).join('')}</select>`
    : '';
  const step = (dir, label, glyph) => `<button class="btn btn--sm" type="button" aria-label="${escapeHTML(label)}" data-pay-month-step="${dir}"${month && months[monthAt + dir] ? '' : ' disabled'}>${glyph}</button>`;
  const monthFilter = `<span class="period-nav" role="group" aria-label="${escapeHTML(t.filterMonthAria)}">${step(-1, t.monthPrev, '‹')}`
    + `<select class="sel" data-filter-pay-month aria-label="${escapeHTML(t.filterMonthAria)}"><option value="">${escapeHTML(t.filterMonthAll)}</option>${months.map(m => `<option value="${m}" ${m === month ? 'selected' : ''}>${escapeHTML(capFirst(periodLabel(m, 'month')))}</option>`).join('')}</select>`
    + `${step(1, t.monthNext, '›')}</span>`
    + `<button class="chip ${month === nowMonth ? 'is-on' : ''}" type="button" aria-pressed="${month === nowMonth}" data-pay-month-now>${escapeHTML(t.monthCurrent)}</button>`;
  const tools = supplierFilter + tagFilterHtml('payments') + monthFilter
    + `<button class="chip ${!state.filterPaymentStatus ? 'is-on' : ''}" data-filter-pay="">${escapeHTML(t.filterAll)}</button>`
    + PAYMENT_LIST_STATUSES.map(s => `<button class="chip ${state.filterPaymentStatus === s ? 'is-on' : ''}" data-filter-pay="${s}"${statusHint[s] ? ` title="${escapeHTML(statusHint[s])}"` : ''}>${escapeHTML(paymentStatusLabel(s))}</button>`).join('')
    + columnOrderButton('payments');
  const filtered = Boolean(supplierId || month || tagFilterOf('payments') || state.filterPaymentStatus || q);
  root.innerHTML = hero(labels.payments, CRM.tabs.pagamentos.desc, statCards([
    { label: t.paid, value: fmtEUR(totalOf('PAID')) },
    { label: t.scheduled, value: fmtEUR(totalOf('SCHEDULED')), hint: statusHint.SCHEDULED },
    { label: t.pending, value: fmtEUR(totalOf('PENDING')), hint: statusHint.PENDING },
    { label: t.overdue, value: fmtEUR(totalOf('OVERDUE')) },
  ])) + crmPanel({
    title: t.ledger,
    tag: shown.length,
    tools,
    head: columnsHead(columns, 'payments'),
    rows,
    empty: filtered ? t.emptyFiltered : t.emptyTitle,
    emptyDesc: filtered ? t.emptyFilteredDesc : t.emptyDesc,
  });
  wireColumnOrder(root, 'payments', paymentColumns());
  wireTagFilter(root, 'payments');
  $$('[data-filter-pay]', root).forEach(btn => btn.addEventListener('click', () => { state.filterPaymentStatus = btn.dataset.filterPay; render(); }));
  $('[data-filter-pay-supplier]', root)?.addEventListener('change', e => { state.filterPaymentSupplier = e.target.value; render(); });
  $('[data-filter-pay-month]', root).addEventListener('change', e => { state.filterPaymentMonth = e.target.value; render(); });
  $$('[data-pay-month-step]', root).forEach(btn => btn.addEventListener('click', () => {
    state.filterPaymentMonth = months[monthAt + Number(btn.dataset.payMonthStep)] || month;
    render();
  }));
  $('[data-pay-month-now]', root).addEventListener('click', () => { state.filterPaymentMonth = month === nowMonth ? '' : nowMonth; render(); });
  $$('[data-mark-payment]', root).forEach(btn => btn.addEventListener('click', e => {
    e.stopPropagation();
    markPaymentPaid(btn.dataset.markPayment);
  }));
  $$('[data-payment]', root).forEach(r => r.addEventListener('click', e => {
    if (e.target.closest('[data-mark-payment]')) return;
    openPaymentDetail(r.dataset.payment);
  }));
}

async function markPaymentPaid(id, number = state.payments.find(p => p.id === id)?.number || '') {
  const t = CRM.payments;
  const ok = await confirmDialog({
    title: t.markPaidConfirmTitle,
    body: t.markPaidConfirmBody({ number }),
    okLabel: t.markPaid,
    danger: false,
  });
  if (!ok) return;
  try {
    await api(`/app/api/crm/payments/${encodeURIComponent(id)}/paid`, { method: 'PATCH' });
    closeDrawer();
    await loadModule('payments');
    render();
    toast(t.markedPaid({ number }));
  } catch { toast(t.markPaidFailed); }
}

// `CRM.payments` is the catalog's own object, so an unknown key reads as undefined.
const paymentErrorText = err => (err?.code && CRM.payments[`err_${err.code}`]) || CRM.payments.actionFailed;

async function reloadAfterPaymentChange() {
  await loadModule('payments').catch(() => {});
  if (state.active === 'overview') await loadModule('overview').catch(() => {});
  render();
}

async function cancelPayment(pay) {
  const t = CRM.payments;
  if (!await confirmDialog({ title: t.cancelTitle({ number: pay.number }), body: t.cancelBody, okLabel: t.cancel })) return;
  try {
    await api(`/app/api/crm/payments/${encodeURIComponent(pay.id)}/cancel`, { method: 'POST' });
    closeDrawer();
    toast(t.cancelled({ number: pay.number }));
    await reloadAfterPaymentChange();
  } catch (err) { if (err?.message !== 'unauthorized') toast(paymentErrorText(err)); }
}

async function deletePayment(pay) {
  const t = CRM.payments;
  const body = pay.status === 'PAID' ? t.deleteBodyPaid({ amount: fmtEUR(pay.totalEur) }) : t.deleteBody;
  if (!await confirmDialog({ title: t.deleteTitle({ number: pay.number }), body, okLabel: t.delete })) return;
  try {
    await api(`/app/api/crm/payments/${encodeURIComponent(pay.id)}`, { method: 'DELETE' });
    closeDrawer();
    toast(t.deleted({ number: pay.number }));
    await reloadAfterPaymentChange();
  } catch (err) { if (err?.message !== 'unauthorized') toast(paymentErrorText(err)); }
}

async function openPaymentDetail(id) {
  const t = CRM.payments;
  let pay = state.payments.find(p => p.id === id);
  try { pay = await api(`/app/api/crm/payments/${encodeURIComponent(id)}`); }
  catch { /* keep list row */ }
  if (!pay) return;
  const status = paymentListStatus(pay);
  const canMarkPaid = pay.status === 'PENDING' || pay.status === 'OVERDUE';
  const tone = { PENDING: 'warn', PAID: 'ok', OVERDUE: 'bad' }[status] || '';
  const kind = pay.supplierId ? 'supplier' : pay.employeeId ? 'employee' : '';
  const payeeKey = kind ? `${kind}:${payeeId(pay)}` : '';
  const payeeLink = !!kind && hasModule(PAYEE_KINDS[kind].module) && !linksBackTo(payeeKey);
  const clientsOn = hasModule('clients');
  const clientLink = clientsOn && !!pay.clientId && !linksBackTo(`client:${pay.clientId}`);
  const projectsOn = hasModule('projects');
  const projectLink = projectsOn && !!pay.projectId && !linksBackTo(`project:${pay.projectId}`);
  const here = { key: `payment:${pay.id}`, label: pay.number, open: () => openPaymentDetail(pay.id) };
  const form = document.createElement('div');
  form.className = 'form';
  // The document drawer, as an invoice's: its fields, its lines, then the actions in the foot, the main step last.
  form.innerHTML = `
    ${recordFieldsHtml([
      [t.thStatus, paymentPill(status)],
      [t.thPayee, docClientHtml(payeeName(pay), payeeLink)],
      [STR.detailCreated, escapeHTML(fmtDay(pay.createdAt))],
      [t.thDueDate, escapeHTML(canMarkPaid ? `${fmtDay(pay.dueDate)} · ${dueWhenText(pay.dueDate, status === 'OVERDUE')}` : fmtDay(pay.dueDate))],
      pay.status === 'PAID' && pay.paidAt ? [STR.paidOnLabel, escapeHTML(fmtDay(pay.paidAt))] : null,
      pay.seriesId ? [t.repeats, escapeHTML(paymentRepeatText(pay))] : null,
      clientsOn ? [t.client, escapeHTML(pay.clientName || t.noClient)] : null,
      projectsOn ? [t.project, escapeHTML(pay.projectLabel || t.noProject)] : null,
      [t.thTotal, recordFigureHtml(fmtEUR(pay.totalEur)), tone],
    ])}
    ${docLinesHtml(pay.items, pay.totalEur)}
    ${pay.notes ? `<p class="hint">${escapeHTML(pay.notes)}</p>` : ''}
    ${docFootHtml(`
      ${clientLink ? `<button class="btn btn--sm btn--ghost" type="button" data-open-client>${escapeHTML(STR.detailOpenRecordAria({ name: pay.clientName || '' }))}</button>` : ''}
      ${clientsOn ? `<button class="btn btn--sm btn--ghost" type="button" data-pay-client>${escapeHTML(pay.clientId ? t.changeClient : t.linkClient)}</button>` : ''}
      ${projectLink ? `<button class="btn btn--sm btn--ghost" type="button" data-open-project>${escapeHTML(BLD.openProject)}</button>` : ''}
      ${projectsOn ? `<button class="btn btn--sm btn--ghost" type="button" data-pay-project>${escapeHTML(pay.projectId ? t.changeProject : t.linkProject)}</button>` : ''}
      ${canMarkPaid ? `<button class="btn btn--sm btn--ghost" type="button" data-pay-cancel>${escapeHTML(t.cancel)}</button>` : ''}
      <button class="btn btn--sm btn--ghost" type="button" data-pay-delete>${escapeHTML(t.delete)}</button>
      ${canMarkPaid ? `<button class="btn btn--sm btn--primary" type="button" id="pay-paid">${escapeHTML(t.markPaid)}</button>` : ''}`)}`;
  $('[data-detail-link]', form)?.addEventListener('click', () => openFrom(here, () => openPayeeDrawer(kind, payeeId(pay))));
  $('[data-open-client]', form)?.addEventListener('click', () => openFrom(here, () => openClientDrawer(pay.clientId)));
  $('[data-pay-client]', form)?.addEventListener('click', () => openFrom(here, () => openPaymentClientForm(pay)));
  $('[data-open-project]', form)?.addEventListener('click', async () => {
    await ensureBuildingProjects().catch(() => {});
    openFrom(here, () => openProjectDrawer(pay.projectId, 'costs'));
  });
  $('[data-pay-project]', form)?.addEventListener('click', () => openFrom(here, () => openPaymentProjectForm(pay)));
  $('#pay-paid', form)?.addEventListener('click', () => markPaymentPaid(pay.id, pay.number));
  $('[data-pay-cancel]', form)?.addEventListener('click', () => cancelPayment(pay));
  $('[data-pay-delete]', form)?.addEventListener('click', () => deletePayment(pay));
  openDrawer(pay.number, form, false, { page: true, eyebrow: STR.eyebrowPayment, tags: { kind: 'payments', id: pay.id } });
  mountRecordHistory(form, 'payment', pay.id, here);
}

// Links a payment to the client it was for, or unlinks it.
async function openPaymentClientForm(pay) {
  const t = CRM.payments;
  let clients;
  try { clients = await api('/app/api/crm/clients'); } catch { return toast(t.clientSaveFailed); }
  const current = pay.clientId ? { id: pay.clientId, name: pay.clientName || pay.clientId } : null;
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(t.clientHint)}</p>
    ${paymentClientSelect(withClient(clients, current), pay.clientId || '')}
    <button class="btn btn--primary" type="submit">${escapeHTML(t.clientSave)}</button>`;
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(`/app/api/crm/payments/${encodeURIComponent(pay.id)}/client`, {
        method: 'PATCH',
        body: JSON.stringify({ clientId: $('#p-client', form).value || null }),
      });
      closeDrawer();
      if (state.fetched.payments) state.payments = await api('/app/api/crm/payments').catch(() => state.payments);
      if (state.active === 'payments' || state.active === 'financeiro') render();
      toast(t.clientSaved);
    } catch { btn.disabled = false; toast(t.clientSaveFailed); }
  });
  openDrawer(t.clientFormTitle, form, true);
}

// Links a payment to the construction project it was for, or unlinks it.
async function openPaymentProjectForm(pay) {
  const t = CRM.payments;
  try { await ensureBuildingProjects(); } catch { return toast(t.projectSaveFailed); }
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(t.projectHint)}</p>
    ${paymentProjectSelect(pay.projectId || '')}
    <button class="btn btn--primary" type="submit">${escapeHTML(t.clientSave)}</button>`;
  form.addEventListener('submit', async e => {
    e.preventDefault();
    const btn = $('button[type=submit]', form);
    btn.disabled = true;
    try {
      await api(`/app/api/crm/payments/${encodeURIComponent(pay.id)}/project`, {
        method: 'PATCH',
        body: JSON.stringify({ projectId: $('#p-project', form).value || null }),
      });
      closeDrawer();
      if (state.fetched.payments) state.payments = await api('/app/api/crm/payments').catch(() => state.payments);
      if (state.active === 'payments') render();
      toast(t.projectSaved);
    } catch { btn.disabled = false; toast(t.projectSaveFailed); }
  });
  openDrawer(t.projectFormTitle, form, true);
}
