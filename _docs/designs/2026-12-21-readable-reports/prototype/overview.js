/* ================= Overview of a large recording ================= */
const kindOf = name => String(name).replace(/-\d+$/, '');
const durOf = r => (r.close ?? r.end) - r.open;
const pct = (a, n) => n ? Math.round(100 * a / n) + '%' : '—';
const plural = (n, one, many) => `${n.toLocaleString('en')} ${n === 1 ? one : (many || one + 's')}`;
function quant(xs, q) { if (!xs.length) return null; const s = [...xs].sort((a, b) => a - b); return s[Math.min(s.length - 1, Math.floor(q * s.length))]; }
const normMsg = m => String(m ?? '').replace(/\d+/g, '…');
const runNo = r => { const m = r.name.match(/-(\d+)$/); return m ? m[1] : r.name; };
// a task named by where it was forked, plus the scope it opens, when it opens one
function nick(name, childKinds) { const l = label({ name }); return childKinds && childKinds.length ? `${l}, which opens ${childKinds.join(' and ')}` : l; }
// the task that set a scope's time: the last to finish, or the one whose result ended it early
function setter(s) { return critical(s) || (verdict(s) === 'ok' && s.cause === 'joiner' ? trigger(s) : null); }
// follow the time-setter down through nested scopes to the deepest task that set the time
function setterChain(s) { const out = []; let t = setter(s); while (t) { out.push(t); const c = t.children[t.children.length - 1]; t = c ? setter(c) : null; } return out; }
// tasks that did not stop promptly, attributed to the deepest one (a parent waiting on a stuck child is not the culprit)
function stuck(root) {
  const out = [];
  for (const s of scopesOf(root)) for (const t of s.tasks) {
    const a = after(t); if (a == null || a < SLOW) continue;
    if (t.children.some(c => c.tasks.some(x => (after(x) ?? 0) >= SLOW))) continue;
    out.push({ t, a });
  }
  return out;
}

function groupsOf(m) {
  if (m._groups) return m._groups;
  const by = new Map();
  m.roots.forEach((r, i) => { const k = kindOf(r.name); if (!by.has(k)) by.set(k, { kind: k, runs: [] }); by.get(k).runs.push(i); });
  const groups = [...by.values()].map(g => analyse(m, g));
  groups.forEach(g => { g.score = g.odd.reduce((a, o) => a + ({ fail: 1000, warn: 900, cancel: 500, slow: 1, info: 0 }[o.tone]) + o.runs.length, 0); });
  groups.sort((a, b) => b.score - a.score || b.runs.length - a.runs.length);
  return (m._groups = groups);
}

