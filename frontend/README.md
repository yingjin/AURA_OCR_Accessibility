# AURA Frontend

React + Vite UI for the AURA backend. Full setup instructions live in the [root README](../README.md).

## Setup

```bash
cd frontend
npm install
```

## Run

1. Start the Spring Boot backend from the repository root (`./mvnw spring-boot:run`).
2. Start the UI:

```bash
npm run dev
```

3. Open http://localhost:5173

API calls are proxied to `http://localhost:8081` (see `vite.config.js`).

### Stale UI / blank form

```bash
rm -rf node_modules/.vite
npm run dev
```

Then hard-refresh the browser (Cmd+Shift+R / Ctrl+Shift+R). Optionally use `./clear-and-run.sh`.

## Build

```bash
npm run build
```

Output is written to `frontend/dist/` (gitignored).
