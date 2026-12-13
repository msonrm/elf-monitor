// make_golden.js
// Web 版 elfproto.js で、決まった入力からパケットを作り、正解データとして書き出す。
// Kotlin 版(ElfProto.kt)のテストが、同じ入力から同じバイト列ができるかを比べる。
//
//   node android/tools/make_golden.js > android/proto/src/test/resources/golden.txt
'use strict';
const P = require('../../elfproto.js');

const hex = (b) => Buffer.from(b).toString('hex');
const fromHex = (s) => Uint8Array.from(Buffer.from(s, 'hex'));

// テスト用の入力(実在の映像ではない、形だけのデータ)
const AVCC = fromHex('01640028ffe1000a676400281234567890ab01000468ee3c80');
const SDAT = fromHex('0000000965888400aabbccddee');
const REF = 0x00007e1f00020000n;
const BIG = 0xffff000012345678n;   // 上位ビットが立った 64 ビット値

const out = [];
const put = (name, b) => out.push(`${name} ${hex(b)}`);

put('ping', P.PING);
put('cwpa', P.cwpaPacket(0x00007e1f00000010n, 0x00007e1f00010000n));
put('cvrp', P.cvrpPacket(0x00007e1f00000020n, 0x00007e1f00020000n, 240, 296, AVCC));
put('clok', P.clokPacket(BIG, 0x00007e1f00000020n));
put('time', P.timePacket(BIG, 0x00007e1f00000030n));
put('sprp_obey', P.sprpObey(BIG));
put('sprp_render', P.sprpRender(BIG));
put('tbas', P.tbasPacket(BIG, 0x00007e1f00030000n));
put('tjmp', P.tjmpPacket(BIG));
put('srat', P.sratPacket(BIG));
const fd = P.videoFormatDescription(240, 296, AVCC);
put('fdsc', fd);
put('feed_key', P.feedPacket(REF, SDAT, 1234567890n, 240, 296, true, fd, 30));
put('feed_delta', P.feedPacket(REF, SDAT, 1267901223n, 240, 296, false, null, 30));
put('feed_still', P.feedPacket(BIG, SDAT, 0n, 240, 304, true, P.videoFormatDescription(240, 304, AVCC), 1));
// 長さ 4 バイトの並び: SEI(6) + IDR(5) + AUD(9) → IDR だけ残る
put('normalize4', P.normalizeSample(fromHex('00000003060102' + '0000000465888400' + '000000020910'), 4));
// 長さ 2 バイトの並び
put('normalize2', P.normalizeSample(fromHex('0002' + '0910' + '0003' + '418800'), 2));
// hpd1 の形を模したもの(DisplaySize に Width / Height)
const hpd1 = P.asynPacket('hpd1', 1n, P.serializeDict([
  ['Valeria', true],
  ['DisplaySize', [['Width', P.num.f64(1920)], ['Height', P.num.f64(1080)]]],
]).subarray(8));
put('hpd1', hpd1);
const d = P.parseDisplaySize(hpd1);
out.push(`hpd1_size ${d.width}x${d.height}`);
out.push(`describe_feed ${P.describe(P.feedPacket(REF, SDAT, 0n, 240, 296, true, null, 30))}`);

process.stdout.write(out.join('\n') + '\n');
