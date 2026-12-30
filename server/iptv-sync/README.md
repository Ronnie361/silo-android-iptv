# Silo IPTV Self-Hosted Cloud Sync Companion

Lightweight (~15 MB RAM, zero external dependencies) companion service that automatically syncs your **AES-256-GCM encrypted** IPTV providers, passwords, favourites, and category preferences across every Phone, Tablet, and Android TV signed into your Silo Server.

## How It Works
- **Zero extra logins:** Uses your existing Silo account bearer token and verifies it directly against your Silo Server (`GET /api/v2/account/me`).
- **End-to-end encrypted:** The Silo Android / Android TV app encrypts your IPTV credentials with AES-256-GCM before uploading. Your server only stores ciphertext (`data/vaults/<sha256>.json`).
- **Zero-config on every device:** If you route `/api/iptv-sync` on your Silo domain (recommended), signing into your Silo account on any new Phone or Android TV automatically syncs your IPTV providers with **no extra setup**.
  - Prefer a separate subdomain (e.g. `https://iptv-sync.yourdomain.com`)? Just enter it once in **Live TV Settings → Cloud Sync → Companion Server URL**.

## Quick Deploy (Docker / Saltbox)

1. Copy `server/iptv-sync/` to your server and set `SILO_SERVER_URL` in `docker-compose.yml`.
2. Start the container:
   ```bash
   mkdir -p data && chmod 700 data
   docker compose up -d --build
   ```
3. Route `/api/iptv-sync` to port `8787`:
   - **Traefik / Saltbox:** Uncomment the `labels:` block in `docker-compose.yml` (adjust `Host(...)`, `entrypoints`, `certresolver`, and attach to your `saltbox` Docker network).
   - **Nginx:**
     ```nginx
     location /api/iptv-sync/ {
         proxy_pass http://127.0.0.1:8787;
         proxy_set_header Host $host;
         proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
     }
     ```
   - **Caddy:**
     ```caddy
     handle /api/iptv-sync/* {
         reverse_proxy 127.0.0.1:8787
     }
     ```

## Quick Deploy (No Docker — Plain Python 3)
```bash
SILO_SERVER_URL="https://silo.yourdomain.com" DATA_DIR="$HOME/.local/share/silo-iptv-sync" PORT=8787 \
  python3 silo_iptv_sync.py
```

Verify it is live:
```bash
curl https://silo.yourdomain.com/api/iptv-sync/health
# {"ok":true,"service":"silo-iptv-sync","siloConfigured":true}
```
