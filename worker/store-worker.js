// WZH 2 APK -- Store Worker (Cloudflare Worker + D1). Replaces the Supabase Store: app list, reviews, approvals, sign-in.
// The APK / icon / screenshot FILES stay on GitHub Releases (the app uploads them there itself); this only keeps the small records.
//
// Bindings and variables (Worker > Settings):
//   DB                D1 binding   -> your D1 database "wzh-store"
//   GOOGLE_CLIENT_ID  text         -> the Web client id (same as kGoogleWebClientId in lib/config.dart)
//   JWT_SECRET        secret       -> any long random text (signs the login tokens)
//   ADMIN_KEY         secret       -> your password for the /admin page (approve / reject apps)
//   GITHUB_REPO       text         -> e.g. tycweb/apk-files (download links on /admin and in the Telegram message)
// Optional, to get a Telegram message when someone publishes an app (same bot as the chat):
//   TELEGRAM_BOT_TOKEN  secret     TELEGRAM_CHAT_ID  text

const MAX_APK = 52428800;          // 50 MB
const MAX_APPS_PER_USER = 2;
const TOKEN_DAYS = 180;
const MAX_AVATAR = 150 * 1024;
const enc = new TextEncoder();

class Err extends Error { constructor(m, s = 400) { super(m); this.status = s; } }
const json = (o, s = 200, h = {}) => new Response(JSON.stringify(o), { status: s, headers: { 'content-type': 'application/json', 'cache-control': 'no-store', ...h } });
const safeJson = (t) => { try { const v = JSON.parse(t); return Array.isArray(v) ? v : []; } catch { return []; } };

