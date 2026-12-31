import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { configureStorage, configureServerUrl } from '@cairn/shared';
import { localStorageAdapter } from './services/storage';
import App from './App';
import './index.css';

// Wire the shared config/service layer to the browser's localStorage backend
// and set the server URL (Vite env var or serving origin).
configureStorage(localStorageAdapter);
configureServerUrl(
  import.meta.env.VITE_API_URL?.trim().replace(/\/+$/, '') || window.location.origin,
);

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
