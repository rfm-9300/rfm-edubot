/* What the dashboards share (/app and /backoffice): DOM shortcuts, escaping, the toast and the confirm dialog,
   calling the JSON APIs, Google sign-in through Firebase, Meta's SDK and Embedded Signup, and Instagram's
   consent popup. Each page loads it before its own scripts, in the same global scope, and like them it only
   declares things. Each page keeps its own drawer: /app's keeps a trail of the drawers opened from one another
   and holds focus inside, the backoffice's has a save footer and focuses × on touch screens. */

const $ = (sel, root = document) => root.querySelector(sel);
const $$ = (sel, root = document) => [...root.querySelectorAll(sel)];
const escapeHTML = (s = '') => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;');

const workspaceText = (key, vars) => I18N.t(`common.workspace.${key}`, vars);
const workspaceMatch = text => String(text).trim().toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '');

// Keep list filtering and cross-page navigation separate. Use the actual navigation links,
// so the finder never offers a page outside the current account's menu.
function initWorkspace({ actions, searches }) {
  const search = $('#search');
  const box = search.closest('.topbar__search');
  const view = $('#view');
  view.tabIndex = -1;
  const skip = document.createElement('button');
  skip.className = 'btn skip-link';
  skip.dataset.i18n = 'common.workspace.skip';
  skip.textContent = workspaceText('skip');
  skip.onclick = () => view.focus();
  document.body.prepend(skip);
  const launcher = document.createElement('button');
  launcher.type = 'button';
  launcher.className = 'finder-open';
  launcher.hidden = true;
  launcher.setAttribute('aria-haspopup', 'dialog');
  launcher.setAttribute('aria-keyshortcuts', 'Meta+k Control+k');
  const key = /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘ K' : 'Ctrl K';
  launcher.title = `${workspaceText('jump')} (${key})`;
  launcher.innerHTML = `<span data-i18n="common.workspace.jump">${escapeHTML(workspaceText('jump'))}</span><kbd aria-hidden="true">${key}</kbd>`;
  box.append(launcher);
  search.type = 'search';
  search.setAttribute('aria-controls', 'view');
  search.setAttribute('aria-keyshortcuts', '/');
  const reset = () => {
    search.value = '';
    search.dispatchEvent(new Event('input'));
    search.focus();
  };
  view.addEventListener('click', e => { if (e.target.closest('[data-search-reset]')) reset(); });
  launcher.onclick = () => openFinder(actions, searches);
  document.addEventListener('keydown', e => {
    if (e.defaultPrevented || e.isComposing || e.altKey || launcher.hidden || $('dialog[open], #confirm:not([hidden]), #drawer:not([hidden]):not(.drawer--page)') || document.body.classList.contains('nav-open')) return;
    if (e.key === 'Escape' && e.target === search && search.value) {
      e.preventDefault();
      reset();
      return;
    }
    if (e.target.isContentEditable || e.target.closest('input, textarea, select, [role="textbox"]')) return;
    const jump = (e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k';
    if (!jump && (e.key !== '/' || e.metaKey || e.ctrlKey)) return;
    e.preventDefault();
    if (jump || search.hidden) launcher.click();
    else search.focus();
  });
  // Show native validation messages next to all affected fields, even after the
  // browser's bubble disappears. Don't alter forms' submission or validity rules.
  document.addEventListener('invalid', e => {
    const field = e.target;
    if (field.matches('.inp, .sel, .txt') && field.closest('.form__row')) showFieldProblem(field, field.validationMessage);
  }, true);
}

function updateWorkspace(name, filterable) {
  const box = $('.topbar__search');
  const input = $('#search');
  if (!name) $('.finder[open]')?.close();
  box.hidden = !name;
  $('.finder-open', box).hidden = !name;
  input.hidden = !filterable;
  if (filterable) {
    input.placeholder = workspaceText('filter', { name });
    input.setAttribute('aria-label', input.placeholder);
  }
  $('#view').setAttribute('aria-label', name || '');
}

function openFinder(actions, searches) {
  const t = key => escapeHTML(workspaceText(key));
  const dialog = document.createElement('dialog');
  dialog.className = 'finder';
  dialog.setAttribute('aria-label', workspaceText('jump'));
  dialog.innerHTML = `<div class="finder__head">
      <input type="text" autocomplete="off" role="combobox" aria-controls="finder-list" aria-expanded="true" aria-autocomplete="list" aria-label="${t('prompt')}" placeholder="${t('prompt')}" autofocus>
      <button type="button" class="iconbtn" aria-label="${t('close')}">×</button></div>
    <div class="finder__list" id="finder-list" role="listbox" aria-label="${t('jump')}"></div>
    <footer><span><kbd>↑ ↓</kbd> ${t('navigate')}</span><span><kbd>↵</kbd> ${t('select')}</span><span><kbd>Esc</kbd> ${t('back')}</span></footer>`;
  const field = $('input', dialog);
  const list = $('.finder__list', dialog);
  const pages = $$('.nav__item[data-tab], .nav__item[data-view]').map(a => ({
    id: a.dataset.tab || a.dataset.view, label: $('.nav__label', a).textContent.trim(),
    icon: getComputedStyle(a).getPropertyValue('--nav-icon'), run: () => a.click(),
  }));
  const allowed = id => pages.some(p => p.id === id);
  const commands = actions().filter(a => allowed(a.id));
  let choices, active;
  function highlight(index) {
    if (!choices.length) return;
    active = (index + choices.length) % choices.length;
    const selected = $(`[data-index="${active}"]`, list);
    $('[aria-selected="true"]', list)?.setAttribute('aria-selected', 'false');
    selected.setAttribute('aria-selected', 'true');
    field.setAttribute('aria-activedescendant', selected.id);
    selected.scrollIntoView({ block: 'nearest' });
  }
  function draw() {
    const query = field.value.trim();
    const needle = workspaceMatch(query);
    const matches = item => workspaceMatch(item.label).includes(needle);
    const groups = [['pages', pages.filter(matches)], ['actions', commands.filter(matches)]];
    if (!query) groups.reverse();
    else groups.push(['search', searches(query).filter(item => allowed(item.id))]);
    choices = [];
    field.removeAttribute('aria-activedescendant');
    list.innerHTML = groups.map(([group, items]) => !items.length ? '' :
      `<div role="group" aria-label="${t(group)}"><div class="finder__group" aria-hidden="true">${t(group)}</div>${items.map(item => {
        const index = choices.push(item) - 1;
        const symbol = group === 'actions' ? '+' : group === 'search' ? '→' : '';
        return `<div role="option" class="finder__option" id="finder-${index}" data-index="${index}" aria-selected="false"><span class="finder__icon" aria-hidden="true">${symbol}</span><span>${escapeHTML(item.label)}</span></div>`;
      }).join('')}</div>`).join('') || `<div class="empty" role="status"><p class="empty__title">${t('noMatches')}</p><p class="empty__desc">${t('suggestion')}</p></div>`;
    $$('.finder__icon', list).forEach((el, i) => { if (choices[i].icon) el.style.setProperty('--nav-icon', choices[i].icon); });
    list.scrollTop = 0;
    highlight(0);
  }
  function choose(index) {
    const item = choices[index];
    if (!item) return;
    dialog.close();
    item.run();
  }
  field.oninput = draw;
  field.onkeydown = e => {
    if (e.isComposing) return;
    if (e.key === 'Enter') choose(active);
    else if (e.key === 'ArrowDown') highlight(active + 1);
    else if (e.key === 'ArrowUp') highlight(active - 1);
    else return;
    e.preventDefault();
  };
  list.onclick = e => {
    const row = e.target.closest('[data-index]');
    if (row) choose(Number(row.dataset.index));
  };
  $('button', dialog).onclick = () => dialog.close();
  dialog.onclick = e => { if (e.target === dialog) dialog.close(); };
  dialog.onclose = () => dialog.remove();
  document.body.append(dialog);
  dialog.showModal();
  draw();
}

function showFieldProblem(field, message) {
  const row = field.closest('.form__row');
  if (!row) return;
  let note = $('.field-problem', row);
  if (!note) {
    note = document.createElement('p');
    note.className = 'field-problem';
    note.id = `field-problem-${++fieldProblemId}`;
    row.append(note);
    const old = field.getAttribute('aria-describedby');
    field.setAttribute('aria-invalid', 'true');
    field.setAttribute('aria-describedby', [old, note.id].filter(Boolean).join(' '));
    const clear = () => {
      note.remove();
      field.removeAttribute('aria-invalid');
      if (old) field.setAttribute('aria-describedby', old);
      else field.removeAttribute('aria-describedby');
      field.removeEventListener('input', clear);
      field.removeEventListener('change', clear);
    };
    field.addEventListener('input', clear);
    field.addEventListener('change', clear);
  }
  note.textContent = message;
}
let fieldProblemId = 0;

function searchEmpty(query) {
  return `<div class="empty" role="status"><p class="empty__title">${escapeHTML(workspaceText('noRows', { query }))}</p>
    <p class="empty__desc">${escapeHTML(workspaceText('narrow'))}</p>
    <button class="btn" type="button" data-search-reset>${escapeHTML(workspaceText('clear'))}</button></div>`;
}

function workspaceFailure(name, retry) {
  const view = $('#view');
  view.innerHTML = `<div class="empty" role="alert"><p class="empty__title">${escapeHTML(workspaceText('failed', { name }))}</p>
    <p class="empty__desc">${escapeHTML(workspaceText('offline'))}</p>
    <button class="btn btn--primary" type="button" data-retry>${escapeHTML(workspaceText('retry'))}</button></div>`;
  $('[data-retry]', view).onclick = retry;
}

let toastTimer;
function toast(msg) {
  const el = $('#toast');
  el.innerHTML = `<span class="toast__dot"></span><span>${escapeHTML(msg)}</span>`;
  el.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.hidden = true; }, Math.min(10000, Math.max(4000, String(msg).length * 75)));
}

