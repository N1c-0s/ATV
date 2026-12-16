// =====================================================================
// TVoilà TV : interface grand écran pour la télécommande (Android TV).
// Chargé seulement avec ?tv=1. Réutilise les données et le lecteur de
// index.html (data, favs, resumeMap, play, openOptions…).
// =====================================================================
(() => {
'use strict';
const T = window.TVUI = { items: [], stack: [], screen: { name: 'home' }, zap: null, tmdbCache: new Map(), vodCache: new Map() };
const TMDB_DEFAULT = '';                 // clé intégrée (vide : seulement celle des réglages)
const TMDB_IMG = 'https://image.tmdb.org/t/p/';
const $t = s => document.querySelector(s);
const $$ = (s, r = document) => [...r.querySelectorAll(s)];
const img = u => !u ? '' : /^https:\/\/image\.tmdb\.org\//.test(u) ? u : proxied(u);
const bgUrl = u => u ? `background-image:url('${esc(img(u))}')` : '';
const ICON = {
  search: '<circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/>',
  home: '<path d="M3 11l9-8 9 8v9a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z"/>',
  live: '<rect x="2" y="7" width="20" height="14" rx="2"/><path d="M17 2l-5 5-5-5"/>',
  movie: '<rect x="3" y="3" width="18" height="18" rx="2"/><path d="M7 3v18M17 3v18M3 8h4M3 16h4M17 8h4M17 16h4"/>',
  series: '<rect x="2" y="7" width="20" height="14" rx="2"/><path d="M6 3h12"/>',
  fav: '<path d="M12 3l2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3 6.4 20.2l1.1-6.2L3 9.6l6.2-.9z"/>',
  rec: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="3"/>',
  refresh: '<path d="M21 12a9 9 0 1 1-3-6.7L21 8"/><path d="M21 3v5h-5"/>',
  user: '<circle cx="12" cy="8" r="4"/><path d="M4 21c0-4 3.6-7 8-7s8 3 8 7"/>',
  settings: '<circle cx="12" cy="12" r="3"/><path d="M12 2v3M12 19v3M4.2 4.2l2.1 2.1M17.7 17.7l2.1 2.1M2 12h3M19 12h3M4.2 19.8l2.1-2.1M17.7 6.3l2.1-2.1"/>',
  play: '<path d="M7 4.5v15l12.5-7.5z"/>',
  restart: '<path d="M3 12a9 9 0 1 0 3-6.7"/><path d="M3 4v5h5"/>',
  down: '<path d="M12 4v11"/><path d="M7 10l5 5 5-5"/><path d="M5 20h14"/>',
  check: '<path d="M5 12.5l4.5 4.5L19 7.5"/>',
  info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v6M12 7.5v.5"/>',
  film: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M3 9h18"/><path d="M7 5l2 4"/><path d="M12 5l2 4"/><path d="M17 5l2 4"/>',
  phone: '<rect x="6" y="2" width="12" height="20" rx="2.5"/><path d="M11 18h2"/>',
};
const svg = (k, extra = '') => `<svg viewBox="0 0 24 24" aria-hidden="true" ${extra}>${ICON[k]}</svg>`;

// ---------- échelle : 1 rem = 1/120 de la largeur ----------
const scale = () => { document.documentElement.style.fontSize = (window.innerWidth / 120) + 'px'; };
scale(); window.addEventListener('resize', scale);

// ---------- squelette ----------
document.body.insertAdjacentHTML('beforeend', `<div id="tv">
  <nav id="tvRail" aria-label="Menu">
    <div class="brand"><img src="logo-mark.svg" alt=""><span class="hd"><b>TV</b>oilà</span></div>
    <button data-go="search">${svg('search')}<span>Rechercher</span></button>
    <button data-go="home">${svg('home')}<span>Accueil</span></button>
    <button data-go="live">${svg('live')}<span>Direct</span></button>
    <button data-go="movie">${svg('movie')}<span>Films</span></button>
    <button data-go="series">${svg('series')}<span>Séries</span></button>
    <button data-go="fav">${svg('fav')}<span>Favoris</span></button>
    <button data-go="rec">${svg('rec')}<span>Enregistrements</span></button>
    <div class="sp"></div>
    <button data-go="refresh">${svg('refresh')}<span>Actualiser</span></button>
    <button data-go="accounts">${svg('user')}<span>Mon abonnement</span></button>
    <button data-go="settings">${svg('settings')}<span>Réglages</span></button>
    <div class="racct" id="tvAcct"></div>
  </nav>
  <main id="tvMain"></main>
</div>
<dialog id="dText" style="width:min(1100px,80vw)"><h3 id="dTextT"></h3><div class="tvtext" id="dTextB" tabindex="0"></div><div class="row"><button onclick="dText.close()">Fermer</button></div></dialog>`);
const main = $t('#tvMain'), rail = $t('#tvRail');
rail.onclick = e => {
  const b = e.target.closest('[data-go]'); if (!b) return;
  const g = b.dataset.go;
  if (g === 'refresh') return refreshPlaylist();
  if (g === 'accounts') return openAccounts();
  if (g === 'settings') return openSettings();
  T.stack = []; show(g);
};

// ---------- registre des éléments affichés ----------
const reg = it => T.items.push(it) - 1;
const keyOf = it => it.type === 'series' ? 'series:' + (it.seriesId || it.name) : (it.url || it.name);
const resumeOf = it => resumeMap[resumeKey(it)];
const pctOf = it => { const r = resumeOf(it); return r && !r.done && r.dur > 0 && r.pos > 30 ? Math.min(100, Math.round(100 * r.pos / r.dur)) : null; };
const leftTxt = r => { const m = r.dur ? Math.max(1, Math.round((r.dur - r.pos) / 60)) : 0; return m ? (m >= 60 ? `Reste ${Math.floor(m / 60)} h ${String(m % 60).padStart(2, '0')}` : `Reste ${m} min`) : 'Arrêté à ' + hms(r.pos); };
const ratingTxt = r => r ? (Math.round(r * 10) / 10).toLocaleString('fr') : '';

// ---------- tuiles ----------
function tile(it, kind, rowId, extra = {}) {
  const i = reg(it), k = esc(rowId + '|' + keyOf(it));
  const isFav = it.type !== 'episode' && favs.has(favKey(it));
  if (kind === 'live') {
    const n = it.sid ? epgNow(it.sid) : null;
    return `<button class="tvt tvl" data-tv="${i}" data-k="${k}"><span class="im" style="${bgUrl(it.logo)}">${it.logo ? '' : `<span class="ph">${esc(it.name)}</span>`}${isFav ? '<span class="fv">★</span>' : ''}</span>
      <span class="t">${esc(it.name)}</span><span class="s" data-sid="${it.sid || ''}">${n && n.cur ? esc(n.cur.title) : '&nbsp;'}</span></button>`;
  }
  if (kind === 'wide') {
    const r = resumeOf(it) || {};
    const p = r.dur ? Math.min(100, Math.round(100 * r.pos / r.dur)) : null;
    return `<button class="tvt tvw" data-tv="${i}" data-k="${k}" data-resume="1"><span class="im" style="${bgUrl(it.logo)}">${it.logo ? '' : `<span class="ph">${esc(title(it))}</span>`}${p != null ? `<span class="bar"><i style="width:${p}%"></i></span>` : ''}</span>
      <span class="t">${esc(it.type === 'episode' ? it.show : it.name)}</span><span class="s">${esc((it.type === 'episode' ? `S${it.season} · É${it.num} · ` : '') + (r.pos ? leftTxt(r) : ''))}</span></button>`;
  }
  if (kind === 'lock') return `<button class="tvt tvk" data-lock="${esc(extra.c + '|' + extra.g)}" data-k="${k}"><span class="im">🔒 Catégorie verrouillée<br>OK pour l'ouvrir</span><span class="t">${esc(extra.g)}</span></button>`;
  const p = pctOf(it), r = resumeOf(it);
  return `<button class="tvt tvp" data-tv="${i}" data-k="${k}"><span class="im" style="${bgUrl(it.logo)}">${it.logo ? '' : `<span class="ph">${esc(it.name)}</span>`}
    ${it.rating ? `<span class="rt">★ ${ratingTxt(it.rating)}</span>` : ''}${r && r.done ? `<span class="ck">✓</span>` : isFav ? '<span class="fv">★</span>' : ''}
    ${p != null ? `<span class="bar"><i style="width:${p}%"></i></span>` : ''}</span><span class="t">${esc(it.name)}</span></button>`;
}

// ---------- rangées (rendu progressif) ----------
// Une rangée : { id, title, kind, items, sub }
const ROWS_STEP = 6, ITEMS_STEP = 30;
function rowsHtml(rows, from, to) {
  return rows.slice(from, to).map((r, j) => `<section class="tv-row" data-row="${from + j}"><h2>${esc(r.title)}${r.sub ? `<small>${esc(r.sub)}</small>` : ''}</h2>
    <div class="tv-items">${r.items.slice(0, ITEMS_STEP).map(it => tile(it, r.kind, r.id, r)).join('')}</div></section>`).join('');
}
function mountRows(box, rows) {
  box._rows = rows; box._shown = Math.min(rows.length, ROWS_STEP);
  box.innerHTML = rowsHtml(rows, 0, box._shown);
}
function growRows(box, untilRow) {
  if (!box || !box._rows) return;
  while (box._shown < box._rows.length && untilRow >= box._shown - 2) {
    const n = Math.min(box._rows.length, box._shown + ROWS_STEP);
    box.insertAdjacentHTML('beforeend', rowsHtml(box._rows, box._shown, n)); box._shown = n;
  }
}
function growItems(rowEl, untilIdx) {
  const box = rowEl.closest('.tvrows'); if (!box || !box._rows) return;
  const r = box._rows[+rowEl.dataset.row]; if (!r) return;
  const items = rowEl.querySelector('.tv-items'), have = items.children.length;
  if (untilIdx < have - 8 || have >= r.items.length) return;
  const n = Math.min(r.items.length, Math.max(have + ITEMS_STEP, untilIdx + 10));
  items.insertAdjacentHTML('beforeend', r.items.slice(have, n).map(it => tile(it, r.kind, r.id, r)).join(''));
}

// ---------- bannière ----------
const heroHtml = () => `<section class="tvhero"><div class="bg"></div><div class="shade"></div><div class="info">
  <span class="kick"></span><h1 class="hd"></h1><div class="tvmeta"></div><p></p></div></section>`;
let heroTok = 0;
function metaHtml(parts) { return parts.filter(Boolean).map((p, i) => (i ? '<span class="sep">•</span>' : '') + p).join(''); }
function setHero(it) {
  const h = main.querySelector('.tvhero'); if (!h || !it) return;
  const tok = ++heroTok;
  const bg = h.querySelector('.bg'), kick = h.querySelector('.kick'), h1 = h.querySelector('h1'), meta = h.querySelector('.tvmeta'), p = h.querySelector('p');
  h1.textContent = it.type === 'episode' ? it.show : it.name;
  kick.textContent = it.added && Date.now() / 1000 - it.added < 3 * 864e2 ? ago(it.added) : '';
  if (it.type === 'live') {
    bg.className = 'bg logo'; bg.style.backgroundImage = it.logo ? `url('${img(it.logo)}')` : '';
    const n = it.sid ? epgNow(it.sid) : null;
    meta.innerHTML = metaHtml(['<span class="live">● En direct</span>', esc(it.group), n && n.cur ? `${hm(n.cur.start)} – ${hm(n.cur.stop)}` : '']);
    p.textContent = n && n.cur ? n.cur.title + (n.cur.desc ? ' — ' + n.cur.desc : '') : (n && n.next ? 'Ensuite : ' + n.next.title : '');
    if (it.sid) queueEpg(it.sid);
    return;
  }
  bg.className = 'bg poster'; bg.style.backgroundImage = it.logo ? `url('${img(it.logo)}')` : '';
  const r = resumeOf(it);
  const base = [it.year, it.type === 'series' ? 'Série' : it.type === 'episode' ? `S${it.season} · É${it.num}` : 'Film',
    it.rating ? `<span class="star">★ ${ratingTxt(it.rating)}</span>` : '', esc(it.group)];
  meta.innerHTML = metaHtml(base);
  p.textContent = r && !r.done && r.pos > 30 ? leftTxt(r) : '';
  // Résumé et image de fond du fournisseur (après une courte pause, pour ne pas surcharger pendant le défilement)
  clearTimeout(setHero.t);
  setHero.t = setTimeout(async () => {
    const info = await providerInfo(it).catch(() => null);
    if (tok !== heroTok || !info) return;
    if (info.backdrop) { bg.className = 'bg'; bg.style.backgroundImage = `url('${img(info.backdrop)}')`; }
    meta.innerHTML = metaHtml([it.year || info.year, info.runtime, info.genre ? esc(info.genre) : esc(it.group),
      (it.rating || info.rating) ? `<span class="star">★ ${ratingTxt(it.rating || info.rating)}</span>` : '']);
    if (info.plot) p.textContent = info.plot;
  }, 350);
}

// ---------- infos du fournisseur (Xtream) ----------
const fmtDur = s => { s = +s || 0; if (!s) return ''; const m = Math.round(s / 60); return m >= 60 ? `${Math.floor(m / 60)} h ${String(m % 60).padStart(2, '0')}` : `${m} min`; };
const firstOf = v => Array.isArray(v) ? v[0] : v;
async function providerInfo(it) {
  const k = keyOf(it);
  if (T.vodCache.has(k)) return T.vodCache.get(k);
  let out = null;
  if (xt && it.type === 'movie' && it.vid) {
    const r = await fetchJSON(xt.api + '&action=get_vod_info&vod_id=' + it.vid);
    const i = (r && r.info) || {};
    out = { plot: i.plot || i.description || '', genre: i.genre || '', runtime: fmtDur(i.duration_secs) || (i.duration ? String(i.duration).replace(/^0?(\d+):(\d\d):\d\d$/, (m, h, mm) => +h ? `${+h} h ${mm}` : `${+mm} min`) : ''),
      director: i.director || '', cast: i.cast || i.actors || '', rating: +i.rating || 0, backdrop: firstOf(i.backdrop_path) || '',
      tmdb: +i.tmdb_id || 0, year: yearOf({ releasedate: i.releasedate || i.release_date }), country: i.country || '', trailer: i.youtube_trailer || '' };
  } else if (stk && it.type === 'movie') {
    out = { ...(it.info || {}), backdrop: '', tmdb: 0, year: it.year || 0, trailer: '' };
  } else if (it.type === 'series') {
    if ((xt || stk) && it.seriesId) await loadEpisodes(it);
    const i = it.info || {};
    out = { plot: i.plot || '', genre: i.genre || '', runtime: i.episode_run_time ? i.episode_run_time + ' min / épisode' : '', director: i.director || '',
      cast: i.cast || '', rating: +i.rating || 0, backdrop: firstOf(i.backdrop_path) || '', tmdb: +(i.tmdb || i.tmdb_id) || 0, year: yearOf({ releaseDate: i.releaseDate || i.release_date }), trailer: i.youtube_trailer || '' };
  }
  if (out) T.vodCache.set(k, out);
  return out;
}

// ---------- TMDB (fiche détaillée) ----------
const tmdbKey = () => String(cfg.tmdbKey || TMDB_DEFAULT || '').trim();
const cleanTitle = n => String(n || '')
  .replace(/^\s*(\|[^|]{1,12}\||\[[^\]]{1,12}\]|[A-Z]{2,4}\s*[-:|▎]\s*)+/u, '')
  .replace(/\[[^\]]*\]|\([^)]*\)/g, ' ')
  .replace(/\b(4K|UHD|FHD|HD|SD|HEVC|H265|x265|MULTI|VOSTFR|VFF|VFQ|VF|VO|FRENCH|TRUEFRENCH|SUBFRENCH)\b/gi, ' ')
  .replace(/\b(19|20)\d{2}\s*$/, '').replace(/[._]+/g, ' ').replace(/\s{2,}/g, ' ').trim();
