// World model: galaxies (categories), stars (modules), planets (settings).
// Layout is stored as orbital parameters, never as raw coordinates.
(function () {
  'use strict';
  const CG = window.CG;
  const U = CG.U;
  const TAU = U.TAU;

  const K = (CG.K = {
    GAL_R: 145,          // galaxy disk radius (world)
    HILL: 182,           // galaxy influence radius (no overlap)
    R_MIN: 370,          // Roche limit (closest orbit to the hole)
    R_MAX: 790,          // outer bound
    STAR_MIN: 24,
    STAR_MAX: 130,
    STAR_GAP: 20,
    OMEGA: TAU / 240,    // galaxy orbit (rad/s) — rigid rotation
    SPIN: TAU / 120,     // galaxy self spin
    SYS_IN: 2.3,         // first planet orbit (world, star-system scale)
    SYS_R: 9,
    PLANET_R: 0.36,
    MOON_R: 0.11,
    MOON_ORBIT: 0.95,
    STAR_BODY: 0.95,
    SPAN: 1.15,          // half-angle of a number setting's arc track
    PY: 0.5,             // universe plane is tilted: y squashed (wide, like a disk seen at an angle)
    SLOT_Y: 0.62,        // search rings vertical squash
    LAG: { L1: { r: 0.66, a: 0 }, L4: { r: 0.85, a: 0.4 }, L5: { r: 0.85, a: -0.4 } },
  });

  const W = (CG.World = {
    gals: [], mods: [], byId: new Map(), galById: new Map(),
    results: [], hits: [], sys: null,
  });

  // ------------------------------------------------------------------ init
  W.init = function () {
    for (const cat of CG.data.categories) {
      const r = U.rng(U.hashStr(cat.id + 'g'));
      const g = {
        cat, orbit: { r: 0, ph: 0 }, off: U.vspring(), push: { x: 0, y: 0 },
        spin0: r() * TAU, tiltBase: 0.56 + r() * 0.16, axis: r() * Math.PI,
        focus: 0, dim: 1, stretch: 0, hover: 0, x: 0, y: 0, m: [1, 0, 0, 1], spin: 0,
        sx: 0, sy: 0, px: 0, py: 0, depth: 0, dragging: false, drag: null, mods: [], onCount: 0,
      };
      W.gals.push(g);
      W.galById.set(cat.id, g);
      for (const mod of cat.modules) {
        const m = {
          mod, gal: g, orbit: { r: 0, ph: 0 }, lo: U.vspring(), wo: U.vspring(),
          glow: mod.enabled ? 1 : 0, flash: 0, favAmt: mod.fav ? 1 : 0, lag: 'L1',
          sT: 0, slot: U.vspring(), matched: false, match: null, rank: 0,
          hx: 0, hy: 0, x: 0, y: 0, sx: 0, sy: 0, size: 2, hover: 0, alpha: 1,
          dragging: false, drag: null, lagX: 0, lagY: 0,
        };
        g.mods.push(m);
        W.mods.push(m);
        W.byId.set(mod.id, m);
        CG.data.walk(mod.settings, (s) => {
          s.rt = { form: s.type === 'bool' ? (s.value ? 1 : 0) : 1, flash: 0, hover: 0, listen: false };
        });
      }
    }
    W.defaultLayout(true);
  };

  // faint stars filling the universe plane (rotate rigidly with the galaxies)
  W.field = (function () {
    const r = U.rng(9001), out = [];
    for (let i = 0; i < 4000; i++) {
      let rad, a;
      if (i % 2 === 0) {
        // two very loose arms: the whole universe reads as one huge disk
        const t = Math.pow(r(), 0.7);
        rad = 160 + t * 1000;
        a = (i % 4 === 0 ? 0 : Math.PI) + 1.6 * Math.log(rad / 160) + U.gauss(r) * 0.45;
      } else {
        rad = 140 + -Math.log(1 - r() * 0.985) * 380;
        a = r() * TAU;
      }
      out.push({ r: rad, a, b: 0.25 + r() * 0.75, c: (r() * 3) | 0, s: r() });
    }
    return out;
  })();

  W.defaultLayout = function (instant) {
    const n = W.gals.length;
    W.gals.forEach((g, i) => {
      g.orbit.r = i % 2 ? 618 : 500;
      g.orbit.ph = -Math.PI / 2 + (i * TAU) / n;
    });
    for (const g of W.gals) layoutStars(g);
    for (const m of W.mods) m.lag = m.mod.id === 'AutoTotem' ? 'L4' : 'L1';
    if (instant) for (const g of W.gals) { g.off.x = g.off.y = 0; }
  };

  function layoutStars(g) {
    const mods = g.mods, n = mods.length, A = g.cat.arms;
    mods.forEach((m, j) => {
      let r, a;
      if (A > 0) {
        const k = j % A;
        const per = Math.ceil(n / A);
        const t = (Math.floor(j / A) + 0.6) / per;
        r = 26 + t * (K.GAL_R * 0.84 - 26);
        a = CG.Sprites.armAngle(g.cat, k, r, K.GAL_R);
      } else {
        r = 24 + (K.GAL_R * 0.8 - 24) * Math.sqrt((j + 0.5) / n);
        a = j * 2.39996;
      }
      m.orbit.r = r;
      m.orbit.ph = a + g.spin0;
    });
    relaxStars(g, null, 40);
  }

  // ------------------------------------------------------------- constraints
  // Push stars apart inside a galaxy disk; `fixed` (a module) does not move.
  function relaxStars(g, fixed, iters) {
    const P = g.mods.map((m) => ({ m, x: Math.cos(m.orbit.ph) * m.orbit.r, y: Math.sin(m.orbit.ph) * m.orbit.r }));
    for (let it = 0; it < iters; it++) {
      for (let i = 0; i < P.length; i++) {
        for (let j = i + 1; j < P.length; j++) {
          const a = P[i], b = P[j];
          let dx = b.x - a.x, dy = b.y - a.y;
          let d = Math.sqrt(dx * dx + dy * dy);
          if (d >= K.STAR_GAP) continue;
          if (d < 1e-3) { dx = 1; dy = 0; d = 1; }
          const push = (K.STAR_GAP - d) / d;
          const wa = a.m === fixed ? 0 : b.m === fixed ? 1 : 0.5;
          const wb = 1 - wa;
          a.x -= dx * push * wa; a.y -= dy * push * wa;
          b.x += dx * push * wb; b.y += dy * push * wb;
        }
      }
      for (const p of P) {
        const r = U.len(p.x, p.y);
        const cr = U.clamp(r, K.STAR_MIN, K.STAR_MAX);
        if (r > 1e-3 && cr !== r) { p.x *= cr / r; p.y *= cr / r; }
      }
    }
    const moved = [];
    for (const p of P) {
      const r = U.len(p.x, p.y), ph = Math.atan2(p.y, p.x);
      if (Math.abs(r - p.m.orbit.r) > 0.01 || Math.abs(U.wrap(ph - p.m.orbit.ph)) > 1e-4) moved.push(p.m);
      p.m.orbit.r = r;
      p.m.orbit.ph = ph;
    }
    return moved;
  }
  W.relaxStars = relaxStars;

  // Push galaxies apart (Hill spheres) and clamp to [Roche, outer] band.
  function relaxGalaxies(fixed, iters) {
    const P = W.gals.map((g) => ({ g, x: Math.cos(g.orbit.ph) * g.orbit.r, y: Math.sin(g.orbit.ph) * g.orbit.r }));
    const minD = K.HILL * 2;
    for (let it = 0; it < iters; it++) {
      for (let i = 0; i < P.length; i++) {
        for (let j = i + 1; j < P.length; j++) {
          const a = P[i], b = P[j];
          let dx = b.x - a.x, dy = b.y - a.y;
          let d = Math.sqrt(dx * dx + dy * dy);
          if (d >= minD) continue;
          if (d < 1e-3) { dx = 1; dy = 0; d = 1; }
          const push = (minD - d) / d;
          const wa = a.g === fixed ? 0 : b.g === fixed ? 1 : 0.5;
          const wb = 1 - wa;
          a.x -= dx * push * wa; a.y -= dy * push * wa;
          b.x += dx * push * wb; b.y += dy * push * wb;
        }
      }
      for (const p of P) {
        const r = U.len(p.x, p.y);
        const cr = U.clamp(r, K.R_MIN, K.R_MAX);
        if (r > 1e-3 && cr !== r) { p.x *= cr / r; p.y *= cr / r; }
      }
    }
    for (const p of P) {
      p.g.orbit.r = U.len(p.x, p.y);
      p.g.orbit.ph = Math.atan2(p.y, p.x);
    }
  }
  W.relaxGalaxies = relaxGalaxies;

  // rubber band: allowed but resisted outside [lo, hi]
  W.rubber = function (r, lo, hi, k) {
    if (r < lo) return lo - (lo - r) * k;
    if (r > hi) return hi + (r - hi) * k;
    return r;
  };

  // ---------------------------------------------------------------- positions
  W.galBase = function (g, T) {
    const a = g.orbit.ph + K.OMEGA * T;
    return { x: Math.cos(a) * g.orbit.r, y: Math.sin(a) * g.orbit.r };
  };

  // Lagrange point in the orbit plane, projected to view coords
  W.lagPoint = function (g, which) {
    const L = K.LAG[which];
    const a = Math.atan2(g.py, g.px) + L.a;
    const r = U.len(g.px, g.py) * L.r;
    return { x: Math.cos(a) * r, y: Math.sin(a) * r * K.PY };
  };
  W.toPlane = (x, y) => [x, y / K.PY];

  // Gravitational lens in screen space — mirrors the post shader, so that hit
  // testing and labels line up with what is actually seen on screen.
  // true -> apparent
  W.lens = function (x, y) {
    const S = CG.S, bh = S.bh;
    const rE = bh.rs * S.lensK;
    const dx = x - bh.x, dy = y - bh.y;
    const rt = Math.sqrt(dx * dx + dy * dy);
    if (rE < 0.5 || rt < 1e-3) return [x, y];
    const ri = (rt + Math.sqrt(rt * rt + 4 * rE * rE)) / 2;
    const k = ri / rt;
    return [bh.x + dx * k, bh.y + dy * k];
  };
  // apparent -> true
  W.unlens = function (x, y) {
    const S = CG.S, bh = S.bh;
    const rE = bh.rs * S.lensK;
    const dx = x - bh.x, dy = y - bh.y;
    const ri = Math.sqrt(dx * dx + dy * dy);
    if (rE < 0.5 || ri < 1e-3) return [x, y];
    const rt = ri - (rE * rE) / Math.max(ri, bh.rs * 0.6);
    const k = rt / ri;
    return [bh.x + dx * k, bh.y + dy * k];
  };

  function glyphSize(zoom) {
    const S = CG.S;
    const ratio = zoom / S.zoomL0;
    return U.clamp(2.3 + (ratio - 1) * 1.5, 2.3, 8);
  }

  // Phase 1: world-space positions (camera independent).
  W.updateWorld = function (dt) {
    const S = CG.S, T = S.T;
    const dragG = S.drag && S.drag.kind === 'galaxy' && S.drag.active ? S.drag.g : null;

    // ---- galaxies: orbit-plane coords (px, py) projected to view coords (x, y)
    for (const g of W.gals) {
      g.focus = U.damp(g.focus, S.level >= 1 && S.focusGal === g ? 1 : 0, 4.5, dt);
      const base = W.galBase(g, T);
      let tx = 0, ty = 0;
      if (g === dragG) {
        tx = g.drag.x - base.x; ty = g.drag.y - base.y;
      } else if (dragG) {
        const dx = base.x - dragG.px, dy = base.y - dragG.py;
        const d = U.len(dx, dy) || 1;
        const minD = K.HILL * 2;
        if (d < minD) { tx = (dx / d) * (minD - d) * 0.85; ty = (dy / d) * (minD - d) * 0.85; }
      }
      U.spring2(g.off, tx, ty, g === dragG ? 15 : 8, dt);
      g.px = base.x + g.off.x;
      g.py = base.y + g.off.y;
      g.x = g.px;
      g.y = g.py * K.PY;
      // perspective: the far side of the plane (top) is slightly smaller and dimmer
      g.depth = U.clamp(g.py / K.R_MAX, -1, 1);
      const ds = 1 + 0.17 * g.depth * (1 - U.clamp(g.focus, 0, 1));
      const rad = U.len(g.px, g.py);
      g.stretch = U.damp(g.stretch, U.clamp((K.R_MIN - rad) / (K.R_MIN * 0.3), 0, 1), 10, dt);
      const cosT = U.lerp(g.tiltBase, 0.94, U.easeInOut(U.clamp(g.focus, 0, 1)));
      let m = U.mMul(U.mScale(ds, ds), U.mAxisScale(g.axis, 1, cosT));
      if (g.stretch > 0.002) {
        const a = Math.atan2(g.y, g.x);
        m = U.mMul(U.mAxisScale(a, 1 + 0.9 * g.stretch, 1 - 0.32 * g.stretch), m);
      }
      g.m = m;
      g.cosT = cosT;
      g.ds = ds;
      g.spin = g.spin0 + K.SPIN * T;
      let dim = 0.86 + 0.14 * g.depth;
      if (S.level >= 1) dim = S.focusGal === g ? 1 : 0.28;
      if (S.level >= 2) dim = Math.min(dim, 0.4);
      dim *= U.lerp(1, 0.3, S.searchAmt);
      g.dim = U.damp(g.dim, dim, 6, dt);
      g.hover = U.damp(g.hover, S.hover && S.hover.kind === 'galaxy' && S.hover.ref === g ? 1 : 0, 10, dt);
      g.onCount = 0;
    }

    const clusterIdx = new Map();
    for (const m of W.mods) {
      const g = m.gal, mod = m.mod;
      if (mod.enabled) g.onCount++;
      // local (disk) offset spring: drag or relax animation
      let tx = 0, ty = 0;
      const a = m.orbit.ph + K.SPIN * T;
      const bx = Math.cos(a) * m.orbit.r, by = Math.sin(a) * m.orbit.r;
      if (m.dragging && m.drag && !m.drag.fav) { tx = m.drag.x - bx; ty = m.drag.y - by; }
      U.spring2(m.lo, tx, ty, m.dragging ? 18 : 9, dt);
      const w = U.mApply(g.m, bx + m.lo.x, by + m.lo.y);
      m.hx = g.x + w[0];
      m.hy = g.y + w[1];

      // favorites: detach to a Lagrange point while the parent galaxy is not focused
      const favT = mod.fav && !(S.level >= 1 && S.focusGal === g) ? 1 : 0;
      m.favAmt = U.damp(m.favAmt, favT, 4, dt);
      if (m.favAmt > 0.002) {
        const key = g.cat.id + m.lag;
        const k = clusterIdx.get(key) || 0;
        clusterIdx.set(key, k + 1);
        const lp = W.lagPoint(g, m.lag);
        const row = k === 0 ? 0 : Math.ceil(k / 2) * (k % 2 ? 1 : -1);
        const bob = Math.sin(T * 0.5 + k) * 2;
        const cx = lp.x + row * 6, cy = lp.y + row * 27 + bob;
        let wtx = 0, wty = 0;
        if (m.dragging && m.drag && m.drag.fav) { wtx = m.drag.x - cx; wty = m.drag.y - cy; }
        U.spring2(m.wo, wtx, wty, m.dragging ? 16 : 8, dt);
        m.lagX = cx + m.wo.x;
        m.lagY = cy + m.wo.y;
        const e = U.easeInOut(U.clamp(m.favAmt, 0, 1));
        // slight arc so it peels off instead of sliding
        const mx = (m.hx + m.lagX) / 2, my = (m.hy + m.lagY) / 2;
        const nx = -(m.lagY - m.hy) * 0.18, ny = (m.lagX - m.hx) * 0.18;
        const it = 1 - e;
        m.x = it * it * m.hx + 2 * it * e * (mx + nx) + e * e * m.lagX;
        m.y = it * it * m.hy + 2 * it * e * (my + ny) + e * e * m.lagY;
      } else {
        m.x = m.hx; m.y = m.hy;
      }

      m.glow = U.damp(m.glow, mod.enabled ? 1 : 0, 7, dt);
      m.flash = Math.max(0, m.flash - dt * 1.4);
      m.hover = U.damp(m.hover, S.hover && S.hover.ref === m ? 1 : 0, 12, dt);
    }
  };

  // Phase 2: screen-space (after the camera has been updated for this frame).
  W.updateScreen = function (dt) {
    const S = CG.S, cam = S.cam;
    // tx/ty: true screen position (what the scene canvas draws)
    // sx/sy: apparent position after lensing (labels + hit testing)
    for (const g of W.gals) {
      const p = cam.toScreen(g.x, g.y);
      g.tx = p[0]; g.ty = p[1];
      const a = W.lens(p[0], p[1]);
      g.sx = a[0]; g.sy = a[1];
    }
    const glyph = glyphSize(cam.zoom);
    const bh = S.bh;
    const flyDur = { full: 1.05, reduced: 0.6, minimal: 0.22 }[S.prefs.motion];
    for (const m of W.mods) {
      const rate = dt / (m.flyDur || flyDur);
      const prevT = m.sT;
      if (m.matched) m.sT = Math.min(1, m.sT + rate);
      else m.sT = Math.max(0, m.sT - rate * 1.25);

      const hp = cam.toScreen(m.x, m.y);
      // Departure point is frozen at take-off: during search the camera zooms
      // and the galaxies rush outwards, and a live start point would drag the
      // whole flight path along with it (very fast, jittery motion).
      // The return trip still lands on the live home position.
      if (m.matched && prevT <= 0 && m.sT > 0) {
        m.fly0 = [hp[0], hp[1]]; m.st0 = [hp[0], hp[1]];
        // longer trips take a bit longer, so nothing ever streaks across the screen
        const dist = U.len(hp[0] - bh.x, hp[1] - bh.y);
        m.flyDur = flyDur * U.clamp(0.75 + dist / 1400, 0.8, 1.6);
      }
      if (m.sT <= 0) { m.fly0 = null; m.st0 = null; }
      let start = hp;
      if (m.st0) {
        // the start point glides (never jumps) between the frozen take-off spot and the live home
        const tgt = m.matched && m.fly0 ? m.fly0 : hp;
        m.st0[0] = U.damp(m.st0[0], tgt[0], 6, dt);
        m.st0[1] = U.damp(m.st0[1], tgt[1], 6, dt);
        start = m.st0;
      }
      const favSize = U.lerp(glyph, Math.max(glyph, 4.2), m.favAmt);
      m.size = favSize * (1 + 0.3 * m.hover);
      m.alpha = 1;
      m.tail = null;
      if (m.sT > 0) {
        if (m.matched) {
          const st0 = W.slotTarget(m.rank, W.results.length);
          const stt = W.unlens(st0.x, st0.y);
          const st = { x: stt[0], y: stt[1] };
          if (m.slot.fresh) { m.slot.x = st.x; m.slot.y = st.y; m.slot.vx = m.slot.vy = 0; m.slot.fresh = false; }
          U.spring2(m.slot, st.x, st.y, 9, dt);
        }
        const e = m.sT; // linear: flightPos applies the easing
        if (S.prefs.motion === 'minimal') {
          const inSlot = m.sT > 0.5;
          m.tx = inSlot ? m.slot.x : start[0];
          m.ty = inSlot ? m.slot.y : start[1];
          m.alpha = Math.abs(m.sT * 2 - 1);
        } else {
          const p = W.flightPos(start[0], start[1], m.slot.x, m.slot.y, e, bh, S.prefs.motion === 'full');
          m.tx = p[0]; m.ty = p[1];
          if (m.sT < 0.999 && S.prefs.motion === 'full') {
            const tail = [];
            for (let i = 1; i <= 14; i++) {
              const ee = U.clamp(m.sT - i * 0.022, 0, 1);
              tail.push(W.flightPos(start[0], start[1], m.slot.x, m.slot.y, ee, bh, true));
            }
            m.tail = tail;
          }
        }
        m.size = U.lerp(favSize, 6.2, U.easeInOut(e)) * (1 + 0.3 * m.hover);
      } else {
        m.tx = hp[0]; m.ty = hp[1];
      }
      const ap = W.lens(m.tx, m.ty);
      m.sx = ap[0]; m.sy = ap[1];
    }
    W.updateSystem(dt);
    W.buildHits();
  };

  W.update = function (dt) {
    W.updateWorld(dt);
    W.updateScreen(dt);
  };

  // Spiral path from home to slot around the hole (screen space).
  W.flightPos = function (hx, hy, sx, sy, e, bh, spiral) {
    if (e <= 0) return [hx, hy];
    if (e >= 1) return [sx, sy];
    const r0 = U.len(hx - bh.x, hy - bh.y), a0 = Math.atan2(hy - bh.y, hx - bh.x);
    const r1 = U.len(sx - bh.x, sy - bh.y), a1 = Math.atan2(sy - bh.y, sx - bh.x);
    const da = U.wrap(a1 - a0);
    const E = (1 - Math.cos(Math.PI * e)) / 2;
    // swirl: run a little ahead along the orbit, then settle back exactly onto
    // the slot (the extra angle must vanish at e = 1, otherwise the module
    // snaps to its slot on the last frame)
    const swirl = spiral ? (da >= 0 ? 0.9 : -0.9) * Math.sin(Math.PI * E) * (1 - E * 0.35) : 0;
    const re = U.lerp(r0, r1, (1 - Math.cos(Math.PI * Math.pow(e, 0.8))) / 2);
    const ae = a0 + da * E + swirl;
    return [bh.x + Math.cos(ae) * re, bh.y + Math.sin(ae) * re];
  };

  // Search result slots (screen space): elliptical rings around the hole, in the
  // same tilted plane as the galaxies. Best match sits at the top, the rest
  // alternate left/right; the bottom of the inner ring stays free for the query.
  function ringAngle(rank, count, gap) {
    const step = (TAU - gap) / Math.max(count, 1);
    if (rank === 0) return -Math.PI / 2;
    const k = Math.ceil(rank / 2);
    const side = rank % 2 ? 1 : -1;
    return -Math.PI / 2 + side * k * step;
  }
  W.slotTarget = function (rank, n) {
    const S = CG.S, bh = S.bh;
    const ey = K.SLOT_Y;
    const R1 = bh.rs * 4.7;
    const R2 = R1 + Math.max(110, bh.rs * 2.8);
    let r, a;
    if (n <= 26) {
      if (rank < 10) {
        r = R1; a = ringAngle(rank, Math.min(n, 10), 1.2);
      } else {
        r = R2; a = ringAngle(rank - 10, Math.min(n - 10, 16), 0.6) + Math.PI / Math.min(n - 10, 16);
      }
    } else {
      const rmax = Math.min(S.W * 0.44, (S.H * 0.45) / ey);
      r = R1 + (rmax - R1) * Math.sqrt((rank + 0.5) / n);
      a = -Math.PI / 2 + rank * 2.39996;
      if (r < R2 && Math.abs(U.wrap(a - Math.PI / 2)) < 0.5) a += 1.0; // keep the text gap free
    }
    return { x: bh.x + Math.cos(a) * r, y: bh.y + Math.sin(a) * r * ey };
  };

  // ------------------------------------------------------------- star system
  W.planetLayout = function (mod) {
    const n = mod.settings.length;
    const step = Math.min(1.3, (K.SYS_R - K.SYS_IN) / Math.max(1, n - 1));
    return mod.settings.map((s, i) => {
      const orbitR = K.SYS_IN + i * step;
      const ac = -Math.PI / 2 + i * 2.39996 + 0.5;
      let angle = ac;
      if (s.type === 'number') {
        const f = (s.value - s.min) / (s.max - s.min || 1);
        angle = ac - K.SPAN + 2 * K.SPAN * U.clamp(f, 0, 1);
      }
      return { s, i, orbitR, ac, angle };
    });
  };

  // per-setting feedback state: kick (discrete pop), active (continuous glow),
  // smoothed display colour, sliding enum selection
  function tickFeedback(s, dt) {
    const rt = s.rt;
    rt.kick = Math.max(0, (rt.kick || 0) - dt * 2.6);
    rt.active = Math.max(0, (rt.active || 0) - dt * 1.4);
    if (s.type === 'color') {
      const c = U.hex(s.value);
      if (!rt.col) rt.col = c.slice();
      for (let i = 0; i < 3; i++) rt.col[i] = U.damp(rt.col[i], c[i], 16, dt);
    }
    if (s.type === 'enum') {
      const i = s.options.indexOf(s.value);
      const n = s.options.length;
      if (rt.seg == null) rt.seg = i;
      let d = i - rt.seg;
      if (d > n / 2) d -= n; else if (d < -n / 2) d += n; // shortest way round
      rt.seg = (((rt.seg + d * (1 - Math.exp(-14 * dt))) % n) + n) % n;
    }
  }
  W.pop = (s) => 1 + 0.2 * Math.sin(Math.PI * (s.rt.kick || 0));

  W.updateSystem = function (dt) {
    const S = CG.S, cam = S.cam;
    const m = S.sysMod;
    if (!m) { W.sys = null; W.sysEnterMod = null; return; }
    const vis = U.smooth(0.12, 0.55, cam.zoom / S.zoomL2);
    if (vis <= 0.001) { W.sys = null; W.sysEnterMod = null; return; }
    if (W.sysEnterMod !== m) { W.sysEnterMod = m; W.sysEnterT = S.time; }
    const since = S.time - W.sysEnterT;
    const z = cam.zoom;
    const c = cam.toScreen(m.x, m.y);
    const ca = W.lens(c[0], c[1]);
    const sys = {
      m, vis, cx: m.x, cy: m.y, tcx: c[0], tcy: c[1], csx: ca[0], csy: ca[1],
      starPx: Math.max(m.size, Math.min(K.STAR_BODY * z, 62)),
      pPx: U.clamp(K.PLANET_R * z, 2.5, 50),
      mPx: U.clamp(K.MOON_R * z, 1.5, 16),
      planets: [],
    };
    for (const P of W.planetLayout(m.mod)) {
      const s = P.s;
      // smooth the displayed angle so value changes glide
      if (s.rt.ang == null) s.rt.ang = P.angle;
      s.rt.ang += U.wrap(P.angle - s.rt.ang) * (1 - Math.exp(-14 * dt));
      // entrance: planets swing into their orbits one after another
      const ap = S.prefs.motion === 'minimal' ? 1 : U.clamp((since - 0.1 - P.i * 0.055) / 0.6, 0, 1);
      const swing = (1 - U.easeOut(ap)) * -1.1;
      const rr = P.orbitR * U.lerp(0.55, 1, U.easeOutBack(ap));
      const x = m.x + Math.cos(s.rt.ang + swing) * rr, y = m.y + Math.sin(s.rt.ang + swing) * rr;
      const sp = cam.toScreen(x, y);
      const spa = W.lens(sp[0], sp[1]);
      if (s.type === 'bool') s.rt.form = U.damp(s.rt.form, s.value ? 1 : 0, 5, dt);
      tickFeedback(s, dt);
      s.rt.hover = U.damp(s.rt.hover, (S.hover && S.hover.ref === s) || S.panelHover === s ? 1 : 0, 12, dt);
      const focusAmt = S.focusSet === s ? 1 : 0;
      s.rt.focus = U.damp(s.rt.focus || 0, focusAmt, 6, dt);
      const pl = { s, P, x, y, tx: sp[0], ty: sp[1], sx: spa[0], sy: spa[1], appear: ap, moons: [], px: sys.pPx * (1 + 0.25 * s.rt.focus) * (1 + 0.15 * s.rt.hover) * W.pop(s) };
      const kids = s.children;
      const form = s.type === 'bool' ? s.rt.form : 1;
      kids.forEach((ch, k) => {
        tickFeedback(ch, dt);
        ch.rt.hover = U.damp(ch.rt.hover, (S.hover && S.hover.ref === ch) || S.panelHover === ch ? 1 : 0, 12, dt);
        if (ch.type === 'bool') ch.rt.form = U.damp(ch.rt.form, ch.value ? 1 : 0, 5, dt);
        const ma = -Math.PI / 2 + 0.7 + (k * TAU) / Math.max(kids.length, 3) + (1 - form) * 2.2;
        const mr = K.MOON_ORBIT * U.lerp(1.7, 1, U.easeOut(form));
        const mx = x + Math.cos(ma) * mr, my = y + Math.sin(ma) * mr;
        const msp = cam.toScreen(mx, my);
        const mspa = W.lens(msp[0], msp[1]);
        pl.moons.push({ s: ch, x: mx, y: my, tx: msp[0], ty: msp[1], sx: mspa[0], sy: mspa[1], form: form * ap, a: ma });
      });
      sys.planets.push(pl);
    }
    W.sys = sys;
  };

  // ------------------------------------------------------------------- hits
  W.buildHits = function () {
    const S = CG.S, hits = (W.hits = []);
    const bh = S.bh;
    if (S.openAmt < 0.95) return;
    hits.push({ kind: 'bh', x: bh.x, y: bh.y, r: Math.max(26, bh.rs * 1.25), pri: 9 });
    const search = S.searchAmt > 0.5 && W.results.length > 0;

    if (S.level === 0) {
      if (search) {
        for (const res of W.results) {
          const m = res.m;
          if (m.sT > 0.6) hits.push({ kind: 'result', ref: m, x: m.sx, y: m.sy, r: 15, pri: 6 });
        }
      } else if (S.searchAmt < 0.5) {
        for (const m of W.mods) {
          if (m.favAmt > 0.8) hits.push({ kind: 'fav', ref: m, x: m.sx, y: m.sy, r: Math.max(10, m.size * 2.4), pri: 6 });
        }
        for (const g of W.gals) {
          hits.push({ kind: 'galaxy', ref: g, x: g.sx, y: g.sy, r: K.GAL_R * S.cam.zoom * 0.85, pri: 2 });
        }
      }
    } else if (S.level === 1) {
      const g = S.focusGal;
      for (const m of g.mods) hits.push({ kind: 'star', ref: m, x: m.sx, y: m.sy, r: Math.max(11, m.size * 2), pri: 6 });
      for (const o of W.gals) {
        if (o !== g) hits.push({ kind: 'galaxy', ref: o, x: o.sx, y: o.sy, r: K.GAL_R * S.cam.zoom * 0.7, pri: 1 });
      }
    } else if (W.sys) {
      const sys = W.sys;
      hits.push({ kind: 'sysStar', ref: sys.m, x: sys.csx, y: sys.csy, r: Math.max(16, sys.starPx * 0.9), pri: 5 });
      for (const pl of sys.planets) {
        const s = pl.s;
        if (pl.appear < 0.8) continue;
        hits.push({ kind: 'planet', ref: s, pl, x: pl.sx, y: pl.sy, r: Math.max(11, pl.px + 5), pri: 7 });
        if (s.type === 'number') {
          const R = pl.P.orbitR * S.cam.zoom;
          hits.push({ kind: 'track', ref: s, x: sys.csx, y: sys.csy, R, ac: pl.P.ac, span: K.SPAN, w: 10, pri: 4 });
        }
        for (const mo of pl.moons) {
          if (mo.form < 0.5) continue;
          hits.push({ kind: 'moon', ref: mo.s, parent: s, mo, x: mo.sx, y: mo.sy, r: Math.max(8, sys.mPx + 5), pri: 8 });
          const mt = W.moonTrack(mo, sys);
          if (mt) hits.push({ kind: 'track', ref: mo.s, x: mo.sx, y: mo.sy, R: mt.R, ac: mt.ac, span: mt.span, w: 7, pri: 8.5 });
        }
        if (S.level === 3 && S.focusSet === s && s.type === 'color') {
          hits.push({ kind: 'hue', ref: s, x: pl.sx, y: pl.sy, R: W.hueRingR(pl), w: 10, pri: 9.5 });
        }
        if (S.level === 3 && S.focusSet === s && s.type === 'enum') {
          W.enumOptionPos(pl, sys).forEach((o) => hits.push({ kind: 'enumOpt', ref: s, opt: o.opt, x: o.x, y: o.y, r: 16, pri: 9 }));
        }
      }
    }
  };

  // number moons get a small arc gauge around them (only once they are big enough to use)
  W.moonTrack = function (mo, sys) {
    if (mo.s.type !== 'number' || sys.mPx < 6 || mo.form < 0.5) return null;
    const r = sys.mPx * (0.5 + 0.5 * mo.form);
    return { R: r + 12, ac: mo.a, span: 1.35 };
  };

  W.hueRingR = (pl) => pl.px + 30;

  W.enumOptionPos = function (pl, sys) {
    const s = pl.s, n = s.options.length;
    const R = pl.px + 34;
    return s.options.map((opt, i) => {
      const a = -Math.PI / 2 + (i - (n - 1) / 2) * 0.55;
      return { opt, x: pl.sx + Math.cos(a) * R * 1.6, y: pl.sy + Math.sin(a) * R * 1.6 - 6, a };
    });
  };

  // distance from (x, y) to the edge of the nearest interactive thing
  W.clearance = function (x, y) {
    let best = Infinity;
    for (const h of W.hits) {
      let d;
      if (h.kind === 'hue') {
        d = Math.abs(U.len(x - h.x, y - h.y) - h.R) - h.w;
      } else if (h.kind === 'track') {
        const r = U.len(x - h.x, y - h.y);
        const da = U.wrap(Math.atan2(y - h.y, x - h.x) - h.ac);
        if (Math.abs(da) <= h.span) d = Math.abs(r - h.R) - h.w;
        else {
          const ea = h.ac + Math.sign(da) * h.span;
          d = U.len(x - (h.x + Math.cos(ea) * h.R), y - (h.y + Math.sin(ea) * h.R)) - h.w;
        }
      } else {
        d = U.len(x - h.x, y - h.y) - h.r;
      }
      if (d < best) best = d;
    }
    return best;
  };

  W.hitTest = function (x, y) {
    let best = null, bestScore = -Infinity;
    for (const h of W.hits) {
      let inside = false, d = 0;
      if (h.kind === 'hue') {
        d = Math.abs(U.len(x - h.x, y - h.y) - h.R);
        inside = d < h.w;
      } else if (h.kind === 'track') {
        const dx = x - h.x, dy = y - h.y;
        const r = U.len(dx, dy);
        const a = Math.atan2(dy, dx);
        const da = U.wrap(a - h.ac);
        inside = Math.abs(r - h.R) < h.w && Math.abs(da) <= h.span + 0.06;
        d = Math.abs(r - h.R);
      } else {
        d = U.len(x - h.x, y - h.y);
        inside = d <= h.r;
      }
      if (!inside) continue;
      const score = h.pri * 1000 - d;
      if (score > bestScore) { bestScore = score; best = h; }
    }
    return best;
  };

  // ------------------------------------------------------------------ search
  function splitWords(name) {
    return name.replace(/([a-z])([A-Z])/g, '$1 $2').toLowerCase().split(/\s+/);
  }
  function fuzzy(q, name) {
    const idx = [];
    let j = 0;
    for (let i = 0; i < name.length && j < q.length; i++) {
      if (name[i] === q[j]) { idx.push(i); j++; }
    }
    if (j < q.length) return null;
    let gaps = 0;
    for (let i = 1; i < idx.length; i++) gaps += idx[i] - idx[i - 1] - 1;
    return { idx, gaps: gaps + idx[0] };
  }
  function score(m, q) {
    const name = m.mod.name.toLowerCase();
    const at = name.indexOf(q);
    const range = (i) => Array.from({ length: q.length }, (_, k) => i + k);
    if (name === q) return { score: 1000, idx: range(0) };
    if (at === 0) return { score: 800 - name.length, idx: range(0) };
    let pos = 0;
    for (const w of splitWords(m.mod.name)) {
      const wi = name.indexOf(w, pos);
      pos = wi + w.length;
      if (w.startsWith(q)) return { score: 600 - name.length, idx: range(wi) };
    }
    if (at > 0) return { score: 400 - name.length, idx: range(at) };
    if (q.length >= 2) {
      const f = fuzzy(q, name);
      if (f && f.gaps <= q.length * 2 + 2) return { score: 200 - f.gaps * 6, idx: f.idx };
    }
    if (q.length >= 2) {
      const hits = [];
      CG.data.walk(m.mod.settings, (s) => { if (s.name.toLowerCase().includes(q)) hits.push(s); });
      if (hits.length) return { score: 120, idx: [], settings: hits };
    }
    if (q.length >= 3 && m.gal.cat.name.toLowerCase().startsWith(q)) return { score: 80, idx: [], cat: true };
    return null;
  }

  W.runSearch = function (query) {
    const q = query.trim().toLowerCase();
    const res = [];
    if (q) {
      for (const m of W.mods) {
        const sc = score(m, q);
        if (sc) res.push({ m, ...sc });
      }
      res.sort((a, b) => b.score - a.score || a.m.mod.name.localeCompare(b.m.mod.name));
      W.totalMatches = res.length;
      res.length = Math.min(res.length, 26);
    }
    const set = new Set(res.map((r) => r.m));
    res.forEach((r, i) => {
      const m = r.m;
      if (!m.matched) {
        // newly matched: stagger the departure by rank
        if (m.sT <= 0) { m.sT = -Math.min(i, 20) * 0.035; m.slot.fresh = true; }
      }
      m.matched = true;
      m.rank = i;
      m.match = r;
    });
    for (const m of W.mods) if (!set.has(m)) { m.matched = false; m.match = null; }
    W.results = res;
  };

  // ----------------------------------------------------------------- actions
  W.toggle = function (m) {
    m.mod.enabled = !m.mod.enabled;
    m.flash = m.mod.enabled ? 1 : 0;
    CG.App && CG.App.changed('module', m);
  };
  W.setFav = function (m, v) {
    m.mod.fav = v;
    CG.App && CG.App.changed('fav', m);
  };
  W.setValue = function (s, v) {
    if (s.type === 'number') {
      v = Math.round((v - s.min) / s.step) * s.step + s.min;
      v = +U.clamp(v, s.min, s.max).toFixed(6);
    }
    if (s.value === v) return;
    s.value = v;
    if (s.type === 'number' || s.type === 'color') s.rt.active = 1;
    else s.rt.kick = 1;
    CG.App && CG.App.changed('setting', s);
  };
  W.cycleEnum = function (s, dir) {
    const i = s.options.indexOf(s.value);
    W.setValue(s, s.options[(i + (dir || 1) + s.options.length) % s.options.length]);
  };

  // ------------------------------------------------------------- persistence
  const KEY = 'cosmic-clickgui:v1';
  W.snapshotLayout = function () {
    const gal = {}, star = {}, lag = {};
    for (const g of W.gals) gal[g.cat.id] = [g.orbit.r, g.orbit.ph];
    for (const m of W.mods) { star[m.mod.id] = [m.orbit.r, m.orbit.ph]; lag[m.mod.id] = m.lag; }
    return { gal, star, lag };
  };
  // apply layout keeping current displayed positions (springs animate the change)
  W.applyLayout = function (L, animate) {
    const T = CG.S ? CG.S.T : 0;
    for (const g of W.gals) {
      const v = L.gal && L.gal[g.cat.id];
      if (!v) continue;
      const before = { x: g.px, y: g.py };
      g.orbit.r = v[0]; g.orbit.ph = v[1];
      if (animate) {
        const b = W.galBase(g, T);
        g.off.x = before.x - b.x; g.off.y = before.y - b.y;
      }
    }
    for (const m of W.mods) {
      const v = L.star && L.star[m.mod.id];
      if (v) {
        if (animate) {
          const a0 = m.orbit.ph + K.SPIN * T, a1 = v[1] + K.SPIN * T;
          m.lo.x += Math.cos(a0) * m.orbit.r - Math.cos(a1) * v[0];
          m.lo.y += Math.sin(a0) * m.orbit.r - Math.sin(a1) * v[0];
        }
        m.orbit.r = v[0]; m.orbit.ph = v[1];
      }
      if (L.lag && L.lag[m.mod.id]) m.lag = L.lag[m.mod.id];
    }
  };

  W.save = function () {
    try {
      const mods = {};
      for (const m of W.mods) {
        const s = {};
        CG.data.walk(m.mod.settings, (st) => { if (st.value !== st.def) s[st.id] = st.value; });
        mods[m.mod.id] = { e: m.mod.enabled, f: m.mod.fav, s };
      }
      localStorage.setItem(KEY, JSON.stringify({ layout: W.snapshotLayout(), mods, prefs: CG.S.prefs }));
    } catch (e) { /* storage unavailable: ignore */ }
  };
  W.load = function () {
    try {
      const raw = localStorage.getItem(KEY);
      if (!raw) return null;
      const d = JSON.parse(raw);
      if (d.layout) W.applyLayout(d.layout, false);
      if (d.mods) {
        for (const m of W.mods) {
          const v = d.mods[m.mod.id];
          if (!v) continue;
          m.mod.enabled = !!v.e; m.mod.fav = !!v.f;
          m.glow = v.e ? 1 : 0; m.favAmt = v.f ? 1 : 0;
          CG.data.walk(m.mod.settings, (st) => {
            if (v.s && st.id in v.s) { st.value = v.s[st.id]; if (st.type === 'bool') st.rt.form = st.value ? 1 : 0; }
          });
        }
      }
      return d.prefs || null;
    } catch (e) {
      return null;
    }
  };
  W.clearSave = function () { try { localStorage.removeItem(KEY); } catch (e) { /* ignore */ } };
})();
