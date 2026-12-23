'use strict';

/*
 * Omadesk Remote browser controller.
 * Pure-JS crypto via /vendor.js (@noble/curves, @noble/ciphers, @noble/hashes) so the page
 * works on plain-HTTP LAN origins where SubtleCrypto is unavailable. Only
 * crypto.getRandomValues is required from the platform.
 */

const INFO_PREFIX = 'omadesk/remote/v1/';
const IV_LEN = 12;
const TAG_LEN = 16;
const MAX_FRAME = 8192;
const MAX_PLAINTEXT = 4096;
const SPKI_PREFIX = new Uint8Array([
  0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
  0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
]);
const ROLES = ['gamepad', 'pointer', 'view'];
const ROLE_LABEL = {
  gamepad: 'Gamepad (Player 2)',
  pointer: 'Touchpad pointer',
  view: 'View only',
};
const RETRY_DELAYS = [500, 1000, 2000];
const STORE_NAME = 'omadesk.remote.name';
const RESUME_PREFIX = 'omadesk.remote.rt.';
const TOKEN_RE = /^[A-Za-z0-9_-]{1,64}$/;

function getNoble() {
  const n = globalThis.OmadeskNoble;
  if (!n || typeof n.gcm !== 'function' || typeof n.hkdf !== 'function' || typeof n.sha256 !== 'function' || !n.p256) {
    throw new Error('Crypto library unavailable.');
  }
  return n;
}

function randomBytes(n) {
  const c = globalThis.crypto;
  if (!c || typeof c.getRandomValues !== 'function') throw new Error('No secure random source.');
  const out = new Uint8Array(n);
  c.getRandomValues(out);
  return out;
}

function utf8(str) {
  return new TextEncoder().encode(str);
}

function utf8Decode(bytes) {
  return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
}

/* ---------------- base64url (strict, unpadded) ---------------- */

const B64U_RE = /^[A-Za-z0-9_-]*$/;

function b64uEncode(bytes) {
  const u8 = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let bin = '';
  for (let i = 0; i < u8.length; i += 0x8000) {
    bin += String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000));
  }
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function b64uDecode(str) {
  if (typeof str !== 'string' || !B64U_RE.test(str) || str.length % 4 === 1) {
    throw new Error('Invalid base64url.');
  }
  let b64 = str.replace(/-/g, '+').replace(/_/g, '/');
  while (b64.length % 4) b64 += '=';
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  if (b64uEncode(out) !== str) throw new Error('Non-canonical base64url.');
  return out;
}

/* ---------------- Join link payload ---------------- */

// host[:port] / [ipv6]:port authority characters (matches the Kotlin RemoteLink codec).
const AUTHORITY_RE = /^[A-Za-z0-9.\-:\[\]]+$/;

function parseJoinPayload(rawHash, nowMs) {
  if (nowMs === undefined) nowMs = Date.now();
  const fail = (code, message) => ({ ok: false, code, message });
  const BAD = 'This join link is damaged or incomplete.';
  let raw = typeof rawHash === 'string' ? rawHash : '';
  if (raw.charAt(0) === '#') raw = raw.slice(1);
  if (!raw) return fail('missing', 'No join link was found in this address.');
  if (raw.length > 2048) return fail('malformed', BAD);
  let data;
  try {
    data = JSON.parse(utf8Decode(b64uDecode(raw)));
  } catch (_) {
    return fail('malformed', BAD);
  }
  if (!data || typeof data !== 'object' || Array.isArray(data)) return fail('malformed', BAD);
  if (data.v !== 1) return fail('version', 'This join link uses an unsupported version.');
  if (typeof data.s !== 'string' || typeof data.t !== 'string') return fail('malformed', BAD);
  let sessionBytes;
  let ticketBytes;
  try {
    sessionBytes = b64uDecode(data.s);
    ticketBytes = b64uDecode(data.t);
  } catch (_) {
    return fail('malformed', BAD);
  }
  if (sessionBytes.length !== 16 || ticketBytes.length !== 16) return fail('malformed', BAD);
  if (typeof data.e !== 'number' || !Number.isFinite(data.e) || data.e <= 0) return fail('malformed', BAD);
  if (data.e * 1000 <= nowMs) return fail('expired', 'This join link has expired.');
  // `a` (LAN host:port) is optional when `u` (tunnel https origin) is present, and vice versa;
  // the host omits `a` when there is no shareable LAN address (mobile data only).
  let lan = null;
  if (data.a !== undefined && data.a !== null && data.a !== '') {
    if (typeof data.a !== 'string' || data.a.length > 255 || !AUTHORITY_RE.test(data.a)) {
      return fail('malformed', BAD);
    }
    lan = data.a;
  }
  let tunnel = null;
  if (data.u !== undefined && data.u !== null && data.u !== '') {
    if (typeof data.u !== 'string' || data.u.length > 255) return fail('malformed', BAD);
    try {
      const url = new URL(data.u);
      if (url.protocol !== 'https:' || !url.host || url.username || url.password) throw new Error('bad');
      // Origin only: no path, query, fragment or trailing slash (contract format).
      if (url.pathname !== '/' || url.search || url.hash || /\/$/.test(data.u)) throw new Error('bad');
      tunnel = data.u;
    } catch (_) {
      return fail('malformed', BAD);
    }
  }
  if (lan === null && tunnel === null) return fail('malformed', BAD);
  return {
    ok: true,
    payload: Object.freeze({
      v: 1,
      s: data.s,
      t: data.t,
      e: data.e,
      a: lan,
      u: tunnel,
      sessionBytes,
      ticketBytes,
    }),
  };
}

/* ---------------- Pure-JS crypto (noble) ---------------- */

function clamp(v, min, max) {
  return v < min ? min : v > max ? max : v;
}

function finite(v, def) {
  return typeof v === 'number' && Number.isFinite(v) ? v : def;
}

function round3(v) {
  return Math.round(v * 1000) / 1000;
}

function hexUpper(bytes) {
  const digits = '0123456789ABCDEF';
  let out = '';
  for (let i = 0; i < bytes.length; i++) {
    const b = bytes[i];
    out += digits.charAt(b >>> 4) + digits.charAt(b & 15);
  }
  return out;
}

function packSpki(publicKey) {
  if (!(publicKey instanceof Uint8Array) || publicKey.length !== 65 || publicKey[0] !== 4) {
    throw new Error('Invalid public key.');
  }
  const out = new Uint8Array(91);
  out.set(SPKI_PREFIX, 0);
  out.set(publicKey, 26);
  return out;
}

function parseSpki(bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.length !== 91) throw new Error('Invalid public key.');
  for (let i = 0; i < SPKI_PREFIX.length; i++) {
    if (bytes[i] !== SPKI_PREFIX[i]) throw new Error('Invalid public key.');
  }
  if (bytes[26] !== 4) throw new Error('Invalid public key.');
  const point = bytes.slice(26);
  getNoble().p256.Point.fromBytes(point); // rejects off-curve / infinity / wrong encoding
  return point;
}

function generateKeyPair() {
  const N = getNoble();
  for (let i = 0; i < 32; i++) {
    const secretKey = randomBytes(32);
    if (N.p256.utils.isValidSecretKey(secretKey)) {
      const publicKey = N.p256.getPublicKey(secretKey, false); // 65-byte uncompressed point
      const spki = packSpki(publicKey);
      return { secretKey, publicKey, spki, spkiB64u: b64uEncode(spki) };
    }
  }
  throw new Error('Could not generate a key pair.');
}

/**
 * Derives the session key exactly per contract:
 * shared = raw 32-byte X of P-256 ECDH; key = HKDF-SHA256(shared, salt=ticket,
 * info="omadesk/remote/v1/"+session); sas = SHA-256(key)[0..2] uppercase hex.
 */
function deriveKeyMaterial(secretKey, hostPoint65, ticketBytes, sessionB64u) {
  const N = getNoble();
  const sharedFull = N.p256.getSharedSecret(secretKey, hostPoint65, false); // 65 bytes 0x04||X||Y
  if (sharedFull.length !== 65) throw new Error('Unexpected shared secret length.');
  const shared = sharedFull.slice(1, 33);
  sharedFull.fill(0);
  const info = utf8(INFO_PREFIX + sessionB64u);
  const key = N.hkdf(N.sha256, shared, ticketBytes, info, 32);
  shared.fill(0);
  const digest = N.sha256(key);
  const sas = hexUpper(digest.slice(0, 2));
  return { key, sas };
}

/** Encrypts JSON into a frame `[12-byte IV][ciphertext || 16-byte tag]` using the given IV. */
function encryptFrame(rawKey, iv, obj) {
  if (!(iv instanceof Uint8Array) || iv.length !== IV_LEN) throw new Error('Bad IV.');
  const plain = utf8(JSON.stringify(obj));
  if (plain.length > MAX_PLAINTEXT) throw new Error('Message too large.');
  const sealed = getNoble().gcm(rawKey, iv).encrypt(plain);
  if (IV_LEN + sealed.length > MAX_FRAME) throw new Error('Frame too large.');
  const frame = new Uint8Array(IV_LEN + sealed.length);
  frame.set(iv, 0);
  frame.set(sealed, IV_LEN);
  return frame;
}

/** Decrypts and parses a binary frame. Throws on bad size, bad tag, bad UTF-8 or bad JSON. */
function decryptFrame(rawKey, frame) {
  const bytes = frame instanceof Uint8Array ? frame : new Uint8Array(frame);
  if (bytes.length < IV_LEN + TAG_LEN || bytes.length > MAX_FRAME) throw new Error('Bad frame length.');
  const iv = bytes.subarray(0, IV_LEN);
  const sealed = bytes.subarray(IV_LEN);
  const open = getNoble().gcm(rawKey, iv).decrypt(sealed);
  if (open.length > MAX_PLAINTEXT) throw new Error('Plaintext too large.');
  return JSON.parse(utf8Decode(open));
}

/* ---------------- Pure input helpers ---------------- */

