import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import App from './App'

describe('App shell', () => {
  it('shows the product name and the empty state', () => {
    render(<App />)
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Hdra')
    expect(screen.getByText('No conversations yet.')).toBeInTheDocument()
  })
})
