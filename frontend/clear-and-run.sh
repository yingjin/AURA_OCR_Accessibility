#!/bin/bash
# Clear Vite and browser caches, then start the dev server

cd "$(dirname "$0")"

echo "Clearing Vite cache..."
rm -rf node_modules/.vite
rm -rf dist

echo "Starting dev server..."
echo "Then open http://localhost:5173/ and do a hard refresh: Ctrl+Shift+R (or Cmd+Shift+R on Mac)"
echo ""
npm run dev
