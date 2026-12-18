/*
 * Payment page. The booking is PENDING_PAYMENT (seats held) until the SERVER
 * verifies the payment; this page only shows the state the server reports.
 *   GET  /api/payments/{ref}                (polled)
 *   UPI_DIRECT: dynamic UPI QR + upi://pay intent, customer reports the UTR,
 *               an administrator confirms against the bank statement
 *   RAZORPAY:   dynamic Razorpay UPI QR code (single use, exact amount) and Razorpay Checkout
 *               (UPI / GPay / PhonePe / Paytm …); confirmed only by the server-side verification /
 *               signed webhook
 *   SIMULATED:  test-only gateway simulator (no money)
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const alertEl = $('alert');
  let ref = queryParam('ref');
  let state = null;
  let poll = null;
  let methodKey = null;
  let tick = null;
  let razorpayOpened = false;

  if (!ref) {
    $('loading').hidden = true;
    showAlert(alertEl, 'error', 'No payment was specified. Start from a flight to book seats.');
    return;
  }

  const FARE_LABELS = { REGULAR: 'Regular', STUDENT: 'Student', ARMED_FORCES: 'Armed Forces', SENIOR: 'Senior Citizen' };
  const fareLabel = (code) => FARE_LABELS[code] || code;

  function summaryHtml(b) {
    const pax = b.passengers || [];
    return `<dl class="details">
        <dt>PNR</dt><dd>${b.pnr ? `<span class="mono">${esc(b.pnr)}</span>` : '<span class="muted">issued after the payment is verified</span>'}</dd>
        <dt>Travellers</dt><dd>${pax.length}</dd>
      </dl>
      <div class="table-wrap"><table><thead><tr><th>Traveller</th><th>Seat</th><th>Meal</th></tr></thead>
        <tbody>${pax.map((p) => `<tr><td>${esc(p.passengerName)}</td><td>${esc(p.seatNumber)}</td><td>${esc(fmtMeal(p.mealPreference))}</td></tr>`).join('')}</tbody></table></div>
      <table class="price-table" style="margin-top:.75rem"><tbody>
        <tr><td>Tickets (original fare)</td><td class="num">${esc(fmt.money(b.baseFare))}</td></tr>
        ${b.fareCategory ? `<tr><td>Fare category</td><td class="num">${esc(fareLabel(b.fareCategory))}${Number(b.discountPercent) > 0 ? ` (${esc(Number(b.discountPercent))}%)` : ''}</td></tr>` : ''}
        ${Number(b.discountAmount) > 0 ? `<tr><td>Discount on base fare</td><td class="num">${esc(fmt.money(-Number(b.discountAmount)))}</td></tr>` : ''}
        ${Number(b.mealTotal) > 0 ? `<tr><td>Meals</td><td class="num">${esc(fmt.money(b.mealTotal))}</td></tr>` : ''}
        ${Number(b.taxTotal) > 0 ? `<tr><td>Taxes</td><td class="num">${esc(fmt.money(b.taxTotal))}</td></tr>` : ''}
        ${Number(b.feeTotal) > 0 ? `<tr><td>Booking fee</td><td class="num">${esc(fmt.money(b.feeTotal))}</td></tr>` : ''}
        <tr class="total"><td>Total</td><td class="num">${esc(fmt.money(b.totalFare))}</td></tr></tbody></table>`;
  }

  function statusBadge(s) {
    return ({ PENDING: '<span class="badge warn">Waiting for payment</span>',
      AWAITING_VERIFICATION: '<span class="badge info">Payment reported – being verified</span>',
      SUCCESS: '<span class="badge good">Paid</span>', FAILED: '<span class="badge bad">Payment failed</span>',
      EXPIRED: '<span class="badge bad">Expired</span>', REFUND_REQUIRED: '<span class="badge bad">Refund required</span>' })[s] || esc(s);
  }

  function methodHtml(p) {
    if (p.status === 'FAILED') {
      return `<div class="alert error">${esc(p.failureReason || 'The payment failed.')} Your seats are still held – you can try again.</div>
        <button class="btn" type="button" id="retry-btn">Try the payment again</button>`;
    }
    if (p.mode === 'SIMULATED') {
      return `<div class="test-banner">TEST MODE – payment simulator. No real money is charged.
          Live payment credentials are not configured on this server${(p.liveCredentialsMissing || []).length
            ? ` (missing: ${p.liveCredentialsMissing.map(esc).join(', ')})` : ''}, so no real UPI QR code can be shown.</div>
        <p class="small">Choose what the (simulated) payment gateway reports. The result goes through the same signed,
          server-side verification as a real gateway callback.</p>
        <div class="actions">
          <button class="btn good" type="button" data-sim="SUCCESS">Simulate successful payment</button>
          <button class="btn danger" type="button" data-sim="FAILED">Simulate failed payment</button>
          <button class="btn secondary" type="button" data-sim="PENDING">Simulate pending</button>
        </div>`;
    }
    if (p.mode === 'UPI_DIRECT') {
      const waiting = p.status === 'AWAITING_VERIFICATION';
      return `<p class="small">Pay <strong>${esc(fmt.money(p.amount))}</strong> to <strong>${esc(p.payee.name)}</strong>
          (<span class="mono">${esc(p.payee.vpa)}</span>) with any UPI app.</p>
        <img class="upi-qr" alt="UPI payment QR code for ${esc(fmt.money(p.amount))}" src="data:image/png;base64,${p.upiQrPng}">
        <div class="upi-apps" aria-label="Compatible apps"><span>Google Pay</span><span>PhonePe</span><span>Paytm</span><span>BHIM / other UPI apps</span></div>
        <p><a class="btn" href="${esc(p.upiLink)}">Open UPI app</a></p>
        <p class="hint">On a phone, the button opens your UPI app with the amount filled in. On a computer, scan the QR code with your phone.</p>
        ${waiting ? `<div class="alert info">Transaction reference <span class="mono">${esc(p.utr)}</span> received. The airline confirms
            the booking after matching it with the bank statement – this page updates automatically.</div>`
          : `<form id="utr-form" class="toolbar"><div class="field"><label for="utr">UPI transaction reference (UTR, 12 digits)</label>
              <input id="utr" inputmode="numeric" pattern="[0-9]{12}" maxlength="12" required class="mono"></div>
              <button class="btn" type="submit">I have paid</button></form>
            <p class="hint">Reporting the UTR does not confirm the booking by itself – the payment is verified first.</p>`}`;
    }
    if (p.mode === 'RAZORPAY') {
      const qr = p.upiQrImageUrl
        ? `<div class="upi-qr-block">
            <p class="small"><strong>Scan to pay ${esc(fmt.money(p.amount))}</strong> with Google Pay, PhonePe, Paytm, BHIM or any UPI app.
              The amount is fixed and the code works once, until the seat hold ends.</p>
            <img class="upi-qr" id="rzp-qr" alt="Razorpay UPI QR code for ${esc(fmt.money(p.amount))}" src="${esc(p.upiQrImageUrl)}"
                 referrerpolicy="no-referrer">
            <div class="upi-apps" aria-label="Compatible apps"><span>Google Pay</span><span>PhonePe</span><span>Paytm</span><span>BHIM / other UPI apps</span></div>
            <p class="hint">This page updates by itself once Razorpay confirms the payment to the airline's server.</p>
          </div>
          <p class="small">Or pay in Razorpay Checkout (UPI, cards, net banking):</p>`
        : '<p class="small">Pay securely with UPI (Google Pay, PhonePe, Paytm…), cards or net banking via Razorpay.</p>';
      return `${qr}<button class="btn good" type="button" id="rzp-btn">Pay ${esc(fmt.money(p.amount))}</button>`;
    }
    return '<div class="alert warn">Online payment is not available. Please contact the airline.</div>';
  }

  function render(p) {
    state = p;
    $('loading').hidden = true;
    const b = p.booking;
    $('pay-title').textContent = `Payment · ${p.reference}`;
    $('pay-status').innerHTML = statusBadge(p.status);
    if (p.bookingStatus === 'CONFIRMED') return showConfirmation(p);
    $('pay-content').hidden = false;
    $('summary').innerHTML = summaryHtml(b);
    $('amount').textContent = fmt.money(p.amount);
    if (p.bookingStatus === 'EXPIRED' || p.bookingStatus === 'CANCELLED') {
      stopPolling();
      $('method').innerHTML = `<div class="alert error">${p.status === 'REFUND_REQUIRED'
        ? 'Your payment arrived after the seat hold ended. The airline will refund it.'
        : 'The seat hold has ended and the seats were released. Nothing was charged by this booking.'}</div>
        <a class="btn" href="flight.html?id=${encodeURIComponent(b.flightId)}">Choose seats again</a>`;
      $('hold-line').hidden = true;
      $('cancel-btn').hidden = true;
      return;
    }
    // rebuild the payment method only when it changes: polling must not reload the QR code
    // or wipe a UTR the customer is typing
    const key = [p.reference, p.mode, p.status, p.upiQrImageUrl || '', p.utr || ''].join('|');
    if (key !== methodKey) {
      methodKey = key;
      $('method').innerHTML = methodHtml(p);
      bindMethod(p);
    }
    startCountdown(p.holdExpiresAt);
  }

  function showConfirmation(p) {
    stopPolling();
    $('pay-content').hidden = true;
    const b = p.booking;
    $('conf-pnr').textContent = b.pnr;
    $('conf-body').innerHTML = summaryHtml(b) + '<p class="small" style="margin-top:.75rem">Payment verified. Online check-in opens 48 hours before departure; boarding passes with QR codes are issued at check-in.</p>';
    $('manage-link').href = `booking.html?pnr=${encodeURIComponent(b.pnr)}`;
    const box = $('confirmation');
    box.hidden = false;
    box.focus();
  }

  function bindMethod(p) {
    document.querySelectorAll('[data-sim]').forEach((btn) => btn.addEventListener('click', async () => {
      setBusy(btn, true, 'Processing…');
      try { render(await Api.simulatePayment(ref, btn.dataset.sim)); } catch (err) { showError(alertEl, err); }
      finally { if (btn.isConnected) setBusy(btn, false); }
    }));
    $('utr-form')?.addEventListener('submit', async (e) => {
      e.preventDefault();
      try { render(await Api.submitUtr(ref, $('utr').value.trim())); } catch (err) { showError(alertEl, err); }
    });
    $('retry-btn')?.addEventListener('click', async (e) => {
      setBusy(e.currentTarget, true, 'Opening a new payment…');
      try {
        const np = await Api.payAgain(p.bookingId);
        ref = np.reference;
        history.replaceState(null, '', `?ref=${encodeURIComponent(ref)}`);
        render(np);
      } catch (err) { showError(alertEl, err); setBusy(e.currentTarget, false); }
    });
    $('rzp-btn')?.addEventListener('click', () => openRazorpay(p));
  }

  function openRazorpay(p) {
    const go = () => {
      const rz = new window.Razorpay({
        key: p.razorpay.keyId, order_id: p.razorpay.orderId, amount: p.razorpay.amountPaise, currency: p.razorpay.currency,
        name: 'FlightBooking', description: `Flight booking ${p.reference}`,
        handler: async (resp) => {
          try { render(await Api.razorpayVerify(resp)); } catch (err) { showError(alertEl, err); }
        },
        modal: { ondismiss: () => refresh() },
      });
      rz.on('payment.failed', () => refresh());
      rz.open();
    };
    if (window.Razorpay) return go();
    if (razorpayOpened) return;
    razorpayOpened = true;
    const s = document.createElement('script');
    s.src = 'https://checkout.razorpay.com/v1/checkout.js';
    s.onload = go;
    s.onerror = () => showAlert(alertEl, 'error', 'The Razorpay checkout could not be loaded. Check your connection and try again.');
    document.head.appendChild(s);
  }

  function startCountdown(until) {
    clearInterval(tick);
    const end = parseDate(until);
    if (!end) { $('hold-line').hidden = true; return; }
    $('hold-line').hidden = false;
    const upd = () => {
      const ms = end - new Date();
      if (ms <= 0) { $('countdown').textContent = '00:00'; clearInterval(tick); refresh(); return; }
      $('countdown').textContent = `${String(Math.floor(ms / 60000)).padStart(2, '0')}:${String(Math.floor(ms / 1000) % 60).padStart(2, '0')}`;
    };
    upd();
    tick = setInterval(upd, 1000);
  }

  async function refresh() {
    try { render(await Api.payment(ref)); } catch (err) { stopPolling(); showError(alertEl, err); }
  }
  function stopPolling() { clearInterval(poll); clearInterval(tick); }

  $('cancel-btn').addEventListener('click', async (e) => {
    if (!state) return;
    setBusy(e.currentTarget, true, 'Releasing seats…');
    try { render(await Api.cancelPayment(ref)); } catch (err) { showError(alertEl, err); } finally { setBusy(e.currentTarget, false); }
  });

  refresh();
  poll = setInterval(refresh, 4000);
})();
