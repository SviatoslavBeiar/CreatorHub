# Frontend instructions

- Use Node.js 26 and install locked dependencies with `npm ci` from this directory.
- Run `npm run typecheck`, `npm run lint`, `npm test`, `npm run format:check`, and `npm run build` before handing off frontend changes.
- Keep TypeScript strict and type untrusted inputs as `unknown` until they are validated.
- Configure application providers and routes under `src/app`. Compose route screens under `src/pages` and group feature logic under `src/features`.
- Put the HTTP client and feature-independent utilities under `src/shared`. Keep reusable UI under `src/components` and use Tailwind tokens defined in `src/index.css`.
- Use React Router for navigation and TanStack Query for remote state. Keep all browser API calls same-origin under `/api`.
- Set `API_PROXY_TARGET` in the shell or `frontend/.env.local` to override the development proxy. Set `VITE_API_TIMEOUT_MS` to override the browser request timeout of 5000 milliseconds at build time. Keep secrets out of browser code and `VITE_` variables.
- Update the root OpenAPI contract when changing a public endpoint and use keyboard-accessible native controls where possible.