function analyse(m, g) {
  const runs = g.runs.map(i => m.roots[i]);
  const ix = new Map(g.runs.map(i => [m.roots[i], i]));
  const d = runs.map(durOf);
  g.p50 = quant(d, .5); g.p95 = quant(d, .95); g.max = Math.max(...d); g.min = Math.min(...d);
  g.joiner = runs[0].joiner;
  g.v = {}; for (const r of runs) { const v = verdict(r); g.v[v] = (g.v[v] || 0) + 1; }
  g.shape = shapeOf(runs);
  // what sets the time
  const ok = runs.filter(r => verdict(r) === 'ok');
  const top = new Map(), leaf = new Map();
  for (const r of ok) { const ch = setterChain(r); if (!ch.length) continue; const a = ch[0].name, z = ch[ch.length - 1].name;
    top.set(a, (top.get(a) || 0) + 1); leaf.set(z, (leaf.get(z) || 0) + 1); }
  g.ok = ok.length; g.top = [...top].sort((a, b) => b[1] - a[1]); g.leaf = [...leaf].sort((a, b) => b[1] - a[1]);
  const slowCut = runs.length >= 20 ? g.p95 : Infinity;
  g.slowest = runs.filter(r => durOf(r) > slowCut).sort((a, b) => durOf(b) - durOf(a));
  const sl = new Map();
  for (const r of g.slowest) { const ch = setterChain(r); const z = ch.length ? ch[ch.length - 1].name : null; if (z) sl.set(z, (sl.get(z) || 0) + 1); }
  g.slowLeaf = [...sl].sort((a, b) => b[1] - a[1]);
  // cancelling
  g.cancelled = runs.filter(r => scopesOf(r).some(s => s.cancel != null));
  g.stuck = runs.flatMap(r => stuck(r).map(x => ({ ...x, r })));
  const stops = runs.flatMap(r => scopesOf(r).flatMap(s => s.tasks.filter(t => t.out === 'cancelled').map(after).filter(a => a != null)));
  g.stopP95 = quant(stops, .95); g.stopMax = stops.length ? Math.max(...stops) : null;
  g.byDesign = g.cancelled.length && g.cancelled.every(r => r.cause === 'joiner' && /anySuccessful/.test(r.joiner) && verdict(r) === 'ok');
  // runs that went differently
  const odd = [];
  const fails = new Map();
  for (const r of runs) if (verdict(r) === 'failed') {
    const rc = rootCause(firstFailure(r)); const key = rc ? `${rc.name}|${rc.exType}|${normMsg(rc.exMsg)}` : '?';
    if (!fails.has(key)) fails.set(key, { rc, runs: [] }); fails.get(key).runs.push(r);
  }
  for (const f of [...fails.values()].sort((a, b) => b.runs.length - a.runs.length)) {
    const rc = f.rc, where = rc && rc.scope.depth ? ` inside ${kindOf(rc.scope.name)}` : '';
    odd.push({ tone: 'fail', runs: f.runs, html: `<b>${plural(f.runs.length, 'run')} failed</b> the same way: <b class="tk">${esc(label(rc))}</b>${esc(where)} threw <code>${esc(shortEx(rc.exType))}</code> “${esc(normMsg(rc.exMsg))}”.` });
  }
  const st = new Map(); for (const x of g.stuck) { if (!st.has(x.t.name)) st.set(x.t.name, []); st.get(x.t.name).push(x); }
  for (const [name, xs] of st) odd.push({ tone: 'warn', runs: [...new Set(xs.map(x => x.r))],
    html: `<b>${esc(label({ name }))} kept running after a cancel</b> in ${plural(new Set(xs.map(x => x.r)).size, 'run')}, for ${list(xs.slice(0, 4).map(x => fmt(x.a)))}${xs.length > 4 ? ' and more' : ''}. Its scope could not close until it returned. It is probably blocking without checking for interrupts.` });
  const to = runs.filter(r => scopesOf(r).some(s => s.cause === 'timeout'));
  if (to.length) {
    const still = new Map(); for (const r of to) for (const s of scopesOf(r)) if (s.cause === 'timeout') for (const t of running(s)) still.set(t.name, (still.get(t.name) || 0) + 1);
    const [nm, c] = [...still].sort((a, b) => b[1] - a[1])[0] || [];
    const dl = scopesOf(to[0]).find(s => s.cause === 'timeout').timeout;
    odd.push({ tone: 'cancel', runs: to, html: `<b>${plural(to.length, 'run')} hit the ${dl ? fmt(dl) + ' ' : ''}deadline</b>, ${pct(to.length, runs.length)} of them.${nm ? ` <b class="tk">${esc(label({ name: nm }))}</b> was still running in ${c} of those.` : ''}` });
  }
  const partial = runs.filter(r => verdict(r) === 'partial');
  if (partial.length) odd.push({ tone: 'cancel', runs: partial, html: `<b>${plural(partial.length, 'run')} finished with a failed task and nothing threw.</b> <code>${esc(shortJoiner(g.joiner))}</code> does not fail on a failed task, so the code has to check each result.` });
  const inc = runs.filter(r => verdict(r) === 'incomplete');
  if (inc.length) odd.push({ tone: 'cancel', runs: inc, html: `<b>${plural(inc.length, 'run')} did not finish</b> before the recording ended.` });
  if (g.slowest.length) { const [nm, c] = g.slowLeaf[0] || [], w = /anySuccessful/.test(g.joiner);
    const dl = g.slowest.filter(r => scopesOf(r).some(s => s.cause === 'timeout')).length, fl = g.slowest.filter(r => verdict(r) === 'failed').length;
    odd.push({ tone: 'slow', runs: g.slowest, html: `<b>The slowest ${plural(g.slowest.length, 'run')}</b> took over ${fmt(slowCut)}.${dl ? ` ${dl === g.slowest.length ? 'All of them' : dl} hit the deadline.` : ''}${fl ? ` ${fl} failed.` : ''}${nm ? ` In ${c} of them, <b class="tk">${esc(label({ name: nm }))}</b> was the task ${w ? 'that answered' : 'that finished last'}.` : ''}` }); }
  if (/anySuccessful/.test(g.joiner)) { const hf = runs.filter(r => verdict(r) === 'ok' && r.tasks.some(t => t.out === 'failed'));
    if (hf.length) odd.push({ tone: 'info', runs: hf, html: `${plural(hf.length, 'run')} had a task fail first. Another one answered, so the run still succeeded. This is what <code>anySuccessfulOrThrow</code> is for.` }); }
  g.odd = odd; g.ix = ix;
  return g;
}