async function tmdbGet(path) {
  const key = tmdbKey(); if (!key) return null;
  const v3 = /^[0-9a-f]{32}$/i.test(key);
  const url = 'https://api.themoviedb.org/3' + path + (path.includes('?') ? '&' : '?') + (v3 ? 'api_key=' + key : '');
  const opt = v3 ? {} : { headers: { Authorization: 'Bearer ' + key, accept: 'application/json' } };
  let r;
  try { r = await fetch(url, opt); } catch { if (!v3) return null; r = await fetch(proxied(url)); }
  if (!r.ok) return null;
  return r.json();
}
async function tmdbFor(it, info) {
  if (!tmdbKey()) return null;
  const k = keyOf(it);
  if (T.tmdbCache.has(k)) return T.tmdbCache.get(k);
  const tv = it.type === 'series';
  let id = info && info.tmdb;
  if (!id) {
    const q = encodeURIComponent(cleanTitle(it.name)), y = it.year || (info && info.year);
    let s = await tmdbGet(`/search/${tv ? 'tv' : 'movie'}?language=fr-FR&query=${q}${y ? (tv ? '&first_air_date_year=' : '&year=') + y : ''}`);
    if (s && !(s.results || []).length && y) s = await tmdbGet(`/search/${tv ? 'tv' : 'movie'}?language=fr-FR&query=${q}`);
    id = s && s.results && s.results[0] && s.results[0].id;
  }
  if (!id) { T.tmdbCache.set(k, null); return null; }
  const d = await tmdbGet(tv ? `/tv/${id}?language=fr-FR&append_to_response=aggregate_credits,content_ratings,videos&include_video_language=fr,en,null`
                              : `/movie/${id}?language=fr-FR&append_to_response=credits,release_dates,videos&include_video_language=fr,en,null`);
  if (!d) return null;
  const credits = tv ? d.aggregate_credits : d.credits;
  const cast = ((credits && credits.cast) || []).slice(0, 8).map(c => ({ name: c.name, role: c.character || (c.roles && c.roles[0] && c.roles[0].character) || '', photo: c.profile_path ? TMDB_IMG + 'w185' + c.profile_path : '' }));
  const crew = (credits && credits.crew) || [];
  const who = jobs => [...new Set(crew.filter(c => jobs.includes(c.job) || (c.jobs || []).some(j => jobs.includes(j.job))).map(c => c.name))].slice(0, 2).join(', ');
  let age = '';
  if (tv) { const c = ((d.content_ratings || {}).results || []).find(x => x.iso_3166_1 === 'FR') || ((d.content_ratings || {}).results || []).find(x => x.iso_3166_1 === 'BE'); age = c ? c.rating : ''; }
  else { const c = ((d.release_dates || {}).results || []).find(x => x.iso_3166_1 === 'FR'); age = c ? (c.release_dates.find(x => x.certification) || {}).certification || '' : ''; }
  const out = {
    title: d.title || d.name, tagline: d.tagline || '', plot: d.overview || '', genre: (d.genres || []).map(g => g.name).slice(0, 3).join(', '),
    runtime: tv ? '' : fmtDur((d.runtime || 0) * 60), rating: d.vote_average || 0, year: +(String(d.release_date || d.first_air_date || '').slice(0, 4)) || 0,
    backdrop: d.backdrop_path ? TMDB_IMG + 'w1280' + d.backdrop_path : '', cast,
    director: tv ? (d.created_by || []).map(c => c.name).slice(0, 2).join(', ') : who(['Director']),
    writer: tv ? '' : who(['Screenplay', 'Writer', 'Novel']), age: /^(U|TP|0|Tous publics|ALL)$/i.test(age) ? 'Tous publics' : age ? '-' + String(age).replace(/\D/g, '') : '',
    seasons: tv ? d.number_of_seasons : 0, src: 'TMDB',
    trailer: (((d.videos || {}).results || []).filter(v => v.site === 'YouTube' && (v.type === 'Trailer' || v.type === 'Teaser'))
      .sort((a, b) => (b.iso_639_1 === 'fr') - (a.iso_639_1 === 'fr') || (b.type === 'Trailer') - (a.type === 'Trailer'))[0] || {}).key || '',
  };
  T.tmdbCache.set(k, out);
  return out;
}

