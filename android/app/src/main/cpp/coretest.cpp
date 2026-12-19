// coretest.cpp
// 手元(Linux)での試験: カートを読み込み、決まった数だけ進めて、最後の絵を PPM に書き出す。
//   coretest <カート> <出力.ppm> [フレーム数] [ボタンを押すフレーム:ボタン[:押す長さ] ...]
#include <stdio.h>
#include <sys/stat.h>
#include <stdlib.h>
#include <string.h>
#include <string>
#include <vector>
#include "elfcore.h"

int main(int argc, char** argv) {
    if (argc < 3) { fprintf(stderr, "usage: coretest cart out.ppm [frames] [frame:buttons[:length] ...]\n"); return 2; }
    int frames = argc > 3 ? atoi(argv[3]) : 120;
    struct Press { int frame; unsigned buttons; int length; };
    std::vector<Press> presses;   // フレーム:ボタン[:押している長さ(既定 6)]
    for (int i = 4; i < argc; i++) {
        int f, len = 6; unsigned b;
        if (sscanf(argv[i], "%d:%u:%d", &f, &b, &len) >= 2) presses.push_back({f, b, len});
    }
    printf("header=[%s]\n", elfcore::cartHeader(argv[1]).c_str());
    mkdir("coredata", 0777);   // カートの保存データ(cartdata)は、いまのフォルダの coredata に
    elfcore::init("coredata");
    elfcore::load(argv[1]);
    static int16_t audio[elfcore::kMaxAudioFrames * 2];
    long audioTotal = 0; int peak = 0;
    for (int f = 0; f < frames; f++) {
        unsigned b = 0;
        for (auto& p : presses) if (f >= p.frame && f < p.frame + p.length) b |= p.buttons;
        elfcore::run(b);
        std::string msg;
        if (elfcore::takeExit(&msg)) printf("exit at frame %d: [%s]\n", f, msg.c_str());
        int n = elfcore::audio(audio);
        audioTotal += n;
        for (int i = 0; i < n * 2; i++) peak = abs(audio[i]) > peak ? abs(audio[i]) : peak;
    }
    printf("fps=%d audio_frames=%ld peak=%d\n", elfcore::targetFps(), audioTotal, peak);
    FILE* fp = fopen(argv[2], "wb");
    fprintf(fp, "P6\n%d %d\n255\n", elfcore::kWidth, elfcore::kHeight);
    const uint32_t* px = elfcore::frame();
    for (int i = 0; i < elfcore::kWidth * elfcore::kHeight; i++) {
        unsigned char rgb[3] = {(unsigned char)(px[i] >> 16), (unsigned char)(px[i] >> 8), (unsigned char)px[i]};
        fwrite(rgb, 1, 3, fp);
    }
    fclose(fp);
    return 0;
}