// merge every run of a kind into one tree: scopes by kind, tasks by where they were forked
function shapeOf(scopes) {
  const sh = { name: kindOf(scopes[0].name), joiner: scopes[0].joiner, n: scopes.length, depth: scopes[0].depth || 0, items: scopes, tasks: [] };
  sh.p50 = quant(scopes.map(s => (s.close ?? s.end ?? s.open) - s.open), .5);
  const tk = new Map();
  for (const s of scopes) for (const t of s.tasks) { if (!tk.has(t.name)) tk.set(t.name, []); tk.get(t.name).push(t); }
  for (const [name, ts] of tk) {
    const kids = new Map(); for (const t of ts) for (const c of t.children) { const k = kindOf(c.name); if (!kids.has(k)) kids.set(k, []); kids.get(k).push(c); }
    const done = ts.filter(t => t.end != null);
    const node = { name, items: ts, n: ts.length, children: [...kids.values()].map(cs => { cs.forEach(c => c.depth = (scopes[0].depth || 0) + 1); return shapeOf(cs); }),
      p50: quant(done.map(t => t.end - t.fork), .5),
      root: ts.filter(t => t.out === 'failed' && !failedChild(t)).length, wrapped: ts.filter(t => t.out === 'failed' && failedChild(t)).length,
      cancelled: ts.filter(t => t.out === 'cancelled').length,
      sets: ts.filter(t => setter(t.scope) === t).length, okScopes: ts.filter(t => setter(t.scope)).length,
      stuck: ts.filter(t => { const a = after(t); return a != null && a >= SLOW && !t.children.some(c => c.tasks.some(x => (after(x) ?? 0) >= SLOW)); }).length };
    node.childKinds = node.children.map(c => c.name);
    sh.tasks.push(node);
  }
  sh.tasks.sort((a, b) => quant(a.items.map(t => t.fork - t.scope.open), .5) - quant(b.items.map(t => t.fork - t.scope.open), .5));
  sh.ownerCancel = scopes.filter(s => s.cause === 'owner-interrupted').length;
  sh.failedUp = scopes.filter(s => verdict(s) === 'failed').length;
  return sh;
}

