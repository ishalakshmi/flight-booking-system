/* Shared UI helpers for the FlightBooking pages. */

/** Escapes text for safe insertion into HTML (passenger names etc. are user input). */
function esc(value) {
  return String(value ?? '').replace(/[&<>"']/g, (c) => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
  }[c]));
}

/** Backend LocalDateTime values ("2027-01-10T06:00:00") have no zone: they are server-local time. */
function parseDate(value) {
  if (!value) return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d;
}

const dtFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });
const timeFormat = new Intl.DateTimeFormat(undefined, { hour: '2-digit', minute: '2-digit' });
const dateFormat = new Intl.DateTimeFormat(undefined, { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
const moneyFormat = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });

const fmt = {
  dateTime: (v) => { const d = parseDate(v); return d ? dtFormat.format(d) : '—'; },
  time: (v) => { const d = parseDate(v); return d ? timeFormat.format(d) : '—'; },
  date: (v) => { const d = parseDate(v); return d ? dateFormat.format(d) : '—'; },
  money: (v) => (v === null || v === undefined ? '—' : moneyFormat.format(Number(v))),
  duration: (from, to) => {
    const a = parseDate(from), b = parseDate(to);
    if (!a || !b) return '';
    const mins = Math.round((b - a) / 60000);
    return `${Math.floor(mins / 60)}h ${String(mins % 60).padStart(2, '0')}m`;
  },
  seatType: (t) => (t ? t.charAt(0) + t.slice(1).toLowerCase() : '—'),
  checkin: (s) => (s === 'CHECKED_IN' ? 'Checked in' : 'Not checked in'),
};

/** Time-based rules mirrored from BookingService, for display only; the server decides. */
const Rules = {
  CHECKIN_OPENS_MS: 48 * 3600 * 1000,
  CHECKIN_CLOSES_MS: 1 * 3600 * 1000,
  hasDeparted: (flight) => parseDate(flight.departureTime) <= new Date(),
  checkinWindow(flight) {
    const dep = parseDate(flight.departureTime);
    return { opensAt: new Date(dep - this.CHECKIN_OPENS_MS), closesAt: new Date(dep - this.CHECKIN_CLOSES_MS), departure: dep };
  },
};

function flightStatusBadge(flight) {
  const dep = parseDate(flight.departureTime);
  const now = new Date();
  if (dep <= now) return '<span class="badge bad">Departed</span>';
  if (flight.availableSeats <= 0) return '<span class="badge bad">Sold out</span>';
  const untilDeparture = dep - now;
  if (untilDeparture <= Rules.CHECKIN_CLOSES_MS) return '<span class="badge warn">Check-in closed</span>';
  if (untilDeparture <= Rules.CHECKIN_OPENS_MS) return '<span class="badge info">Check-in open</span>';
  return '<span class="badge good">Open for booking</span>';
}

function loadingHtml(text = 'Loading…') {
  return `<div class="loading" role="status"><span class="spinner" aria-hidden="true"></span>${esc(text)}</div>`;
}

/** Shows a message in an alert element. type: error | success | warn | info */
function showAlert(el, type, message) {
  if (!el) return;
  el.className = `alert ${type}`;
  el.setAttribute('role', type === 'error' ? 'alert' : 'status');
  el.textContent = message;
  el.hidden = false;
}
function clearAlert(el) {
  if (!el) return;
  el.textContent = '';
  el.hidden = true;
}

/** Turns an API error into a user-facing sentence. */
function errorMessage(err) {
  if (err instanceof ApiError) return err.message;
  return 'Something went wrong: ' + (err?.message || err);
}

/**
 * Shows an API error. For 401/403 (admin pages) it adds a sign-in link: the
 * AERO login page, returning to this page afterwards (Spring Security saves
 * the protected page that triggered the login).
 */
function showError(el, err) {
  showAlert(el, 'error', errorMessage(err));
  if (el && err instanceof ApiError && (err.status === 401 || err.status === 403)) {
    const link = document.createElement('a');
    link.className = 'btn small';
    link.style.marginLeft = '.75rem';
    link.href = err.status === 401 ? location.pathname + location.search : '/login';
    link.textContent = err.status === 401 ? 'Sign in' : 'Sign in as administrator';
    el.append(' ', link);
  }
}

