// elfproto.js
// モニタ(Elfcast 05ac:12ad)と iPhone/iPad のあいだの USB 画面転送プロトコルの
// パケットを組み立てる部品。送り手(iPhone 側)として映像を送るために使う。
// Python 版 elf_proto.py と同じ出力になる(テストでバイト単位に照合済み)。
//
//   要素 = 長さ(4, ヘッダ 8 バイト込み・LE) + 4 文字タグ(逆順) + 中身
//   数値はすべてリトルエンディアン。64 ビット値は BigInt で扱う。
(function (root) {
  'use strict';

  const enc = new TextEncoder();

  function concat(parts) {
    let n = 0;
    for (const p of parts) n += p.length;
    const out = new Uint8Array(n);
    let o = 0;
    for (const p of parts) { out.set(p, o); o += p.length; }
    return out;
  }

  // 読める 4 文字を線上の並び(逆順)にする
  function magic(s) {
    return Uint8Array.from([s.charCodeAt(3), s.charCodeAt(2), s.charCodeAt(1), s.charCodeAt(0)]);
  }

  function u32(v) { const b = new Uint8Array(4); new DataView(b.buffer).setUint32(0, v, true); return b; }
  function u16(v) { const b = new Uint8Array(2); new DataView(b.buffer).setUint16(0, v, true); return b; }
  function u64(v) { const b = new Uint8Array(8); new DataView(b.buffer).setBigUint64(0, BigInt(v), true); return b; }
  function i64(v) { const b = new Uint8Array(8); new DataView(b.buffer).setBigInt64(0, BigInt(v), true); return b; }
  function f32(v) { const b = new Uint8Array(4); new DataView(b.buffer).setFloat32(0, v, true); return b; }
  function f64(v) { const b = new Uint8Array(8); new DataView(b.buffer).setFloat64(0, v, true); return b; }

  function element(tag, payload) {
    return concat([u32(8 + payload.length), magic(tag), payload]);
  }

  // 辞書の値の型
  class Num { constructor(raw) { this.raw = raw; } }
  const num = {
    u32: (v) => new Num(concat([Uint8Array.of(3), u32(v)])),
    u64: (v) => new Num(concat([Uint8Array.of(4), u64(v)])),
    f64: (v) => new Num(concat([Uint8Array.of(6), f64(v)])),
  };
  class Raw { constructor(data) { this.data = data; } }

  function serializeKey(k) {
    return typeof k === 'number' ? element('idxk', u16(k)) : element('strk', enc.encode(k));
  }

  function serializeValue(v) {
    if (typeof v === 'boolean') return element('bulv', Uint8Array.of(v ? 1 : 0));
    if (v instanceof Num) return element('nmbv', v.raw);
    if (typeof v === 'string') return element('strv', enc.encode(v));
    if (v instanceof Uint8Array) return element('datv', v);
    if (v instanceof Raw) return v.data;
    if (Array.isArray(v)) return serializeDict(v);
    throw new TypeError('辞書に入れられない型: ' + v);
  }

  // entries: [[キー, 値], ...]  キーは文字列か番号
  function serializeDict(entries, tag = 'dict') {
    return element(tag, concat(entries.map(([k, v]) =>
      element('keyv', concat([serializeKey(k), serializeValue(v)])))));
  }

  // --- CMTime --------------------------------------------------------------
  const NS = 1000000000;
  function cmtime(value, scale = NS, flags = 1, epoch = 0) {
    return concat([i64(value), u32(scale), u32(flags), i64(epoch)]);
  }
  const CMTIME_INVALID = cmtime(0, 0, 0, 0);
  function cmtimeDict(value, scale) {
    return [['flags', num.u32(1)], ['value', num.u64(value)],
            ['timescale', num.u32(scale)], ['epoch', num.u64(0)]];
  }

  // --- 映像の FormatDescription -------------------------------------------
  function videoFormatDescription(width, height, avcc) {
    const extensions = [
      [80, 'ITU_R_709_2'],   // 色の原色
      [75, 'IEC_sRGB'],      // 伝達関数
      [49, [[105, avcc]]],   // SampleDescriptionExtensionAtoms: avcC
      [52, 'H.264'],
      [71, 'ITU_R_709_2'],   // YCbCr 行列
      [84, true],
    ];
    return element('fdsc', concat([
      element('mdia', magic('vide')),
      element('vdim', concat([u32(width), u32(height)])),
      element('codc', magic('avc1')),
      serializeDict(extensions, 'extn'),
    ]));
  }

  // --- パケット ------------------------------------------------------------
  const EMPTY_CF_TYPE = 1n;

  function syncPacket(subtype, clockRef, corr, payload = new Uint8Array(0)) {
    return concat([u32(28 + payload.length), magic('sync'), u64(clockRef), magic(subtype),
                   u64(corr), payload]);
  }
  function asynPacket(subtype, header, payload = new Uint8Array(0)) {
    return concat([u32(20 + payload.length), magic('asyn'), u64(header), magic(subtype), payload]);
  }

  // iPad がモニタの ping に返したもの
  const PING = Uint8Array.from([0x10, 0, 0, 0, 0x67, 0x6e, 0x69, 0x70, 1, 0, 0, 0, 1, 0, 0, 0]);

  const cwpaPacket = (corr, deviceClockRef) =>
    syncPacket('cwpa', EMPTY_CF_TYPE, corr, u64(deviceClockRef));

  function cvrpPacket(corr, deviceClockRef, width, height, avcc) {
    const d = serializeDict([
      ['PreparedQueueHighWaterLevel', cmtimeDict(5, 30)],
      ['PreparedQueueLowWaterLevel', cmtimeDict(3, 30)],
      ['FormatDescription', new Raw(videoFormatDescription(width, height, avcc))],
    ]);
    return syncPacket('cvrp', EMPTY_CF_TYPE, corr, concat([u64(deviceClockRef), d]));
  }
  const clokPacket = (clockRef, corr) => syncPacket('clok', clockRef, corr);
  const timePacket = (clockRef, corr) => syncPacket('time', clockRef, corr);

  // 記録の iPad が cvrp の直後に送っていたもの
  const sprpObey = (ref) => asynPacket('sprp', ref, serializeDict([['ObeyEmptyMediaMarkers', true]]).subarray(8));
  const sprpRender = (ref) => asynPacket('sprp', ref, serializeDict([['RenderEmptyMedia', false]]).subarray(8));
  const tbasPacket = (ref, timebaseRef) => asynPacket('tbas', ref, u64(timebaseRef));
  const hex = (s) => Uint8Array.from(s.match(/../g).map((x) => parseInt(x, 16)));
  const TJMP_PAYLOAD = hex(
    '0000000000000000000000000000000001000000010000000000000000000000' +
    '000000000000000001000000010000000000000000000000');
  const tjmpPacket = (ref) => asynPacket('tjmp', ref, TJMP_PAYLOAD);
  const sratPacket = (ref) => asynPacket('srat', ref, concat([f32(1), f32(1), cmtime(0)]));

  // 映像 1 フレーム。sdat は長さ 4 バイト付き NAL の並び(AVCC 形式)
  function feedPacket(videoRef, sdat, ptsNs, width, height, keyframe, formatDescription, fps) {
    const sizeDict = [[46, num.f64(width)], [47, num.f64(height)],
                      [45, num.f64(0)], [44, num.f64(0)]];
    const attachments = [
      [28, [[46, num.f64(width)], [47, num.f64(width)]]],
      [29, num.u32(0)],
      [26, sizeDict],
      [27, sizeDict],
    ];
    const sampleAttachments = keyframe ? [[4, false]] : [[0, true], [4, true]];
    const pts = cmtime(ptsNs);
    const body = concat([
      element('opts', pts),
      element('stia', concat([cmtime(1, fps), pts, CMTIME_INVALID])),
      element('sdat', sdat),
      element('nsmp', u32(1)),
      element('ssiz', u32(sdat.length)),
      formatDescription || new Uint8Array(0),
      serializeDict(attachments, 'satt'),
      element('sary', serializeDict(sampleAttachments)),
    ]);
    return asynPacket('feed', videoRef, element('sbuf', body));
  }

  // --- 受信パケットの読み取り ---------------------------------------------
  function fourcc(b, off) {
    return String.fromCharCode(b[off + 3], b[off + 2], b[off + 1], b[off]);
  }
  function describe(b) {
    if (b.length < 8) return '?';
    const k = fourcc(b, 4);
    return (k === 'sync' || k === 'asyn') && b.length >= 20 ? k + '/' + fourcc(b, 16) : k;
  }
  function readU64(b, off) {
    return new DataView(b.buffer, b.byteOffset, b.byteLength).getBigUint64(off, true);
  }

  // hpd1 から DisplaySize を読む(見つからなければ null)
  function parseDisplaySize(b) {
    const find = (key) => {
      const k = enc.encode(key);
      for (let i = 0; i + k.length < b.length; i++) {
        let ok = true;
        for (let j = 0; j < k.length; j++) if (b[i + j] !== k[j]) { ok = false; break; }
        if (ok && fourcc(b, i + k.length + 4) === 'nmbv' && b[i + k.length + 8] === 6) {
          return new DataView(b.buffer, b.byteOffset).getFloat64(i + k.length + 9, true);
        }
      }
      return null;
    };
    const w = find('Width'), h = find('Height');
    return w && h ? { width: w, height: h } : null;
  }

  // --- H.264 (WebCodecs の avc 形式) --------------------------------------
  // avcC の長さフィールドの大きさ
  const avccLengthSize = (avcc) => (avcc[4] & 3) + 1;

  // 長さ付き NAL の並びを、4 バイト長さの並びに直す。SEI/SPS/PPS/AUD は落とす
  function normalizeSample(data, lengthSize) {
    const out = [];
    let pos = 0;
    while (pos + lengthSize <= data.length) {
      let n = 0;
      for (let i = 0; i < lengthSize; i++) n = n * 256 + data[pos + i];
      pos += lengthSize;
      const nal = data.subarray(pos, pos + n);
      pos += n;
      const t = nal[0] & 0x1f;
      if (t === 6 || t === 7 || t === 8 || t === 9) continue;
      const len = new Uint8Array(4);
      new DataView(len.buffer).setUint32(0, nal.length, false);
      out.push(len, nal);
    }
    return concat(out);
  }

  const api = {
    concat, magic, element, num, Raw, serializeDict, cmtime, NS,
    videoFormatDescription, syncPacket, asynPacket, PING, cwpaPacket, cvrpPacket,
    clokPacket, timePacket, sprpObey, sprpRender, tbasPacket, tjmpPacket, sratPacket,
    feedPacket, describe, readU64, parseDisplaySize, avccLengthSize, normalizeSample,
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.ElfProto = api;
})(typeof self !== 'undefined' ? self : this);
