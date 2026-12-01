// MAX proxy для J2ME-клиента.
// J2ME --HTTPS--> Worker --> Durable Object (держит WebSocket к MAX) --> wss://api.oneme.ru/websocket
// С MAX говорим бинарным протоколом ver=10 (MessagePack, кадры по 10 байт заголовка).
//
// Секреты:
//   TOKEN      - токен доступа MAX (payload.token из LOGIN в web.max.ru)
//   DEVICE_ID  - deviceId из INIT той же сессии, откуда взят токен
//   APP_KEY    - твой пароль к этому воркеру; телефон шлёт его в заголовке X-Key
//
// Маршруты (всегда HTTP 200, ошибка приходит как {"e":"..."}):
//   GET  /ping                 - "pong", проверка TLS/связи, MAX не трогает
//   GET  /version              - версия кода воркера
//   GET  /status               - вход в MAX: {"ok":1,"name":"...","chats":N}
//   GET  /chats                - [{"i":"id","t":"название","k":"DIALOG","l":"последнее","n":непрочитанных}]
//   GET  /history?chat=ID&n=20 - [{"i":"id","a":"автор","t":время_мс,"x":"текст"}] от старых к новым
//   POST /send?chat=ID         - тело = текст сообщения (UTF-8); ответ {"ok":1,"i":"id"}
//   POST /read?chat=ID&message=ID&mark=MS - отметить сообщение прочитанным
//   GET  /shape                - структура ответа LOGIN (только имена полей и типы, без данных)
//   GET  /raw?op=N&p={json}    - отладка: любой опкод; &shape=1 покажет только структуру ответа
//   GET  /wstest[?login=1]     - диагностика соединения с MAX

const VERSION = "v9-push-65";
const WS_URL = "https://api.oneme.ru/websocket";
const UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36";
const PING_MS = 15000;      // heartbeat к MAX
const IDLE_MS = 600000;     // нет запросов от телефона 10 минут - закрываем соединение с MAX
const RETRY_MS = 10000;     // пауза после неудачного входа (чтобы не жечь токен)
const REQUEST_MS = 250;     // минимальная пауза между запросами к MAX
const CHATS_REFRESH_MS = 90000;
const CHAT_UNSUBSCRIBE_MS = 30000;
const HISTORY_LIMIT = 100;

// ---------- Вспомогательное ----------

