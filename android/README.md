# Android アプリ（Elf Monitor）

モニタ（Elfcast）を、Android から好きなものを映せる小さなサブモニターにするアプリです。
いまは **時計** を映せます。1 秒ごとに絵を描き、H.264 のキーフレーム 1 枚にして送ります。
画面を消しても、アプリを閉じても動き続けます（通知の「止める」で止まります）。

## 使い方
1. APK を入れる（下の「ビルド」）
2. モニタを USB-C でつなぐ。「Elf Monitor を開きますか」と聞かれたら開く（USB の許可も付きます）
3. 「時計を映す」を押す

## 構成
| 場所 | 役割 |
|---|---|
| `proto/` | パケットの組み立てと握手の手順（純粋な Kotlin。Web 版 `elfproto.js` を移したもの） |
| `app/` | Android アプリ。USB（`UsbLink`）、H.264 エンコード（`FrameEncoder`）、時計（`ClockFace`, `ClockService`） |
| `tools/make_golden.js` | Web 版 `elfproto.js` から正解データを作る。`proto` のテストが同じバイト列になるかを比べる |

## ビルド
GitHub Actions（`.github/workflows/android.yml`）がテストと APK のビルドをします。APK は Actions の成果物 `elf-monitor-apk` です。

`proto` だけなら、Android SDK がなくても手元でテストできます。

```sh
cd android
./gradlew :proto:test
# 正解データを作り直すとき（elfproto.js を変えたとき）
node tools/make_golden.js > proto/src/test/resources/golden.txt
```
