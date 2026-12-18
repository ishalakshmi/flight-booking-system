/*
 * Flight booking flow: 1 seats → 2 passengers & meals → 3 review → 4 payment.
 *   GET  /api/flights/{id}, /api/flights/{id}/seats   (seat status from the database)
 *   GET  /api/pricing                                   (meal prices, tax rate, fee)
 *   POST /api/checkout/quote                            (server-side total for the review)
 *   POST /api/checkout { email, phone, flightId, fareCategory, passengers: [ { passengerName, seatNumber, mealPreference } ] }
 *        fareCategory: REGULAR / STUDENT / ARMED_FORCES / SENIOR – the server looks up the discount itself
 *        → seats held (PENDING_PAYMENT) + payment opened → payment.html?ref=…
 * Nothing is confirmed here: the booking is confirmed only after a verified payment.
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const flightId = queryParam('id');
  const MAX_SEATS = 9;
  const DRAFT_KEY = `fbDraft:${flightId}`;

  const NAME_PATTERN = /^[\p{L}][\p{L} .'-]{1,149}$/u;
  const EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;
  const PHONE_PATTERN = /^\+?[0-9]{7,15}$/;

  const pageAlert = $('page-alert');
  const seatAlert = $('seat-alert');
  const bookingAlert = $('booking-alert');
  const seatmapEl = $('seatmap');
  const paxForm = $('pax-form');
  const paxList = $('pax-list');
  const emailEl = $('email');
  const phoneEl = $('phone');
  const fareEl = $('fare-category');
  const a11y = initValidationA11y(paxForm);

  let flight = null;
  let seatMap = null;
  let pricing = null;
  let selected = [];                 // seats in selection order
  const names = new Map();           // seat -> name
  const meals = new Map();           // seat -> meal code
  let bookable = false;

  if (!flightId || !/^[1-9][0-9]*$/.test(flightId)) {
    $('page-loading').hidden = true;
    showAlert(pageAlert, 'error', 'No valid flight was specified. Choose a flight from the flight list.');
    return;
  }

  /* ── steps ───────────────────────────────────────────────────────────── */
  const STEPS = ['seats', 'pax', 'review'];
  function goTo(step) {
    STEPS.forEach((s) => { $(`step-${s}`).hidden = s !== step; });
    const order = ['seats', 'pax', 'review', 'pay'];
    document.querySelectorAll('#steps li').forEach((li) => {
      const i = order.indexOf(li.dataset.step);
      li.classList.toggle('done', i < order.indexOf(step));
      if (li.dataset.step === step) li.setAttribute('aria-current', 'step'); else li.removeAttribute('aria-current');
    });
    clearAlert(bookingAlert);
    $('steps').scrollIntoView({ block: 'start', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' });
  }

  /* ── flight + seat map ───────────────────────────────────────────────── */
  const seatInfo = (no) => seatMap?.seats.find((s) => s.seatNumber === no);

  function renderFlight() {
    document.title = `${flight.flightNumber} ${flight.source} → ${flight.destination} – FlightBooking`;
    $('flight-title').textContent = `${flight.flightNumber} · ${flight.source} → ${flight.destination}`;
    $('flight-status').innerHTML = flightStatusBadge(flight);
    $('flight-details').innerHTML = `
      <dt>Route</dt><dd>${esc(flight.source)} → ${esc(flight.destination)}</dd>
      <dt>Departure</dt><dd>${esc(fmt.dateTime(flight.departureTime))}</dd>
      <dt>Arrival</dt><dd>${esc(fmt.dateTime(flight.arrivalTime))}</dd>
      <dt>Duration</dt><dd>${esc(fmt.duration(flight.departureTime, flight.arrivalTime))}</dd>
      <dt>Fare</dt><dd>${esc(fmt.money(flight.price))} per seat</dd>
      <dt>Seats available</dt><dd id="avail-seats">${flight.availableSeats} of ${flight.totalSeats}</dd>
      <dt>Cabin layout</dt><dd>${esc(flight.seatLayout)}</dd>`;
    bookable = !Rules.hasDeparted(flight) && flight.availableSeats > 0;
    if (Rules.hasDeparted(flight)) showAlert(bookingAlert, 'warn', `Flight ${flight.flightNumber} has departed. Bookings are closed.`);
    else if (flight.availableSeats <= 0) showAlert(bookingAlert, 'warn', `Flight ${flight.flightNumber} is sold out.`);
  }

  function renderSeatMap() {
    const groups = seatMap.seatLayout.split('-');
    const columns = groups.join('').split('');
    const template = ['1.6rem'];
    const colIndex = {};
    let gridCol = 2;
    groups.forEach((g, gi) => {
      if (gi > 0) { template.push('18px'); gridCol++; }
      g.split('').forEach((c) => { template.push('34px'); colIndex[c] = gridCol++; });
    });
    seatmapEl.style.gridTemplateColumns = template.join(' ');
    const short = { WINDOW: 'W', MIDDLE: 'M', AISLE: 'A' };
    const parts = ['<span class="row-label" style="grid-row:1;grid-column:1"></span>'];
    columns.forEach((c) => parts.push(`<span class="col-label" style="grid-row:1;grid-column:${colIndex[c]}">${esc(c)}</span>`));
    const rows = new Set();
    for (const s of seatMap.seats) {
      const r = s.row + 1;
      if (!rows.has(s.row)) { rows.add(s.row); parts.push(`<span class="row-label" style="grid-row:${r};grid-column:1">${s.row}</span>`); }
      const booked = s.status === 'BOOKED';
      const label = `Seat ${s.seatNumber}, ${fmt.seatType(s.seatType)}, ${booked ? 'not available' : 'available'}`;
      parts.push(`<button type="button" class="seat" style="grid-row:${r};grid-column:${colIndex[s.column]}"
        data-seat="${esc(s.seatNumber)}" aria-pressed="${!booked && selected.includes(s.seatNumber)}"
        aria-label="${esc(label)}" title="${esc(label)}" ${booked || !bookable ? 'disabled' : ''}>${esc(short[s.seatType] || '')}</button>`);
    }
    seatmapEl.innerHTML = parts.join('');
    const t = seatMap.availableByType || {};
    $('type-counts').innerHTML = `<span class="badge good">${seatMap.availableSeats} available</span>
      <span class="badge">${seatMap.bookedSeats} booked / held</span>
      <span class="badge info">Window ${t.WINDOW ?? 0}</span><span class="badge info">Middle ${t.MIDDLE ?? 0}</span>
      <span class="badge info">Aisle ${t.AISLE ?? 0}</span>`;
    const av = $('avail-seats');
    if (av) av.textContent = `${seatMap.availableSeats} of ${seatMap.totalSeats}`;
  }

  function renderSelection() {
    seatmapEl.querySelectorAll('.seat').forEach((b) => b.setAttribute('aria-pressed', String(selected.includes(b.dataset.seat))));
    $('selected-seats').innerHTML = selected.length
      ? selected.map((s) => `<span class="seat-chip">${esc(s)} · ${esc(fmt.seatType(seatInfo(s)?.seatType))}</span>`).join('')
      : '<span class="muted small">None yet – pick seats on the map.</span>';
    $('ticket-subtotal').textContent = selected.length
      ? `${fmt.money(flight.price)} × ${selected.length} = ${fmt.money(Number(flight.price) * selected.length)}` : '—';
    $('to-pax').disabled = !selected.length || !bookable;
    $('to-pax').textContent = selected.length > 1 ? `Continue with ${selected.length} seats` : 'Continue to passenger details';
  }

  function toggleSeat(no) {
    clearAlert(seatAlert);
    if (selected.includes(no)) selected = selected.filter((s) => s !== no);
    else if (selected.length >= MAX_SEATS) return showAlert(seatAlert, 'warn', `A booking can contain at most ${MAX_SEATS} seats.`);
    else selected.push(no);
    renderSelection();
    saveDraft();
  }
  seatmapEl.addEventListener('click', (e) => {
    const b = e.target.closest('.seat');
    if (b && !b.disabled) toggleSeat(b.dataset.seat);
  });

  async function loadSeats() {
    const [f, map] = await Promise.all([Api.getFlight(flightId), Api.getSeatMap(flightId)]);
    flight = f;
    seatMap = map;
    renderFlight();
    const gone = selected.filter((s) => seatInfo(s)?.status === 'BOOKED' || !seatInfo(s));
    if (gone.length) {
      selected = selected.filter((s) => !gone.includes(s));
      showAlert(seatAlert, 'warn', `Seat${gone.length > 1 ? 's' : ''} ${gone.join(', ')} ${gone.length > 1 ? 'are' : 'is'} no longer available. Please choose again.`);
    }
    renderSeatMap();
    renderSelection();
  }
  $('refresh-seats').addEventListener('click', async (e) => {
    setBusy(e.currentTarget, true, 'Refreshing…');
    try { await loadSeats(); } catch (err) { showAlert(seatAlert, 'error', errorMessage(err)); } finally { setBusy(e.currentTarget, false); }
  });

  /* ── step 2: passengers + meals ──────────────────────────────────────── */
  const mealOptions = () => pricing?.meals || [{ code: 'NONE', name: 'No meal', price: 0 }];

  function renderPassengers() {
    paxList.innerHTML = selected.map((seat, i) => {
      const id = `pax-${seat}`;
      const chosen = meals.get(seat) || 'NONE';
      return `<fieldset class="pax-form" data-seat="${esc(seat)}">
        <div class="head"><strong>Traveller ${i + 1}</strong><span class="seat-chip">Seat ${esc(seat)} · ${esc(fmt.seatType(seatInfo(seat)?.seatType))}</span></div>
        <div class="field">
          <label for="${id}">Full name</label>
          <input id="${id}" data-name="${esc(seat)}" required maxlength="150" autocomplete="${i === 0 ? 'name' : 'off'}"
                 value="${esc(names.get(seat) || '')}" data-error="${id}-err">
          <span class="error-msg" id="${id}-err"></span>
        </div>
        <div class="field">
          <span class="hint">Meal preference</span>
          <div class="meal-choice" role="radiogroup" aria-label="Meal for traveller ${i + 1}">
            ${mealOptions().map((m) => `<label><input type="radio" name="meal-${esc(seat)}" value="${esc(m.code)}"
              ${m.code === chosen ? 'checked' : ''}><span>${esc(m.name)}${Number(m.price) > 0 ? ` (+${esc(fmt.money(m.price))})` : ''}</span></label>`).join('')}
          </div>
        </div>
      </fieldset>`;
    }).join('');
    renderLivePrice();
  }

  paxList.addEventListener('input', (e) => {
    if (e.target.dataset.name) { names.set(e.target.dataset.name, e.target.value); validate(false); saveDraft(); }
  });
  paxList.addEventListener('change', (e) => {
    if (e.target.type === 'radio') { meals.set(e.target.name.slice(5), e.target.value); renderLivePrice(); saveDraft(); }
  });
  [emailEl, phoneEl].forEach((el) => el.addEventListener('input', () => { validate(false); saveDraft(); }));
  fareEl.addEventListener('change', () => { renderFareHint(); renderLivePrice(); saveDraft(); });

  /* ── special fares (categories and percentages come from /api/pricing) ─ */
  const fareCategories = () => pricing?.fareCategories || [];
  const currentFare = () => fareCategories().find((c) => c.code === fareEl.value) || fareCategories()[0] || { code: 'REGULAR', label: 'Regular', discountPercent: 0 };
  function renderFareOptions(preferred) {
    const cats = fareCategories();
    fareEl.innerHTML = cats.map((c) => `<option value="${esc(c.code)}">${esc(c.label)}${Number(c.discountPercent) > 0
      ? ` – ${esc(Number(c.discountPercent))}% off base fare` : ''}</option>`).join('');
    const want = String(preferred || '').toUpperCase();
    if (cats.some((c) => c.code === want)) fareEl.value = want;
    renderFareHint();
  }
  function renderFareHint() {
    const c = currentFare();
    $('fare-category-hint').textContent = (c.eligibilityNote ? c.eligibilityNote + ' ' : '')
      + 'The discount is a percentage of the base ticket fare only; taxes, meals and fees are not discounted.';
  }

  /** Client-side preview with the same rules as the server; the server's quote is authoritative. */
  function localQuote() {
    const n = selected.length;
    const ticket = Number(flight.price);
    const mealTotal = selected.reduce((sum, s) => sum + Number(mealOptions().find((m) => m.code === (meals.get(s) || 'NONE'))?.price || 0), 0);
    const base = ticket * n;
    const cat = currentFare();
    const discount = Math.round(base * Number(cat.discountPercent || 0)) / 100;
    const tax = Math.round(base * Number(pricing?.taxPercent || 0)) / 100;
    const fee = Number(pricing?.bookingFee || 0);
    const lines = [[`Tickets (${n} × ${fmt.money(ticket)})`, base]];
    if (discount > 0) lines.push([`${cat.label} discount (${Number(cat.discountPercent)}% of base fare)`, -discount]);
    if (mealTotal > 0) lines.push(['Meals', mealTotal]);
    if (tax > 0) lines.push([`Taxes (${pricing.taxPercent}% on tickets)`, tax]);
    if (fee > 0) lines.push(['Booking fee', fee]);
    return { lines: lines.map(([label, amount]) => ({ label, amount })), total: base - discount + mealTotal + tax + fee };
  }

  function priceTable(q, totalId) {
    return `<table class="price-table"><tbody>${q.lines.map((l) => `<tr><td>${esc(l.label)}</td><td class="num">${esc(fmt.money(l.amount))}</td></tr>`).join('')}
      <tr class="total"><td>Total</td><td class="num" id="${totalId}">${esc(fmt.money(q.total))}</td></tr></tbody></table>`;
  }
  function renderLivePrice() { if (flight) $('live-price').innerHTML = priceTable(localQuote(), 'price-total'); }

  function validate(report) {
    paxList.querySelectorAll('input[data-name]').forEach((el) => {
      const v = el.value.trim();
      el.setCustomValidity(!v ? 'Traveller name is required.' : !NAME_PATTERN.test(v) ? "Name: 2-150 letters, spaces, '.', ''' or '-'." : '');
    });
    const email = emailEl.value.trim();
    emailEl.setCustomValidity(!email ? 'Email is required.' : !EMAIL_PATTERN.test(email) ? 'Enter a valid email address.' : '');
    const phone = phoneEl.value.trim().replace(/[\s()-]/g, '');
    phoneEl.setCustomValidity(!phone ? 'Phone number is required.' : !PHONE_PATTERN.test(phone) ? 'Phone: 7-15 digits, optional +.' : '');
    a11y.syncAll();
    if (report && !paxForm.checkValidity()) { paxForm.reportValidity(); return false; }
    return paxForm.checkValidity();
  }

  /* ── step 3: review (server quote) ───────────────────────────────────── */
  async function showReview() {
    goTo('review');
    $('review-body').innerHTML = loadingHtml('Calculating the final price…');
    try {
      const q = await Api.quote(flightId, selected.map((s) => meals.get(s) || 'NONE'), fareEl.value);
      $('review-body').innerHTML = `
        <dl class="details">
          <dt>Flight</dt><dd>${esc(flight.flightNumber)} · ${esc(flight.source)} → ${esc(flight.destination)}</dd>
          <dt>Departure</dt><dd>${esc(fmt.dateTime(flight.departureTime))}</dd>
          <dt>Contact</dt><dd>${esc(emailEl.value.trim())} · ${esc(phoneEl.value.trim())}</dd>
          <dt>Fare category</dt><dd>${esc(q.fareCategoryLabel)}${Number(q.discountPercent) > 0 ? ` (${esc(Number(q.discountPercent))}% off the base fare)` : ''}</dd>
        </dl>
        <div class="table-wrap"><table><caption class="visually-hidden">Travellers</caption>
          <thead><tr><th>Traveller</th><th>Seat</th><th>Meal</th></tr></thead>
          <tbody>${selected.map((s) => `<tr><td>${esc(names.get(s).trim())}</td><td>${esc(s)} (${esc(fmt.seatType(seatInfo(s)?.seatType))})</td>
            <td>${esc(fmtMeal(meals.get(s) || 'NONE'))}</td></tr>`).join('')}</tbody></table></div>
        <h3 style="margin-top:1rem">Price breakdown</h3>
        ${priceTable(q, 'review-total')}
        ${Number(q.discountAmount) > 0 ? `<p class="small muted" id="review-fare-summary">Original base fare ${esc(fmt.money(q.baseFare))} ·
          ${esc(q.fareCategoryLabel)} discount ${esc(fmt.money(q.discountAmount))} · taxes ${esc(fmt.money(q.taxTotal))} ·
          final payable ${esc(fmt.money(q.total))}</p>` : ''}
        <p class="hint" style="margin-top:.5rem">After you confirm, the seats are held for ${esc(pricing?.holdMinutes ?? 10)} minutes while you pay.
          The booking is confirmed only after the payment is verified.</p>`;
    } catch (err) {
      $('review-body').innerHTML = '';
      showAlert(bookingAlert, 'error', errorMessage(err));
    }
  }

  async function confirmAndPay(e) {
    const btn = e.currentTarget;
    clearAlert(bookingAlert);
    const me = await meReady;
    if (!me.authenticated) {
      saveDraft('review');
      showAlert(bookingAlert, 'info', 'Please sign in or create an account to pay. Your selection is kept.');
      location.href = signInUrl(location.search.includes('resume=1') ? '' : '&resume=1');
      return;
    }
    setBusy(btn, true, 'Holding your seats…');
    try {
      const payment = await Api.checkout({
        email: emailEl.value.trim(), phone: phoneEl.value.trim(), flightId: Number(flightId), fareCategory: fareEl.value || 'REGULAR',
        passengers: selected.map((s) => ({ passengerName: names.get(s).trim(), seatNumber: s, mealPreference: meals.get(s) || 'NONE' })),
      });
      sessionStorage.removeItem(DRAFT_KEY);
      location.href = `payment.html?ref=${encodeURIComponent(payment.reference)}`;
    } catch (err) {
      setBusy(btn, false);
      if (err instanceof ApiError && err.status === 409) {
        // another traveller took a seat first: refresh the map from the database and go back to seat choice
        await loadSeats();
        goTo('seats');
        showAlert(seatAlert, 'error', errorMessage(err) + ' Nothing was booked – please choose again.');
      } else {
        showAlert(bookingAlert, 'error', errorMessage(err));
      }
    }
  }

  /* ── draft (survives the sign-in round trip) ─────────────────────────── */
  function saveDraft(step) {
    try {
      sessionStorage.setItem(DRAFT_KEY, JSON.stringify({ selected, names: [...names], meals: [...meals],
        email: emailEl.value, phone: phoneEl.value, fareCategory: fareEl.value || null, step: step || null }));
    } catch { /* storage unavailable */ }
  }
  function loadDraft() {
    try {
      const d = JSON.parse(sessionStorage.getItem(DRAFT_KEY) || 'null');
      if (!d) return null;
      selected = d.selected || [];
      (d.names || []).forEach(([k, v]) => names.set(k, v));
      (d.meals || []).forEach(([k, v]) => meals.set(k, v));
      emailEl.value = d.email || '';
      phoneEl.value = d.phone || '';
      return d;
    } catch { return null; }
  }

  /* ── wiring ──────────────────────────────────────────────────────────── */
  $('to-pax').addEventListener('click', () => { renderPassengers(); goTo('pax'); paxList.querySelector('input')?.focus(); });
  $('back-seats').addEventListener('click', () => goTo('seats'));
  $('back-pax').addEventListener('click', () => { renderPassengers(); goTo('pax'); });
  paxForm.addEventListener('submit', (e) => { e.preventDefault(); if (validate(true)) { saveDraft(); showReview(); } });
  $('confirm-pay').addEventListener('click', confirmAndPay);

  (async () => {
    try {
      const draft = loadDraft();
      [pricing] = await Promise.all([Api.pricing(), loadSeats()]);
      // category from the draft, else from the home-page search (?fare=STUDENT)
      renderFareOptions(draft?.fareCategory || queryParam('fare'));
      $('content').hidden = false;
      if (draft && selected.length && queryParam('resume') === '1') {
        renderPassengers();
        if (validate(false)) showReview(); else goTo('pax');
      } else {
        goTo('seats');
      }
    } catch (err) {
      showAlert(pageAlert, 'error', err instanceof ApiError && err.status === 404 ? `Flight ${flightId} was not found.` : errorMessage(err));
    } finally {
      $('page-loading').hidden = true;
    }
  })();
})();