function cleanName(raw) {
  const s = String(raw === null || raw === undefined ? '' : raw)
    .replace(/[\u0000-\u001f\u007f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 32)
    .trim();
  return s || 'Player';
}

function sanitizeHost(raw, max) {
  const limit = max || 160;
  return String(raw === null || raw === undefined ? '' : raw)
    .replace(/[\u0000-\u001f\u007f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, limit);
}

/** Left stick style vector: y down positive, deadzone 0.08, rescaled to full range. */
function stickFromVector(dx, dy, radius, deadzone) {
  const dz = deadzone === undefined ? 0.08 : deadzone;
  if (!(radius > 0)) return { x: 0, y: 0 };
  const x = dx / radius;
  const y = dy / radius;
  const mag = Math.hypot(x, y);
  if (!Number.isFinite(mag) || mag <= dz) return { x: 0, y: 0 };
  const m = Math.min(1, mag);
  const out = (m - dz) / (1 - dz);
  return { x: round3((x / mag) * out), y: round3((y / mag) * out) };
}

/** 8-way hat: 0 neutral, 1 N, 2 NE, 3 E, 4 SE, 5 S, 6 SW, 7 W, 8 NW. */
function hatFromVector(dx, dy, radius, deadzone) {
  const dz = deadzone === undefined ? 0.2 : deadzone;
  if (!(radius > 0)) return 0;
  if (Math.hypot(dx, dy) < radius * dz) return 0;
  const idx = ((Math.round(Math.atan2(dy, dx) / (Math.PI / 4)) % 8) + 8) % 8;
  return [3, 4, 5, 6, 7, 8, 1, 2][idx];
}

/** Mirrors GamepadMath.evalStick: radial deadzone then power curve, unit-clamped. */
function evalStick(dx, dy, travelR, deadzone, gamma) {
  const dz = clamp(finite(deadzone, PAD_DEADZONE), 0.02, 0.45);
  const g = clamp(finite(gamma, PAD_GAMMA), 0.5, 3);
  if (!(travelR > 0.001) || !Number.isFinite(dx) || !Number.isFinite(dy)) {
    return { x: 0, y: 0, rawMag: 0, active: false };
  }
  const dist = Math.hypot(dx, dy);
  if (!(dist > 0.0001)) return { x: 0, y: 0, rawMag: 0, active: false };
  const rawMag = Math.min(1, dist / travelR);
  if (rawMag <= dz) return { x: 0, y: 0, rawMag, active: false };
  const curved = Math.pow((rawMag - dz) / (1 - dz), g);
  return {
    x: round3(clamp((dx / dist) * curved, -1, 1)),
    y: round3(clamp((dy / dist) * curved, -1, 1)),
    rawMag,
    active: true,
  };
}

/** Ray-circle clamp for the stick cap; coordinates are offsets from the well center. */
function stickCapOffset(wellR, capR, ox, oy, kx, ky) {
  const r = Number.isFinite(wellR) && wellR > 0 ? wellR : 0;
  const capRadius = clamp(Number.isFinite(capR) ? capR : r * 0.28, 0, r);
  const travel = Math.max(0, r - capRadius);
  let oxv = Number.isFinite(ox) ? ox : 0;
  let oyv = Number.isFinite(oy) ? oy : 0;
  const od = Math.hypot(oxv, oyv);
  if (od > travel && od > 0) {
    oxv = oxv * travel / od;
    oyv = oyv * travel / od;
  }
  const kxv = Number.isFinite(kx) ? kx : oxv;
  const kyv = Number.isFinite(ky) ? ky : oyv;
  const dx = kxv - oxv;
  const dy = kyv - oyv;
  const len = Math.hypot(dx, dy);
  if (!Number.isFinite(len) || len <= 0.00001 || travel <= 0) return [oxv, oyv];
  const ux = dx / len;
  const uy = dy / len;
  const ex = oxv;
  const ey = oyv;
  const b = ex * ux + ey * uy;
  const c = ex * ex + ey * ey - travel * travel;
  const disc = Math.max(0, b * b - c);
  const tMax = Math.max(0, -b + Math.sqrt(disc));
  const t = Math.max(0, Math.min(len, tMax));
  let rx = oxv + ux * t;
  let ry = oyv + uy * t;
  const rd = Math.hypot(rx, ry);
  if (rd > travel && rd > 0) {
    rx = rx * travel / rd;
    ry = ry * travel / rd;
  }
  return [Number.isFinite(rx) ? rx : 0, Number.isFinite(ry) ? ry : 0];
}

const HAT_BY_SECTOR = [3, 4, 5, 6, 7, 8, 1, 2];

function wrapDeg(d) {
  let x = d % 360;
  if (x > 180) x -= 360;
  if (x < -180) x += 360;
  return x;
}

function dpadSectorForAngle(deg, cardHalf) {
  const d = ((deg % 360) + 360) % 360;
  const diagHalf = 45 - cardHalf;
  if (d < cardHalf) return 0;
  if (d < cardHalf + 2 * diagHalf) return 1;
  if (d < 90 + cardHalf) return 2;
  if (d < 90 + cardHalf + 2 * diagHalf) return 3;
  if (d < 180 + cardHalf) return 4;
  if (d < 180 + cardHalf + 2 * diagHalf) return 5;
  if (d < 270 + cardHalf) return 6;
  if (d < 270 + cardHalf + 2 * diagHalf) return 7;
  return 0;
}

/**
 * Mirrors GamepadMath.evalDpad: center enter/exit radius hysteresis plus a
 * +/-4 degree boundary hysteresis so sliding across diagonals never chatters.
 * Returns the sector (0=E clockwise) and the Xbox hat code (0..8).
 */
function evalDpad(dx, dy, radius, prevSector, cardinal) {
  if (!(radius > 0.001)) return { sector: -1, hat: 0 };
  const dist = Math.hypot(dx, dy);
  const hasPrev = Number.isInteger(prevSector) && prevSector >= 0;
  if (!hasPrev && dist < radius * 0.22) return { sector: -1, hat: 0 };
  if (hasPrev && dist < radius * 0.16) return { sector: -1, hat: 0 };
  const deg = (Math.atan2(dy, dx) * 180) / Math.PI;
  const cardHalf = cardinal ? 27 : 22.5;
  const raw = dpadSectorForAngle(deg, cardHalf);
  if (!hasPrev || raw === prevSector) return { sector: raw, hat: HAT_BY_SECTOR[raw] };
  const center = prevSector * 45;
  const half = prevSector % 2 === 0 ? cardHalf : 45 - cardHalf;
  if (Math.abs(wrapDeg(deg - center)) <= half + 4) {
    return { sector: prevSector, hat: HAT_BY_SECTOR[prevSector] };
  }
  return { sector: raw, hat: HAT_BY_SECTOR[raw] };
}

/**
 * Continuous ABXY cluster (GamepadMath.evalFaceCluster): circular hits,
 * adjacent thumb-roll chord lenses and an outer halo snap to the nearest
 * button. [centers] is in A, B, X, Y order with their HID bits.
 */
function evalFaceMask(x, y, centers, btnR) {
  if (!centers || centers.length < 4 || !(btnR > 0)) return 0;
  const hitSq = (btnR * 1.18) * (btnR * 1.18);
  const d = [0, 0, 0, 0];
  for (let i = 0; i < 4; i++) {
    const dx = x - centers[i].cx;
    const dy = y - centers[i].cy;
    d[i] = dx * dx + dy * dy;
  }
  let mask = 0;
  for (let i = 0; i < 4; i++) if (d[i] <= hitSq) mask |= centers[i].bit;
  let best = d[0];
  let bestBit = centers[0].bit;
  for (let i = 1; i < 4; i++) if (d[i] < best) { best = d[i]; bestBit = centers[i].bit; }
  // Adjacent pairs in A,B,X,Y order: A-B, B-Y, Y-X, X-A (never opposite pairs).
  const pairs = [[0, 1], [1, 3], [3, 2], [2, 0]];
  for (const [a, b] of pairs) {
    const lens = 0.65 * Math.hypot(centers[a].cx - centers[b].cx, centers[a].cy - centers[b].cy);
    if (d[a] <= lens * lens && d[b] <= lens * lens) mask |= centers[a].bit | centers[b].bit;
  }
  return mask !== 0 ? mask : bestBit;
}

function buildPadMessage(seq, state) {
  return {
    type: 'pad',
    seq: seq >>> 0,
    lx: round3(clamp(finite(Number(state.lx), 0), -1, 1)),
    ly: round3(clamp(finite(Number(state.ly), 0), -1, 1)),
    rx: round3(clamp(finite(Number(state.rx), 0), -1, 1)),
    ry: round3(clamp(finite(Number(state.ry), 0), -1, 1)),
    lt: round3(clamp(finite(Number(state.lt), 0), 0, 1)),
    rt: round3(clamp(finite(Number(state.rt), 0), 0, 1)),
    buttons: (Number(state.buttons) | 0) & 0x7ff,
    hat: clamp(Number(state.hat) | 0, 0, 8),
  };
}

function buildPointerMessage(seq, state) {
  return {
    type: 'pointer',
    seq: seq >>> 0,
    dx: clamp(Math.trunc(finite(Number(state.dx), 0)), -512, 512),
    dy: clamp(Math.trunc(finite(Number(state.dy), 0)), -512, 512),
    buttons: (Number(state.buttons) | 0) & 7,
    wheel: clamp(Math.trunc(finite(Number(state.wheel), 0)), -10, 10),
  };
}

/* ======================================================================== */
/*                              Browser app                                 */
/* ======================================================================== */

const el = {};
const inputResets = [];

const Conn = {
  gen: 0,
  ws: null,
  pair: null,
  rawKey: null,
  sas: '',
  hostName: 'Omadesk host',
  stage: 'idle', // idle | connecting | handshaking | joining | pending | joined | reconnecting | closed
  want: false,
  terminal: false,
  leaving: false,
  everJoined: false,
  attempts: 0, // reconnect attempts used since the last successful first join or explicit Join
  retryTimer: 0,
  tickTimer: 0,
  pingTimer: 0,
  rumbleTimer: 0,
  wakeLock: null,
  joined: null,
  role: 'gamepad',
  joinName: 'Player',
  seq: 1,
  pingSeq: 1,
  pings: new Map(),
  lastRtt: null,
  payload: null,
};

const Pad = {
  lx: 0, ly: 0, rx: 0, ry: 0, lt: 0, rt: 0, buttons: 0, hat: 0,
  dirty: false, urgent: false, lastSentAt: 0,
  buttonPointers: new Map(), // pointerId -> {bit, node}
  triggerPointers: new Map(), // pointerId -> {which, node}
  guideHeld: false,
  guideFired: false,
};

/* Controller input constants (same defaults as the native Gamepad deck). */
const PAD_DEADZONE = 0.14;
const PAD_GAMMA = 1.4;
const STICK_TRAVEL_FRAC = 0.72;
const STICK_LEASH_FRAC = 0.065 / 0.215;
const STICK_DEADZONE_DEFAULT = 0.14;
const DOUBLE_TAP_MS = 220;
const GUIDE_HOLD_MS = 250;
const BACK_HOLD_MS = 450;

const Stick = {
  l: { pid: null, cx: 0, cy: 0, ox: 0, oy: 0, radius: 1, travel: 1, leash: 1, node: null, cap: null, lastDownAt: -1e9, clickHeld: false, lastTapUp: -1e9, downAt: 0, moved: false },
  r: { pid: null, cx: 0, cy: 0, ox: 0, oy: 0, radius: 1, travel: 1, leash: 1, node: null, cap: null, lastDownAt: -1e9, clickHeld: false, lastTapUp: -1e9, downAt: 0, moved: false },
};
const Dpad = { pid: null, cx: 0, cy: 0, radius: 1, sector: -1 };
const Mini = { pid: null, ox: 0, oy: 0, radius: 1, x: 0, y: 0 };
const Face = { pointers: new Map(), centers: [], btnRadius: 1, clusterRadius: 1, capturePad: 1 };
const Guide = { pid: null, timer: 0, startAt: 0 };
const Back = { pid: null, timer: 0, startAt: 0, fired: false };

/* Web controller chrome (mirrors the in-app Gamepad deck preferences). */
const UI = {
  preset: 'xbox',
  swap: false,
  rumble: true,
  settingsOpen: false,
  miniPad: true,        // center bay on/off (Prefs.gamepadMiniPad)
  bayMode: 1,           // 1 right stick; 0 mouse is gated by the host role protocol
  triggerMode: 0,       // 0 quick full | 1 slide analog
  floating: true,       // stick origin follows the thumb (leashed)
  deadzone: 14,         // percent 5..30 (Prefs.gamepadStickDeadzone)
  curve: 'balanced',    // lin | balanced | fine
  dpadBias: 'eight',    // eight | four
  l3Latch: false,
  l3Latched: false,
  haptics: true,
  locked: false,
};
const CURVE_GAMMA = { lin: 1.0, balanced: 1.4, fine: 1.8 };
const PAD_SETTINGS_KEY = 'omadesk.remote.pad.v1';
/* Legacy per-key storage from the first 1:1 pass; migrated once into the v1 blob. */
const LEGACY_UI_KEYS = {
  preset: 'omadesk.remote.preset', swap: 'omadesk.remote.swap',
  rumble: 'omadesk.remote.vibrate', miniPad: 'omadesk.remote.minipad',
  bayMode: 'omadesk.remote.baymode', triggerMode: 'omadesk.remote.trigger',
  floating: 'omadesk.remote.floating', l3Latch: 'omadesk.remote.l3latch',
};
/* Compatibility alias while the 1:1 controller settings sheet is rebuilt. */
const UI_KEYS = LEGACY_UI_KEYS;
/* Slot assignment per preset; the same four widgets move between the four
   circle slots exactly like GamepadLayout switches leftPri/leftSec/rightPri/rightSec. */
const PRESETS = {
  xbox: { 'pri-l': 'stick-l', 'sec-l': 'dpad', 'pri-r': 'face', 'sec-r': 'stick-r' },
  retro: { 'pri-l': 'dpad', 'sec-l': 'stick-l', 'pri-r': 'face', 'sec-r': 'stick-r' },
  dual: { 'pri-l': 'stick-l', 'sec-l': 'dpad', 'pri-r': 'stick-r', 'sec-r': 'face' },
};

const Ptr = {
  pointers: new Map(), // pointerId -> {x, y, t, moved, dist, startAccX, startAccY}
  gesture: null, // {maxCount, moved, t0}
  buttons: 0,
  buttonPointers: new Map(), // pointerId -> {bit, node}
  accX: 0, accY: 0, wheelAcc: 0,
  flushTimer: 0,
  lastTapUp: -1e9,
  dragging: false,
};

let activeScreen = 'loading';
let lastVibrateAt = -1e9;

/* ---------------- DOM helpers ---------------- */

function byId(id) {
  return document.getElementById(id);
}

function setText(node, text) {
  if (node) node.textContent = String(text === null || text === undefined ? '' : text);
}

function storeGet(store, key) {
  try { return store.getItem(key); } catch (_) { return null; }
}

function storeSet(store, key, value) {
  try { store.setItem(key, value); return true; } catch (_) { return false; }
}

function storeRemove(store, key) {
  try { store.removeItem(key); } catch (_) { /* ignore */ }
}

function initElements() {
  const ids = [
    'error-title', 'error-msg',
    'join-form', 'name-input', 'join-btn', 'join-status', 'role-hint',
    'pending-title', 'pending-sub', 'sas-wrap', 'sas-code', 'pending-role', 'pending-cancel',
    'pad-badge', 'pad-name', 'pad-sub', 'pad-leave', 'pad-area', 'pad-field', 'gp',
    'btn-lt', 'btn-rt', 'btn-lb', 'btn-rb', 'btn-l3', 'btn-r3', 'btn-back', 'btn-set',
    'btn-select', 'btn-guide', 'btn-start', 'back-label', 'hid-pip', 'center-bay', 'bay-touch',
    'rumble-dot', 'stick-l', 'stick-r', 'dpad', 'face',
    'pad-settings', 'pad-settings-close', 'pad-settings-x', 'opt-swap', 'opt-vibrate', 'opt-floating', 'opt-l3latch',
    'ptr-badge', 'ptr-name', 'ptr-sub', 'ptr-leave', 'touchpad', 'ptr-left', 'ptr-mid', 'ptr-right',
    'view-sub', 'view-player', 'view-host', 'view-leave',
  ];
  for (const id of ids) {
    const key = id.replace(/-([a-z])/g, (_, c) => c.toUpperCase());
    el[key] = byId(id);
  }
}

const SCREENS = ['error', 'join', 'pending', 'pad', 'pointer', 'view'];

function setScreen(name) {
  const prev = activeScreen;
  activeScreen = name;
  for (const s of SCREENS) {
    const node = byId('screen-' + s);
    if (node) node.hidden = s !== name;
  }
  document.body.dataset.screen = name;
  if (name === 'pad' || name === 'pointer') document.body.classList.add('in-game');
  else document.body.classList.remove('in-game');
  if (prev !== name) {
    const screen = byId('screen-' + name);
    const target = (screen && screen.querySelector('h1'))
      || (screen && name === 'pad' && screen.querySelector('.pad-area'))
      || (screen && name === 'pointer' && screen.querySelector('.touchpad'));
    if (target) {
      target.setAttribute('tabindex', '-1');
      try { target.focus({ preventScroll: true }); } catch (_) { try { target.focus(); } catch (_) { /* ignore */ } }
    }
  }
}

function updateConn(kind, text) {
  const pills = document.querySelectorAll('.conn-pill');
  for (let i = 0; i < pills.length; i++) {
    const pill = pills[i];
    pill.classList.remove('ok', 'warn', 'bad');
    if (kind) pill.classList.add(kind);
    setText(pill.querySelector('.conn-text'), text);
  }
  // The little pip on the Back key mirrors the app's HID-ready square.
  if (el.hidPip) el.hidPip.className = 'gp-hid-pip' + (kind ? ' ' + kind : '');
}

function showError(message, title) {
  setScreen('error');
  setText(el.errorTitle, title || "Can't join");
  setText(el.errorMsg, message || 'Something went wrong.');
}

function setJoinStatus(message, info) {
  if (!el.joinStatus) return;
  const text = sanitizeHost(message || '', 240);
  el.joinStatus.hidden = !text;
  el.joinStatus.classList.toggle('info', !!info);
  setText(el.joinStatus, text);
}

/* ---------------- Storage ---------------- */

function readResumeToken() {
  if (!Conn.payload) return null;
  const tok = storeGet(sessionStorage, RESUME_PREFIX + Conn.payload.s);
  if (typeof tok === 'string' && TOKEN_RE.test(tok)) return tok;
  if (tok !== null) storeRemove(sessionStorage, RESUME_PREFIX + Conn.payload.s);
  return null;
}

function saveResumeToken(tok) {
  if (Conn.payload && typeof tok === 'string' && TOKEN_RE.test(tok)) {
    storeSet(sessionStorage, RESUME_PREFIX + Conn.payload.s, tok);
  }
}

function clearResumeToken() {
  if (Conn.payload) storeRemove(sessionStorage, RESUME_PREFIX + Conn.payload.s);
}

/* ---------------- Role / join form ---------------- */

function currentRoleChoice() {
  const checked = document.querySelector('input[name="role"]:checked');
  return checked && ROLES.indexOf(checked.value) >= 0 ? checked.value : 'gamepad';
}

function updateRoleHint() {
  const hints = {
    gamepad: 'Joins as Player 2 (or the next free player slot) after the host approves.',
    pointer: "Touchpad gives full mouse control of the host's phone or desktop. Only join if you trust the host and expect this request.",
    view: 'View-only: you will see session status and send no input.',
  };
  const role = currentRoleChoice();
  setText(el.roleHint, hints[role] || hints.gamepad);
  if (el.roleHint) el.roleHint.classList.toggle('danger', role === 'pointer');
}

function syncRoleRadios() {
  const inputs = document.querySelectorAll('input[name="role"]');
  for (let i = 0; i < inputs.length; i++) {
    inputs[i].checked = inputs[i].value === Conn.role;
  }
  updateRoleHint();
}

function randomInt(n) {
  const b = randomBytes(4);
  const v = ((b[0] << 24) | (b[1] << 16) | (b[2] << 8) | b[3]) >>> 0;
  return v % n;
}

function initJoinForm() {
  const saved = storeGet(localStorage, STORE_NAME);
  if (saved) el.nameInput.value = cleanName(saved);
  else el.nameInput.value = 'Player ' + (1000 + randomInt(9000));
  Conn.role = 'gamepad';
  syncRoleRadios();
  setJoinStatus('');
}

/* ---------------- Connection / handshake ---------------- */

function wsUrl() {
  return (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws';
}

function isJoined() {
  return Conn.stage === 'joined' && Conn.joined !== null && Conn.rawKey !== null && !!Conn.ws && Conn.ws.readyState === 1;
}

function wipeKey() {
  if (Conn.rawKey) {
    Conn.rawKey.fill(0);
    Conn.rawKey = null;
  }
  if (Conn.pair) {
    try { Conn.pair.secretKey.fill(0); } catch (_) { /* ignore */ }
    Conn.pair = null;
  }
}

function closeSocket() {
  const ws = Conn.ws;
  Conn.ws = null;
  if (!ws) return;
  ws.onopen = null;
  ws.onmessage = null;
  ws.onclose = null;
  ws.onerror = null;
  try {
    if (ws.readyState === 0 || ws.readyState === 1) ws.close(1000, 'bye');
  } catch (_) { /* ignore */ }
}

function sendEncrypted(obj) {
  const ws = Conn.ws;
  const key = Conn.rawKey;
  if (!ws || ws.readyState !== 1 || !key) return false;
  try {
    const frame = encryptFrame(key, randomBytes(IV_LEN), obj);
    ws.send(frame.buffer);
    return true;
  } catch (_) {
    return false;
  }
}

function startJoin() {
  if (!Conn.payload || Conn.want || Conn.leaving) return;
  const role = currentRoleChoice();
  const name = cleanName(el.nameInput.value);
  el.nameInput.value = name;
  storeSet(localStorage, STORE_NAME, name);
  Conn.role = role;
  Conn.joinName = name;
  Conn.want = true;
  Conn.terminal = false;
  Conn.leaving = false;
  Conn.everJoined = false;
  Conn.attempts = 0;
  Conn.joined = null;
  el.joinBtn.disabled = true;
  setJoinStatus('');
  connect();
}

function connect() {
  if (!Conn.want || Conn.terminal) return;
  const myGen = ++Conn.gen;
  if (Conn.retryTimer) { clearTimeout(Conn.retryTimer); Conn.retryTimer = 0; }
  closeSocket();
  wipeKey();
  Conn.stage = 'connecting';
  Conn.sas = '';
  Conn.hostName = 'Omadesk host';
  Conn.seq = 1;
  Conn.pingSeq = 1;
  Conn.pings.clear();

  if (!Conn.everJoined || activeScreen === 'pending') {
    showPendingConnecting();
  } else {
    updateConn('warn', 'Reconnecting…');
  }

  let pair;
  try {
    pair = generateKeyPair();
  } catch (_) {
    Conn.stage = 'closed';
    scheduleReconnect();
    return;
  }
  Conn.pair = pair;

  let ws;
  try {
    ws = new WebSocket(wsUrl());
  } catch (_) {
    wipeKey();
    Conn.stage = 'closed';
    scheduleReconnect();
    return;
  }
  ws.binaryType = 'arraybuffer';
  Conn.ws = ws;

  ws.onopen = function () {
    if (myGen !== Conn.gen) return;
    try {
      ws.send(JSON.stringify({ type: 'hello', v: 1, session: Conn.payload.s, pub: pair.spkiB64u }));
    } catch (_) {
      handleAbrupt(myGen);
      return;
    }
    Conn.stage = 'handshaking';
  };
  ws.onmessage = function (ev) {
    if (myGen !== Conn.gen) return;
    onWireMessage(ev.data);
  };
  ws.onclose = function (ev) {
    if (myGen !== Conn.gen) return;
    onSocketClose(ev.code);
  };
  ws.onerror = function () { /* onclose follows in browsers */ };
}

function onWireMessage(data) {
  if (typeof data === 'string') {
    let msg;
    try { msg = JSON.parse(data); } catch (_) { return; }
    if (!msg || typeof msg !== 'object') return;
    if (msg.type === 'challenge') { onChallenge(msg); return; }
    if (msg.type === 'error') {
      const text = sanitizeHost(msg.message, 240) || 'The host rejected the connection.';
      failTerminal(Conn.everJoined ? 'Disconnected' : "Can't join", text);
    }
    return;
  }
  if (!(data instanceof ArrayBuffer) && !ArrayBuffer.isView(data)) return;
  if (!Conn.rawKey) return;
  let msg;
  try {
    msg = decryptFrame(Conn.rawKey, data);
  } catch (_) {
    return;
  }
  if (!msg || typeof msg !== 'object' || typeof msg.type !== 'string') return;
  onEncrypted(msg);
}

function onChallenge(msg) {
  if (Conn.rawKey) return; // duplicate challenge
  if (msg.v !== 1 || msg.session !== Conn.payload.s || typeof msg.pub !== 'string' || msg.pub.length > 512) {
    failTerminal("Can't join", 'The host sent an unexpected handshake response.');
    return;
  }
  if (typeof msg.name === 'string' && sanitizeHost(msg.name, 40)) {
    Conn.hostName = sanitizeHost(msg.name, 40);
  }
  let hostPoint;
  try {
    hostPoint = parseSpki(b64uDecode(msg.pub));
  } catch (_) {
    failTerminal("Can't join", 'The host sent an invalid security key.');
    return;
  }
  const pair = Conn.pair;
  if (!pair) { failTerminal("Can't join", 'The secure handshake expired.'); return; }
  let derived;
  try {
    derived = deriveKeyMaterial(pair.secretKey, hostPoint, Conn.payload.ticketBytes, Conn.payload.s);
  } catch (_) {
    failTerminal("Can't join", 'Secure key agreement failed.');
    return;
  }
  Conn.rawKey = derived.key;
  Conn.sas = derived.sas;
  try { pair.secretKey.fill(0); } catch (_) { /* ignore */ }
  Conn.pair = null;
  Conn.stage = 'joining';

  const join = { type: 'join', name: Conn.joinName, role: Conn.role };
  const token = readResumeToken();
  if (token) join.resumeToken = token;
  if (!sendEncrypted(join)) {
    handleAbrupt(Conn.gen);
  }
}

function handleAbrupt(myGen) {
  if (myGen !== Conn.gen) return;
  Conn.gen++;
  closeSocket();
  wipeKey();
  stopTimers();
  releaseAllInputs(false);
  Conn.pings.clear();
  Conn.stage = 'closed';
  if (Conn.terminal || Conn.leaving || !Conn.want) return;
  scheduleReconnect();
}

function scheduleReconnect() {
  if (Conn.terminal || Conn.leaving || !Conn.want) return;
  if (Conn.attempts >= RETRY_DELAYS.length) {
    // Bounded: stop retrying and require an explicit Join. No auto loop, no fresh SAS prompts.
    const wasJoined = Conn.everJoined;
    Conn.want = false;
    Conn.everJoined = false;
    Conn.gen++;
    stopTimers();
    wipeKey();
    releaseWakeLock();
    el.joinBtn.disabled = false;
    syncRoleRadios();
    if (Conn.payload) {
      setJoinStatus(wasJoined
        ? "Disconnected. Couldn't reach the host. Join again to reconnect."
        : "Couldn't reach the host. Make sure Remote Play is still running on the phone, then try again.");
      setScreen('join');
    } else {
      showError('No join link was found in this address.', 'Cannot open link');
    }
    return;
  }
  const delay = RETRY_DELAYS[Conn.attempts];
  Conn.attempts++;
  Conn.stage = 'reconnecting';
  updateConn('warn', 'Reconnecting…');
  if (!Conn.everJoined || activeScreen === 'pending') {
    setScreen('pending');
    setText(el.pendingTitle, 'Reconnecting…');
    setText(el.pendingSub, 'Attempt ' + Conn.attempts + ' of ' + RETRY_DELAYS.length + '. Checking whether the host is reachable…');
    el.sasWrap.hidden = true;
    updateConn('warn', 'Reconnecting…');
  }
  if (Conn.retryTimer) clearTimeout(Conn.retryTimer);
  Conn.retryTimer = setTimeout(function () {
    Conn.retryTimer = 0;
    if (Conn.want && !Conn.terminal) connect();
  }, delay);
}

function onSocketClose(code) {
  Conn.ws = null;
  stopTimers();
  releaseAllInputs(false);
  Conn.pings.clear();
  if (Conn.terminal || Conn.leaving || !Conn.want) return;
  wipeKey();
  Conn.stage = 'closed';
  if (code === 4001) {
    failTerminal("Can't join", 'Authentication failed. The link may have expired or been rotated.');
    return;
  }
  if (code === 4003) {
    failTerminal("Can't join", 'The host rejected the connection. The link may have expired or been rotated.');
    return;
  }
  // Do not reset the retry budget by elapsed time: a session that joins and drops repeatedly
  // would otherwise ask the host for fresh approvals forever.
  scheduleReconnect();
}

function failTerminal(title, message) {
  if (Conn.terminal) return;
  Conn.terminal = true;
  Conn.want = false;
  Conn.stage = 'closed';
  Conn.gen++;
  if (Conn.retryTimer) { clearTimeout(Conn.retryTimer); Conn.retryTimer = 0; }
  stopTimers();
  closeSocket();
  wipeKey();
  releaseAllInputs(false);
  releaseWakeLock();
  clearResumeToken();
  Conn.pings.clear();
  Conn.joined = null;
  Conn.everJoined = false;
  el.joinBtn.disabled = false;
  showError(message, title);
}

function leaveSession(infoMessage) {
  if (Conn.leaving) return;
  Conn.leaving = true;
  Conn.want = false;
  Conn.terminal = false;
  const wasJoined = isJoined();
  const role = Conn.role;
  if (wasJoined && role === 'gamepad') {
    releaseAllInputs(false);
    Pad.dirty = true;
    Pad.urgent = true;
    sendPadNow();
  } else if (wasJoined && role === 'pointer') {
    releaseAllInputs(false);
    sendPointerMsg({ dx: 0, dy: 0, buttons: 0, wheel: 0 });
  }
  Conn.gen++;
  if (Conn.retryTimer) { clearTimeout(Conn.retryTimer); Conn.retryTimer = 0; }
  stopTimers();
  releaseAllInputs(false);
  closeSocket();
  wipeKey();
  releaseWakeLock();
  clearResumeToken();
  Conn.stage = 'idle';
  Conn.attempts = 0;
  Conn.everJoined = false;
  Conn.joined = null;
  Conn.pings.clear();
  Conn.sas = '';
  Conn.hostName = 'Omadesk host';
  Conn.leaving = false;
  closePadSettingsSilent();
  el.joinBtn.disabled = false;
  syncRoleRadios();
  setJoinStatus(infoMessage || '', true);
  if (Conn.payload) setScreen('join');
  else showError('No join link was found in this address.', 'Cannot open link');
}

/* ---------------- Encrypted host messages ---------------- */

function onEncrypted(msg) {
  switch (msg.type) {
    case 'pending': onPending(msg); break;
    case 'joined': onJoined(msg); break;
    case 'pong': onPong(msg); break;
    case 'rumble': onRumble(msg); break;
    case 'state': onState(msg); break;
    case 'error': {
      const text = sanitizeHost(msg.message, 240) || 'The host reported an error.';
      failTerminal(Conn.everJoined ? 'Disconnected' : "Can't join", text);
      break;
    }
    case 'kicked': {
      const text = sanitizeHost(msg.message, 240) || 'The host removed you from the session.';
      failTerminal('Removed from session', text);
      break;
    }
    case 'ended': {
      const text = sanitizeHost(msg.message, 240) || 'The host ended the remote play session.';
      failTerminal('Session ended', text);
      break;
    }
    default: break;
  }
}

function onPending(msg) {
  if (Conn.stage === 'joined') return;
  const incoming = typeof msg.sas === 'string' ? msg.sas.trim().toUpperCase() : '';
  if (incoming && incoming !== Conn.sas) {
    failTerminal('Connection failed', 'Security code mismatch. The connection may have been tampered with. Please try again.');
    return;
  }
  if (typeof msg.hostName === 'string' && sanitizeHost(msg.hostName, 40)) {
    Conn.hostName = sanitizeHost(msg.hostName, 40);
  }
  Conn.stage = 'pending';
  renderPending(incoming || Conn.sas);
}

function showPendingConnecting() {
  setScreen('pending');
  const retrying = Conn.attempts > 0;
  setText(el.pendingTitle, retrying ? 'Reconnecting…' : 'Connecting…');
  setText(el.pendingSub, retrying
    ? 'Attempt ' + Conn.attempts + ' of ' + RETRY_DELAYS.length + '. Checking whether the host is reachable…'
    : 'Setting up a secure, encrypted connection.');
  el.sasWrap.hidden = true;
  setText(el.sasCode, '----');
  setText(el.pendingRole, ROLE_LABEL[Conn.role] || ROLE_LABEL.gamepad);
  updateConn('warn', retrying ? 'Reconnecting…' : 'Connecting…');
}

function renderPending(sas) {
  setScreen('pending');
  setText(el.pendingTitle, 'Waiting for host approval…');
  setText(el.pendingSub, 'Approve “' + Conn.joinName + '” on ' + Conn.hostName + '.');
  setText(el.sasCode, sas || Conn.sas || '----');
  el.sasWrap.hidden = !(sas || Conn.sas);
  setText(el.pendingRole, ROLE_LABEL[Conn.role] || ROLE_LABEL.gamepad);
  updateConn('warn', 'Waiting for approval');
}

function onJoined(msg) {
  if (ROLES.indexOf(msg.role) < 0) {
    failTerminal("Can't join", 'The host assigned an unsupported role.');
    return;
  }
  const slot = Number.isInteger(msg.slot) ? msg.slot : 0xff;
  const player = Number.isInteger(msg.player) && msg.player > 0
    ? msg.player
    : (slot >= 1 && slot <= 7 ? slot + 1 : null);
  const clientId = Number.isInteger(msg.clientId) ? msg.clientId : 0;
  if (typeof msg.hostName === 'string' && sanitizeHost(msg.hostName, 40)) {
    Conn.hostName = sanitizeHost(msg.hostName, 40);
  }
  const token = typeof msg.resumeToken === 'string' && TOKEN_RE.test(msg.resumeToken) ? msg.resumeToken : null;
  if (token) saveResumeToken(token);

  Conn.joined = {
    clientId,
    slot,
    player,
    role: msg.role,
    name: Conn.joinName,
    hostName: Conn.hostName,
    resumeToken: token,
  };
  Conn.role = msg.role;
  Conn.stage = 'joined';
  closePadSettingsSilent();
  // Only the first join of an explicit Join action restores the retry budget. Rejoins during
  // recovery keep draining it, otherwise a flapping session could loop forever with fresh SAS
  // approval prompts. An explicit Join (or Leave) resets it in startJoin/leaveSession.
  if (!Conn.everJoined) Conn.attempts = 0;
  Conn.everJoined = true;
  Conn.pings.clear();
  Conn.lastRtt = null;

  releaseAllInputs(false);
  updateJoinedUI();
  startTimers();
  requestWakeLock();

  if (msg.role === 'gamepad') {
    setScreen('pad');
    updateConn('ok', 'Connected');
    Pad.lastSentAt = 0;
    sendPadNow();
  } else if (msg.role === 'pointer') {
    setScreen('pointer');
    updateConn('ok', 'Connected');
  } else {
    setScreen('view');
    updateConn('ok', 'Connected');
  }
  sendPing();
}

function updateJoinedUI() {
  const j = Conn.joined;
  if (!j) return;
  if (j.role === 'gamepad') {
    setText(el.padBadge, j.player !== null ? 'P' + j.player : 'PAD');
    setText(el.padName, j.name);
    setText(el.padSub, 'Gamepad · Slot ' + (j.slot >= 1 && j.slot <= 7 ? j.slot : '—'));
  } else if (j.role === 'pointer') {
    setText(el.ptrBadge, 'PTR');
    setText(el.ptrName, j.name);
    setText(el.ptrSub, 'Touchpad · ' + Conn.hostName);
  } else {
    setText(el.viewPlayer, j.player !== null ? 'Player ' + j.player : 'Viewer');
    setText(el.viewHost, Conn.hostName);
    setText(el.viewSub, 'Connected as ' + j.name + ' · view only');
  }
}

function onPong(msg) {
  if (typeof msg.seq !== 'number' || !Conn.pings.has(msg.seq)) return;
  const sentAt = Conn.pings.get(msg.seq);
  Conn.pings.delete(msg.seq);
  const rtt = Math.max(0, Math.round(performance.now() - sentAt));
  Conn.lastRtt = rtt;
  if (isJoined()) updateConn('ok', rtt + ' ms');
}

function onRumble(msg) {
  const strong = clamp(finite(Number(msg.strong), 0), 0, 1);
  const weak = clamp(finite(Number(msg.weak), 0), 0, 1);
  const power = Math.max(strong, weak);
  if (power <= 0.02) return;
  if (el.rumbleDot) {
    el.rumbleDot.classList.add('on');
    if (Conn.rumbleTimer) clearTimeout(Conn.rumbleTimer);
    Conn.rumbleTimer = setTimeout(function () {
      Conn.rumbleTimer = 0;
      if (el.rumbleDot) el.rumbleDot.classList.remove('on');
    }, 180);
  }
  const now = performance.now();
  if (now - lastVibrateAt > 150) {
    lastVibrateAt = now;
    if (!UI.vibrate) return;
    try {
      if (typeof navigator.vibrate === 'function') navigator.vibrate(Math.round(20 + 110 * power));
    } catch (_) { /* ignore */ }
  }
}

function onState(msg) {
  if (!Conn.joined) return;
  // Self identity comes from `joined` only. Ignore roster broadcasts / other clients' state;
  // accept a state message only when it explicitly addresses this client.
  const addressedToMe = msg.own === true ||
    (Number.isInteger(msg.clientId) && msg.clientId === Conn.joined.clientId);
  if (!addressedToMe) return;
  if (Number.isInteger(msg.player)) Conn.joined.player = msg.player > 0 ? msg.player : null;
  if (Number.isInteger(msg.slot)) Conn.joined.slot = msg.slot;
  if (typeof msg.role === 'string' && ROLES.indexOf(msg.role) >= 0) Conn.joined.role = msg.role;
  updateJoinedUI();
}

/* ---------------- Timers / keepalive ---------------- */

function startTimers() {
  stopTimers();
  Conn.tickTimer = setInterval(padTick, 33);
  Conn.pingTimer = setInterval(sendPing, 2000);
}

function stopTimers() {
  if (Conn.tickTimer) { clearInterval(Conn.tickTimer); Conn.tickTimer = 0; }
  if (Conn.pingTimer) { clearInterval(Conn.pingTimer); Conn.pingTimer = 0; }
}

function nextSeq() {
  const seq = Conn.seq;
  Conn.seq = (Conn.seq + 1) >>> 0;
  if (Conn.seq === 0) Conn.seq = 1;
  return seq;
}

function sendPing() {
  if (!isJoined()) return;
  const seq = Conn.pingSeq;
  Conn.pingSeq = (Conn.pingSeq + 1) >>> 0;
  if (Conn.pingSeq === 0) Conn.pingSeq = 1;
  Conn.pings.set(seq, performance.now());
  if (Conn.pings.size > 8) {
    const oldest = Conn.pings.keys().next().value;
    Conn.pings.delete(oldest);
  }
  const ping = { type: 'ping', seq, t: Date.now() };
  if (Conn.lastRtt !== null) ping.rttMs = Conn.lastRtt; // host roster RTT display (optional field)
  sendEncrypted(ping);
}

/* ---------------- Wake lock ---------------- */

async function requestWakeLock() {
  try {
    if (!('wakeLock' in navigator) || document.visibilityState !== 'visible' || Conn.wakeLock) return;
    const sentinel = await navigator.wakeLock.request('screen');
    Conn.wakeLock = sentinel;
    if (sentinel && typeof sentinel.addEventListener === 'function') {
      sentinel.addEventListener('release', function () { if (Conn.wakeLock === sentinel) Conn.wakeLock = null; });
    }
  } catch (_) {
    /* wake lock is best-effort */
  }
}

function releaseWakeLock() {
  const w = Conn.wakeLock;
  Conn.wakeLock = null;
  if (w) {
    try { w.release(); } catch (_) { /* ignore */ }
  }
}

/* ---------------- Gamepad state + sending ---------------- */

function updateTriggerFill(which, value) {
  const node = which === 'lt' ? el.btnLt : el.btnRt;
  if (!node) return;
  const v = clamp(value, 0, 1);
  // Analog fill pours top -> bottom, exactly like GamepadView.drawTrigger.
  const bar = node.querySelector('.fill i');
  if (bar) bar.style.height = Math.round(v * 100) + '%';
  node.classList.toggle('t25', v >= 0.25);
  node.classList.toggle('t75', v >= 0.75);
  node.classList.toggle('full', v >= 0.98);
}

function padButtonMask() {
  return (Pad.buttons | (UI.l3Latched ? 256 : 0) | (Pad.guideFired ? 1024 : 0)) & 0x7ff;
}

function sendPadNow() {
  if (!isJoined() || Conn.role !== 'gamepad' || !Conn.rawKey) return false;
  const msg = buildPadMessage(nextSeq(), {
    lx: Pad.lx, ly: Pad.ly, rx: Pad.rx, ry: Pad.ry,
    lt: Pad.lt, rt: Pad.rt, buttons: padButtonMask(), hat: Pad.hat,
  });
  Pad.dirty = false;
  Pad.urgent = false;
  Pad.lastSentAt = performance.now();
  return sendEncrypted(msg);
}

function markPadDiscrete() {
  refreshStickClicks();
  Pad.dirty = true;
  Pad.urgent = true;
  if (isJoined() && Conn.role === 'gamepad') sendPadNow();
}

/* Both stick caps mirror GamepadView's ls/rsClickLit: latch OR held click OR
   double-tap click. Only L3 latches. */
function stickClickLit(side) {
  const bit = side === 'l' ? 256 : 512;
  let lit = Stick[side].clickHeld || (side === 'l' && UI.l3Latched);
  for (const rec of Pad.buttonPointers.values()) {
    if ((rec.bit & bit) !== 0) { lit = true; break; }
  }
  return lit;
}

function refreshStickClicks() {
  for (const side of ['l', 'r']) {
    const st = Stick[side];
    if (!st.node) continue;
    const lit = stickClickLit(side);
    st.node.classList.toggle('click', lit);
    st.node.classList.toggle('bay-active', side === 'r' && Mini.pid !== null && st.pid === null);
    const label = st.node.querySelector('.gp-stick-label');
    if (label) label.textContent = lit ? (side === 'l' ? 'L3' : 'R3') : (side === 'l' ? 'L' : 'R');
  }
}

function padTick() {
  if (!isJoined() || Conn.role !== 'gamepad' || !Conn.rawKey) return;
  const now = performance.now();
  const keepalive = now - Pad.lastSentAt >= 500;
  if (!Pad.dirty && !Pad.urgent && !keepalive) return;
  if (!Pad.urgent && Conn.ws && Conn.ws.bufferedAmount > 32768) return;
  sendPadNow();
}

function resetPadVisuals() {
  if (!el.padArea) return;
  const nodes = el.padArea.querySelectorAll('.on');
  for (let i = 0; i < nodes.length; i++) nodes[i].classList.remove('on');
  const sticks = el.padArea.querySelectorAll('.stick');
  for (let i = 0; i < sticks.length; i++) {
    sticks[i].classList.remove('active');
    const k = sticks[i].querySelector('.stick-knob');
    if (k) k.style.transform = '';
  }
  if (el.dpad) el.dpad.dataset.hat = '0';
  if (el.centerBay) el.centerBay.classList.remove('active');
  if (el.bayTouch) { el.bayTouch.style.left = ''; el.bayTouch.style.top = ''; }
  if (el.btnLt) updateTriggerFill('lt', 0);
  if (el.btnRt) updateTriggerFill('rt', 0);
  if (el.rumbleDot) el.rumbleDot.classList.remove('on');
}

function releaseAllInputs(send) {
  for (let i = 0; i < inputResets.length; i++) {
    try { inputResets[i](); } catch (_) { /* ignore */ }
  }
  Pad.lx = Pad.ly = Pad.rx = Pad.ry = 0;
  Pad.lt = Pad.rt = 0;
  Pad.buttons = 0;
  Pad.hat = 0;
  Pad.buttonPointers.clear();
  Pad.triggerPointers.clear();
  Pad.dirty = false;
  Pad.urgent = false;
  resetPadVisuals();

  Ptr.pointers.clear();
  Ptr.gesture = null;
  Ptr.buttons = 0;
  Ptr.buttonPointers.clear();
  Ptr.accX = 0;
  Ptr.accY = 0;
  Ptr.wheelAcc = 0;
  if (Ptr.flushTimer) { clearTimeout(Ptr.flushTimer); Ptr.flushTimer = 0; }
  if (el.touchpad) el.touchpad.classList.remove('active');
  if (el.ptrLeft) el.ptrLeft.classList.remove('on');
  if (el.ptrMid) el.ptrMid.classList.remove('on');
  if (el.ptrRight) el.ptrRight.classList.remove('on');

  if (send && isJoined()) {
    if (Conn.role === 'gamepad') {
      Pad.dirty = true;
      Pad.urgent = true;
      sendPadNow();
    } else if (Conn.role === 'pointer') {
      sendPointerMsg({ dx: 0, dy: 0, buttons: 0, wheel: 0 });
    }
  }
}

function padPressBit(bit, pointerId, node) {
  if (Pad.buttonPointers.has(pointerId)) padReleasePointer(pointerId, false);
  Pad.buttonPointers.set(pointerId, { bit, node });
  node.classList.add('on');
  const was = Pad.buttons;
  Pad.buttons = (Pad.buttons | bit) & 0x7ff;
  if (Pad.buttons !== was) markPadDiscrete();
}

function padReleasePointer(pointerId, send) {
  const rec = Pad.buttonPointers.get(pointerId);
  if (!rec) return;
  Pad.buttonPointers.delete(pointerId);
  rec.node.classList.remove('on');
  let still = false;
  for (const r of Pad.buttonPointers.values()) {
    if (r.bit === rec.bit) { still = true; break; }
  }
  const was = Pad.buttons;
  if (!still) Pad.buttons &= ~rec.bit;
  if (send && Pad.buttons !== was) markPadDiscrete();
}

function releaseTriggerPointer(pointerId, send) {
  const rec = Pad.triggerPointers.get(pointerId);
  if (!rec) return;
  Pad.triggerPointers.delete(pointerId);
  let still = false;
  for (const r of Pad.triggerPointers.values()) {
    if (r.which === rec.which) { still = true; break; }
  }
  if (still) return;
  rec.node.classList.remove('on');
  if (rec.which === 'lt') Pad.lt = 0;
  else Pad.rt = 0;
  updateTriggerFill(rec.which, 0);
  if (send) markPadDiscrete();
}

/* ---------------- Gamepad input binding ---------------- */

const ARROW_DIR = {
  ArrowUp: 'up', ArrowDown: 'down', ArrowLeft: 'left', ArrowRight: 'right',
};

function isActivationKey(e) {
  return e.key === ' ' || e.key === 'Enter' || e.key === 'Spacebar';
}

/* Press-and-hold semantics for Enter/Space on a button, mirroring a pointer
   press/release pair. Native button activation is suppressed so a held key
   behaves like a held pad button instead of a single click. */
function bindKeyHold(node, press, release) {
  if (!node) return;
  let held = 0;
  node.addEventListener('keydown', function (e) {
    if (!isActivationKey(e)) return;
    e.preventDefault();
    if (e.repeat) return;
    held++;
    if (held === 1) press();
  });
  node.addEventListener('keyup', function (e) {
    if (!isActivationKey(e)) return;
    e.preventDefault();
    if (!held) return;
    held--;
    if (held === 0) release();
  });
  node.addEventListener('blur', function () {
    if (!held) return;
    held = 0;
    release();
  });
  inputResets.push(function () {
    if (!held) return;
    held = 0;
    release();
  });
}

function hapticTick(ms) {
  if (!UI.vibrate) return;
  try { if (typeof navigator.vibrate === 'function') navigator.vibrate(ms); } catch (_) { /* ignore */ }
}

function gpScale() {
  if (!el.gp) return 0;
  const v = parseFloat(el.gp.style.getPropertyValue('--s'));
  return Number.isFinite(v) && v > 0 ? v : 0;
}

function bindGamepadControls() {
  const area = el.padArea;
  if (!area) return;

  const bitNodes = area.querySelectorAll('[data-bit]');
  for (let i = 0; i < bitNodes.length; i++) {
    (function (node) {
      const bit = parseInt(node.dataset.bit, 10) | 0;
      if (!bit) return;
      // Faces, Guide and L3 have dedicated continuous/hold/latch bindings.
      if (node.classList.contains('face') || node.id === 'btn-guide' || node.id === 'btn-l3') return;
      node.addEventListener('pointerdown', function (e) {
        if (e.pointerType === 'mouse' && e.button !== 0) return;
        if (!isJoined() || Conn.role !== 'gamepad') return;
        e.preventDefault();
        try { node.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
        padPressBit(bit, e.pointerId, node);
        hapticTick(8);
      });
      const up = function (e) {
        if (Pad.buttonPointers.has(e.pointerId)) padReleasePointer(e.pointerId, true);
      };
      node.addEventListener('pointerup', up);
      node.addEventListener('pointercancel', up);
      node.addEventListener('lostpointercapture', up);
      node.addEventListener('contextmenu', function (e) { e.preventDefault(); });
      bindKeyHold(node, function () {
        if (!isJoined() || Conn.role !== 'gamepad') return;
        padPressBit(bit, 'kbd-' + bit, node);
      }, function () {
        padReleasePointer('kbd-' + bit, true);
      });
    })(bitNodes[i]);
  }
  inputResets.push(function () {
    for (const pair of Pad.buttonPointers) {
      const id = pair[0];
      const rec = pair[1];
      try { rec.node.releasePointerCapture(id); } catch (_) { /* ignore */ }
      rec.node.classList.remove('on');
    }
    Pad.buttonPointers.clear();
  });

  bindTrigger(el.btnLt, 'lt');
  bindTrigger(el.btnRt, 'rt');
  bindStick(el.stickL, 'l');
  bindStick(el.stickR, 'r');
  bindDpad();
  bindCenterBay();
  bindFaceCluster();
  bindGuideHold();
  bindL3();
  bindBackKey();
  bindPadChrome();
  loadPadUi();
  layoutGp();
}

/* Analog trigger: quick-full on press, or a top->bottom slide while dragging
   (GamepadMath.evalTrigger SLIDE_ANALOG). The fill and gauge ticks mirror
   GamepadView.drawTrigger. */
function bindTrigger(node, which) {
  if (!node) return;
  function setValue(v, urgent) {
    const val = round3(clamp(v, 0, 1));
    const changed = Pad[which] !== val;
    Pad[which] = val;
    updateTriggerFill(which, val);
    node.classList.toggle('on', val > 0.01);
    if (!changed) return;
    if (urgent) markPadDiscrete();
    else Pad.dirty = true;
  }
  function valueAt(clientY) {
    if (UI.triggerMode === 0) return 1;
    const r = node.getBoundingClientRect();
    const s = gpScale() || (r.height > 0 ? r.height / 0.165 : 1);
    return clamp((clientY - r.top) / Math.max(r.height + 0.08 * s, 1), 0.08, 1);
  }
  node.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (!isJoined() || Conn.role !== 'gamepad' || UI.locked) return;
    e.preventDefault();
    try { node.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
    Pad.triggerPointers.set(e.pointerId, { which, node });
    setValue(valueAt(e.clientY), true);
    hapticTick(10);
  });
  node.addEventListener('pointermove', function (e) {
    const rec = Pad.triggerPointers.get(e.pointerId);
    if (!rec || rec.which !== which || UI.triggerMode !== 1) return;
    e.preventDefault();
    setValue(valueAt(e.clientY), false);
  });
  const up = function (e) { releaseTriggerPointer(e.pointerId, true); };
  node.addEventListener('pointerup', up);
  node.addEventListener('pointercancel', up);
  node.addEventListener('lostpointercapture', up);
  node.addEventListener('contextmenu', function (e) { e.preventDefault(); });
  bindKeyHold(node, function () {
    if (!isJoined() || Conn.role !== 'gamepad') return;
    Pad.triggerPointers.set('kbd-' + which, { which, node });
    setValue(1, true);
  }, function () {
    releaseTriggerPointer('kbd-' + which, true);
  });
  inputResets.push(function () {
    for (const pair of Pad.triggerPointers) {
      const id = pair[0];
      const rec = pair[1];
      try { rec.node.releasePointerCapture(id); } catch (_) { /* ignore */ }
    }
    Pad.triggerPointers.clear();
    updateTriggerFill('lt', 0);
    updateTriggerFill('rt', 0);
  });
}

/* Floating-origin analog stick with scaled radial deadzone and power curve
   (GamepadMath.evalStick). The knob is leashed to the well like GamepadView. */
function bindStick(node, side) {
  if (!node) return;
  const st = Stick[side];
  const knob = node.querySelector('.stick-knob');
  st.node = node;
  st.cap = knob;
  let keyDirs = { up: false, down: false, left: false, right: false };

  function setAxes(vx, vy) {
    if (side === 'l') {
      if (Pad.lx !== vx || Pad.ly !== vy) { Pad.lx = vx; Pad.ly = vy; Pad.dirty = true; }
    } else if (Pad.rx !== vx || Pad.ry !== vy) {
      Pad.rx = vx; Pad.ry = vy; Pad.dirty = true;
    }
  }

  function render(kx, ky) {
    if (knob) knob.style.transform = 'translate(' + (kx - st.cx).toFixed(1) + 'px,' + (ky - st.cy).toFixed(1) + 'px)';
  }

  function apply(x, y) {
    if (UI.floating) {
      const dx0 = x - st.ox;
      const dy0 = y - st.oy;
      const dist0 = Math.hypot(dx0, dy0);
      const pullStart = st.travel * 1.35;
      if (dist0 > pullStart && dist0 > 0.001) {
        const excess = dist0 - pullStart;
        st.ox = clamp(st.ox + (dx0 / dist0) * excess, st.cx - st.leash, st.cx + st.leash);
        st.oy = clamp(st.oy + (dy0 / dist0) * excess, st.cy - st.leash, st.cy + st.leash);
      }
    }
    const dx = x - st.ox;
    const dy = y - st.oy;
    const sample = evalStick(dx, dy, st.travel, UI.deadzone / 100, CURVE_GAMMA[UI.curve] || PAD_GAMMA);
    setAxes(sample.x, sample.y);
    // Ray-circle clamp against the travel circle around the well center, like
    // GamepadMath.stickCapCenter: the cap never leaves the well even when the
    // floating origin is leashed to the rim.
    const capR = st.radius * 0.28;
    const off = stickCapOffset(st.radius, capR, st.ox - st.cx, st.oy - st.cy, x - st.cx, y - st.cy);
    render(st.cx + off[0], st.cy + off[1]);
  }

  function measure() {
    const r = node.getBoundingClientRect();
    st.cx = r.left + r.width / 2;
    st.cy = r.top + r.height / 2;
    st.radius = Math.max(1, r.width / 2);
    st.travel = st.radius * STICK_TRAVEL_FRAC;
    st.leash = st.radius * STICK_LEASH_FRAC;
  }

  node.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (!isJoined() || Conn.role !== 'gamepad' || st.pid !== null || UI.locked) return;
    e.preventDefault();
    measure();
    st.pid = e.pointerId;
    st.downAt = performance.now();
    st.moved = false;
    st.ox = st.cx;
    st.oy = st.cy;
    if (UI.floating) {
      st.ox = clamp(e.clientX, st.cx - st.leash, st.cx + st.leash);
      st.oy = clamp(e.clientY, st.cy - st.leash, st.cy + st.leash);
    }
    // Double-tap on a stick is its click bit while the second touch is held
    // (GamepadView DOUBLE_TAP_MS), independent of the L3 sprint latch.
    if (st.downAt - st.lastTapUp <= DOUBLE_TAP_MS) {
      st.clickHeld = true;
      st.lastTapUp = -1e9;
      padPressBit(side === 'l' ? 256 : 512, 'stick-double-' + side, node);
    }
    try { node.setPointerCapture(st.pid); } catch (_) { /* ignore */ }
    node.classList.add('active');
    if (side === 'r') node.classList.remove('bay-active');
    apply(e.clientX, e.clientY);
    hapticTick(6);
  });
  node.addEventListener('pointermove', function (e) {
    if (st.pid === null || e.pointerId !== st.pid) return;
    e.preventDefault();
    if (!st.moved && Math.hypot(e.clientX - st.ox, e.clientY - st.oy) > 8) st.moved = true;
    apply(e.clientX, e.clientY);
  });
  function end(e) {
    if (st.pid === null || e.pointerId !== st.pid) return;
    const now = performance.now();
    st.pid = null;
    if (st.clickHeld) {
      st.clickHeld = false;
      padReleasePointer('stick-double-' + side, true);
    } else if (!st.moved && now - st.downAt < DOUBLE_TAP_MS) {
      st.lastTapUp = now;
    }
    node.classList.remove('active');
    setAxes(0, 0);
    if (knob) knob.style.transform = '';
    if (side === 'r' && Mini.pid !== null) {
      // Physical right stick released: the center bay takes over again.
      Pad.rx = Mini.x;
      Pad.ry = Mini.y;
      Pad.dirty = true;
      node.classList.add('bay-active');
    }
    markPadDiscrete();
  }
  node.addEventListener('pointerup', end);
  node.addEventListener('pointercancel', end);
  node.addEventListener('lostpointercapture', end);
  node.addEventListener('contextmenu', function (e) { e.preventDefault(); });

  function applyKeys() {
    const vx = (keyDirs.right ? 1 : 0) - (keyDirs.left ? 1 : 0);
    const vy = (keyDirs.down ? 1 : 0) - (keyDirs.up ? 1 : 0);
    const mag = Math.hypot(vx, vy) || 1;
    if (vx === 0 && vy === 0) {
      node.classList.remove('active');
      setAxes(0, 0);
      if (knob) knob.style.transform = '';
      markPadDiscrete();
      return;
    }
    if (!st.radius) measure();
    node.classList.add('active');
    setAxes(vx / mag, vy / mag);
    render(st.cx + (vx / mag) * st.travel, st.cy + (vy / mag) * st.travel);
    markPadDiscrete();
  }
  node.addEventListener('keydown', function (e) {
    const dir = ARROW_DIR[e.key];
    if (!dir || keyDirs[dir]) return;
    if (!isJoined() || Conn.role !== 'gamepad' || UI.locked) return;
    e.preventDefault();
    keyDirs[dir] = true;
    applyKeys();
  });
  node.addEventListener('keyup', function (e) {
    const dir = ARROW_DIR[e.key];
    if (!dir || !keyDirs[dir]) return;
    e.preventDefault();
    keyDirs[dir] = false;
    applyKeys();
  });
  node.addEventListener('blur', function () {
    if (!keyDirs.up && !keyDirs.down && !keyDirs.left && !keyDirs.right) return;
    keyDirs = { up: false, down: false, left: false, right: false };
    applyKeys();
  });
  inputResets.push(function () {
    if (st.pid !== null) { try { node.releasePointerCapture(st.pid); } catch (_) { /* ignore */ } }
    if (st.clickHeld) padReleasePointer('stick-double-' + side, false);
    st.pid = null;
    st.clickHeld = false;
    st.lastTapUp = -1e9;
    keyDirs = { up: false, down: false, left: false, right: false };
    node.classList.remove('active');
    if (knob) knob.style.transform = '';
    if (side === 'l') { Pad.lx = 0; Pad.ly = 0; }
    else { Pad.rx = 0; Pad.ry = 0; }
  });
}

/* Continuous 8-way D-pad with center + boundary hysteresis (GamepadMath.evalDpad). */
function bindDpad() {
  const node = el.dpad;
  if (!node) return;
  const arrows = {
    up: node.querySelector('.dpad-arrow.up'),
    right: node.querySelector('.dpad-arrow.right'),
    down: node.querySelector('.dpad-arrow.down'),
    left: node.querySelector('.dpad-arrow.left'),
  };
  const arms = {
    up: node.querySelector('.dpad-arm[data-dir="up"]'),
    right: node.querySelector('.dpad-arm[data-dir="right"]'),
    down: node.querySelector('.dpad-arm[data-dir="down"]'),
    left: node.querySelector('.dpad-arm[data-dir="left"]'),
  };
  const hub = node.querySelector('.dpad-hub');

  function setHat(hat) {
    const changed = Pad.hat !== hat;
    Pad.hat = hat;
    node.dataset.hat = String(hat);
    const up = hat === 1 || hat === 2 || hat === 8;
    const right = hat === 2 || hat === 3 || hat === 4;
    const down = hat === 4 || hat === 5 || hat === 6;
    const left = hat === 6 || hat === 7 || hat === 8;
    for (const k of ['up', 'right', 'down', 'left']) {
      const on = k === 'up' ? up : k === 'right' ? right : k === 'down' ? down : left;
      if (arrows[k]) arrows[k].classList.toggle('on', on);
      if (arms[k]) arms[k].classList.toggle('on', on);
    }
    if (hub) hub.classList.toggle('on', hat !== 0);
    return changed;
  }

  function update(x, y) {
    const ev = evalDpad(x - Dpad.cx, y - Dpad.cy, Dpad.radius, Dpad.sector, UI.dpadBias === 'four');
    Dpad.sector = ev.sector;
    if (setHat(ev.hat)) markPadDiscrete();
  }

  node.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (!isJoined() || Conn.role !== 'gamepad' || Dpad.pid !== null || UI.locked) return;
    e.preventDefault();
    Dpad.pid = e.pointerId;
    const r = node.getBoundingClientRect();
    Dpad.cx = r.left + r.width / 2;
    Dpad.cy = r.top + r.height / 2;
    Dpad.radius = Math.max(1, r.width / 2);
    Dpad.sector = -1;
    try { node.setPointerCapture(Dpad.pid); } catch (_) { /* ignore */ }
    update(e.clientX, e.clientY);
    hapticTick(6);
  });
  node.addEventListener('pointermove', function (e) {
    if (Dpad.pid === null || e.pointerId !== Dpad.pid) return;
    e.preventDefault();
    update(e.clientX, e.clientY);
  });
  function end(e) {
    if (Dpad.pid === null || e.pointerId !== Dpad.pid) return;
    Dpad.pid = null;
    Dpad.sector = -1;
    if (setHat(0)) markPadDiscrete();
  }
  node.addEventListener('pointerup', end);
  node.addEventListener('pointercancel', end);
  node.addEventListener('lostpointercapture', end);
  node.addEventListener('contextmenu', function (e) { e.preventDefault(); });

  const keyDirs = { up: false, down: false, left: false, right: false };
  function hatFromKeys() {
    const u = keyDirs.up, r = keyDirs.right, d = keyDirs.down, l = keyDirs.left;
    if (u && r) return 2;
    if (r && d) return 4;
    if (d && l) return 6;
    if (l && u) return 8;
    if (u) return 1;
    if (r) return 3;
    if (d) return 5;
    if (l) return 7;
    return 0;
  }
  function applyKeys() {
    Dpad.sector = -1;
    if (setHat(hatFromKeys())) markPadDiscrete();
  }
  node.addEventListener('keydown', function (e) {
    const dir = ARROW_DIR[e.key];
    if (!dir || keyDirs[dir]) return;
    if (!isJoined() || Conn.role !== 'gamepad' || UI.locked) return;
    e.preventDefault();
    keyDirs[dir] = true;
    applyKeys();
  });
  node.addEventListener('keyup', function (e) {
    const dir = ARROW_DIR[e.key];
    if (!dir || !keyDirs[dir]) return;
    e.preventDefault();
    keyDirs[dir] = false;
    applyKeys();
  });
  node.addEventListener('blur', function () {
    if (!keyDirs.up && !keyDirs.down && !keyDirs.left && !keyDirs.right) return;
    keyDirs.up = keyDirs.down = keyDirs.left = keyDirs.right = false;
    applyKeys();
  });
  inputResets.push(function () {
    if (Dpad.pid !== null) { try { node.releasePointerCapture(Dpad.pid); } catch (_) { /* ignore */ } }
    Dpad.pid = null;
    Dpad.sector = -1;
    keyDirs.up = keyDirs.down = keyDirs.left = keyDirs.right = false;
    setHat(0);
  });
}