function shapeSVG(sh) {
  const saved = { ...DB }; Object.assign(DB, { BW: 200, BH: 82, OPEN: 64, GH: 40, HEAD: 58 });
  const L = layScope(sh, true), M = 18;
  const boxes = [], scopes = [], opens = [];
  (function place(sc, ox, oy) {
    sc.ax = ox; sc.ay = oy; scopes.push(sc);
    for (const u of sc.units) {
      const ux = ox + u.x, uy = oy + u.y, box = { t: u.t, x: ux + u.bx, y: uy };
      boxes.push(box);
      for (const k of u.kids) { place(k, ux + k.x, uy + k.y); opens.push({ box, k, below: u.below }); }
    }
  })(L, M, M);
  const W = L.w + 2 * M, H = L.h + 2 * M;
  const win = /anySuccessful/.test(sh.joiner);
  let svg = `<svg viewBox="0 0 ${W} ${H}" style="max-width:${W * 1.05}px" role="img" aria-label="The shape every run of ${esc(sh.name)} shares, with how often each task sets the time, fails or ignores a cancel">
  <defs><marker id="sG" viewBox="0 0 8 8" refX="7" refY="4" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0,0 L8,4 L0,8 z" fill="var(--muted)"/></marker>
  <marker id="sO" viewBox="0 0 8 8" refX="7" refY="4" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0,0 L8,4 L0,8 z" fill="#C46A06"/></marker>
  <marker id="sR" viewBox="0 0 8 8" refX="7" refY="4" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0,0 L8,4 L0,8 z" fill="var(--fail)"/></marker></defs>`;
  for (const sc of scopes) {
    const s = sc.s, bad = s.failedUp;
    svg += `<rect x="${sc.ax}" y="${sc.ay}" width="${sc.w}" height="${sc.h}" rx="8" fill="${['#FAFBFC', '#F3F6FA', '#ECF1F7', '#E5ECF5'][Math.min(s.depth, 3)]}" stroke="${bad / s.n >= .05 ? 'var(--fail)' : '#8CA0B8'}" stroke-width="1.4" stroke-dasharray="6 4"/>
      <text x="${sc.ax + 12}" y="${sc.ay + 19}" font-size="13.5" font-weight="700" fill="var(--ink)">${esc(s.name)}</text>
      <text x="${sc.ax + 12}" y="${sc.ay + 34}" font-size="11.5" fill="var(--muted)">${esc(shortJoiner(s.joiner).replace(/^Joiner\./, ''))}</text>
      <text x="${sc.ax + 12}" y="${sc.ay + 49}" font-size="11.5" fill="var(--muted)">usually ${fmt(s.p50)}${bad ? `<tspan fill="#B32A21">, failed in ${pct(bad, s.n)}</tspan>` : ''}</text>`;
  }
  for (const o of opens) {
    const b = o.box, k = o.k.s, x0 = b.x + DB.BW / 2, y0 = b.y + DB.BH, y1 = o.k.ay;
    if (o.below) {
      svg += `<line x1="${x0}" x2="${x0}" y1="${y0 + 2}" y2="${y1 - 2}" stroke="var(--muted)" stroke-width="1.4" marker-end="url(#sG)"/><text x="${x0 - 8}" y="${(y0 + y1) / 2 + 4}" font-size="12" fill="var(--muted)" text-anchor="end">opens</text>`;
      if (k.failedUp) svg += `<line x1="${x0 + 24}" x2="${x0 + 24}" y1="${y1 - 2}" y2="${y0 + 3}" stroke="var(--fail)" stroke-width="2.2" marker-end="url(#sR)"/><text x="${x0 + 32}" y="${(y0 + y1) / 2 + 4}" font-size="12" fill="#B32A21">join() throws, ${pct(k.failedUp, k.n)}</text>`;
      if (k.ownerCancel) svg += `<text x="${x0 - 8}" y="${(y0 + y1) / 2 + 19}" font-size="12" fill="#A85C05" text-anchor="end">cancelled with it, ${pct(k.ownerCancel, k.n)}</text>`;
    } else {
      const yy = b.y + DB.BH / 2, xa = b.x + DB.BW, xb = o.k.ax;
      svg += `<line x1="${xa + 2}" x2="${xb - 2}" y1="${yy}" y2="${yy}" stroke="var(--muted)" stroke-width="1.4" marker-end="url(#sG)"/><text x="${(xa + xb) / 2}" y="${yy - 6}" font-size="12" fill="var(--muted)" text-anchor="middle">opens</text>`;
    }
  }
  for (const b of boxes) {
    const t = b.t, lines = [];
    if (t.root) lines.push([`throws in ${pct(t.root, t.n)}${win ? ', another answers' : ''}`, win ? 'var(--muted)' : '#B32A21']);
    if (t.stuck) lines.push([`ignored a cancel ${t.stuck}×`, '#8E2D7A']);
    if (t.okScopes && t.sets / t.okScopes >= .2) lines.push([`${win ? 'answers first' : 'finishes last'} in ${pct(t.sets, t.okScopes)}`, '#9A5F02']);
    if (t.cancelled && lines.length < 2) lines.push([`cancelled in ${pct(t.cancelled, t.n)}`, '#A85C05']);
    if (!lines.length) lines.push(['always returns', 'var(--muted)']);
    const stroke = t.root && !win ? 'var(--fail)' : t.stuck ? '#8E2D7A' : (t.okScopes && t.sets / t.okScopes >= .5) ? 'var(--crit)' : '#9AA8B8';
    const lab = label({ name: t.name });
    svg += `<g><rect x="${b.x}" y="${b.y}" width="${DB.BW}" height="${DB.BH}" rx="5" fill="#fff" stroke="${stroke}" stroke-width="${stroke === '#9AA8B8' ? 1.4 : 2.3}"/>
      <text x="${b.x + 10}" y="${b.y + 20}" font-size="13.5" font-weight="700" font-family="var(--mono)" fill="var(--ink)">${esc(lab.length > 22 ? lab.slice(0, 21) + '…' : lab)}</text>
      <text x="${b.x + 10}" y="${b.y + 38}" font-size="12" fill="var(--muted)">usually ${fmt(t.p50)}</text>
      ${lines.slice(0, 2).map((l, i) => `<text x="${b.x + 10}" y="${b.y + 56 + i * 17}" font-size="12.5" fill="${l[1]}">${esc(l[0])}</text>`).join('')}
      <title>${esc(t.name)}: ran ${t.n}×, usually ${fmt(t.p50)}</title></g>`;
  }
  Object.assign(DB, saved);
  return svg + '</svg>';
}

