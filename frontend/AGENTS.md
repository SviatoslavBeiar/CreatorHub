# Frontend instructions

- Use Node.js 26 and install locked dependencies with `npm ci` from this directory.
- Run `npm run typecheck`, `npm run lint`, `npm run format:check`, and `npm run build` before handing off frontend changes.
- Keep TypeScript strict and type untrusted inputs as `unknown` until they are validated.
- Put feature code under `src/features`. Keep shared UI primitives under `src/components/ui` and use Tailwind tokens defined in `src/index.css`.
- Use React Router for navigation and TanStack Query for remote state. Keep all browser API calls same-origin under `/api`.
- Set `API_PROXY_TARGET` in the shell or `frontend/.env.local` to override the development proxy. Keep secrets out of browser code and `VITE_` variables.
- Update the root OpenAPI contract when changing a public endpoint and use keyboard-accessible native controls where possible.
