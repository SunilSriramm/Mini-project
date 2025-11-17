// Frontend logic: register, login, create bookings, driver dropdown, polling.

const $ = id => document.getElementById(id);

let currentUser = null;

function formEncode(obj) {
  return Object.keys(obj).map(k => encodeURIComponent(k) + '=' + encodeURIComponent(obj[k])).join('&');
}

async function post(path, data) {
  const res = await fetch(path, {
    method: 'POST',
    headers: {'Content-Type': 'application/x-www-form-urlencoded; charset=utf-8'},
    body: formEncode(data)
  });
  return res.json();
}

async function getJson(path) {
  const resp = await fetch(path);
  if (!resp.ok) return { ok:false };
  return resp.json();
}

async function loadDrivers() {
  const r = await getJson('/api/drivers');
  if (!r.ok) return;
  const sel = $('driver');
  sel.innerHTML = '<option value="">(Auto assign)</option>';
  (r.drivers || []).forEach(d => {
    const opt = document.createElement('option');
    opt.value = d.name;
    opt.textContent = d.name + ' — ' + d.car_model + (d.available ? ' (available)' : ' (busy)');
    sel.appendChild(opt);
  });
}

$('btnRegister').addEventListener('click', async () => {
  const u = $('username').value.trim(), p = $('password').value;
  if (!u || !p) { $('authMsg').innerText = 'Enter username & password'; return; }
  const r = await post('/api/register', { username: u, password: p });
  if (r.ok) $('authMsg').innerText = 'Registered — please login';
  else if (r.error === 'exists') $('authMsg').innerText = 'Username exists';
  else $('authMsg').innerText = 'Error';
});

$('btnLogin').addEventListener('click', async () => {
  const u = $('username').value.trim(), p = $('password').value;
  if (!u || !p) { $('authMsg').innerText = 'Enter username & password'; return; }
  const r = await post('/api/login', { username: u, password: p });
  if (r.ok) {
    currentUser = u;
    $('who').innerText = u;
    $('authBox').style.display = 'none';
    $('bookingBox').style.display = 'block';
    await loadDrivers();
    await loadBookings();
    startPolling();
  } else {
    $('authMsg').innerText = 'Login failed';
  }
});

$('btnLogout').addEventListener('click', () => {
  stopPolling();
  currentUser = null;
  $('authBox').style.display = 'block';
  $('bookingBox').style.display = 'none';
  $('authMsg').innerText = 'Logged out';
});

$('btnBook').addEventListener('click', async () => {
  if (!currentUser) { $('bookMsg').innerText = 'Login first'; return; }
  const payload = {
    username: currentUser,
    location: $('loc').value,
    car_model: $('car').value,
    driver: $('driver').value,
    fare: $('fare').value
  };
  const r = await post('/api/bookings', payload);
  if (r.ok) {
    $('bookMsg').innerText = `Assigned: ${r.assigned_driver} • Fare: ₹${r.fare}`;
    $('loc').value = $('car').value = $('fare').value = '';
    await loadDrivers();
    await loadBookings();
  } else {
    $('bookMsg').innerText = 'Booking failed';
  }
});

$('btnRefresh').addEventListener('click', () => loadBookings());

async function loadBookings() {
  if (!currentUser) return;
  const r = await getJson('/api/bookings?username=' + encodeURIComponent(currentUser));
  const list = $('list');
  list.innerHTML = '';
  if (!r.ok || !r.bookings || r.bookings.length === 0) {
    list.innerHTML = '<div class="msg">No bookings</div>'; return;
  }
  r.bookings.forEach(b => {
    const d = document.createElement('div');
    d.className = 'item';
    d.innerHTML = `<b>${escapeHtml(b.location)}</b>
      <div class="muted">${escapeHtml(b.car_model)} • ${escapeHtml(b.driver)} • ₹${(b.fare||0).toFixed(2)} • ${escapeHtml(b.booking_time)}</div>`;
    list.appendChild(d);
  });
}

// polling
let pollTimer = null;
function startPolling(){
  if (pollTimer) clearInterval(pollTimer);
  pollTimer = setInterval(async () => { await loadDrivers(); await loadBookings(); }, 5000);
}
function stopPolling(){ if (pollTimer) clearInterval(pollTimer); pollTimer = null; }

function escapeHtml(s) {
  if (!s) return '';
  return String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
}