function histSVG(m, g) {
  const runs = g.runs.map(i => m.roots[i]), W = 1180, H = 92, L = 6, R = 6, NB = 60, TOP = 16, BOT = 22;
  const hi = g.max * 1.02, bw = (W - L - R) / NB;
  const bins = Array.from({ length: NB }, () => []);
  for (const r of runs) bins[Math.min(NB - 1, Math.floor(durOf(r) / hi * NB))].push(r);
  const ymax = Math.max(...bins.map(b => b.length));
  const x = v => L + (W - L - R) * v / hi, hgt = n => (H - TOP - BOT) * Math.sqrt(n / ymax);
  const col = r => { const v = verdict(r); return v === 'ok' ? (stuck(r).length ? '#8E2D7A' : 'var(--ok)') : v === 'failed' ? 'var(--fail)' : 'var(--cancel)'; };
  let svg = `<svg viewBox="0 0 ${W} ${H}" role="img" aria-label="How long each run of ${esc(g.kind)} took">`;
  for (const tk of ticks(0, hi, 8)) svg += `<line x1="${x(tk)}" x2="${x(tk)}" y1="${TOP}" y2="${H - BOT}" stroke="#EEF1F4"/><text x="${x(tk)}" y="${H - 6}" font-size="11" fill="var(--muted)" text-anchor="middle">${tk ? fmt(tk) : '0'}</text>`;
  bins.forEach((b, i) => {
    if (!b.length) return;
    const rank = r => { const v = verdict(r); return v === 'failed' ? 0 : v !== 'ok' ? 1 : stuck(r).length ? 2 : 3; };
    b.sort((p, q) => rank(p) - rank(q));
    let y = H - BOT; const per = hgt(b.length) / b.length;
    let seg = '';
    for (const r of b) { y -= per; seg += `<rect x="${L + i * bw + .5}" y="${y}" width="${bw - 1}" height="${per + .2}" fill="${col(r)}"/>`; }
    svg += `<g class="bin" data-runs="${b.map(r => g.ix.get(r)).join(',')}">${seg}<title>${plural(b.length, 'run')}, ${fmt(i * hi / NB)} to ${fmt((i + 1) * hi / NB)}. Click to open the slowest.</title></g>`;
  });
  for (const [v, lab] of [[g.p50, 'usual'], [g.p95, '95% under']]) { const right = x(v) > W - 130; svg += `<line x1="${x(v)}" x2="${x(v)}" y1="${TOP - 4}" y2="${H - BOT}" stroke="var(--ink)" stroke-dasharray="3 3"/><text x="${x(v) + (right ? -4 : 4)}" y="${TOP + 2}" font-size="11" fill="var(--ink)" text-anchor="${right ? 'end' : 'start'}">${lab} ${fmt(v)}</text>`; }
  return svg + '</svg>';
}

