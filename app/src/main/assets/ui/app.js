// The screen's behaviour. Bluetooth lives in Java: this calls the "Android" object
// (Bridge in MainActivity) and Java answers through Native.on().
'use strict';
const HUES = ['Red','Orange','Yellow','Lime','Green','Mint','Cyan','Azure','Blue','Violet','Magenta','Rose'];
const TINT = ['','Soft ','Light ','Pale '];
const MODES = [[1,'Glow'],[2,'Blink'],[3,'Strobe'],[4,'Fade'],[6,'Prism'],[7,'Cycle']];
// Sample patterns only: the official Prism and Cycle colors are not known yet.
const PAT = [[0,16,32],[0,20],[32,24],[8,32],[36,44,0],[16,24,32],[4,8,48],[0,48,32],[40,20],[0,8,16,24,32,40]];
const GUARD = [['Off',''],['Low','Lamps switch off if the battery stays under 11.9 V for 30 minutes, or drops under 11.2 V.'],['Mid','Lamps switch off if the battery stays under 12.0 V for 30 minutes, or drops under 11.3 V.'],['High','Lamps switch off if the battery stays under 12.1 V for 30 minutes, or drops under 11.4 V.']];
const LOOK = ['on', 'mode', 'sub', 'color', 'bright', 'speed'];
const KEEP = ['saved', 'car', 'bgMode', 'pw', 'ph', 'zoom', 'px', 'py', 'spots'];
const PICTURES = ['photo', 'soft', 'bg'];
function rgb(i) {
  if (i === 48) return '#ffffff';
  const h = Math.floor(i / 4) * 30, s = (4 - i % 4) / 4;
  const f = (n) => { const k = (n + h / 60) % 6; return Math.round(255 * (1 - s * Math.max(0, Math.min(k, 4 - k, 1)))); };
  return '#' + [f(5), f(3), f(1)].map((v) => v.toString(16).padStart(2, '0')).join('');
}
function ink(c) {
  const v = [1, 3, 5].map((o) => { const x = parseInt(c.slice(o, o + 2), 16) / 255; return x <= .04045 ? x / 12.92 : ((x + .055) / 1.055) ** 2.4; });
  return .2126 * v[0] + .7152 * v[1] + .0722 * v[2] > .18 ? '#0b1018' : '#ffffff';
}
// The app's colors come from the lamp color. Roles share one lightness each, so text stays readable in every hue.
const ICE = { white: '#eef5ff', fill: '#dfe5ee', sky: '#b5d8ff', on: '#2f9fc4', cyan: '#29b3dc', slate: '#6f9bdf', deep: '#2f5fa0', off: '#1c355c', offInk: '#d5e8ff', soft: '#a9c8ef', ring: '#45bdf8' };
const ROLES = { white: [.97, .015, 0], fill: [.91, .015, 0], sky: [.87, .09, 0], on: [.65, .19, 0], cyan: [.71, .2, 0], slate: [.7, .11, 22], deep: [.47, .14, 0], off: [.31, .08, 0], offInk: [.93, .04, 0], soft: [.82, .08, 0], ring: [.76, .19, 0] };
function lch(L, C, H) {
  const a = Math.cos(H * Math.PI / 180), b = Math.sin(H * Math.PI / 180);
  for (; ; C -= .005) {
    const l = (L + .3963377774 * C * a + .2158037573 * C * b) ** 3, m = (L - .1055613458 * C * a - .0638541728 * C * b) ** 3, s = (L - .0894841775 * C * a - 1.291485548 * C * b) ** 3;
    const v = [4.0767416621 * l - 3.3077115913 * m + .2309699292 * s, -1.2684380046 * l + 2.6097574011 * m - .3413193965 * s, -.0041960863 * l - .7034186147 * m + 1.707614701 * s];
    if (C <= 0 || v.every((x) => x >= -.001 && x <= 1.001)) return '#' + v.map((x) => { x = Math.max(0, Math.min(1, x)); return Math.round(255 * (x <= .0031308 ? 12.92 * x : 1.055 * x ** (1 / 2.4) - .055)).toString(16).padStart(2, '0'); }).join('');
  }
}
const cache = {};
function theme(i) {
  if (i === 48) return ICE;
  if (cache[i]) return cache[i];
  const c = rgb(i), [r, g, b] = [1, 3, 5].map((o) => { const x = parseInt(c.slice(o, o + 2), 16) / 255; return x <= .04045 ? x / 12.92 : ((x + .055) / 1.055) ** 2.4; });
  const l = Math.cbrt(.4122214708 * r + .5363325363 * g + .0514459 * b), m = Math.cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b), s = Math.cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b);
  const H = (Math.atan2(.0259040371 * l + .7827717662 * m - .808675766 * s, 1.9779984951 * l - 2.428592205 * m + .4505937099 * s) * 180 / Math.PI + 360) % 360;
  const t = [1, .78, .58, .4][i % 4], lift = .1 * Math.exp(-(((H - 100) / 40) ** 2)), th = {};
  for (const k in ROLES) { const [L, C, d] = ROLES[k]; th[k] = lch(L > .6 && L < .8 ? L + lift : L, C * t, H + d); }
  return cache[i] = th;
}
const cname = (i) => i === 48 ? 'White' : TINT[i % 4] + HUES[Math.floor(i / 4)];
const cap = (s) => s[0].toUpperCase() + s.slice(1).toLowerCase();
const hard = (a, d) => 'linear-gradient(' + d + ',' + a.map((c, i) => c + ' ' + i * 100 / a.length + '% ' + (i + 1) * 100 / a.length + '%').join(',') + ')';
const pat = (mode, sub) => { const a = PAT[sub - 1].map(rgb); return mode === 6 ? hard(a, '90deg') : 'linear-gradient(90deg,' + a.concat(a[0]).join(',') + ')'; };
function strip(mode, sub, c) {
  const d = '#0e0f12';
  if (mode === 1) return c;
  if (mode === 2) return hard([c, d, c, d], '90deg');
  if (mode === 3) return 'repeating-linear-gradient(90deg,' + c + ' 0 3px,' + d + ' 3px 10px)';
  if (mode === 4) return 'linear-gradient(90deg,' + [d, c, d, c, d].join(',') + ')';
  return pat(mode, sub);
}
const title = (x) => x.mode > 4 ? MODES.find((m) => m[0] === x.mode)[1] + ' ' + x.sub : cap(cname(x.color) + ' ' + MODES.find((m) => m[0] === x.mode)[1]);

