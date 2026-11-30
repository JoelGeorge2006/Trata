# Vercel front door

Vercel serves the public URL and proxies every request (dashboard, REST API, recordings) to the Trata
backend, which runs as a container (Docker Compose, AWS, Lightsail or any host). The backend cannot run on
Vercel itself: it needs a long-running process for Whisper, SQLite and WebSockets.

1. Set the backend URL in `vercel.json` (`destination`).
2. Deploy: `cd deploy/vercel && npx vercel deploy --prod`

Notes:
- Vercel rewrites do not proxy WebSockets. The dashboard falls back to polling every 8 seconds.
- Request bodies are limited to 4.5 MB on Vercel; SOS recordings are at most 3 MB.
- Point the phone app at the backend URL directly for the lowest latency.
