// NewTV admin API: the only thing that can change data. Deploy as an edge function named "api".
// It checks who is asking (admin session or shared-user invite) before every action.
import { createClient } from "npm:@supabase/supabase-js@2";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL")!;
const db = createClient(SUPABASE_URL, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

const BUCKET = "media";
const MB = 1024 * 1024;
const LIMIT: Record<string, number> = { canvas: 9, pic: 99, video: 99, url: 9 };
const MAX_BYTES: Record<string, number> = { canvas: 8 * MB, pic: 8 * MB, video: 50 * MB, thumb: 2 * MB, avatar: 1 * MB };
const EXT: Record<string, string[]> = {
  canvas: ["jpg", "png", "webp"], pic: ["jpg", "png", "webp"], video: ["mp4", "webm"], thumb: ["jpg"], avatar: ["jpg"],
};
const SHARED_MAY_ADD = ["pic", "video"];   // shared people add pictures and videos, never links
const PUBLIC_PREFIX = `${SUPABASE_URL}/storage/v1/object/public/${BUCKET}/`;
const YT_HOSTS = ["youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "music.youtube.com"];

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const reply = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { ...cors, "Content-Type": "application/json" } });
const fail = (error: string, status: number) => reply({ error }, status);

const hex = (bytes: Uint8Array) => [...bytes].map((b) => b.toString(16).padStart(2, "0")).join("");
const randomToken = (n: number) => hex(crypto.getRandomValues(new Uint8Array(n)));
async function sha256(s: string) {
  return hex(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s))));
}
const clean = (s: unknown, max: number) =>
  String(s ?? "").replace(/[\u0000-\u001f\u007f<>]/g, "").trim().slice(0, max);

type Who = { role: "admin" } | { role: "shared"; name: string; id: string };

// Every person has an id: a shared person's is their invite's id, the admin's is fixed.
// Pictures and videos are counted per person. The canvas and links belong to the admin only.
const ADMIN_ID = "00000000-0000-0000-0000-000000000001";
// deno-lint-ignore no-explicit-any
function scope(q: any, kind: string, owner: string) {
  q = q.eq("kind", kind);
  if (kind === "pic" || kind === "video") q = q.eq("owner", owner);
  return q;
}

async function whoIs(token: unknown): Promise<Who | null> {
  if (typeof token !== "string" || token.length < 20 || token.length > 200) return null;
  const h = await sha256(token);
  const { data: s } = await db.from("sessions").select("expires_at").eq("token_hash", h).maybeSingle();
  if (s && new Date(s.expires_at) > new Date()) return { role: "admin" };
  const { data: i } = await db.from("invites").select("id,name,revoked").eq("token_hash", h).maybeSingle();
  if (i && !i.revoked) return { role: "shared", name: i.name, id: i.id };
  return null;
}

async function exists(path: string) {
  const slash = path.indexOf("/");
  const { data } = await db.storage.from(BUCKET).list(path.slice(0, slash), { limit: 5, search: path.slice(slash + 1) });
  return !!data?.some((f) => f.name === path.slice(slash + 1));
}

function youtubeId(u: URL): string | null {
  let id: string | null = null;
  if (u.hostname === "youtu.be") id = u.pathname.slice(1).split("/")[0];
  else if (u.pathname === "/watch") id = u.searchParams.get("v");
  else {
    const m = u.pathname.match(/^\/(?:shorts|embed|live)\/([\w-]{11})/);
    if (m) id = m[1];
  }
  return id && /^[\w-]{11}$/.test(id) ? id : null;
}

