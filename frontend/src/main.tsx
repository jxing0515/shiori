import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import App from './App'
import './styles/global.css'
import './styles/library.css'
import './styles/reader.css'
import './styles/more.css'
import './styles/shell-usability.css'
import './styles/browse-usability.css'
import './styles/utility-usability.css'

const container = document.getElementById('root')
if (!container) throw new Error('缺少 #root 容器')

createRoot(container).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