// ---------- TVmaze (séries, sans clé) ----------
const stripHtml = h => String(h || '').replace(/<[^>]+>/g, ' ').replace(/&amp;/g, '&').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/\s{2,}/g, ' ').trim();
async function tvmazeFor(sr) {
  const k = 'mz|' + keyOf(sr);
  if (T.tmdbCache.has(k)) return T.tmdbCache.get(k);
  const url = 'https://api.tvmaze.com/singlesearch/shows?q=' + encodeURIComponent(cleanTitle(sr.name)) + '&embed=cast';
  let r;
  try { r = await fetch(url); } catch { r = await fetch(proxied(url)).catch(() => null); }
  if (!r || !r.ok) { T.tmdbCache.set(k, null); return null; }
  const d = await r.json();
  const cast = ((d._embedded || {}).cast || []).slice(0, 8).map(c => ({ name: (c.person || {}).name || '', role: (c.character || {}).name || '',
    photo: (c.person && c.person.image && c.person.image.medium) || (c.character && c.character.image && c.character.image.medium) || '' }));
  const out = { title: d.name, plot: '', plotEn: stripHtml(d.summary), genre: '', rating: (d.rating || {}).average || 0,
    year: +(String(d.premiered || '').slice(0, 4)) || 0, cast, src: 'TVmaze', backdrop: '', tagline: '', age: '', director: '', writer: '' };
  T.tmdbCache.set(k, out);
  return out;
}

// ---------- écrans ----------
const screens = {};
function show(name, arg, push, focusKey) {
  if (push) T.stack.push({ ...T.screen, focus: saveFocus() });
  T.screen = { name, arg };
  T.items = []; heroTok++;
  $$('#tvRail [data-go]').forEach(b => b.classList.toggle('on', b.dataset.go === (name === 'fiche' ? (arg.type === 'series' ? 'series' : 'movie') : name)));
  const rv = $t('#recView'); if (rv && rv.parentNode === main) document.getElementById('mainCol').appendChild(rv);
  (screens[name] || screens.home)(arg);
  restoreFocus(focusKey);
}
T.show = show;
function saveFocus() {
  const a = document.activeElement;
  if (!a || !main.contains(a)) return T.lastMain || null;
  const row = a.closest('.tv-row');
  if (a.closest('#tvGrid')) return { k: a.dataset.k || '', row: -1, idx: [...a.parentNode.children].indexOf(a), grid: true };
  return { k: a.dataset.k || a.dataset.go || a.dataset.g || a.dataset.ch || '', row: row ? +row.dataset.row : -1, idx: row ? [...a.parentNode.children].indexOf(a) : -1 };
}
function restoreFocus(f) {
  setTimeout(() => {
    if (document.querySelector('dialog[open]')) return;
    let el = null;
    if (f && f.k) {
      const box = main.querySelector('.tvrows');
      if (box && f.row >= 0) {
        growRows(box, f.row + 1);
        const r = box.querySelector(`.tv-row[data-row="${f.row}"]`); if (r) growItems(r, f.idx + 1);
      }
      if (f.grid && $t('#tvGrid')) { while (grid.shown <= f.idx && grid.cat && grid.shown < grid.cat.items.length) growGrid(GRID_STEP); }
      el = $$('[data-k],[data-ch],[data-g]', main).find(x => (x.dataset.k || x.dataset.ch || x.dataset.g) === f.k) || null;
      if (!el && box && f.row >= 0) { const r = box.querySelector(`.tv-row[data-row="${f.row}"]`); if (r) el = r.querySelector('.tv-items').children[Math.max(0, Math.min(f.idx, r.querySelector('.tv-items').children.length - 1))]; }
    }
    el = el || main.querySelector('[data-first]') || main.querySelector('.tv-items > *, .lvch, .kk, .tvbtn, button');
    if (el) focusEl(el); else (rail.querySelector('.on') || rail.querySelector('button')).focus();
  }, 0);
}
T.restore = () => restoreFocus(T.lastMain);

// ----- Accueil -----
function resumeItems(cat) {
  const byUrl = new Map();
  if (!cat || cat === 'movie') data.movie.forEach(m => byUrl.set(m.url, m));
  if (!cat || cat === 'series') data.series.forEach(s => (s.episodes || []).forEach(e => byUrl.set(e.url, e)));
  return Object.entries(resumeMap).filter(([u, r]) => !u.startsWith('series:') && !r.done && r.pos > 30)
    .sort((a, b) => b[1].t - a[1].t).map(([u, r]) => {
      const m = byUrl.get(u);
      if (m) return visible(m.type === 'episode' ? m.parent : m) ? m : null;
      if (cat) return null;
      return { type: 'movie', name: r.name || 'Vidéo', url: u, logo: '' };
    }).filter(Boolean).slice(0, 20);
}
const recent = c => data[c].filter(x => visible(x)).sort((a, b) => (b.added || 0) - (a.added || 0) || a.order - b.order).slice(0, 40);
screens.home = () => {
  if (!curAcc() && !data.live.length && !data.movie.length && !data.series.length) {
    main.innerHTML = `<div class="tvscreen"><div class="tvempty"><h1 class="hd"><span style="color:#4F9DFF">TV</span>oilà</h1>
      Ajoute ton abonnement (Xtream Codes, playlist M3U ou portail MAC) pour retrouver tes chaînes, tes films et tes séries.<br>
      <button class="tvbtn pri" data-first onclick="TVUI.qr()">📱 Ajouter avec mon téléphone</button><button class="tvbtn" onclick="openLoad()">⌨ Saisir avec la télécommande</button></div></div>`;
    return;
  }
  const rows = [];
  const res = resumeItems(); if (res.length) rows.push({ id: 'res', title: 'Reprendre', kind: 'wide', items: res });
  const fl = data.live.filter(x => favs.has(favKey(x)) && visible(x));
  rows.push(fl.length ? { id: 'flive', title: 'Mes chaînes', kind: 'live', items: fl } : { id: 'live', title: 'Chaînes en direct', kind: 'live', items: data.live.filter(visible).slice(0, 40) });
  const fm = [...data.movie, ...data.series].filter(x => favs.has(favKey(x)) && visible(x));
  if (fm.length) rows.push({ id: 'fav', title: 'Mes favoris', kind: 'poster', items: fm });
  const rm = recent('movie'); if (rm.length) rows.push({ id: 'nm', title: 'Films ajoutés récemment', kind: 'poster', items: rm });
  const rs = recent('series'); if (rs.length) rows.push({ id: 'ns', title: 'Séries ajoutées récemment', kind: 'poster', items: rs });
  main.innerHTML = `<div class="tvscreen">${heroHtml()}<div class="tvrows"></div></div>`;
  mountRows(main.querySelector('.tvrows'), rows.filter(r => r.items.length));
  if (!main.querySelector('.tv-row')) main.querySelector('.tvrows').innerHTML = '<div class="tvempty">Chargement de ta playlist…</div>';
  watchEpgTiles();
};

