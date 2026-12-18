/*
 * Admin – manage: payments (verify direct-UPI transfers), flights and seats,
 * passengers, meal prices and the database audit. All calls are ADMIN-only.
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const alertEl = $('alert');
  const ok = (msg) => showAlert(alertEl, 'success', msg);
  const fail = (err) => showError(alertEl, err);

  /* ── payments ─────────────────────────────────────────────────────────── */
  async function loadPayments() {
    try {
      const rows = await Api.adminPayments($('pay-filter').value);
      $('payments').innerHTML = rows.length ? `<div class="table-wrap"><table><thead><tr><th>Reference</th><th>Booking</th><th>Mode</th>
        <th class="num">Amount</th><th>Status</th><th>UTR / provider id</th><th>Updated</th><th></th></tr></thead><tbody>
        ${rows.map((p) => `<tr><td class="mono">${esc(p.reference)}</td><td>${esc(p.bookingId)}</td><td>${esc(p.provider)}</td>
          <td class="num">${esc(fmt.money(p.amount))}</td><td>${esc(p.status)}${p.failureReason ? `<br><span class="small muted">${esc(p.failureReason)}</span>` : ''}</td>
          <td class="mono small">${esc(p.utr || p.providerPaymentId || '—')}</td><td class="nowrap">${esc(fmt.dateTime(p.updatedAt))}</td>
          <td>${['PENDING', 'AWAITING_VERIFICATION'].includes(p.status) && p.provider === 'UPI_DIRECT'
            ? `<button class="btn good small" data-approve="${esc(p.reference)}">Payment received</button>
               <button class="btn danger small" data-reject="${esc(p.reference)}">Not received</button>` : ''}</td></tr>`).join('')}
        </tbody></table></div>` : '<p class="empty">No payments.</p>';
    } catch (err) { fail(err); }
  }
  $('pay-filter').addEventListener('change', loadPayments);
  $('payments').addEventListener('click', async (e) => {
    const approve = e.target.dataset.approve;
    const reject = e.target.dataset.reject;
    if (!approve && !reject) return;
    if (approve && !confirm('Confirm only if this exact amount and UTR appear in the merchant bank account. Approve the payment?')) return;
    try {
      await Api.adminVerifyPayment(approve || reject, !!approve, approve ? null : 'Not found in the merchant account.');
      ok(approve ? 'Payment confirmed; the booking is now CONFIRMED.' : 'Payment marked as not received.');
      loadPayments();
    } catch (err) { fail(err); }
  });

  /* ── flights + seats ──────────────────────────────────────────────────── */
  async function loadFlights() {
    try {
      const flights = await Api.adminFlightStats();
      $('flights').innerHTML = `<div class="table-wrap"><table><thead><tr><th>Flight</th><th>Route</th><th>Departure</th>
        <th class="num">Available</th><th class="num">Occupied</th><th>Price (₹)</th><th></th></tr></thead><tbody>
        ${await Promise.all(flights.map(async (f) => {
          const full = await Api.getFlight(f.flightId);
          return `<tr><td>${esc(f.flightNumber)}</td><td>${esc(f.source)} → ${esc(f.destination)}</td>
            <td class="nowrap">${esc(fmt.dateTime(f.departureTime))}</td><td class="num">${f.availableSeats} / ${f.totalSeats}</td>
            <td class="num">${f.occupiedSeats}</td>
            <td><input type="number" min="0" step="0.01" value="${esc(full.price)}" style="width:7rem" aria-label="Price of ${esc(f.flightNumber)}"
              data-price="${f.flightId}"> <button class="btn secondary small" data-save="${f.flightId}">Save</button></td>
            <td><button class="btn small" data-seats="${f.flightId}">Seats</button></td></tr>`;
        })).then((r) => r.join(''))}</tbody></table></div>`;
    } catch (err) { fail(err); }
  }
  $('flights').addEventListener('click', async (e) => {
    const save = e.target.dataset.save;
    const seats = e.target.dataset.seats;
    try {
      if (save) {
        await Api.adminUpdateFlight(save, { price: document.querySelector(`[data-price="${save}"]`).value });
        ok('Price updated.');
      }
      if (seats) {
        const m = await Api.adminSeats(seats);
        const taken = m.seats.filter((s) => s.status !== 'AVAILABLE');
        $('seat-detail').innerHTML = `<h3 style="margin-top:1rem">${esc(m.flight.flightNumber)} – ${m.occupied} of ${m.flight.totalSeats} seats taken</h3>
          ${taken.length ? `<div class="table-wrap"><table><thead><tr><th>Seat</th><th>Status</th><th>PNR</th><th>Passenger</th><th>Meal</th><th>Check-in</th></tr></thead>
          <tbody>${taken.map((s) => `<tr><td>${esc(s.seatNumber)}</td><td>${esc(s.status)}</td><td class="mono">${esc(s.pnr)}</td>
            <td>${esc(s.passengerName || '')}</td><td>${esc(fmtMeal(s.meal))}</td><td>${esc(fmt.checkin(s.checkinStatus))}</td></tr>`).join('')}</tbody></table></div>`
          : '<p class="empty">All seats are available.</p>'}`;
      }
    } catch (err) { fail(err); }
  });
  $('flight-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      const f = await Api.adminCreateFlight({ flightNumber: $('f-number').value.trim(), source: $('f-source').value.trim(),
        destination: $('f-dest').value.trim(), departureTime: $('f-dep').value, arrivalTime: $('f-arr').value,
        totalSeats: $('f-seats').value, seatLayout: $('f-layout').value, price: $('f-price').value });
      ok(`Flight ${f.flightNumber} added.`);
      e.target.reset();
      loadFlights();
    } catch (err) { fail(err); }
  });

  /* ── passengers ───────────────────────────────────────────────────────── */
  $('pax-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      const rows = await Api.adminPassengers($('pax-q').value.trim());
      $('passengers').innerHTML = rows.length ? `<div class="table-wrap"><table><thead><tr><th>Passenger</th><th>PNR</th><th>Flight</th><th>Seat</th>
        <th>Meal</th><th>Booking</th><th>Check-in</th><th>Boarded</th><th>Account</th></tr></thead><tbody>
        ${rows.map((r) => `<tr><td>${esc(r.PASSENGER_NAME)}</td><td class="mono"><a href="booking.html?pnr=${encodeURIComponent(r.PNR)}">${esc(r.PNR)}</a></td>
          <td>${esc(r.FLIGHT_NUMBER)}</td><td>${esc(r.SEAT_NUMBER)}</td><td>${esc(fmtMeal(r.MEAL_PREFERENCE))}</td>
          <td>${esc(r.BOOKING_STATUS)}</td><td>${esc(fmt.checkin(r.CHECKIN_STATUS))}</td><td>${r.BOARDED_AT ? esc(fmt.dateTime(r.BOARDED_AT)) : '—'}</td>
          <td>${esc(r.USER_ACCOUNT || '—')}</td></tr>`).join('')}</tbody></table></div>` : '<p class="empty">No passengers match.</p>';
    } catch (err) { fail(err); }
  });

  /* ── meals ────────────────────────────────────────────────────────────── */
  async function loadMeals() {
    try {
      const p = await Api.pricing();
      $('meals').innerHTML = `<p class="small muted">Tax ${esc(p.taxPercent)}% on tickets · booking fee ${esc(fmt.money(p.bookingFee))} (server configuration)</p>
        <div class="table-wrap"><table><thead><tr><th>Meal</th><th>Price (₹)</th><th></th></tr></thead><tbody>
        ${p.meals.filter((m) => m.code !== 'NONE').map((m) => `<tr><td>${esc(m.name)}</td>
          <td><input type="number" min="0" step="0.01" value="${esc(m.price)}" data-meal="${esc(m.code)}" style="width:7rem" aria-label="Price of ${esc(m.name)}"></td>
          <td><button class="btn secondary small" data-save-meal="${esc(m.code)}">Save</button></td></tr>`).join('')}</tbody></table></div>`;
    } catch (err) { fail(err); }
  }
  $('meals').addEventListener('click', async (e) => {
    const code = e.target.dataset.saveMeal;
    if (!code) return;
    try {
      await Api.adminUpdateMeal(code, { price: document.querySelector(`[data-meal="${code}"]`).value, available: true });
      ok('Meal price updated.');
    } catch (err) { fail(err); }
  });

  /* ── payment setup (readiness; secrets are never shown) ─────────────── */
  const yes = (v) => (v ? '<span class="badge good">set</span>' : '<span class="badge bad">missing</span>');
  async function loadPayConfig() {
    try {
      const c = await Api.adminPaymentConfig();
      const rz = c.razorpay;
      $('pay-config').innerHTML = `
        <p>Mode: <strong class="mono">${esc(c.mode)}</strong>
          ${c.ready ? '<span class="badge good">ready for real payments</span>' : '<span class="badge warn">not ready for real payments</span>'}</p>
        ${c.missing.length ? `<div class="alert error"><strong>Missing:</strong><ul>${c.missing.map((m) => `<li>${esc(m)}</li>`).join('')}</ul></div>` : ''}
        ${c.notes.map((n) => `<p class="small">${esc(n)}</p>`).join('')}
        <div class="grid-2"><div class="table-wrap"><table><caption class="visually-hidden">Direct UPI</caption>
          <thead><tr><th colspan="2">Direct UPI (PAYMENT_MODE=UPI_DIRECT)</th></tr></thead><tbody>
          <tr><td>Merchant UPI ID (PAYMENT_UPI_VPA)</td><td class="mono">${esc(c.upi.merchantVpa || '—')}</td></tr>
          <tr><td>Payee name (PAYMENT_UPI_PAYEE_NAME)</td><td>${esc(c.upi.payeeName || '—')}</td></tr></tbody></table></div>
        <div class="table-wrap"><table><caption class="visually-hidden">Razorpay</caption>
          <thead><tr><th colspan="2">Razorpay (PAYMENT_MODE=RAZORPAY)</th></tr></thead><tbody>
          <tr><td>Key id (RAZORPAY_KEY_ID)</td><td>${yes(rz.keyIdConfigured)} ${rz.keyMode ? `<span class="mono">${esc(rz.keyMode)}</span>` : ''}</td></tr>
          <tr><td>Key secret (RAZORPAY_KEY_SECRET)</td><td>${yes(rz.keySecretConfigured)}</td></tr>
          <tr><td>Webhook secret (RAZORPAY_WEBHOOK_SECRET)</td><td>${yes(rz.webhookSecretConfigured)}</td></tr>
          <tr><td>Webhook URL to register</td><td class="mono small" style="white-space:normal;word-break:break-all">${esc(rz.webhookUrl || 'set APP_BASE_URL')}</td></tr>
          <tr><td>Webhook events</td><td class="mono small" style="white-space:normal">${esc(rz.webhookEvents.join(', '))}</td></tr></tbody></table>
          ${c.mode === 'RAZORPAY' ? '<button class="btn small" type="button" id="rzp-check" style="margin-top:.5rem">Test Razorpay API keys</button> <span id="rzp-check-out" class="small"></span>' : ''}
        </div></div>`;
      $('rzp-check')?.addEventListener('click', async (e) => {
        setBusy(e.currentTarget, true, 'Checking…');
        try { const r = await Api.adminRazorpayCheck(); $('rzp-check-out').textContent = r.message; }
        catch (err) { fail(err); } finally { setBusy(e.currentTarget, false); }
      });
    } catch (err) { fail(err); }
  }

  /* ── database audit ───────────────────────────────────────────────────── */
  async function loadAudit() {
    try {
      const a = await Api.adminAudit();
      const bad = Object.entries(a.consistency).filter(([, v]) => v !== 0);
      $('audit').innerHTML = `<p class="small">Database <span class="mono">${esc(a.database)}</span>, schema version ${esc(a.schemaVersion)} ·
          ${bad.length ? `<span class="badge bad">${bad.length} consistency issue(s)</span>` : '<span class="badge good">All consistency checks pass</span>'}</p>
        <div class="grid-2"><div class="table-wrap"><table><thead><tr><th>Table</th><th class="num">Rows</th></tr></thead><tbody>
          ${a.tables.map((t) => `<tr><td class="mono">${esc(t.table)}</td><td class="num">${t.rows}</td></tr>`).join('')}</tbody></table></div>
        <div class="table-wrap"><table><thead><tr><th>Check</th><th class="num">Problems</th></tr></thead><tbody>
          ${Object.entries(a.consistency).map(([k, v]) => `<tr><td>${esc(k)}</td><td class="num">${v === 0 ? '0 ✓' : `<strong>${v}</strong>`}</td></tr>`).join('')}
        </tbody></table></div></div>`;
    } catch (err) { fail(err); }
  }

  loadPayConfig();
  loadPayments();
  loadFlights();
  loadMeals();
  loadAudit();
})();