// Without an `okLabel` the button keeps the label its page's markup names (its data-i18n key).
function confirmDialog({ title, body, okLabel, danger = true }) {
  return new Promise(resolve => {
    const root = $('#confirm');
    if (!root) return resolve(false);
    $('#confirm-title').textContent = title;
    $('#confirm-body').textContent = body;
    const ok = $('#confirm-ok');
    ok.textContent = okLabel ?? I18N.t(ok.dataset.i18n);
    ok.classList.toggle('btn--danger', danger);
    ok.classList.toggle('btn--primary', !danger);
    const opener = document.activeElement;
    const cancel = $('button[data-confirm-cancel]', root);
    const onKey = e => {
      if (e.key !== 'Escape' && e.key !== 'Tab') return;
      e.preventDefault();
      e.stopPropagation();
      if (e.key === 'Escape') cancel.click();
      else (document.activeElement === cancel ? ok : cancel).focus();
    };
    root.addEventListener('keydown', onKey);
    root.hidden = false;
    cancel.focus();
    const cleanup = v => {
      root.hidden = true;
      root.removeEventListener('keydown', onKey);
      if (opener?.isConnected) opener.focus({ preventScroll: true });
      ok.removeEventListener('click', onOk);
      $$('[data-confirm-cancel]', root).forEach(b => b.removeEventListener('click', onCancel));
      resolve(v);
    };
    const onOk = () => cleanup(true);
    const onCancel = () => cleanup(false);
    ok.addEventListener('click', onOk, { once: true });
    $$('[data-confirm-cancel]', root).forEach(b => b.addEventListener('click', onCancel, { once: true }));
  });
}

