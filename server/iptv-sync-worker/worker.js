/**
 * Silo IPTV Cloud Sync — Cloudflare Worker + KV (100% Free Tier)
 * ==============================================================
 * Syncs AES-256-GCM encrypted IPTV vaults across every Phone, Tablet, and
 * Android TV signed into your Silo Server — with ZERO access needed to the
 * Silo Server itself.
 *
 * Bindings (Cloudflare Dashboard -> Settings -> Bindings / Variables):
 *   - KV Namespace binding:  IPTV_VAULTS
 *   - Optional secret:       APP_KEY             (matches X-App-Key baked into your APK)
 *   - Optional env var:      SILO_SERVER_URL     (pins to one Silo server; if unset, uses X-Silo-Server header)
 *   - Optional env var:      ALLOWED_SILO_HOSTS  (comma-separated allowed Silo hostnames when using X-Silo-Server)
 *
 * Routes (all work with or without /api/iptv-sync prefix):
 *   GET    /health   -> {"ok":true,"service":"silo-iptv-sync-worker","kvBound":true}
 *   GET    /vault    -> returns stored encrypted vault JSON (404 vault_not_found if none yet)
 *   PUT    /vault    -> stores encrypted vault JSON and increments revision
 *   DELETE /vault    -> deletes stored vault for verified Silo user
 */

const MAX_VAULT_BYTES = 4 * 1024 * 1024; // 4 MiB

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      const route = normalizeRoute(url.pathname);

      if (request.method === "GET" && (route === "/" || route === "/health")) {
        return jsonResponse(200, {
          ok: true,
          service: "silo-iptv-sync-worker",
          kvBound: Boolean(env.IPTV_VAULTS),
          appKeyRequired: Boolean((env.APP_KEY || "").trim()),
        });
      }

      if (route !== "/vault") {
        return jsonResponse(404, { ok: false, error: "not_found" });
      }

      if (!env.IPTV_VAULTS) {
        return jsonResponse(500, { ok: false, error: "kv_binding_missing" });
      }

      // Optional shared app key (same pattern as NuvioPlusIPTV's X-App-Key)
      const requiredKey = (env.APP_KEY || "").trim();
      if (requiredKey) {
        const providedKey = (request.headers.get("X-App-Key") || "").trim();
        if (!timingSafeEqual(providedKey, requiredKey)) {
          return jsonResponse(403, { ok: false, error: "invalid_app_key" });
        }
      }

      // Verify caller's Silo Bearer token directly against Silo's /api/v2/account/me
      const authHeader = request.headers.get("Authorization") || "";
      if (!authHeader.toLowerCase().startsWith("bearer ")) {
        return jsonResponse(401, { ok: false, error: "missing_bearer_token" });
      }
      const token = authHeader.slice(7).trim();
      if (!token) {
        return jsonResponse(401, { ok: false, error: "missing_bearer_token" });
      }

      const siloServerOrigin = resolveSiloServerOrigin(request, env);
      if (!siloServerOrigin) {
        return jsonResponse(400, { ok: false, error: "invalid_or_disallowed_silo_server" });
      }

      const verifiedUser = await verifySiloToken(siloServerOrigin, token);
      if (!verifiedUser) {
        return jsonResponse(401, { ok: false, error: "invalid_silo_token" });
      }

      const kvKey = "vault:" + (await sha256Hex(`${siloServerOrigin}|${verifiedUser.userId}`));

      if (request.method === "GET") {
        const raw = await env.IPTV_VAULTS.get(kvKey);
        if (!raw) {
          return jsonResponse(404, { ok: false, error: "vault_not_found" });
        }
        return new Response(raw, {
          status: 200,
          headers: {
            "Content-Type": "application/json; charset=utf-8",
            "Cache-Control": "no-store",
          },
        });
      }

      if (request.method === "PUT") {
        const contentLen = Number(request.headers.get("Content-Length") || "0");
        if (contentLen > MAX_VAULT_BYTES) {
          return jsonResponse(413, { ok: false, error: "payload_too_large" });
        }
        const rawBody = await request.text();
        if (!rawBody || rawBody.length > MAX_VAULT_BYTES) {
          return jsonResponse(413, { ok: false, error: "payload_too_large" });
        }

        let parsed;
        try {
          parsed = JSON.parse(rawBody);
        } catch {
          return jsonResponse(400, { ok: false, error: "invalid_json" });
        }

        const envelope = typeof parsed?.envelope === "string" ? parsed.envelope.trim() : "";
        if (!envelope) {
          return jsonResponse(400, { ok: false, error: "missing_encrypted_envelope" });
        }

        let prevRev = 0;
        const existingRaw = await env.IPTV_VAULTS.get(kvKey);
        if (existingRaw) {
          try {
            prevRev = Number(JSON.parse(existingRaw)?.revision || 0) || 0;
          } catch {
            prevRev = 0;
          }
        }

        const nowMs = Date.now();
        const clientUpdated = Number(parsed?.updatedAtMs || 0);
        const record = {
          ok: true,
          revision: prevRev + 1,
          updatedAtMs: Math.max(nowMs, Number.isFinite(clientUpdated) ? clientUpdated : 0),
          envelope,
        };

        await env.IPTV_VAULTS.put(kvKey, JSON.stringify(record));
        return jsonResponse(200, {
          ok: true,
          revision: record.revision,
          updatedAtMs: record.updatedAtMs,
        });
      }

      if (request.method === "DELETE") {
        await env.IPTV_VAULTS.delete(kvKey);
        return jsonResponse(200, { ok: true });
      }

      return jsonResponse(405, { ok: false, error: "method_not_allowed" });
    } catch (err) {
      return jsonResponse(500, { ok: false, error: "internal_error" });
    }
  },
};