// ---------------------------------------------------------------- tokens (HMAC-SHA256, no libraries)
const b64u = (buf) => { let s = ''; const u = new Uint8Array(buf); for (let i = 0; i < u.length; i++) s += String.fromCharCode(u[i]); return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''); };
const unb64u = (t) => { const s = atob(t.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((t.length + 3) % 4)); const u = new Uint8Array(s.length); for (let i = 0; i < s.length; i++) u[i] = s.charCodeAt(i); return u; };
const hmacKey = (env) => crypto.subtle.importKey('raw', enc.encode(env.JWT_SECRET || ''), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign', 'verify']);
async function makeToken(env, uid, email) {
  const exp = Math.floor(Date.now() / 1000) + TOKEN_DAYS * 86400;
  const body = b64u(enc.encode(JSON.stringify({ sub: uid, email, exp })));
  const sig = b64u(await crypto.subtle.sign('HMAC', await hmacKey(env), enc.encode(body)));
  return { token: `${body}.${sig}`, exp };
}
async function readToken(env, req) {
  const h = req.headers.get('authorization') || '';
  return verifyToken(env, h.startsWith('Bearer ') ? h.slice(7) : '');
}
async function verifyToken(env, t) {
  try {
    if (!env.JWT_SECRET || !t) return null;
    const [body, sig] = t.split('.');
    if (!body || !sig) return null;
    if (!(await crypto.subtle.verify('HMAC', await hmacKey(env), unb64u(sig), enc.encode(body)))) return null;
    const p = JSON.parse(new TextDecoder().decode(unb64u(body)));
    if (!p.sub || p.exp < Date.now() / 1000) return null;
    return { uid: String(p.sub), email: String(p.email || '') };
  } catch { return null; }
}
async function sessionJson(env, uid, email) {
  const { token, exp } = await makeToken(env, uid, email);
  return { access_token: token, refresh_token: token, expires_at: exp, user: { id: uid, email } };
}

// ---------------------------------------------------------------- Google sign-in
async function googleSignIn(env, db, idToken) {
  if (!env.GOOGLE_CLIENT_ID || !env.JWT_SECRET) throw new Err('Sign-in isn\u2019t set up on the server yet.', 500);
  if (!idToken) throw new Err('Missing sign-in token');
  const r = await fetch('https://oauth2.googleapis.com/tokeninfo?id_token=' + encodeURIComponent(idToken));
  if (!r.ok) throw new Err('Google did not accept that sign-in. Try again.', 401);
  const g = await r.json();
  const okIss = g.iss === 'accounts.google.com' || g.iss === 'https://accounts.google.com';
  if (g.aud !== env.GOOGLE_CLIENT_ID || !okIss || !g.sub || Number(g.exp) < Date.now() / 1000) throw new Err('That sign-in is not valid.', 401);
  const uid = String(g.sub), email = String(g.email || '').toLowerCase();
  // Apps made under the old Supabase login follow the same Google email to the new id.
  if (email && g.email_verified !== 'false' && g.email_verified !== false) {
    const old = await db.prepare('SELECT old_id FROM legacy_owners WHERE lower(email) = ?').bind(email).all();
    for (const o of old.results || []) {
      await db.batch([
        db.prepare('UPDATE store_apps SET owner = ? WHERE owner = ?').bind(uid, o.old_id),
        db.prepare('UPDATE OR IGNORE store_reviews SET owner = ? WHERE owner = ?').bind(uid, o.old_id),
        db.prepare('UPDATE OR IGNORE signing_keys SET uid = ? WHERE uid = ?').bind(uid, o.old_id),
        db.prepare('DELETE FROM legacy_owners WHERE old_id = ?').bind(o.old_id),
      ]);
    }
  }
  return sessionJson(env, uid, email);
}

// ---------------------------------------------------------------- helpers
const COLS = 'id,name,about,cat,pkg,version,version_code,size_bytes,apk_path,logo_path,shots,status,downloads,rating_avg,rating_count,created_at,updated_at';
const appOut = (r) => ({ ...r, shots: safeJson(r.shots) });
const who = (b, u) => (u ? u.uid : (typeof b.p_owner === 'string' && b.p_owner.length === 32 ? b.p_owner : null));
const ownsPath = (p, uid) => typeof p === 'string' && [`${uid}/`, `n/${uid}/`, `g/${uid}/`].some((x) => p.startsWith(x));
const now = () => new Date().toISOString();
const txt = (v, n) => String(v ?? '').slice(0, n);
const num = (v) => Math.max(0, Math.floor(Number(v) || 0));
const likeEsc = (s) => '%' + s.replace(/[\\%_]/g, (c) => '\\' + c) + '%';

async function ratingRefresh(db, appId) {
  await db.prepare(`UPDATE store_apps SET
      rating_avg = COALESCE((SELECT round(avg(stars), 2) FROM store_reviews WHERE app_id = ?1), 0),
      rating_count = (SELECT count(*) FROM store_reviews WHERE app_id = ?1) WHERE id = ?1`).bind(appId).run();
}

function checkApp(b, uid, existing) {
  const name = txt(b.p_name, 200).trim();
  if (name.length < 1 || name.length > 60) throw new Err('bad name');
  const apk = String(b.p_apk || '');
  if (!ownsPath(apk, uid)) throw new Err('bad file');
  const logo = String(b.p_logo || '');
  if (logo && !ownsPath(logo, uid)) throw new Err('bad file');
  if (!logo && !(existing && existing.logo_path)) throw new Err('Add an app icon. It is required.');
  const shots = Array.isArray(b.p_shots) ? b.p_shots.map(String) : [];
  if (shots.length < 1 && !(existing && safeJson(existing.shots).length)) throw new Err('Add at least one screenshot. It is required.');
  if (shots.length > 4) throw new Err('Up to 4 screenshots');
  if (shots.some((s) => !ownsPath(s, uid))) throw new Err('bad file');
  const size = num(b.p_size);
  if (size > MAX_APK) throw new Err('That APK is over 50 MB.');
  return { name, apk, logo, shots, size };
}

// ---------------------------------------------------------------- GitHub file links + Telegram "new app" message
function fileLink(env, p) {
  const repo = env.GITHUB_REPO || '';
  if (String(p).startsWith('g/') && repo) { const x = p.slice(2).split('/'); if (x.length >= 3) return `https://github.com/${repo}/releases/download/st-${x[0].slice(0, 12)}-${x[1]}/${x.slice(2).join('/')}`; }
  return '';
}
async function notifyNewApp(env, origin, a) {
  if (!env.TELEGRAM_BOT_TOKEN || !env.TELEGRAM_CHAT_ID) return;
  const mb = (n) => (n >= 1048576 ? `${(n / 1048576).toFixed(1)} MB` : `${Math.ceil(n / 1024)} KB`);
  const text = ['\u{1F4E6} New app to review', '', `${a.name} \u00B7 ${a.cat}`, `${mb(a.size)}${a.version ? ` \u00B7 v${a.version}` : ''}${a.pkg ? ` \u00B7 ${a.pkg}` : ''}`, a.about ? `\n${String(a.about).slice(0, 500)}` : ''].join('\n');
  const rows = [[{ text: '\u2705 Open admin to approve', url: `${origin}/admin` }]];
  const dl = fileLink(env, a.apk);
  if (dl) rows.push([{ text: '\u2B07 Download to test', url: dl }]);
  await fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/sendMessage`, {
    method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ chat_id: env.TELEGRAM_CHAT_ID, text, reply_markup: { inline_keyboard: rows } }),
  }).catch(() => {});
}

// ---------------------------------------------------------------- the functions (same names the app already calls)
const RPC = {
  async store_list(b, u, db) {
    const q = txt(b.p_q, 100).trim();
    const r = q
      ? await db.prepare(`SELECT ${COLS} FROM store_apps WHERE status='approved' AND name LIKE ? ESCAPE '\\' ORDER BY downloads DESC, created_at DESC LIMIT 100`).bind(likeEsc(q)).all()
      : await db.prepare(`SELECT ${COLS} FROM store_apps WHERE status='approved' ORDER BY downloads DESC, created_at DESC LIMIT 100`).all();
    return (r.results || []).map(appOut);
  },
  async store_mine(b, u, db) {
    const w = who(b, u);
    if (!w) return [];
    const r = await db.prepare(`SELECT ${COLS} FROM store_apps WHERE owner = ? ORDER BY created_at DESC`).bind(w).all();
    return (r.results || []).map(appOut);
  },
  async store_publish(b, u, db, x) {
    if (!u) throw new Err('Sign in to publish an app');
    const a = checkApp(b, u.uid, null);
    const c = await db.prepare('SELECT count(*) AS n FROM store_apps WHERE owner = ?').bind(u.uid).first();
    if ((c?.n || 0) >= MAX_APPS_PER_USER) throw new Err(`You can publish ${MAX_APPS_PER_USER} apps. Delete one to add another.`);
    const id = crypto.randomUUID();
    await db.prepare(`INSERT INTO store_apps (id, owner, name, about, cat, pkg, version, version_code, size_bytes, apk_path, logo_path, shots, created_at)
      VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)`)
      .bind(id, u.uid, a.name, txt(b.p_about, 1000), txt(b.p_cat || 'Other', 20), txt(b.p_pkg, 150), txt(b.p_version, 40), num(b.p_vcode), a.size, a.apk, a.logo, JSON.stringify(a.shots), now()).run();
    if (x && x.ctx) x.ctx.waitUntil(notifyNewApp(x.env, x.origin, { name: a.name, cat: txt(b.p_cat || 'Other', 20), size: a.size, version: txt(b.p_version, 40), pkg: txt(b.p_pkg, 150), about: txt(b.p_about, 1000), apk: a.apk }));
    return id;
  },
  async store_update(b, u, db) {
    if (!u) throw new Err('Sign in to update your app');
    const r = await db.prepare('SELECT * FROM store_apps WHERE id = ? AND owner = ?').bind(String(b.p_id || ''), u.uid).first();
    if (!r) throw new Err('That app is not yours');
    const a = checkApp(b, u.uid, r);
    const pkg = txt(b.p_pkg, 150), vc = num(b.p_vcode);
    if (r.pkg && pkg && pkg !== r.pkg) throw new Err(`This APK is a different app (${pkg}). An update must keep the package name ${r.pkg}.`);
    if (vc > 0 && r.version_code > 0 && vc <= r.version_code) throw new Err(`The new versionCode (${vc}) must be higher than the current one (${r.version_code}).`);
    await db.prepare(`UPDATE store_apps SET name=?, about=?, cat=?, pkg=?, version=?, version_code=?, size_bytes=?, apk_path=?, logo_path=?, shots=?,
        status = CASE WHEN status='rejected' THEN 'pending' ELSE status END, updated_at=? WHERE id=?`)
      .bind(a.name, txt(b.p_about, 1000), txt(b.p_cat || 'Other', 20), pkg || r.pkg, txt(b.p_version, 40), vc > 0 ? vc : r.version_code, a.size, a.apk,
        a.logo || r.logo_path, a.shots.length ? JSON.stringify(a.shots) : r.shots, now(), r.id).run();
    return null;
  },
  async store_delete(b, u, db) {
    const w = who(b, u);
    if (!w) return null;
    const id = String(b.p_id || '');
    await db.batch([
      db.prepare('DELETE FROM store_reviews WHERE app_id IN (SELECT id FROM store_apps WHERE id = ? AND owner = ?)').bind(id, w),
      db.prepare('DELETE FROM store_apps WHERE id = ? AND owner = ?').bind(id, w),
    ]);
    return null;
  },
  async store_claim(b, u, db) {
    const old = String(b.p_owner || '');
    if (!u || old.length !== 32) return null;
    await db.batch([
      db.prepare('UPDATE store_apps SET owner = ? WHERE owner = ?').bind(u.uid, old),
      db.prepare('UPDATE OR IGNORE store_reviews SET owner = ? WHERE owner = ?').bind(u.uid, old),
    ]);
    return null;
  },
  async store_hit(b, u, db) {
    await db.prepare("UPDATE store_apps SET downloads = downloads + 1 WHERE id = ? AND status = 'approved'").bind(String(b.p_id || '')).run();
    return null;
  },
  async store_reviews_list(b, u, db) {
    const w = who(b, u) || '';
    const r = await db.prepare(`SELECT r.id, r.name, r.stars, r.body, r.created_at, r.reply, r.reply_at, (r.owner = ?2) AS mine,
        CASE WHEN p.avatar_b64 IS NOT NULL THEN 'a/' || r.owner || '/' || p.avatar_ts ELSE '' END AS avatar
      FROM store_reviews r LEFT JOIN store_profiles p ON p.owner = r.owner
      WHERE r.app_id = ?1 ORDER BY mine DESC, r.created_at DESC LIMIT 100`).bind(String(b.p_app || ''), w).all();
    return (r.results || []).map((x) => ({ ...x, mine: !!x.mine }));
  },
  async store_review_save(b, u, db) {
    const w = who(b, u);
    if (!w) throw new Err('bad owner');
    const stars = Math.floor(Number(b.p_stars));
    if (!(stars >= 1 && stars <= 5)) throw new Err('Pick 1 to 5 stars');
    const appId = String(b.p_app || '');
    const a = await db.prepare("SELECT owner FROM store_apps WHERE id = ? AND status = 'approved'").bind(appId).first();
    if (!a) throw new Err('That app is not in the Store');
    if (a.owner === w) throw new Err('You can\u2019t review your own app');
    const name = txt(String(b.p_name || '').trim() || 'WZH user', 40);
    await db.prepare(`INSERT INTO store_reviews (id, app_id, owner, name, stars, body, created_at) VALUES (?,?,?,?,?,?,?)
      ON CONFLICT (app_id, owner) DO UPDATE SET stars = excluded.stars, body = excluded.body, name = excluded.name`)
      .bind(crypto.randomUUID(), appId, w, name, stars, txt(String(b.p_body || '').trim(), 500), now()).run();
    await ratingRefresh(db, appId);
    return null;
  },
  async store_review_delete(b, u, db) {
    const w = who(b, u);
    if (!w) return null;
    const appId = String(b.p_app || '');
    await db.prepare('DELETE FROM store_reviews WHERE app_id = ? AND owner = ?').bind(appId, w).run();
    await ratingRefresh(db, appId);
    return null;
  },
  async store_review_reply(b, u, db) {
    const w = who(b, u);
    if (!w) throw new Err('bad owner');
    const id = String(b.p_review || '');
    const ok = await db.prepare('SELECT r.id FROM store_reviews r JOIN store_apps a ON a.id = r.app_id WHERE r.id = ? AND a.owner = ?').bind(id, w).first();
    if (!ok) throw new Err('You can only reply to reviews of your own apps');
    const body = txt(String(b.p_body || '').trim(), 500);
    await db.prepare('UPDATE store_reviews SET reply = ?, reply_at = ? WHERE id = ?').bind(body || null, body ? now() : null, id).run();
    return null;
  },
  async store_profile_get(b, u, db) {
    const w = who(b, u);
    if (!w) return '';
    const r = await db.prepare('SELECT avatar_ts FROM store_profiles WHERE owner = ? AND avatar_b64 IS NOT NULL').bind(w).first();
    return r ? `a/${w}/${r.avatar_ts}` : '';
  },
  async store_profile_save(b, u, db) {
    const w = who(b, u);
    if (!w) throw new Err('bad owner');
    if (String(b.p_avatar || '') === '') await db.prepare('UPDATE store_profiles SET avatar_b64 = NULL, avatar_ts = NULL, updated_at = ? WHERE owner = ?').bind(now(), w).run();
    return null;
  },
};

// ---------------------------------------------------------------- profile photo (kept in the database as a small picture)
async function putAvatar(env, req, db) {
  const u = await readToken(env, req);
  if (!u) throw new Err('Sign in first', 401);
  const buf = await req.arrayBuffer();
  if (buf.byteLength < 100 || buf.byteLength > MAX_AVATAR) throw new Err('That picture is too big.');
  let s = '';
  const bytes = new Uint8Array(buf);
  for (let i = 0; i < bytes.length; i += 8192) s += String.fromCharCode(...bytes.subarray(i, i + 8192));
  const ts = Date.now();
  await db.prepare(`INSERT INTO store_profiles (owner, avatar_ts, avatar_b64, updated_at) VALUES (?,?,?,?)
    ON CONFLICT (owner) DO UPDATE SET avatar_ts = excluded.avatar_ts, avatar_b64 = excluded.avatar_b64, updated_at = excluded.updated_at`).bind(u.uid, ts, btoa(s), now()).run();
  return json({ path: `a/${u.uid}/${ts}` });
}
async function getAvatar(db, owner) {
  const r = await db.prepare('SELECT avatar_b64 FROM store_profiles WHERE owner = ? AND avatar_b64 IS NOT NULL').bind(owner).first();
  if (!r) return new Response('not found', { status: 404 });
  const s = atob(r.avatar_b64), u = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) u[i] = s.charCodeAt(i);
  return new Response(u, { headers: { 'content-type': 'image/png', 'cache-control': 'public, max-age=31536000, immutable' } });
}

// ---------------------------------------------------------------- one signing key per account (so a new phone gets the same key back)
async function signingKey(env, req, db) {
  const u = await readToken(env, req);
  if (!u) throw new Err('Sign in first', 401);
  if (req.method === 'GET') {
    const r = await db.prepare('SELECT key_b64, cert_b64 FROM signing_keys WHERE uid = ?').bind(u.uid).first();
    return r ? json(r) : json({ message: 'none' }, 404);
  }
  if (req.method === 'DELETE') {
    await db.prepare('DELETE FROM signing_keys WHERE uid = ?').bind(u.uid).run();
    return json(null);
  }
  const b = await req.json().catch(() => ({}));
  const k = String(b.key_b64 || ''), c = String(b.cert_b64 || '');
  if (!k || !c || k.length > 30000 || c.length > 30000 || !/^[A-Za-z0-9+/=]+$/.test(k) || !/^[A-Za-z0-9+/=]+$/.test(c)) throw new Err('bad key');
  await db.prepare(`INSERT INTO signing_keys (uid, key_b64, cert_b64, updated_at) VALUES (?,?,?,?)
    ON CONFLICT (uid) DO UPDATE SET key_b64 = excluded.key_b64, cert_b64 = excluded.cert_b64, updated_at = excluded.updated_at`).bind(u.uid, k, c, now()).run();
  return json(null);
}

// ---------------------------------------------------------------- admin: approve / reject apps
const same = (a, b) => { if (a.length !== b.length) return false; let d = 0; for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i); return d === 0; };
async function adminApi(env, req, db) {
  const key = req.headers.get('x-admin-key') || '';
  if (!env.ADMIN_KEY || !same(key, env.ADMIN_KEY)) throw new Err('Wrong admin key', 401);
  const b = await req.json().catch(() => ({}));
  if (b.op === 'set') {
    if (!['pending', 'approved', 'rejected'].includes(b.status)) throw new Err('bad status');
    await db.prepare('UPDATE store_apps SET status = ? WHERE id = ?').bind(b.status, String(b.id)).run();
    return json({ ok: true });
  }
  if (b.op === 'delete') {
    await db.batch([db.prepare('DELETE FROM store_reviews WHERE app_id = ?').bind(String(b.id)), db.prepare('DELETE FROM store_apps WHERE id = ?').bind(String(b.id))]);
    return json({ ok: true });
  }
  const st = ['pending', 'approved', 'rejected'].includes(b.status) ? b.status : 'pending';
  const r = await db.prepare(`SELECT ${COLS}, owner FROM store_apps WHERE status = ? ORDER BY created_at DESC LIMIT 100`).bind(st).all();
  const link = (p) => fileLink(env, p);
  return json((r.results || []).map((a) => ({ ...appOut(a), apk_url: link(a.apk_path), logo_url: link(a.logo_path) })));
}
const ADMIN_HTML = `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Store admin</title>
<style>body{margin:0;background:#111;color:#e7eaef;font:15px system-ui,sans-serif;padding:16px}input,button{font:inherit;border-radius:12px;border:1px solid #2c2c2e;background:#1c1c1e;color:#e7eaef;padding:10px 14px}
button{cursor:pointer}.p{background:#5ba8ee;color:#0a1f3a;border:0;font-weight:600}.r{border-color:#a33}.c{background:#1c1c1e;border:1px solid #2c2c2e;border-radius:18px;padding:14px;margin:12px 0}
.m{color:#8f8f94;font-size:13px;margin:4px 0}img{width:56px;height:56px;border-radius:12px;object-fit:cover;float:left;margin-right:12px;background:#222}a{color:#5ba8ee}.row{display:flex;gap:8px;flex-wrap:wrap;margin-top:10px;clear:both}</style></head>
<body><h2 style="margin:0 0 12px">Store admin</h2><div class="row" style="margin:0 0 12px"><input id="k" type="password" placeholder="Admin key" style="flex:1;min-width:0"><button class="p" id="go">Open</button></div>
<div class="row" style="margin:0 0 4px"><button data-s="pending">Pending</button><button data-s="approved">Approved</button><button data-s="rejected">Rejected</button></div><div id="out"></div>
<script>
const $=s=>document.querySelector(s);let st='pending';$('#k').value=sessionStorage.getItem('k')||'';
async function api(b){const r=await fetch('/admin/api',{method:'POST',headers:{'x-admin-key':$('#k').value,'content-type':'application/json'},body:JSON.stringify(b)});const j=await r.json();if(!r.ok)throw new Error(j.message||'Error');return j}
function el(t,c,x){const e=document.createElement(t);if(c)e.className=c;if(x!=null)e.textContent=x;return e}
async function load(){const o=$('#out');o.textContent='Loading...';try{sessionStorage.setItem('k',$('#k').value);const l=await api({op:'list',status:st});o.textContent='';if(!l.length)o.append(el('p','m','Nothing here.'));
for(const a of l){const c=el('div','c');if(a.logo_url){const i=el('img');i.src=a.logo_url;c.append(i)}c.append(el('b','',a.name+'  '+(a.version||'')),el('div','m',a.pkg+' - '+(a.size_bytes/1048576).toFixed(1)+' MB - '+a.cat),el('div','m',a.about.slice(0,200)));
if(a.apk_url){const l=el('a','', 'Download APK');l.href=a.apk_url;c.append(l)}
const row=el('div','row');for(const [t,s,k] of [['Approve','approved','p'],['Reject','rejected','r'],['Back to pending','pending','']]){if(s===st)continue;const b=el('button',k,t);b.onclick=async()=>{await api({op:'set',id:a.id,status:s});load()};row.append(b)}
const d=el('button','r','Delete');d.onclick=async()=>{if(confirm('Delete this app?')){await api({op:'delete',id:a.id});load()}};row.append(d);c.append(row);o.append(c)}}catch(e){o.textContent=e.message}}
$('#go').onclick=load;document.querySelectorAll('[data-s]').forEach(b=>b.onclick=()=>{st=b.dataset.s;load()});
</script></body></html>`;

// ---------------------------------------------------------------- router
export default {
  async fetch(req, env, ctx) {
    const url = new URL(req.url), p = url.pathname, db = env.DB;
    try {
      if (!db) throw new Err('The database is not connected to this Worker (add the D1 binding named DB).', 500);
      if (req.method === 'GET' && (p === '/' || p === '')) return new Response('WZH Store Worker is running.');
      if (req.method === 'GET' && p === '/admin') return new Response(ADMIN_HTML, { headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' } });
      if (req.method === 'POST' && p === '/admin/api') return await adminApi(env, req, db);
      if (req.method === 'GET' && p.startsWith('/avatar/')) {
        const owner = decodeURIComponent(p.split('/')[2] || '');
        return await getAvatar(db, owner);
      }
      if (p === '/signing-key' && ['GET', 'PUT', 'DELETE'].includes(req.method)) return await signingKey(env, req, db);
      if (req.method === 'PUT' && p === '/avatar') return await putAvatar(env, req, db);
      if (req.method === 'POST' && p === '/auth/google') { const b = await req.json().catch(() => ({})); return json(await googleSignIn(env, db, b.id_token)); }
      if (req.method === 'POST' && p === '/auth/refresh') {
        const b = await req.json().catch(() => ({}));
        const u = await verifyToken(env, String(b.refresh_token || ''));
        if (!u) throw new Err('Sign in again', 401);
        return json(await sessionJson(env, u.uid, u.email));
      }
      if (req.method === 'POST' && p.startsWith('/rpc/')) {
        const fn = p.slice(5);
        const h = Object.prototype.hasOwnProperty.call(RPC, fn) ? RPC[fn] : null;
        if (!h) throw new Err('Unknown call', 404);
        const b = await req.json().catch(() => ({}));
        const u = await readToken(env, req);
        const out = await h(b, u, db, { env, ctx, origin: url.origin });
        return json(out === undefined ? null : out);
      }
      return new Response('not found', { status: 404 });
    } catch (e) {
      if (e instanceof Err) return json({ message: e.message }, e.status);
      console.log('store worker error', e && e.stack || e);
      return json({ message: 'The Store is unavailable right now. Please try again in a little while.' }, 500);
    }
  },
};
