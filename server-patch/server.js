const express = require('express');
const { execFile, spawn } = require('child_process');
const https = require('https');
const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');
const app = express();
const PORT = process.env.PORT || 3847;

app.use(express.json({ limit: '100mb' }));
app.use(express.urlencoded({ extended: true, limit: '100mb' }));

app.use((req, res, next) => {
  res.header('Access-Control-Allow-Origin', '*');
  res.header('Access-Control-Allow-Methods', 'GET, POST, PUT, DELETE, OPTIONS');
  res.header('Access-Control-Allow-Headers', 'Content-Type, Range, ngrok-skip-browser-warning');
  if (req.method === 'OPTIONS') return res.sendStatus(200);
  next();
});

// Config
const LASTFM_API_KEY = process.env.LASTFM_API_KEY || 'b450a276b7e1e4c5de6e8c1b9a0f8e3d';
const MUBERT_CUSTOMER_ID = process.env.MUBERT_CUSTOMER_ID || '';
const MUBERT_ACCESS_TOKEN = process.env.MUBERT_ACCESS_TOKEN || '';

// URL cache — videoId -> { url, expires }
const urlCache = new Map();
const URL_CACHE_TTL = 10 * 60 * 1000; // 10 minutes

function getCachedUrl(videoId) {
  const entry = urlCache.get(videoId);
  if (entry && Date.now() < entry.expires) return entry.url;
  urlCache.delete(videoId);
  return null;
}

function setCachedUrl(videoId, url) {
  urlCache.set(videoId, { url, expires: Date.now() + URL_CACHE_TTL });
  // Evict old entries periodically
  if (urlCache.size > 200) {
    const now = Date.now();
    for (const [k, v] of urlCache) { if (now >= v.expires) urlCache.delete(k); }
  }
}

// Fast yt-dlp
// yt-dlp lives in ./bin — the system copy at /usr/local/bin got corrupted once
const YTDLP_FAST = process.env.YTDLP_PATH || path.join(__dirname, 'bin', 'yt-dlp');
const FAST_ARGS = ['--no-check-certificates', '--no-warnings'];

function ytdlp(args) {
  return new Promise((resolve, reject) => {
    execFile(YTDLP_FAST, args, { timeout: 25000 }, (err, stdout, stderr) => {
      if (err) return reject(new Error(stderr || err.message));
      resolve(stdout.trim());
    });
  });
}

function httpGet(url, headers = {}) {
  return new Promise((resolve, reject) => {
    const proto = url.startsWith('https') ? https : http;
    const req = proto.get(url, { headers }, (res) => {
      let data = '';
      res.on('data', chunk => data += chunk);
      res.on('end', () => {
        if (res.statusCode >= 400) return reject(new Error(`HTTP ${res.statusCode}: ${data.substring(0, 200)}`));
        try { resolve(JSON.parse(data)); } catch { resolve(data); }
      });
    });
    req.on('error', reject);
    req.setTimeout(15000, () => { req.destroy(); reject(new Error('Request timeout')); });
  });
}

function httpPost(url, body, headers = {}) {
  return new Promise((resolve, reject) => {
    const proto = url.startsWith('https') ? https : http;
    const postData = JSON.stringify(body);
    const req = proto.request(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(postData), ...headers },
    }, (res) => {
      let data = '';
      res.on('data', chunk => data += chunk);
      res.on('end', () => {
        if (res.statusCode >= 400) return reject(new Error(`HTTP ${res.statusCode}: ${data.substring(0, 500)}`));
        try { resolve(JSON.parse(data)); } catch { resolve(data); }
      });
    });
    req.on('error', reject);
    req.setTimeout(30000, () => { req.destroy(); reject(new Error('Request timeout')); });
    req.write(postData);
    req.end();
  });
}

// ==================== APP UPDATES ====================

const APK_DIR = path.join(__dirname, 'apks');

function readVersionManifest() {
  try {
    return JSON.parse(fs.readFileSync(path.join(APK_DIR, 'version.json'), 'utf8'));
  } catch (_) {
    return null;
  }
}

app.get('/appversion', (req, res) => {
  const v = readVersionManifest();
  if (!v) return res.status(404).json({ error: 'No builds hosted' });
  res.json(v);
});

app.get('/apk/latest', (req, res) => {
  const v = readVersionManifest();
  if (!v || !v.fileName) return res.status(404).json({ error: 'No builds hosted' });
  const apkPath = path.join(APK_DIR, path.basename(v.fileName));
  if (!fs.existsSync(apkPath)) return res.status(404).json({ error: 'APK missing' });
  res.download(apkPath);
});

// ==================== USER CLOUD SYNC ====================
// Each install gets an anonymous device id; favorites + play history live
// here so they survive reinstalls and follow users across devices.

const SYNC_DIR = path.join(__dirname, 'sync');
const DEVICE_ID_RE = /^[A-Za-z0-9_-]{8,64}$/;
const SYNC_FAV_LIMIT = 500;

function syncPath(deviceId) {
  return path.join(SYNC_DIR, `${deviceId}.json`);
}

app.get('/sync/:deviceId', (req, res) => {
  const id = req.params.deviceId;
  if (!DEVICE_ID_RE.test(id)) return res.status(400).json({ error: 'Bad device id' });
  try {
    const doc = JSON.parse(fs.readFileSync(syncPath(id), 'utf8'));
    res.json(doc);
  } catch (_) {
    // No cloud state yet — empty payload, not an error
    res.json({ deviceId: id, updatedAt: null, favorites: [], history: '' });
  }
});

