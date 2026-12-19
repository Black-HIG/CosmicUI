// App: state, camera, input, actions, main loop.
(function () {
  'use strict';
  const CG = window.CG;
  const U = CG.U;
  const K = CG.K;
  const W = CG.World;
  const TAU = U.TAU;

  const PANEL_W = 340;
  const MOTION = {
    // camera is a damped spring: w = stiffness, z = damping ratio (<1 = a touch of overshoot)
    full: { time: 1, w: 7.2, z: 0.8, open: 0.75, dip: true, wave: 0.8 },
    reduced: { time: 0.3, w: 9, z: 1, open: 0.4, dip: false, wave: 0.5 },
    minimal: { time: 0, w: 40, z: 1, open: 0.001, dip: false, wave: 0 },
  };
  const SCENE_SCALE = { low: 0.6, medium: 0.8, high: 1, ultra: 2 };
  const BLOOM_LEVELS = { low: 0, medium: 4, high: 5, ultra: 6 };
  // ray traced black hole: max integration steps, radius (in shadow radii), step factor
  const RAYTRACE = {
    medium: { steps: 110, radius: 4.5, step: 0.1 },
    high: { steps: 170, radius: 5.5, step: 0.07 },
    ultra: { steps: 340, radius: 7, step: 0.035 },
  };

  const S = (CG.S = {
    W: innerWidth, H: innerHeight, dpr: Math.min(devicePixelRatio || 1, 2),
    time: 0, T: 0, timeRate: 1,
    level: 0, focusGal: null, sysMod: null, focusSet: null,
    cam: { x: 0, y: 0, zoom: 0.5, ox: 0 },
    camAnim: null,
    pan: { x: 0, y: 0 },
    zoomL0: 0.5, zoomL1: 3, zoomL2: 40, zoomL3: 150,
    query: '', searchAmt: 0, ringRot: 0, hunger: 0,
    l0Amt: 1, l1Amt: 0, bhCorner: 0, lensK: 1.7, realMix: 1,
    bh: { x: 0, y: 0, rs: 30 },
    open: true, openAmt: 0,
    par: { x: 0, y: 0 }, parZoom: 0, gridAnchor: { x: 0, y: 0 }, gridScale: 1,
    prefs: { style: 'real', quality: 'high', motion: 'full', lock: false, fps: false },
    wave: null, hudReal: true,
    drag: null, down: null, hover: null, hoverTime: 0, mouse: { x: -999, y: -999 }, panelHover: null,
    undo: [],
  });

  S.cam.toScreen = function (x, y) {
    const c = S.cam;
    return [(x - c.x) * c.zoom + S.W / 2 + c.ox, (y - c.y) * c.zoom + S.H / 2];
  };
  S.cam.toWorld = function (sx, sy) {
    const c = S.cam;
    return [(sx - S.W / 2 - c.ox) / c.zoom + c.x, (sy - S.H / 2) / c.zoom + c.y];
  };

  const App = (CG.App = {});

  // ------------------------------------------------------------------ setup
  let glCanvas, hudCanvas, hudCtx, sceneA, sceneB, ctxA, ctxB, fallbackCtx;

  App.start = function () {
    W.init();
    const params = new URLSearchParams(location.search);
    if (params.has('fresh')) W.clearSave();
    const prefs = W.load();
    if (prefs) Object.assign(S.prefs, prefs);
    for (const k of ['style', 'quality', 'motion']) if (params.has(k)) S.prefs[k] = params.get(k);
    S.hudReal = S.prefs.style === 'real';

    glCanvas = document.getElementById('gl');
    hudCanvas = document.getElementById('hud');
    hudCtx = hudCanvas.getContext('2d');
    sceneA = document.createElement('canvas');
    sceneB = document.createElement('canvas');
    ctxA = sceneA.getContext('2d', { alpha: true });
    ctxB = sceneB.getContext('2d', { alpha: false });
    if (!CG.Post.init(glCanvas)) {
      fallbackCtx = glCanvas.getContext('2d');
      CG.UI.toast('WebGL2 不可用：已切换到无后处理的降级渲染');
    }
    resize();
    addEventListener('resize', resize);
    warmFonts();
    bindInput();
    CG.UI.init();

    // start: big bang out of the hole
    S.open = !params.has('closed');
    S.openAmt = S.prefs.motion === 'minimal' || params.has('instant') ? (S.open ? 1 : 0) : 0;
    S.T = 0;
    snapCamera();

    // automation / screenshot hooks
    if (params.has('enter')) {
      const g = W.galById.get(params.get('enter'));
      if (g) { enterGalaxy(g); finishCam(); }
    }
    if (params.has('sys')) {
      const m = W.byId.get(params.get('sys'));
      if (m) { enterSystem(m); finishCam(); }
    }
    if (params.has('focus') && S.sysMod) {
      const s = S.sysMod.mod.settings.find((x) => x.name === params.get('focus'));
      if (s) { focusSetting(s); finishCam(); }
    }
    if (params.has('q')) setQuery(params.get('q'));
    if (params.has('t')) S.T = +params.get('t');

    let last = performance.now();
    function frame(now) {
      const dt = Math.min(0.05, Math.max(0, (now - last) / 1000));
      last = now;
      try {
        const t0 = performance.now();
        update(dt);
        const t1 = performance.now();
        render();
        const t2 = performance.now();
        perf('update', t1 - t0);
        perf('frame', t2 - t0);
        perf('dt', dt * 1000);
      } catch (err) {
        console.error(err);
      }
      requestAnimationFrame(frame);
    }
    requestAnimationFrame(frame);
  };

  // render every CJK glyph / symbol the HUD uses once, so the first time a label
  // appears doesn't stall on font fallback lookup
  function warmFonts() {
    const c = document.createElement('canvas');
    c.width = c.height = 64;
    const g = c.getContext('2d');
    const txt = '返回宇宙继续输入以缩小范围按下按键取消已启用停用收藏 ⟲⏎↳●○★☆·—';
    for (const w of [400, 500, 600, 650]) {
      g.font = `${w} 12px "Bahnschrift", "Segoe UI", "Microsoft YaHei UI", system-ui, sans-serif`;
      g.fillText(txt, 0, 20);
    }
  }

  function resize() {
    S.W = innerWidth;
    S.H = innerHeight;
    S.dpr = Math.min(devicePixelRatio || 1, 2);
    glCanvas.width = Math.round(S.W * S.dpr);
    glCanvas.height = Math.round(S.H * S.dpr);
    hudCanvas.width = Math.round(S.W * S.dpr);
    hudCanvas.height = Math.round(S.H * S.dpr);
    sizeScene();
    const avail = S.W > 900 ? S.W - PANEL_W : S.W;
    // the universe plane is tilted (y squashed), so L0 is framed as a wide ellipse
    S.zoomL0 = Math.min((S.W * 0.5) / (K.R_MAX + 70), (S.H * 0.5 - 30) / (K.R_MAX * K.PY + 105));
    S.zoomL1 = (Math.min(S.W, S.H) * 0.4) / K.GAL_R;
    S.zoomL2 = (Math.min(avail, S.H) * 0.45) / K.SYS_R;
    S.zoomL3 = (Math.min(avail, S.H) * 0.3) / (K.MOON_ORBIT * 1.7);
  }

  function sceneScale() {
    const q = S.prefs.quality;
    return q === 'ultra' ? S.dpr : Math.min(SCENE_SCALE[q], S.dpr);
  }
  function sizeScene() {
    const pr = sceneScale();
    const w = Math.max(1, Math.round(S.W * pr)), h = Math.max(1, Math.round(S.H * pr));
    for (const c of [sceneA, sceneB]) if (c.width !== w || c.height !== h) { c.width = w; c.height = h; }
  }

  // ----------------------------------------------------------------- camera
  function camTarget() {
    const ox = S.level >= 2 && S.W > 900 ? -PANEL_W / 2 : 0;
    if (S.level === 0) {
      return { x: S.pan.x, y: S.pan.y, zoom: S.zoomL0 * (1 + 1.15 * U.easeInOut(S.searchAmt)), ox };
    }
    if (S.level === 1) {
      const g = S.focusGal;
      return { x: g.x + S.pan.x, y: g.y + S.pan.y, zoom: S.zoomL1, ox };
    }
    const m = S.sysMod;
    if (S.level === 2) return { x: m.x + S.pan.x, y: m.y + S.pan.y, zoom: S.zoomL2, ox };
    // level 3: focus on a planet
    const P = W.planetLayout(m.mod).find((p) => p.s === S.focusSet);
    const ang = S.focusSet.rt.ang != null ? S.focusSet.rt.ang : P.angle;
    return { x: m.x + Math.cos(ang) * P.orbitR + S.pan.x, y: m.y + Math.sin(ang) * P.orbitR + S.pan.y, zoom: S.zoomL3, ox };
  }

  // Camera transitions are "true zooms": the destination point stays glued to
  // where it is on screen and glides to the center while the zoom changes
  // (log-space), driven by a slightly underdamped spring so it feels alive and
  // can be interrupted at any moment without a jump.
  // van Wijk & Nuij "smooth and efficient zooming and panning": the optimal
  // zoom-out / pan / zoom-in path between two views. View = [cx, cy, width].
  function zoomPath(p0, p1) {
    const rho = 1.25, rho2 = rho * rho, rho4 = rho2 * rho2;
    const [ux0, uy0, w0] = p0, [ux1, uy1, w1] = p1;
    const dx = ux1 - ux0, dy = uy1 - uy0, d2 = dx * dx + dy * dy;
    if (d2 < 1e-9) {
      const S0 = Math.log(w1 / w0) / rho;
      return { S: Math.abs(S0), at: (t) => [ux0 + t * dx, uy0 + t * dy, w0 * Math.exp(rho * t * S0)] };
    }
    const d1 = Math.sqrt(d2);
    const b0 = (w1 * w1 - w0 * w0 + rho4 * d2) / (2 * w0 * rho2 * d1);
    const b1 = (w1 * w1 - w0 * w0 - rho4 * d2) / (2 * w1 * rho2 * d1);
    const r0 = Math.log(Math.sqrt(b0 * b0 + 1) - b0);
    const r1 = Math.log(Math.sqrt(b1 * b1 + 1) - b1);
    const S0 = (r1 - r0) / rho;
    const ch = Math.cosh(r0), sh = Math.sinh(r0);
    return {
      S: S0,
      at: (t) => {
        const sv = t * S0;
        const u = (w0 / (rho2 * d1)) * (ch * Math.tanh(rho * sv + r0) - sh);
        return [ux0 + u * dx, uy0 + u * dy, (w0 * ch) / Math.cosh(rho * sv + r0)];
      },
    };
  }

  // Two transition styles:
  //  - "anchor": the destination is on screen -> true zoom, the target stays
  //    glued to its spot and glides to the center while magnifying.
  //  - "path": the destination is off screen (e.g. going home from deep inside)
  //    -> optimal zoom-out-then-in path, no long flight through empty space.
  function startCam() {
    const c = S.cam;
    const t = camTarget();
    const s0 = c.toScreen(t.x, t.y);
    const prev = S.camAnim;
    const mx = S.W * 0.15, my = S.H * 0.15;
    const onScreen = s0[0] > -mx && s0[0] < S.W + mx && s0[1] > -my && s0[1] < S.H + my;
    const A = { p: 0, v: prev ? prev.v * 0.3 : 0, s0x: s0[0], s0y: s0[1], z0: c.zoom, ox0: c.ox, fx: c.x, fy: c.y, mode: onScreen ? 'anchor' : 'path', speed: 1 };
    if (!onScreen) {
      const path = zoomPath([c.x, c.y, S.W / c.zoom], [t.x, t.y, S.W / t.zoom]);
      // long journeys get a little more time, but never drag on
      A.speed = U.clamp(2.4 / Math.max(path.S, 0.01), 0.6, 1);
    }
    S.camAnim = A;
  }
  function finishCam() {
    S.camAnim = null;
    snapCamera();
  }
  function snapCamera() {
    const t = camTarget();
    Object.assign(S.cam, { x: t.x, y: t.y, zoom: t.zoom, ox: t.ox });
  }

  function updateCamera(dt) {
    const t = camTarget();
    const c = S.cam;
    const prevX = c.x, prevY = c.y;
    const mo = MOTION[S.prefs.motion];
    if (S.camAnim) {
      const A = S.camAnim;
      // damped spring on progress p -> 1 (sub-stepped for stability)
      const steps = Math.max(1, Math.ceil(dt / (1 / 240)));
      const h = dt / steps;
      const w = mo.w * A.speed;
      for (let i = 0; i < steps; i++) {
        A.v += (-2 * mo.z * w * A.v - w * w * (A.p - 1)) * h;
        A.p += A.v * h;
      }
      const p = A.p, pc = U.clamp(p, 0, 1);
      if (A.mode === 'path') {
        // recomputed every frame so a moving destination is tracked exactly
        const path = zoomPath([A.fx, A.fy, S.W / A.z0], [t.x, t.y, S.W / t.zoom]);
        const v = path.at(pc);
        c.x = v[0]; c.y = v[1]; c.zoom = S.W / v[2];
        // tiny overshoot of the spring shows up as a gentle settle in zoom only
        if (p > 1) c.zoom = t.zoom * Math.exp((p - 1) * 0.6 * Math.sign(Math.log(t.zoom / A.z0)));
        c.ox = U.lerp(A.ox0, t.ox, pc);
        if (Math.abs(A.p - 1) < 0.0008 && Math.abs(A.v) < 0.002) S.camAnim = null;
      } else {
      const z0 = A.z0, z1 = t.zoom;
      let dip = 0;
      if (mo.dip && Math.abs(Math.log(z1 / z0)) < 0.35) {
        // long hop at a similar zoom: pull out a little on the way (map-style flight)
        const distPx = U.len(t.x - A.fx, t.y - A.fy) * Math.min(z0, z1);
        dip = Math.max(0, Math.log(1 + distPx / Math.min(S.W, S.H))) * 0.85;
      }
      c.zoom = Math.exp(U.lerp(Math.log(z0), Math.log(z1), p) - dip * Math.sin(Math.PI * pc));
      c.ox = U.lerp(A.ox0, t.ox, pc);
      // where the destination point should be on screen right now
      const cx1 = S.W / 2 + t.ox, cy1 = S.H / 2;
      const sx = U.lerp(A.s0x, cx1, p), sy = U.lerp(A.s0y, cy1, p);
      c.x = t.x - (sx - S.W / 2 - c.ox) / c.zoom;
      c.y = t.y - (sy - S.H / 2) / c.zoom;
      if (Math.abs(A.p - 1) < 0.0008 && Math.abs(A.v) < 0.002) S.camAnim = null;
      }
    } else {
      c.x = t.x; c.y = t.y; c.zoom = t.zoom; c.ox = t.ox;
    }
    // parallax: background drifts against camera motion (screen space)
    if (Number.isFinite(prevX)) {
      S.par.x -= (c.x - prevX) * c.zoom * 0.6;
      S.par.y -= (c.y - prevY) * c.zoom * 0.6;
    }
    S.parZoom = Math.log(c.zoom / S.zoomL0);
  }

  // The black hole sits at its real projected position (so zooming in really
  // looks like zooming in). When that position leaves the screen it sticks to
  // the screen edge in the true direction of the universe center — a compass
  // pointing home — and shrinks a little.
  function updateBlackHole() {
    const rs0 = 0.062 * Math.min(S.W, S.H);
    const p = S.cam.toScreen(0, 0);
    // the side panel slides in over ~0.45s (CSS); the hole's right bound follows
    // the same motion instead of jumping when the level changes
    const panel = S.panelInset;
    const m = rs0 * 0.95;
    const x0 = m + 10, x1 = S.W - panel - m - 10, y0 = m + 44, y1 = S.H - m - 24; // stay clear of the breadcrumb
    let x = p[0], y = p[1], out = 0;
    if (x < x0 || x > x1 || y < y0 || y > y1) {
      const cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
      const dx = x - cx, dy = y - cy;
      const k = Math.min(
        dx !== 0 ? (dx > 0 ? (x1 - cx) / dx : (x0 - cx) / dx) : Infinity,
        dy !== 0 ? (dy > 0 ? (y1 - cy) / dy : (y0 - cy) / dy) : Infinity
      );
      const ex = cx + dx * k, ey = cy + dy * k;
      out = U.len(x - ex, y - ey);
      x = ex; y = ey;
    }
    const edge = U.smooth(0, rs0 * 6, out);
    S.bhCorner = edge;
    S.bh.x = x;
    S.bh.y = y;
    S.bh.rs = rs0 * U.lerp(1, 0.62, edge) * U.smooth(0, 0.35, S.openAmt);
  }

  // --------------------------------------------------------------- update
  function update(dt) {
    S.time += dt;
    const mo = MOTION[S.prefs.motion];

    // open / close
    const openRate = dt / mo.open;
    S.openAmt = U.approach(S.openAmt, S.open ? 1 : 0, openRate);

    // time dilation: hovering anything slows the universe down; dragging freezes it
    const hovering = S.hover && S.hover.kind !== 'bh';
    const rateT = S.drag && S.drag.active ? 0 : hovering ? 0.2 : 1;
    S.timeRate = U.damp(S.timeRate, rateT, 5, dt);
    S.T += dt * S.timeRate * mo.time;
    if (S.query) S.ringRot += dt * 0.035 * S.timeRate * mo.time;

    S.searchAmt = U.damp(S.searchAmt, S.query && S.level === 0 ? 1 : 0, 5, dt);
    S.hunger = U.damp(S.hunger, S.query && W.results.length === 0 ? 1 : 0, 6, dt);
    S.l0Amt = U.damp(S.l0Amt, S.level === 0 ? 1 : 0, 6, dt);
    S.l1Amt = U.damp(S.l1Amt, S.level >= 1 ? 1 : 0, 6, dt);

    W.updateWorld(dt);
    updateCamera(dt);

    const insetT = S.level >= 2 && S.W > 900 ? PANEL_W + 24 : 0;
    S.panelInset = S.prefs.motion === 'minimal' ? insetT : U.damp(S.panelInset || 0, insetT, 7.5, dt);
    updateBlackHole();
    const style = S.prefs.style;
    S.realMix = S.wave ? (style === 'real' ? U.clamp(S.wave.t, 0, 1) : 1 - U.clamp(S.wave.t, 0, 1)) : style === 'real' ? 1 : 0;
    S.lensK = U.lerp(1.25, 1.6, S.realMix);

    W.updateScreen(dt);

    // grid anchor (holo)
    let ax = S.bh.x, ay = S.bh.y;
    if (S.level === 1 && S.focusGal) { ax = S.focusGal.sx; ay = S.focusGal.sy; }
    if (S.level >= 2 && W.sys) { ax = W.sys.csx; ay = W.sys.csy; }
    S.gridAnchor.x = U.damp(S.gridAnchor.x || ax, ax, 6, dt);
    S.gridAnchor.y = U.damp(S.gridAnchor.y || ay, ay, 6, dt);

    // hover
    const h = S.open && !(S.drag && S.drag.active) ? W.hitTest(S.mouse.x, S.mouse.y) : S.hover;
    const same = h && S.hover && h.kind === S.hover.kind && h.ref === S.hover.ref && h.opt === S.hover.opt;
    if (!same) S.hoverTime = 0;
    else S.hoverTime += dt;
    S.hover = h;
    hudCanvas.style.cursor = S.drag && S.drag.active ? 'grabbing' : h ? 'pointer' : 'default';

    // style transition wave
    if (S.wave) {
      S.wave.t += dt / S.wave.dur;
      if (S.wave.t >= 0.5) S.hudReal = S.prefs.style === 'real';
      if (S.wave.t >= 1) S.wave = null;
    }
    CG.UI.frame(dt);
  }

  // --------------------------------------------------------------- render
  // per-galaxy transforms for the GPU particle pass (scene pixels, y down)
  function gpuGalaxyList(pr) {
    const list = [];
    const z = S.cam.zoom;
    const keep = U.lerp(1, 0.5, U.smooth(2.5, 8, z / S.zoomL1));
    const style = S.prefs.style, q = S.prefs.quality;
    const particles = style === 'real' && q !== 'low';
    // focused galaxy: dim the body so the module stars on it stay readable
    for (const g of W.gals) {
      const rad = K.GAL_R * z * 1.4;
      if (g.tx + rad < 0 || g.ty + rad < 0 || g.tx - rad > S.W || g.ty - rad > S.H) continue;
      const k = z * K.GAL_R * pr;
      const focusDim = U.lerp(1, style === 'real' ? 0.55 : 0.75, U.clamp(g.focus, 0, 1));
      if (!particles) {
        const spr = CG.Sprites.galaxy(g.cat, style, q);
        const half = spr.canvas.width / 2;
        const sc = (K.GAL_R / spr.R) * z * pr * half;
        const M = U.mMul(g.m, U.mRot(g.spin)).map((v) => v * sc);
        const deepKeep = U.lerp(1, style === 'real' ? 0.5 : 0, U.smooth(2.5, 8, z / S.zoomL1));
        if (deepKeep < 0.01) continue;
        list.push({ sprite: spr.canvas, cat: g.cat, center: [g.tx * pr, g.ty * pr], M, alpha: g.dim * (0.9 + 0.25 * g.hover) * deepKeep * focusDim });
        continue;
      }
      const sinT = Math.sqrt(Math.max(0, 1 - g.cosT * g.cosT));
      list.push({
        cat: g.cat,
        center: [g.tx * pr, g.ty * pr],
        M: g.m.map((v) => v * k),
        nz: [-Math.sin(g.axis) * sinT * g.ds * k, Math.cos(g.axis) * sinT * g.ds * k],
        spin: g.spin,
        alpha: U.clamp(g.dim * (0.9 + 0.25 * g.hover) * keep * focusDim, 0, 1.2),
        size: k,
      });
    }
    return list;
  }

  // rolling per-section CPU timings (ms), shown with "显示帧率"
  const P = (S.perf = {});
  function perf(k, v) {
    const o = P[k] || (P[k] = { avg: v, max: 0, maxT: 0, last: 0 });
    o.last = v;
    o.avg += (v - o.avg) * 0.05;
    if (v > o.max || S.time - o.maxT > 2) { o.max = v; o.maxT = S.time; }
  }
  App.perf = perf;

  // parameters for the GPU background (mirrors draw.js background/holoGrid/planeField)
  function gpuBackground(style, pr) {
    const real = style === 'real';
    const q = S.prefs.quality, w = S.W, h = S.H;
    const tiles = CG.Sprites.starTiles(real ? 'real' : 'holo', q);
    const motionOn = S.prefs.motion !== 'minimal';
    const tl = tiles.map((tile, i) => {
      const f = [0.12, 0.28, 0.5][i];
      const sc = U.clamp(Math.exp(S.parZoom * f * 0.18), 1, 1.45);
      const ox = motionOn ? S.par.x * f : 0, oy = motionOn ? S.par.y * f : 0;
      // pattern space = (P/pr - C)/sc + H
      const cx = w / 2 + ox, cy = h / 2 + oy;
      return { canvas: tile, k: 1 / (pr * sc), bx: -cx / sc + w / 2, by: -cy / sc + h / 2, a: real ? 1 : 0.8 };
    });
    let neb = null;
    if (real && q !== 'low') {
      const n = CG.Sprites.nebula();
      const sc = (Math.max(w, h) * 1.7) / n.width * Math.min(1.5, Math.exp(S.parZoom * 0.04));
      const nw = n.width * sc, nh = n.height * sc;
      neb = { canvas: n, a: 0.8, rect: [(w / 2 - nw / 2 + S.par.x * 0.05) * pr, (h / 2 - nh / 2 + S.par.y * 0.05) * pr, nw * pr, nh * pr] };
    }
    const c = S.cam.toScreen(0, 0);
    const z = S.cam.zoom;
    const fade = 1 - U.smooth(2.5, 9, z / S.zoomL1);
    const rx = 1250 * z;
    const R = Math.max(w, h) * 1.25;
    return {
      tiles: tl,
      neb,
      base: real ? [1 / 255, 2 / 255, 6 / 255] : [2 / 255, 6 / 255, 15 / 255],
      glow: real ? [0, 0, 1, 0] : [S.bh.x * pr, S.bh.y * pr, R * pr, 0.55],
      glowCol: [18 / 255, 52 / 255, 96 / 255],
      haze: real ? [c[0] * pr, c[1] * pr, rx * pr, 0.42 * fade] : [0, 0, 1, 0],
      hazeCol: [120 / 255, 70 / 255, 150 / 255],
      core: real ? [c[0] * pr, c[1] * pr, rx * 0.45 * pr, 0.16 * fade] : [0, 0, 1, 0],
      coreCol: [1, 170 / 255, 110 / 255],
      py: K.PY,
      grid: [S.gridAnchor.x * pr, S.gridAnchor.y * pr, 120 * S.gridScale * pr, U.lerp(K.PY, 1, S.l1Amt)],
      grid2: [S.T * 0.004, real ? 0 : 1, 0, 0],
      field: {
        center: [c[0] * pr, c[1] * pr], zoom: z, py: K.PY, rot: K.OMEGA * S.T, fade, pr,
        sizeK: Math.min(1.6, Math.sqrt(z / S.zoomL0)),
        n: CG.Draw.FIELD_N[q],
        cols: CG.Draw.FIELD_COL[real ? 'real' : 'holo'].flat().map((v) => v / 255),
      },
    };
  }

  // module stars + comet tails for the GPU star pass (scene px)
  const STAR_FLOATS = 12;
  let starData = new Float32Array(16 * STAR_FLOATS);
  function gpuStarList(pr) {
    const holo = S.prefs.style !== 'real';
    let n = 0;
    const need = W.mods.length * 16;
    if (starData.length < need * STAR_FLOATS) starData = new Float32Array(need * STAR_FLOATS);
    const d = starData;
    const put = (x, y, size, alpha, rgb, glow, flash, hover, kind, ext) => {
      const o = n * STAR_FLOATS;
      d[o] = x * pr; d[o + 1] = y * pr; d[o + 2] = size * pr; d[o + 3] = alpha;
      d[o + 4] = rgb[0]; d[o + 5] = rgb[1]; d[o + 6] = rgb[2]; d[o + 7] = glow;
      d[o + 8] = flash; d[o + 9] = hover; d[o + 10] = kind; d[o + 11] = ext;
      n++;
    };
    for (const m of W.mods) {
      if (W.sys && W.sys.m === m) continue;
      const a = CG.Draw.starAlpha(m);
      if (a < 0.01) continue;
      if (m.tx < -60 || m.ty < -60 || m.tx > S.W + 60 || m.ty > S.H + 60) continue;
      const rgb = m.gal.cat.lin || (m.gal.cat.lin = U.mix(m.gal.cat.rgb, [255, 255, 255], 0.3).map((v) => v / 255));
      if (m.tail) {
        m.tail.forEach((p, i) => {
          const t = 1 - i / m.tail.length;
          put(p[0], p[1], Math.max(0.8, m.size * 0.75 * t), a * t * 0.8, rgb, 1, 0, 0, 2, 2.2);
        });
      }
      put(m.tx, m.ty, m.size, a, rgb, m.glow, m.flash, m.hover, 1, holo ? 2.6 : 9);
    }
    return { data: d, count: n, holo };
  }

  function render() {
    sizeScene();
    const pr = sceneScale();
    const style = S.prefs.style;
    const qv = S.prefs.quality;
    // all galaxies are drawn on the GPU (particles or mipmapped sprites); the 2D
    // canvas only draws them for the *old* style during a style transition
    S.gpuGalaxies = CG.Post.ok;
    void qv;
    // HUD first: it fills the GPU text quad list consumed after the post pass
    let tp = performance.now();
    CG.Draw.hud(hudCtx, S.dpr);
    perf('hud', performance.now() - tp);
    tp = performance.now();
    // GPU background + stars whenever WebGL is up and no style wave is running
    const gpuBg = CG.Post.ok && !S.wave;
    S.gpuStars = gpuBg;
    CG.Draw.scene(ctxA, style, pr, gpuBg);
    perf('scene', performance.now() - tp);
    let waveR = 0;
    if (S.wave) {
      CG.Draw.scene(ctxB, S.wave.from, pr);
      const far = Math.max(
        U.len(S.bh.x, S.bh.y), U.len(S.W - S.bh.x, S.bh.y),
        U.len(S.bh.x, S.H - S.bh.y), U.len(S.W - S.bh.x, S.H - S.bh.y)
      );
      waveR = U.easeInOut(U.clamp(S.wave.t, 0, 1)) * (far + 40) * pr;
    }
    const realMix = S.realMix;
    const q = S.prefs.quality;
    if (CG.Post.ok) {
      tp = performance.now();
      CG.Post.render({
        sceneA, sceneB,
        bh: { x: S.bh.x * pr, y: S.bh.y * pr, rs: S.bh.rs * pr },
        time: S.time,
        content: U.easeInOut(U.smooth(0.12, 1, S.openAmt)),
        alpha: U.smooth(0, 0.3, S.openAmt),
        hunger: S.hunger,
        search: S.searchAmt,
        real: realMix,
        wave: waveR,
        waveOn: !!S.wave,
        lens: true,
        lensK: S.lensK,
        bloomLevels: BLOOM_LEVELS[q],
        bloomI: U.lerp(0.45, 0.7, realMix),
        thr: U.lerp(0.75, 0.72, realMix),
        grain: q === 'high' || q === 'ultra',
        ca: q === 'ultra',
        rt: RAYTRACE[q] || null,
        bg: gpuBg ? (S._bg = gpuBackground(style, pr)) : null,
        field: gpuBg && S._bg.field.fade > 0.01 ? S._bg.field : null,
        stars: gpuBg ? gpuStarList(pr) : null,
        galaxies: S.gpuGalaxies ? {
          quality: q,
          list: gpuGalaxyList(pr),
          inside: 1,
          outside: S.wave ? 0 : 1,
        } : null,
      });
    } else if (fallbackCtx) {
      fallbackCtx.setTransform(1, 0, 0, 1, 0, 0);
      fallbackCtx.clearRect(0, 0, glCanvas.width, glCanvas.height);
      fallbackCtx.globalAlpha = U.smooth(0, 0.6, S.openAmt);
      fallbackCtx.drawImage(sceneA, 0, 0, glCanvas.width, glCanvas.height);
      fallbackCtx.globalAlpha = 1;
    }
    if (CG.Post.ok) {
      CG.Post.drawText();
      perf('post', performance.now() - tp);
      CG.Post.timing = S.prefs.fps || !!(CG.DBG && CG.DBG.gpu);
    }
  }

  // ---------------------------------------------------------------- actions
  function setLevel(n) {
    S.level = n;
    S.levelTime = S.time;
    S.pan.x = S.pan.y = 0;
    startCam();
    CG.UI.levelChanged();
  }
  function enterGalaxy(g) {
    S.focusGal = g;
    S.focusSet = null;
    setLevel(1);
  }
  function enterSystem(m) {
    if (S.query) setQuery('');
    S.focusGal = m.gal;
    S.sysMod = m;
    S.focusSet = null;
    setLevel(2);
  }
  function focusSetting(s) {
    S.focusSet = s;
    setLevel(3);
  }
  function back() {
    if (S.level === 3) { S.focusSet = null; setLevel(2); }
    else if (S.level === 2) setLevel(1);
    else if (S.level === 1) setLevel(0);
  }
  function home() {
    S.focusSet = null;
    setLevel(0);
  }
  App.enterGalaxy = enterGalaxy;
  App.enterSystem = enterSystem;
  App.focusSetting = (s) => {
    if (!S.sysMod) return;
    const top = S.sysMod.mod.settings.includes(s) ? s : S.sysMod.mod.settings.find((p) => p.children.includes(s));
    if (top) focusSetting(top);
  };
  App.back = back;
  App.home = home;
  App.goLevel = function (n) {
    if (n === 0) home();
    else if (n === 1 && S.focusGal) { S.focusSet = null; setLevel(1); }
    else if (n === 2 && S.sysMod) { S.focusSet = null; setLevel(2); }
  };

  function setQuery(q) {
    if (q && S.level !== 0) home();
    S.query = q;
    W.runSearch(q);
    CG.UI.levelChanged();
  }
  App.setQuery = setQuery;

  // test hook: advance the simulation without rendering (headless screenshots)
  App.step = function (sec) {
    const n = Math.round(sec * 60);
    for (let i = 0; i < n; i++) update(1 / 60);
  };

  function toggleOpen() {
    S.open = !S.open;
    if (S.open) {
      // every launch restores the rest pose: orbital time starts at zero
      S.T = 0;
      S.level = 0; S.focusGal = null; S.sysMod = null; S.focusSet = null;
      S.pan.x = S.pan.y = 0;
      S.camAnim = null;
      if (S.query) setQuery('');
      for (const g of W.gals) { g.off.x = g.off.y = 0; g.focus = 0; }
      W.update(0);
      snapCamera();
    } else {
      endDrag(true);
    }
    CG.UI.levelChanged();
  }
  App.toggleOpen = toggleOpen;

  let saveTimer = 0;
  function saveSoon() {
    clearTimeout(saveTimer);
    saveTimer = setTimeout(() => W.save(), 350);
  }
  App.saveSoon = saveSoon;

  App.changed = function (kind, ref) {
    CG.UI.sync(kind, ref);
    saveSoon();
  };

  // keep displayed positions continuous across a layout change
  function withContinuity(fn) {
    const T = S.T;
    const gb = W.gals.map((g) => ({ g, x: g.px, y: g.py }));
    const sb = W.mods.map((m) => {
      const a = m.orbit.ph + K.SPIN * T;
      return { m, x: Math.cos(a) * m.orbit.r + m.lo.x, y: Math.sin(a) * m.orbit.r + m.lo.y, lag: m.lag, lp: W.lagPoint(m.gal, m.lag) };
    });
    fn();
    for (const { g, x, y } of gb) {
      const b = W.galBase(g, T);
      g.off.x = x - b.x; g.off.y = y - b.y;
    }
    for (const { m, x, y, lag, lp } of sb) {
      const a = m.orbit.ph + K.SPIN * T;
      m.lo.x = x - Math.cos(a) * m.orbit.r;
      m.lo.y = y - Math.sin(a) * m.orbit.r;
      if (m.lag !== lag) {
        const np = W.lagPoint(m.gal, m.lag);
        m.wo.x += lp.x - np.x; m.wo.y += lp.y - np.y;
      }
    }
  }

  function pushUndo(snap) {
    S.undo.push(snap || W.snapshotLayout());
    if (S.undo.length > 50) S.undo.shift();
  }
  App.undo = function () {
    const snap = S.undo.pop();
    if (!snap) { CG.UI.toast('没有可撤销的布局修改'); return; }
    withContinuity(() => W.applyLayout(snap, false));
    saveSoon();
    CG.UI.toast('已撤销布局修改');
  };
  App.resetLayout = function () {
    pushUndo();
    withContinuity(() => W.defaultLayout(false));
    saveSoon();
    CG.UI.toast('布局已恢复默认（Ctrl+Z 可撤销）');
  };

  App.setPref = function (k, v) {
    if (S.prefs[k] === v) return;
    if (k === 'style') {
      const from = S.prefs.style;
      S.prefs.style = v;
      const dur = MOTION[S.prefs.motion].wave;
      if (dur > 0 && CG.Post.ok) S.wave = { from, t: 0, dur };
      else S.hudReal = v === 'real';
    } else {
      S.prefs[k] = v;
    }
    if (k === 'quality') sizeScene();
    saveSoon();
    CG.UI.prefsChanged();
  };

  // ------------------------------------------------------------------ input
  function bindInput() {
    const el = hudCanvas;
    el.addEventListener('contextmenu', (e) => e.preventDefault());
    el.addEventListener('mousedown', onDown);
    addEventListener('mousemove', onMove);
    addEventListener('mouseup', onUp);
    el.addEventListener('wheel', onWheel, { passive: false });
    addEventListener('keydown', onKey);
    el.addEventListener('mouseleave', () => { if (!S.down) { S.mouse.x = S.mouse.y = -999; } });
  }

  function onDown(e) {
    if (!S.open) return;
    S.mouse.x = e.clientX; S.mouse.y = e.clientY;
    const hit = W.hitTest(e.clientX, e.clientY);
    S.down = { x: e.clientX, y: e.clientY, button: e.button, hit, moved: false };
    if (e.button === 1 || e.button === 3 || e.button === 4) e.preventDefault();
  }

  function onMove(e) {
    S.mouse.x = e.clientX; S.mouse.y = e.clientY;
    const d = S.down;
    if (!d) return;
    if (!d.moved && U.len(e.clientX - d.x, e.clientY - d.y) > 4) {
      d.moved = true;
      if (d.button === 0) startDrag(d.hit);
    }
    if (S.drag && S.drag.active) moveDrag();
  }

  function onUp(e) {
    if (e.button === 3 || e.button === 4) e.preventDefault(); // keep the browser from navigating
    const d = S.down;
    S.down = null;
    if (!d || !S.open) return;
    if (S.drag && S.drag.active) { endDrag(false); return; }
    if (d.moved) return;
    const hit = W.hitTest(e.clientX, e.clientY);
    if (d.button === 0) leftClick(hit);
    else if (d.button === 2) rightClick(hit);
    else if (d.button === 1) middleClick(hit);
    else if (d.button === 3) back();
  }

  let wheelLock = 0, wheelOut = 0, wheelOutT = 0;
  function onWheel(e) {
    e.preventDefault();
    if (!S.open) return;
    const h = W.hitTest(e.clientX, e.clientY);
    // fine adjust numbers with the wheel
    if (h && (h.kind === 'planet' || h.kind === 'moon' || h.kind === 'track') && h.ref.type === 'number') {
      const s = h.ref;
      const mult = e.shiftKey ? 10 : 1;
      W.setValue(s, s.value + (e.deltaY < 0 ? 1 : -1) * s.step * mult);
      return;
    }
    const now = performance.now();
    if (e.deltaY > 0) {
      // going back needs a deliberate scroll (several notches), not a single bump
      if (now - wheelOutT > 450) wheelOut = 0;
      wheelOutT = now;
      wheelOut += Math.min(e.deltaY, 120);
      if (wheelOut >= 300 && now >= wheelLock) { wheelOut = 0; wheelLock = now + 400; back(); }
      return;
    }
    wheelOut = 0;
    if (now < wheelLock) return;
    wheelLock = now + 320;
    {
      if (!h) return;
      if (h.kind === 'galaxy') enterGalaxy(h.ref);
      else if (h.kind === 'star' || h.kind === 'fav' || h.kind === 'result') enterSystem(h.ref);
      else if (h.kind === 'planet') focusSetting(h.ref);
      else if (h.kind === 'moon') App.focusSetting(h.parent);
    }
  }

  function keyName(e) {
    const c = e.code;
    if (c.startsWith('Key')) return c.slice(3);
    if (c.startsWith('Digit')) return c.slice(5);
    const map = { ShiftRight: 'RShift', ShiftLeft: 'LShift', ControlLeft: 'LCtrl', ControlRight: 'RCtrl', AltLeft: 'LAlt', AltRight: 'RAlt', Space: 'Space', Tab: 'Tab', CapsLock: 'Caps' };
    return map[c] || e.key.toUpperCase();
  }

  function onKey(e) {
    const tag = (e.target && e.target.tagName) || '';
    const inField = tag === 'INPUT' || tag === 'SELECT' || tag === 'TEXTAREA';
    // key capture for keybind settings
    if (S.listen) {
      e.preventDefault();
      const s = S.listen;
      s.rt.listen = false;
      S.listen = null;
      if (e.key === 'Escape') { CG.UI.sync('setting', s); return; }
      if (e.key === 'Backspace' || e.key === 'Delete') W.setValue(s, null);
      else W.setValue(s, keyName(e));
      CG.UI.sync('setting', s);
      return;
    }
    if (e.code === 'ShiftRight') { e.preventDefault(); toggleOpen(); return; }
    if (!S.open) return;
    if (inField && e.key !== 'Escape') return;
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z') { e.preventDefault(); App.undo(); return; }
    if (e.ctrlKey || e.metaKey || e.altKey) return;
    if (e.key === 'Escape') {
      e.preventDefault();
      if (inField) { e.target.blur(); return; }
      if (S.query) setQuery('');
      else if (S.level > 0) back();
      else toggleOpen();
      return;
    }
    if (e.key === 'Enter') {
      if (S.query && W.results.length) W.toggle(W.results[0].m);
      return;
    }
    if (e.key === 'Backspace') {
      e.preventDefault();
      if (S.query) setQuery(S.query.slice(0, -1));
      else if (S.level > 0) back();
      return;
    }
    if (e.key.length === 1 && /[\w\s\-.]/.test(e.key)) {
      if (e.key === ' ' && !S.query) return;
      e.preventDefault();
      setQuery(S.query + e.key);
    }
  }

  function leftClick(h) {
    if (!h) return;
    switch (h.kind) {
      case 'bh':
        if (S.level > 0) home();
        else if (S.query) setQuery('');
        break;
      case 'galaxy': enterGalaxy(h.ref); break;
      case 'fav': case 'result': case 'star': case 'sysStar': W.toggle(h.ref); break;
      case 'planet': case 'moon': settingClick(h.ref); break;
      case 'track': setFromTrack(h.ref, h); break;
      case 'hue': setHue(h.ref, h); break;
      case 'enumOpt': W.setValue(h.ref, h.opt); break;
    }
  }
  // Right click on objects goes deeper. Right click on *clearly* empty space
  // goes back one level, guarded against misfires: a click that merely missed
  // a target (within ~36px of anything interactive) does nothing, and so does a
  // right click right after a level change.
  function rightClick(h) {
    if (!h) {
      const clear = W.clearance(S.mouse.x, S.mouse.y) > 36;
      const settled = S.time - (S.levelTime || 0) > 0.4;
      if (clear && settled) {
        if (S.level === 0 && S.query) setQuery('');
        else back();
      }
      return;
    }
    switch (h.kind) {
      case 'galaxy': enterGalaxy(h.ref); break;
      case 'fav': case 'result': case 'star': enterSystem(h.ref); break;
      case 'planet': if (S.focusSet !== h.ref) focusSetting(h.ref); break;
      case 'moon': App.focusSetting(h.parent); break;
      case 'enumOpt': W.cycleEnum(h.ref, -1); break;
    }
  }
  function middleClick(h) {
    if (!h) return;
    if (h.kind === 'fav' || h.kind === 'result' || h.kind === 'star' || h.kind === 'sysStar') {
      const m = h.ref;
      W.setFav(m, !m.mod.fav);
      CG.UI.toast(m.mod.fav ? `★ ${m.mod.name} 已收藏：会停留在 ${m.gal.cat.name} 的拉格朗日点` : `${m.mod.name} 已取消收藏`);
    }
  }

  function settingClick(s) {
    switch (s.type) {
      case 'bool': W.setValue(s, !s.value); break;
      case 'enum': W.cycleEnum(s, 1); break;
      case 'color':
        if (S.level < 3 && S.sysMod && S.sysMod.mod.settings.includes(s)) focusSetting(s);
        CG.UI.openColor(s);
        break;
      case 'key':
        if (S.listen) S.listen.rt.listen = false;
        S.listen = s; s.rt.listen = true;
        CG.UI.sync('setting', s);
        break;
      case 'number': if (S.level < 3 && S.sysMod.mod.settings.includes(s)) focusSetting(s); break;
    }
  }

  // value from the mouse angle around an arc track (planet orbit or moon gauge)
  function trackFor(s) {
    return W.hits.find((h) => h.kind === 'track' && h.ref === s);
  }
  function setFromTrack(s, h) {
    h = trackFor(s) || h;
    if (!h) return;
    const a = Math.atan2(S.mouse.y - h.y, S.mouse.x - h.x);
    const da = U.wrap(a - h.ac);
    const f = U.clamp((da + h.span) / (2 * h.span), 0, 1);
    W.setValue(s, s.min + f * (s.max - s.min));
  }
  // hue ring around a focused colour planet: angle -> hue, keep saturation/value
  function setHue(s, h) {
    h = W.hits.find((x) => x.kind === 'hue' && x.ref === s) || h;
    if (!h) return;
    const ang = Math.atan2(S.mouse.y - h.y, S.mouse.x - h.x) + Math.PI / 2;
    const hue = ((ang * 180) / Math.PI + 360) % 360;
    const hsv = U.rgb2hsv(U.hex(s.value));
    const sat = hsv[1] < 0.15 ? 0.8 : hsv[1];
    const val = hsv[2] < 0.2 ? 0.9 : hsv[2];
    W.setValue(s, U.toHex(U.hsv2rgb(hue, sat, val)));
  }

  // drags work in "true" space: undo the lens the user is looking through
  function mouseWorld() {
    const t = W.unlens(S.mouse.x, S.mouse.y);
    return S.cam.toWorld(t[0], t[1]);
  }

  // ------------------------------------------------------------------ drag
  function startDrag(h) {
    const lock = S.prefs.lock;
    const wm = mouseWorld();
    const kind = h && h.kind;
    if (kind === 'galaxy' && S.level === 0 && !S.query && !lock) {
      const g = h.ref;
      g.dragging = true;
      const pm = W.toPlane(wm[0], wm[1]);
      g.drag = { x: g.px, y: g.py, gx: pm[0] - g.px, gy: pm[1] - g.py };
      S.drag = { kind: 'galaxy', g, active: true, snap: W.snapshotLayout() };
    } else if (kind === 'fav' && S.level === 0 && !lock) {
      const m = h.ref;
      m.dragging = true;
      m.drag = { fav: true, x: m.x, y: m.y };
      S.drag = { kind: 'fav', m, active: true, nearest: m.lag, snap: W.snapshotLayout() };
    } else if (kind === 'star' && S.level === 1 && !lock) {
      const m = h.ref;
      m.dragging = true;
      const loc = diskLocal(m.gal, wm);
      m.drag = { x: loc[0], y: loc[1] };
      S.drag = { kind: 'star', m, active: true, snap: W.snapshotLayout() };
    } else if ((kind === 'planet' || kind === 'track') && h.ref.type === 'number') {
      S.drag = { kind: 'number', s: h.ref, h: kind === 'track' ? h : null, active: true };
    } else if (kind === 'hue') {
      S.drag = { kind: 'hue', s: h.ref, h, active: true };
    } else if (kind === 'moon' && h.ref.type === 'number') {
      S.drag = { kind: 'knob', s: h.ref, active: true, x0: S.mouse.x, v0: h.ref.value };
    } else {
      if (lock && (kind === 'galaxy' || kind === 'fav' || kind === 'star')) CG.UI.toast('布局已锁定（设置菜单中可解锁）');
      S.drag = { kind: 'pan', active: true, sx: S.mouse.x, sy: S.mouse.y, px: S.pan.x, py: S.pan.y };
    }
    moveDrag();
  }

  function diskLocal(g, wm) {
    const inv = U.mInv(g.m);
    return U.mApply(inv, wm[0] - g.x, wm[1] - g.y);
  }

  function moveDrag() {
    const d = S.drag;
    const wm = mouseWorld();
    switch (d.kind) {
      case 'galaxy': {
        const g = d.g;
        const pm = W.toPlane(wm[0], wm[1]);
        const x = pm[0] - g.drag.gx, y = pm[1] - g.drag.gy;
        const r = U.len(x, y) || 1;
        const rr = W.rubber(r, K.R_MIN, K.R_MAX, 0.38);
        g.drag.x = (x / r) * rr; g.drag.y = (y / r) * rr;
        break;
      }
      case 'fav': {
        const m = d.m;
        m.drag.x = wm[0]; m.drag.y = wm[1];
        let best = null, bd = Infinity;
        for (const L of ['L1', 'L4', 'L5']) {
          const p = W.lagPoint(m.gal, L);
          const dd = U.len(p.x - wm[0], p.y - wm[1]);
          if (dd < bd) { bd = dd; best = L; }
        }
        d.nearest = best;
        break;
      }
      case 'star': {
        const m = d.m;
        const loc = diskLocal(m.gal, wm);
        const r = U.len(loc[0], loc[1]) || 1;
        const rr = W.rubber(r, K.STAR_MIN, K.STAR_MAX, 0.3);
        m.drag.x = (loc[0] / r) * rr; m.drag.y = (loc[1] / r) * rr;
        break;
      }
      case 'number': setFromTrack(d.s, d.h); break;
      case 'hue': setHue(d.s, d.h); break;
      case 'knob': {
        const s = d.s;
        W.setValue(s, d.v0 + ((S.mouse.x - d.x0) / 240) * (s.max - s.min));
        break;
      }
      case 'pan': {
        const z = S.cam.zoom;
        const lim = [480, K.GAL_R * 1.2, K.SYS_R * 0.8, 1.5][S.level];
        S.pan.x = U.clamp(d.px - (S.mouse.x - d.sx) / z, -lim, lim);
        S.pan.y = U.clamp(d.py - (S.mouse.y - d.sy) / z, -lim, lim);
        break;
      }
    }
  }

  function endDrag(cancel) {
    const d = S.drag;
    S.drag = null;
    if (!d) return;
    const T = S.T;
    if (d.kind === 'galaxy') {
      const g = d.g;
      g.dragging = false;
      const r = U.clamp(U.len(g.drag.x, g.drag.y), K.R_MIN, K.R_MAX);
      const a = Math.atan2(g.drag.y, g.drag.x);
      withContinuity(() => {
        g.orbit.r = r;
        g.orbit.ph = a - K.OMEGA * T;
        W.relaxGalaxies(g, 60);
      });
      pushUndo(d.snap);
      saveSoon();
    } else if (d.kind === 'fav') {
      const m = d.m;
      m.dragging = false;
      if (!cancel && d.nearest && d.nearest !== m.lag) {
        pushUndo(d.snap);
        withContinuity(() => { m.lag = d.nearest; });
        saveSoon();
      }
      m.drag = null;
    } else if (d.kind === 'star') {
      const m = d.m;
      m.dragging = false;
      const r = U.clamp(U.len(m.drag.x, m.drag.y), K.STAR_MIN, K.STAR_MAX);
      const a = Math.atan2(m.drag.y, m.drag.x);
      withContinuity(() => {
        m.orbit.r = r;
        m.orbit.ph = a - K.SPIN * T;
        W.relaxStars(m.gal, m, 40);
      });
      m.drag = null;
      pushUndo(d.snap);
      saveSoon();
    }
  }
})();