/* Center bay: floating-origin right-stick surface (GamepadTrackpad MODE_STICK).
   Mouse mode would need the host to accept pointer frames from a gamepad
   client, so it stays gated in the SET sheet. */
function bindCenterBay() {
  const node = el.centerBay;
  if (!node) return;
  const dot = el.bayTouch;
  let keyDirs = { up: false, down: false, left: false, right: false };

  function placeDot(x, y) {
    if (!dot) return;
    const r = node.getBoundingClientRect();
    dot.style.left = (x - r.left) + 'px';
    dot.style.top = (y - r.top) + 'px';
  }

  function setAxes(vx, vy) {
    Mini.x = vx;
    Mini.y = vy;
    if (Stick.r.pid !== null) return; // a physical right-stick touch overrides the bay
    if (Pad.rx !== vx || Pad.ry !== vy) { Pad.rx = vx; Pad.ry = vy; Pad.dirty = true; }
  }

  function apply(x, y) {
    const sample = evalStick(x - Mini.ox, y - Mini.oy, Mini.radius, UI.deadzone / 100, CURVE_GAMMA[UI.curve] || PAD_GAMMA);
    setAxes(sample.x, sample.y);
    placeDot(x, y);
  }

  node.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (!isJoined() || Conn.role !== 'gamepad' || !UI.miniPad || Mini.pid !== null || UI.locked) return;
    e.preventDefault();
    const r = node.getBoundingClientRect();
    Mini.pid = e.pointerId;
    Mini.ox = e.clientX;
    Mini.oy = e.clientY;
    Mini.radius = Math.max(1, Math.min(r.width, r.height) / 2);
    try { node.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
    node.classList.add('active');
    if (el.stickR) el.stickR.classList.add('bay-active');
    apply(e.clientX, e.clientY);
  });
  node.addEventListener('pointermove', function (e) {
    if (Mini.pid === null || e.pointerId !== Mini.pid) return;
    e.preventDefault();
    apply(e.clientX, e.clientY);
  });
  function end(e) {
    if (Mini.pid === null || e.pointerId !== Mini.pid) return;
    Mini.pid = null;
    Mini.x = 0;
    Mini.y = 0;
    node.classList.remove('active');
    if (dot) { dot.style.left = ''; dot.style.top = ''; }
    if (el.stickR) el.stickR.classList.remove('bay-active');
    if (Stick.r.pid === null) { Pad.rx = 0; Pad.ry = 0; Pad.dirty = true; }
    markPadDiscrete();
  }
  node.addEventListener('pointerup', end);
  node.addEventListener('pointercancel', end);
  node.addEventListener('lostpointercapture', end);
  node.addEventListener('contextmenu', function (e) { e.preventDefault(); });

  function applyKeys() {
    const vx = (keyDirs.right ? 1 : 0) - (keyDirs.left ? 1 : 0);
    const vy = (keyDirs.down ? 1 : 0) - (keyDirs.up ? 1 : 0);
    const mag = Math.hypot(vx, vy) || 1;
    if (vx === 0 && vy === 0) {
      node.classList.remove('active');
      setAxes(0, 0);
      markPadDiscrete();
      return;
    }
    node.classList.add('active');
    setAxes(vx / mag, vy / mag);
    markPadDiscrete();
  }
  node.addEventListener('keydown', function (e) {
    const dir = ARROW_DIR[e.key];
    if (!dir || keyDirs[dir]) return;
    if (!isJoined() || Conn.role !== 'gamepad' || !UI.miniPad || UI.locked) return;
    e.preventDefault();
    keyDirs[dir] = true;
    applyKeys();
  });
  node.addEventListener('keyup', function (e) {
    const dir = ARROW_DIR[e.key];
    if (!dir || !keyDirs[dir]) return;
    e.preventDefault();
    keyDirs[dir] = false;
    applyKeys();
  });
  node.addEventListener('blur', function () {
    if (!keyDirs.up && !keyDirs.down && !keyDirs.left && !keyDirs.right) return;
    keyDirs = { up: false, down: false, left: false, right: false };
    applyKeys();
  });
  inputResets.push(function () {
    if (Mini.pid !== null) { try { node.releasePointerCapture(Mini.pid); } catch (_) { /* ignore */ } }
    Mini.pid = null;
    Mini.x = 0;
    Mini.y = 0;
    keyDirs = { up: false, down: false, left: false, right: false };
    node.classList.remove('active');
    if (dot) { dot.style.left = ''; dot.style.top = ''; }
    if (el.stickR) el.stickR.classList.remove('bay-active');
    Pad.rx = 0;
    Pad.ry = 0;
  });
}