app.post('/sync/:deviceId', (req, res) => {
  const id = req.params.deviceId;
  if (!DEVICE_ID_RE.test(id)) return res.status(400).json({ error: 'Bad device id' });
  const doc = {
    deviceId: id,
    updatedAt: Date.now(),
    favorites: Array.isArray(req.body.favorites) ? req.body.favorites.slice(0, SYNC_FAV_LIMIT) : [],
    history: typeof req.body.history === 'string' ? req.body.history.slice(0, 100000) : '',
    playlists: Array.isArray(req.body.playlists) ? req.body.playlists.slice(0, 100).map(pl => ({
      id: String(pl && pl.id || '').slice(0, 40),
      name: String(pl && pl.name || '').slice(0, 80),
      updatedAt: Number(pl && pl.updatedAt) || 0,
      songs: Array.isArray(pl.songs) ? pl.songs.slice(0, 300) : []
    })) : []
  };
  try {
    fs.mkdirSync(SYNC_DIR, { recursive: true });
    const tmp = path.join(SYNC_DIR, `.${id}.tmp`);
    fs.writeFileSync(tmp, JSON.stringify(doc));
    fs.renameSync(tmp, syncPath(id)); // atomic swap, no torn files
    res.json({ ok: true, updatedAt: doc.updatedAt });
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// ==================== AI ASSISTANT PROXY (DeepSearch on workstation) ====================
// Forwards website/app chat traffic to the GPU box over LAN relay.
// Public entry used by ybdrepairs.pages.dev -> ngrok -> here -> :8090 tunnel.

const AI_GPU = 'http://192.168.0.148:8088';   // primary: DeepSearch on GPU workstation
const AI_LOCAL = 'http://127.0.0.1:11434';    // fallback: local Ollama (llama3.2)
let AI_KEY = '';
try { AI_KEY = fs.readFileSync(path.join(__dirname, '.ai-secret'), 'utf8').trim(); } catch (_) {}

// Target pool with health monitoring + circuit breaker.
// 3 consecutive failures -> target marked down for 2 min, traffic shifts to the other one.
const aiTargets = [
  { name: 'gpu',   base: AI_GPU,   ok: true, downUntil: 0, fails: 0 },
  { name: 'local', base: AI_LOCAL, ok: true, downUntil: 0, fails: 0 },
];

function aiMark(t, good) {
  if (good) { t.fails = 0; t.ok = true; return; }
  if (++t.fails >= 3 && t.ok) {
    t.ok = false;
    t.downUntil = Date.now() + 120000;
    console.log(`[ai] ${t.name} marked DOWN for 2min after ${t.fails} failures`);
    setTimeout(() => { t.ok = true; console.log(`[ai] ${t.name} re-probing`); }, 121000);
  }
}

async function aiHealthCheck(t) {
  try {
    const url = t.name === 'gpu' ? `${t.base}/health` : `${t.base}/api/tags`;
    const headers = {};
    if (t.name === 'gpu' && AI_KEY) headers['X-AI-Key'] = AI_KEY;
    const r = await fetch(url, { signal: AbortSignal.timeout(4000), headers });
    aiMark(t, r.ok);
  } catch (_) {
    aiMark(t, false);
  }
}
setInterval(() => { aiTargets.forEach(aiHealthCheck); }, 30000);
aiTargets.forEach(aiHealthCheck);

function aiCors(req, res, next) {
  res.header('Access-Control-Allow-Origin', '*');
  res.header('Access-Control-Allow-Methods', 'POST, OPTIONS');
  res.header('Access-Control-Allow-Headers', 'Content-Type, ngrok-skip-browser-warning');
  if (req.method === 'OPTIONS') return res.sendStatus(204);
  next();
}

const aiRate = new Map();
function aiRateLimit(req, res, next) {
  const ip = req.ip || req.socket.remoteAddress || '?';
  const now = Date.now();
  const win = aiRate.get(ip)?.window === Math.floor(now / 60000)
    ? aiRate.get(ip)
    : { window: Math.floor(now / 60000), n: 0 };
  win.n++;
  aiRate.set(ip, win);
  if (aiRate.size > 5000) aiRate.clear();
  if (win.n > 12) return res.status(429).json({ error: 'Too many requests — try again shortly' });
  next();
}

// Emergency DJ: GPU box offline -> keyword YouTube search using local yt-dlp.
function emergencyMusicPick(question) {
  const STOP = /\b(play|me|some|song|songs|music|please|dj|give|find|put|on|a|an|the|for|about|like|want|i|to|of|and)\b/gi;
  const q = (question || '').replace(STOP, ' ').replace(/[?!.]+/g, ' ').replace(/\s+/g, ' ').trim() || 'trending music';
  return new Promise(resolve => {
    ytdlp([`ytsearch6:${q}`, '--dump-json', '--flat-playlist', ...FAST_ARGS])
      .then(raw => {
        const tracks = raw.split('\n').filter(Boolean).map(line => {
          try {
            const d = JSON.parse(line);
            if (!d.id || !d.title) return null;
            return { videoId: d.id, title: d.title, artist: d.artist || d.uploader || '', thumbnail: d.thumbnail || `https://i.ytimg.com/vi/${d.id}/hqdefault.jpg`, duration_s: Math.round(d.duration || 0) };
          } catch { return null; }
        }).filter(Boolean).slice(0, 5);
        resolve({ answer: tracks.length ? `GPU DJ is offline — quick keyword pick for "${q}":` : 'The AI brain is offline right now — try the DJ again once it\'s back.', tracks });
      })
      .catch(() => resolve({ answer: 'The AI brain (GPU box) is offline right now — try the DJ again once it\'s back.', tracks: [] }));
  });
}

// Emergency Made-For-You: GPU box offline -> mine the device's synced
// favorites/history for artists and build a varied YouTube mix locally.
function emergencyRecommend(deviceId, limit) {
  const want = Math.max(1, Math.min(12, limit || 8));
  const favArtists = [], favTitles = [];
  const idOk = typeof deviceId === 'string' && DEVICE_ID_RE.test(deviceId);
  if (idOk) {
    try {
      const doc = JSON.parse(fs.readFileSync(syncPath(deviceId), 'utf8'));
      (Array.isArray(doc.favorites) ? doc.favorites : []).forEach(f => {
        if (!f) return;
        if (f.artist) favArtists.push(String(f.artist));
        if (f.title) favTitles.push(String(f.title));
      });
      // History is NOT json — the app stores "id:::title:::artist:::art:::videoId|||..."
      // (newest first), see SyncManager.kt in the Android app.
      const h = typeof doc.history === 'string' ? doc.history : '';
      h.split('|||').filter(Boolean).forEach(entry => {
        const parts = entry.split(':::');
        if (parts.length >= 3) {
          if (parts[2]) favArtists.push(parts[2]);
          if (parts[1]) favTitles.push(parts[1]);
        }
      });
    } catch (_) {}
  }

  // Rank artists by frequency (split collabs), then build queries.
  const count = {};
  favArtists.forEach(a => String(a).split(/,|&|\bx\b|feat\.?|ft\.?/i).forEach(part => {
    const p = part.trim();
    if (p.length > 2 && p.length < 40) {
      const k = p.toLowerCase();
      count[k] = count[k] || { n: 0, name: p };
      count[k].n++;
    }
  }));
  const seeds = Object.values(count).sort((a, b) => b.n - a.n).map(c => c.name)
    .slice(0, Math.max(3, want - 2));
  favTitles.slice(0, 2).forEach(t => seeds.push(t));
  if (!seeds.length) seeds.push('top hits this week', 'trending music 2026');

  return (async () => {
    const tracks = [], seen = new Set();
    for (const seed of seeds.slice(0, 6)) {
      if (tracks.length >= want) break;
      try {
        const raw = await ytdlp([`ytsearch3:${seed} songs`, '--dump-json', '--flat-playlist', ...FAST_ARGS]);
        for (const line of raw.split('\n').filter(Boolean)) {
          try {
            const d = JSON.parse(line);
            if (!d.id || !d.title || seen.has(d.id)) continue;
            seen.add(d.id);
            tracks.push({
              videoId: d.id, title: d.title,
              artist: d.artist || d.uploader || '',
              thumbnail: d.thumbnail || `https://i.ytimg.com/vi/${d.id}/hqdefault.jpg`,
              duration_s: Math.round(d.duration || 0),
              reason: seed.includes(' ') && /hits|trending/i.test(seed) ? 'Popular right now' : `Because you like ${seed}`,
            });
            break; // one track per seed keeps the mix varied
          } catch (_) {}
        }
      } catch (_) {}
    }
    return {
      answer: tracks.length
        ? (favArtists.length
          ? 'GPU DJ is offline — picked these from what you listen to:'
          : 'GPU DJ is offline — here\'s what\'s hot right now (play a few songs and I\'ll learn your taste):')
        : 'The AI brain is offline right now — try again shortly.',
      tracks,
    };
  })();
}

async function aiForward(path, req, res) {
  const body = JSON.stringify(req.body || {});
  const question = (req.body && (req.body.question || req.body.message || req.body.q)) || 'hello';
  for (const t of aiTargets) {
    if (!t.ok || Date.now() < t.downUntil) continue;
    try {
      // Local Ollama can only answer plain-text chat; music/shop flows need the GPU box.
      // Degraded mode: GPU box down. Music-ask -> keyword picks; recommend -> taste mix; others -> notice.
      if (t.name === 'local' && path !== '/ask') {
        if (path === '/music-ask') {
          const em = await emergencyMusicPick(question);
          res.status(200).type('application/json').send(JSON.stringify(em));
          return;
        }
        if (path === '/recommend') {
          const er = await emergencyRecommend(req.body && req.body.deviceId, req.body && req.body.limit);
          res.status(200).type('application/json').send(JSON.stringify(er));
          return;
        }
        res.status(200).type('application/json').send(JSON.stringify({
          answer: 'The AI brain (GPU box) is offline right now — ask me anything else, or try again once it\'s back.',
        }));
        return;
      }
      let url = `${t.base}${path}`;
      let payload = body;
      if (t.name === 'local') {
        url = `${t.base}/api/generate`;
        payload = JSON.stringify({ model: 'llama3.2:1b', prompt: question, stream: false });
      }
      const headers = { 'Content-Type': 'application/json' };
      if (t.name === 'gpu' && AI_KEY) headers['X-AI-Key'] = AI_KEY;
      const r = await fetch(url, {
        method: 'POST',
        headers,
        body: payload,
        signal: AbortSignal.timeout(t.name === 'gpu' ? 180000 : 90000),
      });
      if (!r.ok) { aiMark(t, r.status >= 500); throw new Error(`status ${r.status}`); }
      let data = await r.text();
      if (t.name === 'local') {
        try { data = JSON.stringify({ answer: JSON.parse(data).response || '' }); } catch (_) {}
      }
      aiMark(t, true);
      res.status(r.status).type('application/json').send(data);
      return;
    } catch (e) {
      aiMark(t, false); // network error/timeout -> count failure, try next target
    }
  }
  res.status(502).json({ error: 'AI service unavailable right now' });
}

app.post('/ai/shop-ask', aiCors, aiRateLimit, (req, res) => aiForward('/shop-ask', req, res));
app.post('/ai/ask', aiCors, aiRateLimit, (req, res) => aiForward('/ask', req, res));
app.post('/ai/music-ask', aiCors, aiRateLimit, (req, res) => aiForward('/music-ask', req, res));
app.post('/ai/recommend', aiCors, aiRateLimit, (req, res) => aiForward('/recommend', req, res));

// ==================== YOUTUBE EXTRACTION ====================

const SEARCH_TTL = 30 * 60 * 1000;
const searchCache = new Map();
function getCachedSearch(q) {
  const e = searchCache.get(q);
  if (e && Date.now() - e.t < SEARCH_TTL) return e.v;
  if (e) searchCache.delete(q);
  return null;
}
function setCachedSearch(q, v) {
  if (searchCache.size > 200) searchCache.delete(searchCache.keys().next().value);
  searchCache.set(q, { t: Date.now(), v });
}

app.get('/search', async (req, res) => {
  try {
    const q = req.query.q;
    if (!q) return res.status(400).json({ error: 'Missing ?q=' });
    const key = String(q).toLowerCase().trim();
    const cachedSongs = getCachedSearch(key);
    if (cachedSongs) return res.json({ songs: cachedSongs });
    const raw = await ytdlp([`ytsearch15:${q}`, '--dump-json', '--flat-playlist', ...FAST_ARGS]);
    const songs = raw.split('\n').filter(Boolean).map(line => {
      try {
        const d = JSON.parse(line);
        return {
          id: d.id, title: d.title || '', artist: d.artist || d.uploader || '',
          duration: d.duration || 0,
          thumbnail: d.thumbnail || `https://i.ytimg.com/vi/${d.id}/hqdefault.jpg`,
        };
      } catch { return null; }
    }).filter(Boolean);
    if (songs.length) setCachedSearch(key, songs);
    res.json({ songs });
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/stream', async (req, res) => {
  try {
    const id = req.query.id;
    if (!id) return res.status(400).json({ error: 'Missing ?id=' });

    // Check cache first
    const cached = getCachedUrl(id);
    if (cached) {
      return res.json({
        id, title: '', artist: '', audioUrl: cached, duration: 0,
        thumbnail: `https://i.ytimg.com/vi/${id}/hqdefault.jpg`,
      });
    }

    const url = id.startsWith('http') ? id : `https://www.youtube.com/watch?v=${id}`;
    const raw = await ytdlp([url, '-f', 'bestaudio/best', '--get-url', ...FAST_ARGS, '--no-playlist']);
    const audioUrl = raw.split('\n')[0];
    setCachedUrl(id, audioUrl);
    res.json({
      id, title: '', artist: '', audioUrl, duration: 0,
      thumbnail: `https://i.ytimg.com/vi/${id}/hqdefault.jpg`,
    });
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/proxy', async (req, res) => {
  try {
    const id = req.query.id;
    if (!id) return res.status(400).json({ error: 'Missing ?id=' });

    // Check cache first — if cached, redirect to direct URL
    const cached = getCachedUrl(id);
    if (cached) {
      res.writeHead(302, { Location: cached, 'Access-Control-Allow-Origin': '*' });
      return res.end();
    }

    const url = id.startsWith('http') ? id : `https://www.youtube.com/watch?v=${id}`;
    res.writeHead(200, {
      'Content-Type': 'audio/mpeg',
      'Accept-Ranges': 'bytes',
      'Access-Control-Allow-Origin': '*',
    });
    const proc = spawn(YTDLP_FAST, [
      url, '-f', 'bestaudio/best',
      '-o', '-', ...FAST_ARGS, '--no-playlist'
    ]);
    proc.stdout.pipe(res);
    proc.stderr.on('data', () => {});
    proc.on('error', () => { if (!res.writableEnded) res.end(); });
    proc.on('close', () => { if (!res.writableEnded) res.end(); });
    req.on('close', () => { try { proc.kill(); } catch(e) {} });
  } catch (e) { if (!res.headersSent) res.status(500).json({ error: e.message }); }
});

// ==================== LAST.FM ====================

const LASTFM_EMPTY = {
  artist: { artist: null },
  similar: { similarartists: { artist: [] } },
  toptracks: { toptracks: { track: [] } },
  tagartists: { topartists: { artist: [] } },
  tracksearch: { results: { trackmatches: { track: [] } } },
  chart: { artists: { artist: [] } },
};

app.get('/lastfm/artist', async (req, res) => {
  try {
    const artist = req.query.artist;
    if (!artist) return res.status(400).json({ error: 'Missing ?artist=' });
    if (!LASTFM_API_KEY) return res.json(LASTFM_EMPTY.artist);
    const data = await httpGet(`http://ws.audioscrobbler.com/2.0/?method=artist.getInfo&artist=${encodeURIComponent(artist)}&api_key=${LASTFM_API_KEY}&format=json&autocorrect=1`);
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/lastfm/similar', async (req, res) => {
  try {
    const artist = req.query.artist;
    const limit = req.query.limit || 10;
    if (!artist) return res.status(400).json({ error: 'Missing ?artist=' });
    const data = await httpGet(`http://ws.audioscrobbler.com/2.0/?method=artist.getSimilar&artist=${encodeURIComponent(artist)}&api_key=${LASTFM_API_KEY}&format=json&limit=${limit}&autocorrect=1`);
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/lastfm/toptracks', async (req, res) => {
  try {
    const artist = req.query.artist;
    const limit = req.query.limit || 10;
    if (!artist) return res.status(400).json({ error: 'Missing ?artist=' });
    const data = await httpGet(`http://ws.audioscrobbler.com/2.0/?method=artist.getTopTracks&artist=${encodeURIComponent(artist)}&api_key=${LASTFM_API_KEY}&format=json&limit=${limit}`);
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/lastfm/tagartists', async (req, res) => {
  try {
    const tag = req.query.tag;
    const limit = req.query.limit || 20;
    if (!tag) return res.status(400).json({ error: 'Missing ?tag=' });
    const data = await httpGet(`http://ws.audioscrobbler.com/2.0/?method=tag.getTopArtists&tag=${encodeURIComponent(tag)}&api_key=${LASTFM_API_KEY}&format=json&limit=${limit}`);
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/lastfm/tracksearch', async (req, res) => {
  try {
    const track = req.query.track;
    const artist = req.query.artist || '';
    const limit = req.query.limit || 20;
    if (!track) return res.status(400).json({ error: 'Missing ?track=' });
    const data = await httpGet(`http://ws.audioscrobbler.com/2.0/?method=track.search&track=${encodeURIComponent(track)}&artist=${encodeURIComponent(artist)}&api_key=${LASTFM_API_KEY}&format=json&limit=${limit}`);
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/lastfm/chart', async (req, res) => {
  try {
    const limit = req.query.limit || 50;
    const data = await httpGet(`http://ws.audioscrobbler.com/2.0/?method=chart.getTopArtists&api_key=${LASTFM_API_KEY}&format=json&limit=${limit}`);
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

// ==================== MUSICBRAINZ ====================

app.get('/mb/search', async (req, res) => {
  try {
    const type = req.query.type || 'artist';
    const query = req.query.q;
    const limit = req.query.limit || 25;
    if (!query) return res.status(400).json({ error: 'Missing ?q=' });
    const data = await httpGet(`https://musicbrainz.org/ws/2/${type}?query=${encodeURIComponent(query)}&limit=${limit}&fmt=json`, {
      'User-Agent': 'PolymathMusicPlayer/1.0 ( polymath-music )',
    });
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/mb/artist/:id', async (req, res) => {
  try {
    const inc = req.query.inc || 'tags+ratings+aliases+genres';
    const data = await httpGet(`https://musicbrainz.org/ws/2/artist/${req.params.id}?inc=${inc}&fmt=json`, {
      'User-Agent': 'PolymathMusicPlayer/1.0 ( polymath-music )',
    });
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/mb/recording/:id', async (req, res) => {
  try {
    const inc = req.query.inc || 'releases+artist-credits+isrcs';
    const data = await httpGet(`https://musicbrainz.org/ws/2/recording/${req.params.id}?inc=${inc}&fmt=json`, {
      'User-Agent': 'PolymathMusicPlayer/1.0 ( polymath-music )',
    });
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/mb/coverart/:type/:id', async (req, res) => {
  try {
    const { type, id } = req.params;
    const data = await httpGet(`https://coverartarchive.org/${type}/${id}/`, {
      'User-Agent': 'PolymathMusicPlayer/1.0 ( polymath-music )',
    });
    res.json(data);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

// ==================== AI MUSIC GENERATOR ====================

const aiMusicDir = path.join(__dirname, 'ai_music_cache');
if (!fs.existsSync(aiMusicDir)) fs.mkdirSync(aiMusicDir, { recursive: true });

app.post('/mubert/generate', async (req, res) => {
  try {
    const { prompt, duration, intensity } = req.body;
    if (!prompt) return res.status(400).json({ error: 'Missing prompt in body' });

    const trackId = 'ai_' + Date.now() + '_' + Math.random().toString(36).substr(2, 6);
    const outputFile = path.join(aiMusicDir, trackId + '.mp3');

    res.json({
      data: {
        id: trackId,
        prompt: prompt,
        duration: duration || 30,
        intensity: intensity || 'medium',
        status: 'generating'
      }
    });

    const genDuration = Math.min(Math.max(duration || 30, 10), 120);
    const genIntensity = intensity || 'medium';

    execFile('python3', [
      path.join(__dirname, 'ai_music_gen.py'),
      prompt.substring(0, 200),
      String(genDuration),
      genIntensity,
      outputFile
    ], { timeout: 180000 }, (err, stdout, stderr) => {
      if (err) {
        console.error('AI music gen failed:', err.message);
        return;
      }
      try {
        const result = JSON.parse(stdout.trim());
        console.log(`AI music generated: ${trackId} (${result.genre}, ${genDuration}s)`);
      } catch (e) {
        console.error('AI music parse error:', e.message);
      }
    });
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/mubert/track/:id', async (req, res) => {
  try {
    const trackId = req.params.id;
    const outputFile = path.join(aiMusicDir, trackId + '.mp3');

    if (fs.existsSync(outputFile)) {
      const stat = fs.statSync(outputFile);
      if (stat.size > 1000) {
        const genre = 'generated';
        const proto = req.headers['x-forwarded-proto'] || 'http';
        const host = req.headers['x-forwarded-host'] || req.headers.host || `127.0.0.1:${PORT}`;
        return res.json({
          data: {
            generations: [{
              status: 'done',
              url: `${proto}://${host}/ai_music/${trackId}.mp3`,
              genre: genre
            }]
          }
        });
      }
    }

    res.json({
      data: {
        generations: [{
          status: 'processing',
          url: null
        }]
      }
    });
  } catch (e) { res.status(500).json({ error: e.message }); }
});

app.get('/ai_music/:filename', (req, res) => {
  const filePath = path.join(aiMusicDir, req.params.filename);
  if (!fs.existsSync(filePath)) return res.status(404).json({ error: 'Not found' });
  res.sendFile(filePath);
});

app.get('/mubert/playlists', async (req, res) => {
  res.json({ data: [] });
});

// ==================== COMBINED SEARCH ====================

app.get('/discovery', async (req, res) => {
  try {
    const q = req.query.q || 'trending';
    const tag = req.query.tag || 'pop';

    const results = { youtube: [], lastfm: [], mb: [] };

    const ytSearch = ytdlp([`ytsearch8:${q} music`, '--dump-json', '--flat-playlist', ...FAST_ARGS])
      .then(raw => {
        results.youtube = raw.split('\n').filter(Boolean).map(line => {
          try { const d = JSON.parse(line); return { id: d.id, title: d.title || '', artist: d.artist || d.uploader || '', duration: d.duration || 0, thumbnail: d.thumbnail || `https://i.ytimg.com/vi/${d.id}/hqdefault.jpg` }; } catch { return null; }
        }).filter(Boolean);
      }).catch(() => {});

    const lastfmSearch = httpGet(`http://ws.audioscrobbler.com/2.0/?method=tag.getTopArtists&tag=${encodeURIComponent(tag)}&api_key=${LASTFM_API_KEY}&format=json&limit=10`)
      .then(data => { results.lastfm = data.topartists?.artist || []; }).catch(() => {});

    const mbSearch = httpGet(`https://musicbrainz.org/ws/2/artist?query=${encodeURIComponent(q)}&limit=5&fmt=json`, { 'User-Agent': 'PolymathMusicPlayer/1.0 ( polymath-music )' })
      .then(data => { results.mb = data.artists || []; }).catch(() => {});

    await Promise.allSettled([ytSearch, lastfmSearch, mbSearch]);
    res.json(results);
  } catch (e) { res.status(500).json({ error: e.message }); }
});

// ==================== GOOGLE DRIVE ====================

const { google } = require('googleapis');
const { Readable } = require('stream');

const GDRIVE_CLIENT_ID = process.env.GOOGLE_DRIVE_CLIENT_ID || '';
const GDRIVE_CLIENT_SECRET = process.env.GOOGLE_DRIVE_CLIENT_SECRET || '';
const TOKENS_DIR = path.join(__dirname, 'tokens');
const TOKEN_PATH = path.join(TOKENS_DIR, 'gdrive-tokens.json');
const REDIRECT_URI = `http://localhost:${PORT}/gdrive/callback`;

if (!fs.existsSync(TOKENS_DIR)) fs.mkdirSync(TOKENS_DIR, { recursive: true });

function getOAuth2Client() {
  return new google.auth.OAuth2(GDRIVE_CLIENT_ID, GDRIVE_CLIENT_SECRET, REDIRECT_URI);
}

function loadTokens() {
  try { return JSON.parse(fs.readFileSync(TOKEN_PATH, 'utf8')); } catch { return null; }
}

function saveTokens(tokens) {
  fs.writeFileSync(TOKEN_PATH, JSON.stringify(tokens, null, 2));
}

function getDriveClient() {
  const oauth2 = getOAuth2Client();
  const tokens = loadTokens();
  if (tokens) {
    oauth2.setCredentials(tokens);
    oauth2.on('tokens', (newTokens) => {
      const existing = loadTokens() || {};
      saveTokens({ ...existing, ...newTokens });
    });
  }
  return google.drive({ version: 'v3', auth: oauth2 });
}

// Step 1: Get authorization URL
app.get('/gdrive/auth', (req, res) => {
  if (!GDRIVE_CLIENT_ID || !GDRIVE_CLIENT_SECRET) {
    return res.status(503).json({
      error: 'Google Drive not configured',
      help: 'Set GOOGLE_DRIVE_CLIENT_ID and GOOGLE_DRIVE_CLIENT_SECRET environment variables',
      setup: 'https://console.cloud.google.com/apis/credentials'
    });
  }
  const oauth2 = getOAuth2Client();
  const url = oauth2.generateAuthUrl({
    access_type: 'offline',
    scope: ['https://www.googleapis.com/auth/drive'],
    prompt: 'consent',
  });
  res.json({ url, message: 'Open this URL in browser to authorize' });
});

// Step 2: Handle callback
app.get('/gdrive/callback', async (req, res) => {
  const code = req.query.code;
  if (!code) return res.status(400).send('No code provided');
  try {
    const oauth2 = getOAuth2Client();
    const { tokens } = await oauth2.getToken(code);
    saveTokens(tokens);
    res.send(`
      <html><body style="background:#1A1A2E;color:#E94560;font-family:sans-serif;text-align:center;padding:50px">
      <h1>Connected to Google Drive!</h1>
      <p>You can close this tab and return to the app.</p>
      </body></html>
    `);
  } catch (e) {
    res.status(500).send(`Auth failed: ${e.message}`);
  }
});

// Check connection status
app.get('/gdrive/status', (req, res) => {
  const tokens = loadTokens();
  res.json({ connected: !!tokens, configured: !!(GDRIVE_CLIENT_ID && GDRIVE_CLIENT_SECRET) });
});

// Return a fresh access token for direct Google Drive streaming from Android
app.get('/gdrive/token', async (req, res) => {
  try {
    const tokens = loadTokens();
    if (!tokens) return res.status(401).json({ error: 'Not connected', reauth: '/gdrive/auth' });
    // For refresh, don't use redirect URI — it's only needed for initial auth code exchange
    const oauth2 = new google.auth.OAuth2(GDRIVE_CLIENT_ID, GDRIVE_CLIENT_SECRET);
    oauth2.setCredentials(tokens);
    // If token expired or about to, refresh it
    if (tokens.expiry_date && tokens.expiry_date < Date.now() + 60000) {
      const { credentials } = await oauth2.refreshAccessToken();
      saveTokens(credentials);
      oauth2.setCredentials(credentials);
      return res.json({ access_token: credentials.access_token, expires_in: credentials.expires_in || 3600 });
    }
    res.json({ access_token: tokens.access_token, expires_in: tokens.expiry_date ? Math.floor((tokens.expiry_date - Date.now()) / 1000) : 3600 });
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// List files in Google Drive (music files)
app.get('/gdrive/files', async (req, res) => {
  try {
    const drive = getDriveClient();
    const folderId = req.query.folder || 'root';
    const pageToken = req.query.pageToken || null;
    const q = `trashed = false and ('${folderId}' in parents) and (mimeType contains 'audio/' or mimeType contains 'video/mp4' or name contains '.mp3' or name contains '.m4a' or name contains '.wav' or name contains '.flac' or name contains '.ogg' or name contains '.aac' or name contains '.wma')`;
    const result = await drive.files.list({
      q,
      pageSize: 50,
      pageToken,
      fields: 'nextPageToken, files(id, name, mimeType, size, modifiedTime, thumbnailLink, parents)',
      orderBy: 'name',
    });
    res.json({
      files: result.data.files || [],
      nextPageToken: result.data.nextPageToken || null,
    });
  } catch (e) {
    if (e.message?.includes('invalid_grant') || e.message?.includes('Token expired')) {
      return res.status(401).json({ error: 'Token expired, please re-authorize', reauth: '/gdrive/auth' });
    }
    res.status(500).json({ error: e.message });
  }
});

// List ALL folders
app.get('/gdrive/folders', async (req, res) => {
  try {
    const drive = getDriveClient();
    const folderId = req.query.folder || 'root';
    const q = `trashed = false and '${folderId}' in parents and mimeType = 'application/vnd.google-apps.folder'`;
    const result = await drive.files.list({
      q,
      pageSize: 100,
      fields: 'files(id, name, parents)',
      orderBy: 'name',
    });
    // Also get current folder info
    let currentFolder = null;
    if (folderId !== 'root') {
      try {
        const f = await drive.files.get({ fileId: folderId, fields: 'id, name, parents' });
        currentFolder = f.data;
      } catch {}
    }
    res.json({
      folders: result.data.files || [],
      current: currentFolder,
      parentId: currentFolder?.parents?.[0] || 'root',
    });
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// Stream audio from Google Drive (proxied through server)
app.get('/gdrive/stream/:id', async (req, res) => {
  try {
    const drive = getDriveClient();
    const fileId = req.params.id;

    const meta = await drive.files.get({ fileId, fields: 'mimeType, name, size' });
    const fileSize = parseInt(meta.data.size || '0');
    const mimeType = meta.data.mimeType || 'audio/mpeg';

    const range = req.headers.range;
    if (range) {
      const parts = range.replace(/bytes=/, '').split('-');
      const start = parseInt(parts[0], 10);
      const end = parts[1] ? parseInt(parts[1], 10) : Math.min(start + 512 * 1024 - 1, fileSize - 1);
      const chunkSize = end - start + 1;

      res.writeHead(206, {
        'Content-Range': `bytes ${start}-${end}/${fileSize}`,
        'Accept-Ranges': 'bytes',
        'Content-Length': chunkSize,
        'Content-Type': mimeType,
        'Access-Control-Allow-Origin': '*',
      });

      const response = await drive.files.get(
        { fileId, alt: 'media' },
        {
          responseType: 'stream',
          headers: { Range: `bytes=${start}-${end}` },
        }
      );

      response.data
        .on('error', (err) => { if (!res.headersSent) res.status(500).end(); })
        .pipe(res);
    } else {
      res.writeHead(200, {
        'Content-Length': fileSize,
        'Content-Type': mimeType,
        'Accept-Ranges': 'bytes',
        'Access-Control-Allow-Origin': '*',
      });

      const response = await drive.files.get(
        { fileId, alt: 'media' },
        { responseType: 'stream' }
      );

      response.data
        .on('error', (err) => { if (!res.headersSent) res.status(500).end(); })
        .pipe(res);
    }
  } catch (e) {
    if (!res.headersSent) res.status(500).json({ error: e.message });
  }
});

// Download file from Google Drive (returns redirect to direct URL)
app.get('/gdrive/download/:id', async (req, res) => {
  try {
    const drive = getDriveClient();
    const fileId = req.params.id;
    const result = await drive.files.get({ fileId, alt: 'media' }, { responseType: 'stream' });
    const meta = await drive.files.get({ fileId, fields: 'name, mimeType' });
    res.setHeader('Content-Disposition', `attachment; filename="${meta.data.name}"`);
    res.setHeader('Content-Type', meta.data.mimeType || 'audio/mpeg');
    result.data.pipe(res);
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// Upload file to Google Drive
app.post('/gdrive/upload', async (req, res) => {
  try {
    const drive = getDriveClient();
    const fileName = req.query.name || 'uploaded-music.mp3';
    const folderId = req.query.folder || 'root';
    const mimeType = req.query.mimeType || 'audio/mpeg';

    const fileMetadata = { name: fileName, parents: [folderId] };
    const media = { mimeType, body: req };

    const file = await drive.files.create({
      resource: fileMetadata,
      media,
      fields: 'id, name, size, mimeType',
    });
    res.json({ success: true, file: file.data });
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// Search files in Google Drive
app.get('/gdrive/search', async (req, res) => {
  try {
    const drive = getDriveClient();
    const query = req.query.q;
    if (!query) return res.status(400).json({ error: 'Missing ?q=' });
    const q = `trashed = false and name contains '${query.replace(/'/g, "\\'")}' and (mimeType contains 'audio/' or name contains '.mp3' or name contains '.m4a' or name contains '.wav' or name contains '.flac')`;
    const result = await drive.files.list({
      q,
      pageSize: 30,
      fields: 'files(id, name, mimeType, size, modifiedTime, thumbnailLink)',
      orderBy: 'name',
    });
    res.json({ files: result.data.files || [] });
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// Delete file from Google Drive
app.delete('/gdrive/delete/:id', async (req, res) => {
  try {
    const drive = getDriveClient();
    await drive.files.delete({ fileId: req.params.id });
    res.json({ success: true });
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// Create folder
app.post('/gdrive/folder', async (req, res) => {
  try {
    const drive = getDriveClient();
    const name = req.query.name;
    const parentId = req.query.parent || 'root';
    if (!name) return res.status(400).json({ error: 'Missing ?name=' });
    const file = await drive.files.create({
      resource: { name, mimeType: 'application/vnd.google-apps.folder', parents: [parentId] },
      fields: 'id, name',
    });
    res.json({ success: true, folder: file.data });
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// Delete file/folder from Google Drive
app.delete('/gdrive/delete/:fileId', async (req, res) => {
  try {
    const drive = getDriveClient();
    await drive.files.delete({ fileId: req.params.fileId });
    res.json({ success: true });
  } catch (e) {
    res.status(500).json({ error: e.message });
  }
});

// ==================== OFFLINE DOWNLOADS ====================

const OFFLINE_DIR = path.join(require('os').homedir(), 'music-downloads', 'offline');
const OFFLINE_META_PATH = path.join(require('os').homedir(), 'music-downloads', 'offline-metadata.json');
const YTDLP_BIN = 'yt-dlp';
const downloadStatus = new Map();

if (!fs.existsSync(OFFLINE_DIR)) fs.mkdirSync(OFFLINE_DIR, { recursive: true });

function loadDownloadMetadata() {
  try { return JSON.parse(fs.readFileSync(OFFLINE_META_PATH, 'utf8')); } catch { return []; }
}

function saveDownloadMetadata(songs) {
  fs.writeFileSync(OFFLINE_META_PATH, JSON.stringify(songs, null, 2));
}

function addDownloadMetadata(song) {
  const songs = loadDownloadMetadata();
  const idx = songs.findIndex(s => s.filename === song.filename);
  if (idx >= 0) songs[idx] = song; else songs.push(song);
  saveDownloadMetadata(songs);
}

function removeDownloadMetadata(filename) {
  const songs = loadDownloadMetadata().filter(s => s.filename !== filename);
  saveDownloadMetadata(songs);
}

// POST /download — Trigger audio download
app.post('/download', (req, res) => {
  try {
    const { videoId, title, artist } = req.body;
    if (!videoId) return res.status(400).json({ error: 'Missing videoId in body' });

    const filename = `${videoId}.mp3`;
    const outputPath = path.join(OFFLINE_DIR, filename);

    downloadStatus.set(videoId, {
      status: 'downloading',
      progress: 0,
      filename,
    });

    res.json({ success: true, videoId, filename });

    const ytUrl = `https://www.youtube.com/watch?v=${videoId}`;
    const proc = spawn(YTDLP_BIN, [
      '--extract-audio',
      '--audio-format', 'mp3',
      '--audio-quality', '5',
      '-o', path.join(OFFLINE_DIR, '%(id)s.%(ext)s'),
      ytUrl,
    ]);

    let stderr = '';
    proc.stdout.on('data', (data) => {
      const text = data.toString();
      const match = text.match(/(\d+\.?\d*)%/);
      if (match) {
        const entry = downloadStatus.get(videoId);
        if (entry) entry.progress = parseFloat(match[1]);
      }
    });
    proc.stderr.on('data', (d) => { stderr += d.toString(); });

    proc.on('close', (code) => {
      if (code === 0) {
        const entry = downloadStatus.get(videoId);
        if (entry) { entry.status = 'complete'; entry.progress = 100; }
        const song = { id: videoId, title: title || videoId, artist: artist || '', filename, size: 0 };
        try { song.size = fs.statSync(outputPath).size; } catch {}
        addDownloadMetadata(song);
      } else {
        const entry = downloadStatus.get(videoId);
        if (entry) { entry.status = 'error'; entry.error = stderr || `Exit code ${code}`; }
      }
    });

    proc.on('error', (err) => {
      const entry = downloadStatus.get(videoId);
      if (entry) { entry.status = 'error'; entry.error = err.message; }
    });
  } catch (e) { res.status(500).json({ error: e.message }); }
});

// GET /download/status/:videoId — Check download status
app.get('/download/status/:videoId', (req, res) => {
  const entry = downloadStatus.get(req.params.videoId);
  if (!entry) return res.status(404).json({ status: 'unknown', progress: 0, error: 'No download found' });
  res.json({
    status: entry.status,
    progress: entry.progress,
    filename: entry.filename,
    ...(entry.error ? { error: entry.error } : {}),
  });
});

// GET /downloaded — List all downloaded songs
app.get('/downloaded', (req, res) => {
  try {
    const meta = loadDownloadMetadata();
    const files = fs.readdirSync(OFFLINE_DIR).filter(f => f.endsWith('.mp3'));
    const songs = files.map(f => {
      const found = meta.find(m => m.filename === f);
      let size = 0;
      try { size = fs.statSync(path.join(OFFLINE_DIR, f)).size; } catch {}
      return {
        id: found?.id || f.replace('.mp3', ''),
        title: found?.title || f.replace('.mp3', ''),
        artist: found?.artist || '',
        filename: f,
        size: found?.size || size,
        ...(found?.duration ? { duration: found.duration } : {}),
      };
    });
    res.json({ songs });
  } catch (e) { res.status(500).json({ error: e.message }); }
});

// GET /downloaded/stream/:filename — Stream a downloaded file with Range support
app.get('/downloaded/stream/:filename', (req, res) => {
  try {
    const filename = path.basename(req.params.filename);
    const filePath = path.join(OFFLINE_DIR, filename);
    if (!fs.existsSync(filePath)) return res.status(404).json({ error: 'File not found' });

    const stat = fs.statSync(filePath);
    const fileSize = stat.size;
    const mimeType = 'audio/mpeg';

    const range = req.headers.range;
    if (range) {
      const parts = range.replace(/bytes=/, '').split('-');
      const start = parseInt(parts[0], 10);
      const end = parts[1] ? parseInt(parts[1], 10) : Math.min(start + 512 * 1024 - 1, fileSize - 1);
      const chunkSize = end - start + 1;

      res.writeHead(206, {
        'Content-Range': `bytes ${start}-${end}/${fileSize}`,
        'Accept-Ranges': 'bytes',
        'Content-Length': chunkSize,
        'Content-Type': mimeType,
        'Access-Control-Allow-Origin': '*',
      });
      fs.createReadStream(filePath, { start, end }).pipe(res);
    } else {
      res.writeHead(200, {
        'Content-Length': fileSize,
        'Content-Type': mimeType,
        'Accept-Ranges': 'bytes',
        'Access-Control-Allow-Origin': '*',
      });
      fs.createReadStream(filePath).pipe(res);
    }
  } catch (e) { if (!res.headersSent) res.status(500).json({ error: e.message }); }
});

// DELETE /downloaded/:filename — Delete a downloaded file
app.delete('/downloaded/:filename', (req, res) => {
  try {
    const filename = path.basename(req.params.filename);
    const filePath = path.join(OFFLINE_DIR, filename);
    if (!fs.existsSync(filePath)) return res.status(404).json({ error: 'File not found' });
    fs.unlinkSync(filePath);
    removeDownloadMetadata(filename);
    res.json({ success: true });
  } catch (e) { res.status(500).json({ error: e.message }); }
});

// ==================== LYRICS ====================

const OLLAMA_URL = process.env.OLLAMA_URL || 'http://192.168.0.242:11434';
const OLLAMA_MODEL = process.env.OLLAMA_MODEL || 'llama3.2:3b';

async function ollamaGuessSong(description) {
  const prompt = `You identify songs from vague descriptions. Reply with ONLY the song title and artist in this exact format: Title - Artist. No explanation, no quotes.
Description: "${description}"
Answer:`;
  const resp = await fetch(`${OLLAMA_URL}/api/generate`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ model: OLLAMA_MODEL, prompt, stream: false, options: { num_predict: 30, temperature: 0.3 } }),
    signal: AbortSignal.timeout(90000)
  });
  const data = await resp.json();
  return (data.response || '').trim().replace(/^["']+|["']+$/g, '').split('\n')[0];
}

app.get('/findsong', async (req, res) => {
  try {
    const q = (req.query.q || '').trim();
    if (!q) return res.status(400).json({ error: 'Missing ?q=' });
    let source = null;
    let candidates = [];

    // 1. Lyrics fragment search via lrclib (most accurate when user remembers real words)
    try {
      const resp = await fetch(`https://lrclib.net/api/search?q=${encodeURIComponent(q)}&limit=5`, {
        headers: { 'User-Agent': 'DhopesMusic/1.0' },
        signal: AbortSignal.timeout(15000)
      });
      const lyr = await resp.json();
      if (Array.isArray(lyr) && lyr.length > 0) {
        source = 'lyrics';
        candidates = lyr.slice(0, 3).map(t => ({
          title: t.trackName || '', artist: t.artistName || '',
          query: `${t.artistName || ''} ${t.trackName || ''}`.trim()
        })).filter(c => c.query.length > 1);
      }
    } catch {}

    // 2. LLM guess from description (Ollama on dhope-server)
    if (!source) {
      try {
        const guess = await ollamaGuessSong(q);
        if (guess && guess.length > 2 && !/^(i don't|unknown|n\/a)/i.test(guess)) {
          source = 'ai';
          candidates = [{ title: guess.split(' - ')[0] || guess, artist: guess.split(' - ').slice(1).join(' - '), query: guess }];
        }
      } catch {}
    }

    if (!candidates.length) return res.json({ source: 'none', songs: [] });

    // 3. Resolve candidates to playable songs
    const results = [];
    for (const c of candidates.slice(0, 3)) {
      try {
        const raw = await ytdlp([`ytsearch3:${c.query}`, '--dump-json', '--flat-playlist', ...FAST_ARGS]);
        const songs = raw.split('\n').filter(Boolean).map(line => {
          try {
            const d = JSON.parse(line);
            return {
              id: d.id,
              title: d.title || c.title,
              artist: d.artist || d.uploader || c.artist,
              duration: d.duration || 0,
              thumbnail: d.thumbnail || `https://i.ytimg.com/vi/${d.id}/hqdefault.jpg`,
              matched: [c.title, c.artist].filter(Boolean).join(' - ')
            };
          } catch { return null; }
        }).filter(Boolean);
        results.push(...songs);
      } catch {}
    }

    // Dedupe by video id
    const seen = new Set();
    const unique = results.filter(s => { if (seen.has(s.id)) return false; seen.add(s.id); return true; });

    res.json({ source, songs: unique.slice(0, 8) });
  } catch (e) { res.status(500).json({ error: e.message }); }
});

// ---------- Sing/play-to-find: match recorded audio against local library ----------
const FINGERPRINT_INDEX = path.join(__dirname, 'fingerprint_index.json');
const CHROMA_INDEX = path.join(__dirname, 'chroma_index.json');
let fpIndexCache = null;
let fpIndexMtime = 0;
const POP16 = (() => {
  const t = new Uint8Array(65536);
  for (let i = 0; i < 65536; i++) t[i] = (i & 1) + t[i >> 1];
  return t;
})();
function popcount(x) { return POP16[x & 0xffff] + POP16[(x >>> 16) & 0xffff]; }

function loadFingerprintIndex() {
  try {
    const mtime = fs.statSync(FINGERPRINT_INDEX).mtimeMs;
    if (fpIndexCache === null || mtime !== fpIndexMtime) {
      fpIndexCache = JSON.parse(fs.readFileSync(FINGERPRINT_INDEX, 'utf8'));
      fpIndexMtime = mtime;
    }
  } catch { if (fpIndexCache === null) fpIndexCache = []; }
  return fpIndexCache;
}

function matchFingerprint(queryFp) {
  const index = loadFingerprintIndex();
  if (!index.length || !queryFp.length) return [];

  // Reject low-information audio (pure tones/silence produce highly repetitive fingerprints)
  const uniqueVals = new Set(queryFp).size;
  if (uniqueVals <= Math.max(3, Math.floor(queryFp.length * 0.2))) return [];

  const qlen = queryFp.length;
  const half = Math.floor(qlen / 2);
  if (half < 4) return [];
  const totalBits = 32 * qlen;

  const results = [];
  for (const entry of index) {
    const fp = entry.fp;
    if (!fp || fp.length < qlen) continue;

    // Exact full scan — cheap in JS (~200ms over whole index) and finds true alignment
    let bestD = Infinity;
    for (let off = 0; off + qlen <= fp.length; off++) {
      let d = 0;
      for (let i = 0; i < qlen; i++) d += popcount(fp[off + i] ^ queryFp[i]);
      if (d < bestD) {
        bestD = d;
        if (d === 0) break;
      }
    }
    results.push({ entry, sim: 1 - bestD / totalBits });
  }
  results.sort((a, b) => b.sim - a.sim);
  return results.slice(0, 3);
}

function prettifyTitle(t) {
  if (!t) return '';
  return t.replace(/_/g, ' ')
    .replace(/\s*\[[A-Za-z0-9_-]{11}\]\s*/g, ' ')
    .replace(/\s*\(Official\s*(Music\s*)?(Video|Audio|Visualizer)\)\s*/gi, ' ')
    .replace(/\s*\(Lyrics?( Video)?\)\s*/gi, ' ')
    .replace(/\s*(HD|HQ|4K)\s*/gi, ' ')
    .replace(/\s+/g, ' ').trim();
}

// ---- Chroma index: tempo & pitch-shift tolerant matching tier ----
// Heavy math runs in chroma_match.py (numpy); this just wraps it.
function matchChroma(tmpWav) {
  return new Promise(resolve => {
    execFile('python3', [path.join(__dirname, 'chroma_match.py'), tmpWav, CHROMA_INDEX],
      { timeout: 180000, maxBuffer: 20 * 1024 * 1024 }, (e, stdout) => {
        if (e) { console.error('chroma_match failed:', e.message); return resolve([]); }
        try {
          const out = JSON.parse(stdout);
          resolve((out.matches || []).map(m => ({ entry: { title: m.title, artist: m.artist, file: m.file, yt_id: m.yt_id }, sim: m.sim })));
        } catch (pe) {
          console.error('chroma_match parse error:', pe.message);
          resolve([]);
        }
      });
  });
}


app.post('/findsong/audio', express.raw({ type: '*/*', limit: '15mb' }), async (req, res) => {
  const tmpIn = path.join(os.tmpdir(), `match_${Date.now()}.bin`);
  const tmpWav = tmpIn + '.wav';

  async function resolveMatch(best, source, extra = {}) {
    const top = best.entry;
    const pretty = prettifyTitle(top.title) || top.title;
    let songs = [];
    if (top.yt_id) {
      songs = [{
        id: top.yt_id,
        title: pretty,
        artist: top.artist,
        duration: top.dur || 0,
        thumbnail: `https://i.ytimg.com/vi/${top.yt_id}/hqdefault.jpg`,
        matched: `${pretty} - ${top.artist}`
      }];
      try {
        songs.push(...(await ytSearchSongs(`${top.artist} ${pretty}`.trim(), 2, top.yt_id))
          .map(s => ({ ...s, matched: `${pretty} - ${top.artist}` })));
      } catch {}
    } else {
      try {
        songs = (await ytSearchSongs(`${top.artist} ${top.title}`.trim(), 3))
          .map(s => ({ ...s, matched: `${pretty} - ${top.artist}` }));
      } catch {}
    }
    return res.json({
      source,
      confidence: Math.round(best.sim * 100),
      matched_local: { title: pretty, artist: top.artist, file: `music-downloads/${top.file}` },
      ...extra,
      songs
    });
  }

  async function ytSearchSongs(query, limit = 4, excludeId = null) {
    const raw = await ytdlp([`ytsearch${limit}:${query}`, '--dump-json', '--flat-playlist', ...FAST_ARGS]);
    return raw.split('\n').filter(Boolean).map(line => {
      try {
        const d = JSON.parse(line);
        if (excludeId && d.id === excludeId) return null;
        return {
          id: d.id, title: d.title,
          artist: d.artist || d.uploader || '',
          duration: d.duration || 0,
          thumbnail: d.thumbnail || `https://i.ytimg.com/vi/${d.id}/hqdefault.jpg`
        };
      } catch { return null; }
    }).filter(Boolean);
  }

  // Free online identification via AcoustID (set ACOUSTID_KEY env to enable — free key at acoustid.org)
  async function acoustidLookup() {
    const key = process.env.ACOUSTID_KEY;
    if (!key) return null;
    try {
      const fpOut = await new Promise((resolve, reject) => {
        execFile('fpcalc', ['-json', '-length', '120', tmpWav], { timeout: 30000 }, (e, stdout) =>
          e ? reject(e) : resolve(JSON.parse(stdout)));
      });
      const params = new URLSearchParams({
        client: key, fp: fpOut.fingerprint,
        duration: String(Math.round(fpOut.duration || 0)),
        meta: 'recordings'
      });
      const resp = await fetch('https://api.acoustid.org/v2/lookup', {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: params.toString(),
        signal: AbortSignal.timeout(15000)
      });
      const data = await resp.json();
      for (const r of data.results || []) {
        for (const rec of r.recordings || []) {
          const artist = rec.artists?.[0]?.name || '';
          const title = rec.title || '';
          if (title) {
            return { title, artist, score: Math.round(r.score * 100), query: `${artist} ${title}`.trim() };
          }
        }
      }
    } catch {}
    return null;
  }

  try {
    if (!req.body || !req.body.length) return res.status(400).json({ error: 'No audio data' });
    fs.writeFileSync(tmpIn, req.body);

    // Convert to mono 11025Hz wav
    await new Promise((resolve, reject) => {
      execFile('ffmpeg', ['-y', '-i', tmpIn, '-ac', '1', '-ar', '11025', '-f', 'wav', tmpWav],
        { timeout: 30000 }, (err) => err ? reject(err) : resolve());
    });

    // Fingerprint
    const fpRaw = await new Promise((resolve, reject) => {
      execFile('fpcalc', ['-raw', '-json', '-length', '120', tmpWav], { timeout: 30000 }, (err, stdout) => {
        if (err) return reject(err);
        try { resolve(JSON.parse(stdout).fingerprint); } catch (e) { reject(e); }
      });
    });
    if (!fpRaw || !fpRaw.length) return res.json({ source: 'none', songs: [] });

    // Match against library
    const matches = matchFingerprint(fpRaw);
    let best = matches[0];
    const runnerUp = matches[1];

    // 1. Strong local match -> exact source video + related
    // Require margin over runner-up to avoid borderline false positives
    const ambiguous = runnerUp && runnerUp.sim > best.sim - 0.03;
    if (best && best.sim >= 0.80 && !ambiguous) {
      return await resolveMatch(best, 'audio');
    }

    // 2c. Chroma tier — tempo & pitch-shift tolerant; catches sped-ups/slowed/covers
    try {
      const cmatches = await matchChroma(tmpWav);
      const norm = s => (s || '').toLowerCase().replace(/[^a-z0-9]/g, '');
      const cm = cmatches[0];
      // Runner-up must be a genuinely DIFFERENT song to count as competition
      const rival = cmatches.slice(1).find(r =>
        r.entry.file !== cm?.entry.file &&
        !(norm(r.entry.title) && norm(r.entry.title) === norm(cm?.entry.title)));
      const cmAmbig = rival && rival.sim > cm.sim - 0.06;
      if (cm && ((cm.sim >= 0.72 && !(rival && rival.sim > cm.sim - 0.03)) || (cm.sim >= 0.65 && !cmAmbig))) {
        return await resolveMatch(cm, 'audio_speed', {
          note: 'Matched despite speed/pitch difference'
        });
      }
      if (cm && cm.sim > (best?.sim || 0)) best = cm;
    } catch (e) {
      console.error('chroma tier error:', e.message);
    }

    // 2. Weak local hint -> search online with it ("possible match")
    if (best && best.sim >= 0.42) {
      const top = best.entry;
      const pretty = prettifyTitle(top.title) || top.title;
      const query = `${top.artist} ${top.title}`.trim();
      let songs = [];
      try { songs = await ytSearchSongs(query, 4); } catch {}
      return res.json({
        source: 'audio_guess',
        confidence: Math.round(best.sim * 100),
        closest_local: { title: pretty, artist: top.artist },
        songs
      });
    }

    // 3. No local match -> online identification (AcoustID) if configured
    const online = await acoustidLookup();
    if (online) {
      let songs = [];
      try { songs = await ytSearchSongs(online.query, 4); } catch {}
      return res.json({
        source: 'online',
        confidence: online.score,
        matched_local: { title: online.title, artist: online.artist },
        songs
      });
    }

    return res.json({
      source: 'none',
      songs: [],
      closest: matches.map(m => ({ title: m.entry.title, artist: m.entry.artist, confidence: Math.round(m.sim * 100) }))
    });
  } catch (e) {
    res.status(500).json({ error: e.message });
  } finally {
    try { fs.unlinkSync(tmpIn); } catch {}
    try { fs.unlinkSync(tmpWav); } catch {}
  }
});

app.get('/lyrics', async (req, res) => {
  const { track, artist } = req.query;
  if (!track) return res.status(400).json({ error: 'track required' });
  try {
    const params = new URLSearchParams({ track_name: track });
    if (artist) params.set('artist_name', artist);
    const resp = await fetch(`https://lrclib.net/api/search?${params}`, {
      headers: { 'User-Agent': 'DhopesMusic/1.0' }
    });
    const data = await resp.json();
    const best = data.find(d => d.syncedLyrics) || data[0] || null;
    res.json({
      syncedLyrics: best?.syncedLyrics || null,
      plainLyrics: best?.plainLyrics || null,
    });
  } catch (e) { res.json({ syncedLyrics: null, plainLyrics: null }); }
});

// ==================== TRENDING ====================

app.get('/trending', async (req, res) => {
  try {
    const queries = [
      'Top hits 2026', 'Trending now', 'Best of Afrobeats',
      'Ghana hits', 'Nigeria hits', 'Amapiano mix',
      'New music today', 'Pop hits', 'Hip Hop bangers',
      'R&B slow jams', 'Dancehall mix', 'Reggae vibes',
      'Gospel hits', 'Highlife classics', 'Latin pop'
    ];
    const pick = queries.sort(() => Math.random() - 0.5).slice(0, 6);
    const results = await Promise.allSettled(pick.map(async q => {
      try {
        const args = ['ytsearch3:' + q, '--flat-playlist', '--dump-json', ...FAST_ARGS];
        const out = await new Promise((resolve, reject) => {
          const proc = spawn(YTDLP_FAST, args, { stdio: ['ignore', 'pipe', 'pipe'], timeout: 12000 });
          let stdout = '', stderr = '';
          proc.stdout.on('data', d => stdout += d);
          proc.stderr.on('data', d => stderr += d);
          proc.on('close', c => c === 0 ? resolve(stdout) : reject(new Error(stderr)));
        });
        const items = out.trim().split('\n').filter(Boolean).slice(0, 2);
        return items.map(i => { const j = JSON.parse(i); return { id: j.id, title: j.title, thumbnail: j.thumbnail || null, duration: j.duration || 0 }; });
      } catch { return []; }
    }));
    const songs = results.filter(r => r.status === 'fulfilled').flatMap(r => r.value);
    const seen = new Set();
    const unique = songs.filter(s => { if (seen.has(s.id)) return false; seen.add(s.id); return true; });
    res.json({ songs: unique, categories: pick });
  } catch (e) { res.json({ songs: [], categories: [], error: e.message }); }
});

// ==================== BROWSE ====================

app.get('/browse', async (req, res) => {
  const { tag, page } = req.query;
  if (!tag) return res.status(400).json({ error: 'tag required' });
  try {
    const args = ['ytsearch15:' + tag + ' music', '--flat-playlist', '--dump-json', ...FAST_ARGS];
    const out = await new Promise((resolve, reject) => {
      const proc = spawn(YTDLP_FAST, args, { stdio: ['ignore', 'pipe', 'pipe'], timeout: 20000 });
      let stdout = '', stderr = '';
      proc.stdout.on('data', d => stdout += d);
      proc.stderr.on('data', d => stderr += d);
      proc.on('close', c => c === 0 ? resolve(stdout) : reject(new Error(stderr)));
    });
    const items = out.trim().split('\n').filter(Boolean);
    const songs = items.map(i => { const j = JSON.parse(i); return { id: j.id, title: j.title, artist: j.uploader || 'Unknown', thumbnail: j.thumbnail || null, duration: j.duration || 0 }; });
    res.json({ songs });
  } catch (e) { res.json({ songs: [], error: e.message }); }
});

// ==================== HEALTH ====================

app.get('/appconfig', (_, res) => res.json({
  driveFolders: [
    { label: 'Afrobeats', folderId: '1DZrWymhBTSTqr3g2Ec47ra0949qHnNcu' },
    { label: 'Hip Hop', folderId: '1Ov4GGmWc8TtXtzO9pyvBdxJvo09pWs3q' },
    { label: 'Hiplife', folderId: '1LLwkTpZ98KDtXIOqfEzvWjpzKx1Dd8Wy' },
  ],
}));

app.get('/', (_, res) => res.json({
  service: 'Dhopes Music Server',
  status: 'ok',
  endpoints: {
    health: '/health',
    search: '/search?q=',
    trending: '/trending',
    lyrics: '/lyrics?track=&artist=',
    stream: '/stream?id=',
    findSong: '/findsong?q=',
    findSongAudio: '/findsong/audio (POST audio)',
    appconfig: '/appconfig',
    download: '/download (POST)',
    downloaded: '/downloaded',
  },
}));

app.get('/health', (_, res) => res.json({
  status: 'ok',
  services: {
    youtube: true,
    lastfm: !!LASTFM_API_KEY,
    musicbrainz: true,
    mubert: !!MUBERT_CUSTOMER_ID,
    googleDrive: !!(GDRIVE_CLIENT_ID && GDRIVE_CLIENT_SECRET),
    googleDriveAuthed: !!loadTokens(),
  }
}));

// Returns the public tunnel URL if available
function getPublicUrl() {
  try {
    return fs.readFileSync('/home/dhope-server/music-extractor/.tunnel-url', 'utf8').trim();
  } catch { return `http://127.0.0.1:${PORT}`; }
}

app.get('/public-url', (_, res) => {
  try {
    const url = getPublicUrl();
    res.json({ url });
  } catch { res.json({ url: null }); }
});

const server = app.listen(PORT, '0.0.0.0', () => {
  console.log(`Music server on http://0.0.0.0:${PORT}`);
  console.log(`  YouTube: enabled`);
  console.log(`  Last.fm: ${LASTFM_API_KEY ? 'enabled' : 'NO KEY SET'}`);
  console.log(`  MusicBrainz: enabled`);
  console.log(`  Mubert: ${MUBERT_CUSTOMER_ID ? 'enabled' : 'NOT CONFIGURED (set env vars)'}`);
  console.log(`  Google Drive: ${GDRIVE_CLIENT_ID ? 'enabled (needs auth)' : 'NOT CONFIGURED (set env vars)'}`);
});

server.on('error', (err) => {
  console.error('Server error:', err.message);
  if (err.code === 'EADDRINUSE') {
    console.error('Port ' + PORT + ' in use, retrying in 3s...');
    setTimeout(() => server.listen(PORT, '0.0.0.0'), 3000);
  }
});

const APK_PATH = path.join(require('os').homedir(), 'music-player', 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk');
app.get('/download-apk', (req, res) => {
  // serve the CURRENT release from apks/ (manifest-driven)
  let apkFile = APK_PATH;
  try {
    const m = JSON.parse(fs.readFileSync(path.join(__dirname, 'apks', 'version.json'), 'utf8'));
    const candidate = path.join(__dirname, 'apks', m.fileName || '');
    if (fs.existsSync(candidate)) apkFile = candidate;
  } catch (_) {}
  if (!fs.existsSync(apkFile)) {
    return res.status(404).json({ error: 'APK not found' });
  }
  res.setHeader('Content-Type', 'application/vnd.android.package-archive');
  res.setHeader('Content-Disposition', 'attachment; filename="Dhapes-Music.apk"');
  fs.createReadStream(apkFile).pipe(res);
});

process.on('uncaughtException', (err) => {
  console.error('Uncaught exception:', err.message);
});

process.on('unhandledRejection', (reason) => {
  console.error('Unhandled rejection:', reason);
});

process.on('SIGTERM', () => { server.close(); process.exit(0); });
process.on('SIGINT', () => { server.close(); process.exit(0); });
