// Shared math / color / noise helpers. Everything lives under window.CG.
(function () {
  'use strict';
  const CG = (window.CG = window.CG || {});
  const TAU = Math.PI * 2;

  const U = (CG.U = {
    TAU,
    clamp: (v, a, b) => (v < a ? a : v > b ? b : v),
    lerp: (a, b, t) => a + (b - a) * t,
    smooth(e0, e1, x) {
      const t = U.clamp((x - e0) / (e1 - e0), 0, 1);
      return t * t * (3 - 2 * t);
    },
    easeInOut: (t) => (t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2),
    easeOut: (t) => 1 - Math.pow(1 - t, 3),
    easeIn: (t) => t * t * t,
    easeOutBack(t) {
      const c1 = 1.70158, c3 = c1 + 1;
      return 1 + c3 * Math.pow(t - 1, 3) + c1 * Math.pow(t - 1, 2);
    },
    // wrap angle to (-PI, PI]
    wrap(a) {
      a = (a + Math.PI) % TAU;
      if (a < 0) a += TAU;
      return a - Math.PI;
    },
    // frame-rate independent exponential approach
    damp: (cur, target, lambda, dt) => cur + (target - cur) * (1 - Math.exp(-lambda * dt)),
    // approach a target at a constant rate
    approach(cur, target, rate) {
      if (cur < target) return Math.min(target, cur + rate);
      return Math.max(target, cur - rate);
    },
    len: (x, y) => Math.sqrt(x * x + y * y),

    // Critically damped spring (implicit euler, stable for any dt).
    // s = {x, y, vx, vy}; target (tx, ty); omega = stiffness (rad/s)
    spring2(s, tx, ty, omega, dt) {
      const f = 1 + 2 * dt * omega;
      const oo = omega * omega;
      const hoo = dt * oo;
      const hhoo = dt * hoo;
      const inv = 1 / (f + hhoo);
      const nx = (f * s.x + dt * s.vx + hhoo * tx) * inv;
      const nvx = (s.vx + hoo * (tx - s.x)) * inv;
      const ny = (f * s.y + dt * s.vy + hhoo * ty) * inv;
      const nvy = (s.vy + hoo * (ty - s.y)) * inv;
      s.x = nx; s.vx = nvx; s.y = ny; s.vy = nvy;
    },
    spring1(s, t, omega, dt) {
      const f = 1 + 2 * dt * omega;
      const oo = omega * omega;
      const hoo = dt * oo;
      const hhoo = dt * hoo;
      const inv = 1 / (f + hhoo);
      const nx = (f * s.x + dt * s.v + hhoo * t) * inv;
      s.v = (s.v + hoo * (t - s.x)) * inv;
      s.x = nx;
    },
    vspring: () => ({ x: 0, y: 0, vx: 0, vy: 0 }),

    // ---------- random ----------
    hashStr(str) {
      let h = 2166136261 >>> 0;
      for (let i = 0; i < str.length; i++) {
        h ^= str.charCodeAt(i);
        h = Math.imul(h, 16777619);
      }
      return h >>> 0;
    },
    rng(seed) {
      let a = seed >>> 0;
      return function () {
        a |= 0; a = (a + 0x6d2b79f5) | 0;
        let t = Math.imul(a ^ (a >>> 15), 1 | a);
        t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
      };
    },
    gauss(r) {
      let u = 0, v = 0;
      while (u === 0) u = r();
      while (v === 0) v = r();
      return Math.sqrt(-2 * Math.log(u)) * Math.cos(TAU * v);
    },

    // ---------- color ----------
    hex(h) {
      h = h.replace('#', '');
      if (h.length === 3) h = h.split('').map((c) => c + c).join('');
      const n = parseInt(h, 16);
      return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
    },
    toHex(c) {
      return '#' + c.map((v) => Math.round(U.clamp(v, 0, 255)).toString(16).padStart(2, '0')).join('');
    },
    rgba(c, a) {
      return `rgba(${c[0] | 0},${c[1] | 0},${c[2] | 0},${a == null ? 1 : U.clamp(a, 0, 1).toFixed(3)})`;
    },
    mix(c1, c2, t) {
      return [U.lerp(c1[0], c2[0], t), U.lerp(c1[1], c2[1], t), U.lerp(c1[2], c2[2], t)];
    },
    // h in degrees [0,360), s, v in [0,1]; rgb in [0,255]
    hsv2rgb(h, s, v) {
      h = ((h % 360) + 360) % 360 / 60;
      const i = Math.floor(h), f = h - i;
      const p = v * (1 - s), q = v * (1 - s * f), t = v * (1 - s * (1 - f));
      const m = [[v, t, p], [q, v, p], [p, v, t], [p, q, v], [t, p, v], [v, p, q]][i % 6];
      return m.map((x) => x * 255);
    },
    rgb2hsv(c) {
      const r = c[0] / 255, g = c[1] / 255, b = c[2] / 255;
      const max = Math.max(r, g, b), min = Math.min(r, g, b), d = max - min;
      let h = 0;
      if (d > 1e-6) {
        if (max === r) h = ((g - b) / d) % 6;
        else if (max === g) h = (b - r) / d + 2;
        else h = (r - g) / d + 4;
        h *= 60;
        if (h < 0) h += 360;
      }
      return [h, max > 0 ? d / max : 0, max];
    },

    // ---------- value noise ----------
    makeNoise(seed) {
      const r = U.rng(seed);
      const P = new Uint8Array(512);
      const V = new Float32Array(256);
      for (let i = 0; i < 256; i++) { P[i] = i; V[i] = r(); }
      for (let i = 255; i > 0; i--) {
        const j = (r() * (i + 1)) | 0;
        const t = P[i]; P[i] = P[j]; P[j] = t;
      }
      for (let i = 0; i < 256; i++) P[i + 256] = P[i];
      const fade = (t) => t * t * (3 - 2 * t);
      function n2(x, y) {
        const xi = Math.floor(x), yi = Math.floor(y);
        const xf = x - xi, yf = y - yi;
        const X = xi & 255, Y = yi & 255;
        const a = V[P[P[X] + Y]], b = V[P[P[X + 1] + Y]];
        const c = V[P[P[X] + Y + 1]], d = V[P[P[X + 1] + Y + 1]];
        const u = fade(xf), v = fade(yf);
        return U.lerp(U.lerp(a, b, u), U.lerp(c, d, u), v);
      }
      function fbm(x, y, oct) {
        let s = 0, a = 0.5, f = 1, norm = 0;
        for (let i = 0; i < oct; i++) {
          s += a * n2(x * f, y * f);
          norm += a; a *= 0.5; f *= 2.03;
        }
        return s / norm;
      }
      return { n2, fbm };
    },

    // 2x2 matrix helpers: m = [m00, m01, m10, m11]
    mMul(a, b) {
      return [
        a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3],
        a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3],
      ];
    },
    mRot(a) {
      const c = Math.cos(a), s = Math.sin(a);
      return [c, -s, s, c];
    },
    mScale: (sx, sy) => [sx, 0, 0, sy],
    // scale along an axis at angle `a`
    mAxisScale(a, sAlong, sPerp) {
      return U.mMul(U.mMul(U.mRot(a), [sAlong, 0, 0, sPerp]), U.mRot(-a));
    },
    mInv(m) {
      const d = m[0] * m[3] - m[1] * m[2] || 1e-9;
      return [m[3] / d, -m[1] / d, -m[2] / d, m[0] / d];
    },
    mApply: (m, x, y) => [m[0] * x + m[1] * y, m[2] * x + m[3] * y],
  });
})();