/* Continuous ABXY cluster: chord lenses, halo snap and the chord bridge. */
function bindFaceCluster() {
  const node = el.face;
  if (!node) return;
  const faces = {
    1: node.querySelector('.face-a'),
    2: node.querySelector('.face-b'),
    4: node.querySelector('.face-x'),
    8: node.querySelector('.face-y'),
  };
  const chords = node.querySelectorAll('.face-chord');
  const CHORD_PAIRS = [[1, 2], [2, 8], [8, 4], [4, 1]];
  let lastMask = 0;

  function measure() {
    const r = node.getBoundingClientRect();
    Face.clusterRadius = Math.max(1, r.width / 2);
    Face.btnRadius = Face.clusterRadius * 0.355;
    Face.capturePad = Face.clusterRadius * (0.055 / 0.215);
    Face.cx = r.left + r.width / 2;
    Face.cy = r.top + r.height / 2;
    const orbit = Face.clusterRadius * 0.605;
    const tilt = -8 * Math.PI / 180;
    const at = function (deg) {
      const a = deg * Math.PI / 180 + tilt;
      return { cx: Math.cos(a) * orbit, cy: Math.sin(a) * orbit };
    };
    const p = { 1: at(90), 2: at(0), 4: at(180), 8: at(-90) };
    Face.centers = [1, 2, 4, 8].map(function (bit) { return { bit, cx: p[bit].cx, cy: p[bit].cy }; });
  }

  function maskAt(x, y) {
    const dx = x - Face.cx;
    const dy = y - Face.cy;
    if (Math.hypot(dx, dy) > Face.clusterRadius + Face.capturePad * 1.35) return 0;
    return evalFaceMask(dx, dy, Face.centers, Face.btnRadius);
  }

  function apply() {
    let mask = 0;
    for (const m of Face.pointers.values()) mask |= m;
    for (const bit in faces) if (faces[bit]) faces[bit].classList.toggle('on', (mask & bit) !== 0);
    for (let i = 0; i < chords.length; i++) {
      const pair = CHORD_PAIRS[i] || [0, 0];
      chords[i].classList.toggle('on', (mask & pair[0]) !== 0 && (mask & pair[1]) !== 0);
    }
    Pad.buttons = (Pad.buttons & ~lastMask) | mask;
    const changed = mask !== lastMask;
    lastMask = mask;
    if (changed) markPadDiscrete();
  }

  node.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (!isJoined() || Conn.role !== 'gamepad' || UI.locked) return;
    e.preventDefault();
    measure();
    try { node.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
    // Degenerate/unmeasurable stage (tests, hidden view): fall back to the pressed key.
    const fallback = e.target && e.target.dataset ? parseInt(e.target.dataset.bit, 10) | 0 : 0;
    Face.pointers.set(e.pointerId, Face.clusterRadius > 4 ? maskAt(e.clientX, e.clientY) : fallback);
    apply();
  });
  node.addEventListener('pointermove', function (e) {
    if (!Face.pointers.has(e.pointerId) || Face.clusterRadius <= 4) return;
    e.preventDefault();
    Face.pointers.set(e.pointerId, maskAt(e.clientX, e.clientY));
    apply();
  });
  function end(e) {
    if (!Face.pointers.has(e.pointerId)) return;
    Face.pointers.delete(e.pointerId);
    apply();
  }
  node.addEventListener('pointerup', end);
  node.addEventListener('pointercancel', end);
  node.addEventListener('lostpointercapture', end);
  node.addEventListener('contextmenu', function (e) { e.preventDefault(); });

  for (const bit in faces) {
    (function (bitStr) {
      const btn = faces[bitStr];
      if (!btn) return;
      bindKeyHold(btn, function () {
        if (!isJoined() || Conn.role !== 'gamepad' || UI.locked) return;
        Face.pointers.set('kbd-' + bitStr, parseInt(bitStr, 10));
        apply();
      }, function () {
        Face.pointers.delete('kbd-' + bitStr);
        apply();
      });
    })(bit);
  }
  inputResets.push(function () {
    Face.pointers.clear();
    for (const bit in faces) if (faces[bit]) faces[bit].classList.remove('on');
    for (let i = 0; i < chords.length; i++) chords[i].classList.remove('on');
    Pad.buttons &= ~lastMask;
    lastMask = 0;
  });
}

