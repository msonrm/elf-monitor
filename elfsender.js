// elfsender.js
// モニタ(Elfcast 05ac:12ad)に、canvas の絵を H.264 の映像として送る部品(WebUSB + WebCodecs)。
// パケットの組み立ては elfproto.js(ElfProto)を使う。
//
//   const s = new ElfSender({ log, onError });
//   await s.open(device);        // navigator.usb の USBDevice
//   const { width, height } = await s.start();   // 握手してエンコーダを用意。この大きさの canvas を描いて渡す
//   s.frame(canvas);             // 1 枚送る(呼ぶ間隔が映像の速さになる)
//   await s.close();
(function (root) {
  'use strict';
  const P = root.ElfProto;
  const VID = 0x05ac, PID = 0x12ad;
  // 送り手(こちら)が決める識別番号。値に意味はなく、モニタは返事でそのまま使う
  const CORR_AUDIO = 0x00007E1F00000010n, CORR_VIDEO = 0x00007E1F00000020n, CORR_TIME = 0x00007E1F00000030n;
  const DEV_AUDIO_CLOCK = 0x00007E1F00010000n, DEV_VIDEO_CLOCK = 0x00007E1F00020000n, TIMEBASE_REF = 0x00007E1F00030000n;
  // 試す順: パネルと同じ 240x296 → 16 の倍数に寄せたもの(モニタが拡大縮小する)
  const SIZES = [[240, 296], [240, 304], [256, 320], [480, 592]];
  const CODECS = ['avc1.640028', 'avc1.4d0028', 'avc1.42e01f', 'avc1.42001f'];
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  class ElfSender {
    constructor({ log = () => {}, onError = () => {}, fps = 30 } = {}) {
      this.log = log; this.onError = onError; this.fps = fps;
      this.dev = null; this.inNum = 1; this.outNum = 1; this.reading = false;
      this.rplyQ = new Map(); this.rplyWait = new Map();
      this.encoder = null; this.avcc = null; this.cfg = null; this.videoRef = 0n; this.fd = null;
      this.running = false; this.firstSent = false; this.needKey = true; this.frameNo = 0; this.inflight = 0;
      this.sendChain = Promise.resolve(); this.t0 = 0;
      this.sent = 0;
    }

    static isMonitor(d) { return d && d.vendorId === VID && d.productId === PID; }
    /** 前に許可したモニタ(なければ null)。ページを開き直しても、許可は残る */
    static async permitted() {
      if (!navigator.usb) return null;
      return (await navigator.usb.getDevices()).find(ElfSender.isMonitor) || null;
    }
    /** モニタを選ぶ画面を出す(ボタンを押したときに呼ぶ) */
    static request() { return navigator.usb.requestDevice({ filters: [{ vendorId: VID, productId: PID }] }); }

    async open(dev) {
      this.dev = dev;
      if (!dev.opened) await dev.open();
      if (!dev.configuration) await dev.selectConfiguration(1);
      await dev.claimInterface(0);
      for (const ep of dev.configuration.interfaces[0].alternate.endpoints) {
        if (ep.type === 'bulk' && ep.direction === 'in') this.inNum = ep.endpointNumber;
        if (ep.type === 'bulk' && ep.direction === 'out') this.outNum = ep.endpointNumber;
      }
      this.reading = true;
      this.readLoop();
    }

    async readLoop() {
      let buf = new Uint8Array(0);
      while (this.reading && this.dev && this.dev.opened) {
        let r;
        try { r = await this.dev.transferIn(this.inNum, 65536); }
        catch (e) { if (this.reading) this.log(`読み取りエラー: ${e.message}`); break; }
        if (r.status === 'stall') { try { await this.dev.clearHalt('in', this.inNum); } catch (e) {} continue; }
        if (!r.data || !r.data.byteLength) continue;
        buf = P.concat([buf, new Uint8Array(r.data.buffer, r.data.byteOffset, r.data.byteLength)]);
        while (buf.length >= 4) {
          const len = new DataView(buf.buffer, buf.byteOffset).getUint32(0, true);
          if (len < 8 || len > 16 << 20) { buf = new Uint8Array(0); break; }
          if (buf.length < len) break;
          this.onPacket(buf.slice(0, len));
          buf = buf.slice(len);
        }
      }
    }

    onPacket(p) {
      if (P.describe(p) !== 'rply') return;
      const c = P.readU64(p, 8).toString();
      if (!this.rplyQ.has(c)) this.rplyQ.set(c, []);
      this.rplyQ.get(c).push(p);
      const w = this.rplyWait.get(c); if (w) { this.rplyWait.delete(c); w(); }
    }

    async send(bytes) {
      const r = await this.dev.transferOut(this.outNum, bytes);
      if (r.status !== 'ok') throw new Error(`送信失敗 (${r.status})`);
    }

    async sync(bytes, label, timeoutMs = 3000) {
      const c = P.readU64(bytes, 20).toString();
      await this.send(bytes);
      const end = performance.now() + timeoutMs;
      while (!(this.rplyQ.get(c) || []).length) {
        const left = end - performance.now();
        if (left <= 0) throw new Error(`${label} への返事が来ません`);
        await Promise.race([new Promise((r) => this.rplyWait.set(c, r)), sleep(left)]);
      }
      const r = this.rplyQ.get(c).shift();
      return r.length === 28 ? P.readU64(r, 20) : null;
    }

    async pickConfig() {
      for (const [w, h] of SIZES) for (const codec of CODECS) {
        const cfg = { codec, width: w, height: h, bitrate: 1_500_000, framerate: this.fps,
                      latencyMode: 'realtime', avc: { format: 'avc' } };
        try { const s = await VideoEncoder.isConfigSupported(cfg); if (s.supported) return cfg; } catch (e) {}
      }
      throw new Error('この端末の Chrome では H.264 のエンコーダが使えません');
    }

    /** エンコーダを用意して、モニタと握手する。送る絵の大きさを返す */
    async start() {
      this.cfg = await this.pickConfig();
      const { width, height } = this.cfg;
      this.encoder = new VideoEncoder({ output: (c, m) => this.onEncoded(c, m), error: (e) => this.fail(e) });
      this.encoder.configure(this.cfg);
      // 1 枚エンコードして avcC(SPS/PPS)を得る
      const blank = new OffscreenCanvas(width, height);
      blank.getContext('2d').fillRect(0, 0, width, height);
      const f0 = new VideoFrame(blank, { timestamp: 0 });
      this.encoder.encode(f0, { keyFrame: true }); f0.close();
      await this.encoder.flush();
      if (!this.avcc) throw new Error('エンコーダから avcC が得られません');

      this.rplyQ.clear(); this.rplyWait.clear();
      await this.send(P.PING);
      await this.sync(P.cwpaPacket(CORR_AUDIO, DEV_AUDIO_CLOCK), 'cwpa');
      await sleep(300);
      this.fd = P.videoFormatDescription(width, height, this.avcc);
      this.videoRef = await this.sync(P.cvrpPacket(CORR_VIDEO, DEV_VIDEO_CLOCK, width, height, this.avcc), 'cvrp');
      await this.send(P.sprpObey(this.videoRef));
      await this.send(P.sprpRender(this.videoRef));
      const clockRef = await this.sync(P.clokPacket(this.videoRef, CORR_VIDEO), 'clok');
      await this.sync(P.timePacket(clockRef, CORR_TIME), 'time');
      await this.send(P.tbasPacket(this.videoRef, TIMEBASE_REF));
      await this.send(P.tjmpPacket(this.videoRef));
      await this.send(P.sratPacket(this.videoRef));
      this.running = true; this.firstSent = false; this.needKey = true; this.frameNo = 0; this.inflight = 0;
      this.t0 = performance.now();
      this.log(`モニタに映し始めました (${this.cfg.codec} ${width}x${height})`);
      return { width, height };
    }

    /** canvas の今の絵を 1 枚送る。送信が詰まっているときは飛ばす */
    frame(canvas, key = false) {
      if (!this.running || !this.encoder || this.encoder.state !== 'configured' || this.encoder.encodeQueueSize >= 3) return;
      const t = performance.now() - this.t0;
      const f = new VideoFrame(canvas, { timestamp: Math.round(t * 1000) });
      const k = key || this.needKey || this.frameNo % this.fps === 0;
      this.encoder.encode(f, { keyFrame: k });
      if (k) this.needKey = false;
      f.close();
      this.frameNo++;
    }

    onEncoded(chunk, meta) {
      if (meta && meta.decoderConfig && meta.decoderConfig.description) {
        const d = meta.decoderConfig.description;
        this.avcc = new Uint8Array(d instanceof ArrayBuffer ? d : d.buffer.slice(d.byteOffset, d.byteOffset + d.byteLength));
      }
      if (!this.running || !this.videoRef) return;
      const key = chunk.type === 'key';
      if (!this.firstSent && !key) return;                                       // 最初はキーフレームから
      if (this.inflight > 6 && !key) { this.needKey = true; return; }           // 送信が追いつかないときは差分を捨てる
      const raw = new Uint8Array(chunk.byteLength); chunk.copyTo(raw);
      const sdat = P.normalizeSample(raw, P.avccLengthSize(this.avcc));
      const ptsNs = BigInt(Math.round(chunk.timestamp)) * 1000n;
      const pkt = P.feedPacket(this.videoRef, sdat, ptsNs, this.cfg.width, this.cfg.height, key,
                               this.firstSent ? null : this.fd, this.fps);
      this.firstSent = true;
      this.inflight++;
      this.sendChain = this.sendChain.then(() => this.send(pkt))
        .then(() => { this.inflight--; this.sent++; })
        .catch((e) => { this.inflight--; if (this.running) this.fail(e); });
    }

    /** いまの絵をキーフレームで送り、送り終わるまで待つ(止める前に最後の絵を残すため) */
    async flushFrame(canvas) {
      this.frame(canvas, true);
      try { await this.encoder.flush(); await this.sendChain; } catch (e) {}
    }

    fail(e) {
      if (!this.running) return;
      this.running = false;
      this.onError(e);
    }

    async close() {
      this.running = false;
      try { if (this.encoder && this.encoder.state !== 'closed') this.encoder.close(); } catch (e) {}
      this.encoder = null; this.avcc = null; this.videoRef = 0n;
      try { await this.sendChain; } catch (e) {}
      this.reading = false;
      if (this.dev) {
        try { await this.dev.releaseInterface(0); } catch (e) {}
        try { await this.dev.close(); } catch (e) {}
      }
      this.dev = null;
    }
  }

  root.ElfSender = ElfSender;
})(typeof window !== 'undefined' ? window : globalThis);
