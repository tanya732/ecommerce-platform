import { useEffect, useState } from 'react'
import { api } from '../api/client.js'

// Read from the CQRS read model (Mongo). It's eventually consistent: an order
// you just placed appears once the projection consumer has processed the event,
// and flips PENDING → CONFIRMED a moment after the processing consumer runs. We
// poll a few times so the UI reflects that progression without a manual reload.
export default function OrdersPage() {
  const [orders, setOrders] = useState([])
  const [error, setError] = useState(null)

  useEffect(() => {
    let cancelled = false
    const load = () =>
      api
        .myOrderViews()
        .then((data) => !cancelled && setOrders(data))
        .catch((e) => !cancelled && setError(e.message))

    load()
    // Light polling to show eventual consistency catching up. A production app
    // would use websockets/SSE instead of polling.
    const t = setInterval(load, 2000)
    return () => {
      cancelled = true
      clearInterval(t)
    }
  }, [])

  if (error) return <div className="banner error">{error}</div>

  return (
    <div>
      <h1>My Orders</h1>
      <p className="muted">
        Served from the read model (MongoDB) — eventually consistent.
      </p>
      {orders.length === 0 && <p className="muted">No orders yet.</p>}
      {orders.map((o) => (
        <div className="card" key={o.id}>
          <div className="row">
            <strong>Order #{o.id}</strong>
            <span className={`status ${o.status.toLowerCase()}`}>{o.status}</span>
          </div>
          <p className="muted">Placed: {new Date(o.placedAt).toLocaleString()}</p>
          <ul>
            {o.items.map((i, idx) => (
              <li key={idx}>Product {i.productId} × {i.quantity} @ ${i.unitPrice}</li>
            ))}
          </ul>
          <p className="price">Total: ${o.totalAmount}</p>
        </div>
      ))}
    </div>
  )
}