/** The error a failed response carries: its status, the server's `error` code, when given the field and limit it is about, and the parsed body. */
async function apiError(res) {
  const err = new Error(`HTTP ${res.status}`);
  err.status = res.status;
  const body = await res.json().catch(() => null);
  err.code = body && typeof body.error === 'string' ? body.error : '';
  err.detail = body && typeof body.detail === 'string' ? body.detail : '';
  err.field = body && typeof body.field === 'string' ? body.field : '';
  err.limit = body && typeof body.limit === 'number' ? body.limit : null;
  err.body = body;
  return err;
}

/** What each page's api() calls with its session: sends `options.body` as JSON, signed with [bearer]. A 401 calls
    [onUnauthorized], which signs the page out, and throws `unauthorized`; any other failure throws apiError(). */
// A FormData body sets its own multipart Content-Type, boundary included.
async function apiFetch(path, options, bearer, onUnauthorized) {
  const json = options.body && !(options.body instanceof FormData);
  const headers = { ...(json ? { 'Content-Type': 'application/json' } : {}), ...(bearer ? { Authorization: `Bearer ${bearer}` } : {}) };
  const res = await fetch(path, { ...options, headers: { ...headers, ...(options.headers || {}) } });
  if (res.status === 401) { onUnauthorized(); throw new Error('unauthorized'); }
  if (!res.ok) throw await apiError(res);
  if (res.status === 204) return null;
  return res.json();
}

const FIREBASE_SDK = 'https://www.gstatic.com/firebasejs/12.19.0';
let googleSignIn = null;
let googleSdk = null;

// Browsers only allow the sign-in popup straight from a click, so the SDK loads as soon as a screen
// offering Google shows. The Firebase session only proves who you are: it stays in memory and the
// dashboard keeps its own token.
function prepareGoogleSignIn(config) {
  googleSignIn = googleSignIn || Promise.all([import(`${FIREBASE_SDK}/firebase-app.js`), import(`${FIREBASE_SDK}/firebase-auth.js`)])
    .then(([appSdk, authSdk]) => {
      const app = appSdk.getApps().length ? appSdk.getApp() : appSdk.initializeApp(config);
      const auth = authSdk.initializeAuth(app, { persistence: authSdk.inMemoryPersistence, popupRedirectResolver: authSdk.browserPopupRedirectResolver });
      const provider = new authSdk.GoogleAuthProvider();
      provider.setCustomParameters({ prompt: 'select_account' });
      googleSdk = { auth, provider, signInWithPopup: authSdk.signInWithPopup, signOut: authSdk.signOut };
      return googleSdk;
    });
  googleSignIn.catch(() => { googleSignIn = null; });
  return googleSignIn;
}

