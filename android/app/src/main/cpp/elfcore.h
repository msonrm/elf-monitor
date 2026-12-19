// elfcore.h
// fake-08(.p8 のゲームを動かすエンジン)の libretro の入口を、アプリから使いやすい形にまとめる。
// どの関数も、同じ 1 本のスレッドから呼ぶこと。
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string>

namespace elfcore {

constexpr int kWidth = 128;
constexpr int kHeight = 128;
constexpr int kSampleRate = 22050;
/** 1 回の run で出てくる音の最大(ステレオのフレーム数)。音は 2 回に 1 回、735 フレームずつ出る */
constexpr int kMaxAudioFrames = 2048;

/** ボタン(PICO-8 の btn() の番号と同じ並び) */
enum Button : uint32_t {
    kLeft = 1 << 0, kRight = 1 << 1, kUp = 1 << 2, kDown = 1 << 3,
    kO = 1 << 4, kX = 1 << 5, kPause = 1 << 6,
};

/** 初めに 1 回。dataDir にはカートの保存データ(cartdata)が置かれる */
void init(const char* dataDir);
/** カートを読み込む(.p8 か .p8.png)。実際に切り替わるのは次の run のとき */
void load(const char* path);
/** 読み込み済みのカートがあるか */
bool loaded();
/** 1/60 秒ぶん進める。buttons は Button の組み合わせ */
void run(uint32_t buttons);
/** いまの絵(128x128、0xAARRGGBB) */
const uint32_t* frame();
/** 直前の run で出た音を out(ステレオ 16 ビット、kMaxAudioFrames*2 個ぶん)に写し、フレーム数を返す */
int audio(int16_t* out);
/** ゲームが決めた速さ(30 か 60) */
int targetFps();
/**
 * カートが終わった(エラーか、ゲームのメニューから抜けた)ら 1 回だけ true を返し、message にエラーの文を入れる
 * (エラーでなければ空)。そのあとは、次に load するまで run は何もしない
 */
bool takeExit(std::string* message);
/** カートの名前の行(コードの先頭のコメント 2 行まで、改行区切り)。読めなければ空 */
std::string cartHeader(const char* path);

}  // namespace elfcore