// ----- Films / Séries : une rangée par catégorie -----
// Films / Séries : catégories à gauche (épinglées en premier), grille d'affiches à droite
T.catSel = { movie: null, series: null };
const COLS = 7, GRID_STEP = 42;
let grid = { c: null, cat: null, shown: 0 };
function catList(c) {
  const pins = ((cfg.pinned || {})[c] || []);
  const byAdded = (a, b) => (b.added || 0) - (a.added || 0) || a.order - b.order;
  const groups = new Map();
  for (const it of data[c]) { if (isHidden(c, it.group)) continue; if (!groups.has(it.group)) groups.set(it.group, []); groups.get(it.group).push(it); }
  const mk = (g, list) => isLocked(c, g) && !unlocked.has(c + '|' + g)
    ? { id: 'g:' + g, title: g, g, lock: true, items: [], n: list.length }
    : { id: 'g:' + g, title: g, g, items: list.sort(byAdded), n: list.length, pinned: pins.includes(g) };
  const pinned = pins.filter(g => groups.has(g)).map(g => mk(g, groups.get(g)));
  const specials = [];
  const res = resumeItems(c); if (res.length) specials.push({ id: 'res', title: 'Reprendre', icon: '⏯', items: res, n: res.length, resume: true });
  const fv = data[c].filter(x => favs.has(favKey(x)) && visible(x)); if (fv.length) specials.push({ id: 'fav', title: 'Mes favoris', icon: '★', items: fv, n: fv.length });
  const rc = recent(c); if (rc.length && rc.some(x => x.added)) specials.push({ id: 'new', title: 'Ajoutés récemment', icon: '✦', items: rc, n: rc.length });
  const others = [...groups.keys()].filter(g => !pins.includes(g)).map(g => mk(g, groups.get(g)));
  return { pinned, specials, others };
}
function catalog(c) {
  const L = catList(c), all = [...L.pinned, ...L.specials, ...L.others];
  if (!all.length) { main.innerHTML = `<div class="tvscreen"><div class="tvempty">${data[c].length ? 'Toutes les catégories sont masquées (Réglages).' : 'Rien dans cette catégorie.'}</div></div>`; return; }
  const sel = all.find(x => x.id === T.catSel[c]) || L.pinned[0] || L.specials.find(x => x.id === 'new') || all[0];
  T.catSel[c] = sel.id; T.catAll = all;
  const btn = x => `<button class="cg ${x === sel ? 'on' : ''}" ${x === sel ? 'data-first' : ''} data-cg="${esc(x.id)}" data-g="cat|${esc(x.id)}">${x.pinned ? '<i class="pin">📌</i>' : x.lock ? '<i>🔒</i>' : x.icon ? `<i>${x.icon}</i>` : ''}<span class="n">${esc(x.title)}</span><small>${x.n}</small></button>`;
  main.innerHTML = `<div class="tvscreen tvcat">${heroHtml()}<div class="cgbody">
    <div class="cgcol" id="cgCol">
      ${L.pinned.length ? `<div class="cglab">ÉPINGLÉES</div>${L.pinned.map(btn).join('')}<div class="cgsep"></div>` : ''}
      ${L.specials.map(btn).join('')}${L.specials.length ? '<div class="cgsep"></div>' : ''}
      ${L.others.map(btn).join('')}
      <div class="cghint">Appui long sur OK : épingler une catégorie</div>
    </div>
    <div class="cggrid"><div class="cghead" id="cgHead"></div><div class="gwrap" id="gWrap"><div class="tvgrid" id="tvGrid"></div></div></div>
  </div><div class="tvtoast" id="tvToast"></div></div>`;
  $t('#cgCol').onclick = e => { const b = e.target.closest('.cg'); if (b) enterCat(b); };
  $t('#cgCol').addEventListener('focusin', e => { const b = e.target.closest('.cg'); if (!b) return; clearTimeout(catalog.t); catalog.t = setTimeout(() => pickCat(c, b.dataset.cg), 300); });
  drawGrid(c, sel);
}
function pickCat(c, id) {
  if (T.catSel[c] === id && grid.cat && grid.cat.id === id) return;
  const x = (T.catAll || []).find(y => y.id === id); if (!x) return;
  T.catSel[c] = id;
  $$('#cgCol .cg').forEach(b => b.classList.toggle('on', b.dataset.cg === id));
  drawGrid(c, x);
}
async function enterCat(b) {
  const c = T.screen.name; clearTimeout(catalog.t);
  const x = (T.catAll || []).find(y => y.id === b.dataset.cg); if (!x) return;
  if (x.lock) {
    if (!(await checkPin('Cette catégorie est verrouillée.'))) return;
    unlocked.add(c + '|' + x.g); T.catSel[c] = x.id; show(c, null, false, { k: 'cat|' + x.id, row: -1, idx: -1 });
    setTimeout(() => { const t = $t('#tvGrid .tvt'); if (t) focusEl(t); }, 60);
    return;
  }
  pickCat(c, x.id);
  const t = $t('#tvGrid .tvt'); if (t) focusEl(t);
}
function drawGrid(c, x) {
  grid = { c, cat: x, shown: 0 };
  $t('#cgHead').innerHTML = `<b>${esc(x.title)}</b><small>${x.lock ? 'catégorie verrouillée' : x.n + (c === 'movie' ? ' film' : ' série') + (x.n > 1 ? 's' : '') + (x.id.startsWith('g:') || x.id === 'new' ? " · triés par date d'ajout" : '')}</small>`;
  $t('#gWrap').scrollTop = 0;
  $t('#tvGrid').innerHTML = x.lock ? `<button class="tvt tvk" data-lock="${esc(c + '|' + x.g)}" data-k="lock|${esc(x.g)}"><span class="im">🔒 OK pour ouvrir<br>avec le code parental</span><span class="t">${esc(x.g)}</span></button>` : '';
  if (!x.lock) { growGrid(GRID_STEP); const a = document.activeElement; if (x.items[0] && !(a && a.closest && a.closest('#tvGrid'))) setHero(x.items[0]); }
}
function growGrid(n) {
  const box = $t('#tvGrid'); if (!box || !grid.cat) return;
  const to = Math.min(grid.cat.items.length, grid.shown + n);
  box.insertAdjacentHTML('beforeend', grid.cat.items.slice(grid.shown, to).map(it => tile(it, 'poster', 'grid' + grid.cat.id).replace('class="tvt tvp"', `class="tvt tvp" ${grid.cat.resume ? 'data-resume="1"' : ''}`)).join(''));
  grid.shown = to;
}
function togglePin(b) {
  const c = T.screen.name, id = b.dataset.cg || '';
  if (!id.startsWith('g:')) return toast('Seules les catégories du fournisseur peuvent être épinglées');
  const g = id.slice(2);
  cfg.pinned = cfg.pinned || {}; const l = cfg.pinned[c] = (cfg.pinned[c] || []).filter(x => x !== g);
  const was = ((T.catAll || []).find(y => y.id === id) || {}).pinned;
  if (!was) l.unshift(g);
  saveCfg();
  show(c, null, false, { k: 'cat|' + id, row: -1, idx: -1 });
  setTimeout(() => toast(was ? '« ' + g + ' » n\'est plus épinglée' : '📌 « ' + g + ' » épinglée en haut de la liste'), 50);
}
function toast(m) {
  const t = $t('#tvToast'); if (!t) return;
  t.textContent = m; t.classList.add('on'); clearTimeout(toast.t); toast.t = setTimeout(() => t.classList.remove('on'), 2600);
}
screens.movie = () => catalog('movie');
screens.series = () => catalog('series');

// ----- Favoris -----
screens.fav = () => {
  const rows = [];
  for (const [c, t, k] of [['live', 'Chaînes', 'live'], ['movie', 'Films', 'poster'], ['series', 'Séries', 'poster']]) {
    const l = data[c].filter(x => favs.has(favKey(x)) && visible(x)); if (l.length) rows.push({ id: 'f' + c, title: t, kind: k, items: l });
  }
  if (!rows.length) {
    main.innerHTML = `<div class="tvscreen"><div class="tvempty"><h1 class="hd">⭐ Pas encore de favoris</h1>
      Ouvre un film ou une série et appuie sur l'étoile ☆ de la fiche.<br>Pour une chaîne : <b>appui long sur OK</b> (ou touche Menu), puis « Ajouter aux favoris ».</div></div>`;
    return;
  }
  main.innerHTML = `<div class="tvscreen">${heroHtml()}<div class="tvrows"></div></div>`;
  mountRows(main.querySelector('.tvrows'), rows);
  watchEpgTiles();
};

// ----- Enregistrements : on reprend la vue existante -----
screens.rec = () => {
  main.innerHTML = '';
  const rv = $t('#recView'); main.appendChild(rv); renderRecView();
};