/* Guide is a 250 ms hold (GamepadView guide latch), with a left-to-right fill. */
function bindGuideHold() {
  const node = el.btnGuide;
  if (!node) return;
  let pid = null;
  let timer = 0;
  let fired = false;
  function down(id) {
    if (pid !== null || !isJoined() || Conn.role !== 'gamepad' || UI.locked) return;
    pid = id;
    fired = false;
    node.classList.add('holding');
    timer = setTimeout(function () {
      timer = 0;
      if (pid === null) return;
      fired = true;
      node.classList.remove('holding');
      padPressBit(1024, 'guide', node);
    }, 250);
  }
  function up() {
    if (pid === null) return;
    if (timer) { clearTimeout(timer); timer = 0; }
    node.classList.remove('holding');
    if (fired) padReleasePointer('guide', true);
    fired = false;
    pid = null;
  }
  node.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    e.preventDefault();
    try { node.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
    down(e.pointerId);
  });
  // Sliding off the pill by 12 px cancels the hold, like GamepadView.
  node.addEventListener('pointermove', function (e) {
    if (pid === null || e.pointerId !== pid) return;
    const r = node.getBoundingClientRect();
    const slack = 12;
    if (e.clientX < r.left - slack || e.clientX > r.right + slack ||
        e.clientY < r.top - slack || e.clientY > r.bottom + slack) {
      up();
    }
  });
  ['pointerup', 'pointercancel', 'lostpointercapture'].forEach(function (t) { node.addEventListener(t, up); });
  // Accessibility / synthetic click fallback: TalkBack (or a test click) activates a button
  // with click, not pointerdown/up. Ignore the compatibility click that follows our own tap.
  node.addEventListener('click', function () {
    if (performance.now() - lastTapLeave < 600) return;
    if (!UI.locked) leaveSession('You left the session.');
  });
  bindKeyHold(node, function () { down('kbd'); }, up);
  inputResets.push(up);
}