function json(obj) {
  return new Response(JSON.stringify(obj), {
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

function msgText(m) {
  if (m.text) return m.text;
  const a = m.attaches;
  if (a && a.length) return "[" + String(a[0]._type || "file").toLowerCase() + "]";
  return "";
}

// id из адреса -> BigInt (так id уходят в MAX); null, если это не число
function parseId(s) {
  if (s === null || !/^-?\d+$/.test(s)) return null;
  return BigInt(s);
}

// Структура значения без самих данных: имена полей и типы. Для массива показан первый элемент.
function shapeOf(v, d) {
  if (v === null || v === undefined) return "null";
  if (Array.isArray(v)) return v.length ? ["[" + v.length + "]", shapeOf(v[0], d)] : "[]";
  if (v instanceof Ext) return "ext" + v.type;
  if (v instanceof Uint8Array) return "bin";
  if (typeof v === "bigint") return "bigint";
  if (typeof v === "object") {
    if (d <= 0) return "{...}";
    const o = {};
    for (const k of Object.keys(v)) o[k] = shapeOf(v[k], d - 1);
    return o;
  }
  return typeof v;
}

// ---------- Бинарный протокол MAX (ver=10): MessagePack + LZ4 + кадры ----------

class Ext {
  constructor(type, data) {
    this.type = type;
    this.data = data;
  }
}

class U64 {
  constructor(value) {
    this.value = BigInt(value);
  }
}

function u64Bytes(n) {
  const b = new Uint8Array(9);
  b[0] = 0xcf;
  new DataView(b.buffer).setBigUint64(1, BigInt(n));
  return b;
}

function mpWriteStr(s, out) {
  const b = new TextEncoder().encode(s);
  const n = b.length;
  if (n < 32) out.push(0xa0 | n);
  else if (n < 256) out.push(0xd9, n);
  else if (n < 65536) out.push(0xda, n >> 8, n & 255);
  else out.push(0xdb, (n >>> 24) & 255, (n >> 16) & 255, (n >> 8) & 255, n & 255);
  for (let i = 0; i < n; i++) out.push(b[i]);
}

function mpWriteInt(v, out) {
  if (!Number.isInteger(v)) {
    const b = new Uint8Array(9);
    b[0] = 0xcb;
    new DataView(b.buffer).setFloat64(1, v);
    for (let i = 0; i < 9; i++) out.push(b[i]);
    return;
  }
  if (v >= 0) {
    if (v < 128) out.push(v);
    else if (v < 256) out.push(0xcc, v);
    else if (v < 65536) out.push(0xcd, v >> 8, v & 255);
    else if (v < 4294967296) out.push(0xce, (v >>> 24) & 255, (v >>> 16) & 255, (v >>> 8) & 255, v & 255);
    else {
      const b = u64Bytes(v);
      for (let i = 0; i < 9; i++) out.push(b[i]);
    }
  } else if (v >= -32) {
    out.push(v & 255);
  } else if (v >= -128) {
    out.push(0xd0, v & 255);
  } else if (v >= -32768) {
    out.push(0xd1, (v >> 8) & 255, v & 255);
  } else if (v >= -2147483648) {
    out.push(0xd2, (v >> 24) & 255, (v >> 16) & 255, (v >> 8) & 255, v & 255);
  } else {
    const b = new Uint8Array(9);
    b[0] = 0xd3;
    new DataView(b.buffer).setBigInt64(1, BigInt(v));
    for (let i = 0; i < 9; i++) out.push(b[i]);
  }
}

function mpWrite(v, out) {
  if (v === null || v === undefined) {
    out.push(0xc0);
  } else if (v === true) {
    out.push(0xc3);
  } else if (v === false) {
    out.push(0xc2);
  } else if (typeof v === "number") {
    mpWriteInt(v, out);
  } else if (typeof v === "bigint") {
    // BigInt (id чатов, пользователей, сообщений) браузер шлёт как ext type 1 вокруг 64-битного числа
    const b = new Uint8Array(9);
    b[0] = v >= 0n ? 0xcf : 0xd3;
    const dv = new DataView(b.buffer);
    if (v >= 0n) dv.setBigUint64(1, v);
    else dv.setBigInt64(1, v);
    out.push(0xc7, 9, 1);
    for (let i = 0; i < 9; i++) out.push(b[i]);
  } else if (v instanceof U64) {
    // обычное msgpack-число uint64, без ext
    out.push(0xcf);
    const b = new Uint8Array(8);
    new DataView(b.buffer).setBigUint64(0, v.value);
    for (let i = 0; i < 8; i++) out.push(b[i]);
  } else if (typeof v === "string") {
    mpWriteStr(v, out);
  } else if (v instanceof Ext) {
    out.push(0xc7, v.data.length, v.type);
    for (let i = 0; i < v.data.length; i++) out.push(v.data[i]);
  } else if (Array.isArray(v)) {
    const n = v.length;
    if (n < 16) out.push(0x90 | n);
    else out.push(0xdc, n >> 8, n & 255);
    for (let i = 0; i < n; i++) mpWrite(v[i], out);
  } else {
    const keys = Object.keys(v);
    const n = keys.length;
    if (n < 16) out.push(0x80 | n);
    else out.push(0xde, n >> 8, n & 255);
    for (let i = 0; i < n; i++) {
      mpWriteStr(keys[i], out);
      mpWrite(v[keys[i]], out);
    }
  }
}

function mpEncode(value) {
  const out = [];
  mpWrite(value, out);
  return Uint8Array.from(out);
}

function mpNum(big) {
  return big <= BigInt(Number.MAX_SAFE_INTEGER) && big >= BigInt(Number.MIN_SAFE_INTEGER) ? Number(big) : big;
}

function mpExt(et, data) {
  if (et === 1) {
    try {
      const v = mpDecode(data);
      if (typeof v === "number" || typeof v === "bigint") return BigInt(v);
    } catch (e) {}
  }
  return new Ext(et, data);
}

function mpMap(r, n) {
  const o = {};
  for (let k = 0; k < n; k++) {
    const key = mpRead(r);
    o[String(key)] = mpRead(r);
  }
  return o;
}

function mpArr(r, n) {
  const a = [];
  for (let k = 0; k < n; k++) a.push(mpRead(r));
  return a;
}

function mpStr(r, n) {
  const s = new TextDecoder().decode(r.b.subarray(r.i, r.i + n));
  r.i += n;
  return s;
}

function mpBytes(r, n) {
  const d = r.b.subarray(r.i, r.i + n);
  r.i += n;
  return d;
}

function mpRead(r) {
  const b = r.b;
  if (r.i >= b.length) throw new Error("msgpack: неожиданный конец");
  const t = b[r.i++];
  const dv = new DataView(b.buffer, b.byteOffset, b.byteLength);
  if (t <= 0x7f) return t;
  if (t >= 0xe0) return t - 256;
  if (t >= 0x80 && t <= 0x8f) return mpMap(r, t & 15);
  if (t >= 0x90 && t <= 0x9f) return mpArr(r, t & 15);
  if (t >= 0xa0 && t <= 0xbf) return mpStr(r, t & 31);
  let n;
  switch (t) {
    case 0xc0:
      return null;
    case 0xc2:
      return false;
    case 0xc3:
      return true;
    case 0xc4:
      n = b[r.i++];
      return mpBytes(r, n);
    case 0xc5:
      n = dv.getUint16(r.i);
      r.i += 2;
      return mpBytes(r, n);
    case 0xc6:
      n = dv.getUint32(r.i);
      r.i += 4;
      return mpBytes(r, n);
    case 0xc7: {
      n = b[r.i++];
      const et = b[r.i++];
      return mpExt(et, mpBytes(r, n));
    }
    case 0xc8: {
      n = dv.getUint16(r.i);
      const et = b[r.i + 2];
      r.i += 3;
      return mpExt(et, mpBytes(r, n));
    }
    case 0xc9: {
      n = dv.getUint32(r.i);
      const et = b[r.i + 4];
      r.i += 5;
      return mpExt(et, mpBytes(r, n));
    }
    case 0xca:
      r.i += 4;
      return dv.getFloat32(r.i - 4);
    case 0xcb:
      r.i += 8;
      return dv.getFloat64(r.i - 8);
    case 0xcc:
      return b[r.i++];
    case 0xcd:
      r.i += 2;
      return dv.getUint16(r.i - 2);
    case 0xce:
      r.i += 4;
      return dv.getUint32(r.i - 4);
    case 0xcf:
      r.i += 8;
      return mpNum(dv.getBigUint64(r.i - 8));
    case 0xd0:
      r.i += 1;
      return dv.getInt8(r.i - 1);
    case 0xd1:
      r.i += 2;
      return dv.getInt16(r.i - 2);
    case 0xd2:
      r.i += 4;
      return dv.getInt32(r.i - 4);
    case 0xd3:
      r.i += 8;
      return mpNum(dv.getBigInt64(r.i - 8));
    case 0xd4:
    case 0xd5:
    case 0xd6:
    case 0xd7:
    case 0xd8: {
      const len = 1 << (t - 0xd4);
      const et = b[r.i++];
      return mpExt(et, mpBytes(r, len));
    }
    case 0xd9:
      n = b[r.i++];
      return mpStr(r, n);
    case 0xda:
      n = dv.getUint16(r.i);
      r.i += 2;
      return mpStr(r, n);
    case 0xdb:
      n = dv.getUint32(r.i);
      r.i += 4;
      return mpStr(r, n);
    case 0xdc:
      n = dv.getUint16(r.i);
      r.i += 2;
      return mpArr(r, n);
    case 0xdd:
      n = dv.getUint32(r.i);
      r.i += 4;
      return mpArr(r, n);
    case 0xde:
      n = dv.getUint16(r.i);
      r.i += 2;
      return mpMap(r, n);
    case 0xdf:
      n = dv.getUint32(r.i);
      r.i += 4;
      return mpMap(r, n);
  }
  throw new Error("msgpack: неизвестный байт 0x" + t.toString(16) + " на позиции " + (r.i - 1));
}

function mpDecode(buf) {
  return mpRead({ b: buf, i: 0 });
}

// LZ4 (блочный формат, без заголовка)
function lz4Decompress(src) {
  let out = new Uint8Array(Math.max(1024, src.length * 4));
  let o = 0;
  let i = 0;
  const need = (n) => {
    if (o + n > out.length) {
      let c = out.length * 2;
      while (c < o + n) c *= 2;
      const t = new Uint8Array(c);
      t.set(out.subarray(0, o));
      out = t;
    }
  };
  while (i < src.length) {
    const token = src[i++];
    let lit = token >> 4;
    if (lit === 15) {
      let x;
      do {
        x = src[i++];
        lit += x;
      } while (x === 255);
    }
    need(lit);
    out.set(src.subarray(i, i + lit), o);
    o += lit;
    i += lit;
    if (i >= src.length) break;
    const off = src[i] | (src[i + 1] << 8);
    i += 2;
    if (off === 0 || off > o) throw new Error("lz4: плохое смещение");
    let ml = token & 15;
    if (ml === 15) {
      let x;
      do {
        x = src[i++];
        ml += x;
      } while (x === 255);
    }
    ml += 4;
    need(ml);
    for (let k = 0; k < ml; k++) {
      out[o] = out[o - off];
      o++;
    }
  }
  return out.subarray(0, o);
}

// "Сжатие" без самого сжатия: один блок из одних литералов. Это корректный LZ4.
function lz4Literals(src) {
  const head = [];
  let n = src.length;
  if (n < 15) {
    head.push(n << 4);
  } else {
    head.push(0xf0);
    n -= 15;
    while (n >= 255) {
      head.push(255);
      n -= 255;
    }
    head.push(n);
  }
  const out = new Uint8Array(head.length + src.length);
  out.set(head, 0);
  out.set(src, head.length);
  return out;
}

// Кадр: ver(1) cmd(1) seq(2) opcode(2) packed(4); packed = флаги(старший байт) | длина тела
function packFrame(cmd, seq, opcode, obj, compress) {
  let body = mpEncode(obj);
  let flags = 0;
  if (compress) {
    body = lz4Literals(body);
    flags = 2;
  }
  const f = new Uint8Array(10 + body.length);
  const dv = new DataView(f.buffer);
  dv.setUint8(0, 10);
  dv.setUint8(1, cmd);
  dv.setUint16(2, seq);
  dv.setUint16(4, opcode);
  dv.setUint32(6, ((flags << 24) | body.length) >>> 0);
  f.set(body, 10);
  return f;
}

function unpackFrame(buf) {
  if (buf.length < 10) throw new Error("кадр короче заголовка: " + buf.length);
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  const packed = dv.getUint32(6);
  const f = {
    ver: dv.getUint8(0),
    cmd: dv.getUint8(1),
    seq: dv.getUint16(2),
    opcode: dv.getUint16(4),
    flags: packed >>> 24,
    len: packed & 0xffffff,
    payload: null,
    error: "",
  };
  f.raw = buf.subarray(10, 10 + f.len);
  if (f.len === 0) return f;
  try {
    const data = f.flags !== 0 ? lz4Decompress(f.raw) : f.raw;
    f.payload = mpDecode(data);
  } catch (e) {
    f.error = String((e && e.message) || e);
  }
  return f;
}

function hex(u8, max) {
  let s = "";
  const n = Math.min(u8.length, max || 40);
  for (let i = 0; i < n; i++) s += (u8[i] < 16 ? "0" : "") + u8[i].toString(16);
  return s + (u8.length > n ? "..." : "");
}

function initPayload(env) {
  return {
    userAgent: {
      deviceType: "WEB",
      pushDeviceType: "WEBPUSH",
      locale: "en",
      deviceLocale: "en",
      osVersion: "Windows",
      deviceName: "Google Chrome 158.0.0.0",
      headerUserAgent: UA,
      isPwa: false,
      appVersion: "26.11.11",
      screen: "1080x1920 1.0x",
      timezone: "Asia/Irkutsk",
    },
    deviceId: env.DEVICE_ID,
    clientSessionId: BigInt(Date.now()),
  };
}

function loginPayload(env) {
  return {
    interactive: true,
    token: env.TOKEN,
    chatsCount: 1,
    chatsSync: 0,
    contactsSync: 0,
    presenceSync: 0,
    draftsSync: 0,
  };
}
function wsSummary(p) {
  if (p === null || typeof p !== "object") return String(p);
  if (p.error) return "error=" + p.error + (p.message ? ", message=" + p.message : "");
  return "поля: " + Object.keys(p).join(",");
}

async function wsTestOne(env, withLogin, compress) {
  const lines = [];
  const t0 = Date.now();
  const note = (s) => lines.push("+" + (Date.now() - t0) + "ms  " + s);

  let resp;
  try {
    resp = await fetch(WS_URL, {
      headers: { Upgrade: "websocket", Origin: "https://web.max.ru", "User-Agent": UA },
    });
  } catch (e) {
    note("fetch упал: " + ((e && e.message) || e));
    return lines.join("\n");
  }
  note("upgrade: HTTP " + resp.status + (resp.webSocket ? ", websocket получен" : ", websocket НЕ получен"));
  const ws = resp.webSocket;
  if (!ws) return lines.join("\n");

  ws.accept();
  let finish;
  const closed = new Promise((r) => {
    finish = r;
  });
  let sentLogin = false;

  ws.addEventListener("message", (e) => {
    if (typeof e.data === "string") {
      note("текстовый кадр: " + e.data.slice(0, 160));
      return;
    }
    const u8 = e.data instanceof Uint8Array ? e.data : new Uint8Array(e.data);
    let f;
    try {
      f = unpackFrame(u8);
    } catch (err) {
      note("кадр не разобран: " + err.message + "; hex: " + hex(u8, 40));
      return;
    }
    let desc =
      "кадр: ver=" + f.ver + " cmd=" + f.cmd + " seq=" + f.seq + " opcode=" + f.opcode +
      " flags=" + f.flags + " len=" + f.len;
    if (f.error) desc += " | ошибка разбора тела: " + f.error + "; hex тела: " + hex(f.raw, 40);
    else desc += " | " + wsSummary(f.payload);
    note(desc);

    if (f.opcode === 6 && f.cmd !== 0) {
      if (f.cmd === 1 && withLogin && !sentLogin) {
        sentLogin = true;
        ws.send(packFrame(0, 2, 19, loginPayload(env), compress));
        note("LOGIN отправлен");
      } else {
        finish();
      }
    } else if (f.opcode === 19) {
      finish();
    }
  });
  ws.addEventListener("close", (e) => {
    note("close: code=" + e.code + " reason='" + e.reason + "' clean=" + e.wasClean);
    finish();
  });
  ws.addEventListener("error", (e) => {
    note("error: " + ((e && e.message) || "(без текста)"));
  });

  ws.send(packFrame(0, 1, 6, initPayload(env), compress));
  note("INIT отправлен (" + (compress ? "LZ4" : "без сжатия") + ")");

  await Promise.race([closed, new Promise((r) => setTimeout(r, 8000))]);
  note("конец");
  try {
    ws.close(1000, "test");
  } catch (e) {}
  return lines.join("\n");
}

async function wsTest(env, withLogin) {
  const a = await wsTestOne(env, withLogin, false);
  const b = await wsTestOne(env, withLogin, true);
  return "wstest v3 (бинарный протокол)\n\n=== без сжатия ===\n" + a + "\n\n=== с LZ4, как у браузера ===\n" + b;
}
// ---------- Воркер: проверка ключа и передача в Durable Object ----------

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const key = req.headers.get("X-Key") || url.searchParams.get("k") || "";
    if (!env.APP_KEY || key !== env.APP_KEY) {
      return new Response("forbidden", { status: 403 });
    }
    if (url.pathname === "/wstest") {
      const out = await wsTest(env, url.searchParams.get("login") === "1");
      return new Response(out, { headers: { "content-type": "text/plain; charset=utf-8" } });
    }
    const stub = env.SESSION.get(env.SESSION.idFromName("main"));
    return stub.fetch(req);
  },
};

// ---------- Durable Object: одна живая сессия с MAX ----------

export class MaxSession {
  constructor(state, env) {
    this.env = env;
    this.ws = null;
    this.ready = false;
    this.connecting = null;
    this.seq = 0;
    this.pending = new Map();
    this.timer = null;
    this.lastUse = 0;
    this.failUntil = 0;
    this.lastError = "";
    this.lastRaw = "";
    this.me = null;
    this.users = new Map();
    this.chats = [];
    this.chatBuffers = new Map();
    this.chatInfo = new Map();
    this.chatLastUse = new Map();
    this.chatReadMarks = new Map();
    this.openChatId = null;
    this.lastChatsRefresh = Date.now();
    this.requestQueue = Promise.resolve();
    this.lastRequestAt = 0;
    this.stateVersion = 0;
    this.pushOpcodes = {};
    this.loginRaw = null;
    this.dbg = {};
  }

  nextSeq() {
    this.seq = (this.seq % 60000) + 1;
    return this.seq;
  }

  // --- соединение ---

  async ensure() {
    this.lastUse = Date.now();
    if (this.ready) return;
    if (Date.now() < this.failUntil) throw new Error(this.lastError || "retry later");
    if (!this.connecting) {
      this.connecting = this.connect()
        .catch((e) => {
          this.lastError = String((e && e.message) || e);
          this.failUntil = Date.now() + RETRY_MS;
          this.drop("connect failed");
          throw e;
        })
        .finally(() => {
          this.connecting = null;
        });
    }
    await this.connecting;
  }

  async connect() {
    this.lastRaw = "";
    const resp = await fetch(WS_URL, {
      headers: { Upgrade: "websocket", Origin: "https://web.max.ru", "User-Agent": UA },
    });
    const ws = resp.webSocket;
    if (!ws) {
      let body = "";
      try {
        body = (await resp.text()).replace(/\s+/g, " ").slice(0, 200);
      } catch (e) {}
      throw new Error("websocket upgrade failed, HTTP " + resp.status + (body ? ": " + body : ""));
    }
    ws.accept();
    ws.addEventListener("message", (e) => this.onMessage(e.data));
    ws.addEventListener("close", (e) => this.onClose(ws, "close", e));
    ws.addEventListener("error", (e) => this.onClose(ws, "error", e));
    this.ws = ws;

    await this.request(6, initPayload(this.env));

    const login = await this.request(
      19,
      {
        interactive: true,
        token: this.env.TOKEN,
        chatsCount: 40,
        chatsSync: 0,
        contactsSync: 0,
        presenceSync: 0,
        draftsSync: 0,
      },
      30000
    );

    this.loginRaw = login;
    this.me = (login.profile && login.profile.contact) || null;
    this.users = new Map();
    if (this.me) this.users.set(String(this.me.id), this.me);
    this.addUsers(login.contacts);
    this.addUsers(login.users);
    this.chats = Array.isArray(login.chats) ? login.chats : [];
    this.lastChatsRefresh = Date.now();
    this.stateVersion++;
    this.ready = true;
    this.failUntil = 0;

    if (this.openChatId) {
      const chatId = parseId(this.openChatId);
      if (chatId !== null) {
        await this.loadHistory(chatId, 20, Date.now());
        await this.subscribeChat(chatId);
      }
    }

    this.timer = setInterval(() => this.tick(), PING_MS);
  }

  tick() {
    if (!this.ws) return;
    if (Date.now() - this.lastUse > IDLE_MS) {
      this.drop("idle");
      return;
    }
    try {
      this.ws.send(packFrame(0, this.nextSeq(), 1, { interactive: true }, false));
      if (Date.now() - this.lastChatsRefresh >= CHATS_REFRESH_MS) this.refreshChats();
      this.expireChatSubscriptions();
    } catch (e) {
      this.drop("ping failed");
    }
  }

  onClose(ws, kind, ev) {
    if (ws !== this.ws) return;
    let why = kind;
    if (ev && ev.code !== undefined) why += " code " + ev.code;
    if (ev && ev.reason) why += " reason '" + ev.reason + "'";
    if (ev && ev.message) why += " " + ev.message;
    if (this.lastRaw) why += "; last: " + this.lastRaw;
    this.drop(why);
  }

  drop(reason) {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
    this.ready = false;
    const ws = this.ws;
    this.ws = null;
    if (ws) {
      try {
        ws.close(1000, "bye");
      } catch (e) {}
    }
    const err = new Error("connection lost: " + reason);
    for (const p of this.pending.values()) p.reject(err);
    this.pending.clear();
  }

  onMessage(data) {
    if (typeof data === "string") {
      this.lastRaw = "text " + data.slice(0, 100);
      return;
    }
    const u8 = data instanceof Uint8Array ? data : new Uint8Array(data);
    let f;
    try {
      f = unpackFrame(u8);
    } catch (e) {
      this.lastRaw = "bad frame " + hex(u8, 16);
      return;
    }
    this.lastRaw = "opcode " + f.opcode + " cmd " + f.cmd;

    if (f.cmd === 0) {
      // Счётчик и форма каждого push помогают найти опкод новых сообщений.
      if (!this.pushOpcodes[f.opcode]) this.pushOpcodes[f.opcode] = { count: 0, last: null };
      this.pushOpcodes[f.opcode].count++;
      this.pushOpcodes[f.opcode].last = f.payload || null;

      if (f.opcode === 1 && this.ws) {
        this.ws.send(packFrame(0, this.nextSeq(), 1, { interactive: true }, false));
      } else {
        this.applyPush(f.opcode, f.payload || {});
      }
      return;
    }

    let key = null;
    if (this.pending.has(f.seq)) {
      key = f.seq;
    } else if (f.cmd === 3) {
      // в ошибках seq может не совпасть: ищем по опкоду
      for (const [k, v] of this.pending) {
        if (v.opcode === f.opcode) {
          key = k;
          break;
        }
      }
    }
    if (key === null) return;
    const entry = this.pending.get(key);
    this.pending.delete(key);

    if (f.error) {
      entry.reject(new Error("не разобран ответ opcode " + f.opcode + ": " + f.error));
      return;
    }
    const payload = f.payload || {};
    if (f.cmd === 3 || payload.error) {
      entry.reject(new Error((payload.error || "error") + (payload.message ? ": " + payload.message : "")));
    } else {
      entry.resolve(payload);
    }
  }

  request(opcode, payload, timeout) {
    const ms = timeout || 15000;
    return new Promise((resolve, reject) => {
      const task = () => new Promise((taskResolve, taskReject) => {
        if (!this.ws) {
          reject(new Error("no connection"));
          taskReject(new Error("no connection"));
          return;
        }
        const delay = Math.max(0, REQUEST_MS - (Date.now() - this.lastRequestAt));
        setTimeout(() => {
          if (!this.ws) {
            reject(new Error("no connection"));
            taskReject(new Error("no connection"));
            return;
          }
          const seq = this.nextSeq();
          const timer = setTimeout(() => {
            this.pending.delete(seq);
            const e = new Error("timeout, opcode " + opcode);
            reject(e);
            taskReject(e);
          }, ms);
          this.pending.set(seq, {
            opcode,
            resolve: (v) => {
              clearTimeout(timer);
              resolve(v);
              taskResolve(v);
            },
            reject: (e) => {
              clearTimeout(timer);
              reject(e);
              taskReject(e);
            },
          });
          try {
            this.lastRequestAt = Date.now();
            this.ws.send(packFrame(0, seq, opcode, payload, false));
          } catch (e) {
            this.pending.delete(seq);
            clearTimeout(timer);
            reject(e);
            taskReject(e);
          }
        }, delay);
      });
      this.requestQueue = this.requestQueue.catch(() => {}).then(task);
    });
  }

  // --- данные ---

  addUsers(list) {
    if (!Array.isArray(list)) return;
    for (const u of list) {
      if (u && u.id !== undefined) this.users.set(String(u.id), u);
    }
  }

  bumpState() {
    this.stateVersion++;
  }

  async refreshChats() {
    if (!this.ready || !this.ws) return;
    try {
      const r = await this.request(53, { count: 40, marker: Date.now() });
      this.addUsers(r.contacts);
      this.addUsers(r.users);
      if (Array.isArray(r.chats)) {
        this.chats = r.chats;
        this.bumpState();
      }
      this.dbg.chats53 = "ok";
    } catch (e) {
      this.dbg.chats53 = String((e && e.message) || e);
    }
    this.lastChatsRefresh = Date.now();
  }

  expireChatSubscriptions() {
    const now = Date.now();
    for (const [chatId, lastUse] of this.chatLastUse.entries()) {
      if (now - lastUse >= CHAT_UNSUBSCRIBE_MS) {
        this.chatLastUse.delete(chatId);
        this.request(75, { chatId: BigInt(chatId), subscribe: false }).catch(() => {});
        if (String(chatId) === String(this.openChatId)) this.openChatId = null;
      }
    }
  }

  userName(id) {
    const u = this.users.get(String(id));
    if (!u) return "";
    const n = u.names && u.names[0];
    if (!n) return "";
    return n.name || [n.firstName, n.lastName].filter(Boolean).join(" ");
  }

  chatTitle(c) {
    if (c.title) return c.title;
    if (c.type === "DIALOG" && c.participants) {
      const myId = this.me ? String(this.me.id) : "";
      for (const id of Object.keys(c.participants)) {
        if (id !== myId) {
          const nm = this.userName(id);
          if (nm) return nm;
        }
      }
    }
    return "#" + c.id;
  }

  messageView(m, recipientReadMark) {
    if (!m) return null;
    const time = Number(m.time) || 0;
    const out = {
      i: String(m.id),
      a: m.sender !== undefined && m.sender !== null ? this.userName(m.sender) || String(m.sender) : "",
      t: time,
      x: msgText(m),
    };
    const mine = m.sender !== undefined && m.sender !== null && this.me &&
      String(m.sender) === String(this.me.id);
    if (m.sender !== undefined && m.sender !== null && this.me) out.s = mine ? "1" : "0";
    if (recipientReadMark !== null) {
      out.w = String(recipientReadMark);
      if (mine) out.r = time <= recipientReadMark ? "1" : "0";
    }
    return out;
  }

  recipientReadMark(chatInfo) {
    if (!chatInfo || chatInfo.type !== "DIALOG" || !chatInfo.participants || !this.me) return null;
    const myId = String(this.me.id);
    const otherIds = Object.keys(chatInfo.participants).filter((id) => id !== myId);
    return otherIds.length === 1 ? Number(chatInfo.participants[otherIds[0]]) || 0 : null;
  }

  async subscribeChat(chat) {
    this.openChatId = String(chat);
    this.chatLastUse.set(String(chat), Date.now());
    await this.request(75, { chatId: chat, subscribe: true });
  }

  async loadHistory(chat, n, fromTs, replace = true) {
    const r = await this.request(49, {
      chatId: chat,
      forward: 0,
      backward: n,
      from: fromTs,
      getMessages: true,
    });
    this.addUsers(r.contacts);
    this.addUsers(r.users);
    let chatInfo = r.chat || this.chats.find((c) => String(c.id) === String(chat));
    if (!chatInfo) {
      try {
        const r61 = await this.request(61, { chatId: chat });
        chatInfo = r61.chat || chatInfo;
      } catch (e) {}
    }
    if (chatInfo) this.chatInfo.set(String(chat), chatInfo);
    const readMark = this.recipientReadMark(chatInfo);
    if (readMark !== null) this.chatReadMarks.set(String(chat), readMark);
    const messages = (r.messages || []).map((m) => this.messageView(m, readMark)).filter(Boolean)
      .sort((a, b) => a.t - b.t);
    const key = String(chat);
    if (replace) {
      this.chatBuffers.set(key, messages.slice(-HISTORY_LIMIT));
    } else {
      const existing = this.chatBuffers.get(key) || [];
      const merged = existing.slice();
      for (const m of messages) {
        if (!merged.some((x) => String(x.i) === String(m.i))) merged.push(m);
      }
      merged.sort((a, b) => a.t - b.t);
      this.chatBuffers.set(key, merged.slice(-HISTORY_LIMIT));
    }
    this.bumpState();
    return messages;
  }

  applyPush(opcode, payload) {
    const chatId = payload && payload.chatId !== undefined && payload.chatId !== null
      ? String(payload.chatId)
      : "";
    if (!chatId) return;

    if (opcode === 130) {
      const mark = Number(payload.mark) || 0;
      this.chatReadMarks.set(chatId, mark);
      const chatInfo = this.chatInfo.get(chatId);
      const readMark = this.recipientReadMark(chatInfo);
      const buffer = this.chatBuffers.get(chatId);
      if (buffer) {
        for (const m of buffer) {
          if (m.s === "1") m.r = Number(m.t) <= mark ? "1" : "0";
          m.w = String(readMark === null ? mark : readMark);
        }
      }
      this.bumpState();
      return;
    }

    const deletedIds = opcode === 142
      ? [payload.messageId, payload.id]
      : opcode === 140
        ? (payload.messageIds || payload.ids || [])
        : [];
    if (deletedIds.length) {
      const del = new Set(deletedIds.filter((v) => v !== undefined && v !== null).map(String));
      const buffer = this.chatBuffers.get(chatId);
      if (buffer) this.chatBuffers.set(chatId, buffer.filter((m) => !del.has(String(m.i))));
      const chat = this.chats.find((c) => String(c.id) === chatId);
      if (chat) {
        const remaining = this.chatBuffers.get(chatId);
        if (remaining && remaining.length) chat.lastMessage = remaining[remaining.length - 1].raw || chat.lastMessage;
      }
      this.bumpState();
      return;
    }

    let message = payload.message || payload.msg;
    if (!message && Array.isArray(payload.messages)) message = payload.messages[0];
    if (!message) return;
    const view = this.messageView(message, this.chatReadMarks.get(chatId) || null);
    if (!view) return;
    view.raw = message;
    let buffer = this.chatBuffers.get(chatId) || [];
    const index = buffer.findIndex((m) => String(m.i) === String(view.i));
    if (opcode === 128 && index >= 0) buffer[index] = view;
    else if (index < 0) buffer.push(view);
    buffer.sort((a, b) => a.t - b.t);
    this.chatBuffers.set(chatId, buffer.slice(-HISTORY_LIMIT));

    const chat = this.chats.find((c) => String(c.id) === chatId);
    if (chat) {
      chat.lastMessage = message;
      if (view.s !== "1") chat.newMessages = (Number(chat.newMessages) || 0) + 1;
    }
    this.bumpState();
  }

  // --- HTTP-маршруты ---
  async doRead(url, req) {
    if (req.method !== "POST") return json({ e: "POST required" });
    const chat = parseId(url.searchParams.get("chat"));
    const message = url.searchParams.get("message");
    const clientMark = Number(url.searchParams.get("mark")) || 0;
    const hasMessage = message !== null && message !== "";
    if (chat === null) return json({ e: "chat required" });
    if (!this.me || this.me.id === undefined || this.me.id === null) {
      return json({ e: "current user id unavailable" });
    }

    const dump = (v) => JSON.stringify(v, (k, x) => (typeof x === "bigint" ? x.toString() : x));
    const unreadOf = async () => {
      const cached = (this.chats || []).find((x) => String(x.id) === String(chat));
      if (cached) return Number(cached.newMessages) || 0;
      const res = await this.request(53, { count: 40, marker: Date.now() });
      const c = (res.chats || []).find((x) => String(x.id) === String(chat));
      return c ? Number(c.newMessages) || 0 : 0;
    };

    if (!hasMessage) {
      const r77 = await this.request(77, {
        operation: "read",
        chatId: chat,
        userIds: [this.me.id],
      });
      this.dbg.read = "op77: " + dump(r77);
      const chatInfo = (this.chats || []).find((x) => String(x.id) === String(chat));
      if (chatInfo) chatInfo.newMessages = 0;
      this.chatReadMarks.set(String(chat), Date.now());
      this.bumpState();
      return json({ ok: 1, unread: 0 });
    }

    if (!/^\d+$/.test(message)) return json({ e: "message required" });
    const mark = Math.max(Date.now(), clientMark);
    const knownMark = Number(this.chatReadMarks.get(String(chat))) || 0;
    if (clientMark > 0 && mark <= knownMark) {
      const cached = (this.chats || []).find((x) => String(x.id) === String(chat));
      if (cached) cached.newMessages = 0;
      return json({ ok: 1, mark: String(knownMark), unread: 0 });
    }

    let r;
    try {
      r = await this.request(50, {
        type: "READ_MESSAGE",
        chatId: chat,
        messageId: new U64(message),
        mark,
      });
    } catch (e) {
      const m = String((e && e.message) || e);
      this.dbg.read = "u64: " + m;
      return json({ e: m });
    }

    this.dbg.read = "u64, sent mark " + mark + ", reply: " + dump(r);
    if (!r || r.mark === undefined || r.mark === null) {
      return json({ e: "MAX did not confirm read watermark: " + dump(r) });
    }
    const result = { ok: 1, mark: String(r.mark) };
    result.unread = r.unread !== undefined && r.unread !== null ? Number(r.unread) : await unreadOf();
    this.chatReadMarks.set(String(chat), Number(r.mark) || mark);
    const cached = (this.chats || []).find((x) => String(x.id) === String(chat));
    if (cached) cached.newMessages = result.unread;
    this.bumpState();
    return json(result);
  }

  async fetch(req) {
    const url = new URL(req.url);
    const p = url.pathname;
    if (p === "/ping") return new Response("pong");
    if (p === "/version") return new Response(VERSION);
    try {
      await this.ensure();

      if (p === "/status") {
        return json({ ok: 1, name: this.me ? this.userName(this.me.id) : "", chats: this.chats.length, dbg: this.dbg });
      }

      if (p === "/shape") {
        return json(shapeOf(this.loginRaw, 4));
      }

      if (p === "/chats") {
        let list = this.chats;
        if (Date.now() - this.lastChatsRefresh >= CHATS_REFRESH_MS) await this.refreshChats();
        list = this.chats;
        return json(
          list.map((c) => ({
            i: String(c.id),
            t: this.chatTitle(c),
            k: c.type,
            l: c.lastMessage ? msgText(c.lastMessage) : "",
            n: Number(c.newMessages) || 0,
          }))
        );
      }

      if (p === "/history") {
        const chat = parseId(url.searchParams.get("chat"));
        let n = parseInt(url.searchParams.get("n") || "20", 10);
        if (chat === null) return json({ e: "chat required" });
        if (!(n > 0)) n = 20;
        if (n > 50) n = 50;
        const fromParam = url.searchParams.get("from");
        const key = String(chat);
        this.chatLastUse.set(key, Date.now());
        let msgs;

        if (fromParam !== null) {
          const fromTs = Number(fromParam) || 0;
          msgs = await this.loadHistory(chat, n, fromTs, false);
        } else if (this.chatBuffers.has(key)) {
          msgs = this.chatBuffers.get(key).map((m) => {
            const { raw, ...view } = m;
            return view;
          });
        } else {
          msgs = await this.loadHistory(chat, n, Date.now());
        }

        if (String(this.openChatId) !== key) await this.subscribeChat(chat);
        else await this.request(75, { chatId: chat, subscribe: true }).catch(() => {});
        this.openChatId = key;
        this.chatLastUse.set(key, Date.now());
        return json(msgs);
      }

      if (p === "/send") {
        const chat = parseId(url.searchParams.get("chat"));
        if (chat === null) return json({ e: "chat required" });
        const text = (await req.text()).trim();
        if (!text) return json({ e: "empty text" });
        const body = (cid) => ({ chatId: chat, message: { text, cid, elements: [], attaches: [] }, notify: true });
        let r;
        try {
          r = await this.request(64, body(Date.now()));
        } catch (e1) {
          const m1 = String((e1 && e1.message) || e1);
          // таймаут или обрыв: сообщение могло уйти, второй раз не шлём
          if (/timeout|connection lost|no connection/.test(m1)) return json({ e: m1 });
          // MAX ответил ошибкой: возможно, cid ждут как BigInt (как другие id), пробуем второй вариант
          try {
            r = await this.request(64, body(BigInt(Date.now())));
          } catch (e2) {
            return json({ e: m1 + " | retry: " + String((e2 && e2.message) || e2) });
          }
        }
        return json({ ok: 1, i: r.message ? String(r.message.id) : "" });
      }

      if (p === "/read") {
        return await this.doRead(url, req);
      }

      if (p === "/raw") {
        const op = parseInt(url.searchParams.get("op") || "0", 10);
        let payload = {};
        try {
          payload = JSON.parse(url.searchParams.get("p") || "{}", (k, v) =>
            typeof v === "string" && /^#-?\d+$/.test(v) ? BigInt(v.slice(1)) : v
          );
        } catch (e) {
          return json({ e: "p: плохой JSON" });
        }
        const r = await this.request(op, payload);
        let text;
        if (url.searchParams.get("shape") === "1") {
          text = JSON.stringify(shapeOf(r, 4));
        } else {
          text = JSON.stringify(r, (k, v) =>
            typeof v === "bigint"
              ? v.toString()
              : v instanceof Uint8Array
              ? "bin:" + hex(v, 16)
              : v instanceof Ext
              ? { ext: v.type, hex: hex(v.data, 16) }
              : v
          );
        }
        const max = parseInt(url.searchParams.get("max") || "4000", 10);
        return new Response(text.slice(0, max), { headers: { "content-type": "application/json; charset=utf-8" } });
      }

      return json({ e: "unknown route" });
    } catch (e) {
      return json({ e: String((e && e.message) || e) });
    }
  }
}