/** Sets a button busy (disabled with a label) while a request runs. */
function setBusy(button, busy, busyLabel) {
  if (!button) return;
  if (busy) {
    button.dataset.label = button.textContent;
    button.textContent = busyLabel || 'Please wait…';
    button.disabled = true;
    button.setAttribute('aria-busy', 'true');
  } else {
    if (button.dataset.label) button.textContent = button.dataset.label;
    button.disabled = false;
    button.removeAttribute('aria-busy');
  }
}

function queryParam(name) {
  return new URLSearchParams(location.search).get(name);
}

/* ── form validation: keep aria-invalid in step with :user-invalid ──────── */
function initValidationA11y(form) {
  const fields = () => [...form.querySelectorAll('input, select, textarea')];
  const sync = (el) => {
    if (!el.matches?.('input, select, textarea')) return;
    const invalid = el.matches(':user-invalid');
    el.setAttribute('aria-invalid', invalid ? 'true' : 'false');
    const errId = el.dataset.error;
    if (!errId) return;
    const err = document.getElementById(errId);
    if (err && invalid) err.textContent = el.validationMessage;
    const ids = new Set((el.getAttribute('aria-describedby') || '').split(/\s+/).filter(Boolean));
    invalid ? ids.add(errId) : ids.delete(errId);
    if (ids.size) el.setAttribute('aria-describedby', [...ids].join(' '));
    else el.removeAttribute('aria-describedby');
  };
  fields().forEach(sync);
  form.addEventListener('blur', (e) => sync(e.target), true);
  form.addEventListener('input', (e) => sync(e.target));
  form.addEventListener('change', (e) => sync(e.target), true);
  form.addEventListener('invalid', (e) => sync(e.target), true);
  form.addEventListener('reset', () => setTimeout(() => fields().forEach(sync)));
  return { syncAll: () => fields().forEach(sync) };
}

/** Marks the current page in the shared navigation. */
document.addEventListener('DOMContentLoaded', () => {
  const page = document.body.dataset.page;
  document.querySelectorAll('.nav a').forEach((a) => {
    if (a.dataset.page === page) a.setAttribute('aria-current', 'page');
  });
});

/* ── account bar + admin-only navigation ─────────────────────────────────── */
let CURRENT_USER = { authenticated: false, admin: false };
const meReady = (async () => {
  try { CURRENT_USER = await Api.me(); } catch { /* treat as signed out */ }
  return CURRENT_USER;
})();

/** Path of this page, used to come back after signing in. */
function hereForRedirect() { return location.pathname + location.search; }

function signInUrl(extra = '') {
  return '/login?redirect=' + encodeURIComponent(hereForRedirect() + extra);
}

async function signOut() {
  try {
    const t = await (await fetch('/session/csrf', { credentials: 'same-origin' })).json();
    const f = document.createElement('form');
    f.method = 'post';
    f.action = '/logout';
    const i = document.createElement('input');
    i.type = 'hidden'; i.name = t.parameterName; i.value = t.token;
    f.appendChild(i);
    document.body.appendChild(f);
    f.submit();
  } catch { location.href = '/login'; }
}

document.addEventListener('DOMContentLoaded', async () => {
  const me = await meReady;
  document.querySelectorAll('[data-admin-only]').forEach((el) => { el.hidden = !me.admin; });
  const box = document.getElementById('account');
  if (!box) return;
  if (me.authenticated) {
    box.innerHTML = `<span>Signed in as <strong>${esc(me.username)}</strong></span>
      <button type="button" class="link" id="signout-btn">Sign out</button>`;
    document.getElementById('signout-btn').addEventListener('click', signOut);
  } else {
    box.innerHTML = `<a href="${esc(signInUrl())}">Sign in</a><a href="/register">Register</a>`;
  }
});

/** Opens a Blob (PDF / image) as a download with the given file name. */
function downloadBlob(blob, name) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url; a.download = name;
  document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10000);
}

const fmtMeal = (code) => ({ VEG: 'Vegetarian', NON_VEG: 'Non-vegetarian', NONE: 'No meal' }[code] || code || 'No meal');