// ----- Fiche film / série -----
screens.fiche = it => {
  const tv = it.type === 'series';
  main.innerHTML = `<div class="tvscreen tvfiche ${tv ? 'series' : ''}">
    <div class="fbg ${it.logo ? 'poster' : ''}" style="${bgUrl(it.logo)}"></div><div class="fshade"></div>
    <div class="fwrap">
      <div class="crumb"><b><i>TV</i>oilà</b> / ${tv ? 'Séries' : 'Films'}</div>
      <h1 class="hd">${esc(it.name)}</h1>
      <div class="tvmeta" id="fMeta"></div>
      <p class="tagl" id="fTag"></p>
      <div class="plot" id="fPlot"></div>
      <div class="cred" id="fCred"></div>
      ${tv ? '' : '<div class="pg" id="fPg"></div>'}
      <section class="tv-row fbtns"><div class="tv-items" id="fBtns"></div></section>
      ${tv ? `<section class="tv-row seas"><div class="tv-items" id="fSeas"><span style="font-size:1.4rem;color:#8D96AA">Chargement des épisodes…</span></div></section>
              <section class="tv-row eps"><div class="tv-items" id="fEps"></div></section>` : '<div class="castsec" id="fCast"></div>'}
    </div>
    ${tv ? '<div class="castside" id="fCast"></div>' : ''}
    <div class="tmdbm" id="fTmdb" hidden></div>
  </div>`;
  ficheButtons(it);
  ficheInfo(it, null, null);
  const tok = heroTok;
  (async () => {
    const info = await providerInfo(it).catch(() => null);
    if (tok !== heroTok) return;
    ficheInfo(it, info, null);
    if (tv) ficheSeasons(it);
    ficheButtons(it, true);
    let tm = await tmdbFor(it, info).catch(() => null);
    if (tok !== heroTok) return;
    if (tv && !(tm && tm.cast && tm.cast.length)) {   // séries : photos des acteurs par TVmaze si TMDB n'en donne pas
      const mz = await tvmazeFor(it).catch(() => null);
      if (tok !== heroTok) return;
      if (mz) tm = tm ? { ...tm, cast: mz.cast, src: 'TMDB · TVmaze' } : { ...mz, plot: (info && info.plot) ? '' : mz.plotEn };
    }
    if (!tm) return;
    ficheInfo(it, info, tm);
    ficheButtons(it, true);
  })();
};
function ficheInfo(it, info, tm) {
  info = info || {}; tm = tm || {};
  const tv = it.type === 'series';
  const rating = tm.rating || it.rating || info.rating;
  const parts = [tm.age ? `<span class="age">${esc(tm.age)}</span>` : '', tm.year || it.year || info.year || '',
    tv ? (it.episodes ? new Set(it.episodes.map(e => e.season)).size + ' saison' + (new Set(it.episodes.map(e => e.season)).size > 1 ? 's' : '') : '') : (tm.runtime || info.runtime),
    esc(tm.genre || info.genre || it.group), rating ? `<span class="star">★ ${ratingTxt(rating)}</span>` : ''];
  const q = (it.name.match(/\b(4K|UHD|FHD|HD|MULTI|VOSTFR|VF)\b/gi) || []).slice(0, 2).map(x => `<span class="tag">${esc(x.toUpperCase())}</span>`).join(' ');
  $t('#fMeta').innerHTML = metaHtml(parts) + (q ? ' ' + q : '');
  $t('#fTag').textContent = tm.tagline || '';
  const plot = tm.plot || info.plot || '';
  const pl = $t('#fPlot');
  pl.textContent = plot || (it.added ? 'Ajouté ' + ago(it.added).replace(/^ajouté /, '') + '.' : '');
  pl.removeAttribute('tabindex'); pl.onclick = null;
  requestAnimationFrame(() => {
    if (pl.scrollHeight > pl.clientHeight + 4) {
      pl.tabIndex = 0; pl.title = 'OK pour lire la suite';
      pl.onclick = () => { $t('#dTextT').textContent = it.name; $t('#dTextB').textContent = plot; dText.showModal(); setTimeout(() => $t('#dTextB').focus(), 30); };
    }
  });
  const cr = [];
  const dir = tm.director || info.director, wr = tm.writer;
  if (dir) cr.push(`${tv ? 'Créée par' : 'Réalisé par'} <b>${esc(dir)}</b>${wr ? ` · Scénario <b>${esc(wr)}</b>` : ''}`);
  const actors = tm.cast && tm.cast.length ? null : info.cast;
  if (actors) cr.push(`Avec <b>${esc(String(actors).split(',').slice(0, 4).join(', '))}</b>`);
  $t('#fCred').innerHTML = cr.join('<br>');
  if (tm.backdrop) { const b = main.querySelector('.fbg'); b.className = 'fbg'; b.style.backgroundImage = `url('${tm.backdrop}')`; }
  else if (info.backdrop) { const b = main.querySelector('.fbg'); b.className = 'fbg'; b.style.backgroundImage = `url('${img(info.backdrop)}')`; }
  const pg = $t('#fPg');
  if (pg) { const r = resumeOf(it); const p = pctOf(it); pg.innerHTML = p != null ? `<span class="tr"><i style="width:${p}%"></i></span><span>${leftTxt(r)}</span>` : r && r.done ? '<span>✓ Déjà vu</span>' : ''; }
  const cs = $t('#fCast');
  if (cs) cs.innerHTML = tm.cast && tm.cast.length ? `<h3>Distribution</h3><div class="cast">${tm.cast.slice(0, 8).map(c => `<div><span class="ph" style="${c.photo ? `background-image:url('${c.photo}')` : ''}">${c.photo ? '' : esc(c.name.split(' ').map(w => w[0]).join('').slice(0, 2))}</span><b>${esc(c.name)}</b><small>${esc(c.role)}</small></div>`).join('')}</div>` : '';
  const src = tm.src || '';
  $t('#fTmdb').hidden = !src;
  $t('#fTmdb').innerHTML = src ? src.split(' · ').map(x => `<i class="${x === 'TVmaze' ? 'mz' : ''}">${x}</i>`).join('') + `Infos et photos fournies par ${src.replace(' · ', ' et ')}` : '';
}
function nextEpisode(sr) {
  const eps = sr.episodes || []; if (!eps.length) return null;
  const r = resumeMap[seriesKey(sr)];
  let i = r ? eps.findIndex(e => title(e) === r.name) : -1;
  if (i >= 0) { const er = resumeOf(eps[i]); if (er && er.done && i < eps.length - 1) i++; return eps[i]; }
  return eps.find(e => !(resumeOf(e) || {}).done) || eps[0];
}
function ficheButtons(it, keepFocus) {
  const box = $t('#fBtns'); if (!box) return;
  const had = keepFocus && box.contains(document.activeElement) ? document.activeElement.dataset.b : null;
  const isFav = favs.has(favKey(it)), b = [];
  if (it.type === 'series') {
    const e = nextEpisode(it);
    if (e) { const r = resumeOf(e); b.push(['play', 'pri', `${svg('play')}${r && !r.done && r.pos > 30 ? 'Reprendre' : 'Lire'} S${e.season} · É${e.num}`]); }
    else b.push(['wait', 'pri', `${svg('play')}Lire`]);
  } else {
    const r = resumeOf(it);
    if (r && !r.done && r.pos > 30) { b.push(['resume', 'pri', `${svg('play')}Reprendre · ${hms(r.pos - 3)}`]); b.push(['start', 'rnd', svg('restart') + '<span class="lb">Depuis le début</span>']); }
    else b.push(['start', 'pri', `${svg('play')}Lire`]);
  }
  b.push(['fav', 'rnd' + (isFav ? ' gold' : ''), svg('fav') + `<span class="lb">${isFav ? 'Retirer des favoris' : 'Ajouter aux favoris'}</span>`]);
  const trailer = ((T.tmdbCache.get(keyOf(it)) || {}).trailer) || ((T.vodCache.get(keyOf(it)) || {}).trailer) || '';
  if (trailer && window.AndroidPlayer && AndroidPlayer.openYoutube) b.push(['trailer', 'rnd', svg('film') + '<span class="lb">Bande-annonce</span>']);
  if (it.type !== 'series') b.push(['dl', 'rnd', svg('down') + '<span class="lb">Télécharger</span>']);
  if (it.type !== 'series' && resumeOf(it)) b.push(['seen', 'rnd', svg('check') + `<span class="lb">${resumeOf(it).done ? 'Marquer non vu' : 'Marquer comme vu'}</span>`]);
  box.innerHTML = b.map(([k, c, h], i) => `<button class="fbt ${c}" data-b="${k}" ${i ? '' : 'data-first'}>${h}</button>`).join('');
  box.onclick = async e => {
    const x = e.target.closest('[data-b]'); if (!x) return;
    const k = x.dataset.b, r = resumeOf(it);
    if (k === 'resume') { it._startOverride = r.pos - 3; play(it); }
    else if (k === 'start') { it._startOverride = 0; play(it); }
    else if (k === 'play') { const ep = nextEpisode(it); if (ep) { const er = resumeOf(ep); ep._startOverride = er && !er.done && er.pos > 30 ? er.pos - 3 : 0; playEp(ep, it); } }
    else if (k === 'trailer') { if (trailer) AndroidPlayer.openYoutube(trailer); }
    else if (k === 'fav') { const f = favKey(it); favs.has(f) ? favs.delete(f) : favs.add(f); saveCfg(); ficheButtons(it, true); }
    else if (k === 'dl') { await post('/api/record/start', { name: title(it), url: it.url }); refreshRecs(); status('Téléchargement lancé'); x.querySelector('.lb').textContent = 'Téléchargement lancé ✓'; }
    else if (k === 'seen') { await saveResumeEntry(resumeKey(it), r.done ? -1 : (r.dur || 1), r.dur || 1, title(it)); ficheButtons(it, true); ficheInfo(it, T.vodCache.get(keyOf(it)), T.tmdbCache.get(keyOf(it))); }
  };
  if (had) { const n = box.querySelector(`[data-b="${had}"]`) || box.firstElementChild; focusEl(n); }
}
function playEp(ep, sr) {
  T.zap = null;
  play(ep);
}
function ficheSeasons(sr) {
  const eps = sr.episodes || [], seas = [...new Set(eps.map(e => e.season))];
  const box = $t('#fSeas'); if (!box) return;
  if (!eps.length) { box.innerHTML = '<span style="font-size:1.4rem;color:#8D96AA">Aucun épisode disponible.</span>'; return; }
  const cur = (nextEpisode(sr) || eps[0]).season;
  box.innerHTML = seas.map(s => `<button class="sbt ${s === cur ? 'on' : ''}" data-season="${s}">Saison ${s}</button>`).join('');
  box.onclick = e => { const b = e.target.closest('[data-season]'); if (b) pickSeason(sr, +b.dataset.season, true); };
  box.addEventListener('focusin', e => { const b = e.target.closest('[data-season]'); if (!b) return; clearTimeout(box._t); box._t = setTimeout(() => pickSeason(sr, +b.dataset.season), 250); });
  pickSeason(sr, cur);
}
function pickSeason(sr, s, focus) {
  $$('#fSeas .sbt').forEach(b => b.classList.toggle('on', +b.dataset.season === s));
  const list = (sr.episodes || []).filter(e => e.season === s), nx = nextEpisode(sr);
  const box = $t('#fEps');
  box.innerHTML = list.map(e => {
    const i = reg(e), r = resumeOf(e), p = pctOf(e);
    return `<button class="tvt tve" data-tv="${i}" data-k="ep|${esc(e.url)}" ${e === nx ? 'data-nx' : ''}><span class="im" style="${bgUrl(e.logo)}">
      ${r && r.done ? '<span class="ck">✓</span>' : ''}${p != null ? `<span class="bar"><i style="width:${p}%"></i></span>` : ''}</span>
      <span class="t"><span style="overflow:hidden;text-overflow:ellipsis">${e.num ? e.num + ' · ' : ''}${esc(e.name.replace(sr.name, '').replace(/^[\s\-–:|]*(S\d+\s*E\d+)?[\s\-–:|]*/i, '') || 'Épisode ' + e.num)}</span>${e.dur ? `<small>${fmtDur(e.dur)}</small>` : ''}</span>
      ${e.plot ? `<span class="d">${esc(e.plot)}</span>` : ''}</button>`;
  }).join('');
  const n = box.querySelector('[data-nx]'); if (n) box.dataset.last = [...box.children].indexOf(n);
  else delete box.dataset.last;
  if (focus) focusEl(box.querySelector('[data-nx]') || box.firstElementChild);
}

