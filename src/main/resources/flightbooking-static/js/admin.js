/*
 * Admin dashboard (ADMIN only – uses the AERO sign-in session).
 *   GET /api/admin/dashboard
 *   GET /api/admin/bookings?status=&limit=
 * Passenger figures count travellers: a 3-seat booking counts as 3 passengers.
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const dash = $('dashboard');
  const alertEl = $('alert');
  const refreshBtn = $('refresh-btn');
  const bookingsForm = $('bookings-form');
  const limitEl = $('limit');
  const a11y = initValidationA11y(bookingsForm);

  const pct = (part, whole) => (whole > 0 ? Math.round((part / whole) * 1000) / 10 : 0);

  function meter(part, whole, label) {
    const p = pct(part, whole);
    return `<div class="meter" title="${esc(label)}">
      <div class="track" role="img" aria-label="${esc(label)}"><div class="fill" style="width:${Math.min(p, 100)}%"></div></div>
      <span class="pct">${p}%</span></div>`;
  }

  function kpi(label, value, sub = '') {
    return `<div class="kpi"><div class="label">${esc(label)}</div><div class="value">${esc(value)}</div>${sub ? `<div class="sub">${esc(sub)}</div>` : ''}</div>`;
  }

  function statusBadge(s) {
    return s === 'CONFIRMED' ? '<span class="badge good">Confirmed</span>' : '<span class="badge bad">Cancelled</span>';
  }
  function checkinBadge(row) {
    if (row.bookingStatus !== 'CONFIRMED') return '<span class="badge">—</span>';
    return row.checkinStatus === 'CHECKED_IN' ? '<span class="badge good">Checked in</span>' : '<span class="badge warn">Pending</span>';
  }

  function bookingsTable(rows, caption) {
    if (!rows.length) return '<p class="empty">No bookings to show.</p>';
    return `<div class="table-wrap"><table>
      <caption class="visually-hidden">${esc(caption)}</caption>
      <thead><tr><th>PNR</th><th>Passenger(s)</th><th>Flight</th><th>Route</th><th>Departure</th><th>Seat(s)</th><th class="num">Fare</th><th>Status</th><th>Check-in</th><th>Booked</th></tr></thead>
      <tbody>${rows.map((r) => `<tr>
        <td class="mono"><a href="booking.html?pnr=${encodeURIComponent(r.pnr)}">${esc(r.pnr)}</a></td>
        <td>${esc(r.passengerName)}${r.passengerCount > 1 ? ` <span class="badge info">+${r.passengerCount - 1}</span>` : ''}</td>
        <td>${esc(r.flightNumber)}</td>
        <td>${esc(r.route.replace(' -> ', ' → '))}</td>
        <td class="nowrap">${esc(fmt.dateTime(r.departureTime))}</td>
        <td>${esc(r.seatNumbers || r.seatNumber)}</td>
        <td class="num nowrap">${esc(fmt.money(r.totalFare))}</td>
        <td>${statusBadge(r.bookingStatus)}</td>
        <td>${checkinBadge(r)}</td>
        <td class="nowrap">${esc(fmt.dateTime(r.bookingTime))}</td>
      </tr>`).join('')}</tbody></table></div>`;
  }

  function render(d) {
    $('generated-at').textContent = `Updated ${fmt.dateTime(d.generatedAt)}`;
    const load = pct(d.totalOccupiedSeats, d.totalSeats);
    const flights = d.flightWisePassengerCounts;

    dash.innerHTML = `
      <section class="kpis" aria-label="Summary">
        ${kpi('Flights', d.totalFlights)}
        ${kpi('Total bookings', d.totalBookings)}
        ${kpi('Confirmed', d.confirmedBookings)}
        ${kpi('Cancelled', d.cancelledBookings)}
        ${kpi('Passengers', d.confirmedPassengers, 'on confirmed bookings')}
        ${kpi('Checked in', d.checkedInPassengers, 'confirmed passengers')}
        ${kpi('Pending check-in', d.pendingCheckins, 'confirmed passengers')}
        ${kpi('Seats occupied', `${d.totalOccupiedSeats} / ${d.totalSeats}`, `${load}% load factor`)}
        ${kpi('Seats available', d.totalAvailableSeats)}
      </section>

      <section class="card" aria-labelledby="fw-heading">
        <h2 id="fw-heading">Flight-wise passengers</h2>
        <div class="table-wrap"><table>
          <caption class="visually-hidden">Passenger and seat counts per flight</caption>
          <thead><tr>
            <th>Flight</th><th>Route</th><th>Departure</th>
            <th class="num">Confirmed</th><th class="num">Checked in</th><th class="num">Pending</th><th class="num">Cancelled</th>
            <th class="num">Available</th><th>Seat occupancy</th><th><span class="visually-hidden">Actions</span></th>
          </tr></thead>
          <tbody>${flights.length ? flights.map((f) => `<tr>
            <td><a href="flight.html?id=${encodeURIComponent(f.flightId)}">${esc(f.flightNumber)}</a></td>
            <td>${esc(f.source)} → ${esc(f.destination)}</td>
            <td class="nowrap">${esc(fmt.dateTime(f.departureTime))}</td>
            <td class="num">${f.confirmedPassengers}</td>
            <td class="num">${f.checkedInPassengers}</td>
            <td class="num">${f.pendingCheckins}</td>
            <td class="num">${f.cancelledBookings}</td>
            <td class="num">${f.availableSeats} / ${f.totalSeats}</td>
            <td>${meter(f.occupiedSeats, f.totalSeats, `${f.occupiedSeats} of ${f.totalSeats} seats occupied`)}</td>
            <td><a class="btn secondary small" href="manifest.html?flightId=${encodeURIComponent(f.flightId)}">Manifest</a></td>
          </tr>`).join('') : '<tr><td colspan="10" class="empty">No flights.</td></tr>'}</tbody>
        </table></div>
      </section>

      <section class="card" aria-labelledby="recent-heading">
        <h2 id="recent-heading">Recent bookings</h2>
        ${bookingsTable(d.recentBookings, '10 most recent bookings')}
      </section>`;
  }

  async function loadDashboard() {
    clearAlert(alertEl);
    setBusy(refreshBtn, true, 'Refreshing…');
    try {
      render(await Api.getDashboard());
    } catch (err) {
      dash.innerHTML = '';
      showError(alertEl, err);
    } finally {
      setBusy(refreshBtn, false);
    }
  }

  async function loadBookings() {
    const out = $('bookings');
    const btn = $('bookings-btn');
    const bAlert = $('bookings-alert');
    clearAlert(bAlert);
    out.innerHTML = loadingHtml('Loading bookings…');
    setBusy(btn, true, 'Loading…');
    try {
      const status = $('status').value;
      const rows = await Api.getAdminBookings({ status, limit: limitEl.value });
      out.innerHTML = `<p class="small muted">${rows.length} booking${rows.length === 1 ? '' : 's'}, newest first</p>`
        + bookingsTable(rows, 'Bookings, newest first');
    } catch (err) {
      out.innerHTML = '';
      showError(bAlert, err);
    } finally {
      setBusy(btn, false);
    }
  }

  limitEl.addEventListener('input', () => {
    limitEl.setCustomValidity('');
    if (!limitEl.checkValidity()) limitEl.setCustomValidity('Enter a whole number from 1 to 500.');
    a11y.syncAll();
  });

  bookingsForm.addEventListener('submit', (e) => {
    e.preventDefault();
    if (!bookingsForm.checkValidity()) {
      bookingsForm.reportValidity();
      return;
    }
    loadBookings();
  });
  $('status').addEventListener('change', () => bookingsForm.requestSubmit());

  refreshBtn.addEventListener('click', () => { loadDashboard(); loadBookings(); });

  loadDashboard();
  loadBookings();
})();
