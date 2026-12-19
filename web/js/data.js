// Mock module data: ~100 modules across 7 categories.
(function () {
  'use strict';
  const CG = window.CG;
  const U = CG.U;

  let sid = 0;
  const B = (name, v, children) => ({ type: 'bool', name, value: !!v, children: children || [] });
  const N = (name, v, min, max, step, unit) => ({ type: 'number', name, value: v, min, max, step, unit: unit || '', children: [] });
  const E = (name, v, options, children) => ({ type: 'enum', name, value: v, options, children: children || [] });
  const C = (name, hex) => ({ type: 'color', name, value: hex, children: [] });
  const K = (name, key) => ({ type: 'key', name, value: key || null, children: [] });

  // ---------- categories ----------
  const CATS = [
    { id: 'combat', name: 'Combat', color: '#ff5d4f', form: 'spiral2', arms: 2, wind: 1.7 },
    { id: 'movement', name: 'Movement', color: '#36cfff', form: 'barred', arms: 2, wind: 1.4 },
    { id: 'render', name: 'Render', color: '#b583ff', form: 'spiral3', arms: 3, wind: 1.9 },
    { id: 'player', name: 'Player', color: '#4fe39a', form: 'spiral2', arms: 2, wind: 2.2 },
    { id: 'world', name: 'World', color: '#ffb547', form: 'spiral4', arms: 4, wind: 1.5 },
    { id: 'misc', name: 'Misc', color: '#ff6fb8', form: 'elliptical', arms: 0, wind: 0 },
    { id: 'client', name: 'Client', color: '#9fb4ff', form: 'lenticular', arms: 2, wind: 1.2 },
  ];

  const MODS = {
    combat: ['KillAura', 'Criticals', 'AutoTotem', 'Velocity', 'AimAssist', 'TriggerBot', 'AutoArmor', 'BowAimbot', 'CrystalAura', 'Surround', 'AutoClicker', 'Reach', 'AntiBot', 'HitBoxes', 'AutoWeapon'],
    movement: ['Speed', 'Flight', 'Sprint', 'NoFall', 'Step', 'Spider', 'LongJump', 'HighJump', 'Jesus', 'NoSlow', 'InventoryMove', 'AutoWalk', 'ElytraFly', 'BoatFly', 'Parkour', 'SafeWalk'],
    render: ['ESP', 'Tracers', 'Fullbright', 'Nametags', 'Chams', 'StorageESP', 'Xray', 'Freecam', 'NoRender', 'BlockOutline', 'Trajectories', 'HoleESP', 'Zoom', 'Breadcrumbs', 'ItemPhysics', 'Waypoints', 'CameraClip'],
    player: ['AutoEat', 'FastPlace', 'ChestStealer', 'InvManager', 'AutoTool', 'AutoRespawn', 'NoRotate', 'FakePlayer', 'MiddleClickFriend', 'AutoFish', 'PortalGUI', 'XCarry', 'AntiHunger', 'AutoMend'],
    world: ['Scaffold', 'Nuker', 'AutoMine', 'FastBreak', 'Timer', 'Ambience', 'LiquidInteract', 'AutoFarm', 'AutoSign', 'NoGhostBlocks', 'AirPlace', 'InstantMine', 'AutoBuild', 'TunnelBore'],
    misc: ['AutoReconnect', 'Spammer', 'NameProtect', 'DiscordRPC', 'Notifier', 'AntiAFK', 'AutoLog', 'PacketLogger', 'BetterChat', 'SoundLocator', 'MiddleClickPearl', 'AutoGG'],
    client: ['ClickGUI', 'HUD', 'Theme', 'Font', 'Friends', 'Notifications', 'Capes', 'Translator'],
  };

  const HAND = {
    KillAura: () => [
      E('Mode', 'Single', ['Single', 'Switch', 'Multi']),
      N('Range', 4.2, 3, 6, 0.1, 'm'),
      N('CPS', 12, 1, 20, 1),
      B('Rotations', true, [E('Rotation Mode', 'Smooth', ['Instant', 'Smooth', 'Silent']), N('Turn Speed', 120, 10, 180, 5, '°')]),
      B('Players', true),
      B('Mobs', false, [B('Hostile Only', true)]),
      E('Priority', 'Distance', ['Distance', 'Health', 'Angle']),
    ],
    Speed: () => [
      E('Mode', 'Strafe', ['Strafe', 'Vanilla', 'Ground', 'Bhop']),
      N('Speed', 1.4, 0.5, 5, 0.1, 'x'),
      B('Timer', false, [N('Timer Speed', 1.08, 1, 2, 0.01, 'x')]),
      B('Only On Ground', false),
    ],
    Flight: () => [
      E('Mode', 'Vanilla', ['Vanilla', 'Glide', 'Creative', 'Packet']),
      N('Speed', 2, 0.1, 10, 0.1, 'x'),
      N('Vertical Speed', 1, 0.1, 5, 0.1, 'x'),
      B('Anti Kick', true, [N('Kick Delay', 40, 10, 80, 1, 't')]),
    ],
    ESP: () => [
      E('Mode', 'Outline', ['Box', 'Outline', 'Glow', '2D']),
      C('Color', '#4fd6ff'),
      N('Line Width', 1.5, 0.5, 5, 0.5, 'px'),
      B('Players', true, [C('Friend Color', '#56f0a0')]),
      B('Mobs', true),
      B('Items', false),
      N('Fill Opacity', 0.25, 0, 1, 0.05),
    ],
    Scaffold: () => [
      N('Delay', 0, 0, 10, 1, 't'),
      B('Rotate', true, [N('Rotate Speed', 90, 10, 180, 5, '°')]),
      B('Tower', false, [N('Tower Speed', 0.42, 0.1, 1, 0.01)]),
      B('Swing', true),
      E('Block Select', 'Biggest', ['Biggest', 'First', 'Hotbar']),
    ],
    Fullbright: () => [E('Mode', 'Gamma', ['Gamma', 'Potion', 'LightMap']), N('Brightness', 1, 0, 1, 0.05)],
    ClickGUI: () => [
      E('Style', 'Cosmic', ['Cosmic', 'Panels', 'Sidebar']),
      C('Accent', '#8fa8ff'),
      N('Scale', 1, 0.5, 2, 0.05, 'x'),
      B('Blur', true, [N('Blur Strength', 8, 1, 20, 1)]),
      B('Sounds', true),
    ],
    HUD: () => [
      B('Array List', true, [E('Sort', 'Length', ['Length', 'Alphabet', 'Category']), C('List Color', '#ffffff')]),
      B('Watermark', true),
      B('Coordinates', true, [B('Nether Coords', true)]),
      N('Scale', 1, 0.5, 2, 0.05, 'x'),
    ],
    AutoTotem: () => [N('Health', 8, 1, 20, 0.5, 'hp'), B('Hotbar', false), E('Mode', 'Smart', ['Smart', 'Strict'])],
    Nuker: () => [
      N('Range', 4.5, 1, 6, 0.1, 'm'),
      E('Mode', 'Flatten', ['All', 'Flatten', 'Smash']),
      B('Filter', false, [E('Filter Mode', 'Whitelist', ['Whitelist', 'Blacklist'])]),
      B('Rotate', false),
    ],
    Tracers: () => [C('Color', '#ff9f43'), N('Width', 1, 0.5, 4, 0.5, 'px'), E('Target', 'Feet', ['Head', 'Body', 'Feet']), B('Players', true), B('Mobs', false)],
    Velocity: () => [N('Horizontal', 0, 0, 100, 1, '%'), N('Vertical', 0, 0, 100, 1, '%'), B('Only Targeting', false)],
  };

  // generic per-category setting pools: each fn(r) -> setting
  const ri = (r, a, b, step) => Math.round((a + r() * (b - a)) / step) * step;
  const POOLS = {
    combat: [
      (r) => N('Range', +ri(r, 3, 6, 0.1).toFixed(1), 1, 6, 0.1, 'm'),
      (r) => N('Delay', ri(r, 0, 500, 10), 0, 1000, 10, 'ms'),
      (r) => B('Players', true),
      (r) => B('Mobs', r() > 0.5),
      (r) => E('Swing', 'Client', ['Client', 'Server', 'None']),
      (r) => B('Rotate', r() > 0.4, [N('Rotate Speed', ri(r, 30, 180, 5), 10, 180, 5, '°')]),
      (r) => E('Priority', 'Distance', ['Distance', 'Health', 'Angle']),
      (r) => B('Only Weapon', r() > 0.5),
    ],
    movement: [
      (r) => N('Speed', +ri(r, 0.5, 3, 0.1).toFixed(1), 0.1, 5, 0.1, 'x'),
      (r) => E('Mode', 'Vanilla', ['Vanilla', 'Packet', 'Motion']),
      (r) => B('Only On Ground', r() > 0.5),
      (r) => B('Timer', false, [N('Timer Speed', 1.1, 1, 2, 0.01, 'x')]),
      (r) => N('Height', +ri(r, 0.5, 2, 0.1).toFixed(1), 0.5, 3, 0.1, 'b'),
      (r) => B('Auto Disable', r() > 0.6),
    ],
    render: [
      (r) => C('Color', U.toHex([80 + r() * 175, 80 + r() * 175, 80 + r() * 175])),
      (r) => N('Line Width', 1.5, 0.5, 5, 0.5, 'px'),
      (r) => E('Mode', 'Box', ['Box', 'Outline', 'Glow', '2D']),
      (r) => B('Players', true),
      (r) => B('Through Walls', r() > 0.4),
      (r) => N('Range', ri(r, 32, 256, 8), 8, 512, 8, 'b'),
      (r) => N('Opacity', 0.6, 0, 1, 0.05),
    ],
    player: [
      (r) => N('Delay', ri(r, 0, 10, 1), 0, 20, 1, 't'),
      (r) => B('Swap Back', r() > 0.4),
      (r) => B('Hotbar Only', r() > 0.5),
      (r) => E('Mode', 'Normal', ['Normal', 'Packet', 'Silent']),
      (r) => B('Notify', r() > 0.3, [E('Notify Mode', 'Toast', ['Chat', 'Toast'])]),
    ],
    world: [
      (r) => N('Range', +ri(r, 2, 6, 0.5).toFixed(1), 1, 6, 0.5, 'm'),
      (r) => E('Mode', 'Normal', ['Normal', 'Fast', 'Legit']),
      (r) => B('Rotate', r() > 0.5, [N('Rotate Speed', 90, 10, 180, 5, '°')]),
      (r) => B('Swing', true),
      (r) => E('Filter', 'None', ['None', 'Whitelist', 'Blacklist']),
      (r) => N('Delay', ri(r, 0, 5, 1), 0, 20, 1, 't'),
    ],
    misc: [
      (r) => N('Delay', ri(r, 1, 30, 1), 1, 60, 1, 's'),
      (r) => B('Notify', true),
      (r) => E('Mode', 'Chat', ['Chat', 'Toast', 'Sound']),
      (r) => B('Random Suffix', r() > 0.5),
    ],
    client: [
      (r) => C('Color', '#9fb4ff'),
      (r) => N('Scale', 1, 0.5, 2, 0.05, 'x'),
      (r) => E('Font', 'Inter', ['Inter', 'JetBrains', 'Minecraft']),
      (r) => B('Shadow', true, [N('Shadow Alpha', 0.5, 0, 1, 0.05)]),
    ],
  };

  const DESC = {
    KillAura: '自动攻击范围内的目标。',
    Speed: '提升移动速度。',
    Flight: '允许飞行。',
    ESP: '高亮显示实体。',
    Scaffold: '在脚下自动放置方块。',
    Fullbright: '最大化环境亮度。',
    ClickGUI: '就是你正在看的这个界面。',
    HUD: '屏幕信息叠加层。',
  };
  const KEYS = { KillAura: 'R', Speed: 'V', Flight: 'G', ESP: 'J', Scaffold: 'X', Fullbright: 'B', ClickGUI: 'RShift', Freecam: 'U' };
  const FAVS = ['KillAura', 'Speed', 'ESP', 'Scaffold', 'Fullbright', 'AutoTotem'];

  function assignIds(list, prefix) {
    for (const s of list) {
      s.id = prefix + '/' + s.name.replace(/\s+/g, '_');
      s.def = s.value;
      if (s.children.length) assignIds(s.children, s.id);
    }
  }

  const categories = [];
  const modules = [];
  for (const cat of CATS) {
    const c = Object.assign({}, cat, { rgb: U.hex(cat.color), modules: [] });
    for (const name of MODS[cat.id]) {
      const r = U.rng(U.hashStr(name));
      let settings;
      if (HAND[name]) settings = HAND[name]();
      else {
        const pool = POOLS[cat.id].slice();
        const n = 2 + ((r() * 4) | 0);
        settings = [];
        for (let i = 0; i < n && pool.length; i++) {
          const idx = (r() * pool.length) | 0;
          settings.push(pool.splice(idx, 1)[0](r));
        }
      }
      settings.push(K('Bind', KEYS[name] || null));
      assignIds(settings, name);
      const m = {
        id: name,
        name,
        cat: c,
        desc: DESC[name] || c.name + ' 分类下的模块。',
        enabled: r() < 0.32 || name === 'ClickGUI' || name === 'HUD',
        fav: FAVS.includes(name),
        settings,
      };
      c.modules.push(m);
      modules.push(m);
    }
    categories.push(c);
  }

  // flat setting iterator
  function walk(list, fn, depth, parent) {
    for (const s of list) {
      fn(s, depth || 0, parent || null);
      if (s.children.length) walk(s.children, fn, (depth || 0) + 1, s);
    }
  }

  CG.data = { categories, modules, walk };
})();
