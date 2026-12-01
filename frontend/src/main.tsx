import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';

import { App } from '@/app/app';
import { currentTheme } from '@/shared/lib/theme';
import './index.css';

const root = document.getElementById('root');
document.documentElement.dataset.theme = currentTheme();

if (!root) {
  throw new Error('Application root element is missing.');
}

createRoot(root).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