function chips(m, g, runs, id, max = 14) {
  const shown = runs.slice(0, max);
  return `<div class="chips" data-list="${id}">${shown.map(r => `<button data-open="${g.ix.get(r)}" title="${esc(r.name)}, ${VERDICT_WORD[verdict(r)]}">#${esc(runNo(r))}, ${fmt(durOf(r))}</button>`).join('')}${runs.length > max ? `<button class="more" data-more="${id}">${(runs.length - max).toLocaleString('en')} more</button>` : ''}</div>`;
}

function renderOverview(m) {
  const gs = groupsOf(m), t0 = m.roots[0].open, t1 = Math.max(...m.roots.map(r => r.end));
  const flags = g => {
    const f = [];
    const fail = g.odd.filter(o => o.tone === 'fail').reduce((a, o) => a + o.runs.length, 0);
    if (fail) f.push(['fail', `${fail} failed`]);
    if (g.stuck.length) f.push(['warn', `${new Set(g.stuck.map(x => x.r)).size} ignored a cancel`]);
    for (const o of g.odd) if (o.tone === 'cancel') f.push(['cancel', o.html.match(/deadline/) ? `${o.runs.length} hit the deadline` : o.html.match(/did not finish/) ? `${o.runs.length} unfinished` : `${o.runs.length} hid a failure`]);
    if (!f.length) f.push(['ok', 'nothing unusual']);
    return f.map(([t, s]) => `<span class="flag f-${t}">${esc(s)}</span>`).join('');
  };
  const things = [];
  for (const g of gs) for (const o of g.odd) if (o.tone === 'fail' || o.tone === 'warn' || o.tone === 'cancel') things.push([o, g]);
  const lede = things.length ? `Worth a look: ${list(things.slice(0, 4).map(([o, g]) => {
    if (o.tone === 'fail') return `${o.runs.length} ${g.kind} runs failed at ${label(rootCause(firstFailure(o.runs[0])))}`;
    if (o.tone === 'warn') return `a task in ${g.kind} kept running after a cancel in ${o.runs.length} run${o.runs.length > 1 ? 's' : ''}`;
    return `${o.runs.length} ${g.kind} runs ${o.html.match(/deadline/) ? 'hit their deadline' : 'went wrong without throwing'}`; }))}.` : 'Every run of every kind finished normally.';
  app.innerHTML = `<section class="ov">
    <h1>${plural(m.roots.length, 'run')} of ${plural(gs.length, 'kind')}, recorded over ${fmt(t1 - t0)}</h1>
    <p class="lede">${esc(lede)}</p>
    <table class="ov-index"><thead><tr><th>Kind of run</th><th class="r">Runs</th><th class="r">Usually</th><th class="r">95% under</th><th>What stands out</th></tr></thead><tbody>
    ${gs.map((g, i) => `<tr><td><a href="#k${i}" data-jump="k${i}">${esc(g.kind)}</a></td><td class="r">${g.runs.length.toLocaleString('en')}</td><td class="r">${fmt(g.p50)}</td><td class="r">${fmt(g.p95)}</td><td>${flags(g)}</td></tr>`).join('')}
    </tbody></table>
    ${gs.map((g, i) => kindHTML(m, g, i)).join('')}
  </section>`;
  app.querySelectorAll('[data-jump]').forEach(a => a.addEventListener('click', e => { e.preventDefault(); document.getElementById(a.dataset.jump).scrollIntoView({ behavior: 'smooth' }); }));
  const open = (i, ctx) => { state.run = i; state.ctx = ctx; state.sel = null; state.zoom = null; state.step = 0; window.scrollTo(0, 0); render(); };
  app.querySelectorAll('[data-open]').forEach(b => b.addEventListener('click', () => {
    const [gi, oi] = b.closest('[data-list]').dataset.list.split(':').map(Number); const g = gs[gi], o = g.odd[oi];
    open(+b.dataset.open, { g: gi, runs: o.runs.map(r => g.ix.get(r)), what: o.html.replace(/<[^>]+>/g, '').split(/[.:] /)[0] });
  }));
  app.querySelectorAll('[data-more]').forEach(b => b.addEventListener('click', () => {
    const [gi, oi] = b.dataset.more.split(':').map(Number), g = gs[gi], o = g.odd[oi];
    const box = b.closest('.chips'); box.outerHTML = chips(m, g, o.runs, b.dataset.more, Infinity);
    renderOverviewWire(m, gs, open);
  }));
  app.querySelectorAll('.hist .bin').forEach(b => b.addEventListener('click', () => {
    const gi = +b.closest('[data-g]').dataset.g, g = gs[gi], ids = b.dataset.runs.split(',').map(Number).sort((p, q) => durOf(m.roots[q]) - durOf(m.roots[p]));
    open(ids[0], { g: gi, runs: ids, what: `Runs that took ${fmt(durOf(m.roots[ids[ids.length - 1]]))} to ${fmt(durOf(m.roots[ids[0]]))}` });
  }));
  if (state.scrollTo != null) { const el = document.getElementById('k' + state.scrollTo); state.scrollTo = null; if (el) el.scrollIntoView(); }
}
function renderOverviewWire(m, gs, open) {
  app.querySelectorAll('[data-open]').forEach(b => { b.onclick = () => {
    const [gi, oi] = b.closest('[data-list]').dataset.list.split(':').map(Number); const g = gs[gi], o = g.odd[oi];
    open(+b.dataset.open, { g: gi, runs: o.runs.map(r => g.ix.get(r)), what: o.html.replace(/<[^>]+>/g, '').split(/[.:] /)[0] }); }; });
}

