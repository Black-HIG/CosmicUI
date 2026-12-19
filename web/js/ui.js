// DOM overlay: breadcrumb, settings menu, module side panel, toasts.
(function () {
  'use strict';
  const CG = window.CG;
  const U = CG.U;
  const S = () => CG.S;

  const $ = (sel) => document.querySelector(sel);
  function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  }

  const UI = (CG.UI = {});
  let rows = new Map();
  let panelMod = null;
  let headUpdate = null;
  let fpsAcc = 0, fpsN = 0, fpsShown = 0;
  let toastTimer = 0;
  let lastFocusSet = null;

  // --------------------------------------------------------------- init
  UI.init = function () {
    buildMenu();
    $('#closed-hint').addEventListener('click', () => CG.App.toggleOpen());
    UI.prefsChanged();
    UI.levelChanged();
  };

  UI.frame = function (dt) {
    const s = S();
    fpsAcc += dt; fpsN++;
    if (fpsAcc > 0.5) { fpsShown = fpsN / fpsAcc; fpsAcc = 0; fpsN = 0; }
    const fps = $('#fps');
    fps.style.display = s.prefs.fps ? 'block' : 'none';
    if (s.prefs.fps) {
      const P = s.perf || {};
      const f = (k) => (P[k] ? P[k].avg.toFixed(1) : '-');
      const spike = P.dt ? P.dt.max.toFixed(0) : '-';
      const G = (CG.Post && CG.Post.gpu) || {};
      const gk = ['upload', 'galaxies', 'main', 'bloom', 'final'].filter((k) => G[k] != null);
      const gsum = gk.reduce((a, k) => a + G[k], 0);
      const gtxt = gk.length ? ` · GPU ${gsum.toFixed(1)}ms (` + gk.map((k) => `${k} ${G[k].toFixed(1)}`).join(' / ') + ')' : '';
      fps.textContent = `${fpsShown.toFixed(0)} FPS · ${s.prefs.quality.toUpperCase()} · CPU ${f('frame')}ms${gtxt} · worst ${spike}ms`;
    }
    document.body.classList.toggle('closed', !s.open && s.openAmt < 0.05);
    document.body.classList.toggle('real', s.hudReal);
    document.body.classList.toggle('holo', !s.hudReal);
    document.body.classList.toggle('gui-hidden', s.openAmt < 0.6);
    if (s.focusSet !== lastFocusSet) {
      lastFocusSet = s.focusSet;
      for (const [st, r] of rows) r.el.classList.toggle('focused', st === s.focusSet);
      if (s.focusSet && rows.get(s.focusSet)) rows.get(s.focusSet).el.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    }
  };

  // ---------------------------------------------------------- breadcrumb
  function crumbs() {
    const s = S();
    const c = $('#crumbs');
    c.innerHTML = '';
    const parts = [{ t: 'UNIVERSE', lv: 0 }];
    if (s.level >= 1 && s.focusGal) parts.push({ t: s.focusGal.cat.name.toUpperCase(), lv: 1, color: s.focusGal.cat.color });
    if (s.level >= 2 && s.sysMod) parts.push({ t: s.sysMod.mod.name, lv: 2 });
    if (s.level >= 3 && s.focusSet) parts.push({ t: s.focusSet.name, lv: 3 });
    parts.forEach((p, i) => {
      if (i) c.append(el('span', 'sep', '›'));
      const b = el('button', 'crumb' + (i === parts.length - 1 ? ' cur' : ''), p.t);
      if (p.color) b.style.setProperty('--c', p.color);
      b.addEventListener('click', () => CG.App.goLevel(p.lv));
      c.append(b);
    });
    if (s.query) {
      const q = el('span', 'search-chip', '⌕ ' + s.query);
      c.append(q);
    }
  }

  UI.levelChanged = function () {
    if (!(CG.DBG && CG.DBG.noCrumbs)) crumbs();
    const s = S();
    const panel = $('#panel');
    if (s.level >= 2 && s.sysMod) {
      if (panelMod !== s.sysMod) buildPanel(s.sysMod);
      panel.classList.add('open');
    } else {
      panel.classList.remove('open');
    }
  };

  // --------------------------------------------------------------- menu
  function buildMenu() {
    const menu = $('#menu');
    const btn = $('#menu-btn');
    btn.addEventListener('click', (e) => { e.stopPropagation(); menu.classList.toggle('open'); });
    document.addEventListener('mousedown', (e) => {
      if (!menu.contains(e.target) && e.target !== btn) menu.classList.remove('open');
    });
    const body = $('#menu-body');
    const seg = (key, label, opts) => {
      const wrap = el('div', 'm-row');
      wrap.append(el('div', 'm-label', label));
      const g = el('div', 'seg');
      for (const [v, t] of opts) {
        const b = el('button', '', t);
        b.dataset.key = key; b.dataset.val = v;
        b.addEventListener('click', () => CG.App.setPref(key, v));
        g.append(b);
      }
      wrap.append(g);
      body.append(wrap);
    };
    const tog = (key, label) => {
      const wrap = el('label', 'm-row m-toggle');
      const b = el('button', 'sw');
      b.dataset.key = key;
      b.addEventListener('click', () => CG.App.setPref(key, !S().prefs[key]));
      wrap.append(el('div', 'm-label', label), b);
      body.append(wrap);
    };
    seg('style', '风格', [['holo', '全息星图'], ['real', '写实天文']]);
    seg('quality', '画质', [['low', '低'], ['medium', '中'], ['high', '高'], ['ultra', '极高']]);
    seg('motion', '动态效果', [['full', '完整'], ['reduced', '减弱'], ['minimal', '最小']]);
    tog('lock', '布局锁定');
    tog('fps', '显示帧率');
    const acts = el('div', 'm-actions');
    const act = (t, fn) => { const b = el('button', 'm-act', t); b.addEventListener('click', fn); acts.append(b); };
    act('撤销布局 (Ctrl+Z)', () => CG.App.undo());
    act('恢复默认布局', () => CG.App.resetLayout());
    act('清除本地存档', () => { CG.World.clearSave(); location.search = '?fresh'; });
    body.append(acts);
    const legend = el('div', 'legend');
    legend.innerHTML = `
      <div class="lg-title">图例</div>
      <div><b>星系</b> 分类 · <b>恒星</b> 模块 · <b>行星</b> 设置 · <b>卫星</b> 子设置</div>
      <div><i class="lg b"></i>布尔：昼面 = 开，夜面 = 关</div>
      <div><i class="lg n"></i>数值：行星在轨道弧上的位置 = 值</div>
      <div><i class="lg e"></i>枚举：行星外环分段，亮段 = 当前</div>
      <div><i class="lg c"></i>颜色：行星地表色 = 值</div>
      <div><i class="lg k"></i>按键：行星环上刻着键名</div>
      <div><i class="lg d"></i>尘埃：父开关关闭时，子设置尚未成形</div>
      <div><i class="lg f"></i>收藏：停在拉格朗日点 L1 / L4 / L5</div>`;
    body.append(legend);
    const keys = el('div', 'legend');
    keys.innerHTML = `
      <div class="lg-title">操作</div>
      <div><b>左键</b> 开关 / 操作 · <b>右键</b> 进入 · <b>中键</b> 收藏</div>
      <div><b>右键空白 / Esc / 侧键 / 点黑洞</b> 返回</div>
      <div><b>直接打字</b> 搜索 · <b>Enter</b> 开关首个结果</div>
      <div><b>拖动</b> 星系 / 恒星 / 收藏 · <b>Ctrl+Z</b> 撤销</div>
      <div><b>Right Shift</b> 打开 / 关闭</div>`;
    body.append(keys);
  }

  UI.prefsChanged = function () {
    const p = S().prefs;
    document.querySelectorAll('#menu-body .seg button').forEach((b) => {
      b.classList.toggle('on', p[b.dataset.key] === b.dataset.val);
    });
    document.querySelectorAll('#menu-body .sw').forEach((b) => b.classList.toggle('on', !!p[b.dataset.key]));
  };

  // -------------------------------------------------------------- panel
  function buildPanel(m) {
    panelMod = m;
    openPicker = null;
    rows = new Map();
    lastFocusSet = undefined;
    const panel = $('#panel');
    panel.innerHTML = '';
    panel.style.setProperty('--cat', m.gal.cat.color);

    const head = el('div', 'p-head');
    head.append(el('div', 'p-cat', m.gal.cat.name.toUpperCase()));
    const title = el('div', 'p-title', m.mod.name);
    head.append(title);
    head.append(el('div', 'p-desc', m.mod.desc));
    const bar = el('div', 'p-bar');
    const onBtn = el('button', 'p-on');
    onBtn.addEventListener('click', () => CG.World.toggle(m));
    const favBtn = el('button', 'p-fav');
    favBtn.addEventListener('click', () => {
      CG.World.setFav(m, !m.mod.fav);
      UI.toast(m.mod.fav ? `★ 已收藏：返回宇宙后会停在 ${m.gal.cat.name} 的拉格朗日点` : '已取消收藏');
    });
    bar.append(onBtn, favBtn);
    head.append(bar);
    panel.append(head);
    headUpdate = () => {
      onBtn.classList.toggle('on', m.mod.enabled);
      onBtn.textContent = m.mod.enabled ? '● 已启用' : '○ 已停用';
      favBtn.classList.toggle('on', m.mod.fav);
      favBtn.textContent = m.mod.fav ? '★ 已收藏' : '☆ 收藏';
    };
    headUpdate();

    const list = el('div', 'p-list');
    for (const s of m.mod.settings) addRow(list, s, 0, null);
    panel.append(list);
  }

  function addRow(container, s, depth, parent) {
    const r = el('div', 'row t-' + s.type);
    r.style.setProperty('--d', depth);
    const name = el('div', 'name', s.name);
    name.title = '在星图中聚焦';
    name.addEventListener('click', () => CG.App.focusSetting(s));
    const ctl = el('div', 'ctl');
    let update = () => {};
    const W = CG.World;
    switch (s.type) {
      case 'bool': {
        const b = el('button', 'sw');
        b.addEventListener('click', () => W.setValue(s, !s.value));
        ctl.append(b);
        update = () => b.classList.toggle('on', s.value);
        break;
      }
      case 'number': {
        r.classList.add('two-line');
        const range = el('input');
        range.type = 'range'; range.min = s.min; range.max = s.max; range.step = s.step;
        const num = el('input', 'num');
        num.type = 'number'; num.min = s.min; num.max = s.max; num.step = s.step;
        range.addEventListener('input', () => W.setValue(s, +range.value));
        num.addEventListener('change', () => W.setValue(s, +num.value));
        const unit = el('span', 'unit', s.unit);
        ctl.append(num, unit);
        r.rangeEl = range;
        update = () => {
          range.value = s.value;
          range.style.setProperty('--f', ((s.value - s.min) / (s.max - s.min)) * 100 + '%');
          if (document.activeElement !== num) num.value = CG.Draw.fmtValue(s).replace(/\s.*$/, '');
        };
        break;
      }
      case 'enum': {
        if (s.options.length <= 4) {
          const g = el('div', 'seg');
          const bs = s.options.map((o) => {
            const b = el('button', '', o);
            b.addEventListener('click', () => W.setValue(s, o));
            g.append(b);
            return b;
          });
          ctl.append(g);
          update = () => bs.forEach((b, i) => b.classList.toggle('on', s.options[i] === s.value));
        } else {
          const sel = el('select');
          for (const o of s.options) { const op = el('option', '', o); op.value = o; sel.append(op); }
          sel.addEventListener('change', () => W.setValue(s, sel.value));
          ctl.append(sel);
          update = () => { sel.value = s.value; };
        }
        break;
      }
      case 'color': {
        const chip = el('button', 'cswatch');
        chip.title = '取色';
        const hex = el('span', 'hex');
        chip.addEventListener('click', () => togglePicker(s, r));
        ctl.append(hex, chip);
        update = () => {
          chip.style.setProperty('--c', s.value);
          hex.textContent = s.value.toUpperCase();
          if (openPicker && openPicker.s === s) openPicker.picker.update();
        };
        break;
      }
      case 'key': {
        const b = el('button', 'key');
        b.addEventListener('click', () => {
          const st = S();
          if (st.listen) st.listen.rt.listen = false;
          st.listen = s; s.rt.listen = true;
          update();
        });
        ctl.append(b);
        update = () => {
          b.textContent = s.rt.listen ? '按下按键… (Esc 取消)' : s.value || 'NONE';
          b.classList.toggle('listen', !!s.rt.listen);
        };
        break;
      }
    }
    r.append(name, ctl);
    if (r.rangeEl) r.append(r.rangeEl);
    r.addEventListener('mouseenter', () => { S().panelHover = s; });
    r.addEventListener('mouseleave', () => { if (S().panelHover === s) S().panelHover = null; });
    container.append(r);
    let kids = null;
    if (s.children.length) {
      kids = el('div', 'kids');
      r.classList.add('has-kids');
      for (const ch of s.children) addRow(kids, ch, depth + 1, s);
      container.append(kids);
    }
    const full = () => {
      update();
      if (kids) kids.classList.toggle('collapsed', s.type === 'bool' && !s.value);
    };
    rows.set(s, { el: r, update: full });
    full();
  }

  UI.sync = function (kind, ref) {
    if (kind === 'setting') {
      const r = rows.get(ref);
      if (r) r.update();
    } else if ((kind === 'module' || kind === 'fav') && panelMod === ref && headUpdate) {
      headUpdate();
    }
  };

  UI.openColor = function (s) {
    const r = rows.get(s);
    if (!r) return;
    if (!openPicker || openPicker.s !== s) togglePicker(s, r.el);
    setTimeout(() => openPicker && openPicker.picker.el.scrollIntoView({ block: 'nearest', behavior: 'smooth' }), 60);
  };

  // ---------------------------------------------------------------- colour picker
  // Hue/saturation disc + value bar + old/new preview + hex + swatches.
  // Dragging updates the setting live (the planet recolours smoothly); the
  // colour is added to "recent" when a drag ends.
  let openPicker = null;
  const RECENT_KEY = 'cosmic-clickgui:recent-colors';
  function recentColors() {
    try { return JSON.parse(localStorage.getItem(RECENT_KEY)) || []; } catch (e) { return []; }
  }
  function pushRecent(hex) {
    try {
      const r = recentColors().filter((c) => c.toLowerCase() !== hex.toLowerCase());
      r.unshift(hex);
      localStorage.setItem(RECENT_KEY, JSON.stringify(r.slice(0, 8)));
    } catch (e) { /* ignore */ }
  }

  function togglePicker(s, rowEl) {
    const same = openPicker && openPicker.s === s;
    if (openPicker) {
      const old = openPicker;
      old.row.classList.remove('picking');
      old.picker.el.classList.remove('open');
      setTimeout(() => old.picker.el.remove(), 260);
      openPicker = null;
    }
    if (same) return;
    const picker = makePicker(s);
    rowEl.after(picker.el);
    rowEl.classList.add('picking');
    openPicker = { s, picker, row: rowEl };
    requestAnimationFrame(() => picker.el.classList.add('open'));
  }

  function makePicker(s) {
    const U = CG.U, W = CG.World;
    const D = 136, VH = 136;
    const root = el('div', 'cp');
    const inner = el('div', 'cp-inner');
    const main = el('div', 'cp-main');
    const wheelWrap = el('div', 'cp-wheel-wrap');
    const wheel = el('canvas', 'cp-wheel');
    const knob = el('div', 'cp-knob');
    wheelWrap.append(wheel, knob);
    const valWrap = el('div', 'cp-val-wrap');
    const val = el('canvas', 'cp-val');
    const vknob = el('div', 'cp-vknob');
    valWrap.append(val, vknob);
    const side = el('div', 'cp-side');
    const prev = el('div', 'cp-preview');
    const newSw = el('div', 'cp-new');
    const oldSw = el('button', 'cp-old');
    oldSw.title = '还原为打开前的颜色';
    prev.append(newSw, oldSw);
    const hex = el('input', 'cp-hex');
    hex.maxLength = 7;
    hex.spellcheck = false;
    const info = el('div', 'cp-info');
    side.append(prev, hex, info);
    main.append(wheelWrap, valWrap, side);
    const presets = el('div', 'cp-swatches');
    const recents = el('div', 'cp-swatches cp-recent');
    inner.append(main, presets, recents);
    root.append(inner);

    const original = s.value;
    oldSw.style.background = original;
    let hsv = U.rgb2hsv(U.hex(s.value));
    let lastHex = s.value.toLowerCase();

    function drawWheel() {
      const dpr = Math.min(devicePixelRatio || 1, 2);
      const n = Math.round(D * dpr);
      if (wheel.width !== n) { wheel.width = wheel.height = n; }
      const g = wheel.getContext('2d');
      const img = g.createImageData(n, n);
      const R = n / 2, v = hsv[2];
      for (let y = 0; y < n; y++) {
        for (let x = 0; x < n; x++) {
          const dx = x + 0.5 - R, dy = y + 0.5 - R;
          const rr = Math.sqrt(dx * dx + dy * dy) / R;
          if (rr > 1.02) continue;
          const h = (Math.atan2(dx, -dy) * 180) / Math.PI;
          const c = U.hsv2rgb(h, Math.min(rr, 1), v);
          const i = (y * n + x) * 4;
          img.data[i] = c[0]; img.data[i + 1] = c[1]; img.data[i + 2] = c[2];
          img.data[i + 3] = 255 * U.clamp((1 - rr) * R + 0.5, 0, 1);
        }
      }
      g.putImageData(img, 0, 0);
    }
    function drawVal() {
      const dpr = Math.min(devicePixelRatio || 1, 2);
      val.width = Math.round(14 * dpr); val.height = Math.round(VH * dpr);
      const g = val.getContext('2d');
      const gr = g.createLinearGradient(0, 0, 0, val.height);
      gr.addColorStop(0, U.toHex(U.hsv2rgb(hsv[0], hsv[1], 1)));
      gr.addColorStop(1, '#000');
      g.fillStyle = gr;
      g.fillRect(0, 0, val.width, val.height);
    }
    function place() {
      const R = D / 2;
      const a = (hsv[0] * Math.PI) / 180;
      knob.style.transform = `translate(${R + Math.sin(a) * hsv[1] * R}px, ${R - Math.cos(a) * hsv[1] * R}px)`;
      vknob.style.transform = `translateY(${(1 - hsv[2]) * VH}px)`;
      const cur = U.toHex(U.hsv2rgb(...hsv));
      knob.style.background = cur;
      newSw.style.background = cur;
      if (document.activeElement !== hex) hex.value = cur.toUpperCase();
      info.textContent = `H ${Math.round(hsv[0])}°  S ${Math.round(hsv[1] * 100)}%  V ${Math.round(hsv[2] * 100)}%`;
    }
    function apply() {
      const c = U.toHex(U.hsv2rgb(...hsv));
      lastHex = c.toLowerCase();
      W.setValue(s, c);
      place();
    }
    function drag(target, onMove) {
      target.addEventListener('pointerdown', (e) => {
        e.preventDefault();
        target.setPointerCapture(e.pointerId);
        onMove(e);
        const mv = (ev) => onMove(ev);
        const up = () => {
          target.removeEventListener('pointermove', mv);
          target.removeEventListener('pointerup', up);
          target.removeEventListener('pointercancel', up);
          pushRecent(s.value);
          renderSwatches();
        };
        target.addEventListener('pointermove', mv);
        target.addEventListener('pointerup', up);
        target.addEventListener('pointercancel', up);
      });
    }
    drag(wheelWrap, (e) => {
      const r = wheel.getBoundingClientRect();
      const x = e.clientX - r.left - D / 2, y = e.clientY - r.top - D / 2;
      hsv[0] = ((Math.atan2(x, -y) * 180) / Math.PI + 360) % 360;
      hsv[1] = U.clamp(Math.hypot(x, y) / (D / 2), 0, 1);
      drawVal();
      apply();
    });
    drag(valWrap, (e) => {
      const r = val.getBoundingClientRect();
      hsv[2] = U.clamp(1 - (e.clientY - r.top) / VH, 0, 1);
      drawWheel();
      apply();
    });
    hex.addEventListener('input', () => {
      let v = hex.value.trim();
      if (!v.startsWith('#')) v = '#' + v;
      if (/^#[0-9a-fA-F]{6}$/.test(v)) {
        hsv = U.rgb2hsv(U.hex(v));
        drawWheel(); drawVal();
        lastHex = v.toLowerCase();
        W.setValue(s, v.toLowerCase());
        place();
      }
    });
    hex.addEventListener('keydown', (e) => { if (e.key === 'Enter') { hex.blur(); pushRecent(s.value); renderSwatches(); } });
    oldSw.addEventListener('click', () => {
      hsv = U.rgb2hsv(U.hex(original));
      drawWheel(); drawVal();
      apply();
    });

    function swatch(c, parent) {
      const b = el('button', 'cp-sw');
      b.style.background = c;
      b.title = c.toUpperCase();
      b.addEventListener('click', () => {
        hsv = U.rgb2hsv(U.hex(c));
        drawWheel(); drawVal();
        apply();
        pushRecent(c);
        renderSwatches();
      });
      parent.append(b);
    }
    function renderSwatches() {
      presets.innerHTML = '';
      const base = CG.data.categories.map((c) => c.color).concat(['#ffffff', '#1a1d26']);
      base.forEach((c) => swatch(c, presets));
      recents.innerHTML = '';
      const rc = recentColors();
      recents.style.display = rc.length ? '' : 'none';
      rc.forEach((c) => swatch(c, recents));
    }

    drawWheel(); drawVal(); place(); renderSwatches();
    return {
      el: root,
      // external change (e.g. hue ring in the star map): follow it without
      // losing the hue of greys
      update() {
        if (s.value.toLowerCase() === lastHex) return;
        lastHex = s.value.toLowerCase();
        const n = U.rgb2hsv(U.hex(s.value));
        if (n[1] < 0.01) n[0] = hsv[0];
        hsv = n;
        drawWheel(); drawVal(); place();
      },
    };
  }

  UI.toast = function (msg) {
    const t = $('#toast');
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), 2400);
  };
})();
