import { QueryClientProvider } from '@tanstack/react-query';
import * as Sentry from '@sentry/browser';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, RouterProvider } from 'react-router';
import { queryClient } from '@/lib/queryClient';
import { routes } from '@/routes';
import '@/styles/global.css';

// Crash reporting on the web. Users can opt out by setting
// localStorage['nightingale:crash-reporting-enabled'] = 'false'.
if (localStorage.getItem('nightingale:crash-reporting-enabled') !== 'false') {
  Sentry.init({
    dsn: 'https://17088d5e6b7f94fffc8ca5ee6bb3a1d1@o4512642129330176.ingest.de.sentry.io/4512642141388880',
    release: 'nightingale-web@1.20.1',
    environment: import.meta.env.PROD ? 'production' : 'debug',
  });
}

const router = createBrowserRouter(routes);

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
);