/* L3 is momentary by default and a toggle when the sprint latch is enabled. */
function bindL3() {
  const node = el.btnL3;
  if (!node) return;
  let pid = null;
  function toggleLatch() {
    UI.l3Latched = !UI.l3Latched;
    node.setAttribute('aria-pressed', String(UI.l3Latched));
    setText(node, UI.l3Latched ? 'L3*' : 'L3');
    node.classList.toggle('on', UI.l3Latched);
    if (UI.l3Latched) padPressBit(256, 'latch-l3', node);
    else padReleasePointer('latch-l3', true);
    refreshStickClicks();
  }
  node.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if (!isJoined() || Conn.role !== 'gamepad' || UI.locked) return;
    e.preventDefault();
    if (UI.l3Latch) { toggleLatch(); return; }
    try { node.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
    pid = e.pointerId;
    padPressBit(256, e.pointerId, node);
  });
  function up(e) {
    if (e && pid !== null && e.pointerId !== pid) return;
    if (pid === null) return;
    padReleasePointer(pid, true);
    pid = null;
  }
  node.addEventListener('pointerup', up);
  node.addEventListener('pointercancel', up);
  node.addEventListener('lostpointercapture', up);
  bindKeyHold(node, function () {
    if (!isJoined() || Conn.role !== 'gamepad' || UI.locked) return;
    if (UI.l3Latch) toggleLatch();
    else padPressBit(256, 'kbd-l3', node);
  }, function () { if (!UI.l3Latch) padReleasePointer('kbd-l3', true); });
  inputResets.push(function () {
    pid = null;
    if (UI.l3Latched) {
      UI.l3Latched = false;
      node.setAttribute('aria-pressed', 'false');
      setText(node, 'L3');
      node.classList.remove('on');
      refreshStickClicks();
    }
  });
}

