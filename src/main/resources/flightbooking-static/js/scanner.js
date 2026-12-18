/*
 * Gate scanner (ADMIN). Reads boarding-pass QR codes from the camera, an
 * uploaded image or typed text and asks the server to verify them:
 *   POST /api/admin/boarding/scan        { code }    (decoded in the browser)
 *   POST /api/admin/boarding/scan-image  { image }   (camera frame decoded on the server)
 *   GET  /api/admin/boarding/lookup?pnr=             (manual PNR check)
 * The browser's BarcodeDetector is used when available; otherwise camera frames
 * are sent to the server, so scanning works in every browser with a camera.
 */
(() => {
  const $ = (id) => document.getElementById(id);
  const video = $('video');
  const canvas = $('canvas');
  const alertEl = $('alert');
  let stream = null;
  let timer = null;
  let busy = false;
  let detector = null;
  let lastCode = null;
  let lastAt = 0;
  const log = [];

  function showResult(r) {
    const valid = r.valid === true;
    const d = r.details || {};
    $('result').innerHTML = `<div class="scan-result ${valid ? 'valid' : 'invalid'}" role="status">
      <div class="verdict">${valid ? 'VALID' : 'INVALID'}</div>
      <p><strong>${esc(r.outcome || '')}</strong> – ${esc(r.message || '')}</p>
      ${d.pnr ? `<dl class="details">
        <dt>System</dt><dd>${esc(d.system || '')}</dd><dt>PNR</dt><dd class="mono">${esc(d.pnr)}</dd>
        <dt>Passenger</dt><dd>${esc(d.passengers || '')}</dd><dt>Seat</dt><dd>${esc(d.seats || '')}</dd>
        <dt>Flight</dt><dd>${esc(d.flight || '')} · ${esc(d.route || '')}</dd>
        <dt>Departure</dt><dd>${esc(fmt.dateTime(d.departure))}</dd>
        <dt>Booking</dt><dd>${esc(d.bookingStatus || '')}</dd></dl>` : ''}
    </div>`;
    log.unshift({ at: new Date(), r });
    $('log').innerHTML = log.slice(0, 50).map(({ at, r: x }) => `<tr><td class="nowrap">${esc(fmt.time(at.toISOString()))}</td>
      <td>${x.valid ? '<span class="badge good">VALID</span>' : `<span class="badge bad">${esc(x.outcome)}</span>`}</td>
      <td class="mono">${esc(x.details?.pnr || '—')}</td><td>${esc(x.details?.passengers || '—')}</td>
      <td>${esc(x.details?.seats || '—')}</td><td>${esc(x.details?.flight || '—')}</td></tr>`).join('');
  }

  async function verifyCode(code) {
    if (code === lastCode && Date.now() - lastAt < 5000) return;   // same code still in front of the camera
    lastCode = code; lastAt = Date.now();
    try { showResult(await Api.scanCode(code)); } catch (err) { showError(alertEl, err); }
  }

  async function scanFrame() {
    if (busy || !stream || video.readyState < 2) return;
    busy = true;
    try {
      if (detector) {
        const codes = await detector.detect(video);
        if (codes.length) await verifyCode(codes[0].rawValue);
      } else {
        canvas.width = video.videoWidth;
        canvas.height = video.videoHeight;
        canvas.getContext('2d').drawImage(video, 0, 0);
        const r = await Api.scanImage(canvas.toDataURL('image/jpeg', 0.85));
        if (r.found && !(r.code === lastCode && Date.now() - lastAt < 5000)) {
          lastCode = r.code; lastAt = Date.now();
          showResult(r);
        }
      }
    } catch (err) {
      showError(alertEl, err);
      stop();
    } finally {
      busy = false;
    }
  }

  // Browsers give camera access only to secure pages: https://… or http://localhost.
  // Opened as http://<LAN address> on a phone, getUserMedia does not exist at all.
  const insecureMessage = () => `The camera is blocked because this page is opened over plain http (${location.host}). `
    + 'Browsers allow camera access only on https:// pages or on localhost. Open the scanner through the HTTPS address '
    + '(APP_BASE_URL), or: scan the boarding pass with the phone\'s own camera app (it opens the verification page), '
    + 'upload a photo of the QR code, or type the code / PNR below.';

  if (!window.isSecureContext) {
    showAlert(alertEl, 'warn', insecureMessage());
  }

  async function start() {
    clearAlert(alertEl);
    if (!window.isSecureContext || !navigator.mediaDevices?.getUserMedia) {
      showAlert(alertEl, 'error', window.isSecureContext
        ? 'This browser cannot use the camera. Upload a photo of the QR code or type the code instead.'
        : insecureMessage());
      return;
    }
    try {
      stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' }, audio: false });
    } catch (err) {
      showAlert(alertEl, 'error', `Camera not available: ${err.message}. Allow camera access, or upload an image instead.`);
      return;
    }
    video.srcObject = stream;
    await video.play();
    try {
      if ('BarcodeDetector' in window && (await window.BarcodeDetector.getSupportedFormats()).includes('qr_code')) {
        detector = new window.BarcodeDetector({ formats: ['qr_code'] });
      }
    } catch { detector = null; }
    $('cam-status').textContent = detector ? 'Scanning (decoded in this browser)…' : 'Scanning (frames decoded on the server)…';
    $('start-btn').disabled = true;
    $('stop-btn').disabled = false;
    timer = setInterval(scanFrame, detector ? 300 : 800);
  }

  function stop() {
    clearInterval(timer);
    stream?.getTracks().forEach((t) => t.stop());
    stream = null;
    $('cam-status').textContent = 'Camera stopped.';
    $('start-btn').disabled = false;
    $('stop-btn').disabled = true;
  }

  $('start-btn').addEventListener('click', start);
  $('stop-btn').addEventListener('click', stop);
  $('file').addEventListener('change', async (e) => {
    const f = e.target.files[0];
    if (!f) return;
    const data = await new Promise((res) => { const r = new FileReader(); r.onload = () => res(r.result); r.readAsDataURL(f); });
    try {
      const r = await Api.scanImage(data);
      if (r.found) showResult(r); else showAlert(alertEl, 'warn', r.message || 'No QR code found in the image.');
    } catch (err) { showError(alertEl, err); }
    e.target.value = '';
  });
  $('code-form').addEventListener('submit', (e) => {
    e.preventDefault();
    lastCode = null;
    if ($('code').value.trim()) verifyCode($('code').value.trim());
  });
  $('pnr-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const pnr = $('pnr').value.trim().toUpperCase();
    if (!pnr) return;
    try {
      const r = await Api.lookupPnr(pnr);
      $('pnr-out').innerHTML = `<p><span class="mono">${esc(r.pnr)}</span> · ${esc(r.bookingStatus)}</p>
        <ul class="passenger-list">${r.passengers.map((p) => `<li>${esc(p.passengerName)} – ${esc(p.seatNumber)} –
          ${p.checkinStatus === 'CHECKED_IN' ? 'checked in' : 'not checked in'}${p.boarded ? ' – boarded' : ''}</li>`).join('')}</ul>`;
    } catch (err) {
      $('pnr-out').innerHTML = '';
      showError(alertEl, err);
    }
  });
  window.addEventListener('pagehide', stop);
})();