function normalizeRoute(pathname) {
  let p = (pathname || "/").replace(/\/+$/, "") || "/";
  for (const prefix of ["/api/iptv-sync", "/iptv-sync"]) {
    if (p === prefix) return "/";
    if (p.startsWith(prefix + "/")) return p.slice(prefix.length);
  }
  return p;
}

function resolveSiloServerOrigin(request, env) {
  const pinned = (env.SILO_SERVER_URL || "").trim();
  const candidate = pinned || (request.headers.get("X-Silo-Server") || "").trim();
  if (!candidate) return null;

  let parsed;
  try {
    parsed = new URL(candidate);
  } catch {
    return null;
  }

  // Require HTTPS (unless pinned explicitly by owner in SILO_SERVER_URL)
  if (!pinned && parsed.protocol !== "https:") return null;
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return null;

  const host = parsed.hostname.toLowerCase();
  if (!pinned && isPrivateOrLocalHost(host)) return null;

  const allowListRaw = (env.ALLOWED_SILO_HOSTS || "").trim();
  if (allowListRaw) {
    const allowed = allowListRaw
      .split(",")
      .map((s) => s.trim().toLowerCase())
      .filter(Boolean);
    if (allowed.length > 0 && !allowed.includes(host)) {
      return null;
    }
  }

  return parsed.origin.replace(/\/+$/, "");
}

function isPrivateOrLocalHost(host) {
  if (!host || host === "localhost" || host.endsWith(".local") || host.endsWith(".internal")) {
    return true;
  }
  // Reject raw IPv4 private/loopback/link-local ranges and IPv6 literals
  if (host.includes(":")) return true;
  const ipv4 = host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if (ipv4) {
    const [a, b] = [Number(ipv4[1]), Number(ipv4[2])];
    if (a === 10 || a === 127 || a === 0) return true;
    if (a === 169 && b === 254) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    if (a === 100 && b >= 64 && b <= 127) return true;
  }
  return false;
}

async function verifySiloToken(siloOrigin, bearerToken) {
  let resp;
  try {
    resp = await fetch(`${siloOrigin}/api/v2/account/me`, {
      method: "GET",
      headers: {
        Authorization: `Bearer ${bearerToken}`,
        Accept: "application/json",
        "User-Agent": "silo-iptv-sync-worker/1.0",
      },
    });
  } catch {
    return null;
  }
  if (!resp || resp.status !== 200) return null;

  let data;
  try {
    data = await resp.json();
  } catch {
    return null;
  }

  const account = data && typeof data.account === "object" ? data.account : data;
  const rawId = account?.id ?? account?.user_id ?? account?.sub;
  if (rawId === undefined || rawId === null || String(rawId).trim() === "") {
    return null;
  }
  return { userId: String(rawId).trim() };
}

async function sha256Hex(text) {
  const bytes = new TextEncoder().encode(text);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function timingSafeEqual(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) {
    diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  }
  return diff === 0;
}

function jsonResponse(status, payload) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
    },
  });
}
