import React from 'react'
import ReactDOM from 'react-dom/client'
import { BrowserRouter, Link, Route, Routes } from 'react-router-dom'
import Home from './pages/Home'
import About from './pages/About'
import './index.css'


function Layout() {
  return (
    <div className="min-h-screen bg-slate-50 text-slate-900">
      <nav className="flex gap-4 border-b bg-white px-6 py-3 text-sm font-medium">
        <Link to="/" className="hover:text-blue-600">Trang chủ</Link>
        <Link to="/about" className="hover:text-blue-600">Giới thiệu</Link>
      </nav>
      <main className="mx-auto max-w-2xl p-6">
        <Routes>
          <Route path="/" element={<Home />} />
          <Route path="/about" element={<About />} />
        </Routes>
      </main>
    </div>
  )
}

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <BrowserRouter>
      <Layout />
    </BrowserRouter>
  </React.StrictMode>,
)
