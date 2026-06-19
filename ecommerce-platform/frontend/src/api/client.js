// Thin fetch wrapper. Centralizes base URL + JSON handling so components stay
// declarative.
const BASE = '/api';

// Generate a unique key per logical operation. The SAME key is reused if we
// retry the same operation, so the server dedupes. crypto.randomUUID is built
// into modern browsers.
const newIdempotencyKey = () => crypto.randomUUID();

// --- Auth token storage ----------------------------------------------------
// The JWT is the only thing we persist. It's stateless: the server keeps no
// session, so login = "obtain a token", logout = "throw the token away". We
// keep it in localStorage so a page refresh stays logged in. (localStorage is
// readable by JS, so it's vulnerable to XSS — fine for a learning app, but a
// hardened app would use an HttpOnly cookie instead.)
const TOKEN_KEY = 'auth.token';

export const auth = {
  getToken: () => localStorage.getItem(TOKEN_KEY),
  setToken: (t) => localStorage.setItem(TOKEN_KEY, t),
  clear: () => localStorage.removeItem(TOKEN_KEY),
  isLoggedIn: () => !!localStorage.getItem(TOKEN_KEY),
  // Decode the JWT payload (no verification — display only) to read username/role.
  claims: () => {
    const t = localStorage.getItem(TOKEN_KEY);
    if (!t) return null;
    try {
      return JSON.parse(atob(t.split('.')[1]));
    } catch {
      return null;
    }
  },
};

async function request(path, options = {}) {
  const token = auth.getToken();
  const res = await fetch(`${BASE}${path}`, {
    headers: {
      'Content-Type': 'application/json',
      // Attach the bearer token to every request when we have one. The backend's
      // JwtAuthenticationFilter reads exactly this header.
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(options.headers || {}),
    },
    ...options,
  });
  // A 401 means the token is missing/expired — drop it so the UI returns to the
  // logged-out state instead of looping on a dead token.
  if (res.status === 401) {
    auth.clear();
  }
  if (!res.ok) {
    const err = await res.json().catch(() => ({ message: res.statusText }));
    throw new Error(err.message || `Request failed: ${res.status}`);
  }
  return res.status === 204 ? null : res.json();
}

export const api = {
  // --- auth ---
  register: (body) => request('/auth/register', { method: 'POST', body: JSON.stringify(body) }),
  login: (body) => request('/auth/login', { method: 'POST', body: JSON.stringify(body) }),

  listProducts: () => request('/products'),
  getProduct: (id) => request(`/products/${id}`),
  createProduct: (body) => request('/products', { method: 'POST', body: JSON.stringify(body) }),
  // Pass an explicit key so a retry of the SAME checkout won't double-order.
  // Generated once per checkout attempt by the caller.
  placeOrder: (body, idempotencyKey = newIdempotencyKey()) =>
    request('/orders', {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify(body),
    }),
  getOrder: (id) => request(`/orders/${id}`),
  // WRITE side (Postgres, strongly consistent). Identity is the logged-in user;
  // no customerId needed — the server derives it from the token.
  myOrders: () => request('/orders'),
  // READ side (Mongo CQRS view, eventually consistent — updated async by the
  // projection consumer). Phase 3.
  myOrderViews: () => request('/order-views'),
};