function setLocked(on) {
  UI.locked = !!on;
  if (el.gp) el.gp.classList.toggle('locked', UI.locked);
  if (el.btnBack) {
    el.btnBack.classList.toggle('locked', UI.locked);
    el.btnBack.setAttribute('aria-label', UI.locked
      ? 'Controls locked. Hold to unlock.'
      : 'Leave controller with a tap, or hold to lock.');
  }
  setText(el.backLabel, UI.locked ? 'LOCKED' : 'Leave');
  if (el.padArea) {
    const nodes = el.padArea.querySelectorAll('button, [tabindex]');
    for (let i = 0; i < nodes.length; i++) {
      const n = nodes[i];
      if (n.id === 'btn-back' || n.id === 'btn-set') continue;
      n.inert = UI.locked;
    }
  }
  if (UI.locked) {
    releaseAllInputs(true);
    closePadSettingsSilent();
    if (document.activeElement && document.activeElement.blur) document.activeElement.blur();
  }
}

/* Back: tap leaves the pad; a 450 ms hold toggles LOCKED (GamepadView). */
function bindBackKey() {
  const node = el.btnBack;
  if (!node) return;
  let pid = null;
  let timer = 0;
  let fired = false;
  function down(id) {
    if (pid !== null) return;
    pid = id;
    fired = false;
    node.classList.add('holding');
    timer = setTimeout(function () {
      timer = 0;
      if (pid === null) return;
      fired = true;
      node.classList.remove('holding');
      setLocked(!UI.locked);
    }, 450);
  }
  function up() {
    if (pid === null) return;
    if (timer) { clearTimeout(timer); timer = 0; }
    node.classList.remove('holding');
    const wasFired = fired;
    fired = false;
    pid = null;
    if (!wasFired && !UI.locked) {
      lastTapLeave = performance.now();
      leaveSession('You left the session.');
    }
  }
  let lastTapLeave = 0;
  node.addEventListener('pointerdown', function (e) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    e.preventDefault();
    try { node.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
    down(e.pointerId);
  });
  ['pointerup', 'pointercancel', 'lostpointercapture'].forEach(function (t) { node.addEventListener(t, up); });
  // Accessibility / synthetic click fallback: TalkBack (or a test click) activates a button
  // with click, not pointerdown/up. Ignore the compatibility click that follows our own tap.
  node.addEventListener('click', function () {
    if (performance.now() - lastTapLeave < 600) return;
    if (!UI.locked) leaveSession('You left the session.');
  });
  bindKeyHold(node, function () { down('kbd'); }, up);
  inputResets.push(function () {
    if (timer) clearTimeout(timer);
    timer = 0;
    pid = null;
    node.classList.remove('holding');
  });
}

/* ---------------- Gamepad deck chrome: sizing, presets, SET sheet ---------------- */

/* Same scale unit as GamepadLayout.compute: s = min(field height, field width / 1.95). */
function layoutGp() {
  const field = el.padField;
  const gp = el.gp;
  if (!field || !gp) return;
  const r = field.getBoundingClientRect();
  if (!(r.width > 0) || !(r.height > 0)) return;
  const s = Math.min(r.height, r.width / 1.95);
  gp.style.setProperty('--s', s.toFixed(2) + 'px');
  gp.style.setProperty('--h', r.height.toFixed(2) + 'px');
}

function loadPadUi() {
  const p = storeGet(localStorage, UI_KEYS.preset);
  if (p && PRESETS[p]) UI.preset = p;
  UI.swap = storeGet(localStorage, UI_KEYS.swap) === '1';
  UI.vibrate = storeGet(localStorage, UI_KEYS.vibrate) !== '0';
  UI.miniPad = storeGet(localStorage, UI_KEYS.miniPad) !== '0';
  UI.bayMode = 1;
  UI.triggerMode = storeGet(localStorage, UI_KEYS.triggerMode) === '1' ? 1 : 0;
  UI.floating = storeGet(localStorage, UI_KEYS.floating) !== '0';
  UI.l3Latch = storeGet(localStorage, UI_KEYS.l3Latch) === '1';
  if (el.optSwap) el.optSwap.checked = UI.swap;
  if (el.optVibrate) el.optVibrate.checked = UI.vibrate;
  if (el.optFloating) el.optFloating.checked = UI.floating;
  if (el.optL3latch) el.optL3latch.checked = UI.l3Latch;
  applySwap(UI.swap, false);
  applyPreset(UI.preset, false);
  applyMiniPad(UI.miniPad, false);
  applyBayMode(UI.bayMode, false);
  applyTriggerMode(UI.triggerMode, false);
}

function applyPreset(name, persist) {
  if (!PRESETS[name]) name = 'xbox';
  UI.preset = name;
  const gp = el.gp;
  if (gp) {
    const slots = PRESETS[name];
    for (const slotName in slots) {
      const slot = gp.querySelector('.gp-slot[data-slot="' + slotName + '"]');
      const widget = byId(slots[slotName]);
      if (slot && widget && widget.parentNode !== slot) slot.appendChild(widget);
    }
    gp.dataset.preset = name;
  }
  const segs = document.querySelectorAll('.gp-seg-btn[data-preset]');
  for (let i = 0; i < segs.length; i++) {
    segs[i].setAttribute('aria-pressed', String(segs[i].dataset.preset === name));
  }
  if (persist) storeSet(localStorage, UI_KEYS.preset, name);
  layoutGp();
  if (persist) releaseAllInputs(true);
}

function applySwap(on, persist) {
  UI.swap = !!on;
  if (el.gp) el.gp.dataset.swap = UI.swap ? '1' : '0';
  if (el.optSwap) el.optSwap.checked = UI.swap;
  if (persist) { storeSet(localStorage, UI_KEYS.swap, UI.swap ? '1' : '0'); releaseAllInputs(true); }
}

function applyMiniPad(on, persist) {
  UI.miniPad = !!on;
  if (el.gp) el.gp.classList.toggle('bay-off', !UI.miniPad);
  if (el.centerBay) {
    el.centerBay.classList.toggle('off', !UI.miniPad);
    el.centerBay.setAttribute('aria-label', UI.miniPad
      ? 'Center trackpad. Drag to aim the right stick; arrow keys also work.'
      : 'Center trackpad is off.');
  }
  const btns = document.querySelectorAll('[data-minipad]');
  for (let i = 0; i < btns.length; i++) {
    btns[i].setAttribute('aria-pressed', String((btns[i].dataset.minipad === '1') === UI.miniPad));
  }
  if (persist) { storeSet(localStorage, UI_KEYS.miniPad, UI.miniPad ? '1' : '0'); releaseAllInputs(true); }
}

function applyBayMode(mode, persist) {
  UI.bayMode = mode === 0 ? 0 : 1;
  const btns = document.querySelectorAll('[data-baymode]');
  for (let i = 0; i < btns.length; i++) {
    btns[i].setAttribute('aria-pressed', String((parseInt(btns[i].dataset.baymode, 10) || 0) === UI.bayMode));
  }
  if (persist) { storeSet(localStorage, UI_KEYS.bayMode, String(UI.bayMode)); releaseAllInputs(true); }
}

function applyTriggerMode(mode, persist) {
  UI.triggerMode = mode === 1 ? 1 : 0;
  const btns = document.querySelectorAll('[data-triggermode]');
  for (let i = 0; i < btns.length; i++) {
    btns[i].setAttribute('aria-pressed', String((parseInt(btns[i].dataset.triggermode, 10) || 0) === UI.triggerMode));
  }
  if (persist) { storeSet(localStorage, UI_KEYS.triggerMode, String(UI.triggerMode)); releaseAllInputs(true); }
}

function openPadSettings(open) {
  const panel = el.padSettings;
  if (!panel) return;
  const want = typeof open === 'boolean' ? open : panel.hidden;
  if (want === UI.settingsOpen) return;
  UI.settingsOpen = want;
  panel.hidden = !want;
  if (el.btnSet) el.btnSet.setAttribute('aria-expanded', String(want));
  if (want) {
    // Mirror the app's cancelAll() before onOpenSettings(): release any held
    // control and send one neutral frame before the sheet takes focus.
    releaseAllInputs(true);
    const first = panel.querySelector('.gp-seg-btn[aria-pressed="true"]') ||
      panel.querySelector('.gp-seg-btn') || el.padSettingsClose;
    if (first) {
      try { first.focus({ preventScroll: true }); } catch (_) { try { first.focus(); } catch (_) { /* ignore */ } }
    }
  } else if (el.btnSet) {
    try { el.btnSet.focus({ preventScroll: true }); } catch (_) { try { el.btnSet.focus(); } catch (_) { /* ignore */ } }
  }
}

function closePadSettingsSilent() {
  UI.settingsOpen = false;
  if (el.padSettings) el.padSettings.hidden = true;
  if (el.btnSet) el.btnSet.setAttribute('aria-expanded', 'false');
}

function bindPadChrome() {
  if (el.btnSet) {
    el.btnSet.addEventListener('click', function () { openPadSettings(!UI.settingsOpen); });
  }
  [el.padSettingsClose, el.padSettingsX].forEach(function (node) {
    if (node) node.addEventListener('click', function () { openPadSettings(false); });
  });
  if (el.padSettings) {
    el.padSettings.addEventListener('click', function (e) {
      if (e.target === el.padSettings) openPadSettings(false);
    });
    el.padSettings.addEventListener('keydown', function (e) {
      if (e.key === 'Escape') { e.preventDefault(); openPadSettings(false); }
    });
  }
  const segs = document.querySelectorAll('.gp-seg-btn[data-preset]');
  for (let i = 0; i < segs.length; i++) {
    segs[i].addEventListener('click', function () { applyPreset(segs[i].dataset.preset, true); });
  }
  const miniBtns = document.querySelectorAll('[data-minipad]');
  for (let i = 0; i < miniBtns.length; i++) {
    miniBtns[i].addEventListener('click', function () { applyMiniPad(miniBtns[i].dataset.minipad === '1', true); });
  }
  const bayBtns = document.querySelectorAll('[data-baymode]');
  for (let i = 0; i < bayBtns.length; i++) {
    bayBtns[i].addEventListener('click', function () {
      if (bayBtns[i].disabled) return;
      applyBayMode(parseInt(bayBtns[i].dataset.baymode, 10) || 0, true);
    });
  }
  const trigBtns = document.querySelectorAll('[data-triggermode]');
  for (let i = 0; i < trigBtns.length; i++) {
    trigBtns[i].addEventListener('click', function () {
      applyTriggerMode(parseInt(trigBtns[i].dataset.triggermode, 10) || 0, true);
    });
  }
  if (el.optSwap) {
    el.optSwap.addEventListener('change', function () { applySwap(el.optSwap.checked, true); });
  }
  if (el.optVibrate) {
    el.optVibrate.addEventListener('change', function () {
      UI.vibrate = !!el.optVibrate.checked;
      storeSet(localStorage, UI_KEYS.vibrate, UI.vibrate ? '1' : '0');
    });
  }
  if (el.optFloating) {
    el.optFloating.addEventListener('change', function () {
      UI.floating = !!el.optFloating.checked;
      storeSet(localStorage, UI_KEYS.floating, UI.floating ? '1' : '0');
      releaseAllInputs(true);
    });
  }
  if (el.optL3latch) {
    el.optL3latch.addEventListener('change', function () {
      UI.l3Latch = !!el.optL3latch.checked;
      storeSet(localStorage, UI_KEYS.l3Latch, UI.l3Latch ? '1' : '0');
      releaseAllInputs(true);
    });
  }
  window.addEventListener('resize', layoutGp);
  if (el.padField && typeof ResizeObserver !== 'undefined') {
    try { new ResizeObserver(layoutGp).observe(el.padField); } catch (_) { /* ignore */ }
  }
}

/* ---------------- Pointer (touchpad) role ---------------- */

