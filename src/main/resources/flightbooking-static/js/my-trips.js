/*
 * My trips: the signed-in user's bookings (GET /api/my/bookings).
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const out = $('trips');
  const alertEl = $('alert');

  const badge = (s) => ({ CONFIRMED: '<span class="badge good">Confirmed</span>', CANCELLED: '<span class="badge bad">Cancelled</span>',
    PENDING_PAYMENT: '<span class="badge warn">Awaiting payment</span>', EXPIRED: '<span class="badge">Expired</span>' })[s] || esc(s);

  function card({ booking: b, flight: f }) {
    const pax = b.passengers || [];
    const checked = pax.filter((p) => p.checkinStatus === 'CHECKED_IN').length;
    return `<section class="card">
      <div class="page-title" style="margin-bottom:.5rem">
        <h2 style="margin:0">${esc(f.flightNumber)} · ${esc(f.source)} → ${esc(f.destination)}</h2>
        <span>${badge(b.bookingStatus)}</span>
      </div>
      <dl class="details">
        <dt>PNR</dt><dd>${b.pnr ? `<span class="mono">${esc(b.pnr)}</span>` : '<span class="muted">issued after payment</span>'}</dd>
        <dt>Departure</dt><dd>${esc(fmt.dateTime(f.departureTime))}</dd>
        <dt>Travellers</dt><dd>${pax.map((p) => `${esc(p.passengerName)} (${esc(p.seatNumber)}, ${esc(fmtMeal(p.mealPreference))})`).join('<br>')}</dd>
        <dt>Total</dt><dd>${esc(fmt.money(b.totalFare))}</dd>
        ${b.bookingStatus === 'CONFIRMED' ? `<dt>Check-in</dt><dd>${checked} of ${pax.length} checked in</dd>` : ''}
      </dl>
      <div class="actions">
        ${b.bookingStatus === 'CONFIRMED' ? `<a class="btn" href="booking.html?pnr=${encodeURIComponent(b.pnr)}">Manage, check in &amp; boarding passes</a>` : ''}
        ${b.bookingStatus === 'PENDING_PAYMENT' ? `<button class="btn good" type="button" data-pay="${esc(b.bookingId)}">Complete payment</button>` : ''}
        ${['CANCELLED', 'EXPIRED'].includes(b.bookingStatus) && b.pnr ? `<a class="btn secondary" href="booking.html?pnr=${encodeURIComponent(b.pnr)}">View</a>` : ''}
        ${b.bookingStatus === 'EXPIRED' ? `<a class="btn secondary" href="flight.html?id=${encodeURIComponent(b.flightId)}">Book again</a>` : ''}
      </div>
    </section>`;
  }

  (async () => {
    const me = await meReady;
    if (!me.authenticated) {
      out.innerHTML = `<section class="card"><p>Sign in to see the bookings you made with your account.</p>
        <a class="btn" href="${esc(signInUrl())}">Sign in</a> <a class="btn secondary" href="/register">Create an account</a>
        <p class="small muted" style="margin-top:.75rem">Booked without an account? Use <a href="booking.html">Manage booking</a> with your PNR and last name.</p></section>`;
      return;
    }
    try {
      const trips = await Api.myBookings();
      out.innerHTML = trips.length ? trips.map(card).join('')
        : '<section class="card"><p>You have no bookings yet.</p><a class="btn" href="index.html">Find a flight</a></section>';
      out.querySelectorAll('[data-pay]').forEach((btn) => btn.addEventListener('click', async () => {
        setBusy(btn, true, 'Opening payment…');
        try {
          const p = await Api.payAgain(btn.dataset.pay);
          location.href = `payment.html?ref=${encodeURIComponent(p.reference)}`;
        } catch (err) { showError(alertEl, err); setBusy(btn, false); }
      }));
    } catch (err) {
      out.innerHTML = '';
      showError(alertEl, err);
    }
  })();
})();
