import React from 'react'
import ReactDOM from 'react-dom/client'
import { BrowserRouter, Routes, Route, Link, Navigate, useLocation } from 'react-router-dom'
import CatalogPage from './pages/CatalogPage.jsx'
import OrdersPage from './pages/OrdersPage.jsx'
import LoginPage from './pages/LoginPage.jsx'
import { AuthProvider, useAuth } from './auth/AuthContext.jsx'
import './styles.css'

// Gate protected pages: if there's no token, bounce to /login and remember
// where we were headed so we can return after signing in.
function RequireAuth({ children }) {
  const { isLoggedIn } = useAuth()
  const location = useLocation()
  if (!isLoggedIn) return <Navigate to="/login" state={{ from: location }} replace />
  return children
}

function Nav() {
  const { isLoggedIn, username, role, logout } = useAuth()
  return (
    <nav className="nav">
      <span className="brand">Learn-Commerce</span>
      <Link to="/">Catalog</Link>
      {isLoggedIn && <Link to="/orders">My Orders</Link>}
      <span className="spacer" />
      {isLoggedIn ? (
        <>
          <span className="muted">{username} ({role})</span>
          <button className="link" onClick={logout}>Sign out</button>
        </>
      ) : (
        <Link to="/login">Sign in</Link>
      )}
    </nav>
  )
}

function App() {
  return (
    <BrowserRouter>
      <AuthProvider>
        <Nav />
        <main className="container">
          <Routes>
            <Route path="/" element={<CatalogPage />} />
            <Route path="/login" element={<LoginPage />} />
            <Route
              path="/orders"
              element={
                <RequireAuth>
                  <OrdersPage />
                </RequireAuth>
              }
            />
          </Routes>
        </main>
      </AuthProvider>
    </BrowserRouter>
  )
}

ReactDOM.createRoot(document.getElementById('root')).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>
)
