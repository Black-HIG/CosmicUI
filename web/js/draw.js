// Scene (post-processed) and HUD (crisp text) drawing for both art styles.
(function () {
  'use strict';
  const CG = window.CG;
  const U = CG.U;
  const K = CG.K;
  const TAU = U.TAU;
  const D = (CG.Draw = {});

  const WHITE = [255, 255, 255];
  const EMBER = [150, 92, 76];
  const FONT = '"Bahnschrift", "Segoe UI", "Microsoft YaHei UI", system-ui, sans-serif';

  const patCache = new WeakMap();
  function pattern(ctx, img) {
    let m = patCache.get(ctx);
    if (!m) { m = new Map(); patCache.set(ctx, m); }
    let p = m.get(img);
    if (!p) { p = ctx.createPattern(img, 'repeat'); m.set(img, p); }
    return p;
  }

  // Canvas setLineDash is very slow on large paths (the path is split into
  // segments on every stroke). These helpers build one path of short segments /
  // tiny rects, only for the on-screen part, and draw it with a single call.
  function ellipsePts(cx, cy, rx, ry, spacing, fn) {
    const S = CG.S;
    if (cx + rx < -20 || cx - rx > S.W + 20 || cy + ry < -20 || cy - ry > S.H + 20) return;
    const per = Math.PI * (3 * (rx + ry) - Math.sqrt((3 * rx + ry) * (rx + 3 * ry)));
    const n = Math.min(2400, Math.max(16, Math.floor(per / spacing)));
    for (let i = 0; i < n; i++) {
      const a = (i / n) * TAU;
      const x = cx + Math.cos(a) * rx, y = cy + Math.sin(a) * ry;
      if (x < -10 || y < -10 || x > S.W + 10 || y > S.H + 10) continue;
      fn(x, y, a, i, n);
    }
  }
  function dotEllipse(ctx, cx, cy, rx, ry, spacing, size) {
    ctx.beginPath();
    ellipsePts(cx, cy, rx, ry, spacing, (x, y) => ctx.rect(x - size / 2, y - size / 2, size, size));
    ctx.fill();
  }
  function dashEllipse(ctx, cx, cy, rx, ry, dash, gap, offset) {
    const per = Math.PI * (3 * (rx + ry) - Math.sqrt((3 * rx + ry) * (rx + 3 * ry)));
    const period = dash + gap;
    const n = Math.max(8, Math.floor(per / period));
    const da = (TAU / n) * (dash / period);
    const off = (((offset || 0) / per) * TAU) % (TAU / n);
    const S = CG.S;
    if (cx + rx < -20 || cx - rx > S.W + 20 || cy + ry < -20 || cy - ry > S.H + 20) return;
    ctx.beginPath();
    for (let i = 0; i < n; i++) {
      const a0 = (i / n) * TAU + off, a1 = a0 + da;
      const x0 = cx + Math.cos(a0) * rx, y0 = cy + Math.sin(a0) * ry;
      const x1 = cx + Math.cos(a1) * rx, y1 = cy + Math.sin(a1) * ry;
      if ((x0 < -10 && x1 < -10) || (y0 < -10 && y1 < -10) || (x0 > S.W + 10 && x1 > S.W + 10) || (y0 > S.H + 10 && y1 > S.H + 10)) continue;
      ctx.moveTo(x0, y0); ctx.lineTo(x1, y1);
    }
    ctx.stroke();
  }

  function offscreen(x, y, r) {
    const S = CG.S;
    return x + r < 0 || y + r < 0 || x - r > S.W || y - r > S.H;
  }

  // =====================================================================
  // SCENE
  // =====================================================================
  // gpuBg: background, holo grid and plane field are rendered by the GPU; the
  // canvas stays transparent and only carries the light-weight foreground.
  D.scene = function (ctx, style, pr, gpuBg) {
    const real = style === 'real';
    ctx.setTransform(pr, 0, 0, pr, 0, 0);
    ctx.globalCompositeOperation = 'source-over';
    ctx.globalAlpha = 1;
    ctx.lineCap = 'round';
    const skip = (CG.DBG && CG.DBG.skip) || {};
    if (gpuBg) ctx.clearRect(0, 0, CG.S.W, CG.S.H);
    else {
      if (!skip.bg) background(ctx, real, pr);
      if (!real && !skip.grid) holoGrid(ctx);
      if (!skip.field) planeField(ctx, real);
    }
    if (!skip.orbits) orbitGuides(ctx, real);
    if (!skip.galaxies) galaxies(ctx, real, pr);
    ctx.setTransform(pr, 0, 0, pr, 0, 0);
    if (!skip.tethers) tethers(ctx, real);
    if (!skip.stars) stars(ctx, real);
    if (!skip.system) system(ctx, real);
    dragOverlays(ctx, real);
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';
    if (!CG.Post.ok) fallbackHole(ctx);
  };

  function background(ctx, real, pr) {
    const S = CG.S, w = S.W, h = S.H;
    ctx.fillStyle = real ? '#010206' : '#02060f';
    ctx.fillRect(0, 0, w, h);
    if (!real) {
      const glow = CG.Sprites.glow([18, 52, 96], 128);
      const R = Math.max(w, h) * 1.25;
      ctx.globalAlpha = 0.55;
      ctx.drawImage(glow, S.bh.x - R, S.bh.y - R, R * 2, R * 2);
      ctx.globalAlpha = 1;
    }
    const q = S.prefs.quality;
    if (real && q !== 'low') {
      const neb = CG.Sprites.nebula();
      const sc = Math.max(w, h) * 1.7 / neb.width * Math.min(1.5, Math.exp(S.parZoom * 0.04));
      const nw = neb.width * sc, nh = neb.height * sc;
      ctx.globalAlpha = 0.8;
      ctx.drawImage(neb, w / 2 - nw / 2 + S.par.x * 0.05, h / 2 - nh / 2 + S.par.y * 0.05, nw, nh);
      ctx.globalAlpha = 1;
    }
    const tiles = CG.Sprites.starTiles(real ? 'real' : 'holo', q);
    const motionOn = S.prefs.motion !== 'minimal';
    tiles.forEach((tile, i) => {
      const f = [0.12, 0.28, 0.5][i];
      const sc = U.clamp(Math.exp(S.parZoom * f * 0.18), 1, 1.45);
      const ox = motionOn ? S.par.x * f : 0, oy = motionOn ? S.par.y * f : 0;
      const p = pattern(ctx, tile);
      p.setTransform(new DOMMatrix().translate(w / 2 + ox, h / 2 + oy).scale(sc).translate(-w / 2, -h / 2));
      ctx.fillStyle = p;
      ctx.globalAlpha = real ? 1 : 0.8;
      ctx.fillRect(0, 0, w, h);
    });
    ctx.globalAlpha = 1;
  }

  function holoGrid(ctx) {
    const S = CG.S;
    const ax = S.gridAnchor.x, ay = S.gridAnchor.y;
    const maxR = Math.hypot(S.W, S.H);
    const sp = 120 * S.gridScale;
    const sq = U.lerp(K.PY, 1, S.l1Amt); // plane grid at L0, flat grid deeper in
    // ring radii (in grid space) that intersect the screen rectangle
    const nx = U.clamp(ax, 0, S.W) - ax, ny = (U.clamp(ay, 0, S.H) - ay) / sq;
    const rMin = Math.hypot(nx, ny);
    let rMax = 0;
    for (const [cx, cy] of [[0, 0], [S.W, 0], [0, S.H], [S.W, S.H]]) rMax = Math.max(rMax, Math.hypot(cx - ax, (cy - ay) / sq));
    ctx.lineWidth = 1;
    const thin = new Path2D(), bold = new Path2D();
    for (let k = Math.max(1, Math.floor(rMin / sp)); k * sp <= rMax; k++) {
      const r = k * sp;
      const path = k % 4 === 0 ? bold : thin;
      path.moveTo(ax + r, ay);
      path.ellipse(ax, ay, r, r * sq, 0, 0, TAU);
    }
    ctx.strokeStyle = 'rgba(90,170,255,0.045)'; ctx.stroke(thin);
    ctx.strokeStyle = 'rgba(90,170,255,0.09)'; ctx.stroke(bold);
    const rot = S.T * 0.004;
    for (let i = 0; i < 24; i++) {
      const a = (i / 24) * TAU + rot;
      ctx.strokeStyle = `rgba(90,170,255,${i % 6 === 0 ? 0.07 : 0.03})`;
      ctx.beginPath();
      ctx.moveTo(ax + Math.cos(a) * sp * 0.6, ay + Math.sin(a) * sp * 0.6 * sq);
      ctx.lineTo(ax + Math.cos(a) * rMax, ay + Math.sin(a) * rMax * sq);
      ctx.stroke();
    }
  }

  const FIELD_N = { low: 500, medium: 1200, high: 2400, ultra: 4000 };
  const FIELD_COL = {
    real: [[255, 222, 190], [190, 205, 255], [255, 170, 205]],
    holo: [[120, 210, 255], [170, 235, 255], [90, 160, 230]],
  };
  // the universe plane: haze around the hole + a sparse rotating star field
  function planeField(ctx, real) {
    const S = CG.S, W = CG.World, cam = S.cam, z = cam.zoom;
    const fade = 1 - U.smooth(2.5, 9, z / S.zoomL1);
    if (fade < 0.01) return;
    const c = cam.toScreen(0, 0);
    ctx.globalCompositeOperation = 'lighter';
    if (real) {
      const haze = CG.Sprites.glow([120, 70, 150], 128);
      const rx = 1250 * z, ry = rx * K.PY;
      ctx.globalAlpha = 0.42 * fade;
      ctx.drawImage(haze, c[0] - rx, c[1] - ry, rx * 2, ry * 2);
      const core = CG.Sprites.glow([255, 170, 110], 128);
      ctx.globalAlpha = 0.16 * fade;
      ctx.drawImage(core, c[0] - rx * 0.45, c[1] - ry * 0.45, rx * 0.9, ry * 0.9);
    }
    const n = FIELD_N[S.prefs.quality];
    const rot = K.OMEGA * S.T;
    const cols = FIELD_COL[real ? 'real' : 'holo'];
    for (let ci = 0; ci < 3; ci++) {
      for (let pass = 0; pass < 2; pass++) {
        // two brightness passes per colour: one fill call each
        ctx.fillStyle = U.rgba(cols[ci], (pass ? 0.95 : 0.5) * fade);
        ctx.beginPath();
        for (let i = 0; i < n; i++) {
          const f = W.field[i];
          if (f.c !== ci || (f.b > 0.6 ? 1 : 0) !== pass) continue;
          const a = f.a + rot;
          const x = c[0] + Math.cos(a) * f.r * z, y = c[1] + Math.sin(a) * f.r * K.PY * z;
          if (x < -4 || y < -4 || x > S.W + 4 || y > S.H + 4) continue;
          // far side of the plane (top) slightly smaller: depth cue
          const sz = (0.7 + f.s * 1.1) * (1 + 0.25 * Math.sin(a)) * Math.min(1.6, Math.sqrt(z / S.zoomL0));
          ctx.rect(x - sz / 2, y - sz / 2, sz, sz);
        }
        ctx.fill();
      }
    }
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';
  }

  function orbitGuides(ctx, real) {
    const S = CG.S, W = CG.World, cam = S.cam;
    const a = S.l0Amt * (1 - S.searchAmt);
    if (a < 0.01) return;
    const c = cam.toScreen(0, 0);
    for (const g of W.gals) {
      const r = U.len(g.px, g.py) * cam.zoom;
      if (real) {
        ctx.strokeStyle = U.rgba(U.mix(g.cat.rgb, WHITE, 0.5), (0.03 + 0.1 * g.hover) * a);
        ctx.lineWidth = 1;
        ctx.beginPath(); ctx.ellipse(c[0], c[1], r, r * K.PY, 0, 0, TAU); ctx.stroke();
      } else {
        ctx.fillStyle = U.rgba(g.cat.rgb, (0.3 + 0.35 * g.hover) * a);
        dotEllipse(ctx, c[0], c[1], r, r * K.PY, 9, 1.3);
      }
    }
  }

  function galaxies(ctx, real, pr) {
    const S = CG.S, W = CG.World, cam = S.cam;
    // galaxies live on the GPU; the canvas only draws the outgoing style during a style wave
    if (S.gpuGalaxies && (real ? 'real' : 'holo') === S.prefs.style) return;
    const z = cam.zoom;
    ctx.globalCompositeOperation = 'lighter';
    const order = W.gals.slice().sort((a, b) => a.depth - b.depth);
    for (const g of order) {
      const rad = K.GAL_R * z * 1.3;
      if (offscreen(g.tx, g.ty, rad)) continue;
      const spr = CG.Sprites.galaxy(g.cat, real ? 'real' : 'holo', S.prefs.quality);
      const sc = (K.GAL_R / spr.R) * z;
      const M = U.mMul(g.m, U.mRot(g.spin));
      ctx.setTransform(pr * M[0] * sc, pr * M[2] * sc, pr * M[1] * sc, pr * M[3] * sc, pr * g.tx, pr * g.ty);
      const half = spr.canvas.width / 2;
      // deep inside a star system the galaxy sprite is magnified far beyond its
      // resolution: fade it out (holo particles would turn into big squares)
      const deep = U.smooth(2.5, 8, z / S.zoomL1);
      const keep = U.lerp(1, real ? 0.5 : 0, deep);
      if (keep < 0.01) continue;
      ctx.globalAlpha = U.clamp(g.dim * (0.9 + 0.25 * g.hover) * keep, 0, 1);
      ctx.drawImage(spr.canvas, -half, -half);
      if (g.hover > 0.02 && real) {
        ctx.globalAlpha = 0.25 * g.hover * g.dim;
        ctx.drawImage(spr.canvas, -half, -half);
      }
    }
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';
  }

  function tethers(ctx, real) {
    const S = CG.S, W = CG.World;
    const base = S.l0Amt * (1 - S.searchAmt);
    if (base < 0.01) return;
    const bh = S.bh;
    for (const m of W.mods) {
      if (m.favAmt < 0.03 || m.sT > 0.05) continue;
      const g = m.gal;
      const a = base * m.favAmt * (0.22 + 0.3 * m.hover);
      const mx = (m.tx + g.tx) / 2, my = (m.ty + g.ty) / 2;
      const cx = mx + (bh.x - mx) * 0.22, cy = my + (bh.y - my) * 0.22;
      if (real) {
        ctx.strokeStyle = U.rgba(g.cat.rgb, a);
        ctx.lineWidth = 1;
        ctx.beginPath(); ctx.moveTo(g.tx, g.ty); ctx.quadraticCurveTo(cx, cy, m.tx, m.ty); ctx.stroke();
      } else {
        ctx.fillStyle = U.rgba(g.cat.rgb, a * 1.6);
        const n = Math.max(6, Math.floor(U.len(m.tx - g.tx, m.ty - g.ty) / 7));
        ctx.beginPath();
        for (let i = 1; i < n; i++) {
          const t = i / n, it = 1 - t;
          ctx.rect(it * it * g.tx + 2 * it * t * cx + t * t * m.tx - 0.6, it * it * g.ty + 2 * it * t * cy + t * t * m.ty - 0.6, 1.2, 1.2);
        }
        ctx.fill();
      }
    }
  }

  function starAlpha(m) {
    const S = CG.S;
    let a = 1;
    if (S.level >= 1 && S.focusGal !== m.gal) a = 0.3;
    if (S.level >= 2) a = Math.min(a, 0.5);
    a *= U.lerp(1, m.sT > 0 ? 1 : 0.2, S.searchAmt);
    return a * m.alpha;
  }

  D.starAlpha = starAlpha;

  function stars(ctx, real) {
    const S = CG.S, W = CG.World;
    if (S.gpuStars && (real ? 'real' : 'holo') === S.prefs.style) {
      // stars + tails + flashes are drawn by the GPU; only thin markers here
      for (const m of W.mods) {
        if (!(m.mod.fav && m.favAmt > 0.5) || (W.sys && W.sys.m === m)) continue;
        const a = starAlpha(m);
        if (a < 0.01 || offscreen(m.tx, m.ty, 40)) continue;
        favMarker(ctx, m.tx, m.ty, m.size, U.mix(m.gal.cat.rgb, WHITE, 0.4), a);
      }
      return;
    }
    for (const m of W.mods) {
      if (W.sys && W.sys.m === m) continue;
      const a = starAlpha(m);
      if (a < 0.01 || offscreen(m.tx, m.ty, 40)) continue;
      if (m.tail) drawTail(ctx, m, real, a);
      drawStar(ctx, m.tx, m.ty, m.size, m.gal.cat.rgb, m.glow, m.flash, real, a, m.hover, m.mod.fav && m.favAmt > 0.5);
    }
  }

  function drawTail(ctx, m, real, a) {
    const col = U.mix(m.gal.cat.rgb, WHITE, 0.25);
    let px = m.tx, py = m.ty;
    ctx.globalCompositeOperation = 'lighter';
    m.tail.forEach((p, i) => {
      const t = 1 - i / m.tail.length;
      ctx.strokeStyle = U.rgba(col, a * t * 0.7);
      ctx.lineWidth = Math.max(0.5, m.size * 0.9 * t);
      ctx.beginPath(); ctx.moveTo(px, py); ctx.lineTo(p[0], p[1]); ctx.stroke();
      px = p[0]; py = p[1];
    });
    ctx.globalCompositeOperation = 'source-over';
  }

  function favMarker(ctx, x, y, s, light, a) {
    ctx.strokeStyle = U.rgba(light, 0.6 * a);
    ctx.lineWidth = 1;
    const r0 = s * 2.1 + 2, r1 = s * 2.9 + 3;
    ctx.beginPath();
    for (let i = 0; i < 4; i++) {
      const an = i * Math.PI / 2 + Math.PI / 4;
      ctx.moveTo(x + Math.cos(an) * r0, y + Math.sin(an) * r0);
      ctx.lineTo(x + Math.cos(an) * r1, y + Math.sin(an) * r1);
    }
    ctx.stroke();
  }

  function drawStar(ctx, x, y, s, rgb, glow, flash, real, a, hover, fav) {
    const light = U.mix(rgb, WHITE, 0.4);
    if (real) {
      ctx.globalCompositeOperation = 'lighter';
      if (glow > 0.01) {
        const img = CG.Sprites.glow(light, 64);
        const hs = s * (2.4 + Math.min(s, 7) * 0.5 + 2 * hover);
        ctx.globalAlpha = a * glow * 0.85;
        ctx.drawImage(img, x - hs, y - hs, hs * 2, hs * 2);
      }
      const core = U.mix(EMBER, U.mix(light, WHITE, 0.6), glow);
      ctx.globalAlpha = a * (0.8 + 0.2 * glow);
      ctx.fillStyle = U.rgba(core, 1);
      ctx.beginPath(); ctx.arc(x, y, Math.max(1.3, s * (0.45 + 0.23 * glow)), 0, TAU); ctx.fill();
      if (glow < 0.5) {
        ctx.strokeStyle = U.rgba(U.mix(EMBER, light, 0.4), 0.45 * a * (1 - glow));
        ctx.lineWidth = 1;
        ctx.beginPath(); ctx.arc(x, y, s * 1.1 + 1.5, 0, TAU); ctx.stroke();
      }
      if (glow > 0.3 && s > 3) {
        const L = s * 4.5 * glow;
        ctx.strokeStyle = U.rgba(light, 0.35 * a * glow);
        ctx.lineWidth = 0.8;
        ctx.beginPath();
        ctx.moveTo(x - L, y); ctx.lineTo(x + L, y);
        ctx.moveTo(x, y - L); ctx.lineTo(x, y + L);
        ctx.stroke();
      }
      ctx.globalAlpha = 1;
      ctx.globalCompositeOperation = 'source-over';
    } else {
      ctx.globalAlpha = a;
      if (glow > 0.05) {
        ctx.fillStyle = U.rgba(light, 0.25 + 0.75 * glow);
        ctx.beginPath(); ctx.arc(x, y, s * 0.72, 0, TAU); ctx.fill();
        ctx.strokeStyle = U.rgba(rgb, 0.8 * glow);
        ctx.lineWidth = 1;
        ctx.beginPath(); ctx.arc(x, y, s * 1.45, 0, TAU); ctx.stroke();
      }
      if (glow < 0.95) {
        ctx.strokeStyle = U.rgba([150, 170, 195], 0.7 * (1 - glow));
        ctx.lineWidth = 1;
        ctx.beginPath(); ctx.arc(x, y, s * 0.72, 0, TAU); ctx.stroke();
      }
      ctx.globalAlpha = 1;
    }
    if (fav) {
      // small four-point marker: a favorite is a "named" star
      ctx.strokeStyle = U.rgba(light, 0.6 * a);
      ctx.lineWidth = 1;
      const r0 = s * 2.1, r1 = s * 2.9;
      ctx.beginPath();
      for (let i = 0; i < 4; i++) {
        const an = i * Math.PI / 2 + Math.PI / 4;
        ctx.moveTo(x + Math.cos(an) * r0, y + Math.sin(an) * r0);
        ctx.lineTo(x + Math.cos(an) * r1, y + Math.sin(an) * r1);
      }
      ctx.stroke();
    }
    if (hover > 0.02) {
      ctx.strokeStyle = U.rgba(WHITE, 0.55 * hover * a);
      ctx.lineWidth = 1;
      ctx.beginPath(); ctx.arc(x, y, s * 2 + 4, 0, TAU); ctx.stroke();
    }
    if (flash > 0) drawFlash(ctx, x, y, s, rgb, flash, real, a);
  }

  // ignition: the star swells in brightness and settles; nothing expands outwards
  function drawFlash(ctx, x, y, s, rgb, flash, real, a) {
    ctx.globalCompositeOperation = 'lighter';
    const img = CG.Sprites.glow(U.mix(rgb, WHITE, 0.6), 64);
    const hs = s * (3.2 + 1.2 * flash);
    ctx.globalAlpha = flash * flash * 0.8 * a;
    ctx.drawImage(img, x - hs, y - hs, hs * 2, hs * 2);
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';
  }

  function activeHalo(ctx, x, y, r, base, act, a) {
    const k = U.easeOut(Math.min(1, act * 1.6)); // holds while editing, then fades
    ctx.globalCompositeOperation = 'lighter';
    const img = CG.Sprites.glow(U.mix(base, WHITE, 0.35), 64);
    const hs = r * 2.6;
    ctx.globalAlpha = 0.45 * k * a;
    ctx.drawImage(img, x - hs, y - hs, hs * 2, hs * 2);
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';
    ctx.strokeStyle = U.rgba(U.mix(base, WHITE, 0.6), 0.55 * k * a);
    ctx.lineWidth = 1.2;
    ctx.beginPath(); ctx.arc(x, y, r + 4, 0, TAU); ctx.stroke();
  }

  // ---------------------------------------------------------- star system
  function planetColor(s, cat) {
    switch (s.type) {
      case 'bool': return s.value ? U.mix(cat, WHITE, 0.15) : [58, 64, 78];
      case 'number': return U.mix([110, 150, 205], cat, 0.25);
      case 'enum': return U.mix([205, 160, 115], cat, 0.15);
      case 'color': return s.rt && s.rt.col ? s.rt.col : U.hex(s.value);
      case 'key': return U.mix([160, 150, 205], cat, 0.15);
    }
    return [150, 150, 150];
  }

  function system(ctx, real) {
    const S = CG.S, sys = CG.World.sys;
    if (!sys) return;
    const a = sys.vis;
    const m = sys.m, cat = m.gal.cat.rgb;
    const z = S.cam.zoom;
    const cx = sys.tcx, cy = sys.tcy;

    // orbits + number tracks
    for (const pl of sys.planets) {
      const R = pl.P.orbitR * z;
      const s = pl.s;
      const focusDim = (S.level === 3 && S.focusSet !== s ? 0.45 : 1) * pl.appear;
      if (real) {
        ctx.strokeStyle = U.rgba(WHITE, (0.06 + 0.08 * s.rt.hover) * a * focusDim);
        ctx.lineWidth = 1;
      }
      if (real) { ctx.beginPath(); ctx.arc(cx, cy, R, 0, TAU); ctx.stroke(); }
      else {
        ctx.fillStyle = U.rgba(cat, (0.35 + 0.35 * s.rt.hover) * a * focusDim);
        dotEllipse(ctx, cx, cy, R, R, 8, 1.3);
      }
      if (s.type === 'number') {
        const a0 = pl.P.ac - K.SPAN, a1 = pl.P.ac + K.SPAN;
        ctx.lineWidth = real ? 3 : 2;
        ctx.strokeStyle = U.rgba(WHITE, 0.12 * a * focusDim);
        ctx.beginPath(); ctx.arc(cx, cy, R, a0, a1); ctx.stroke();
        ctx.strokeStyle = U.rgba(U.mix(cat, WHITE, 0.3), (0.55 + 0.3 * s.rt.hover) * a * focusDim);
        ctx.beginPath(); ctx.arc(cx, cy, R, a0, s.rt.ang); ctx.stroke();
        // end ticks
        ctx.lineWidth = 1;
        ctx.strokeStyle = U.rgba(WHITE, 0.4 * a * focusDim);
        for (const an of [a0, a1]) {
          ctx.beginPath();
          ctx.moveTo(cx + Math.cos(an) * (R - 6), cy + Math.sin(an) * (R - 6));
          ctx.lineTo(cx + Math.cos(an) * (R + 6), cy + Math.sin(an) * (R + 6));
          ctx.stroke();
        }
        if (!real) {
          for (let i = 1; i < 10; i++) {
            const an = a0 + (a1 - a0) * i / 10;
            ctx.beginPath();
            ctx.moveTo(cx + Math.cos(an) * (R - 3), cy + Math.sin(an) * (R - 3));
            ctx.lineTo(cx + Math.cos(an) * (R + 3), cy + Math.sin(an) * (R + 3));
            ctx.stroke();
          }
        }
      }
    }

    drawSysStar(ctx, cx, cy, sys.starPx, cat, m.glow, m.flash, real, a, m.hover);

    for (const pl of sys.planets) {
      const focusDim = (S.level === 3 && S.focusSet !== pl.s ? 0.5 : 1) * pl.appear;
      drawPlanet(ctx, pl, sys, real, a * focusDim, cx, cy);
      // dust (unformed moons of a disabled parent)
      const kids = pl.s.children;
      if (kids.length && pl.s.type === 'bool' && pl.s.rt.form < 0.98) {
        const r = U.rng(U.hashStr(pl.s.id));
        const da = (1 - pl.s.rt.form) * a * focusDim;
        const dustCol = U.mix(cat, WHITE, 0.45);
        // the ring follows the moons' orbit: the dust contracts into moons as they form
        const RR = Math.max(pl.px + 10, K.MOON_ORBIT * U.lerp(1.7, 1.2, pl.s.rt.form) * z);
        const tilt = 0.42, rot = -0.3;
        // faint continuous band so the ring reads as a shape, not as noise
        ctx.save();
        ctx.translate(pl.tx, pl.ty);
        ctx.rotate(rot);
        ctx.scale(1, tilt);
        ctx.lineWidth = Math.max(5, RR * 0.22);
        ctx.strokeStyle = U.rgba(dustCol, (real ? 0.1 : 0.14) * da);
        ctx.beginPath(); ctx.arc(0, 0, RR, 0, TAU); ctx.stroke();
        ctx.lineWidth = 1;
        ctx.strokeStyle = U.rgba(dustCol, (real ? 0.22 : 0.35) * da);
        if (!real) ctx.setLineDash([2, 4]);
        ctx.beginPath(); ctx.arc(0, 0, RR, 0, TAU); ctx.stroke();
        ctx.setLineDash([]);
        ctx.restore();
        // grains, brighter on the near side
        ctx.globalCompositeOperation = 'lighter';
        for (let i = 0; i < 120; i++) {
          const an = r() * TAU + S.T * 0.12 * (0.6 + r() * 0.8);
          const rr = RR * (0.82 + r() * 0.36);
          const lx0 = Math.cos(an) * rr, ly0 = Math.sin(an) * rr * tilt;
          const x = pl.tx + lx0 * Math.cos(rot) - ly0 * Math.sin(rot);
          const y = pl.ty + lx0 * Math.sin(rot) + ly0 * Math.cos(rot);
          const near = 0.55 + 0.45 * Math.sin(an);
          const sz = 0.9 + r() * 1.6;
          ctx.fillStyle = U.rgba(dustCol, (0.35 + 0.5 * r()) * near * da);
          ctx.fillRect(x - sz / 2, y - sz / 2, sz, sz);
        }
        ctx.globalCompositeOperation = 'source-over';
      }
      for (const mo of pl.moons) {
        if (mo.form < 0.02) continue;
        drawMoon(ctx, mo, sys, real, a * focusDim * mo.form, cx, cy);
      }
    }
  }

  function drawSysStar(ctx, x, y, r, cat, glow, flash, real, a, hover) {
    const S = CG.S;
    const hot = U.mix(cat, WHITE, 0.55);
    if (real) {
      ctx.globalCompositeOperation = 'lighter';
      const img = CG.Sprites.glow(U.mix(hot, glow > 0.5 ? WHITE : EMBER, 0.2), 128);
      const cor = r * (3.2 + 1.2 * glow + 0.3 * hover);
      ctx.globalAlpha = a * (0.25 + 0.75 * glow);
      ctx.drawImage(img, x - cor, y - cor, cor * 2, cor * 2);
      ctx.globalAlpha = a;
      ctx.globalCompositeOperation = 'source-over';
      const g = ctx.createRadialGradient(x - r * 0.15, y - r * 0.15, 0, x, y, r);
      const lit = U.mix([110, 40, 28], WHITE, glow);
      const edge = U.mix([60, 18, 12], hot, glow);
      g.addColorStop(0, U.rgba(lit, 1));
      g.addColorStop(0.7, U.rgba(U.mix(lit, edge, 0.6), 1));
      g.addColorStop(1, U.rgba(edge, 1));
      ctx.fillStyle = g;
      ctx.beginPath(); ctx.arc(x, y, r * (0.85 + 0.15 * glow), 0, TAU); ctx.fill();
      ctx.globalAlpha = 1;
    } else {
      ctx.globalAlpha = a;
      ctx.fillStyle = U.rgba(cat, 0.12 + 0.3 * glow);
      ctx.beginPath(); ctx.arc(x, y, r, 0, TAU); ctx.fill();
      ctx.strokeStyle = U.rgba(U.mix(cat, WHITE, 0.4), 0.5 + 0.5 * glow);
      ctx.lineWidth = 1.5;
      ctx.beginPath(); ctx.arc(x, y, r, 0, TAU); ctx.stroke();
      const rot = S.T * 0.3;
      ctx.setLineDash([4, 6]);
      ctx.strokeStyle = U.rgba(cat, 0.45 * (0.3 + glow));
      ctx.beginPath(); ctx.arc(x, y, r * 1.35, rot, rot + TAU); ctx.stroke();
      ctx.setLineDash([]);
      ctx.fillStyle = U.rgba(WHITE, 0.4 + 0.6 * glow);
      ctx.beginPath(); ctx.arc(x, y, r * 0.18, 0, TAU); ctx.fill();
      ctx.globalAlpha = 1;
    }
    if (hover > 0.02) {
      ctx.strokeStyle = U.rgba(WHITE, 0.4 * hover * a);
      ctx.lineWidth = 1;
      ctx.beginPath(); ctx.arc(x, y, r * 1.18 + 6, 0, TAU); ctx.stroke();
    }
    if (flash > 0) drawFlash(ctx, x, y, r * 0.8, cat, flash, real, a);
  }

  function sphere(ctx, x, y, r, base, lx, ly, a, real, night) {
    if (real) {
      const g = ctx.createRadialGradient(x + lx * r * 0.5, y + ly * r * 0.5, r * 0.05, x, y, r * 1.05);
      g.addColorStop(0, U.rgba(U.mix(base, WHITE, 0.45), a));
      g.addColorStop(0.45, U.rgba(base, a));
      g.addColorStop(1, U.rgba(U.mix(base, [0, 0, 0], night ? 0.92 : 0.82), a));
      ctx.fillStyle = g;
      ctx.beginPath(); ctx.arc(x, y, r, 0, TAU); ctx.fill();
    } else {
      ctx.fillStyle = U.rgba(base, (night ? 0.12 : 0.45) * a);
      ctx.beginPath(); ctx.arc(x, y, r, 0, TAU); ctx.fill();
      ctx.strokeStyle = U.rgba(U.mix(base, WHITE, 0.35), (night ? 0.55 : 0.95) * a);
      ctx.lineWidth = 1.3;
      if (night) ctx.setLineDash([3, 3]);
      ctx.beginPath(); ctx.arc(x, y, r, 0, TAU); ctx.stroke();
      ctx.setLineDash([]);
    }
  }

  function drawPlanet(ctx, pl, sys, real, a, cx, cy) {
    const S = CG.S;
    const s = pl.s, x = pl.tx, y = pl.ty, r = pl.px;
    const cat = sys.m.gal.cat.rgb;
    const base = planetColor(s, cat);
    let lx = cx - x, ly = cy - y;
    const ll = U.len(lx, ly) || 1; lx /= ll; ly /= ll;
    const night = s.type === 'bool' && !s.value;

    if (s.type === 'bool' && s.rt.form > 0.02) {
      // atmosphere glow when on
      ctx.globalCompositeOperation = 'lighter';
      const img = CG.Sprites.glow(U.mix(cat, WHITE, 0.3), 64);
      const hs = r * 2.6;
      ctx.globalAlpha = (real ? 0.5 : 0.35) * s.rt.form * a;
      ctx.drawImage(img, x - hs, y - hs, hs * 2, hs * 2);
      ctx.globalAlpha = 1;
      ctx.globalCompositeOperation = 'source-over';
    }
    if (s.type === 'key') {
      // ring behind
      ctx.strokeStyle = U.rgba(U.mix(base, WHITE, 0.3), (s.rt.listen ? 0.5 + 0.5 * Math.sin(S.time * 10) : 0.55) * a);
      ctx.lineWidth = Math.max(1.5, r * 0.18);
      ctx.beginPath(); ctx.ellipse(x, y, r * 2, r * 0.62, -0.35, Math.PI, TAU); ctx.stroke();
    }
    sphere(ctx, x, y, r, base, lx, ly, a, real, night);
    if (real && night) {
      // thin lit rim facing the star
      ctx.strokeStyle = U.rgba([190, 200, 220], 0.45 * a);
      ctx.lineWidth = 1;
      const la = Math.atan2(ly, lx);
      ctx.beginPath(); ctx.arc(x, y, r, la - 1.1, la + 1.1); ctx.stroke();
    }
    if (s.type === 'key') {
      ctx.strokeStyle = U.rgba(U.mix(base, WHITE, 0.3), (s.rt.listen ? 0.5 + 0.5 * Math.sin(S.time * 10) : 0.55) * a);
      ctx.lineWidth = Math.max(1.5, r * 0.18);
      ctx.beginPath(); ctx.ellipse(x, y, r * 2, r * 0.62, -0.35, 0, Math.PI); ctx.stroke();
    }
    if (s.type === 'enum') {
      const n = s.options.length, sel = s.options.indexOf(s.value);
      const R = r + Math.max(4, r * 0.3);
      const gap = 0.16;
      ctx.lineWidth = Math.max(2, r * 0.16);
      for (let i = 0; i < n; i++) {
        const a0 = -Math.PI / 2 + (i / n) * TAU + gap / 2, a1 = a0 + TAU / n - gap;
        ctx.strokeStyle = U.rgba(WHITE, 0.16 * a);
        ctx.beginPath(); ctx.arc(x, y, R, a0, a1); ctx.stroke();
      }
      const segPos = s.rt.seg != null ? s.rt.seg : sel;
      const h0 = -Math.PI / 2 + (segPos / n) * TAU + gap / 2;
      ctx.strokeStyle = U.rgba(U.mix(base, WHITE, 0.5), a);
      ctx.beginPath(); ctx.arc(x, y, R, h0, h0 + TAU / n - gap); ctx.stroke();
    }
    if (s.type === 'color' && S.level === 3 && S.focusSet === s) hueRing(ctx, pl, a);
    if (s.type === 'color' && real) {
      ctx.globalCompositeOperation = 'lighter';
      const img = CG.Sprites.glow(base, 64);
      const hs = r * 2.2;
      ctx.globalAlpha = 0.3 * a;
      ctx.drawImage(img, x - hs, y - hs, hs * 2, hs * 2);
      ctx.globalAlpha = 1;
      ctx.globalCompositeOperation = 'source-over';
    }
    const hueShown = s.type === 'color' && S.level === 3 && S.focusSet === s;
    if (!hueShown && (s.rt.hover > 0.02 || s.rt.focus > 0.02)) {
      ctx.strokeStyle = U.rgba(WHITE, Math.max(0.5 * s.rt.hover, 0.7 * s.rt.focus) * a);
      ctx.lineWidth = 1;
      if (s.rt.focus > 0.02) ctx.setLineDash([5, 5]);
      ctx.beginPath(); ctx.arc(x, y, r + 9 + 4 * s.rt.focus, S.T * 0.5, S.T * 0.5 + TAU); ctx.stroke();
      ctx.setLineDash([]);
    }
    if (s.rt.active > 0) activeHalo(ctx, x, y, r, base, s.rt.active, a);
  }

  function hueRing(ctx, pl, a) {
    const s = pl.s, x = pl.tx, y = pl.ty;
    const R = CG.World.hueRingR(pl);
    const g = ctx.createConicGradient(-Math.PI / 2, x, y);
    for (let i = 0; i <= 12; i++) g.addColorStop(i / 12, U.rgba(U.hsv2rgb(i * 30, 0.85, 1), 1));
    ctx.globalAlpha = 0.9 * a;
    ctx.strokeStyle = g;
    ctx.lineWidth = 7;
    ctx.beginPath(); ctx.arc(x, y, R, 0, TAU); ctx.stroke();
    ctx.globalAlpha = 1;
    const hsv = U.rgb2hsv(U.hex(s.value));
    const an = (hsv[0] / 360) * TAU - Math.PI / 2;
    const kx = x + Math.cos(an) * R, ky = y + Math.sin(an) * R;
    ctx.fillStyle = s.value;
    ctx.strokeStyle = U.rgba(WHITE, 0.95 * a);
    ctx.lineWidth = 2;
    ctx.beginPath(); ctx.arc(kx, ky, 7.5, 0, TAU); ctx.fill(); ctx.stroke();
  }

  function drawMoon(ctx, mo, sys, real, a, cx, cy) {
    const s = mo.s;
    const cat = sys.m.gal.cat.rgb;
    const r = sys.mPx * (0.5 + 0.5 * mo.form) * (1 + 0.2 * s.rt.hover) * CG.World.pop(s);
    const base = planetColor(s, cat);
    let lx = cx - mo.tx, ly = cy - mo.ty;
    const ll = U.len(lx, ly) || 1; lx /= ll; ly /= ll;
    if (s.type === 'bool' && s.value) {
      ctx.globalCompositeOperation = 'lighter';
      const img = CG.Sprites.glow(U.mix(cat, WHITE, 0.3), 64);
      ctx.globalAlpha = 0.35 * a;
      ctx.drawImage(img, mo.tx - r * 2.4, mo.ty - r * 2.4, r * 4.8, r * 4.8);
      ctx.globalAlpha = 1;
      ctx.globalCompositeOperation = 'source-over';
    }
    sphere(ctx, mo.tx, mo.ty, r, base, lx, ly, a, real, s.type === 'bool' && !s.value);
    if (s.type === 'enum') {
      const n = s.options.length, sel = s.options.indexOf(s.value);
      ctx.lineWidth = 1.5;
      for (let i = 0; i < n; i++) {
        const a0 = -Math.PI / 2 + (i / n) * TAU + 0.12, a1 = a0 + TAU / n - 0.24;
        ctx.strokeStyle = U.rgba(WHITE, 0.15 * a);
        ctx.beginPath(); ctx.arc(mo.tx, mo.ty, r + 3.5, a0, a1); ctx.stroke();
      }
      const segPos = s.rt.seg != null ? s.rt.seg : sel;
      const h0 = -Math.PI / 2 + (segPos / n) * TAU + 0.12;
      ctx.strokeStyle = U.rgba(WHITE, 0.9 * a);
      ctx.beginPath(); ctx.arc(mo.tx, mo.ty, r + 3.5, h0, h0 + TAU / n - 0.24); ctx.stroke();
    }
    const mt = CG.World.moonTrack(mo, sys);
    if (mt) {
      const f = U.clamp((s.value - s.min) / (s.max - s.min || 1), 0, 1);
      const a0 = mt.ac - mt.span, a1 = mt.ac + mt.span, av = a0 + (a1 - a0) * f;
      const R = mt.R;
      ctx.lineCap = 'round';
      ctx.lineWidth = 3.5;
      ctx.strokeStyle = U.rgba(WHITE, 0.16 * a);
      ctx.beginPath(); ctx.arc(mo.tx, mo.ty, R, a0, a1); ctx.stroke();
      ctx.strokeStyle = U.rgba(U.mix(cat, WHITE, 0.35), (0.75 + 0.25 * s.rt.hover) * a);
      ctx.beginPath(); ctx.arc(mo.tx, mo.ty, R, a0, av); ctx.stroke();
      ctx.fillStyle = U.rgba(WHITE, a);
      ctx.beginPath(); ctx.arc(mo.tx + Math.cos(av) * R, mo.ty + Math.sin(av) * R, 3.2 + 1.2 * s.rt.hover, 0, TAU); ctx.fill();
    } else if (s.rt.hover > 0.02) {
      ctx.strokeStyle = U.rgba(WHITE, 0.6 * s.rt.hover * a);
      ctx.lineWidth = 1;
      ctx.beginPath(); ctx.arc(mo.tx, mo.ty, r + 6, 0, TAU); ctx.stroke();
    }
    if (s.rt.active > 0) activeHalo(ctx, mo.tx, mo.ty, r, base, s.rt.active, a);
  }

  // ---------------------------------------------------------- drag overlays
  function dragOverlays(ctx, real) {
    const S = CG.S, W = CG.World, cam = S.cam;
    const d = S.drag;
    if (!d || !d.active) return;
    const c = cam.toScreen(0, 0);
    if (d.kind === 'galaxy') {
      const g = d.g;
      const r = U.len(g.drag.x, g.drag.y);
      const PY = K.PY;
      // Roche limit
      const near = U.smooth(K.R_MIN * 1.6, K.R_MIN, r);
      ctx.strokeStyle = `rgba(255,90,70,${(0.18 + 0.6 * near).toFixed(3)})`;
      ctx.lineWidth = 1 + near;
      dashEllipse(ctx, c[0], c[1], K.R_MIN * cam.zoom, K.R_MIN * cam.zoom * PY, 6, 6);
      ctx.strokeStyle = 'rgba(160,190,255,0.15)';
      ctx.lineWidth = 1;
      ctx.beginPath(); ctx.ellipse(c[0], c[1], K.R_MAX * cam.zoom, K.R_MAX * cam.zoom * PY, 0, 0, TAU); ctx.stroke();
      // predicted orbit
      const rr = U.len(g.px, g.py) * cam.zoom;
      ctx.strokeStyle = U.rgba(U.mix(g.cat.rgb, WHITE, 0.3), 0.75);
      dashEllipse(ctx, c[0], c[1], rr, rr * PY, 10, 8, S.time * 20);
      // direction of orbital motion
      const ga = Math.atan2(g.py, g.px) + 0.18;
      const ax = c[0] + Math.cos(ga) * rr, ay = c[1] + Math.sin(ga) * rr * PY;
      const ta = Math.atan2(Math.cos(ga) * PY, -Math.sin(ga));
      ctx.fillStyle = U.rgba(U.mix(g.cat.rgb, WHITE, 0.3), 0.85);
      ctx.beginPath();
      ctx.moveTo(ax + Math.cos(ta) * 8, ay + Math.sin(ta) * 8);
      ctx.lineTo(ax + Math.cos(ta + 2.5) * 6, ay + Math.sin(ta + 2.5) * 6);
      ctx.lineTo(ax + Math.cos(ta - 2.5) * 6, ay + Math.sin(ta - 2.5) * 6);
      ctx.closePath(); ctx.fill();
      // Hill spheres
      for (const o of W.gals) {
        const dd = U.len(o.px - g.px, o.py - g.py);
        const clash = o !== g && dd < K.HILL * 2.05;
        ctx.strokeStyle = clash ? 'rgba(255,140,90,0.55)' : U.rgba(o.cat.rgb, o === g ? 0.4 : 0.14);
        ctx.lineWidth = 1;
        if (o === g) { ctx.beginPath(); ctx.ellipse(o.tx, o.ty, K.HILL * cam.zoom, K.HILL * cam.zoom * PY, 0, 0, TAU); ctx.stroke(); }
        else dashEllipse(ctx, o.tx, o.ty, K.HILL * cam.zoom, K.HILL * cam.zoom * PY, 3, 5);
      }
    } else if (d.kind === 'fav') {
      const m = d.m, g = m.gal;
      for (const L of ['L1', 'L4', 'L5']) {
        const p = W.lagPoint(g, L);
        const sp = cam.toScreen(p.x, p.y);
        const on = d.nearest === L;
        ctx.strokeStyle = U.rgba(on ? WHITE : g.cat.rgb, on ? 0.9 : 0.5);
        ctx.lineWidth = on ? 1.6 : 1;
        ctx.beginPath(); ctx.arc(sp[0], sp[1], on ? 16 : 11, 0, TAU); ctx.stroke();
        ctx.beginPath();
        ctx.moveTo(sp[0] - 20, sp[1]); ctx.lineTo(sp[0] - 13, sp[1]);
        ctx.moveTo(sp[0] + 20, sp[1]); ctx.lineTo(sp[0] + 13, sp[1]);
        ctx.moveTo(sp[0], sp[1] - 20); ctx.lineTo(sp[0], sp[1] - 13);
        ctx.moveTo(sp[0], sp[1] + 20); ctx.lineTo(sp[0], sp[1] + 13);
        ctx.stroke();
      }
    } else if (d.kind === 'star') {
      const g = d.m.gal;
      const M = g.m, z = cam.zoom;
      ctx.save();
      ctx.transform(M[0] * z, M[2] * z, M[1] * z, M[3] * z, g.tx, g.ty);
      ctx.lineWidth = 1 / z;
      ctx.strokeStyle = U.rgba(g.cat.rgb, 0.45);
      ctx.setLineDash([6 / z, 6 / z]);
      ctx.beginPath(); ctx.arc(0, 0, K.STAR_MAX, 0, TAU); ctx.stroke();
      ctx.beginPath(); ctx.arc(0, 0, K.STAR_MIN, 0, TAU); ctx.stroke();
      ctx.setLineDash([]);
      ctx.restore();
      for (const o of g.mods) {
        if (o.favAmt > 0.5) continue;
        ctx.strokeStyle = U.rgba(WHITE, o === d.m ? 0.4 : 0.1);
        ctx.lineWidth = 1;
        ctx.beginPath(); ctx.arc(o.tx, o.ty, (K.STAR_GAP / 2) * z, 0, TAU); ctx.stroke();
      }
    }
  }

  function fallbackHole(ctx) {
    const S = CG.S, bh = S.bh;
    if (bh.rs < 1) return;
    const g = ctx.createRadialGradient(bh.x, bh.y, bh.rs * 0.9, bh.x, bh.y, bh.rs * 3.2);
    g.addColorStop(0, 'rgba(255,200,140,0.9)');
    g.addColorStop(0.15, 'rgba(255,140,60,0.45)');
    g.addColorStop(1, 'rgba(120,30,10,0)');
    ctx.fillStyle = g;
    ctx.beginPath(); ctx.ellipse(bh.x, bh.y, bh.rs * 3.3, bh.rs * 0.9, -0.13, 0, TAU); ctx.fill();
    ctx.fillStyle = '#000';
    ctx.beginPath(); ctx.arc(bh.x, bh.y, bh.rs, 0, TAU); ctx.fill();
    ctx.strokeStyle = 'rgba(255,220,180,0.9)';
    ctx.lineWidth = 1.5;
    ctx.beginPath(); ctx.arc(bh.x, bh.y, bh.rs * 1.03, 0, TAU); ctx.stroke();
  }

  // =====================================================================
  // HUD (not post-processed: always crisp)
  // =====================================================================
  // Text is the most expensive thing the HUD draws. Every distinct label is
  // rasterised once into a shared atlas; with WebGL the HUD text is then drawn
  // by the GPU in a single call (CG.Draw.textQuads), otherwise blitted here.
  const labelCache = new Map();
  const measureCtx = document.createElement('canvas').getContext('2d');
  const ATLAS = 2048;
  const atlas = document.createElement('canvas');
  atlas.width = atlas.height = ATLAS;
  // CPU-backed on purpose: new labels are uploaded as small pixel rects, and
  // reading back from a GPU canvas would copy the whole 2048^2 atlas each time
  const atlasCtx = atlas.getContext('2d', { willReadFrequently: true });
  D.atlasCtx = atlasCtx;
  const shelf = { x: 0, y: 0, h: 0 };
  const dirty = [];
  D.atlas = atlas;
  D.atlasDirty = dirty;
  D.atlasGen = 0;
  function atlasReset() {
    labelCache.clear();
    atlasCtx.setTransform(1, 0, 0, 1, 0, 0);
    atlasCtx.clearRect(0, 0, ATLAS, ATLAS);
    shelf.x = shelf.y = shelf.h = 0;
    dirty.length = 0;
    D.atlasGen++;
  }
  function labelSprite(str, o) {
    const S = CG.S, dpr = S.dpr;
    const weight = o.weight || 500, size = o.size || 12, ls = o.ls || 0;
    const halo = o.halo || 0, haloW = halo ? o.haloW || 4 : 0;
    const key = str + '\u0001' + weight + '|' + size + '|' + ls + '|' + o.color + '|' + halo + '|' + haloW + '|' + dpr;
    let sp = labelCache.get(key);
    if (sp) return sp;
    const font = `${weight} ${size}px ${FONT}`;
    measureCtx.font = font;
    measureCtx.letterSpacing = ls + 'px';
    const w = measureCtx.measureText(str).width;
    const pad = Math.ceil(haloW / 2) + 2;
    const h = Math.ceil(size * 1.5) + pad * 2;
    const pw = Math.ceil((w + pad * 2) * dpr) + 2, ph = Math.ceil(h * dpr) + 2;
    if (shelf.x + pw > ATLAS) { shelf.x = 0; shelf.y += shelf.h; shelf.h = 0; }
    if (shelf.y + ph > ATLAS) { atlasReset(); }
    const px = shelf.x + 1, py = shelf.y + 1;
    shelf.x += pw; shelf.h = Math.max(shelf.h, ph);
    const g = atlasCtx;
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.clearRect(px - 1, py - 1, pw, ph);
    g.setTransform(dpr, 0, 0, dpr, px, py);
    g.font = font;
    g.letterSpacing = ls + 'px';
    g.textAlign = 'left';
    g.textBaseline = 'middle';
    if (halo) {
      g.lineJoin = 'round';
      g.strokeStyle = `rgba(0,0,0,${halo})`;
      g.lineWidth = haloW;
      g.strokeText(str, pad, h / 2);
    }
    g.fillStyle = o.color;
    g.fillText(str, pad, h / 2);
    dirty.push([px - 1, py - 1, pw, ph]);
    const cw = (pw - 2) / dpr, ch = (ph - 2) / dpr;
    sp = { px, py, pw: pw - 2, ph: ph - 2, w, h, pad, cw, ch };
    labelCache.set(key, sp);
    return sp;
  }

  // GPU text quads collected while drawing the HUD (device px, premultiplied)
  const quads = { data: new Float32Array(6 * 5 * 512), n: 0 };
  D.textQuads = quads;
  // HUD transform is always a plain dpr scale; rotation (arc text) is explicit
  function pushQuad(ctx, sp, x0, y0, rot, ax, ay) {
    if (quads.n * 30 + 30 > quads.data.length) {
      const nd = new Float32Array(quads.data.length * 2);
      nd.set(quads.data); quads.data = nd;
    }
    const k = CG.S.dpr, a = ctx.globalAlpha;
    const u0 = sp.px / ATLAS, v0 = sp.py / ATLAS, u1 = (sp.px + sp.pw) / ATLAS, v1 = (sp.py + sp.ph) / ATLAS;
    let xa = x0, ya = y0, xb = x0 + sp.cw, yb = y0, xc = x0, yc = y0 + sp.ch, xd = xb, yd = yc;
    if (rot) {
      const c = Math.cos(rot), s = Math.sin(rot);
      const R = (x, y) => [ax + (x - ax) * c - (y - ay) * s, ay + (x - ax) * s + (y - ay) * c];
      [xa, ya] = R(xa, ya); [xb, yb] = R(xb, yb); [xc, yc] = R(xc, yc); [xd, yd] = R(xd, yd);
    }
    const d = quads.data;
    let o = quads.n * 30;
    d[o++] = xa * k; d[o++] = ya * k; d[o++] = u0; d[o++] = v0; d[o++] = a;
    d[o++] = xb * k; d[o++] = yb * k; d[o++] = u1; d[o++] = v0; d[o++] = a;
    d[o++] = xc * k; d[o++] = yc * k; d[o++] = u0; d[o++] = v1; d[o++] = a;
    d[o++] = xb * k; d[o++] = yb * k; d[o++] = u1; d[o++] = v0; d[o++] = a;
    d[o++] = xd * k; d[o++] = yd * k; d[o++] = u1; d[o++] = v1; d[o++] = a;
    d[o++] = xc * k; d[o++] = yc * k; d[o++] = u0; d[o++] = v1; d[o++] = a;
    quads.n++;
  }

  function txt(ctx, str, x, y, o) {
    if (!str) return 0;
    if (o.canvas || !CG.Post.ok) {
      // direct canvas text (used on top of canvas-drawn backgrounds: pills, tooltip)
      ctx.font = `${o.weight || 500} ${o.size || 12}px ${FONT}`;
      ctx.textAlign = o.align || 'left';
      ctx.textBaseline = o.base || 'middle';
      ctx.letterSpacing = (o.ls || 0) + 'px';
      if (o.halo) {
        ctx.lineJoin = 'round';
        ctx.strokeStyle = `rgba(0,0,0,${o.halo})`;
        ctx.lineWidth = o.haloW || 4;
        ctx.strokeText(str, x, y);
      }
      ctx.fillStyle = o.color;
      ctx.fillText(str, x, y);
      return ctx.measureText(str).width;
    }
    const sp = labelSprite(String(str), o);
    const align = o.align || 'left';
    const dx = align === 'center' ? -sp.w / 2 : align === 'right' ? -sp.w : 0;
    const base = o.base || 'middle';
    const dy = base === 'middle' ? -sp.h / 2 : base === 'top' ? -sp.pad : -sp.h + sp.pad;
    pushQuad(ctx, sp, x + dx - sp.pad, y + dy, o.rot || 0, x, y);
    return sp.w;
  }
  D.clearLabels = atlasReset;

  // name with highlighted match indices
  function richName(ctx, name, idx, x, y, o, hiColor) {
    ctx.font = `${o.weight || 500} ${o.size || 12}px ${FONT}`;
    ctx.letterSpacing = (o.ls || 0) + 'px';
    const total = ctx.measureText(name).width;
    let cx = o.align === 'right' ? x - total : o.align === 'center' ? x - total / 2 : x;
    const set = new Set(idx || []);
    let i = 0;
    while (i < name.length) {
      const hi = set.has(i);
      let j = i;
      while (j < name.length && set.has(j) === hi) j++;
      const part = name.slice(i, j);
      const w = txt(ctx, part, cx, y, Object.assign({}, o, { align: 'left', color: hi ? hiColor : o.color }));
      cx += w;
      i = j;
    }
    return total;
  }

  function fmtValue(s) {
    switch (s.type) {
      case 'bool': return s.value ? 'ON' : 'OFF';
      case 'number': {
        const dec = s.step < 1 ? Math.min(3, Math.ceil(-Math.log10(s.step))) : 0;
        return s.value.toFixed(dec) + (s.unit ? ' ' + s.unit : '');
      }
      case 'enum': return s.value;
      case 'color': return s.value.toUpperCase();
      case 'key': return s.rt.listen ? '按下按键…' : s.value || 'NONE';
    }
    return '';
  }
  D.fmtValue = fmtValue;
  D.FIELD_N = FIELD_N;
  D.FIELD_COL = FIELD_COL;

  D.hud = function (ctx, dpr) {
    const S = CG.S, W = CG.World, cam = S.cam;
    quads.n = 0;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, S.W, S.H);
    const A = U.smooth(0.55, 1, S.openAmt);
    if (A <= 0.01 || (CG.DBG && CG.DBG.skip && CG.DBG.skip.hud)) return;
    ctx.globalAlpha = A;
    const real = S.hudReal;
    const halo = real ? 0.75 : 0.55;
    const z = cam.zoom;

    // ---- L0: galaxy names
    const l0 = S.l0Amt * (1 - S.searchAmt);
    if (l0 > 0.02) {
      for (const g of W.gals) {
        if (offscreen(g.sx, g.sy, 200)) continue;
        const ext = K.GAL_R * z * Math.max(g.tiltBase, 0.6) * (1 + 0.17 * g.depth);
        const above = g.sy < S.bh.y - 20;
        const y = above ? g.sy - ext - 30 : g.sy + ext + 14;
        const col = U.mix(g.cat.rgb, WHITE, 0.45);
        ctx.globalAlpha = A * l0 * (0.85 + 0.15 * g.hover);
        txt(ctx, g.cat.name.toUpperCase(), g.sx, y, { size: 13, weight: 600, ls: 4, align: 'center', color: U.rgba(col, 1), halo });
        txt(ctx, `${g.onCount} / ${g.mods.length} ACTIVE`, g.sx, y + 16, { size: 10, weight: 400, ls: 2, align: 'center', color: U.rgba(col, 0.55), halo });
      }
      // favorites
      for (const m of W.mods) {
        if (m.favAmt < 0.5 || m.sT > 0.05) continue;
        ctx.globalAlpha = A * l0 * U.smooth(0.5, 1, m.favAmt);
        txt(ctx, m.mod.name, m.sx + 10, m.sy, {
          size: 11, weight: m.hover > 0.5 ? 600 : 500, ls: 0.5,
          color: m.mod.enabled ? 'rgba(255,255,255,0.92)' : 'rgba(170,180,195,0.7)', halo,
        });
      }
    }

    // ---- L1: star labels in focused galaxy
    if (S.focusGal && S.l1Amt > 0.02) {
      const g = S.focusGal;
      for (const m of g.mods) {
        if (W.sys && W.sys.m === m && W.sys.vis > 0.3) continue;
        const a = S.l1Amt * (S.level >= 2 ? 0.35 : 1);
        ctx.globalAlpha = A * a;
        const on = m.mod.enabled;
        txt(ctx, m.mod.name, m.sx + m.size * 2 + 6, m.sy, {
          size: 12 + m.hover, weight: m.hover > 0.5 ? 650 : 500, ls: 0.4,
          color: on ? 'rgba(255,255,255,0.95)' : 'rgba(160,172,190,0.7)', halo,
        });
      }
    }

    // ---- search
    ctx.globalAlpha = A;
    searchHud(ctx, real, halo);

    // ---- star system labels
    if (W.sys) systemHud(ctx, real, halo, A);

    // ---- drag hints
    dragHud(ctx, halo);

    // ---- corner hole hint
    if (S.level >= 1) {
      // label sits on the screen-inward side of the hole
      const bh = S.bh;
      const vx = S.W / 2 - bh.x, vy = S.H / 2 - bh.y;
      const vl = U.len(vx, vy) || 1;
      const lx = bh.x + (vx / vl) * bh.rs * 3.2, ly = bh.y + (vy / vl) * bh.rs * 2.2;
      if (lx > 10 && lx < S.W - 10 && ly > 10 && ly < S.H - 10) {
        ctx.globalAlpha = A * (S.hover && S.hover.kind === 'bh' ? 1 : 0.5) * S.l1Amt;
        txt(ctx, '⟲ 返回宇宙', lx, ly, { size: 11, ls: 1.5, align: 'center', color: 'rgba(255,220,190,0.9)', halo });
      }
    }

    // ---- tooltip
    tooltip(ctx, halo, A);
    ctx.globalAlpha = 1;
  };

  function searchHud(ctx, real, halo) {
    const S = CG.S, W = CG.World, bh = S.bh;
    const A = ctx.globalAlpha;
    const q = S.query;
    const sa = S.searchAmt;
    if (S.level === 0 && S.bhCorner < 0.5 && !(CG.DBG && CG.DBG.skip && CG.DBG.skip.query)) {
      // query text along the lower arc of the hole
      const R = bh.rs * 2.65;
      const show = q.length ? q.toUpperCase() : (S.hover && S.hover.kind === 'bh' ? 'TYPE TO SEARCH' : '');
      if (show || q.length) {
        const size = U.clamp(bh.rs * 0.42, 14, 22);
        ctx.font = `600 ${size}px ${FONT}`;
        ctx.letterSpacing = '0px';
        const spacing = size * 0.28;
        const widths = [...show].map((ch) => ctx.measureText(ch).width + spacing);
        const total = widths.reduce((a, b) => a + b, 0);
        let ang = Math.PI / 2 + total / R / 2;
        const caretOn = q.length && Math.floor(S.time * 2) % 2 === 0;
        ctx.globalAlpha = A * (q.length ? 1 : 0.4);
        [...show].forEach((ch, i) => {
          const w = widths[i];
          const a = ang - (w / 2) / R;
          txt(ctx, ch, bh.x + Math.cos(a) * R, bh.y + Math.sin(a) * R, { size, weight: 600, align: 'center', color: q.length ? 'rgba(255,236,214,0.98)' : 'rgba(255,236,214,0.8)', halo: 0.6, rot: a - Math.PI / 2 });
          ang -= w / R;
        });
        if (caretOn) {
          const a = ang - 3 / R;
          ctx.save();
          ctx.translate(bh.x + Math.cos(a) * R, bh.y + Math.sin(a) * R);
          ctx.rotate(a - Math.PI / 2);
          ctx.fillStyle = 'rgba(255,220,180,0.9)';
          ctx.fillRect(-1, -size * 0.55, 2, size * 1.1);
          ctx.restore();
        }
        if (q.length) {
          ctx.globalAlpha = A * sa;
          const n = W.results.length;
          const total = W.totalMatches || n;
          const label = !n ? 'NO SIGNAL' : total > n ? `${n} / ${total} MATCHES · 继续输入以缩小范围` : `${n} MATCH${n > 1 ? 'ES' : ''}`;
          txt(ctx, label, bh.x, bh.y + R + size * 1.3, {
            size: 10, ls: 3, align: 'center', color: n ? 'rgba(255,220,190,0.6)' : 'rgba(255,120,100,0.75)', halo: 0.6,
          });
        }
      }
    }
    // result labels
    if (CG.DBG && CG.DBG.skip && CG.DBG.skip.resLabels) return;
    for (const res of W.results) {
      const m = res.m;
      if (m.sT < 0.35) continue;
      const a = U.smooth(0.35, 0.9, m.sT) * sa;
      const dx = m.sx - bh.x, dy = m.sy - bh.y;
      const d = U.len(dx, dy) || 1;
      const nx = dx / d, ny = dy / d;
      const right = nx >= -0.15;
      const lx = m.sx + nx * 14 + (right ? 6 : -6), ly = m.sy + ny * 10;
      const col = U.mix(m.gal.cat.rgb, WHITE, 0.55);
      ctx.globalAlpha = A * a;
      const big = m.rank === 0;
      richName(ctx, m.mod.name, res.idx, lx, ly, {
        size: big ? 14 : 12, weight: m.hover > 0.5 || big ? 650 : 500, ls: 0.4, align: right ? 'left' : 'right',
        color: m.mod.enabled ? 'rgba(255,255,255,0.95)' : 'rgba(170,180,196,0.78)', halo,
      }, U.rgba(col, 1));
      const sub = res.settings ? '↳ ' + res.settings.map((s) => s.name).slice(0, 2).join(', ') : m.gal.cat.name.toUpperCase();
      txt(ctx, sub + (big ? '   ⏎' : ''), lx, ly + 14, { size: 9, ls: 1.5, align: right ? 'left' : 'right', color: U.rgba(col, 0.65), halo });
    }
    ctx.globalAlpha = A;
  }

  function systemHud(ctx, real, halo, A) {
    const S = CG.S, sys = CG.World.sys;
    const a = sys.vis;
    const m = sys.m;
    const cat = m.gal.cat;
    const col = U.mix(cat.rgb, WHITE, 0.5);
    ctx.globalAlpha = A * a;
    // module title above the star
    const ty = sys.csy + sys.starPx + 20;
    txt(ctx, m.mod.name, sys.csx, ty, { size: 18, weight: 650, ls: 1.5, align: 'center', color: 'rgba(255,255,255,0.97)', halo });
    txt(ctx, (m.mod.enabled ? '● ACTIVE' : '○ INACTIVE'), sys.csx, ty + 19, {
      size: 10, ls: 2.5, align: 'center', color: m.mod.enabled ? U.rgba(col, 0.95) : 'rgba(170,175,190,0.7)', halo,
    });

    for (const pl of sys.planets) {
      const s = pl.s;
      const dim = (S.level === 3 && S.focusSet !== s ? 0.45 : 1) * U.smooth(0.5, 1, pl.appear);
      ctx.globalAlpha = A * a * dim;
      const dx = pl.sx - sys.csx, dy = pl.sy - sys.csy;
      const right = dx >= -4;
      const hueOn = s.type === 'color' && S.level === 3 && S.focusSet === s;
      const lx = pl.sx + (right ? 1 : -1) * (hueOn ? CG.World.hueRingR(pl) + 16 : pl.px + (s.type === 'key' ? pl.px + 10 : 12));
      txt(ctx, s.name, lx, pl.sy - 7, { size: 11, weight: 500, ls: 0.6, align: right ? 'left' : 'right', color: 'rgba(200,210,228,0.85)', halo });
      const valCol = s.type === 'color' ? s.value : s.type === 'bool' ? (s.value ? U.rgba(col, 1) : 'rgba(150,158,175,0.9)') : 'rgba(255,255,255,0.97)';
      txt(ctx, fmtValue(s), lx, pl.sy + 8, { size: 13, weight: 650, ls: 0.5, align: right ? 'left' : 'right', color: valCol, halo });

      // moons labels: always at L3 for the focused planet, otherwise only when big enough
      const showMoons = (S.level === 3 && S.focusSet === s) || sys.mPx > 9;
      if (showMoons) {
        for (const mo of pl.moons) {
          if (mo.form < 0.3) continue;
          ctx.globalAlpha = A * a * dim * mo.form;
          const mr = mo.sx >= pl.sx;
          const mx = mo.sx + (mr ? 1 : -1) * (sys.mPx + (mo.s.type === 'number' && sys.mPx >= 6 ? 26 : 9));
          txt(ctx, mo.s.name, mx, mo.sy - 6, { size: 10, ls: 0.5, align: mr ? 'left' : 'right', color: 'rgba(190,200,220,0.85)', halo });
          txt(ctx, fmtValue(mo.s), mx, mo.sy + 7, { size: 11, weight: 650, align: mr ? 'left' : 'right', color: mo.s.type === 'color' ? mo.s.value : 'rgba(255,255,255,0.95)', halo });
        }
      }
      // enum options at L3
      if (S.level === 3 && S.focusSet === s && s.type === 'enum') {
        for (const o of CG.World.enumOptionPos(pl, sys)) {
          const sel = o.opt === s.value;
          const hov = S.hover && S.hover.kind === 'enumOpt' && S.hover.opt === o.opt;
          ctx.globalAlpha = A * a;
          ctx.font = `600 11px ${FONT}`;
          ctx.letterSpacing = '1px';
          const w = ctx.measureText(o.opt).width + 18;
          ctx.fillStyle = sel ? U.rgba(cat.rgb, 0.45) : hov ? 'rgba(255,255,255,0.14)' : 'rgba(10,14,24,0.55)';
          ctx.strokeStyle = sel ? U.rgba(col, 0.9) : 'rgba(255,255,255,0.25)';
          ctx.lineWidth = 1;
          ctx.beginPath(); ctx.roundRect(o.x - w / 2, o.y - 11, w, 22, 11); ctx.fill(); ctx.stroke();
          txt(ctx, o.opt, o.x, o.y, { size: 11, weight: 600, ls: 1, align: 'center', color: sel ? '#fff' : 'rgba(210,220,235,0.85)', canvas: true });
        }
      }
    }
    ctx.globalAlpha = A;
  }

  // Only names for drop targets. No explanatory text: the Roche ring, tidal
  // stretching and the snap-back on release speak for themselves.
  function dragHud(ctx, halo) {
    const S = CG.S, W = CG.World, cam = S.cam, d = S.drag;
    if (!d || !d.active) return;
    if (d.kind === 'fav') {
      for (const L of ['L1', 'L4', 'L5']) {
        const p = W.lagPoint(d.m.gal, L);
        const sp = cam.toScreen(p.x, p.y);
        txt(ctx, L, sp[0] + 22, sp[1] - 16, { size: 11, weight: 650, ls: 1.5, color: d.nearest === L ? '#fff' : 'rgba(200,210,230,0.6)', halo });
      }
    }
  }

  function tooltip(ctx, halo, A) {
    const S = CG.S, h = S.hover;
    if (!h || S.hoverTime < 0.45 || (S.drag && S.drag.active)) return;
    // only content the canvas doesn't already show: the module description
    let lines = null;
    if (h.kind === 'star' || h.kind === 'fav' || h.kind === 'result') lines = [h.ref.mod.desc];
    if (!lines) return;
    const x = S.mouse.x + 16, y = S.mouse.y + 20;
    ctx.font = `500 11px ${FONT}`;
    ctx.letterSpacing = '0.3px';
    const w = Math.max(...lines.map((l) => ctx.measureText(l).width)) + 20;
    const hgt = lines.length * 16 + 10;
    const tx = Math.min(x, S.W - w - 8), ty = Math.min(y, S.H - hgt - 8);
    ctx.globalAlpha = A * U.smooth(0.45, 0.7, S.hoverTime);
    ctx.fillStyle = S.hudReal ? 'rgba(6,8,14,0.78)' : 'rgba(4,16,30,0.82)';
    ctx.strokeStyle = S.hudReal ? 'rgba(255,255,255,0.12)' : 'rgba(90,190,255,0.4)';
    ctx.beginPath(); ctx.roundRect(tx, ty, w, hgt, S.hudReal ? 8 : 2); ctx.fill(); ctx.stroke();
    lines.forEach((l, i) => {
      txt(ctx, l, tx + 10, ty + 13 + i * 16, { size: 11, weight: i ? 400 : 550, color: i ? 'rgba(180,190,210,0.8)' : 'rgba(255,255,255,0.95)', canvas: true });
    });
  }
})();
