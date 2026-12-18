/*
 * FlightBooking REST API client.
 *
 * The pages are served by the unified AERO + FlightBooking application under
 * /flightbooking/ and call /api/** on the SAME origin, so the AERO sign-in
 * session cookie is sent automatically and no CORS is involved. To call a
 * different server (e.g. from a static dev server), set window.FB_API_BASE
 * before this script and list that origin in flightbooking.cors.allowed-origins.
 */
const FB_API_BASE = window.FB_API_BASE !== undefined ? window.FB_API_BASE : '';

const REQUEST_TIMEOUT_MS = 15000;

class ApiError extends Error {
  constructor(status, message, body) {
    super(message);
    this.name = 'ApiError';
    this.status = status;   // HTTP status, or 0 when the server could not be reached
    this.body = body;
  }
}

/*
 * Manage-booking tokens (PNR + last name verification, or returned when the
 * booking is made). Kept per PNR in sessionStorage – this browser tab only –
 * and sent as X-Manage-Token on lookup, cancellation and check-in.
 */
const ManageTokens = {
  KEY: 'fbManageTokens',
  all() { try { return JSON.parse(sessionStorage.getItem(this.KEY) || '{}'); } catch { return {}; } },
  get(pnr) { return pnr ? this.all()[String(pnr).toUpperCase()] : undefined; },
  set(pnr, token) {
    if (!pnr || !token) return;
    try { const t = this.all(); t[String(pnr).toUpperCase()] = token; sessionStorage.setItem(this.KEY, JSON.stringify(t)); } catch { /* storage unavailable */ }
  },
  forget(pnr) { try { const t = this.all(); delete t[String(pnr).toUpperCase()]; sessionStorage.setItem(this.KEY, JSON.stringify(t)); } catch { /* ignore */ } },
};
const tokenHeader = (pnr) => (ManageTokens.get(pnr) ? { 'X-Manage-Token': ManageTokens.get(pnr) } : {});

async function apiRequest(path, { method = 'GET', body, signal, headers = {} } = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(new DOMException('Timed out', 'TimeoutError')), REQUEST_TIMEOUT_MS);
  if (signal) signal.addEventListener('abort', () => controller.abort(signal.reason), { once: true });

  let response;
  try {
    response = await fetch(FB_API_BASE + path, {
      method,
      headers: body !== undefined
        ? { 'Content-Type': 'application/json', Accept: 'application/json', ...headers }
        : { Accept: 'application/json', ...headers },
      body: body !== undefined ? JSON.stringify(body) : undefined,
      credentials: 'same-origin',   // send the AERO sign-in session for admin endpoints
      signal: controller.signal,
    });
  } catch (err) {
    if (signal?.aborted) throw err;
    if (controller.signal.aborted) {
      throw new ApiError(0, 'The FlightBooking server took too long to respond. Please try again.');
    }
    throw new ApiError(0, 'Cannot reach the server. Check that the application is running and try again.');
  } finally {
    clearTimeout(timer);
  }

  const isJson = (response.headers.get('Content-Type') || '').includes('application/json');
  const data = isJson ? await response.json().catch(() => null) : null;

  if (!response.ok) {
    // GlobalExceptionHandler and the security layer return { timestamp, status, error, message }
    let message = data?.message || `Request failed (${response.status} ${response.statusText}).`;
    if (response.status === 401) message = path.startsWith('/api/admin') || path.endsWith('/manifest')
      ? 'Your administrator session has ended or you are not signed in. Sign in to continue.'
      : 'Please confirm this booking with its PNR and last name.';
    if (response.status === 403) message = 'You are signed in without administrator rights. Sign in with an ADMIN account.';
    throw new ApiError(response.status, message, data);
  }
  return data;
}

const enc = encodeURIComponent;

const Api = {
  // flights
  getFlights: () => apiRequest('/api/flights'),
  searchFlights: ({ source, destination, departureDate }) => {
    const q = new URLSearchParams();
    if (source) q.set('source', source);
    if (destination) q.set('destination', destination);
    if (departureDate) q.set('departureDate', departureDate);
    return apiRequest('/api/flights/search?' + q.toString());
  },
  getFlight: (id) => apiRequest(`/api/flights/${enc(id)}`),
  getSeatMap: (id) => apiRequest(`/api/flights/${enc(id)}/seats`),
  getManifest: (id) => apiRequest(`/api/flights/${enc(id)}/manifest`),

  // bookings
  createBooking: async (payload) => {
    const b = await apiRequest('/api/bookings', { method: 'POST', body: payload });
    ManageTokens.set(b.pnr, b.manageToken);           // the booker may manage it right away
    return b;
  },
  /** Passenger verification: PNR + last name of a traveller -> booking, flight and manage token. */
  manageBooking: async (pnr, lastName) => {
    const r = await apiRequest('/api/bookings/manage', { method: 'POST', body: { pnr, lastName } });
    ManageTokens.set(r.pnr, r.manageToken);
    return r;
  },
  hasManageToken: (pnr) => !!ManageTokens.get(pnr),
  forgetManageToken: (pnr) => ManageTokens.forget(pnr),
  getBookingByPnr: (pnr) => apiRequest(`/api/bookings/pnr/${enc(pnr)}`, { headers: tokenHeader(pnr) }),
  cancelByPnr: (pnr) => apiRequest(`/api/bookings/pnr/${enc(pnr)}/cancel`, { method: 'POST', headers: tokenHeader(pnr) }),
  checkIn: (bookingId, pnr) => apiRequest(`/api/checkin/${enc(bookingId)}`, { method: 'POST', headers: tokenHeader(pnr) }),
  checkInPassenger: (bookingId, passengerId, pnr) =>
    apiRequest(`/api/checkin/${enc(bookingId)}/passengers/${enc(passengerId)}`, { method: 'POST', headers: tokenHeader(pnr) }),

  // admin
  getDashboard: () => apiRequest('/api/admin/dashboard'),
  getAdminBookings: ({ status, limit }) => {
    const q = new URLSearchParams();
    if (status) q.set('status', status);
    if (limit) q.set('limit', limit);
    return apiRequest('/api/admin/bookings?' + q.toString());
  },
};
