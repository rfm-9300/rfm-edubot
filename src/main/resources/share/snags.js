/* The page a client follows a joint snag list from (/app/share/snags/{token}), with no account: what was agreed on
   the visit made together (each item's text, place, day, state and photos), how much of it is closed, a PDF of it, and
   a way to say, item by item and in their own name, that a fix is right or that it is still wrong. It never shows who
   fixes an item, how urgent the team thinks it is or what the team wrote about it. It reads and writes only under its
   own link, and speaks the company's language. */
(function () {
  const root = document.getElementById('share');
  const viewer = document.getElementById('share-viewer');
  const token = decodeURIComponent(location.pathname.split('/').filter(Boolean).pop() || '');
  const base = `/app/share/snags/${encodeURIComponent(token)}`;
  const t = (key, params) => I18N.t(`share.snags.${key}`, params);
  const esc = s => String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  const locale = () => I18N.locale();
  const when = iso => (iso ? new Date(iso).toLocaleString(locale(), { day: 'numeric', month: 'long', year: 'numeric', hour: '2-digit', minute: '2-digit' }) : '');
  const day = key => (key ? new Date(`${key}T00:00:00Z`).toLocaleDateString(locale(), { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' }) : '');
  const photoUrl = (id, thumb) => `${base}/photos/${encodeURIComponent(id)}${thumb ? '?size=thumb' : ''}`;
  const STATUS_PILLS = { OPEN: 'pill--warn', IN_PROGRESS: 'pill--info', RESOLVED: 'pill--info', CLOSED: 'pill--ok' };
  // The name typed once is kept for the next answer on this device.
  const NAME_KEY = 'share:snagsName';
  let data = null;
  let filter = 'all';

  const savedName = () => { try { return localStorage.getItem(NAME_KEY) || ''; } catch { return ''; } };
  const keepName = name => { try { localStorage.setItem(NAME_KEY, name); } catch { /* private mode */ } };
  // An item the client can answer: one the team says is fixed, or one they accepted and may take back.
  const answerable = item => item.status === 'RESOLVED' || item.status === 'CLOSED';

  function errorText(code) {
    const key = `share.snags.errors.${code || ''}`;
    return code && I18N.t(key) !== key ? I18N.t(key) : t('errors.failed');
  }

  function photosHtml(item) {
    if (!item.photoIds.length) return '';
    return `<div><p class="lbl">${esc(t('photos'))}</p><div class="photo-grid">${item.photoIds.map(id => `<figure class="photo">
      <button class="photo__open" type="button" data-photo="${esc(id)}" aria-label="${esc(t('photoAlt', { item: item.title }))}"><img class="photo__img" src="${esc(photoUrl(id, true))}" alt="" loading="lazy" /></button></figure>`).join('')}</div></div>`;
  }

  // What the client said last, while it is the last thing that happened to the item.
  function answerHtml(item) {
    if (!item.decision || !item.decidedBy) return '';
    const line = t(item.decision === 'ACCEPTED' ? 'acceptedBy' : 'reopenedBy', { name: item.decidedBy, when: when(item.decidedAt) });
    return `<div class="share__decided"><p class="share__decided-by">${esc(line)}</p>${item.decisionNote ? `<p class="panel__text">${esc(item.decisionNote)}</p>` : ''}</div>`;
  }

  function actionsHtml(item) {
    if (!answerable(item)) return '';
    const fixed = item.status === 'RESOLVED';
    return `<form class="form" data-snag-form="${esc(item.id)}" novalidate>
      <div class="form__row" data-snag-note hidden><label class="lbl" for="rn-${esc(item.id)}">${esc(t('note'))} <span class="req">●</span></label>
        <textarea class="txt" id="rn-${esc(item.id)}" data-snag-text maxlength="1000"></textarea></div>
      <p class="notice notice--warn" role="alert" data-snag-error hidden></p>
      <div class="share__decide">
        ${fixed ? `<button class="btn btn--primary" type="button" data-snag-do="ACCEPT">${esc(t('accept'))}</button>` : ''}
        <button class="btn btn--ghost" type="button" data-snag-ask>${esc(t(fixed ? 'reject' : 'reopen'))}</button>
        <button class="btn btn--primary" type="button" data-snag-do="REOPEN" data-snag-go hidden>${esc(t('reopenGo'))}</button>
        <button class="btn btn--ghost" type="button" data-snag-cancel hidden>${esc(t('cancel'))}</button>
      </div>
    </form>`;
  }

  function itemHtml(item) {
    const pending = item.status === 'OPEN' || item.status === 'IN_PROGRESS';
    return `<article class="share__update" id="item-${esc(item.id)}">
      <header class="share__update-head"><strong>${esc(`${item.number} · ${item.title}`)}</strong>
        <span class="pill ${STATUS_PILLS[item.status] || ''}">${esc(t(`status.${item.status}`))}</span>
        ${item.overdue ? `<span class="pill pill--bad">${esc(t('overdue'))}</span>` : item.dueDate && pending ? `<span class="pill">${esc(t('due', { date: day(item.dueDate) }))}</span>` : ''}</header>
      ${item.location ? `<dl class="dash-facts dash-facts--row"><div><dt>${esc(t('where'))}</dt><dd>${esc(item.location)}</dd></div></dl>` : ''}
      ${item.description ? `<p class="panel__text">${esc(item.description)}</p>` : ''}
      ${photosHtml(item)}
      ${answerHtml(item)}
      ${actionsHtml(item)}
    </article>`;
  }

  function bar(pct) {
    return `<div class="progress" role="img" aria-label="${esc(`${pct}% ${t('status.CLOSED')}`)}"><span class="progress__fill" data-tone="${pct === 100 ? 'ok' : 'accent'}" style="width:${pct}%"></span></div>`;
  }

  function render(d, notice = '', focusId = '') {
    data = d;
    document.title = `${d.number} · ${d.title} · ${d.company}`;
    const c = d.counts;
    const pct = c.total ? Math.round((c.closed / c.total) * 100) : 0;
    const fact = (label, value) => `<div><dt>${esc(label)}</dt><dd>${esc(value)}</dd></div>`;
    const waiting = d.items.filter(i => i.status === 'RESOLVED');
    if (filter === 'waiting' && !waiting.length) filter = 'all';
    const shown = filter === 'waiting' ? waiting : d.items;
    const canAnswer = d.items.some(answerable);
    const chip = (key, n) => `<button class="chip${filter === key ? ' is-on' : ''}" type="button" data-filter="${key}" aria-pressed="${filter === key}">${esc(t(key))}${key === 'waiting' ? `<span class="chip__count">${n}</span>` : ''}</button>`;
    root.innerHTML = `
      <header class="share__head">
        <div class="share__brand">
          ${d.hasLogo ? `<span class="share__logo"><img src="${esc(`${base}/logo`)}" alt="${esc(d.company)}" /></span>` : ''}
          <div><div class="share__company">${esc(d.company)}</div><div class="share__eyebrow">${esc(t('eyebrow'))}</div></div>
        </div>
        <h1 class="share__title">${esc(d.title)}</h1>
        <p class="share__sub"><span class="mono">${esc(d.number)}</span><span>${esc(`${d.projectNumber} · ${d.projectName}`)}</span>${d.address ? `<span>${esc(d.address)}</span>` : ''}</p>
        <p class="share__sub">${esc(t('intro', { company: d.company, date: day(d.date) }))}</p>
      </header>
      ${notice ? `<p class="notice notice--info" role="status">${esc(notice)}</p>` : ''}
      <section class="panel"><div class="panel__body share__progress">
        <div class="share__figure">${pct}%<span class="share__figure-label">${esc(t('progress', { closed: c.closed, total: c.total }))}</span></div>
        ${bar(pct)}
        <dl class="dash-facts dash-facts--row">${fact(t('status.OPEN'), c.open)}${fact(t('waiting'), c.fixed)}${fact(t('status.CLOSED'), c.closed)}</dl>
      </div></section>
      ${canAnswer ? `<section class="panel"><header class="panel__head"><h2 class="panel__title">${esc(t('nameTitle'))}</h2></header>
        <div class="panel__body"><p class="hint">${esc(t('nameIntro'))}</p>
          <div class="form__row"><label class="lbl" for="sg-name">${esc(t('name'))} <span class="req">●</span></label>
            <input class="inp" id="sg-name" maxlength="160" autocomplete="name" placeholder="${esc(t('namePh'))}" value="${esc(savedName())}" /></div>
          <p class="hint">${esc(t('consent'))}</p></div></section>` : ''}
      <section class="panel"><header class="panel__head"><h2 class="panel__title">${esc(t('items'))} <span class="tag">${d.items.length}</span></h2>
        ${waiting.length ? `<div class="panel__tools">${chip('all', d.items.length)}${chip('waiting', waiting.length)}</div>` : ''}</header>
        ${shown.length ? shown.map(itemHtml).join('') : `<p class="share__none">${esc(t('none'))}</p>`}
        <div class="panel__foot"><a class="btn btn--sm btn--ghost" href="${esc(`${base}/pdf`)}" target="_blank" rel="noopener">${esc(t('pdf'))}</a></div></section>
      <footer class="share__foot"><span>${esc(d.company)}</span><span>${esc(I18N.t('app.poweredBy'))} <strong>The Bots Lab</strong></span></footer>`;
    wire();
    if (focusId) document.getElementById(`item-${focusId}`)?.scrollIntoView({ block: 'center' });
  }

  function wire() {
    root.querySelectorAll('[data-filter]').forEach(b => b.addEventListener('click', () => { filter = b.dataset.filter; render(data); }));
    root.querySelectorAll('[data-photo]').forEach(b => b.addEventListener('click', () => show(b.dataset.photo)));
    root.querySelectorAll('[data-snag-form]').forEach(form => {
      const id = form.dataset.snagForm;
      const error = form.querySelector('[data-snag-error]');
      const note = form.querySelector('[data-snag-note]');
      const text = form.querySelector('[data-snag-text]');
      const ask = form.querySelector('[data-snag-ask]');
      const go = form.querySelector('[data-snag-go]');
      const cancel = form.querySelector('[data-snag-cancel]');
      const fail = message => { error.textContent = message; error.hidden = false; };
      // Only a click answers: Enter in a field must not say a fix is right, or wrong, on the client's behalf.
      form.addEventListener('submit', e => e.preventDefault());
      const asking = on => {
        note.hidden = !on;
        go.hidden = !on;
        cancel.hidden = !on;
        ask.hidden = on;
        form.querySelectorAll('[data-snag-do="ACCEPT"]').forEach(b => { b.hidden = on; });
        error.hidden = true;
        if (on) text.focus();
      };
      ask.addEventListener('click', () => asking(true));
      cancel.addEventListener('click', () => asking(false));
      form.querySelectorAll('[data-snag-do]').forEach(b => b.addEventListener('click', async () => {
        const nameBox = document.getElementById('sg-name');
        const name = nameBox ? nameBox.value.trim() : '';
        if (name.length < 2) { nameBox?.focus(); nameBox?.scrollIntoView({ block: 'center' }); return fail(errorText('name_required')); }
        const decision = b.dataset.snagDo;
        const reason = text.value.trim();
        if (decision === 'REOPEN' && !reason) { text.focus(); return fail(errorText('note_required')); }
        const buttons = form.querySelectorAll('button');
        buttons.forEach(x => { x.disabled = true; });
        try {
          const res = await fetch(`${base}/decision`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
            body: JSON.stringify({ issueId: id, decision, name, note: decision === 'REOPEN' ? reason : '' }),
          });
          const body = await res.json().catch(() => null);
          if (res.ok && body) {
            keepName(name);
            return render(body, t(decision === 'ACCEPT' ? 'thanksAccepted' : 'thanksReopened'), id);
          }
          if (res.status === 404) return load();
          if (body?.error === 'invalid_transition') return load(errorText('invalid_transition'), id);
          buttons.forEach(x => { x.disabled = false; });
          fail(errorText(body?.error));
        } catch {
          buttons.forEach(x => { x.disabled = false; });
          fail(t('errors.failed'));
        }
      }));
    });
  }

  function show(id) {
    if (!data?.items.some(i => i.photoIds.includes(id))) return;
    const item = data.items.find(i => i.photoIds.includes(id));
    const img = viewer.querySelector('.share-viewer__img');
    img.src = photoUrl(id, false);
    img.alt = t('photoAlt', { item: item.title });
    viewer.querySelector('.share-viewer__caption').textContent = `${item.number} · ${item.title}`;
    if (!viewer.open) viewer.showModal();
  }

  viewer.addEventListener('click', e => {
    if (e.target.closest('[data-viewer="close"]') || e.target === viewer) viewer.close();
  });

  function gone() {
    document.title = I18N.t('share.gone');
    root.innerHTML = `<div class="panel"><div class="empty"><p class="empty__title">${esc(I18N.t('share.gone'))}</p><p class="empty__desc">${esc(I18N.t('share.goneDesc'))}</p></div></div>`;
  }

  function load(notice = '', focusId = '') {
    return fetch(`${base}/data`, { headers: { Accept: 'application/json' } })
      .then(res => (res.ok ? res.json() : null))
      .then(d => {
        if (!d) return gone();
        I18N.applyTenantDefault(d.locale);
        document.documentElement.lang = I18N.locale();
        I18N.applyDom(document);
        render(d, notice, focusId);
      })
      .catch(gone);
  }

  I18N.applyDom(document);
  load();
})();