function kindHTML(m, g, i) {
  const n = g.runs.length, nm = name => `<b class="tk">${esc(label({ name }))}</b>`;
  const kidsOf = name => { const t = g.shape.tasks.find(t => t.name === name); return t ? t.childKinds : []; };
  const opener = name => { const k = kidsOf(name); return k.length ? ` (it opens ${esc(k.join(' and '))})` : ''; };
  // 1. what sets the time
  let time;
  if (!g.top.length) time = `No run finished normally, so no task can be said to set the time.`;
  else {
    const [a, ac] = g.top[0], b = g.top[1];
    const win = /anySuccessful/.test(g.joiner);
    time = win ? `The first task to answer ends the run. ${nm(a)} answered first in ${pct(ac, g.ok)} of the runs that succeeded${b ? `, ${nm(b[0])} in ${pct(b[1], g.ok)}` : ''}.`
      : `${nm(a)}${opener(a)} finished last in ${pct(ac, g.ok)} of the runs that succeeded${b ? `, ${nm(b[0])}${opener(b[0])} in ${pct(b[1], g.ok)}` : ''}.`;
    const [z, zc] = g.leaf[0];
    if (z !== a && g.leaf.length) time += ` Inside the nested scopes, the task that held things up most often was ${nm(z)}, in ${pct(zc, g.ok)}.`;
    if (g.slowLeaf.length && g.slowest.length) { const [sz, sc] = g.slowLeaf[0]; time += ` In the slowest ${g.slowest.length} that succeeded, it was ${nm(sz)} in ${sc}.`; }
  }
  // 2. did cancelling work
  let canc;
  if (!g.cancelled.length) canc = 'Nothing was cancelled in any run.';
  else if (g.stuck.length) { const rs = new Set(g.stuck.map(x => x.r)).size;
    canc = `<span class="warn">Not always.</span> In ${plural(rs, 'run')}, ${list([...new Set(g.stuck.map(x => x.t.name))].map(nm))} kept running for up to ${fmt(Math.max(...g.stuck.map(x => x.a)))} after its scope was cancelled. Everything else stopped within ${fmt(g.stopP95)} in 95% of cases.`; }
  else if (g.cancelled.every(r => scopesOf(r).some(s => s.cause === 'timeout'))) canc = `Every cancel came from the deadline, in ${plural(g.cancelled.length, 'run')}. The tasks still running stopped within ${fmt(g.stopP95)} in 95% of cases, ${fmt(g.stopMax)} at worst.`;
  else canc = `${g.byDesign ? `Every run cancels the tasks still running once one answers; that is what <code>anySuccessfulOrThrow</code> does. ` : `${plural(g.cancelled.length, 'run')} had a cancel. `}Cancelled tasks stopped within ${fmt(g.stopP95)} in 95% of cases, ${fmt(g.stopMax)} at worst.`;
  const vs = Object.entries(g.v).sort((a, b) => b[1] - a[1]).map(([v, c]) => `${c === n ? 'all' : c.toLocaleString('en')} ${VERDICT_WORD[v]}`);
  return `<section class="kind" id="k${i}" data-g="${i}">
    <h2>${esc(g.kind)}</h2>
    <p class="sub">${plural(n, 'run')}: ${esc(list(vs))}. Usually ${fmt(g.p50)}; 95% took under ${fmt(g.p95)}, the slowest ${fmt(g.max)}.</p>
    <div class="hist">${histSVG(m, g)}</div>
    <div class="k-grid">
      <figure class="shape">${shapeSVG(g.shape)}<figcaption>Every run of ${esc(g.kind)} has this shape. Each box is one fork in the code, with its usual time and how often it fails, finishes last or ignores a cancel.</figcaption></figure>
      <div class="answers">
        <h3>What sets the time?</h3><p>${time}</p>
        <h3>Did cancelling work?</h3><p>${canc}</p>
      </div>
    </div>
    ${g.odd.length ? `<div class="odd"><h3>Runs that went differently</h3><ul>${g.odd.map((o, oi) => `<li class="t-${o.tone}"><span class="m"></span><div class="txt">${o.html}</div>${chips(m, g, o.runs, `${i}:${oi}`)}</li>`).join('')}</ul></div>` : ''}
  </section>`;
}

