# ADR 0002. Same-origin API routing

**Status** Accepted

The React app uses relative `/api` URLs. Vite proxies locally and Nginx proxies in Compose. Serve the React build as static files with SPA fallback for client routes, and route the API namespace to Spring MVC. The frontend artifact can run in multiple environments with the same bundle. Each deployment must configure routing for both the SPA and the API.