// ----- Guide TV (direct) -----
const PX = 0.6;            // rem par minute
const SPAN = 180;          // minutes affichées
let lv = { group: null, list: [], shown: 0, t0: 0 };
function liveGroups() {
  const gs = [...new Set(data.live.map(x => x.group))].filter(g => !isHidden('live', g));
  const out = [];
  if (data.live.some(x => favs.has(favKey(x)) && visible(x))) out.push(['★fav', '⭐ Mes chaînes']);
  out.push(['★all', 'Toutes les chaînes']);
  gs.forEach(g => out.push([g, (isLocked('live', g) && !unlocked.has('live|' + g) ? '🔒 ' : '') + g]));
  return out;
}
function liveList(g) {
  if (g === '★fav') return data.live.filter(x => favs.has(favKey(x)) && visible(x));
  if (g === '★all') return data.live.filter(visible);
  return data.live.filter(x => x.group === g && visible(x));
}
screens.live = arg => {
  const gs = liveGroups();
  if (!data.live.length) { main.innerHTML = `<div class="tvscreen"><div class="tvempty">Aucune chaîne en direct dans ta playlist.</div></div>`; return; }
  if (!lv.group || !gs.some(g => g[0] === lv.group)) lv.group = gs[0][0];
  main.innerHTML = `<div class="tvscreen tvlive">
    <section class="lvband"><div class="lg" id="lvLogo"></div><div class="tx"><span class="chn" id="lvCh"></span><h1 class="hd" id="lvT"></h1>
      <div class="tvmeta" id="lvM"></div><p id="lvD"></p></div></section>
    <div class="lvbody"><div class="lvgroups" id="lvG">${gs.map(([k, t]) => `<button class="lvg ${k === lv.group ? 'on' : ''}" data-g="${esc(k)}">${esc(t)}</button>`).join('')}<div class="cghint">Appui long sur OK sur une chaîne : favoris, programme, enregistrer</div></div>
      <div class="lvgrid"><div class="lvtimes" id="lvTimes"></div><div class="lvrows" id="lvRows"></div></div></div></div>`;
  $t('#lvG').onclick = e => { const b = e.target.closest('[data-g]'); if (b) pickGroup(b.dataset.g, true); };
  $t('#lvG').addEventListener('focusin', e => { const b = e.target.closest('[data-g]'); if (!b) return; clearTimeout(pickGroup.t); pickGroup.t = setTimeout(() => pickGroup(b.dataset.g), 300); });
  $t('#lvRows').onclick = e => { const b = e.target.closest('.lvch'); if (!b) return; const it = T.items[+b.dataset.tv]; T.zap = lv.list.slice(); play(it); };
  $t('#lvRows').addEventListener('focusin', e => { const b = e.target.closest('.lvch'); if (b) liveBand(T.items[+b.dataset.tv]); });
  drawLive();
};
async function pickGroup(g, enter) {
  if (g !== lv.group) {
    if (!g.startsWith('★') && isLocked('live', g) && !unlocked.has('live|' + g)) {
      if (!enter) return;
      if (!(await checkPin('Cette catégorie est verrouillée.'))) return;
      unlocked.add('live|' + g);
      const b = $t(`#lvG [data-g="${CSS.escape(g)}"]`); if (b) b.textContent = g;
    }
    lv.group = g;
    $$('#lvG .lvg').forEach(b => b.classList.toggle('on', b.dataset.g === g));
    drawLive();
  }
  if (enter) { const c = $t('#lvRows .lvch'); if (c) focusEl(c); }
}
function drawLive() {
  const now = Date.now() / 1000;
  lv.t0 = Math.floor(now / 1800) * 1800;
  lv.list = liveList(lv.group); lv.shown = 0;
  let th = '';
  for (let m = 0; m < SPAN; m += 30) th += `<span style="left:${m * PX}rem">${hm(lv.t0 + m * 60)}</span>`;
  $t('#lvTimes').innerHTML = th + `<i class="lvnow" style="left:${(now - lv.t0) / 60 * PX}rem"></i>`;
  $t('#lvRows').innerHTML = lv.list.length ? '' : '<div class="tvempty">Aucune chaîne dans cette catégorie.</div>';
  growLive(30);
  if (lv.list[0]) liveBand(lv.list[0]);
}
function growLive(n) {
  const box = $t('#lvRows'); if (!box) return;
  const to = Math.min(lv.list.length, lv.shown + n);
  box.insertAdjacentHTML('beforeend', lv.list.slice(lv.shown, to).map((it, j) => {
    const i = reg(it), num = lv.shown + j + 1;
    return `<div class="lvrow" data-sid="${it.sid || ''}"><button class="lvch tvt" data-tv="${i}" data-ch="${esc(it.url)}" ${num === 1 ? 'data-first' : ''}>
      <span class="lg" style="${it.logo ? `background-image:url('${esc(img(it.logo))}')` : ''}">${it.logo ? '' : 'TV'}</span>
      <span class="nm">${esc(it.name)}<small>${num}</small></span>${favs.has(favKey(it)) ? '<span class="fv">★</span>' : ''}</button>
      <div class="lvtl">${progs(it)}</div></div>`;
  }).join(''));
  lv.shown = to;
  watchEpgRows();
}
function progs(it) {
  const now = Date.now() / 1000, end = lv.t0 + SPAN * 60;
  const e = it.sid && epg[it.sid];
  if (!(xt || stk) || !it.sid) return `<div class="lvp none" style="left:0;right:0"><b>Programme non disponible</b></div>`;
  if (!e || !e.list) return `<div class="lvp none" style="left:0;right:0"><b>Chargement du programme…</b></div>`;
  const l = e.list.filter(p => p.stop > lv.t0 && p.start < end);
  if (!l.length) return `<div class="lvp none" style="left:0;right:0"><b>Pas d'informations sur le programme</b></div>`;
  const nowL = (now - lv.t0) / 60 * PX;
  return l.map(p => {
    const a = (Math.max(p.start, lv.t0) - lv.t0) / 60 * PX, b = (Math.min(p.stop, end) - lv.t0) / 60 * PX;
    return `<div class="lvp ${p.start <= now && p.stop > now ? 'now' : ''}" style="left:${a + .15}rem;width:${Math.max(1, b - a - .3)}rem"><b>${esc(p.title)}</b><small>${hm(p.start)} – ${hm(p.stop)}</small></div>`;
  }).join('') + `<i class="lvnow" style="left:${nowL}rem"></i>`;
}
function liveBand(it) {
  if (!it || !$t('#lvT')) return;
  $t('#lvLogo').style.backgroundImage = it.logo ? `url('${img(it.logo)}')` : '';
  $t('#lvLogo').textContent = it.logo ? '' : 'TV';
  $t('#lvCh').textContent = it.name;
  const n = it.sid ? epgNow(it.sid) : null, now = Date.now() / 1000;
  $t('#lvT').textContent = n && n.cur ? n.cur.title : it.name;
  $t('#lvM').innerHTML = n && n.cur ? metaHtml(['<span class="live">● En direct</span>', `${hm(n.cur.start)} – ${hm(n.cur.stop)}`,
    `<span class="tr"><i style="width:${Math.round(100 * (now - n.cur.start) / Math.max(1, n.cur.stop - n.cur.start))}%"></i></span>`, n.next ? 'Ensuite : ' + esc(n.next.title) + ' · ' + hm(n.next.start) : ''])
    : metaHtml(['<span class="live">● En direct</span>', esc(it.group)]);
  $t('#lvD').textContent = n && n.cur && n.cur.desc ? n.cur.desc : '';
  if (it.sid) queueEpg(it.sid);
}
// guide chargé petit à petit pour les chaînes visibles
const epgIO = 'IntersectionObserver' in window ? new IntersectionObserver(es => es.forEach(e => {
  if (e.isIntersecting) { epgIO.unobserve(e.target); const s = +e.target.dataset.sid; if (s) queueEpg(s); }
}), { rootMargin: '300px' }) : null;
function watchEpgRows() { if (epgIO) $$('#lvRows .lvrow[data-sid]:not([data-w])').forEach(r => { r.dataset.w = 1; if (r.dataset.sid) epgIO.observe(r); }); }
function watchEpgTiles() { if (epgIO) $$('.tvl .s[data-sid]', main).forEach(s => { if (s.dataset.sid) epgIO.observe(s); }); }
const _refresh = refreshEpgRows;
refreshEpgRows = sid => {
  _refresh(sid);
  $$(`#lvRows .lvrow[data-sid="${sid}"]`).forEach(r => { const b = r.querySelector('.lvch'); const it = T.items[+b.dataset.tv]; if (it) r.querySelector('.lvtl').innerHTML = progs(it); if (document.activeElement === b) liveBand(it); });
  $$(`.tvl .s[data-sid="${sid}"]`, main).forEach(s => { const n = epgNow(sid); s.textContent = n && n.cur ? n.cur.title : ' '; });
  const a = document.activeElement;
  if (a && a.dataset.tv && main.querySelector('.tvhero') && T.items[+a.dataset.tv] && T.items[+a.dataset.tv].sid == sid) setHero(T.items[+a.dataset.tv]);
};
setInterval(() => { if (T.screen.name === 'live' && $t('#lvRows')) { const now = Date.now() / 1000; if (Math.floor(now / 1800) * 1800 !== lv.t0) { const f = saveFocus(); drawLive(); restoreFocus(f); } else $$('#lvRows .lvrow').forEach(r => { const it = T.items[+r.querySelector('.lvch').dataset.tv]; if (it) r.querySelector('.lvtl').innerHTML = progs(it); }); } }, 60000);