function runBar(m) {
  const r = m.roots[state.run], ctx = state.ctx, k = ctx ? ctx.runs.indexOf(state.run) : -1;
  return `<div class="runbar"><button class="back" id="rb-back">‹ All ${m.roots.length.toLocaleString('en')} runs</button>
    ${ctx && k >= 0 ? `<span class="where">${esc(r.name)}: ${k + 1} of ${ctx.runs.length}. ${esc(ctx.what)}.</span><button id="rb-prev" ${k <= 0 ? 'disabled' : ''}>‹ Previous</button><button id="rb-next" ${k >= ctx.runs.length - 1 ? 'disabled' : ''}>Next ›</button>` : `<span class="where">${esc(r.name)}</span>`}</div>`;
}
function wireRunBar(m) {
  const ctx = state.ctx;
  document.getElementById('rb-back').onclick = () => { state.scrollTo = ctx ? ctx.g : null; state.run = null; state.ctx = null; render(); };
  const go = d => { const k = ctx.runs.indexOf(state.run) + d; state.run = ctx.runs[k]; state.sel = null; state.zoom = null; state.step = 0; render(); };
  const p = document.getElementById('rb-prev'), nx = document.getElementById('rb-next');
  if (p) p.onclick = () => go(-1); if (nx) nx.onclick = () => go(1);
}