class App {
  constructor() {
    const init = JSON.parse(Android.init());
    this.state = Object.assign({ tab: 'color', on: true, mode: 1, sub: 1, color: 36, bright: 80, speed: 50, t: 0, bg: '', bgMode: 'vehicle', soft: '', confirmOff: false, more: false, editing: false, car: 0, photo: '', photoError: false, placing: false, pw: 350, ph: 108, zoom: 100, px: 0, py: 0, spots: [[92, 78], [258, 78]],
      lamps: [], nearby: [], searching: false, browsing: false, showAll: false, message: '', volt: null, log: '', password: init.password,
      saved: [{ name: 'Rainy drive', mode: 1, sub: 1, color: 10, bright: 100, speed: 50 }, { name: 'Car meet', mode: 6, sub: 10, color: 0, bright: 90, speed: 70 }, { name: 'Slow violet', mode: 4, sub: 1, color: 36, bright: 70, speed: 20 }, { name: 'Plain white', mode: 1, sub: 1, color: 48, bright: 80, speed: 50 }] }, init.ui, init.look);
    for (const k of PICTURES) this.state[k] = Android.loadPicture(k);
    this.update = View.mount(document.getElementById('screen'), document.body);
    this.mq = window.matchMedia('(prefers-reduced-motion: reduce)');
    this.render();
    window.addEventListener('resize', () => this.render());
    document.addEventListener('visibilitychange', () => { if (document.hidden) this.keep(); });
    setInterval(() => {
      const s = this.state;
      if (s.mode !== 1 && s.on && s.lamps.some((l) => l.state === 2) && !this.mq.matches && !document.hidden) this.setState({ t: s.t + 100 });
    }, 100);
  }
  setState(change) {
    const old = this.state, s = this.state = Object.assign({}, old, typeof change === 'function' ? change(old) : change);
    const moved = LOOK.filter((k) => s[k] !== old[k]);
    // Sliders send a moment later, so a drag doesn't flood the lamps.
    if (moved.length) Android.look(s.on, s.mode, s.sub, s.color, s.bright, s.speed, moved.some((k) => k !== 'bright' && k !== 'speed'));
    for (const k of PICTURES) if (s[k] !== old[k]) Android.savePicture(k, s[k]);
    if (KEEP.some((k) => s[k] !== old[k])) { clearTimeout(this.saving); this.saving = setTimeout(() => this.keep(), 300); }
    if (!this.drawing) this.drawing = requestAnimationFrame(() => { this.drawing = 0; this.render(); });
  }
  // Remembers saved looks and the vehicle for next time.
  keep() { clearTimeout(this.saving); Android.saveUi(JSON.stringify(Object.fromEntries(KEEP.map((k) => [k, this.state[k]])))); }
  render() { this.update(this.values()); }
  // Flashes stay at 2 a second or slower on screen, whatever the speed.
  live() {
    const s = this.state, c = rgb(s.color);
    if (s.mode === 1 || (this.mq && this.mq.matches && s.mode < 5)) return [c, c, 1];
    const slow = 1 + (100 - s.speed) / 40;
    if (s.mode === 2) return [c, c, s.t % (800 * slow) < 400 * slow ? 1 : .04];
    if (s.mode === 3) return [c, c, s.t % (500 * slow) < 150 ? 1 : .04];
    if (s.mode === 4) return [c, c, .52 + .48 * Math.cos(s.t / (400 * slow))];
    // Both lamps always show the same color. Prism steps from color to color, Cycle blends between them.
    const a = PAT[s.sub - 1], at = s.t / (500 * slow), k = Math.floor(at), x = rgb(a[k % a.length]), y = rgb(a[(k + 1) % a.length]);
    const both = s.mode === 6 ? x : '#' + [1, 3, 5].map((o) => { const u = parseInt(x.slice(o, o + 2), 16), v = parseInt(y.slice(o, o + 2), 16); return Math.round(u + (v - u) * (at - k)).toString(16).padStart(2, '0'); }).join('');
    return [both, both, 1];
  }
  paint(i) { const s = this.state; this.setState({ color: i, on: true, mode: s.mode > 4 ? 1 : s.mode }); }
  wheel(e) {
    const b = e.currentTarget.getBoundingClientRect(), k = 268 / b.width;
    const x = (e.clientX - b.left) * k - 134, y = (e.clientY - b.top) * k - 134, r = Math.hypot(x, y);
    if (r < 31) return this.paint(48);
    const h = Math.round((Math.atan2(x, -y) * 180 / Math.PI + 360) / 30) % 12;
    this.paint(h * 4 + Math.max(0, Math.min(3, Math.floor((134 - r) / 26))));
  }
  // The hero photo frame is 350 x 108. The photo always covers it.
  frame(o) {
    const s = Object.assign({}, this.state, o), k = Math.max(350 / s.pw, 108 / s.ph) * s.zoom / 100, w = s.pw * k, h = s.ph * k;
    const px = Math.max(350 - w, Math.min(0, s.px)), py = Math.max(108 - h, Math.min(0, s.py));
    return { w, h, px, py };
  }
  // Opens a picture, and hands back a screen-sized copy plus a tiny one that blurs cheaply behind the app.
  open(e, done) {
    const f = e.target.files && e.target.files[0]; e.target.value = '';
    if (!f) return;
    const im = new Image(), rd = new FileReader(), fail = () => this.setState({ photoError: true });
    const copy = (max) => {
      const k = Math.min(1, max / Math.max(im.width, im.height)), cv = document.createElement('canvas');
      cv.width = Math.max(1, Math.round(im.width * k)); cv.height = Math.max(1, Math.round(im.height * k));
      cv.getContext('2d').drawImage(im, 0, 0, cv.width, cv.height);
      return { src: cv.toDataURL('image/jpeg', .88), w: cv.width, h: cv.height };
    };
    rd.onerror = im.onerror = fail;
    im.onload = () => done(copy(1600), copy(160).src);
    rd.onload = () => { im.src = rd.result; };
    rd.readAsDataURL(f);
  }
  pickPhoto(e) {
    this.open(e, (p, soft) => {
      const o = { car: 'photo', photo: p.src, soft, pw: p.w, ph: p.h, zoom: 100, px: 0, py: 0, spots: [[92, 78], [258, 78]], placing: true, photoError: false };
      const f = this.frame(o); o.px = (350 - f.w) / 2; o.py = (108 - f.h) / 2;
      this.setState(o);
    });
  }
  moveSpot(i, dx, dy) {
    this.setState((s) => ({ spots: s.spots.map((p, j) => j === i ? [Math.max(0, Math.min(350, p[0] + dx)), Math.max(0, Math.min(108, p[1] + dy))] : p) }));
  }
  // Pointer travel since the last event, corrected for canvas zoom.
  travel(e) {
    const b = e.currentTarget.getBoundingClientRect(), k = e.currentTarget.offsetWidth / b.width || 1, l = this.last || [e.clientX, e.clientY];
    this.last = [e.clientX, e.clientY];
    return [(e.clientX - l[0]) * k, (e.clientY - l[1]) * k];
  }
  values() {
    const H = Math.max(420, window.innerHeight), wheelK = Math.max(.72, Math.min(1, 1 - (844 - H) / 268));
    const s = this.state, set = (o) => () => this.setState(o);
    const joined = s.lamps.filter((l) => l.state === 2), waiting = s.lamps.filter((l) => l.state !== 2), n = joined.length, offline = n === 0, lit = s.on && !offline, c = rgb(s.color);
    const L = this.live(), th = theme(offline ? 48 : s.mode > 4 ? PAT[s.sub - 1][0] : s.color), pick = th.on, dark = '#0b1018', card = th.off;
    const lead = offline || s.mode > 4 ? th.cyan : c;
    const fill = (v, col) => 'linear-gradient(90deg,' + col + ' ' + v + '%,' + card + ' ' + v + '%)';
    const white = s.color === 48, hue = Math.floor(s.color / 4), rad = 134 - 13 - (s.color % 4) * 26, an = hue * Math.PI / 6;
    const now = { mode: s.mode, sub: s.sub, color: s.color, bright: s.bright, speed: s.speed };
    const mname = MODES.find((m) => m[0] === s.mode)[1];
    const same = (p) => p.mode === s.mode && p.bright === s.bright && (p.mode > 4 ? p.sub === s.sub : p.color === s.color) && (p.mode === 1 || p.speed === s.speed);
    const grab = (e) => { e.stopPropagation(); e.currentTarget.setPointerCapture(e.pointerId); this.last = [e.clientX, e.clientY]; };
    const fr = this.frame({}), own = !!s.photo && s.car === 'photo', placing = own && s.placing && s.tab === 'setup';
    const zoom = (z) => { const r = z / s.zoom, f = this.frame({ zoom: z, px: 175 - (175 - fr.px) * r, py: 54 - (54 - fr.py) * r }); this.setState({ zoom: z, px: f.px, py: f.py }); };
    const mine = s.bgMode === 'vehicle', soft = mine ? own && s.soft : s.bg, stock = own ? -1 : s.car, cars = {}, key = (on) => [on ? pick : th.off, on ? dark : th.offInk], [bgA, inkA] = key(mine), [bgB, inkB] = key(!mine);
    // The wheel segment in use, drawn again on top so it can glow.
    const seg = (o, d) => (134 + o * Math.sin(an + d)).toFixed(1) + ' ' + (134 - o * Math.cos(an + d)).toFixed(1), out = 133 - (s.color % 4) * 26, inn = out - 25, w = Math.PI / 12 - .012;
    const wedge = white ? 'M134 106A28 28 0 1 1 133.9 106Z' : 'M' + seg(out, -w) + 'A' + out + ' ' + out + ' 0 0 1 ' + seg(out, w) + 'L' + seg(inn, w) + 'A' + inn + ' ' + inn + ' 0 0 0 ' + seg(inn, -w) + 'Z';
    const names = joined.map((l) => l.name), linking = offline && s.searching, guard = offline || !s.volt ? -1 : GUARD.findIndex((g) => g[0] === s.volt.preset);
    const step = (k, d, lo) => () => this.setState((q) => ({ [k]: Math.max(lo, Math.min(100, q[k] + d)) }));
    [0, 1, 2, 3].forEach((i) => {
      const on = stock === i; [cars['carBg' + i], cars['carInk' + i]] = key(on);
      Object.assign(cars, { ['car' + i]: on, ['bg' + i]: !soft && (mine && !own ? s.car : 0) === i, ['carSel' + i]: on, ['carNeon' + i]: on ? '0 0 0 2px ' + th.white + ',0 0 9px 3px ' + th.ring : 'none', ['useCar' + i]: set({ car: i, placing: false }) });
    });
    const [ownBg, ownInk] = key(own);
    return {
      H, bgH: H + 60 + 'px', panelH: H - 258 + 'px', navTop: H - 154 + 'px', powerTop: H - 86 + 'px', wheelK, wheelH: 268 * wheelK + 'px',
      framePath: 'M8 ' + (H - 160) + 'V36Q8 10 34 10H262V22H40Q24 22 24 38V' + (H - 190) + 'Q24 ' + (H - 174) + ' 40 ' + (H - 174) + 'H382V' + (H - 160) + 'Z',
      frameCuts: 'M4 210H28M4 420H28M120 ' + (H - 178) + 'V' + (H - 156) + 'M300 ' + (H - 178) + 'V' + (H - 156),
      ...cars, owns: !!s.photo, noOwn: !s.photo, useOwn: set({ car: 'photo' }), ownBg, ownInk,
      bgA, inkA, bgB, inkB, bgVehicle: mine, useVehicleBg: set({ bgMode: 'vehicle' }), bgSrc: soft || '', bgPhoto: !!soft,
      pickBg: (e) => this.open(e, (p, soft) => this.setState({ bg: soft, bgMode: 'picture', photoError: false })),
      brightDn: step('bright', -10, 1), brightUp: step('bright', 10, 1), speedDn: step('speed', -10, 0), speedUp: step('speed', 10, 0),
      hasPhoto: own, noPhoto: !own, photo: s.photo, placing, photoError: s.photoError,
      pickPhoto: (e) => this.pickPhoto(e),
      placeText: own && s.placing ? 'Done' : 'Adjust', togglePlace: set({ placing: !s.placing }),
      imgX: fr.px + 'px', imgY: fr.py + 'px', imgW: fr.w + 'px', imgH: fr.h + 'px',
      zoom: s.zoom, zoomBg: fill((s.zoom - 100) / 3, lead),
      zoomDn: () => zoom(Math.max(100, s.zoom - 20)), zoomUp: () => zoom(Math.min(400, s.zoom + 20)), setZoom: (e) => zoom(+e.target.value),
      panDown: (e) => { if (placing) grab(e); },
      panMove: (e) => { if (!placing || !e.buttons) return; const d = this.travel(e), f = this.frame({ px: fr.px + d[0], py: fr.py + d[1] }); this.setState({ px: f.px, py: f.py }); },
      spots: s.spots.map((p, i) => ({ x: p[0] + 'px', y: p[1] + 'px', label: (i ? 'Right' : 'Left') + ' fog light. Drag, or use arrow keys', bg: 'radial-gradient(circle,#fff 0 4%,' + L[i] + ' 9%,' + L[i] + '88 22%,' + L[i] + '33 42%,transparent 68%)',
        down: grab, move: (e) => { e.stopPropagation(); if (e.buttons) { const d = this.travel(e); this.moveSpot(i, d[0], d[1]); } },
        key: (e) => { const d = { ArrowLeft: [-2, 0], ArrowRight: [2, 0], ArrowUp: [0, -2], ArrowDown: [0, 2] }[e.key]; if (d) { e.preventDefault(); this.moveSpot(i, d[0], d[1]); } } })),
      wedge, wedgeOn: lit && s.mode < 5,
      cL: L[0], cR: L[1], glow: lit ? L[2] * (.25 + .75 * s.bright / 100) : 0, color: c,
      look: offline ? 'Not connected' : s.on ? title(s) : 'Lamps off',
      status: s.message || (linking ? 'Looking for your lamps' : offline ? 'Press Connect to start' : waiting.length ? n + ' of ' + s.lamps.length + ' lamps connected' : n + (n === 1 ? ' lamp' : ' lamps') + ' connected'),
      heroLabel: lit ? 'Car with its fog lamps lit' : 'Car with its fog lamps off',
      titleSize: (offline || !s.on ? 12 : title(s).length) > 15 ? '17px' : '22px', lampCount: String(n), lampLine: offline ? 'No lamps connected' : names[0], lampSub: offline ? (s.lamps.length ? 'Connects by itself next time' : 'Takes the closest fog lamps') : names.length > 2 ? 'and ' + (names.length - 1) + ' more' : names[1] || (waiting.length ? 'Waiting for ' + waiting[0].name : ''),
      on: s.on, offline, connect: offline && !linking ? () => Android.connect() : () => Android.disconnect(), connectText: linking ? 'Stop' : offline ? 'Connect' : 'Disconnect', connectBg: offline ? pick : th.off, connectInk: offline ? dark : th.offInk,
      power: offline ? () => { if (!linking) Android.connect(); } : set({ on: !s.on }), powerLabel: offline ? 'Connect to the lamps' : s.on ? 'Turn lamps off' : 'Turn lamps on',
      powerText: linking ? 'Connecting' : offline ? 'Connect' : s.on ? 'Lamps on' : 'Lamps off', powerBg: offline ? pick : s.on ? lead : th.off, powerInk: offline ? dark : s.on ? ink(lead) : th.offInk,
      isColor: s.tab === 'color', isFx: s.tab === 'fx', isSaved: s.tab === 'saved', th, isSetup: s.tab === 'setup', showBright: s.tab === 'color' || s.tab === 'fx',
      rings: [0, 1, 2, 3].map((k) => ({ inset: k * 26 + 'px', bg: 'conic-gradient(from -15deg,' + HUES.map((_, h) => rgb(h * 4 + k) + ' ' + h * 30 + 'deg ' + (h * 30 + 29) + 'deg,#0b1018 ' + (h * 30 + 29) + 'deg ' + (h * 30 + 30) + 'deg').join(',') + ')' })),
      dotX: (white ? 134 : 134 + rad * Math.sin(an)) + 'px', dotY: (white ? 134 : 134 - rad * Math.cos(an)) + 'px',
      wheelLabel: 'Color wheel, ' + cname(s.color) + '. Arrow keys change it',
      wheelDown: (e) => { e.currentTarget.setPointerCapture(e.pointerId); this.wheel(e); },
      wheelMove: (e) => { if (e.buttons) this.wheel(e); },
      wheelKey: (e) => {
        const k = e.key; if (!k.startsWith('Arrow')) return; e.preventDefault();
        if (white) return this.paint(3);
        if (k === 'ArrowRight') this.paint((s.color + 4) % 48);
        if (k === 'ArrowLeft') this.paint((s.color + 44) % 48);
        if (k === 'ArrowDown') this.paint(s.color % 4 === 3 ? 48 : s.color + 1);
        if (k === 'ArrowUp' && s.color % 4) this.paint(s.color - 1);
      },
      bright: s.bright, setBright: (e) => this.setState({ bright: +e.target.value }), brightBg: fill(s.bright, lead),
      // The outline gets brighter, thicker and wider with the lamps.
      brightNeon: lit ? ((v, a) => '0 0 0 ' + (1 + v).toFixed(1) + 'px ' + th.white + a(.12 + .88 * v) + ',0 0 ' + (3 + 7 * v).toFixed(1) + 'px ' + (1 + 3 * v).toFixed(1) + 'px ' + th.ring + a(v) + ',0 0 ' + (6 + 22 * v).toFixed(1) + 'px ' + (7 * v).toFixed(1) + 'px ' + lead + a(.85 * v))(s.bright / 100, (x) => Math.round(255 * x).toString(16).padStart(2, '0')) : 'none',
      speed: s.speed, setSpeed: (e) => this.setState({ speed: +e.target.value }), speedBg: fill(s.speed, lead),
      hasSub: s.mode > 4, hasSpeed: s.mode !== 1, modeName: mname, tileH: s.mode > 4 ? '60px' : '112px',
      modes: MODES.map(([id, name]) => ({ name, sel: id === s.mode, z: id === s.mode ? 1 : 0, neon: id === s.mode && lit ? '0 0 0 2px ' + th.white + ',0 0 7px 3px ' + th.ring + ',0 0 16px 4px ' + th.ring + '80' : 'none', shape: ['20px 6px 6px 6px', '6px', '6px 20px 6px 6px', '6px 6px 6px 20px', '6px', '6px 6px 20px 6px'][MODES.findIndex((m) => m[0] === id)], bg: id === s.mode ? pick : th.off, ink: id === s.mode ? dark : th.offInk, strip: strip(id, id === s.mode ? s.sub : 10, c), pick: set({ mode: id, on: true }) })),
      subs: PAT.map((_, i) => ({ label: mname + ' ' + (i + 1), sel: s.sub === i + 1, ring: s.sub === i + 1 ? '0 0 0 3px #fff' : 'none', bg: pat(s.mode, i + 1), pick: set({ sub: i + 1, on: true }) })),
      saved: s.saved.map((p, i) => ({ name: p.name, detail: title(p) + ', ' + p.bright + '%', strip: strip(p.mode, p.sub, rgb(p.color)), cls: same(p) ? '' : 'glass', bw: same(p) ? '0' : '1px', bg: same(p) ? pick : undefined, soft: same(p) ? dark : th.soft, ink: same(p) ? dark : '#f2f7ff', use: set({ mode: p.mode, sub: p.sub, color: p.color, bright: p.bright, speed: p.speed, on: true }), rename: (e) => { const v = e.target.value; this.setState((q) => ({ saved: q.saved.map((x, j) => j === i ? Object.assign({}, x, { name: v }) : x) })); }, removeLabel: 'Remove ' + p.name, remove: set({ saved: s.saved.filter((_, j) => j !== i) }) })),
      quick: s.saved.slice(0, 4).map((p, i) => ({ name: p.name, shape: i % 2 ? '0 23px 23px 0' : '23px 0 0 23px', bg: same(p) ? pick : th.off, ink: same(p) ? dark : th.offInk, strip: p.mode > 4 ? pat(p.mode, p.sub).replace('90deg', '180deg') : rgb(p.color), use: set({ mode: p.mode, sub: p.sub, color: p.color, bright: p.bright, speed: p.speed, on: true }) })),
      savedCount: s.saved.length, full: s.saved.length >= 10, editing: s.editing, viewing: !s.editing, toggleEdit: set({ editing: !s.editing }), editText: s.editing ? 'Done' : 'Edit',
      save: set({ saved: s.saved.concat([Object.assign({ name: title(s).slice(0, 16) }, now)]) }),
      volts: offline || !s.volt ? '' : s.volt.now.toFixed(1) + ' V',
      guards: GUARD.map(([name], i) => ({ name, sel: guard === i, bg: guard === i ? pick : th.off, shape: i === 0 ? '22px 0 0 22px' : i === 3 ? '0 22px 22px 0' : '0', ink: guard === i ? dark : offline ? th.soft : th.offInk, pick: () => { if (i) Android.guard(i); this.setState({ confirmOff: !i && guard !== 0 }); } })),
      guardText: offline ? 'Connect a lamp to see and change this.' : s.confirmOff ? 'Turn protection off? The lamps will stay on until the battery is flat.' : !s.volt ? 'Asking the lamps for their setting.' : guard > 0 ? GUARD[guard][1] : guard === 0 ? 'Protection is off. The lamps will stay on until the battery is flat.' : 'The lamps have a custom setting: off under ' + s.volt.low.toFixed(1) + ' V. Pick one above to replace it.',
      confirmOff: s.confirmOff && !offline, keepGuard: set({ confirmOff: false }), dropGuard: () => { Android.guard(0); this.setState({ confirmOff: false }); },
      more: s.more, toggleMore: set({ more: !s.more }), moreText: s.more ? 'Hide' : 'Show',
      password: s.password, setPassword: (e) => { const password = e.target.value.trim(); this.setState({ password }); Android.password(password); }, log: s.log,
      known: s.lamps.map((l) => ({ name: l.name, detail: ['Not connected', 'Connecting', 'Connected'][l.state], label: 'Forget ' + l.name, go: () => Android.forget(l.address) })),
      browsing: s.browsing, toggleBrowse: () => Android.browse(!s.browsing, s.showAll), browseBg: s.browsing ? pick : th.off, browseInk: s.browsing ? dark : th.offInk, browseText: s.browsing ? 'Done' : 'Pick lamps by hand',
      nearbyText: s.nearby.length ? 'Nearby now' : s.showAll ? 'Nothing heard yet.' : 'No fog lamps heard yet. Check that they have power and that the Type S app is closed.',
      nearby: s.nearby.map((d) => ({ name: d.name || 'No name', detail: d.address + ', ' + d.rssi + ' dBm' + (d.lamp ? ', fog lamp' : ''), label: 'Use ' + (d.name || d.address), go: () => Android.pick(d.address) })),
      showAll: s.showAll, toggleAll: () => { this.setState({ showAll: !s.showAll }); Android.browse(true, !s.showAll); }, allText: s.showAll ? 'Show fog lamps only' : 'Show all devices',
      tabs: [['color', 'Color'], ['fx', 'Modes'], ['saved', 'Saved'], ['setup', 'Setup']].map(([id, name], i) => { const cur = s.tab === id; return { name, cur: cur ? 'page' : 'false', go: set({ tab: id }), shape: '6px', bg: cur ? th.white : i % 2 ? th.on : th.slate, ink: '#04060b', ring: cur && !offline ? '0 0 0 2px ' + th.ring + ', 0 0 16px 3px ' + th.ring + '99' : 'none' }; })
    };
  }
}

const app = new App();
// Java's side of the conversation: lamps, nearby devices, battery and log.
window.Native = { on: (news) => app.setState(news) };
Android.ready();
