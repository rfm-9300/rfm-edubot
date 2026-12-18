/* The price requests on a supplier's page (/app/share/issues/{token}): what the company asks them to price, a form to
   send a price (or change it until the company decides) or to say they won't bid, and the answer they gave once it is
   decided. It is part of the same page as the issues and reads and writes only under the same link; issues.js hands it
   the page's helpers. It never shows what the company expects to pay or what anyone else offered: the server doesn't
   send it. */
(function () {
  function qty(ctx, n, unit) {
    return `${new Intl.NumberFormat(ctx.locale(), { maximumFractionDigits: 3 }).format(n)} ${unit || ''}`.trim();
  }
  const money = (ctx, euros) => new Intl.NumberFormat(ctx.locale(), { style: 'currency', currency: 'EUR' }).format(euros);

  function pills(r, ctx) {
    const { t, esc } = ctx;
    const out = [];
    if (!r.open) out.push(`<span class="pill">${esc(t('req.closed'))}</span>`);
    else if (r.status === 'SENT') out.push(`<span class="pill pill--warn">${esc(t('req.waiting'))}</span>`);
    else if (r.status === 'RECEIVED') out.push(`<span class="pill pill--ok">${esc(t('req.answered'))}</span>`);
    else out.push(`<span class="pill">${esc(t('req.declined'))}</span>`);
    if (r.overdue) out.push(`<span class="pill pill--bad">${esc(t('req.overdue'))}</span>`);
    else if (r.open && r.status === 'SENT' && r.replyBy) out.push(`<span class="pill">${esc(t('req.replyBy', { date: ctx.day(r.replyBy) }))}</span>`);
    return out.join('');
  }

  // What they sent, as they left it: the lines priced, the terms and who sent it.
  function sentHtml(r, ctx) {
    const { t, esc } = ctx;
    const o = r.offer;
    if (!o) return r.status === 'DECLINED'
      ? `<p class="hint">${esc(t('req.youDeclined'))}${r.declinedNote ? ` ${esc(r.declinedNote)}` : ''}</p>` : '';
    const facts = [
      o.leadTimeDays != null ? [t('req.leadFact'), t('req.days', { n: o.leadTimeDays })] : null,
      o.validUntil ? [t('req.valid'), ctx.day(o.validUntil)] : null,
      o.exclusions ? [t('req.exclusions'), o.exclusions] : null,
      o.notes ? [t('req.notes'), o.notes] : null,
    ].filter(Boolean);
    return `<dl class="dash-facts dash-facts--row">${facts.map(([k, v]) => `<div><dt>${esc(k)}</dt><dd>${esc(v)}</dd></div>`).join('')}</dl>
      <p class="hint">${esc(`${t('req.total')} ${money(ctx, o.totalCents / 100)} · ${o.receivedBy ? t('req.sentBy', { name: o.receivedBy, when: ctx.when(o.receivedAt) }) : t('req.sentOn', { when: ctx.when(o.receivedAt) })}`)}</p>`;
  }

  function linesHtml(r, ctx) {
    const { t, esc } = ctx;
    const priced = new Map((r.offer?.lines || []).map(l => [l.itemId, l.unitPriceCents / 100]));
    return r.items.map(item => {
      const text = `<div class="offer-line__text"><span class="offer-line__name">${esc(item.description)}</span><span class="offer-line__qty">${esc(qty(ctx, item.quantity, item.unit))}</span></div>`;
      if (!r.open) {
        const price = priced.get(item.id);
        return `<div class="offer-line" data-item="${esc(item.id)}">${text}<span class="mono">${price != null ? esc(money(ctx, price)) : '—'}</span>
          <span class="offer-line__total mono">${price != null ? esc(money(ctx, price * item.quantity)) : ''}</span></div>`;
      }
      return `<div class="offer-line" data-item="${esc(item.id)}" data-qty="${item.quantity}">${text}
        <input class="inp inp--mono inp--right" data-req-price type="number" min="0" step="0.01" inputmode="decimal" value="${priced.get(item.id) ?? ''}" placeholder="0.00" aria-label="${esc(t('req.priceFor', { item: item.description }))}" />
        <span class="offer-line__total mono" data-req-total></span></div>`;
    }).join('');
  }

  function formHtml(r, ctx) {
    const { t, esc } = ctx;
    const o = r.offer;
    const id = esc(r.id);
    return `<form class="form" data-request-form="${id}" novalidate>
      <div class="form__row"><div class="form__row-head"><span class="lbl">${esc(t('req.prices'))}</span>
        <span class="offer-total">${esc(t('req.total'))} <strong data-req-sum></strong></span></div>
        <div class="offer-lines">${linesHtml(r, ctx)}</div><p class="hint">${esc(t('req.pricesHint'))}</p></div>
      <div class="form__grid">
        <div class="form__row"><label class="lbl" for="rl-${id}">${esc(t('req.lead'))} <span class="opt">${esc(t('optional'))}</span></label>
          <input class="inp inp--mono" id="rl-${id}" data-req-lead type="number" min="0" max="3650" step="1" inputmode="numeric" value="${o?.leadTimeDays ?? ''}" placeholder="${esc(t('req.leadPh'))}" /></div>
        <div class="form__row"><label class="lbl" for="rv-${id}">${esc(t('req.valid'))} <span class="opt">${esc(t('optional'))}</span></label>
          <input class="inp inp--mono" id="rv-${id}" data-req-valid type="date" value="${esc(o?.validUntil || '')}" /></div>
        <div class="form__row form__row--full"><label class="lbl" for="rx-${id}">${esc(t('req.exclusions'))} <span class="opt">${esc(t('optional'))}</span></label>
          <textarea class="txt" id="rx-${id}" data-req-exclusions maxlength="1000" placeholder="${esc(t('req.exclusionsPh'))}">${esc(o?.exclusions || '')}</textarea></div>
        <div class="form__row form__row--full"><label class="lbl" for="rn-${id}">${esc(t('req.notes'))} <span class="opt">${esc(t('optional'))}</span></label>
          <textarea class="txt" id="rn-${id}" data-req-notes maxlength="1000">${esc(o?.notes || '')}</textarea></div>
        <div class="form__row form__row--full"><label class="lbl" for="rm-${id}">${esc(t('name'))} <span class="req">●</span></label>
          <input class="inp" id="rm-${id}" data-req-name maxlength="160" autocomplete="name" required placeholder="${esc(t('namePh'))}" value="${esc(ctx.savedName())}" /></div>
      </div>
      <div class="form__row" data-req-decline-row hidden><label class="lbl" for="rd-${id}">${esc(t('req.declineNote'))} <span class="opt">${esc(t('optional'))}</span></label>
        <input class="inp" id="rd-${id}" data-req-decline-note maxlength="1000" /></div>
      <p class="notice notice--warn" role="alert" data-req-error hidden></p>
      <div class="share__decide">
        <button class="btn btn--primary" type="button" data-req-send>${esc(t(r.status === 'RECEIVED' ? 'req.change' : 'req.send'))}</button>
        <button class="btn btn--ghost" type="button" data-req-decline>${esc(t('req.decline'))}</button>
      </div>
    </form>`;
  }

  function requestHtml(r, ctx, flash) {
    const { t, esc } = ctx;
    const facts = [
      [t('project'), `${r.projectNumber} · ${r.projectName}`],
      r.address ? [t('where'), r.address] : null,
      r.needBy ? [t('req.needBy'), ctx.day(r.needBy)] : null,
      [t('req.kind'), t(`req.kinds.${r.kind}`)],
    ].filter(Boolean);
    const closed = !r.open;
    return `<article class="share__update" id="request-${esc(r.id)}">
      <header class="share__update-head"><strong>${esc(`${r.packageNumber} · ${r.packageName}`)}</strong>${pills(r, ctx)}</header>
      ${flash && flash.id === r.id && flash.notice ? `<p class="notice notice--info" role="status">${esc(flash.notice)}</p>` : ''}
      <dl class="dash-facts dash-facts--row">${facts.map(([k, v]) => `<div><dt>${esc(k)}</dt><dd>${esc(v)}</dd></div>`).join('')}</dl>
      ${closed ? `<p class="hint">${esc(t('req.decided'))}</p><div class="offer-lines">${linesHtml(r, ctx)}</div>${sentHtml(r, ctx)}` : ''}
      ${!closed && r.status === 'DECLINED' ? sentHtml(r, ctx) : ''}
      ${closed ? '' : formHtml(r, ctx)}
    </article>`;
  }

  /** The Price requests panel, or nothing when the supplier has none. */
  function html(requests, ctx, flash) {
    if (!requests.length) return '';
    return `<section class="panel" id="requests"><header class="panel__head"><h2 class="panel__title">${ctx.esc(ctx.t('req.title'))} <span class="tag">${requests.length}</span></h2></header>
      <div class="panel__body"><p class="hint">${ctx.esc(ctx.t('req.intro'))}</p></div>
      ${requests.map(r => requestHtml(r, ctx, flash)).join('')}</section>`;
  }

  function wire(root, ctx) {
    const { t } = ctx;
    root.querySelectorAll('[data-request-form]').forEach(form => {
      const id = form.dataset.requestForm;
      const error = form.querySelector('[data-req-error]');
      const fail = text => { error.textContent = text; error.hidden = false; };
      const name = () => form.querySelector('[data-req-name]').value.trim();
      const sum = form.querySelector('[data-req-sum]');
      const recalc = () => {
        let total = 0;
        form.querySelectorAll('.offer-line').forEach(line => {
          const price = Number(line.querySelector('[data-req-price]').value);
          const lineTotal = price > 0 ? price * Number(line.dataset.qty) : 0;
          total += lineTotal;
          line.querySelector('[data-req-total]').textContent = lineTotal ? money(ctx, lineTotal) : '';
        });
        sum.textContent = money(ctx, total);
      };
      form.addEventListener('input', () => { error.hidden = true; recalc(); });
      form.addEventListener('submit', e => e.preventDefault());
      recalc();
      const post = async (path, payload, thanks) => {
        const buttons = form.querySelectorAll('button');
        buttons.forEach(x => { x.disabled = true; });
        try {
          const res = await fetch(`${ctx.base}/requests/${encodeURIComponent(id)}/${path}`, {
            method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'application/json' }, body: JSON.stringify(payload),
          });
          const body = await res.json().catch(() => null);
          if (res.ok && body) {
            ctx.keepName(payload.name);
            return ctx.render(body, t(thanks), `request-${id}`);
          }
          if (res.status === 404) return ctx.load();
          buttons.forEach(x => { x.disabled = false; });
          // Decided meanwhile: show the page as it is now, with the reason.
          if (res.status === 409 && body?.error === 'already_awarded') { await ctx.load(); return; }
          fail(ctx.errorText(body?.error));
        } catch {
          buttons.forEach(x => { x.disabled = false; });
          fail(t('errors.failed'));
        }
      };
      form.querySelector('[data-req-send]').addEventListener('click', () => {
        error.hidden = true;
        if (name().length < 2) { form.querySelector('[data-req-name]').focus(); return fail(t('errors.name_required')); }
        const lines = [...form.querySelectorAll('.offer-line')].map(line => {
          const raw = line.querySelector('[data-req-price]').value;
          return { itemId: line.dataset.item, unitPriceEur: raw === '' ? null : Number(raw) };
        });
        if (!lines.some(l => l.unitPriceEur != null)) return fail(t('errors.prices_required'));
        const lead = form.querySelector('[data-req-lead]').value;
        post('offer', {
          name: name(), lines,
          leadTimeDays: lead === '' ? null : Number(lead),
          validUntil: form.querySelector('[data-req-valid]').value || '',
          exclusions: form.querySelector('[data-req-exclusions]').value,
          notes: form.querySelector('[data-req-notes]').value,
        }, 'req.thanksSent');
      });
      // Saying no takes a second press: the first makes room for a reason and renames the button, the second sends.
      const row = form.querySelector('[data-req-decline-row]');
      const declineBtn = form.querySelector('[data-req-decline]');
      declineBtn.addEventListener('click', () => {
        error.hidden = true;
        if (row.hidden) {
          row.hidden = false;
          declineBtn.textContent = t('req.declineSend');
          row.querySelector('input').focus();
          return;
        }
        if (name().length < 2) { form.querySelector('[data-req-name]').focus(); return fail(t('errors.name_required')); }
        post('decline', { name: name(), note: form.querySelector('[data-req-decline-note]').value }, 'req.thanksDeclined');
      });
    });
  }

  window.ShareRequests = { html, wire };
})();
