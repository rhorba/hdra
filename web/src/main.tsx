import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './index.css'
import App from './App.tsx'
import { ClientProvider } from './ClientProvider.tsx'
import { Auth } from './core/auth'
import { loadConfig } from './core/config'
import { HdraClient } from './core/hdraClient'

const config = loadConfig()
const auth = Auth.create(config)
const open = (userId: string) => HdraClient.open(auth, config, userId)

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <ClientProvider auth={auth} open={open}>
      <App />
    </ClientProvider>
  </StrictMode>,
)
