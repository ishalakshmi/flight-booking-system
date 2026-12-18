/*
 * Flight details, seat map and booking – one or several seats under one PNR.
 *   GET  /api/flights/{id}
 *   GET  /api/flights/{id}/seats
 *   POST /api/bookings  { email, phone, flightId, passengers: [ { passengerName, seatNumber }, ... ] }
 * The server books all seats or none (409 if any seat was taken meanwhile).
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const flightId = queryParam('id');
  const MAX_SEATS = 9;   // BookingService.MAX_PASSENGERS_PER_BOOKING

  const pageAlert = $('page-alert');
  const seatAlert = $('seat-alert');
  const bookingAlert = $('booking-alert');
  const seatmapEl = $('seatmap');
  const form = $('booking-form');
  const bookBtn = $('book-btn');
  const paxFields = $('passenger-fields');
  const emailEl = $('email');
  const phoneEl = $('phone');
  const a11y = initValidationA11y(form);

  // Same rules as BookingService (the server re-validates everything).
  const NAME_PATTERN = /^[\p{L}][\p{L} .'-]{1,149}$/u;
  const EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;
  const PHONE_PATTERN = /^\+?[0-9]{7,15}$/;

  let flight = null;
  let seatMap = null;
  let selectedSeats = [];          // in the order the traveller picked them
  const names = new Map();         // seat -> typed traveller name (kept while the seat stays selected)
  let bookable = false;

  if (!flightId || !/^[1-9][0-9]*$/.test(flightId)) {
    $('page-loading').hidden = true;
    showAlert(pageAlert, 'error', 'No valid flight was specified. Choose a flight from the flight list.');
    return;
  }

  /* ── validation ──────────────────────────────────────────────────────── */
  function validateFields() {
    paxFields.querySelectorAll('input[data-seat]').forEach((el) => {
      const name = el.value.trim();
      el.setCustomValidity(!name ? `Name of the traveller in seat ${el.dataset.seat} is required.`
        : !NAME_PATTERN.test(name) ? "Name must be 2-150 characters: letters, spaces, '.', ''' or '-'." : '');
    });
    const email = emailEl.value.trim();
    emailEl.setCustomValidity(!email ? 'Email is required.'
      : !EMAIL_PATTERN.test(email) ? 'Enter a valid email address, e.g. name@example.com.' : '');
    const phone = phoneEl.value.trim().replace(/[\s()-]/g, '');
    phoneEl.setCustomValidity(!phone ? 'Phone number is required.'
      : !PHONE_PATTERN.test(phone) ? "Phone must contain 7-15 digits (optionally starting with '+')." : '');
    a11y.syncAll();
  }
  [emailEl, phoneEl].forEach((el) => el.addEventListener('input', validateFields));
  paxFields.addEventListener('input', (e) => {
    if (e.target.dataset.seat) names.set(e.target.dataset.seat, e.target.value);
    validateFields();
  });

  /* ── rendering ───────────────────────────────────────────────────────── */
  const seatInfo = (seatNo) => seatMap?.seats.find((s) => s.seatNumber === seatNo);

  function renderFlight() {
    document.title = `${flight.flightNumber} ${flight.source} → ${flight.destination} – FlightBooking`;
    $('flight-title').textContent = `${flight.flightNumber} · ${flight.source} → ${flight.destination}`;
    $('flight-status').innerHTML = flightStatusBadge(flight);
    const win = Rules.checkinWindow(flight);
    $('flight-details').innerHTML = `
      <dt>Flight</dt><dd>${esc(flight.flightNumber)}</dd>
      <dt>Route</dt><dd>${esc(flight.source)} → ${esc(flight.destination)}</dd>
      <dt>Departure</dt><dd>${esc(fmt.dateTime(flight.departureTime))}</dd>
      <dt>Arrival</dt><dd>${esc(fmt.dateTime(flight.arrivalTime))}</dd>
      <dt>Duration</dt><dd>${esc(fmt.duration(flight.departureTime, flight.arrivalTime))}</dd>
      <dt>Fare</dt><dd>${esc(fmt.money(flight.price))} per seat</dd>
      <dt>Seats available</dt><dd id="avail-seats">${flight.availableSeats} of ${flight.totalSeats}</dd>
      <dt>Cabin layout</dt><dd>${esc(flight.seatLayout)} (${esc(flight.seatLayout.replace(/-/g, '').length)} abreast)</dd>
      <dt>Online check-in</dt><dd>${esc(fmt.dateTime(win.opensAt))} – ${esc(fmt.dateTime(win.closesAt))}</dd>`;

    bookable = !Rules.hasDeparted(flight) && flight.availableSeats > 0;
    if (Rules.hasDeparted(flight)) {
      showAlert(bookingAlert, 'warn', `Flight ${flight.flightNumber} has departed. Bookings are closed.`);
    } else if (flight.availableSeats <= 0) {
      showAlert(bookingAlert, 'warn', `Flight ${flight.flightNumber} is sold out.`);
    }
    [...form.elements].forEach((el) => { el.disabled = !bookable; });
    renderFare();
  }

  function renderFare() {
    const n = selectedSeats.length;
    $('fare').textContent = !flight ? '—'
      : n <= 1 ? fmt.money(flight.price)
      : `${fmt.money(flight.price)} × ${n} = ${fmt.money(Number(flight.price) * n)}`;
  }

  function renderSeatMap() {
    const groups = seatMap.seatLayout.split('-');
    const columns = groups.join('').split('');
    // grid columns: row label, then each group's seats with an aisle between groups
    const template = ['1.6rem'];
    const colIndex = {}; // column letter -> grid column (1-based)
    let gridCol = 2;
    groups.forEach((g, gi) => {
      if (gi > 0) { template.push('18px'); gridCol++; }
      g.split('').forEach((c) => { template.push('34px'); colIndex[c] = gridCol++; });
    });
    seatmapEl.style.gridTemplateColumns = template.join(' ');

    const typeShort = { WINDOW: 'W', MIDDLE: 'M', AISLE: 'A' };
    const parts = [];
    parts.push('<span class="row-label" style="grid-row:1;grid-column:1"></span>');
    columns.forEach((c) => parts.push(`<span class="col-label" style="grid-row:1;grid-column:${colIndex[c]}">${esc(c)}</span>`));
    const rowsSeen = new Set();
    for (const s of seatMap.seats) {
      const gridRow = s.row + 1;
      if (!rowsSeen.has(s.row)) {
        rowsSeen.add(s.row);
        parts.push(`<span class="row-label" style="grid-row:${gridRow};grid-column:1">${s.row}</span>`);
      }
      const booked = s.status === 'BOOKED';
      const isSel = !booked && selectedSeats.includes(s.seatNumber);
      const label = `Seat ${s.seatNumber}, ${fmt.seatType(s.seatType)}, ${booked ? 'booked' : 'available'}`;
      parts.push(`<button type="button" class="seat" style="grid-row:${gridRow};grid-column:${colIndex[s.column]}"
        data-seat="${esc(s.seatNumber)}" data-type="${esc(s.seatType)}" aria-pressed="${isSel}"
        aria-label="${esc(label)}" title="${esc(label)}" ${booked || !bookable ? 'disabled' : ''}>${esc(typeShort[s.seatType] || '')}</button>`);
    }
    seatmapEl.innerHTML = parts.join('');

    const t = seatMap.availableByType || {};
    $('type-counts').innerHTML = `
      <span class="badge good">${seatMap.availableSeats} available</span>
      <span class="badge">${seatMap.bookedSeats} booked</span>
      <span class="badge info">Window ${t.WINDOW ?? 0}</span>
      <span class="badge info">Middle ${t.MIDDLE ?? 0}</span>
      <span class="badge info">Aisle ${t.AISLE ?? 0}</span>`;
    const availEl = $('avail-seats');
    if (availEl) availEl.textContent = `${seatMap.availableSeats} of ${seatMap.totalSeats}`;
  }

  /** One name field per selected seat, in selection order. */
  function renderPassengerFields() {
    const rows = selectedSeats.map((seat, i) => {
      const id = `pax-${seat}`;
      return `<div class="passenger-row">
        <span class="seat-tag" title="${esc(fmt.seatType(seatInfo(seat)?.seatType))} seat">${esc(seat)}</span>
        <div class="field" style="margin:0">
          <label for="${id}" class="visually-hidden">Traveller ${i + 1} full name (seat ${esc(seat)})</label>
          <input id="${id}" data-seat="${esc(seat)}" autocomplete="${i === 0 ? 'name' : 'off'}" required maxlength="150"
                 placeholder="Traveller ${i + 1} full name" value="${esc(names.get(seat) || '')}" data-error="${id}-error">
          <span class="error-msg" id="${id}-error"></span>
        </div>
        <button type="button" class="btn secondary small remove" data-remove="${esc(seat)}"
                aria-label="Remove seat ${esc(seat)}" title="Remove seat ${esc(seat)}">✕</button>
      </div>`;
    });
    paxFields.querySelectorAll('.passenger-row').forEach((r) => r.remove());
    $('no-passengers').hidden = selectedSeats.length > 0;
    paxFields.insertAdjacentHTML('beforeend', rows.join(''));
    paxFields.querySelectorAll('input').forEach((el) => { el.disabled = !bookable; });
  }

  function updateSelection() {
    const el = $('selected-seat');
    const n = selectedSeats.length;
    el.textContent = !n ? 'None – pick seats on the map'
      : `${n} seat${n > 1 ? 's' : ''}: ` + selectedSeats.map((s) => `${s} (${fmt.seatType(seatInfo(s)?.seatType)})`).join(', ');
    seatmapEl.querySelectorAll('.seat').forEach((b) => b.setAttribute('aria-pressed', String(selectedSeats.includes(b.dataset.seat))));
    $('continue-wrap').hidden = !n;
    if (n) $('continue-link').textContent = `Continue with ${n} seat${n > 1 ? 's' : ''}`;
    bookBtn.textContent = n > 1 ? `Confirm booking for ${n} travellers` : 'Confirm booking';
    renderPassengerFields();
    renderFare();
  }

  function toggleSeat(seatNo) {
    clearAlert(seatAlert);
    if (selectedSeats.includes(seatNo)) {
      selectedSeats = selectedSeats.filter((s) => s !== seatNo);
    } else if (selectedSeats.length >= MAX_SEATS) {
      showAlert(seatAlert, 'warn', `A booking can contain at most ${MAX_SEATS} seats.`);
      return;
    } else if (seatMap && selectedSeats.length >= seatMap.availableSeats) {
      showAlert(seatAlert, 'warn', 'No more seats are available on this flight.');
      return;
    } else {
      selectedSeats.push(seatNo);
    }
    [...names.keys()].forEach((s) => { if (!selectedSeats.includes(s)) names.delete(s); });
    updateSelection();
  }

  $('continue-link').addEventListener('click', (e) => {
    e.preventDefault();
    $('booking-card').scrollIntoView({ behavior: 'smooth', block: 'start' });
    paxFields.querySelector('input')?.focus({ preventScroll: true });
  });
  seatmapEl.addEventListener('click', (e) => {
    const btn = e.target.closest('.seat');
    if (btn && !btn.disabled) toggleSeat(btn.dataset.seat);
  });
  paxFields.addEventListener('click', (e) => {
    const seat = e.target.closest('[data-remove]')?.dataset.remove;
    if (seat) toggleSeat(seat);
  });

  /* ── data ────────────────────────────────────────────────────────────── */
  async function refreshSeats(showSpinner = true) {
    const btn = $('refresh-seats');
    if (showSpinner) setBusy(btn, true, 'Refreshing…');
    try {
      const [f, map] = await Promise.all([Api.getFlight(flightId), Api.getSeatMap(flightId)]);
      flight = f;
      seatMap = map;
      renderFlight();
      // selected seats taken meanwhile are dropped, the others are kept
      const gone = selectedSeats.filter((s) => !seatMap.seats.some((x) => x.seatNumber === s && x.status !== 'BOOKED'));
      if (gone.length) {
        showAlert(seatAlert, 'warn', `Seat${gone.length > 1 ? 's' : ''} ${gone.join(', ')} ${gone.length > 1 ? 'are' : 'is'} no longer available. Please choose again.`);
        selectedSeats = selectedSeats.filter((s) => !gone.includes(s));
        gone.forEach((s) => names.delete(s));
      }
      renderSeatMap();
      updateSelection();
    } catch (err) {
      showAlert(seatAlert, 'error', errorMessage(err));
    } finally {
      if (showSpinner) setBusy(btn, false);
    }
  }
  $('refresh-seats').addEventListener('click', () => refreshSeats(true));

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    clearAlert(bookingAlert);
    if (!selectedSeats.length) {
      showAlert(bookingAlert, 'error', 'Please select at least one seat on the seat map.');
      seatmapEl.querySelector('.seat:not([disabled])')?.focus();
      return;
    }
    validateFields();
    const nameInputs = [...paxFields.querySelectorAll('input[data-seat]')];
    if (nameInputs.length !== selectedSeats.length) {
      showAlert(bookingAlert, 'error', 'Each selected seat needs one traveller name.');
      return;
    }
    if (!form.checkValidity()) {
      form.reportValidity();
      return;
    }
    const payload = {
      email: emailEl.value.trim(),
      phone: phoneEl.value.trim(),
      flightId: Number(flightId),
      passengers: selectedSeats.map((seat) => ({
        passengerName: paxFields.querySelector(`input[data-seat="${seat}"]`).value.trim(),
        seatNumber: seat,
      })),
    };
    setBusy(bookBtn, true, 'Booking…');
    try {
      const booking = await Api.createBooking(payload);
      showConfirmation(booking);
      selectedSeats = [];
      names.clear();
      await refreshSeats(false);
    } catch (err) {
      showAlert(bookingAlert, 'error', errorMessage(err) + (err instanceof ApiError && err.status === 409
        ? ' Nothing was booked.' : ''));
      if (err instanceof ApiError && err.status === 409) {
        // a seat was taken by someone else, or flight full/departed: show the current state
        await refreshSeats(false);
      }
    } finally {
      setBusy(bookBtn, false);
      if (!bookable) [...form.elements].forEach((el) => { el.disabled = true; });
    }
  });

  function showConfirmation(b) {
    $('booking-card').hidden = true;
    const box = $('confirmation');
    box.hidden = false;
    $('confirm-pnr').textContent = b.pnr;
    const pax = b.passengers?.length ? b.passengers : [{ passengerName: b.passengerName, seatNumber: b.seatNumber }];
    $('confirm-details').innerHTML = `
      <dt>${pax.length > 1 ? `Travellers (${pax.length})` : 'Passenger'}</dt>
      <dd><ul class="passenger-list">${pax.map((p) =>
        `<li>${esc(p.passengerName)} – seat <strong>${esc(p.seatNumber)}</strong>${p.seatType ? ` (${esc(fmt.seatType(p.seatType))})` : ''}</li>`).join('')}</ul></dd>
      <dt>Flight</dt><dd>${esc(flight.flightNumber)} · ${esc(flight.source)} → ${esc(flight.destination)}</dd>
      <dt>Departure</dt><dd>${esc(fmt.dateTime(flight.departureTime))}</dd>
      <dt>Total fare</dt><dd>${esc(fmt.money(b.totalFare))}</dd>
      <dt>Status</dt><dd><span class="badge good">${esc(b.bookingStatus)}</span></dd>
      <dt>Booking ID</dt><dd>${esc(b.bookingId)}</dd>
      <dt>Booked at</dt><dd>${esc(fmt.dateTime(b.bookingTime))}</dd>
      <dt>Email</dt><dd>${esc(b.email)}</dd>`;
    $('manage-link').href = `booking.html?pnr=${encodeURIComponent(b.pnr)}`;
    box.focus();
  }

  $('book-another').addEventListener('click', () => {
    $('confirmation').hidden = true;
    $('booking-card').hidden = false;
    form.reset();
    clearAlert(bookingAlert);
    renderFlight();
    updateSelection();
  });

  /* ── start ───────────────────────────────────────────────────────────── */
  (async () => {
    try {
      const [f, map] = await Promise.all([Api.getFlight(flightId), Api.getSeatMap(flightId)]);
      flight = f;
      seatMap = map;
      renderFlight();
      renderSeatMap();
      updateSelection();
      $('content').hidden = false;
    } catch (err) {
      showAlert(pageAlert, 'error', err instanceof ApiError && err.status === 404
        ? `Flight ${flightId} was not found.` : errorMessage(err));
    } finally {
      $('page-loading').hidden = true;
    }
  })();
})();
