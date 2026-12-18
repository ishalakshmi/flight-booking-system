/*
 * Passenger manifest.
 *   GET /api/flights                    (flight picker)
 *   GET /api/flights/{flightId}/manifest
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const form = $('manifest-form');
  const select = $('flight');
  const showBtn = $('show-btn');
  const printBtn = $('print-btn');
  const filterEl = $('filter');
  const alertEl = $('alert');
  const out = $('manifest');
  const a11y = initValidationA11y(form);
  let manifest = null;

  function rowsHtml(passengers) {
    const q = filterEl.value.trim().toLowerCase();
    const shown = q ? passengers.filter((p) =>
      [p.passengerName, p.seatNumber, p.pnr].some((v) => String(v ?? '').toLowerCase().includes(q))) : passengers;
    if (!shown.length) {
      return `<tr><td colspan="7" class="empty">${passengers.length ? 'No passengers match the filter.' : esc(manifest.message || 'No confirmed passengers on this flight.')}</td></tr>`;
    }
    return shown.map((p) => `<tr>
      <td><strong>${esc(p.seatNumber)}</strong></td>
      <td>${esc(fmt.seatType(p.seatType))}</td>
      <td>${esc(p.passengerName)}</td>
      <td class="mono"><a href="booking.html?pnr=${encodeURIComponent(p.pnr)}">${esc(p.pnr)}</a></td>
      <td class="num">${esc(p.bookingId)}${p.passengersInBooking > 1 ? ` <span class="badge info" title="Passengers in this booking">${p.passengersInBooking} pax</span>` : ''}</td>
      <td>${p.checkinStatus === 'CHECKED_IN' ? '<span class="badge good">Checked in</span>' : '<span class="badge warn">Not checked in</span>'}</td>
      <td>${p.checkinTime ? esc(fmt.dateTime(p.checkinTime)) : '—'}</td>
    </tr>`).join('');
  }

  function render() {
    const f = manifest.flight;
    out.innerHTML = `
      <section class="card" aria-labelledby="mf-heading">
        <div class="page-title">
          <h2 id="mf-heading" style="margin:0">${esc(f.flightNumber)} · ${esc(f.source)} → ${esc(f.destination)}</h2>
          <span class="muted small">Departs ${esc(fmt.dateTime(f.departureTime))} · arrives ${esc(fmt.dateTime(f.arrivalTime))}</span>
        </div>
        <div class="kpis">
          <div class="kpi"><div class="label">Confirmed passengers</div><div class="value">${manifest.totalPassengers}</div></div>
          <div class="kpi"><div class="label">Checked in</div><div class="value">${manifest.checkedIn}</div></div>
          <div class="kpi"><div class="label">Not checked in</div><div class="value">${manifest.notCheckedIn}</div></div>
          <div class="kpi"><div class="label">Seats available</div><div class="value">${f.availableSeats} / ${f.totalSeats}</div></div>
        </div>
        <div class="table-wrap"><table>
          <caption class="visually-hidden">Confirmed passengers sorted by seat</caption>
          <thead><tr><th>Seat</th><th>Type</th><th>Passenger</th><th>PNR</th><th class="num">Booking ID</th><th>Check-in</th><th>Checked in at</th></tr></thead>
          <tbody id="manifest-rows">${rowsHtml(manifest.passengers)}</tbody>
        </table></div>
      </section>`;
  }

  async function loadManifest(id) {
    clearAlert(alertEl);
    out.innerHTML = loadingHtml('Loading manifest…');
    setBusy(showBtn, true, 'Loading…');
    printBtn.disabled = true;
    try {
      manifest = await Api.getManifest(id);
      history.replaceState(null, '', `?flightId=${encodeURIComponent(id)}`);
      render();
      printBtn.disabled = false;
    } catch (err) {
      manifest = null;
      out.innerHTML = '';
      if (err instanceof ApiError && err.status === 404) showAlert(alertEl, 'error', `Flight ${id} was not found.`);
      else showError(alertEl, err);
    } finally {
      setBusy(showBtn, false);
    }
  }

  form.addEventListener('submit', (e) => {
    e.preventDefault();
    select.setCustomValidity(select.value ? '' : 'Choose a flight.');
    a11y.syncAll();
    if (!form.checkValidity()) {
      form.reportValidity();
      return;
    }
    loadManifest(select.value);
  });
  select.addEventListener('change', () => { if (select.value) form.requestSubmit(); });
  filterEl.addEventListener('input', () => {
    const body = $('manifest-rows');
    if (manifest && body) body.innerHTML = rowsHtml(manifest.passengers);
  });
  printBtn.addEventListener('click', () => window.print());

  (async () => {
    try {
      const flights = await Api.getFlights();
      select.innerHTML = '<option value="">Select a flight…</option>' + flights.map((f) =>
        `<option value="${esc(f.flightId)}">${esc(f.flightNumber)} · ${esc(f.source)} → ${esc(f.destination)} · ${esc(fmt.dateTime(f.departureTime))}</option>`).join('');
      const initial = queryParam('flightId');
      if (initial && flights.some((f) => String(f.flightId) === initial)) {
        select.value = initial;
        loadManifest(initial);
      } else if (initial) {
        showAlert(alertEl, 'error', `Flight ${initial} was not found.`);
      }
    } catch (err) {
      select.innerHTML = '<option value="">Flights unavailable</option>';
      showError(alertEl, err);
    }
  })();
})();
