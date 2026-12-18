/* Flight listing and search – GET /api/flights, GET /api/flights/search */
(() => {
  const form = document.getElementById('search-form');
  const source = document.getElementById('source');
  const destination = document.getElementById('destination');
  const date = document.getElementById('departureDate');
  const searchBtn = document.getElementById('search-btn');
  const results = document.getElementById('results');
  const alertEl = document.getElementById('alert');
  const countEl = document.getElementById('result-count');
  const cityList = document.getElementById('cities');
  const a11y = initValidationA11y(form);
  let current = null; // AbortController of the request in progress

  const closed = (f) => Rules.hasDeparted(f) || f.availableSeats <= 0;
  const CITY_PATTERN = /^[\p{L}][\p{L} .'-]*$/u;

  function validate() {
    const s = source.value.trim();
    const d = destination.value.trim();
    source.setCustomValidity(s && !CITY_PATTERN.test(s) ? 'Use letters only for the city name.' : '');
    destination.setCustomValidity(
      d && !CITY_PATTERN.test(d) ? 'Use letters only for the city name.'
        : s && d && s.toLowerCase() === d.toLowerCase() ? 'Destination must be different from the origin.' : '');
    date.setCustomValidity(date.validity.badInput ? 'Enter a valid date.' : '');
    a11y.syncAll();
  }
  [source, destination, date].forEach((el) => el.addEventListener('input', validate));

  function render(flights, searched) {
    results.setAttribute('aria-busy', 'false');
    countEl.textContent = `${flights.length} flight${flights.length === 1 ? '' : 's'}${searched ? ' match your search' : ''}`;
    if (!flights.length) {
      results.innerHTML = `<div class="card empty">No flights found${searched ? ' for this search. Try another date or route, or <a href="index.html">show all flights</a>.' : '.'}</div>`;
      return;
    }
    results.innerHTML = flights.map((f) => `
      <article class="flight-card">
        <div>
          <div class="fno">${esc(f.flightNumber)}</div>
          <div class="muted small">${esc(fmt.date(f.departureTime))}</div>
        </div>
        <div class="route">
          <div><div class="time">${esc(fmt.time(f.departureTime))}</div><div class="city">${esc(f.source)}</div></div>
          <div class="line"><span>${esc(fmt.duration(f.departureTime, f.arrivalTime))}</span></div>
          <div><div class="time">${esc(fmt.time(f.arrivalTime))}</div><div class="city">${esc(f.destination)}</div></div>
        </div>
        <div>
          ${flightStatusBadge(f)}
          <div class="muted small">${f.availableSeats} of ${f.totalSeats} seats left</div>
        </div>
        <div>
          <div class="price">${esc(fmt.money(f.price))}</div>
          <a class="btn small" href="flight.html?id=${encodeURIComponent(f.flightId)}" aria-label="View flight ${esc(f.flightNumber)}${closed(f) ? '' : ' and choose a seat'}">${closed(f) ? 'View details' : 'View &amp; book'}</a>
        </div>
      </article>`).join('');
  }

  async function load(criteria) {
    current?.abort();
    current = new AbortController();
    const searched = Boolean(criteria && (criteria.source || criteria.destination || criteria.departureDate));
    clearAlert(alertEl);
    results.setAttribute('aria-busy', 'true');
    results.innerHTML = loadingHtml(searched ? 'Searching flights…' : 'Loading flights…');
    setBusy(searchBtn, true, 'Searching…');
    try {
      const flights = searched ? await Api.searchFlights(criteria) : await Api.getFlights();
      render(flights, searched);
      return flights;
    } catch (err) {
      if (err.name === 'AbortError') return null;
      results.innerHTML = '';
      results.setAttribute('aria-busy', 'false');
      countEl.textContent = '';
      showAlert(alertEl, 'error', errorMessage(err));
      return null;
    } finally {
      setBusy(searchBtn, false);
    }
  }

  form.addEventListener('submit', (e) => {
    e.preventDefault();
    validate();
    if (!form.checkValidity()) {
      form.reportValidity();
      return;
    }
    const criteria = { source: source.value.trim(), destination: destination.value.trim(), departureDate: date.value };
    const q = new URLSearchParams(Object.entries(criteria).filter(([, v]) => v));
    history.replaceState(null, '', q.toString() ? `?${q}` : location.pathname);
    load(criteria);
  });

  form.addEventListener('reset', () => {
    setTimeout(() => {
      validate();
      history.replaceState(null, '', location.pathname);
      load(null);
    });
  });

  // City suggestions come from the real flight list.
  async function init() {
    source.value = queryParam('source') || '';
    destination.value = queryParam('destination') || '';
    date.value = queryParam('departureDate') || '';
    const criteria = { source: source.value, destination: destination.value, departureDate: date.value };
    const searched = criteria.source || criteria.destination || criteria.departureDate;
    const all = await (searched ? Api.getFlights().catch(() => null) : load(null));
    if (searched) load(criteria);
    if (all) {
      const cities = [...new Set(all.flatMap((f) => [f.source, f.destination]))].sort();
      cityList.innerHTML = cities.map((c) => `<option value="${esc(c)}"></option>`).join('');
    }
  }
  init();
})();
