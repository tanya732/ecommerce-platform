import { createContext, useContext, useState } from 'react'
import { api, auth } from '../api/client.js'

// Shares "who is logged in" across the app without prop-drilling. The source of
// truth is the JWT in localStorage (see client.js); this context just exposes a
// reactive view of it plus login/register/logout actions.
const AuthContext = createContext(null)

export function AuthProvider({ children }) {
  const [claims, setClaims] = useState(() => auth.claims())

  const apply = (token) => {
    auth.setToken(token)
    setClaims(auth.claims())
  }

  const login = async (username, password) => {
    const res = await api.login({ username, password })
    apply(res.token)
  }

  const register = async (username, password) => {
    const res = await api.register({ username, password })
    apply(res.token)
  }

  const logout = () => {
    auth.clear()
    setClaims(null)
  }

  const value = {
    username: claims?.sub ?? null,
    role: claims?.role ?? null,
    isAdmin: claims?.role === 'ADMIN',
    isLoggedIn: !!claims,
    login,
    register,
    logout,
  }
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export const useAuth = () => useContext(AuthContext)
