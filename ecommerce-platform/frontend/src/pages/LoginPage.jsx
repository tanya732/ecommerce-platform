import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useAuth } from '../auth/AuthContext.jsx'

// One form, two modes. Register and login both return a JWT, so the flow is
// identical: submit credentials, store the token, go to the catalog. Seeded
// accounts (from V4__users.sql): admin/password and demo-customer/password.
export default function LoginPage() {
  const { login, register } = useAuth()
  const navigate = useNavigate()
  const [mode, setMode] = useState('login')
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)

  async function submit(e) {
    e.preventDefault()
    setError(null)
    setBusy(true)
    try {
      if (mode === 'login') await login(username, password)
      else await register(username, password)
      navigate('/')
    } catch (err) {
      setError(err.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="auth-card">
      <h1>{mode === 'login' ? 'Sign in' : 'Create account'}</h1>
      {error && <div className="banner error">{error}</div>}
      <form onSubmit={submit}>
        <label>
          Username
          <input value={username} onChange={(e) => setUsername(e.target.value)} autoFocus />
        </label>
        <label>
          Password
          <input
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
          />
        </label>
        <button className="primary" type="submit" disabled={busy}>
          {busy ? 'Working…' : mode === 'login' ? 'Sign in' : 'Register'}
        </button>
      </form>
      <p className="muted">
        {mode === 'login' ? "No account? " : 'Already have one? '}
        <button
          className="link"
          type="button"
          onClick={() => {
            setError(null)
            setMode(mode === 'login' ? 'register' : 'login')
          }}
        >
          {mode === 'login' ? 'Register' : 'Sign in'}
        </button>
      </p>
      {mode === 'login' && (
        <p className="muted">Try <code>admin / password</code> or <code>demo-customer / password</code>.</p>
      )}
    </div>
  )
}
