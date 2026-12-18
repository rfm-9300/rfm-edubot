/* A project's cost forecast (/app → Projects → a project → Costs): what is spent, what is committed with suppliers (orders not
   yet billed), what the team says is still to come, and so what the work is expected to cost in all and what margin that leaves
   against the current contract. The server adds it up and never counts one cost twice; this page shows the sum, says where each
   part comes from and takes the one number a person types: what is still to come. The Costs tab (projects.js) draws the panel
   and opens the form from its button. */

const fcT = (key, params) => bt(`forecast.${key}`, params);
const fcUrl = projectId => `/app/api/building/projects/${encodeURIComponent(projectId)}/costs/remaining`;

/** What a refused request says: the codes the forecast has of its own first, then the Building page's. */
function fcErrorText(err) {
  const own = err?.code ? btOr(`forecast.err.${err.code}`, '') : '';
  return own || buildingErrorText(err, BLD.saveFailed);
}

/** Where the budget stands against what the work is expected to cost: over it, under it or on it. */
function fcBudgetPill(f) {
  if (f.deviationEur == null) return '';
  if (Math.abs(f.deviationEur) < 0.005) return bldPill(fcT('onBudget'), 'ok');
  return f.deviationEur > 0
    ? bldPill(fcT('overBudget', { amount: fmtEUR(f.deviationEur) }), 'bad')
    : bldPill(fcT('underBudget', { amount: fmtEUR(-f.deviationEur) }), 'ok');
}

/** The forecast's panels for the Costs tab: the figures, and the orders against what suppliers billed. Nothing for a company without purchasing. */
function projectForecastHtml(f) {
  if (!f) return '';
  const margin = f.finalMarginPct == null ? fmtEUR(f.finalMarginEur) : `${fmtEUR(f.finalMarginEur)} · ${fmtPct(f.finalMarginPct)}%`;
  let source = fcT('remainingSuggested');
  if (f.remainingTyped) source = fcT('remainingTyped');
  else if (f.budgetEur == null) source = fcT('remainingNoBudget');
  const summary = `<section class="panel"><header class="panel__head"><h2 class="panel__title">${escapeHTML(fcT('title'))}</h2>
      <div class="panel__tools">${fcBudgetPill(f)}<button class="btn btn--sm btn--ghost" type="button" data-project-act="remaining">${escapeHTML(fcT('adjust'))}</button></div></header>
    <div class="panel__body record__stack">
      ${dashFacts([
        [fcT('spent'), fmtEUR(f.spentEur)],
        [fcT('committed'), fmtEUR(f.committedEur)],
        [fcT('remaining'), fmtEUR(f.remainingEur)],
        [fcT('finalCost'), fmtEUR(f.finalCostEur)],
        [fcT('finalMargin'), margin],
      ], true)}
      <p class="hint">${escapeHTML(source)} ${escapeHTML(fcT('hint'))}</p>
    </div></section>`;
  if (!f.committed.length) return summary;
  const rows = f.committed.map(c => `<tr><td class="name long">${escapeHTML(c.name || '—')}</td>
    <td class="num nowrap">${fmtEUR(c.orderedEur)}</td><td class="num nowrap">${fmtEUR(c.billedEur)}</td><td class="num nowrap">${fmtEUR(c.toComeEur)}</td></tr>`).join('');
  return summary + recordTable(
    [[fcT('thSupplier')], [fcT('thOrdered'), 'right'], [fcT('thBilled'), 'right'], [fcT('thToCome'), 'right']],
    rows,
    { title: fcT('ordersTitle'), count: f.committed.length },
  );
}

/** The form that says what is still to be spent on [project]: a number of euros, or nothing to take the suggestion. */
function openRemainingCostForm(project, f) {
  const form = document.createElement('form');
  form.className = 'form';
  form.innerHTML = `
    <p class="hint">${escapeHTML(fcT('form.hint'))}</p>
    <div class="form__row"><label class="lbl" for="fc-remaining">${escapeHTML(fcT('form.label'))}</label>
      <div class="inp-unit"><input class="inp inp--mono inp--right" id="fc-remaining" type="number" min="0" step="0.01" value="${f.remainingTyped ? f.remainingEur : ''}" placeholder="${escapeHTML(String(f.suggestedRemainingEur))}" /><span class="inp-unit__label">€</span></div>
      <p class="hint">${escapeHTML(f.budgetEur == null ? fcT('form.noBudget') : fcT('form.suggested', { amount: fmtEUR(f.suggestedRemainingEur) }))}</p></div>
    <div class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-close>${escapeHTML(BLD.cancel)}</button>
      ${f.remainingTyped ? `<button class="btn btn--ghost" type="button" data-fc-suggest>${escapeHTML(fcT('form.useSuggestion'))}</button>` : ''}
      <button class="btn btn--accent" type="submit">${escapeHTML(BLD.save)}</button>
    </div>`;
  bindDrawerClose(form);
  const input = $('#fc-remaining', form);
  const save = async remaining => {
    const buttons = $$('button', form);
    buttons.forEach(b => { b.disabled = true; });
    try {
      await api(fcUrl(project.id), { method: 'PUT', body: JSON.stringify({ remainingCostEur: remaining }) });
      toast(fcT('form.saved'));
      closeDrawer();
    } catch (err) {
      buttons.forEach(b => { b.disabled = false; });
      if (err?.message !== 'unauthorized') toast(fcErrorText(err));
    }
  };
  form.addEventListener('submit', e => {
    e.preventDefault();
    const typed = input.value.trim();
    if (typed !== '' && !(Number(typed) >= 0)) return toast(fcErrorText({ code: 'invalid_remaining' }));
    save(typed === '' ? null : Number(typed));
  });
  $('[data-fc-suggest]', form)?.addEventListener('click', () => save(null));
  prcDrawer(fcT('form.title'), form, false, { eyebrow: projectLabel(project) });
  input.focus();
}
