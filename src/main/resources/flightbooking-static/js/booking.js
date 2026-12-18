/*
 * PNR lookup, cancellation, check-in and boarding passes.
 *   GET  /api/bookings/pnr/{pnr}                          -> { pnr, booking (with passengers[]), flight }
 *   POST /api/bookings/pnr/{pnr}/cancel                   -> { message, releasedSeats, availableSeats, ... }
 *   POST /api/checkin/{bookingId}                         -> checks in every traveller
 *   POST /api/checkin/{bookingId}/passengers/{passengerId} -> checks in one traveller
 *
 * The FlightBooking backend has no boarding-pass endpoint; each boarding pass
 * shown here is built from the PNR lookup, for travellers the backend reports
 * as CHECKED_IN.
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const form = $('pnr-form');
  const pnrEl = $('pnr');
  const findBtn = $('find-btn');
  const alertEl = $('alert');
  const result = $('result');
  const a11y = initValidationA11y(form);
  const PNR_PATTERN = /^[A-Z0-9]{6}$/;

  let data = null; // last PNR lookup response

  function validate() {
    const v = pnrEl.value.trim().toUpperCase();
    pnrEl.setCustomValidity(!v ? 'Enter your PNR.' : !PNR_PATTERN.test(v) ? 'A PNR is 6 letters or digits, e.g. KM4R7T.' : '');
    a11y.syncAll();
  }
  pnrEl.addEventListener('input', () => {
    const pos = pnrEl.selectionStart;
    pnrEl.value = pnrEl.value.toUpperCase();
    pnrEl.setSelectionRange(pos, pos);
    validate();
  });

  const lastNameEl = $('lastName');

  /**
   * With a last name: verify PNR + last name (gets a manage token for this tab).
   * Without: use a token already held for this PNR, or an administrator session.
   */
  async function lookup(pnr, { keepAlert = false, lastName = '' } = {}) {
    if (!keepAlert) clearAlert(alertEl);
    result.innerHTML = loadingHtml('Looking up booking…');
    setBusy(findBtn, true, 'Searching…');
    try {
      data = lastName ? await Api.manageBooking(pnr, lastName) : await Api.getBookingByPnr(pnr);
      history.replaceState(null, '', `?pnr=${encodeURIComponent(pnr)}`);
      render();
    } catch (err) {
      data = null;
      result.innerHTML = '';
      if (err instanceof ApiError && (err.status === 401 || err.status === 403)) {
        Api.forgetManageToken(pnr);
        showAlert(alertEl, 'info', 'To protect your booking, enter the last name of one of its travellers together with the PNR.');
        lastNameEl.focus();
      } else {
        showAlert(alertEl, 'error', err instanceof ApiError && err.status === 404
          ? 'No booking matches this PNR and last name. Check both and try again.' : errorMessage(err));
      }
    } finally {
      setBusy(findBtn, false);
    }
  }

  function checkinState(b, f) {
    if (b.bookingStatus !== 'CONFIRMED') return { allowed: false, reason: 'Cancelled bookings cannot check in.' };
    if (b.checkinStatus === 'CHECKED_IN') return { allowed: false, reason: `Checked in at ${fmt.dateTime(b.checkinTime)}.` };
    const { opensAt, closesAt } = Rules.checkinWindow(f);
    const now = new Date();
    if (Rules.hasDeparted(f)) return { allowed: false, reason: 'The flight has departed.' };
    if (now < opensAt) return { allowed: false, reason: `Check-in opens at ${fmt.dateTime(opensAt)} (48 hours before departure).` };
    if (now >= closesAt) return { allowed: false, reason: `Check-in closed at ${fmt.dateTime(closesAt)} (1 hour before departure).` };
    return { allowed: true, reason: `Check-in is open until ${fmt.dateTime(closesAt)}.` };
  }

  /** Travellers of the booking (older responses without passengers[] -> the lead passenger). */
  function travellers(b) {
    return b.passengers?.length ? b.passengers
      : [{ passengerId: null, passengerName: b.passengerName, seatNumber: b.seatNumber, checkinStatus: b.checkinStatus, checkinTime: b.checkinTime }];
  }

  function passengersHtml(b, ci) {
    const pax = travellers(b);
    const perPassenger = pax.length > 1 && ci.allowed;
    return `<div class="table-wrap"><table class="pax-table">
      <caption class="visually-hidden">Travellers in this booking</caption>
      <thead><tr><th>Traveller</th><th>Seat</th><th>Type</th><th>Meal</th><th>Check-in</th>${perPassenger ? '<th><span class="visually-hidden">Action</span></th>' : ''}</tr></thead>
      <tbody>${pax.map((p) => `<tr>
        <td>${esc(p.passengerName)}</td>
        <td><strong>${esc(p.seatNumber)}</strong></td>
        <td>${esc(fmt.seatType(p.seatType))}</td>
        <td>${esc(fmtMeal(p.mealPreference))}</td>
        <td>${p.checkinStatus === 'CHECKED_IN'
          ? `<span class="badge good">Checked in</span> <span class="small muted">${esc(fmt.dateTime(p.checkinTime))}</span>`
          : '<span class="badge">Not checked in</span>'}</td>
        ${perPassenger ? `<td>${p.checkinStatus === 'CHECKED_IN' ? ''
          : `<button class="btn good small" type="button" data-checkin-passenger="${esc(p.passengerId)}">Check in</button>`}</td>` : ''}
      </tr>`).join('')}</tbody></table></div>`;
  }

  function render() {
    const { booking: b, flight: f } = data;
    const confirmed = b.bookingStatus === 'CONFIRMED';
    const departed = Rules.hasDeparted(f);
    const ci = checkinState(b, f);
    const pax = travellers(b);
    const seatList = pax.map((p) => p.seatNumber).join(', ');
    const statusBadge = ({ CONFIRMED: '<span class="badge good">CONFIRMED</span>', CANCELLED: '<span class="badge bad">CANCELLED</span>',
      PENDING_PAYMENT: '<span class="badge warn">AWAITING PAYMENT</span>', EXPIRED: '<span class="badge">EXPIRED</span>' })[b.bookingStatus] || esc(b.bookingStatus);
    const ciBadge = b.checkinStatus === 'CHECKED_IN' ? '<span class="badge good">Checked in</span>'
      : pax.some((p) => p.checkinStatus === 'CHECKED_IN') ? '<span class="badge warn">Partly checked in</span>'
      : '<span class="badge">Not checked in</span>';

    result.innerHTML = `
      <div class="grid-2">
        <section class="card" aria-labelledby="bk-heading">
          <div class="page-title" style="margin-bottom:.75rem">
            <h2 id="bk-heading" style="margin:0">Booking <span class="mono">${esc(data.pnr)}</span></h2>
            <span>${statusBadge} ${ciBadge}</span>
          </div>
          ${passengersHtml(b, ci)}
          <dl class="details" style="margin-top:1rem">
            <dt>Email</dt><dd>${esc(b.email)}</dd>
            <dt>Phone</dt><dd>${esc(b.phone)}</dd>
            <dt>Booking ID</dt><dd>${esc(b.bookingId)}</dd>
            <dt>Total fare</dt><dd>${esc(fmt.money(b.totalFare))}${Number(b.taxTotal) > 0 || Number(b.mealTotal) > 0 || Number(b.discountAmount) > 0
              ? ` <span class="small muted">(tickets ${esc(fmt.money(b.baseFare))}${Number(b.discountAmount) > 0 ? `, discount −${esc(fmt.money(b.discountAmount))}` : ''}${Number(b.mealTotal) > 0 ? `, meals ${esc(fmt.money(b.mealTotal))}` : ''}${Number(b.taxTotal) > 0 ? `, taxes ${esc(fmt.money(b.taxTotal))}` : ''})</span>` : ''}</dd>
            ${b.fareCategory ? `<dt>Fare category</dt><dd>${esc(({ REGULAR: 'Regular', STUDENT: 'Student', ARMED_FORCES: 'Armed Forces', SENIOR: 'Senior Citizen' })[b.fareCategory] || b.fareCategory)}${Number(b.discountPercent) > 0 ? ` – ${esc(Number(b.discountPercent))}% off the base fare` : ''}</dd>` : ''}
            <dt>Booked at</dt><dd>${esc(fmt.dateTime(b.bookingTime))}</dd>
            ${b.cancelledAt ? `<dt>Cancelled at</dt><dd>${esc(fmt.dateTime(b.cancelledAt))}</dd>` : ''}
            ${b.checkinTime ? `<dt>Checked in at</dt><dd>${esc(fmt.dateTime(b.checkinTime))}</dd>` : ''}
          </dl>
          <h3 style="margin-top:1.25rem">Flight</h3>
          <dl class="details">
            <dt>Flight</dt><dd><a href="flight.html?id=${encodeURIComponent(f.flightId)}">${esc(f.flightNumber)}</a></dd>
            <dt>Route</dt><dd>${esc(f.source)} → ${esc(f.destination)}</dd>
            <dt>Departure</dt><dd>${esc(fmt.dateTime(f.departureTime))} ${departed ? '<span class="badge bad">Departed</span>' : ''}</dd>
            <dt>Arrival</dt><dd>${esc(fmt.dateTime(f.arrivalTime))}</dd>
            <dt>Fare</dt><dd>${esc(fmt.money(f.price))}</dd>
          </dl>
        </section>

        <aside>
          <section class="card" aria-labelledby="ci-heading">
            <h2 id="ci-heading">Check-in</h2>
            <p class="small ${ci.allowed ? '' : 'muted'}">${esc(ci.reason)}</p>
            <button class="btn good block" type="button" id="checkin-btn" ${ci.allowed ? '' : 'disabled'}>${b.checkinStatus === 'CHECKED_IN' ? 'Checked in ✓'
              : pax.length > 1 ? `Check in all ${pax.filter((p) => p.checkinStatus !== 'CHECKED_IN').length} remaining travellers` : 'Check in now'}</button>
            ${pax.length > 1 && ci.allowed ? '<p class="small muted" style="margin-top:.5rem">Or check travellers in one by one in the list.</p>' : ''}
          </section>

          <section class="card" aria-labelledby="cx-heading">
            <h2 id="cx-heading">Cancel booking</h2>
            ${b.bookingStatus === 'PENDING_PAYMENT' ? `<p class="small">Seats are held until ${esc(fmt.dateTime(b.holdExpiresAt))} while the payment is completed.</p>
                 <button class="btn good block" type="button" id="pay-btn">Complete payment</button>`
              : b.bookingStatus === 'EXPIRED' ? '<p class="small muted">The payment was not completed in time; the seats were released.</p>'
              : !confirmed ? '<p class="small muted">This booking is already cancelled.</p>'
              : departed ? '<p class="small muted">The flight has departed, so this booking can no longer be cancelled.</p>'
              : `<p class="small">Cancelling releases ${pax.length > 1 ? `all ${pax.length} seats` : 'seat'} <strong>${esc(seatList)}</strong>${pax.length > 1 ? ' for every traveller' : ''}. This cannot be undone.</p>
                 <button class="btn danger block" type="button" id="cancel-btn">Cancel booking</button>
                 <div id="cancel-confirm" hidden>
                   <p class="small"><strong>Cancel booking ${esc(data.pnr)}?</strong></p>
                   <div class="actions">
                     <button class="btn danger" type="button" id="cancel-yes">Yes, cancel it</button>
                     <button class="btn secondary" type="button" id="cancel-no">Keep booking</button>
                   </div>
                 </div>`}
          </section>
        </aside>
      </div>
      ${confirmed ? boardingPassesHtml(b, f) : ''}`;

    bindActions();
    loadQrCodes();
  }

  /** QR images need the same credentials as the API (session or manage token), so they are fetched as blobs. */
  async function loadQrCodes() {
    for (const img of result.querySelectorAll('img[data-qr]')) {
      try { img.src = URL.createObjectURL(await Api.boardingQr(data.pnr, img.dataset.qr)); } catch { img.alt = 'QR code unavailable'; }
    }
  }

  /** One boarding pass per checked-in traveller. */
  function boardingPassesHtml(b, f) {
    const checkedIn = travellers(b).filter((p) => p.checkinStatus === 'CHECKED_IN');
    if (!checkedIn.length) return '';
    return `
      <section class="card" aria-labelledby="bp-heading">
        <div class="page-title no-print">
          <h2 id="bp-heading" style="margin:0">Boarding pass${checkedIn.length > 1 ? `es (${checkedIn.length})` : ''}</h2>
          <span class="actions" style="margin:0">
            <button class="btn small" type="button" id="pdf-btn">Download PDF${checkedIn.length > 1 ? ' (all passengers)' : ''}</button>
            <button class="btn secondary small" type="button" id="print-btn">Print</button>
          </span>
        </div>
        ${checkedIn.map((p) => boardingPassHtml(b, f, p)).join('')}
        <p class="hint" style="margin-top:.5rem">Show the QR code at the gate. Gate and boarding time are shown at the airport.</p>
      </section>`;
  }

  function boardingPassHtml(b, f, p) {
    return `
        <div class="boarding-pass" style="margin-bottom:1rem">
          <div class="bp-main">
            <div class="bp-head"><span class="title">Boarding pass</span><span class="badge good">Checked in</span></div>
            <div class="bp-cities">
              <div><div class="k muted small">From</div><div class="code">${esc(f.source)}</div></div>
              <div aria-hidden="true">✈</div>
              <div><div class="k muted small">To</div><div class="code">${esc(f.destination)}</div></div>
            </div>
            <div class="bp-grid">
              <div><div class="k">Passenger</div><div class="v">${esc(p.passengerName)}</div></div>
              <div><div class="k">Flight</div><div class="v">${esc(f.flightNumber)}</div></div>
              <div><div class="k">Date</div><div class="v">${esc(fmt.date(f.departureTime))}</div></div>
              <div><div class="k">Departure</div><div class="v">${esc(fmt.time(f.departureTime))}</div></div>
              <div><div class="k">Arrival</div><div class="v">${esc(fmt.time(f.arrivalTime))}</div></div>
              <div><div class="k">Checked in</div><div class="v">${esc(fmt.dateTime(p.checkinTime))}</div></div>
              <div><div class="k">Boarding status</div><div class="v" data-boarding-status>${p.boardedAt ? `Boarded ${esc(fmt.time(p.boardedAt))}` : 'Not yet boarded'}</div></div>
              <div><div class="k">Meal</div><div class="v">${esc(fmtMeal(p.mealPreference))}</div></div>
            </div>
            ${p.passengerId && p.boardingPassIssued ? `<button class="btn secondary small no-print" type="button" style="margin-top:.75rem"
                data-pass-pdf="${esc(p.passengerId)}">Download ${esc(p.passengerName)}'s boarding pass (PDF)</button>` : ''}
          </div>
          <div class="bp-stub">
            <div class="k">Seat</div><div class="v big">${esc(p.seatNumber)}</div>
            <div class="k" style="margin-top:.75rem">PNR</div><div class="v mono">${esc(b.pnr)}</div>
            ${p.passengerId && p.boardingPassIssued ? `<img class="qr-img" style="margin-top:.75rem" data-qr="${esc(p.passengerId)}" alt="Boarding QR code for ${esc(p.passengerName)}">
              <p class="hint">Scan with any phone camera to open the ticket verification page.</p>` : ''}
          </div>
        </div>`;
  }

  function bindActions() {
    const checkinBtn = $('checkin-btn');
    checkinBtn?.addEventListener('click', async () => {
      setBusy(checkinBtn, true, 'Checking in…');
      try {
        const res = await Api.checkIn(data.booking.bookingId, data.pnr);
        const pax = res.passengers?.length ? res.passengers : [{ passengerName: res.passengerName, seatNumber: res.seatNumber }];
        showAlert(alertEl, 'success', pax.length > 1
          ? `${res.message} All ${pax.length} travellers are checked in. Boarding passes are below.`
          : `${res.message} ${res.passengerName}, seat ${res.seatNumber}. Your boarding pass is below.`);
        await lookup(data.pnr, { keepAlert: true });
      } catch (err) {
        showAlert(alertEl, 'error', errorMessage(err));
        setBusy(checkinBtn, false);
      }
    });

    result.querySelectorAll('[data-checkin-passenger]').forEach((btn) => {
      btn.addEventListener('click', async () => {
        setBusy(btn, true, 'Checking in…');
        try {
          const res = await Api.checkInPassenger(data.booking.bookingId, btn.dataset.checkinPassenger, data.pnr);
          showAlert(alertEl, 'success', res.message);
          await lookup(data.pnr, { keepAlert: true });
        } catch (err) {
          showAlert(alertEl, 'error', errorMessage(err));
          setBusy(btn, false);
        }
      });
    });

    const cancelBtn = $('cancel-btn');
    const confirmBox = $('cancel-confirm');
    cancelBtn?.addEventListener('click', () => {
      cancelBtn.hidden = true;
      confirmBox.hidden = false;
      $('cancel-no').focus();
    });
    $('cancel-no')?.addEventListener('click', () => {
      confirmBox.hidden = true;
      cancelBtn.hidden = false;
      cancelBtn.focus();
    });
    $('cancel-yes')?.addEventListener('click', async (e) => {
      const yes = e.currentTarget;
      setBusy(yes, true, 'Cancelling…');
      $('cancel-no').disabled = true;
      try {
        const res = await Api.cancelByPnr(data.pnr);
        showAlert(alertEl, 'success', `${res.message} Flight ${res.flightNumber} now has ${res.availableSeats} seats available.`);
        await lookup(data.pnr, { keepAlert: true });
      } catch (err) {
        showAlert(alertEl, 'error', errorMessage(err));
        setBusy(yes, false);
        $('cancel-no').disabled = false;
      }
    });

    $('print-btn')?.addEventListener('click', () => window.print());
    result.querySelectorAll('[data-pass-pdf]').forEach((btn) => btn.addEventListener('click', async () => {
      setBusy(btn, true, 'Preparing PDF…');
      try { downloadBlob(await Api.boardingPassengerPdf(data.pnr, btn.dataset.passPdf), `boarding-pass-${data.pnr}-${btn.dataset.passPdf}.pdf`); }
      catch (err) { showAlert(alertEl, 'error', errorMessage(err)); }
      finally { setBusy(btn, false); }
    }));
    $('pdf-btn')?.addEventListener('click', async (e) => {
      setBusy(e.currentTarget, true, 'Preparing PDF…');
      try { downloadBlob(await Api.boardingPdf(data.pnr), `boarding-pass-${data.pnr}.pdf`); }
      catch (err) { showAlert(alertEl, 'error', errorMessage(err)); }
      finally { setBusy(e.currentTarget, false); }
    });
    $('pay-btn')?.addEventListener('click', async (e) => {
      setBusy(e.currentTarget, true, 'Opening payment…');
      try { const p = await Api.payAgain(data.booking.bookingId); location.href = `payment.html?ref=${encodeURIComponent(p.reference)}`; }
      catch (err) { showAlert(alertEl, 'error', errorMessage(err)); setBusy(e.currentTarget, false); }
    });
  }

  form.addEventListener('submit', (e) => {
    e.preventDefault();
    validate();
    if (!form.checkValidity()) {
      form.reportValidity();
      return;
    }
    lookup(pnrEl.value.trim().toUpperCase(), { lastName: lastNameEl.value.trim() });
  });

  const initial = queryParam('pnr');
  if (initial) {
    pnrEl.value = initial.toUpperCase();
    validate();
    if (form.checkValidity()) lookup(pnrEl.value);
  }
})();
