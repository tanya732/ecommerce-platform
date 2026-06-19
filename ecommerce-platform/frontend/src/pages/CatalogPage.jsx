import { useEffect, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { api } from '../api/client.js'
import { useAuth } from '../auth/AuthContext.jsx'

export default function CatalogPage() {
  const { isLoggedIn } = useAuth()
  const navigate = useNavigate()
  const [products, setProducts] = useState([])
  const [cart, setCart] = useState({}) // productId -> qty
  const [status, setStatus] = useState(null)
  const [loading, setLoading] = useState(true)

  async function load() {
    setLoading(true)
    try {
      setProducts(await api.listProducts())
    } catch (e) {
      setStatus({ type: 'error', msg: e.message })
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => { load() }, [])

  const setQty = (id, qty) =>
    setCart((c) => ({ ...c, [id]: Math.max(0, qty) }))

  async function checkout() {
    // Ordering requires authentication — the server derives the customer from
    // the JWT, so an anonymous user has no identity to order as.
    if (!isLoggedIn) {
      navigate('/login')
      return
    }
    const items = Object.entries(cart)
      .filter(([, q]) => q > 0)
      .map(([productId, quantity]) => ({ productId: Number(productId), quantity }))
    if (items.length === 0) {
      setStatus({ type: 'error', msg: 'Cart is empty' })
      return
    }
    try {
      // No customerId in the body — it comes from the token.
      const order = await api.placeOrder({ items })
      setStatus({ type: 'success', msg: `Order #${order.id} placed — total $${order.totalAmount}` })
      setCart({})
      load() // refresh stock
    } catch (e) {
      setStatus({ type: 'error', msg: e.message })
    }
  }

  if (loading) return <p>Loading catalog…</p>

  return (
    <div>
      <h1>Catalog</h1>
      {status && <div className={`banner ${status.type}`}>{status.msg}</div>}
      <div className="grid">
        {products.map((p) => (
          <div className="card" key={p.id}>
            <h3>{p.name}</h3>
            <p className="muted">{p.description}</p>
            <p className="price">${p.price}</p>
            <p className="muted">In stock: {p.availableQuantity}</p>
            <label>
              Qty:
              <input
                type="number"
                min="0"
                max={p.availableQuantity}
                value={cart[p.id] || 0}
                onChange={(e) => setQty(p.id, Number(e.target.value))}
              />
            </label>
          </div>
        ))}
      </div>
      <button className="primary" onClick={checkout}>
        {isLoggedIn ? 'Place Order' : 'Sign in to order'}
      </button>
    </div>
  )
}
