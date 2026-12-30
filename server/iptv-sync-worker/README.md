# Silo IPTV Cloud Sync — Free Cloudflare Worker Setup

Syncs your **AES-256-GCM encrypted** IPTV providers, passwords, and favourites automatically across every Phone, Tablet, and Android TV signed into your Silo account — **100% free ($0/month, no credit card, no Silo server access needed)**, modeled on `NuvioPlusIPTV`'s Cloudflare Worker sync.

## 3-Minute Setup (Cloudflare Dashboard — No CLI Required)

1. **Create a free KV namespace:**
   - Sign into https://dash.cloudflare.com (free account).
   - Go to **Storage & Databases → KV** → **Create a namespace** → name it `IPTV_VAULTS`.
2. **Create the Worker:**
   - Go to **Compute (Workers) → Workers & Pages → Create → Create Worker**.
   - Name it `silo-iptv-sync` → click **Deploy**.
   - Click **Edit code**, replace all code with the contents of [`worker.js`](./worker.js), and click **Deploy**.
3. **Bind KV & optional security secrets:**
   - In your Worker, open **Settings → Bindings → Add → KV namespace**:
     - Variable name: `IPTV_VAULTS`
     - KV namespace: `IPTV_VAULTS`
   - *(Recommended)* Under **Settings → Variables and Secrets → Add → Secret**:
     - `APP_KEY`: pick any random secret string (e.g. `openssl rand -hex 24`) so only your APK builds can talk to your Worker.
   - *(Optional)* Add `ALLOWED_SILO_HOSTS` (e.g. `silo.example.com`) to restrict token verification to your Silo server(s).
4. **Verify your Worker URL:**
   - Copy your Worker URL (e.g. `https://silo-iptv-sync.<your-subdomain>.workers.dev`).
   - Open `https://silo-iptv-sync.<your-subdomain>.workers.dev/health` in your browser — you should see:
     ```json
     {"ok":true,"service":"silo-iptv-sync-worker","kvBound":true,"appKeyRequired":true}
     ```
5. **Bake the URL into your APKs (Zero setup on every device!):**
   - In your GitHub fork (`Ronnie361/silo-android-iptv`), open **Settings → Secrets and variables → Actions → New repository secret**:
     - `IPTV_CLOUD_SYNC_URL` = `https://silo-iptv-sync.<your-subdomain>.workers.dev`
     - `IPTV_CLOUD_SYNC_APP_KEY` = *(the exact `APP_KEY` secret you set in step 3, optional)*
   - Trigger a build (or push any commit) — every Phone and Android TV APK now **auto-syncs IPTV credentials automatically the moment you sign into your Silo account!**
   - *(You can also test immediately without rebuilding by pasting your Worker URL into **Live TV Settings → Cloud Sync → Companion Server URL** if `APP_KEY` is not set.)*
