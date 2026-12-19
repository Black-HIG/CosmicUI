// Pre-rendered sprites: galaxies, starfield tiles, nebula, glows.
// Everything expensive is rendered once and then just transformed per frame.
(function () {
  'use strict';
  const CG = window.CG;
  const U = CG.U;
  const TAU = U.TAU;

  const cache = new Map();

  function canvas(w, h) {
    const c = document.createElement('canvas');
    c.width = w; c.height = h || w;
    return c;
  }

  // soft radial dot, tinted
  function glow(rgb, size) {
    size = size || 64;
    const key = 'glow' + rgb.join(',') + ':' + size;
    if (cache.has(key)) return cache.get(key);
    const c = canvas(size);
    const g = c.getContext('2d');
    const h = size / 2;
    const grd = g.createRadialGradient(h, h, 0, h, h, h);
    grd.addColorStop(0, U.rgba(rgb, 1));
    grd.addColorStop(0.18, U.rgba(rgb, 0.55));
    grd.addColorStop(0.45, U.rgba(rgb, 0.14));
    grd.addColorStop(1, U.rgba(rgb, 0));
    g.fillStyle = grd;
    g.fillRect(0, 0, size, size);
    cache.set(key, c);
    return c;
  }

  const QUALITY = {
    low: { size: 512, n: 900 },
    medium: { size: 768, n: 1800 },
    high: { size: 1024, n: 3200 },
    ultra: { size: 2048, n: 6500 },
  };

  function armAngle(cat, k, r, R) {
    const A = cat.arms;
    if (cat.form === 'barred') {
      const r0 = 0.3 * R;
      return k * Math.PI + cat.wind * Math.log(Math.max(r, r0) / r0);
    }
    return (k * TAU) / A + cat.wind * Math.log(r / (0.06 * R));
  }

  function galaxyReal(cat, q) {
    const S = q.size, k = S / 1024, R = S * 0.46, cx = S / 2;
    const c = canvas(S);
    const g = c.getContext('2d');
    const r = U.rng(U.hashStr(cat.id + 'real'));
    const col = cat.rgb;
    const blueWhite = [185, 210, 255], warm = [255, 226, 190], pink = [255, 110, 165];
    const tint = U.mix(col, [255, 255, 255], 0.35);
    const dots = {
      bw: glow(blueWhite, 32), warm: glow(warm, 32), cat: glow(tint, 32), pink: glow(pink, 32),
    };
    const elliptical = cat.form === 'elliptical';
    const lenticular = cat.form === 'lenticular';

    g.globalCompositeOperation = 'lighter';
    // diffuse disk light
    const diff = g.createRadialGradient(cx, cx, 0, cx, cx, R);
    diff.addColorStop(0, U.rgba(warm, elliptical ? 0.4 : 0.3));
    diff.addColorStop(elliptical ? 0.25 : 0.12, U.rgba(U.mix(warm, col, 0.4), elliptical ? 0.32 : 0.22));
    diff.addColorStop(0.5, U.rgba(col, elliptical ? 0.1 : 0.07));
    diff.addColorStop(1, U.rgba(col, 0));
    g.fillStyle = diff;
    g.beginPath(); g.arc(cx, cx, R, 0, TAU); g.fill();

    const put = (img, x, y, s, a) => {
      g.globalAlpha = a;
      g.drawImage(img, cx + x - s / 2, cx + y - s / 2, s, s);
    };

    const N = q.n;
    if (elliptical || lenticular) {
      for (let i = 0; i < N; i++) {
        const rr = Math.abs(U.gauss(r)) * R * (lenticular ? 0.32 : 0.36);
        if (rr > R) continue;
        const a = r() * TAU;
        const x = Math.cos(a) * rr, y = Math.sin(a) * rr * (lenticular ? 0.85 : 1);
        const pick = r();
        put(pick < 0.6 ? dots.warm : pick < 0.85 ? dots.cat : dots.bw, x, y, (3 + r() * 6) * k, 0.12 + r() * 0.45);
      }
    }
    if (!elliptical) {
      const A = cat.arms;
      const armN = lenticular ? N * 0.35 : N * 0.68;
      for (let i = 0; i < armN; i++) {
        const ak = i % A;
        const t = Math.pow(r(), 0.85);
        let rr = R * (0.07 + 0.9 * t);
        let a = armAngle(cat, ak, rr, R) + U.gauss(r) * 0.26 * (1.15 - t * 0.6);
        rr *= 1 + U.gauss(r) * 0.05;
        if (rr > R) continue;
        const x = Math.cos(a) * rr, y = Math.sin(a) * rr;
        const pick = r();
        const img = pick < 0.45 ? dots.bw : pick < 0.8 ? dots.cat : dots.warm;
        put(img, x, y, (3 + r() * 7) * k, (0.18 + r() * 0.55) * (1.1 - t * 0.5));
      }
      // broad soft glow along the arms: keeps the spiral readable when the galaxy is small
      for (let ak = 0; ak < A; ak++) {
        for (const [w, al] of [[0.16, 0.05], [0.08, 0.07], [0.035, 0.08]]) {
          g.globalAlpha = al * (lenticular ? 0.5 : 1);
          g.strokeStyle = U.rgba(U.mix(tint, [190, 210, 255], 0.3), 1);
          g.lineWidth = R * w;
          g.lineCap = 'round';
          g.beginPath();
          for (let i = 0; i <= 60; i++) {
            const t = i / 60;
            const rr = R * (0.1 + 0.82 * t);
            const a = armAngle(cat, ak, rr, R);
            const x = cx + Math.cos(a) * rr, y = cx + Math.sin(a) * rr;
            if (i === 0) g.moveTo(x, y); else g.lineTo(x, y);
          }
          g.stroke();
        }
      }
      // HII regions
      for (let i = 0; i < N * 0.025; i++) {
        const ak = i % A;
        const t = 0.25 + r() * 0.7;
        const rr = R * (0.07 + 0.9 * t);
        const a = armAngle(cat, ak, rr, R) + U.gauss(r) * 0.12;
        put(dots.pink, Math.cos(a) * rr, Math.sin(a) * rr, (6 + r() * 10) * k, 0.3 + r() * 0.35);
      }
      // background disk population
      for (let i = 0; i < N * 0.3; i++) {
        const rr = Math.min(R, -Math.log(1 - r() * 0.98) * R * 0.28);
        const a = r() * TAU;
        put(r() < 0.5 ? dots.warm : dots.cat, Math.cos(a) * rr, Math.sin(a) * rr, (2.5 + r() * 4) * k, 0.12 + r() * 0.3);
      }
      if (cat.form === 'barred') {
        for (let i = 0; i < N * 0.12; i++) {
          const x = (r() * 2 - 1) * R * 0.3;
          const y = U.gauss(r) * R * 0.035;
          put(dots.warm, x, y, (3 + r() * 6) * k, 0.2 + r() * 0.4);
        }
      }
      // dust lanes along inner edge of arms
      g.globalCompositeOperation = 'source-over';
      for (let i = 0; i < N * 0.22; i++) {
        const ak = i % A;
        const t = 0.12 + r() * 0.75;
        const rr = R * (0.07 + 0.9 * t);
        const a = armAngle(cat, ak, rr, R) - 0.2 + U.gauss(r) * 0.06;
        g.globalAlpha = 0.05 + r() * 0.07;
        g.fillStyle = 'rgb(10,5,12)';
        const s = (5 + r() * 9) * k;
        g.beginPath(); g.arc(cx + Math.cos(a) * rr, cx + Math.sin(a) * rr, s, 0, TAU); g.fill();
      }
      g.globalCompositeOperation = 'lighter';
    }
    // bright core
    g.globalAlpha = 1;
    const core = g.createRadialGradient(cx, cx, 0, cx, cx, R * (elliptical ? 0.3 : 0.2));
    core.addColorStop(0, 'rgba(255,248,235,0.95)');
    core.addColorStop(0.25, U.rgba(warm, 0.55));
    core.addColorStop(1, U.rgba(warm, 0));
    g.fillStyle = core;
    g.beginPath(); g.arc(cx, cx, R * 0.3, 0, TAU); g.fill();
    g.globalAlpha = 1;
    g.globalCompositeOperation = 'source-over';
    return { canvas: c, R };
  }

  function galaxyHolo(cat, q) {
    const S = q.size, k = S / 1024, R = S * 0.46, cx = S / 2;
    const c = canvas(S);
    const g = c.getContext('2d');
    const r = U.rng(U.hashStr(cat.id + 'holo'));
    const col = cat.rgb;
    g.globalCompositeOperation = 'lighter';
    g.translate(cx, cx);

    // soft base so it reads as a body
    const base = g.createRadialGradient(0, 0, 0, 0, 0, R);
    base.addColorStop(0, U.rgba(col, 0.22));
    base.addColorStop(0.5, U.rgba(col, 0.05));
    base.addColorStop(1, U.rgba(col, 0));
    g.fillStyle = base;
    g.beginPath(); g.arc(0, 0, R, 0, TAU); g.fill();

    // boundary + ticks
    g.strokeStyle = U.rgba(col, 0.55);
    g.lineWidth = 2 * k;
    g.beginPath(); g.arc(0, 0, R, 0, TAU); g.stroke();
    g.strokeStyle = U.rgba(col, 0.18);
    g.setLineDash([6 * k, 10 * k]);
    g.beginPath(); g.arc(0, 0, R * 0.62, 0, TAU); g.stroke();
    g.beginPath(); g.arc(0, 0, R * 0.3, 0, TAU); g.stroke();
    g.setLineDash([]);
    g.strokeStyle = U.rgba(col, 0.5);
    for (let i = 0; i < 72; i++) {
      const a = (i / 72) * TAU;
      const l = i % 6 === 0 ? 16 : 7;
      g.beginPath();
      g.moveTo(Math.cos(a) * R, Math.sin(a) * R);
      g.lineTo(Math.cos(a) * (R - l * k), Math.sin(a) * (R - l * k));
      g.stroke();
    }

    const elliptical = cat.form === 'elliptical';
    if (!elliptical) {
      // arms as polylines
      for (let ak = 0; ak < cat.arms; ak++) {
        for (let pass = 0; pass < 3; pass++) {
          const off = (pass - 1) * 0.07;
          g.strokeStyle = U.rgba(U.mix(col, [255, 255, 255], pass === 1 ? 0.3 : 0), pass === 1 ? 0.75 : 0.22);
          g.lineWidth = (pass === 1 ? 2.6 : 1.2) * k;
          g.beginPath();
          for (let i = 0; i <= 80; i++) {
            const t = i / 80;
            const rr = R * (0.08 + 0.86 * t);
            const a = armAngle(cat, ak, rr, R) + off;
            const x = Math.cos(a) * rr, y = Math.sin(a) * rr;
            if (i === 0) g.moveTo(x, y); else g.lineTo(x, y);
          }
          g.stroke();
        }
      }
      if (cat.form === 'barred') {
        g.strokeStyle = U.rgba(col, 0.7);
        g.lineWidth = 2.6 * k;
        g.beginPath(); g.moveTo(-R * 0.3, 0); g.lineTo(R * 0.3, 0); g.stroke();
      }
    } else {
      for (let i = 1; i <= 4; i++) {
        g.strokeStyle = U.rgba(col, 0.5 - i * 0.08);
        g.lineWidth = 1.6 * k;
        g.beginPath(); g.ellipse(0, 0, R * 0.2 * i, R * 0.17 * i, 0.3, 0, TAU); g.stroke();
      }
    }
    // particles: crisp squares
    const n = q.n * 0.35;
    for (let i = 0; i < n; i++) {
      let x, y;
      if (elliptical) {
        const rr = Math.abs(U.gauss(r)) * R * 0.35, a = r() * TAU;
        x = Math.cos(a) * rr; y = Math.sin(a) * rr;
      } else {
        const ak = i % cat.arms, t = Math.pow(r(), 0.9);
        const rr = R * (0.08 + 0.88 * t);
        const a = armAngle(cat, ak, rr, R) + U.gauss(r) * 0.2;
        x = Math.cos(a) * rr; y = Math.sin(a) * rr;
      }
      if (x * x + y * y > R * R) continue;
      g.fillStyle = U.rgba(U.mix(col, [255, 255, 255], r() * 0.6), 0.25 + r() * 0.55);
      const s = (1.4 + r() * 2.2) * k;
      g.fillRect(x - s / 2, y - s / 2, s, s);
    }
    // core crosshair
    g.strokeStyle = U.rgba([255, 255, 255], 0.75);
    g.lineWidth = 2 * k;
    g.beginPath(); g.arc(0, 0, 12 * k, 0, TAU); g.stroke();
    g.beginPath();
    g.moveTo(-28 * k, 0); g.lineTo(-17 * k, 0); g.moveTo(28 * k, 0); g.lineTo(17 * k, 0);
    g.moveTo(0, -28 * k); g.lineTo(0, -17 * k); g.moveTo(0, 28 * k); g.lineTo(0, 17 * k);
    g.stroke();
    g.fillStyle = 'rgba(255,255,255,0.9)';
    g.beginPath(); g.arc(0, 0, 4 * k, 0, TAU); g.fill();
    return { canvas: c, R };
  }

  function galaxy(cat, style, quality) {
    const key = 'gal:' + cat.id + ':' + style + ':' + quality;
    if (cache.has(key)) return cache.get(key);
    const q = QUALITY[quality];
    const s = style === 'real' ? galaxyReal(cat, q) : galaxyHolo(cat, q);
    cache.set(key, s);
    return s;
  }

  function starTiles(style, quality) {
    const key = 'tiles:' + style + ':' + quality;
    if (cache.has(key)) return cache.get(key);
    const S = 1024;
    const r = U.rng(4242 + (style === 'real' ? 1 : 2));
    const mult = { low: 0.5, medium: 0.75, high: 1, ultra: 1.3 }[quality];
    const defs = style === 'real'
      ? [{ n: 900, s: [0.5, 1.1], a: [0.2, 0.7] }, { n: 260, s: [0.9, 1.7], a: [0.35, 0.85] }, { n: 55, s: [1.4, 2.4], a: [0.6, 1], glow: true }]
      : [{ n: 420, s: [0.7, 1.2], a: [0.12, 0.4] }, { n: 120, s: [1, 1.6], a: [0.25, 0.55] }, { n: 30, s: [1.4, 2.2], a: [0.4, 0.8] }];
    const tiles = defs.map((d) => {
      const c = canvas(S);
      const g = c.getContext('2d');
      const n = Math.round(d.n * mult);
      for (let i = 0; i < n; i++) {
        const x = r() * S, y = r() * S;
        const s = U.lerp(d.s[0], d.s[1], r());
        const a = U.lerp(d.a[0], d.a[1], r());
        const tint = style === 'real'
          ? U.mix([255, 255, 255], r() < 0.5 ? [170, 195, 255] : [255, 210, 170], r() * 0.6)
          : U.mix([170, 230, 255], [255, 255, 255], r());
        if (d.glow && style === 'real') {
          const gl = glow(tint, 32);
          g.globalAlpha = a * 0.6;
          // draw wrapped so tiling is seamless
          for (const ox of [0, -S, S]) for (const oy of [0, -S, S]) {
            if (Math.abs(x + ox - S / 2) < S / 2 + 12 && Math.abs(y + oy - S / 2) < S / 2 + 12) g.drawImage(gl, x + ox - s * 5, y + oy - s * 5, s * 10, s * 10);
          }
        }
        g.globalAlpha = a;
        g.fillStyle = U.rgba(tint, 1);
        g.beginPath(); g.arc(x, y, s * 0.5, 0, TAU); g.fill();
      }
      if (style === 'real' && d.glow) {
        // distant galaxies: tiny tilted smudges
        for (let i = 0; i < 26 * mult; i++) {
          const x = 30 + r() * (S - 60), y = 30 + r() * (S - 60);
          const len = 4 + r() * 9, tilt = 0.2 + r() * 0.6, ang = r() * Math.PI;
          const tint = r() < 0.5 ? [255, 225, 190] : [190, 210, 255];
          g.save();
          g.translate(x, y); g.rotate(ang); g.scale(1, tilt);
          const gr = g.createRadialGradient(0, 0, 0, 0, 0, len);
          gr.addColorStop(0, U.rgba(tint, 0.55));
          gr.addColorStop(0.3, U.rgba(tint, 0.18));
          gr.addColorStop(1, U.rgba(tint, 0));
          g.globalAlpha = 0.5 + r() * 0.5;
          g.fillStyle = gr;
          g.beginPath(); g.arc(0, 0, len, 0, TAU); g.fill();
          g.restore();
        }
      }
      g.globalAlpha = 1;
      return c;
    });
    cache.set(key, tiles);
    return tiles;
  }

  function nebula() {
    const key = 'nebula';
    if (cache.has(key)) return cache.get(key);
    const S = 320;
    const c = canvas(S);
    const g = c.getContext('2d');
    const img = g.createImageData(S, S);
    const nz = U.makeNoise(777);
    const c1 = [16, 26, 60], c2 = [52, 24, 70], c3 = [12, 52, 66], c4 = [90, 44, 36];
    for (let y = 0; y < S; y++) {
      for (let x = 0; x < S; x++) {
        const u = x / S * 3.2, v = y / S * 3.2;
        const wx = nz.fbm(u + 3.1, v + 1.7, 4), wy = nz.fbm(u - 5.2, v + 8.3, 4);
        const f = nz.fbm(u + wx * 1.8, v + wy * 1.8, 5);
        const f2 = nz.fbm(u * 1.7 + 11, v * 1.7 - 4, 4);
        let a = U.smooth(0.42, 0.78, f);
        let col = U.mix(c1, c2, U.smooth(0.3, 0.7, f2));
        col = U.mix(col, c3, U.smooth(0.55, 0.8, wx));
        col = U.mix(col, c4, U.smooth(0.62, 0.85, wy) * 0.6);
        // soft vignette so the texture edges never show
        const ex = Math.min(x, S - x) / (S * 0.18), ey = Math.min(y, S - y) / (S * 0.18);
        a *= U.clamp(Math.min(ex, ey), 0, 1);
        const i = (y * S + x) * 4;
        img.data[i] = col[0]; img.data[i + 1] = col[1]; img.data[i + 2] = col[2];
        img.data[i + 3] = a * 120;
      }
    }
    g.putImageData(img, 0, 0);
    cache.set(key, c);
    return c;
  }

  function clear(prefix) {
    for (const k of [...cache.keys()]) if (k.startsWith(prefix)) cache.delete(k);
  }

  // ---------------------------------------------------------------------------
  // GPU galaxy particles (real style, medium+ quality). Units: galaxy radius = 1.
  // Layout per particle (9 floats): x, y, z, r, g, b, size, wobbleAmp, phase.
  // Stars are drawn additively; dust (appended after the stars) is drawn with
  // reverse-subtract blending so dust lanes really absorb starlight.
  const GPU_N = { medium: 14000, high: 40000, ultra: 100000 };
  function galaxyParticles(cat, quality) {
    const key = 'gpu:' + cat.id + ':' + quality;
    if (cache.has(key)) return cache.get(key);
    const N = GPU_N[quality];
    const r = U.rng(U.hashStr(cat.id + 'gpu'));
    const stars = [], dust = [];
    const col = cat.rgb.map((v) => v / 255);
    const tint = col.map((v) => v * 0.8 + 0.2);
    const blueWhite = [0.72, 0.82, 1.0], warm = [1.0, 0.86, 0.7], pink = [1.0, 0.42, 0.62];
    // keep total light roughly constant across quality levels (denser = smoother, not brighter)
    const norm = Math.pow(40000 / N, 0.8) * 0.5;
    const elliptical = cat.form === 'elliptical', lenticular = cat.form === 'lenticular';
    const push = (arr, x, y, z, c, b, size, wob) => {
      arr.push(x, y, z, c[0] * b, c[1] * b, c[2] * b, size, wob, r() * TAU);
    };
    const pickStar = () => {
      const p = r();
      return p < 0.28 ? blueWhite : p < 0.8 ? tint : warm;
    };
    const A = cat.arms;
    const nArm = elliptical ? 0 : Math.round(N * (lenticular ? 0.3 : 0.6));
    for (let i = 0; i < nArm; i++) {
      const ak = i % A;
      const t = Math.pow(r(), 0.85);
      let rr = 0.07 + 0.9 * t;
      const a = armAngle(cat, ak, rr, 1) + U.gauss(r) * 0.26 * (1.15 - t * 0.6);
      rr *= 1 + U.gauss(r) * 0.05;
      if (rr > 1) continue;
      const z = U.gauss(r) * 0.03 * (1 - 0.5 * t);
      push(stars, Math.cos(a) * rr, Math.sin(a) * rr, z, pickStar(), (0.35 + r() * 1.1) * (1.15 - 0.5 * t) * norm, 0.004 + r() * 0.009, r() * 0.025);
    }
    // disk population
    const nDisk = Math.round(N * (elliptical ? 0.25 : 0.24));
    for (let i = 0; i < nDisk; i++) {
      const rr = Math.min(1, -Math.log(1 - r() * 0.98) * 0.28);
      const a = r() * TAU;
      push(stars, Math.cos(a) * rr, Math.sin(a) * rr, U.gauss(r) * 0.045, r() < 0.6 ? warm : tint, (0.2 + r() * 0.5) * norm, 0.004 + r() * 0.006, r() * 0.02);
    }
    // bulge / spheroid (dominant for ellipticals)
    const nBulge = Math.round(N * (elliptical ? 0.75 : lenticular ? 0.5 : 0.14));
    const bs = elliptical ? 0.32 : lenticular ? 0.24 : 0.11;
    for (let i = 0; i < nBulge; i++) {
      const x = U.gauss(r) * bs, y = U.gauss(r) * bs * (lenticular ? 0.85 : 1), z = U.gauss(r) * bs * (lenticular ? 0.35 : 0.8);
      if (x * x + y * y > 1) continue;
      push(stars, x, y, z, r() < 0.6 ? warm : tint, (0.3 + r() * 0.7) * norm * (elliptical ? 0.3 : lenticular ? 0.45 : 0.7), 0.004 + r() * 0.007, r() * 0.01);
    }
    if (cat.form === 'barred') {
      for (let i = 0; i < N * 0.08; i++) {
        push(stars, (r() * 2 - 1) * 0.3, U.gauss(r) * 0.035, U.gauss(r) * 0.03, warm, (0.4 + r() * 0.6) * norm, 0.005 + r() * 0.006, 0);
      }
    }
    if (!elliptical) {
      // HII regions: few, larger, pink
      for (let i = 0; i < Math.max(20, N * 0.004); i++) {
        const ak = i % A, t = 0.25 + r() * 0.7, rr = 0.07 + 0.9 * t;
        const a = armAngle(cat, ak, rr, 1) + U.gauss(r) * 0.12;
        push(stars, Math.cos(a) * rr, Math.sin(a) * rr, U.gauss(r) * 0.01, pink, (0.8 + r() * 0.9), 0.015 + r() * 0.02, 0.01);
      }
      // dust lanes along the inner edge of the arms (absorbing)
      for (let i = 0; i < N * 0.16; i++) {
        const ak = i % A, t = 0.12 + r() * 0.75, rr = 0.07 + 0.9 * t;
        const a = armAngle(cat, ak, rr, 1) - 0.2 + U.gauss(r) * 0.06;
        const k = (0.04 + r() * 0.06) * norm;
        push(dust, Math.cos(a) * rr, Math.sin(a) * rr, U.gauss(r) * 0.012, [1, 0.92, 0.85], k, 0.02 + r() * 0.03, 0.02);
      }
    }
    // core glow: a few big soft warm points
    for (let i = 0; i < 6; i++) push(stars, U.gauss(r) * 0.01, U.gauss(r) * 0.01, 0, [1, 0.93, 0.82], (elliptical ? 0.4 : 0.6) + i * 0.08, (elliptical ? 0.22 : 0.12) + i * 0.02, 0);
    const data = new Float32Array(stars.length + dust.length);
    data.set(stars, 0);
    data.set(dust, stars.length);
    const res = { data, starCount: stars.length / 9, dustCount: dust.length / 9 };
    cache.set(key, res);
    return res;
  }

  CG.Sprites = { glow, galaxy, starTiles, nebula, clear, QUALITY, armAngle, galaxyParticles, GPU_N };
})();