async function removeFiles(row: { path: string | null; thumb: string | null }) {
  const paths: string[] = [];
  if (row.path) paths.push(row.path);
  if (row.thumb && row.thumb.startsWith(PUBLIC_PREFIX)) paths.push(row.thumb.slice(PUBLIC_PREFIX.length));
  if (paths.length) await db.storage.from(BUCKET).remove(paths);
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return fail("method", 405);

  let body: Record<string, unknown>;
  try {
    const text = await req.text();
    if (text.length > 20_000) return fail("too_big", 413);
    body = JSON.parse(text);
  } catch {
    return fail("bad_request", 400);
  }
  const action = String(body.action ?? "");

  // ---- sign in with the 6-digit code ---------------------------------------------------------
  if (action === "login") {
    const code = String(body.code ?? "");
    if (!/^\d{6}$/.test(code)) return fail("bad", 401);
    const { data, error } = await db.rpc("check_admin_code", { p_code: code });
    if (error) return fail("server", 500);
    if (data === "locked") return fail("locked", 429);
    if (data === "unset") return fail("unset", 409);
    if (data !== "ok") return fail("bad", 401);
    const token = randomToken(32);
    await db.from("sessions").delete().lt("expires_at", new Date().toISOString());
    await db.from("sessions").insert({
      token_hash: await sha256(token),
      expires_at: new Date(Date.now() + 12 * 3600 * 1000).toISOString(),
    });
    return reply({ token, role: "admin" });
  }

  // ---- the TV itself: no admin session, it proves itself with its own random key ----------------
  if (action === "tv_poll" || action === "tv_register") {
    const key = String(body.key ?? "");
    if (!/^[0-9a-f]{32}$/.test(key)) return fail("bad_request", 400);
    const kh = await sha256(key);
    const { data: link } = await db.from("tv_link").select("*").eq("id", 1).single();
    if (!link) return fail("server", 500);
    const now = new Date();
    const pairing = !!link.pair_until && new Date(link.pair_until) > now;
    if (action === "tv_register") {
      if (!pairing) return fail("not_allowed", 403);   // only while the admin has pressed Pair TV
      await db.from("tv_link").update({ key_hash: kh, pair_until: null, last_seen: now.toISOString() }).eq("id", 1);
      return reply({ paired: true });
    }
    if (link.key_hash !== kh) return reply({ paired: false, pairing });
    await db.from("tv_link").update({ last_seen: now.toISOString() }).eq("id", 1);
    await db.from("remote_cmds").delete().lt("created_at", new Date(Date.now() - 120_000).toISOString());
    const { data: last } = await db.from("remote_cmds").select("id").order("id", { ascending: false }).limit(1).maybeSingle();
    const after = Number(body.after);
    let cmds: unknown[] = [];
    if (after >= 0) {
      const { data } = await db.from("remote_cmds").select("id,cmd").gt("id", after).order("id").limit(30);
      cmds = data ?? [];
    }
    return reply({ paired: true, live: !!link.live_until && new Date(link.live_until) > now, latest: last?.id ?? 0, cmds });
  }

  const who = await whoIs(body.token);
  if (!who) return fail("signed_out", 401);

  switch (action) {
    case "whoami":
      return reply({ role: who.role, name: who.role === "shared" ? who.name : "Admin", id: who.role === "shared" ? who.id : ADMIN_ID });

    case "logout": {
      if (who.role === "admin") await db.from("sessions").delete().eq("token_hash", await sha256(String(body.token)));
      return reply({ ok: true });
    }

    // A one-time upload link for one file. The file itself goes straight to storage.
    case "sign_upload": {
      const kind = String(body.kind ?? "");
      const ext = String(body.ext ?? "").toLowerCase();
      const size = Number(body.size);
      if (!EXT[kind] || !EXT[kind].includes(ext)) return fail("file_type", 400);
      if (kind === "canvas" && who.role !== "admin") return fail("not_allowed", 403);
      if (!(size > 0) || size > MAX_BYTES[kind]) return fail("too_large", 400);
      const path = `${kind}/${crypto.randomUUID()}.${ext}`;
      const { data, error } = await db.storage.from(BUCKET).createSignedUploadUrl(path);
      if (error || !data) return fail("server", 500);
      return reply({ path, token: data.token });
    }

    case "add_item": {
      const kind = String(body.kind ?? "");
      if (!LIMIT[kind]) return fail("bad_request", 400);
      if (who.role === "shared" && !SHARED_MAY_ADD.includes(kind)) return fail("not_allowed", 403);

      let path: string | null = null;
      let url: string | null = null;
      let thumb: string | null = null;
      let title = clean(body.title, 80) || null;

      if (kind === "url") {
        let u: URL;
        try { u = new URL(String(body.url ?? "").trim()); } catch { return fail("bad_link", 400); }
        if (u.protocol !== "https:" || u.username || u.password || u.href.length > 500) return fail("bad_link", 400);
        url = u.href;
        if (YT_HOSTS.includes(u.hostname)) {
          const id = youtubeId(u);
          if (id) {
            thumb = `https://i.ytimg.com/vi/${id}/hqdefault.jpg`;
            if (!title) {
              try {
                const r = await fetch(`https://www.youtube.com/oembed?format=json&url=${encodeURIComponent(u.href)}`,
                  { signal: AbortSignal.timeout(3000) });
                if (r.ok) title = clean((await r.json()).title, 80) || null;
              } catch { /* the title is optional */ }
            }
          }
        }
        if (!title) title = u.hostname.replace(/^www\./, "");
      } else {
        path = String(body.path ?? "");
        const re = new RegExp(`^${kind}/[0-9a-f-]{36}\\.(${EXT[kind].join("|")})$`);
        if (!re.test(path) || !(await exists(path))) return fail("file_missing", 400);
        if (kind === "video" && body.thumb_path) {
          const tp = String(body.thumb_path);
          if (!/^thumb\/[0-9a-f-]{36}\.jpg$/.test(tp) || !(await exists(tp))) return fail("file_missing", 400);
          thumb = PUBLIC_PREFIX + tp;
        }
      }

      const owner = who.role === "shared" ? who.id : ADMIN_ID;
      const { count } = await scope(db.from("items").select("id", { count: "exact", head: true }), kind, owner);
      let have = count ?? 0;
      if (kind === "canvas" && have >= LIMIT.canvas) return fail("canvas_full", 409);
      // Full: this person's oldest goes, the new one takes its place.
      while (have >= LIMIT[kind]) {
        const { data: old } = await scope(db.from("items").select("id,path,thumb"), kind, owner)
          .order("created_at", { ascending: true }).limit(1).maybeSingle();
        if (!old) break;
        await db.from("items").delete().eq("id", old.id);
        await removeFiles(old);
        have--;
      }

      const { data, error } = await db.from("items").insert({
        kind, path, url, thumb, title, owner, added_by: who.role === "admin" ? "Admin" : who.name,
      }).select().single();
      if (error) return fail("server", 500);
      return reply({ item: data });
    }

    // The admin sees everything. A shared person sees only the pictures and videos they added.
    case "list": {
      let q = db.from("items").select("id,kind,path,url,thumb,title,added_by,owner,created_at")
        .order("created_at", { ascending: false }).limit(500);
      if (who.role === "shared") q = q.eq("owner", who.id).in("kind", ["pic", "video"]);
      const { data } = await q;
      return reply({ items: data ?? [] });
    }

    // Your own profile picture (the admin's, or the shared person's).
    case "set_avatar": {
      const path = String(body.path ?? "");
      if (!/^avatar\/[0-9a-f-]{36}\.jpg$/.test(path) || !(await exists(path))) return fail("file_missing", 400);
      const id = who.role === "shared" ? who.id : ADMIN_ID;
      const { data: p } = await db.from("people").select("avatar").eq("id", id).maybeSingle();
      await db.from("people").update({ avatar: path }).eq("id", id);
      if (p?.avatar) await db.storage.from(BUCKET).remove([p.avatar]);
      return reply({ ok: true });
    }

    case "delete_item": {
      if (who.role !== "admin") return fail("not_allowed", 403);
      const id = String(body.id ?? "");
      if (!/^[0-9a-f-]{36}$/.test(id)) return fail("bad_request", 400);
      const { data: row } = await db.from("items").select("path,thumb").eq("id", id).maybeSingle();
      if (!row) return fail("not_found", 404);
      await db.from("items").delete().eq("id", id);
      await removeFiles(row);
      return reply({ ok: true });
    }

    case "create_invite": {
      if (who.role !== "admin") return fail("not_allowed", 403);
      const name = clean(body.name, 40);
      if (!name) return fail("bad_request", 400);
      const token = randomToken(24);
      const { data: inv, error } = await db.from("invites").insert({ name, token_hash: await sha256(token) }).select("id").single();
      if (error || !inv) return fail("server", 500);
      await db.from("people").insert({ id: inv.id, name });   // the profile the TV shows
      return reply({ token });   // shown once: only a hash is kept
    }

    case "list_invites": {
      if (who.role !== "admin") return fail("not_allowed", 403);
      const { data } = await db.from("invites").select("id,name,revoked,created_at").order("created_at", { ascending: false });
      return reply({ invites: data ?? [] });
    }


    // ---- remote control (admin only) ------------------------------------------------------------
    case "tv_status": {
      if (who.role !== "admin") return fail("not_allowed", 403);
      const { data: l } = await db.from("tv_link").select("*").eq("id", 1).single();
      const t = Date.now();
      return reply({
        paired: !!l?.key_hash,
        pairing: !!l?.pair_until && new Date(l.pair_until).getTime() > t,
        online: !!l?.last_seen && t - new Date(l.last_seen).getTime() < 45_000,
      });
    }
    case "tv_pair": {
      if (who.role !== "admin") return fail("not_allowed", 403);
      await db.from("tv_link").update({ pair_until: new Date(Date.now() + 120_000).toISOString() }).eq("id", 1);
      return reply({ ok: true });
    }
    case "tv_unpair": {
      if (who.role !== "admin") return fail("not_allowed", 403);
      await db.from("tv_link").update({ key_hash: null, pair_until: null, live_until: null }).eq("id", 1);
      await db.from("remote_cmds").delete().gt("id", 0);
      return reply({ ok: true });
    }
    case "tv_live": {   // heartbeat while the remote is open: the TV then checks every second instead of every 15
      if (who.role !== "admin") return fail("not_allowed", 403);
      await db.from("tv_link").update({ live_until: new Date(Date.now() + 40_000).toISOString() }).eq("id", 1);
      return reply({ ok: true });
    }
    case "tv_send": {
      if (who.role !== "admin") return fail("not_allowed", 403);
      const c = (body.cmd ?? {}) as Record<string, unknown>;
      let cmd: Record<string, unknown> | null = null;
      const clamp = (n: unknown) => Math.max(-300, Math.min(300, Math.round(Number(n) || 0)));
      if (c.t === "key" && ["up", "down", "left", "right", "ok", "back", "home"].includes(String(c.k))) cmd = { t: "key", k: String(c.k) };
      else if (c.t === "move") cmd = { t: "move", dx: clamp(c.dx), dy: clamp(c.dy) };
      else if (c.t === "click") cmd = { t: "click" };
      else if (c.t === "erase") cmd = { t: "erase" };
      else if (c.t === "text") cmd = { t: "text", s: clean(c.s, 100) };
      if (!cmd) return fail("bad_request", 400);
      await db.from("remote_cmds").insert({ cmd });
      await db.from("tv_link").update({ live_until: new Date(Date.now() + 40_000).toISOString() }).eq("id", 1);
      return reply({ ok: true });
    }

    case "revoke_invite": {
      if (who.role !== "admin") return fail("not_allowed", 403);
      const id = String(body.id ?? "");
      if (!/^[0-9a-f-]{36}$/.test(id)) return fail("bad_request", 400);
      await db.from("invites").update({ revoked: true }).eq("id", id);
      return reply({ ok: true });
    }
  }
  return fail("bad_request", 400);
});
