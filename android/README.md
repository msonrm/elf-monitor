# Android アプリ（Elf Monitor）

モニタ（Elfcast）を、Android から好きなものを映せる小さなサブモニターにするアプリです。
1 秒ごとに絵を描き、H.264 のキーフレーム 1 枚にして送ります。映せるもの:

| 表示 | 内容 |
|---|---|
| デジタル時計 | 日付・時:分・秒 |
| アナログ時計 | 秒針つき。日付は文字盤の下 |
| 画像 | 選んだ 1 枚を、全体が入るように縮めて映す。アプリの「画像を選ぶ」（写真選択ツール）か、写真アプリなどの「共有」→「モニタに映す」で設定 |
| 3分タイマー | 切り替えてから 5 秒後に開始。終わるとスマホが振動する |
| ポモドーロ | 25 分集中＋5 分休憩を 4 回。数字は出さず、輪（1 周 30 分）と 4 サイクルの丸で進み具合を見せる。切り替わりでスマホが振動する |

タイマーは、別の表示に移ると最初に戻ります（音量ボタンで通り過ぎるだけなら始まりません）。

- スマホの画面を消しても、アプリを閉じても動き続けます
- **モニタの電源を入れると、自動で映し始めます**（スマホの画面は消えたまま）
- **音量ボタンで表示を切り替えられます**（＋で次、−で前。スマホの画面が消えていても使えます）。通知の「前へ」「次へ」でも切り替えられます
- 音楽を再生しているあいだは、音量ボタンはふつうに音楽の音量を変えます
- モニタのスイッチが Mirror のときは、アプリの「左右反転」で正しい向きに戻せます

## 使い方
1. APK を入れる（下の「ビルド」）
2. アプリを開き、「電池の最適化を外す」を押して許可する（画面が消えているときに自動で始めるため）
3. モニタを USB-C でつなぐ（「Elf Monitor を開きますか」と聞かれたら「常に」を選ぶ）。自動で映り始めます
4. 止めるときは、通知かアプリの「止める」。モニタには最後の絵が残ります

## 電池について（Pixel 10 での実測、画面オフ）
| 状態 | 放電電流 |
|---|---|
| モニタなし | 約 270mA |
| モニタをつないで、表示は止めている | 約 390mA |
| 表示を動かしている | 約 410mA |

測定中は Wi‑Fi 経由の adb が動いていたため、どれも実際より大きめに出ています（差は参考になります）。
電気を多く使っているのはモニタへの給電（約 120mA）で、表示を動かす分（約 20mA）は小さめです。

## 構成
| 場所 | 役割 |
|---|---|
| `proto/` | パケットの組み立てと握手の手順（純粋な Kotlin。Web 版 `elfproto.js` を移したもの） |
| `app/` | Android アプリ。USB（`UsbLink`）、H.264 エンコード（`FrameEncoder`）、表示（`Faces`, `TimerFaces`, `ImageFace`）、送信と切り替え（`DisplayService`）、接続時の自動開始（`UsbAttachActivity`）、共有の受け取り（`ShareActivity`） |
| `tools/make_golden.js` | Web 版 `elfproto.js` から正解データを作る。`proto` のテストが同じバイト列になるかを比べる |

## ビルド
GitHub Actions（`.github/workflows/android.yml`）がテストと APK のビルドをします。APK は Actions の成果物 `elf-monitor-apk` です。

`proto` だけなら、Android SDK がなくても手元でテストできます。

表示の見た目は、端末の画面を操作せずに確かめられます（デバッグ版のみ）。

```sh
adb shell am start -S -n io.github.msonrm.elfmonitor/elf.monitor.MainActivity --ez elf.render true
adb exec-out run-as io.github.msonrm.elfmonitor cat files/render/pomo_10m.png > pomo_10m.png
```

```sh
cd android
./gradlew :proto:test
# 正解データを作り直すとき（elfproto.js を変えたとき）
node tools/make_golden.js > proto/src/test/resources/golden.txt
```