function sendPointerMsg(fields) {
  if (!isJoined() || Conn.role !== 'pointer' || !Conn.rawKey) return false;
  const msg = buildPointerMessage(nextSeq(), fields || {});
  return sendEncrypted(msg);
}

function flushPointer() {
  Ptr.flushTimer = 0;
  if (!isJoined() || Conn.role !== 'pointer') {
    Ptr.accX = 0; Ptr.accY = 0; Ptr.wheelAcc = 0;
    return;
  }
  let dx = Math.trunc(Ptr.accX);
  let dy = Math.trunc(Ptr.accY);
  Ptr.accX -= dx;
  Ptr.accY -= dy;
  let wheel = Math.trunc(Ptr.wheelAcc / 24);
  if (wheel !== 0) Ptr.wheelAcc -= wheel * 24;
  if (dx !== 0 || dy !== 0) {
    const sx = clamp(dx, -512, 512);
    const sy = clamp(dy, -512, 512);
    Ptr.accX += dx - sx;
    Ptr.accY += dy - sy;
    sendPointerMsg({ dx: sx, dy: sy, buttons: Ptr.buttons, wheel: 0 });
  }
  if (wheel !== 0) {
    sendPointerMsg({ dx: 0, dy: 0, buttons: Ptr.buttons, wheel: clamp(wheel, -10, 10) });
  }
}

function schedulePointerFlush() {
  if (Ptr.flushTimer) return;
  Ptr.flushTimer = setTimeout(flushPointer, 16);
}

function sendPointerTap(bit) {
  if (!isJoined() || Conn.role !== 'pointer') return;
  sendPointerMsg({ dx: 0, dy: 0, buttons: (Ptr.buttons | bit) & 7, wheel: 0 });
  setTimeout(function () {
    if (isJoined() && Conn.role === 'pointer') {
      sendPointerMsg({ dx: 0, dy: 0, buttons: Ptr.buttons, wheel: 0 });
    }
  }, 50);
}

/** Cursor gain ported from TouchpadMath.pointerGain (CSS px == dp on Android browsers). */
function pointerGain(speedDp, sensitivityPct, acceleration) {
  const sens = clamp(sensitivityPct, 20, 300) / 100;
  let base;
  if (!acceleration) {
    base = 1.6;
  } else {
    const s = Math.max(0, speedDp);
    base = s < 2.5 ? 0.65 + (s / 2.5) * 0.5 : Math.min(1.15 + (s - 2.5) * 0.11, 4.8);
  }
  return base * sens;
}

function bindPointerControls() {
  const pad = el.touchpad;
  if (pad) {
    pad.addEventListener('pointerdown', function (e) {
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      if (!isJoined() || Conn.role !== 'pointer') return;
      e.preventDefault();
      try { pad.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
      const now = performance.now();
      Ptr.pointers.set(e.pointerId, {
        x: e.clientX, y: e.clientY, t: now, moved: false, dist: 0, startAccX: 0, startAccY: 0,
      });
      if (!Ptr.gesture) Ptr.gesture = { maxCount: 1, moved: false, t0: now };
      else Ptr.gesture.maxCount = Math.max(Ptr.gesture.maxCount, Ptr.pointers.size);
      // Second tap inside the double-tap window holds left for a drag.
      if (Ptr.pointers.size === 1 && now - Ptr.lastTapUp <= 280) {
        Ptr.dragging = true;
        Ptr.lastTapUp = -1e9;
        Ptr.buttons |= 1;
        sendPointerMsg({ dx: 0, dy: 0, buttons: Ptr.buttons, wheel: 0 });
      }
      pad.classList.add('active');
      if (Ptr.pointers.size >= 2) Ptr.wheelAcc = 0;
    });
    pad.addEventListener('pointermove', function (e) {
      const p = Ptr.pointers.get(e.pointerId);
      if (!p) return;
      e.preventDefault();
      const dx = e.clientX - p.x;
      const dy = e.clientY - p.y;
      p.x = e.clientX;
      p.y = e.clientY;
      const g = Ptr.gesture;
      if (!g) return;
      if (Ptr.pointers.size >= 2) {
        if (!p.moved) {
          p.dist += Math.abs(dx) + Math.abs(dy);
          if (p.dist > 6) { p.moved = true; g.moved = true; }
        } else {
          g.moved = true;
        }
        if (g.moved) {
          Ptr.wheelAcc += dy;
          schedulePointerFlush();
        }
      } else if (g.maxCount < 2) {
        if (!p.moved) {
          p.dist += Math.abs(dx) + Math.abs(dy);
          p.startAccX += dx;
          p.startAccY += dy;
          if (p.dist > 6) {
            p.moved = true;
            g.moved = true;
            Ptr.accX += p.startAccX * pointerGain(Math.hypot(p.startAccX, p.startAccY), 100, true);
            Ptr.accY += p.startAccY * pointerGain(Math.hypot(p.startAccX, p.startAccY), 100, true);
            schedulePointerFlush();
          }
        } else {
          g.moved = true;
          const gain = pointerGain(Math.hypot(dx, dy), 100, true);
          Ptr.accX += dx * gain;
          Ptr.accY += dy * gain;
          schedulePointerFlush();
        }
      }
    });
    function end(e) {
      const p = Ptr.pointers.get(e.pointerId);
      if (!p) return;
      Ptr.pointers.delete(e.pointerId);
      if (Ptr.pointers.size === 0) {
        const g = Ptr.gesture;
        Ptr.gesture = null;
        pad.classList.remove('active');
        if (Ptr.dragging) {
          Ptr.dragging = false;
          Ptr.lastTapUp = -1e9;
          Ptr.buttons &= ~1;
          sendPointerMsg({ dx: 0, dy: 0, buttons: Ptr.buttons, wheel: 0 });
          return;
        }
        if (!g || g.moved) return;
        if (performance.now() - g.t0 > 400) return;
        Ptr.lastTapUp = performance.now();
        if (g.maxCount >= 3) sendPointerTap(4);
        else if (g.maxCount === 2) sendPointerTap(2);
        else if (g.maxCount === 1) sendPointerTap(1);
      }
    }
    pad.addEventListener('pointerup', end);
    pad.addEventListener('pointercancel', end);
    pad.addEventListener('lostpointercapture', end);
    pad.addEventListener('contextmenu', function (e) { e.preventDefault(); });
    pad.addEventListener('keydown', function (e) {
      if (!isJoined() || Conn.role !== 'pointer') return;
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        sendPointerTap(e.shiftKey ? 2 : 1);
        return;
      }
      if (e.key === 'm' || e.key === 'M') {
        e.preventDefault();
        sendPointerTap(4);
        return;
      }
      const dir = ARROW_DIR[e.key];
      if (!dir) return;
      e.preventDefault();
      const step = 24;
      if (dir === 'up') Ptr.accY -= step;
      else if (dir === 'down') Ptr.accY += step;
      else if (dir === 'left') Ptr.accX -= step;
      else Ptr.accX += step;
      schedulePointerFlush();
    });
    inputResets.push(function () {
      for (const id of Array.from(Ptr.pointers.keys())) {
        try { pad.releasePointerCapture(id); } catch (_) { /* ignore */ }
      }
      Ptr.pointers.clear();
      Ptr.gesture = null;
      Ptr.accX = 0; Ptr.accY = 0; Ptr.wheelAcc = 0;
      if (Ptr.flushTimer) { clearTimeout(Ptr.flushTimer); Ptr.flushTimer = 0; }
      pad.classList.remove('active');
    });
  }

  [[el.ptrLeft, 1], [el.ptrMid, 4], [el.ptrRight, 2]].forEach(function (pair) {
    const node = pair[0];
    if (!node) return;
    const bit = parseInt(node.dataset.ptrbit, 10) | pair[1];
    function press(id) {
      Ptr.buttonPointers.set(id, { bit, node });
      node.classList.add('on');
      const was = Ptr.buttons;
      Ptr.buttons = (Ptr.buttons | bit) & 7;
      if (Ptr.buttons !== was) sendPointerMsg({ dx: 0, dy: 0, buttons: Ptr.buttons, wheel: 0 });
    }
    function up(id) {
      const rec = Ptr.buttonPointers.get(id);
      if (!rec) return;
      Ptr.buttonPointers.delete(id);
      node.classList.remove('on');
      let still = false;
      for (const r of Ptr.buttonPointers.values()) if (r.bit === rec.bit) still = true;
      const was = Ptr.buttons;
      if (!still) Ptr.buttons &= ~rec.bit;
      if (Ptr.buttons !== was) sendPointerMsg({ dx: 0, dy: 0, buttons: Ptr.buttons, wheel: 0 });
    }
    node.addEventListener('pointerdown', function (e) {
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      if (!isJoined() || Conn.role !== 'pointer') return;
      e.preventDefault();
      try { node.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
      press(e.pointerId);
    });
    const upHandler = function (e) { up(e.pointerId); };
    node.addEventListener('pointerup', upHandler);
    node.addEventListener('pointercancel', upHandler);
    node.addEventListener('lostpointercapture', upHandler);
    bindKeyHold(node, function () {
      if (!isJoined() || Conn.role !== 'pointer') return;
      press('kbd-' + bit);
    }, function () { up('kbd-' + bit); });
    inputResets.push(function () {
      for (const pair2 of Ptr.buttonPointers) {
        try { pair2[1].node.releasePointerCapture(pair2[0]); } catch (_) { /* ignore */ }
      }
      Ptr.buttonPointers.clear();
      node.classList.remove('on');
    });
  });
}

/* ---------------- Lifecycle ---------------- */

function onPageHideOrBlur() {
  if (isJoined() && (Conn.role === 'gamepad' || Conn.role === 'pointer')) {
    releaseAllInputs(true);
  }
  releaseWakeLock();
}



/* ---------------- Theme follow (served from the active Omadesk theme) ---------------- */

function initThemeFollow() {
  const link = document.getElementById('theme-css');
  if (!link || typeof fetch !== 'function') return;
  let last = '';
  function applyMeta() {
    try {
      const cs = getComputedStyle(document.documentElement);
      const bg = (cs.getPropertyValue('--bg') || '').trim();
      const scheme = (cs.getPropertyValue('color-scheme') || cs.colorScheme || '').trim();
      const metaColor = document.querySelector('meta[name="theme-color"]');
      if (metaColor && bg) metaColor.setAttribute('content', bg);
      const metaScheme = document.querySelector('meta[name="color-scheme"]');
      if (metaScheme && scheme) metaScheme.setAttribute('content', scheme);
    } catch (_) { /* ignore */ }
  }
  async function refresh() {
    try {
      const res = await fetch('/theme.css', { cache: 'no-store', credentials: 'same-origin' });
      if (!res.ok) return;
      const text = await res.text();
      if (text === last) return;
      last = text;
      link.href = '/theme.css?t=' + Date.now();
      applyMeta();
    } catch (_) { /* offline/tests: keep fallback tokens */ }
  }
  link.addEventListener('load', applyMeta);
  refresh();
  window.addEventListener('focus', refresh);
  window.addEventListener('online', refresh);
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'visible') refresh();
  });
  setInterval(function () {
    if (document.visibilityState !== 'hidden') refresh();
  }, 4000);
}

/* ---------------- Boot ---------------- */

function bindEvents() {
  el.joinForm.addEventListener('submit', function (e) {
    e.preventDefault();
    startJoin();
  });
  const radios = document.querySelectorAll('input[name="role"]');
  for (let i = 0; i < radios.length; i++) {
    radios[i].addEventListener('change', updateRoleHint);
  }
  el.nameInput.addEventListener('input', function () {
    if (el.joinStatus && !el.joinStatus.hidden) setJoinStatus('');
  });
  el.pendingCancel.addEventListener('click', function () { leaveSession('Join cancelled.'); });
  if (el.padLeave) el.padLeave.addEventListener('click', function () { leaveSession('You left the session.'); });
  if (el.ptrLeave) el.ptrLeave.addEventListener('click', function () { leaveSession('You left the session.'); });
  el.viewLeave.addEventListener('click', function () { leaveSession('You left the session.'); });

  bindGamepadControls();
  bindPointerControls();

  window.addEventListener('pagehide', onPageHideOrBlur);
  window.addEventListener('blur', onPageHideOrBlur);
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'hidden') {
      onPageHideOrBlur();
    } else if (isJoined()) {
      requestWakeLock();
    }
  });
  window.addEventListener('contextmenu', function (e) {
    if (activeScreen === 'pad' || activeScreen === 'pointer') e.preventDefault();
  });
  window.addEventListener('dragstart', function (e) {
    if (activeScreen === 'pad' || activeScreen === 'pointer') e.preventDefault();
  });
}

let booted = false;

function boot() {
  if (booted) return;
  booted = true;
  initElements();
  bindEvents();
  initThemeFollow();
  let rawHash = '';
  try {
    rawHash = location.hash || '';
  } catch (_) { /* ignore */ }
  // Check the crypto library before clearing the link fragment: if the
  // vendor script failed, a reload still has the (fragment-only) payload.
  try {
    getNoble();
  } catch (_) {
    showError('The controller failed to load its local crypto library.', 'Cannot start');
    return;
  }
  try {
    history.replaceState(null, '', location.pathname + location.search);
  } catch (_) { /* ignore */ }
  const parsed = parseJoinPayload(rawHash);
  if (!parsed.ok) {
    showError(parsed.message, 'Cannot open link');
    return;
  }
  Conn.payload = parsed.payload;
  initJoinForm();
  setScreen('join');
}

/* ---------------- Test surface / auto-boot ---------------- */

const api = Object.freeze({
  SPKI_PREFIX,
  MAX_FRAME,
  MAX_PLAINTEXT,
  IV_LEN,
  TAG_LEN,
  b64uEncode,
  b64uDecode,
  parseJoinPayload,
  packSpki,
  parseSpki,
  generateKeyPair,
  deriveKeyMaterial,
  encryptFrame,
  decryptFrame,
  cleanName,
  sanitizeHost,
  stickFromVector,
  hatFromVector,
  evalStick,
  evalDpad,
  evalFaceMask,
  stickCapOffset,
  initThemeFollow,
  buildPadMessage,
  buildPointerMessage,
});
if (typeof globalThis !== 'undefined') globalThis.OmadeskRemote = api;

if (typeof document !== 'undefined') {
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
}