// ----- Recherche avec clavier à l'écran -----
let sq = '';
screens.search = () => {
  const keys = 'abcdefghijklmnopqrstuvwxyz0123456789'.split('');
  main.innerHTML = `<div class="tvscreen tvsearch"><div class="tvkb"><div class="q" id="sQ">${esc(sq)}</div><div class="keys" id="sK">
    ${keys.map(k => `<button class="kk" data-key="${k}" ${k === 'a' ? 'data-first' : ''}>${k.toUpperCase()}</button>`).join('')}
    <button class="kk w2" data-key=" ">Espace</button><button class="kk w2" data-key="del">⌫</button><button class="kk w2" data-key="clr">Effacer</button></div></div>
    <div class="tvrows" id="sR" style="flex:1"></div></div>`;
  $t('#sK').onclick = e => {
    const b = e.target.closest('[data-key]'); if (!b) return;
    const k = b.dataset.key;
    sq = k === 'del' ? sq.slice(0, -1) : k === 'clr' ? '' : (sq + k).slice(0, 40);
    $t('#sQ').textContent = sq; clearTimeout(screens.search.t); screens.search.t = setTimeout(searchResults, 300);
  };
  searchResults();
};
function searchResults() {
  const box = $t('#sR'); if (!box) return;
  const q = sq.trim().toLowerCase();
  if (q.length < 2) { box._rows = null; box.innerHTML = `<div class="tvempty" style="margin-top:3rem">Tape au moins 2 lettres pour chercher une chaîne, un film ou une série.</div>`; return; }
  const rows = [];
  for (const [c, t, k] of [['live', 'Chaînes', 'live'], ['movie', 'Films', 'poster'], ['series', 'Séries', 'poster']]) {
    const res = []; for (const it of data[c]) { if (it.name.toLowerCase().includes(q) && visible(it)) { res.push(it); if (res.length >= 60) break; } }
    if (res.length) rows.push({ id: 's' + c, title: t, sub: res.length >= 60 ? '60+' : String(res.length), kind: k, items: res });
  }
  T.items = [];
  if (!rows.length) { box._rows = null; box.innerHTML = `<div class="tvempty" style="margin-top:3rem">Aucun résultat pour « ${esc(sq)} ».</div>`; return; }
  mountRows(box, rows); watchEpgTiles();
}

// ---------- actions sur les tuiles ----------
main.addEventListener('click', async e => {
  const lock = e.target.closest('[data-lock]');
  if (lock) {
    const [c, g] = lock.dataset.lock.split('|');
    if (await checkPin('Cette catégorie est verrouillée.')) { unlocked.add(c + '|' + g); const f = saveFocus(); show(T.screen.name, T.screen.arg, false, f); }
    return;
  }
  const t = e.target.closest('.tvt[data-tv]'); if (!t || t.classList.contains('lvch')) return;
  const it = T.items[+t.dataset.tv]; if (!it) return;
  if (t.closest('#fEps')) { playEp(it, it.parent); return; }
  if (it.type === 'live') { const row = t.closest('.tv-row'), box = row && row.closest('.tvrows'); T.zap = box && box._rows ? box._rows[+row.dataset.row].items.filter(x => x.type === 'live') : null; play(it); return; }
  if (t.dataset.resume) { const r = resumeOf(it); if (r && !r.done) it._startOverride = Math.max(0, r.pos - 3); T.zap = null; play(it); return; }
  if (it.type === 'movie' || it.type === 'series') { show('fiche', it, true); return; }
  T.zap = null; play(it);
});

// ---------- navigation à la télécommande ----------
function focusEl(el) {
  if (!el) return false;
  el.focus({ preventScroll: true });
  const items = el.closest('.tv-items'), row = el.closest('.tv-row'), box = el.closest('.tvrows');
  if (items && !el.closest('.fbtns, .seas')) {
    const pad = items.clientWidth * .04, l = el.offsetLeft - items.offsetLeft, r = l + el.offsetWidth;
    if (l - pad < items.scrollLeft) items.scrollLeft = Math.max(0, l - pad - 40);
    else if (r + pad > items.scrollLeft + items.clientWidth) items.scrollLeft = r + pad - items.clientWidth + 40;
    if (row) row.dataset.last = [...items.children].indexOf(el);
  }
  if (row && box) box.scrollTop = Math.max(0, row.offsetTop - 6);
  const eps = el.closest('#fEps'); if (eps) eps.dataset.last = [...eps.children].indexOf(el);
  const lr = el.closest('.lvrow'); if (lr) { const rows = $t('#lvRows'); const top = lr.offsetTop, h = lr.offsetHeight; if (top < rows.scrollTop + h) rows.scrollTop = Math.max(0, top - h); else if (top + h > rows.scrollTop + rows.clientHeight - h) rows.scrollTop = top + 2 * h - rows.clientHeight; }
  const gt = el.closest('#tvGrid > .tvt');
  if (gt) {
    const w = $t('#gWrap'), top = gt.offsetTop, h = gt.offsetHeight;
    if (top - w.scrollTop > w.clientHeight - h - 20) w.scrollTop = top - w.clientHeight + h + 40;
    else if (top < w.scrollTop + 10) w.scrollTop = Math.max(0, top - 20);
    const i = [...gt.parentNode.children].indexOf(gt); if (i > grid.shown - 2 * COLS) growGrid(GRID_STEP);
  }
  const cg = el.closest('.cg'); if (cg) { const col = $t('#cgCol'); if (cg.offsetTop < col.scrollTop + 60) col.scrollTop = Math.max(0, cg.offsetTop - 60); else if (cg.offsetTop + cg.offsetHeight > col.scrollTop + col.clientHeight - 60) col.scrollTop = cg.offsetTop + cg.offsetHeight - col.clientHeight + 60; }
  const lg = el.closest('.lvg'); if (lg) { const g = $t('#lvG'); if (lg.offsetTop < g.scrollTop + 40) g.scrollTop = lg.offsetTop - 40; else if (lg.offsetTop + lg.offsetHeight > g.scrollTop + g.clientHeight - 40) g.scrollTop = lg.offsetTop + lg.offsetHeight - g.clientHeight + 40; }
  if (main.contains(el)) T.lastMain = saveFocus();
  if (el.dataset.tv !== undefined && main.querySelector('.tvhero')) setHero(T.items[+el.dataset.tv]);
  if (row && box && items) { growItems(row, [...items.children].indexOf(el)); growRows(box, +row.dataset.row); }
  return true;
}
function rowStep(el, dir) {
  const row = el.closest('.tv-row'), scope = row.closest('.tvrows') || main;
  const rows = $$('.tv-row', scope).filter(r => r.querySelector('.tv-items').children.length && isShown(r));
  // fiche : boutons, saisons et épisodes sont aussi des rangées
  const i = rows.indexOf(row), tgt = rows[dir === 'ArrowDown' ? i + 1 : i - 1];
  if (!tgt) return false;
  const items = [...tgt.querySelector('.tv-items').children].filter(x => x.matches('button'));
  if (!items.length) return false;
  const last = tgt.querySelector('.tv-items').dataset.last ?? tgt.dataset.last;
  let pick = last !== undefined ? items[+last] : null;
  if (!pick) { const x = el.getBoundingClientRect().left; pick = items.reduce((b, c) => Math.abs(c.getBoundingClientRect().left - x) < Math.abs(b.getBoundingClientRect().left - x) ? c : b, items[0]); }
  return focusEl(pick);
}
function nav(dir, el) {
  if (rail.contains(el)) {
    const bs = $$('button', rail), i = bs.indexOf(el);
    if (dir === 'ArrowDown' && bs[i + 1]) bs[i + 1].focus();
    else if (dir === 'ArrowUp' && bs[i - 1]) bs[i - 1].focus();
    else if (dir === 'ArrowRight') T.restore();
    return;
  }
  // Films / Séries : colonne de catégories et grille
  if (el.classList.contains('cg')) {
    const bs = $$('#cgCol .cg'), i = bs.indexOf(el);
    if (dir === 'ArrowDown' && bs[i + 1]) focusEl(bs[i + 1]);
    else if (dir === 'ArrowUp' && bs[i - 1]) focusEl(bs[i - 1]);
    else if (dir === 'ArrowRight') enterCat(el);
    else if (dir === 'ArrowLeft') toRail();
    return;
  }
  if (el.closest('#tvGrid')) {
    const ts = [...$t('#tvGrid').children], i = ts.indexOf(el);
    if (dir === 'ArrowLeft') { if (i % COLS === 0) focusEl($t('#cgCol .cg.on') || $t('#cgCol .cg')); else focusEl(ts[i - 1]); }
    else if (dir === 'ArrowRight') { if (i % COLS < COLS - 1 && ts[i + 1]) focusEl(ts[i + 1]); }
    else if (dir === 'ArrowUp') { if (ts[i - COLS]) focusEl(ts[i - COLS]); }
    else if (dir === 'ArrowDown') {
      if (i + COLS >= ts.length && grid.shown < (grid.cat ? grid.cat.items.length : 0)) growGrid(GRID_STEP);
      const t2 = [...$t('#tvGrid').children];
      if (t2[i + COLS]) focusEl(t2[i + COLS]);
      else if (Math.floor((t2.length - 1) / COLS) > Math.floor(i / COLS)) focusEl(t2[t2.length - 1]);
    }
    return;
  }
  // guide TV
  if (el.classList.contains('lvg')) {
    const bs = $$('#lvG .lvg'), i = bs.indexOf(el);
    if (dir === 'ArrowDown' && bs[i + 1]) focusEl(bs[i + 1]);
    else if (dir === 'ArrowUp' && bs[i - 1]) focusEl(bs[i - 1]);
    else if (dir === 'ArrowRight') { clearTimeout(pickGroup.t); pickGroup(el.dataset.g, true); }
    else if (dir === 'ArrowLeft') toRail();
    return;
  }
  if (el.classList.contains('lvch')) {
    const rows = $$('#lvRows .lvch'), i = rows.indexOf(el);
    if (dir === 'ArrowDown') { if (i >= rows.length - 5) growLive(30); const r2 = $$('#lvRows .lvch'); if (r2[i + 1]) focusEl(r2[i + 1]); }
    else if (dir === 'ArrowUp') { if (rows[i - 1]) focusEl(rows[i - 1]); }
    else if (dir === 'ArrowLeft') focusEl($t('#lvG .lvg.on') || $t('#lvG .lvg'));
    return;
  }
  // rangées
  const items = el.closest('.tv-items');
  if (items && el.closest('.tv-row')) {
    const kids = [...items.children].filter(x => x.matches('button')), i = kids.indexOf(el);
    if (dir === 'ArrowRight') { if (kids[i + 1]) focusEl(kids[i + 1]); return; }
    if (dir === 'ArrowLeft') {
      if (kids[i - 1]) return void focusEl(kids[i - 1]);
      if (el.closest('.tvsearch')) return void focusEl($t('#sK [data-key="f"]') || $t('#sK .kk'));
      return toRail();
    }
    if (rowStep(el, dir)) return;
    if (dir === 'ArrowUp') { const p = $t('#fPlot[tabindex]'); if (p && el.closest('.fbtns')) return void p.focus(); }
    return;
  }
  // le reste (clavier de recherche, résumé, boutons) : déplacement selon la position à l'écran
  if (el.id === 'fPlot') { if (dir === 'ArrowDown') { const b = $t('#fBtns button'); if (b) focusEl(b); } else if (dir === 'ArrowLeft') toRail(); return; }
  if (el.classList.contains('kk') && dir === 'ArrowRight') {
    const ks = $$('#sK .kk'), r = el.getBoundingClientRect();
    const right = ks.some(k => { const q = k.getBoundingClientRect(); return q.left > r.right - 2 && Math.abs(q.top - r.top) < r.height / 2; });
    if (!right) { const t = $t('#sR .tv-items > button'); if (t) return void focusEl(t); }
  }
  if (!moveFocus(dir, main) && dir === 'ArrowLeft') toRail();
  else { const a = document.activeElement; if (a && main.contains(a)) T.lastMain = saveFocus(); }
}
function toRail() {
  T.lastMain = saveFocus();
  (rail.querySelector('button.on') || rail.querySelector('button')).focus();
}
const ARROWS = ['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'];
let cgDown = null;
document.addEventListener('keydown', e => {
  const el = document.activeElement;
  if (e.key !== 'Enter' || !el || !el.classList || !el.classList.contains('cg') || document.querySelector('dialog[open]')) return;
  e.preventDefault(); e.stopImmediatePropagation();
  if (cgDown) return;
  cgDown = { el, t: setTimeout(() => { if (cgDown) { cgDown.long = true; togglePin(el); } }, 650) };
}, true);
document.addEventListener('keyup', e => {
  if (e.key !== 'Enter' || !cgDown) return;
  const d = cgDown; cgDown = null; clearTimeout(d.t); e.preventDefault();
  if (!d.long && document.contains(d.el)) d.el.click();
}, true);
document.addEventListener('contextmenu', e => { const b = e.target.closest && e.target.closest('.cg'); if (b) { e.preventDefault(); togglePin(b); } });
const _oof = window.openOptionsFocused;
window.openOptionsFocused = () => { const a = document.activeElement; if (a && a.classList && a.classList.contains('cg')) return togglePin(a); if (_oof) _oof(); };
document.addEventListener('keydown', e => {
  if (document.querySelector('dialog[open]')) return;
  const el = document.activeElement;
  if (ARROWS.includes(e.key)) {
    e.preventDefault(); e.stopImmediatePropagation();
    if (!el || el === document.body || !document.getElementById('tv').contains(el)) return T.restore();
    nav(e.key, el);
  } else if ((e.key === 'Escape' || e.key === 'BrowserBack' || e.key === 'GoBack') && !window.AndroidPlayer) {
    e.preventDefault(); window.appBack();
  } else if (e.key === 'Enter' && el && el.id === 'fPlot') { e.preventDefault(); el.click(); }
}, true);
// après une fenêtre (options, code, réglages…), le focus revient où il était
$$('dialog').forEach(d => d.addEventListener('close', () => setTimeout(() => {
  if (document.querySelector('dialog[open]')) return;
  const a = document.activeElement;
  if (a && a !== document.body && document.getElementById('tv').contains(a)) return;
  if (T.screen.name === 'fiche') { const it = T.screen.arg; ficheButtons(it); }
  T.restore();
}, 40)));

