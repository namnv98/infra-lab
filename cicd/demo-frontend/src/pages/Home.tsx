import { useEffect, useState } from 'react'
import { getHello, getInfo, type Hello, type Info } from '../api'

export default function Home() {
  const [info, setInfo] = useState<Info | null>(null)
  const [hello, setHello] = useState<Hello | null>(null)
  const [name, setName] = useState('')
  const [error, setError] = useState('')

  useEffect(() => {
    getInfo().then(setInfo).catch(() => setError('Không gọi được backend'))
  }, [])

  const greet = async () => {
    try { setHello(await getHello(name)) } catch { setError('Không gọi được backend') }
  }

  return (
    <div className="space-y-6">
      <h1 className="text-2xl font-semibold">demo-frontend</h1>
      <section className="rounded-lg border bg-white p-4 text-sm" data-testid="info">
        {info ? (
          <p>Backend <b>{info.app}</b> {info.version} — môi trường <b>{info.env}</b> — pod {info.hostname}</p>
        ) : (
          <p>{error || 'Đang tải…'}</p>
        )}
      </section>
      <section className="flex gap-2">
        <input
          className="flex-1 rounded border px-3 py-2"
          placeholder="Tên của bạn"
          value={name}
          onChange={(e) => setName(e.target.value)}
        />
        <button className="rounded bg-blue-600 px-4 py-2 text-white hover:bg-blue-700" onClick={greet}>
          Chào
        </button>
      </section>
      {hello && <p className="text-lg" data-testid="hello">{hello.message}</p>}
    </div>
  )
}
