import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

afterEach(cleanup)
import Home from './Home'

vi.mock('../api', () => ({
  getInfo: vi.fn().mockResolvedValue({ app: 'demo-backend', version: 'v1', env: 'test', hostname: 'pod-1' }),
  getHello: vi.fn().mockResolvedValue({ message: 'Xin chào, Nam!', service: 'demo-backend', version: 'v1' }),
}))

describe('Home', () => {
  it('hiển thị thông tin backend', async () => {
    render(<Home />)
    expect(await screen.findByText(/pod-1/)).toBeTruthy()
  })

  it('gọi API chào', async () => {
    render(<Home />)
    fireEvent.change(screen.getByPlaceholderText('Tên của bạn'), { target: { value: 'nam' } })
    fireEvent.click(screen.getByText('Chào'))
    expect((await screen.findByTestId('hello')).textContent).toBe('Xin chào, Nam!')
  })
})