// ---------- Retour : toujours un seul cran ----------
window.appBack = () => {
  const d = [...document.querySelectorAll('dialog[open]')].pop();
  if (d) { if (d.id !== 'dProg' || !$('pCancel')) d.close(); return true; }
  if (rail.contains(document.activeElement)) { T.restore(); return true; }
  if (document.activeElement && document.activeElement.closest && document.activeElement.closest('#tvGrid')) { focusEl($t('#cgCol .cg.on') || $t('#cgCol .cg')); return true; }
  if (T.stack.length) { const s = T.stack.pop(); show(s.name, s.arg, false, s.focus); return true; }
  if (T.screen.name !== 'home') { show('home'); return true; }
  const box = main.querySelector('.tvrows'), first = box && box.querySelector('.tv-row .tv-items > button');
  if (first && document.activeElement !== first && box.scrollTop > 0) { focusEl(first); return true; }
  return false;
};

// ---------- retour du lecteur : on rafraîchit sans perdre sa place ----------
window.appResumed = async () => {
  await loadResume();
  const f = T.lastMain || saveFocus();
  if (T.screen.name === 'fiche') { const it = T.screen.arg; ficheButtons(it); if (it.type === 'series') { const s = $t('#fSeas .sbt.on'); pickSeason(it, s ? +s.dataset.season : 1); } ficheInfo(it, T.vodCache.get(keyOf(it)), T.tmdbCache.get(keyOf(it))); restoreFocus(f); return; }
  if (T.screen.name === 'live' || T.screen.name === 'rec' || T.screen.name === 'search') { restoreFocus(f); return; }
  show(T.screen.name, T.screen.arg, false, f);
};

// ---------- quand la playlist change ----------
const _home = renderHome;
renderHome = function () {
  _home.apply(this, arguments);
  clearTimeout(renderHome.t);
  renderHome.t = setTimeout(() => {
    const a = document.getElementById('tvAcct'), acc = curAcc(); if (a) a.textContent = acc ? (acc.name || acc.user || 'Mon abonnement') : '';
    if (['home', 'movie', 'series', 'live', 'fav'].includes(T.screen.name)) {
      const inMain = main.contains(document.activeElement);
      show(T.screen.name, T.screen.arg, false, inMain ? saveFocus() : null);
      if (!inMain && rail.contains(document.activeElement)) setTimeout(() => rail.querySelector('button.on') && rail.querySelector('button.on').focus(), 10);
    }
  }, 50);
};
const _upd = updateAcctCard;
updateAcctCard = function () { _upd.apply(this, arguments); const a = document.getElementById('tvAcct'), acc = curAcc(); if (a) a.textContent = acc ? (acc.name || acc.user || '') : ''; };

// ---------- ajouter son abonnement avec le téléphone (QR code) ----------
let qrPoll = 0, qrGot = false;
T.qr = async () => {
  const d = $t('#dQr');
  $t('#qrImg').textContent = '…'; $t('#qrUrl').textContent = ''; $t('#qrState').textContent = 'Préparation…';
  qrGot = false;
  if (!d.open) d.showModal();
  setTimeout(() => d.querySelector('.row button').focus(), 30);
  let st;
  try { const r = await fetch('/api/setup/start', { method: 'POST' }); if (!r.ok) throw new Error(await r.text()); st = await r.json(); }
  catch (e) { $t('#qrState').textContent = '⚠ ' + (e.message || 'Impossible de préparer le QR code.'); return; }
  const url = (st.urls || [])[0];
  if (!url) { $t('#qrState').textContent = "⚠ La TV n'est pas connectée à un réseau Wi-Fi ou Ethernet."; return; }
  const q = qrcode(0, 'M'); q.addData(url); q.make();
  $t('#qrImg').innerHTML = q.createSvgTag({ cellSize: 6, margin: 0, scalable: true });
  const sv = $t('#qrImg svg'); if (sv) { sv.style.width = '100%'; sv.style.height = '100%'; }
  $t('#qrUrl').textContent = url;
  $t('#qrState').textContent = 'En attente du téléphone…';
  clearInterval(qrPoll);
  qrPoll = setInterval(async () => {
    if (!d.open) return clearInterval(qrPoll);
    let p; try { p = await (await fetch('/api/setup/poll')).json(); } catch { return; }
    if (p.opened && !p.account) $t('#qrState').textContent = '✔ Téléphone connecté : remplis le formulaire…';
    if (p.account) {
      clearInterval(qrPoll); qrGot = true;
      const a = p.account, m = ['m3u', 'mac'].includes(a.mode) ? a.mode : 'xt';
      const l = { mode: m, name: a.name || (m === 'm3u' ? 'Playlist M3U' : m === 'mac' ? 'Portail MAC' : a.user), srv: a.srv || '', user: a.user || '', pass: a.pass || '', m3u: a.m3u || '',
        portal: a.portal || '', mac: String(a.mac || '').toUpperCase() };
      l.id = 'a' + Date.now().toString(36);
      cfg.accounts = [...accounts(), l]; cfg.current = l.id; saveCfg();
      d.close(); updateAcctCard(); loadPlaylist(l);
    }
  }, 1500);
};
$t('#dQr').addEventListener('close', () => { clearInterval(qrPoll); if (!qrGot) fetch('/api/setup/stop', { method: 'POST' }).catch(() => {}); });

show('home');
setTimeout(() => { const a = document.activeElement; if (!a || a === document.body || !document.getElementById('tv').contains(a)) T.restore(); }, 400);
})();