// Opens Google's account picker and returns an ID token for the chosen account.
async function googleIdToken() {
  const sdk = googleSdk || await googleSignIn;
  if (!sdk) throw Object.assign(new Error('google_unavailable'), { code: 'google_unavailable' });
  const result = await sdk.signInWithPopup(sdk.auth, sdk.provider);
  const idToken = await result.user.getIdToken();
  sdk.signOut(sdk.auth).catch(() => {});
  return idToken;
}

let fbSdkPromise = null;

function loadFacebookSdk(appId, graphVersion) {
  if (window.FB) {
    window.FB.init({ appId, version: graphVersion, cookie: true, xfbml: false });
    return Promise.resolve(window.FB);
  }
  if (fbSdkPromise) return fbSdkPromise;
  fbSdkPromise = new Promise((resolve, reject) => {
    window.fbAsyncInit = () => {
      window.FB.init({ appId, version: graphVersion, cookie: true, xfbml: false });
      resolve(window.FB);
    };
    const script = document.createElement('script');
    script.id = 'facebook-jssdk';
    script.src = 'https://connect.facebook.net/en_US/sdk.js';
    script.async = true;
    script.defer = true;
    script.onerror = () => reject(new Error('facebook_sdk_load_failed'));
    document.body.appendChild(script);
  });
  return fbSdkPromise;
}

function waitForWhatsAppSignupMessage() {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      window.removeEventListener('message', onMessage);
      reject(new Error('signup_message_timeout'));
    }, 5 * 60 * 1000);
    const onMessage = ev => {
      if (!['https://www.facebook.com', 'https://web.facebook.com'].includes(ev.origin)) return;
      const data = typeof ev.data === 'string' ? (() => { try { return JSON.parse(ev.data); } catch (_) { return null; } })() : ev.data;
      if (data?.type !== 'WA_EMBEDDED_SIGNUP') return;
      if (data.event && data.event !== 'FINISH') {
        clearTimeout(timer);
        window.removeEventListener('message', onMessage);
        reject(new Error(data.event === 'CANCEL' ? 'signup_cancelled' : 'signup_not_finished'));
        return;
      }
      const wabaId = data.data?.waba_id || data.data?.wabaId;
      const phoneNumberId = data.data?.phone_number_id || data.data?.phoneNumberId;
      if (!wabaId || !phoneNumberId) return;
      clearTimeout(timer);
      window.removeEventListener('message', onMessage);
      resolve({ wabaId, phoneNumberId });
    };
    window.addEventListener('message', onMessage);
  });
}

function facebookLoginForBusiness(FB, configId) {
  return new Promise((resolve, reject) => {
    FB.login(response => {
      const code = response?.authResponse?.code;
      if (!code) {
        reject(new Error(response?.status === 'not_authorized' ? 'not_authorized' : 'missing_code'));
        return;
      }
      resolve(code);
    }, {
      config_id: configId,
      response_type: 'code',
      override_default_response_type: true,
      extras: { setup: {} },
    });
  });
}

// Instagram's consent opens in a popup that comes back to the page, whose handleOAuthPopup() posts the outcome
// to this window. Resolves with it ({ status, reason }), or with null at once when the browser blocked the popup.
function instagramConsent(authorizeUrl) {
  const popup = window.open(authorizeUrl, 'ig-oauth', 'width=600,height=750');
  if (!popup) return Promise.resolve(null);
  return new Promise(resolve => {
    const onMessage = ev => {
      if (ev.origin !== window.location.origin || ev.data?.type !== 'ig-oauth') return;
      window.removeEventListener('message', onMessage);
      resolve(ev.data);
    };
    window.addEventListener('message', onMessage);
  });
}

// A photo as JPEG, at most [max] px on its longest side, the camera's way up: Building's pages and the supplier's
// link shrink photos before sending them, so the server never decodes an image.
async function shrinkPhoto(file, max, quality) {
  let image = null;
  if (window.createImageBitmap) image = await createImageBitmap(file, { imageOrientation: 'from-image' }).catch(() => null);
  let url = null;
  if (!image) {
    url = URL.createObjectURL(file);
    image = await new Promise((resolve, reject) => {
      const img = new Image();
      img.onload = () => resolve(img);
      img.onerror = reject;
      img.src = url;
    });
  }
  try {
    const w = image.width || image.naturalWidth;
    const h = image.height || image.naturalHeight;
    const scale = Math.min(1, max / Math.max(w, h));
    const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.round(w * scale));
    canvas.height = Math.max(1, Math.round(h * scale));
    canvas.getContext('2d').drawImage(image, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', quality));
    if (!blob) throw new Error('unreadable');
    return blob;
  } finally {
    if (url) URL.revokeObjectURL(url);
    image.close?.();
  }
}
