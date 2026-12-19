# fake-08(.p8 のゲームを動かすエンジン)と、アプリから呼ぶための elfcore をビルドする。
# Android では JNI の共有ライブラリ libelfcore.so。手元の Linux では試験用の coretest。
cmake_minimum_required(VERSION 3.22)
project(elfcore C CXX)

set(F8 ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/fake-08)

# platform/libretro/Makefile.common と同じ顔ぶれ(lparser.c・lpico8lib.c・picoluaapi.cpp は直したもの。fake08_patch.cmake)
set(Z8 ${F8}/libs/z8lua)
include(${CMAKE_CURRENT_SOURCE_DIR}/fake08_patch.cmake)
set(Z8_PARSER ${CMAKE_CURRENT_BINARY_DIR}/patched/lparser.c)
z8lua_patched_parser(${Z8}/lparser.c ${Z8_PARSER})
set(Z8_PICO8LIB ${CMAKE_CURRENT_BINARY_DIR}/patched/lpico8lib.c)
z8lua_patched_pico8lib(${Z8}/lpico8lib.c ${Z8_PICO8LIB})
set(F8_API ${CMAKE_CURRENT_BINARY_DIR}/patched/picoluaapi.cpp)
fake08_patched_api(${F8}/source/picoluaapi.cpp ${F8_API})
set(F8_C
    ${Z8}/eris.c ${Z8}/lapi.c ${Z8}/lauxlib.c ${Z8}/lbaselib.c ${Z8}/lbitlib.c ${Z8}/lcode.c
    ${Z8}/lcorolib.c ${Z8}/lctype.c ${Z8}/ldblib.c ${Z8}/ldebug.c ${Z8}/ldo.c ${Z8}/ldump.c
    ${Z8}/lfunc.c ${Z8}/lgc.c ${Z8}/linit.c ${Z8}/liolib.c ${Z8}/llex.c ${Z8}/lmem.c
    ${Z8}/loadlib.c ${Z8}/lobject.c ${Z8}/lopcodes.c ${Z8}/loslib.c ${Z8_PARSER}
    ${Z8_PICO8LIB} ${Z8}/lstate.c ${Z8}/lstring.c ${Z8}/lstrlib.c ${Z8}/ltable.c
    ${Z8}/ltablib.c ${Z8}/ltests.c ${Z8}/ltm.c ${Z8}/lundump.c ${Z8}/lvm.c ${Z8}/lzio.c
    ${F8}/libs/simpleini/ConvertUTF.c
    ${F8}/libs/miniz/miniz.c)
set(F8_CXX
    ${F8}/platform/libretro/libretro.cpp ${F8}/platform/libretro/libretrohost.cpp
    ${F8}/libs/lodepng/lodepng.cpp
    ${F8}/source/Audio.cpp ${F8}/source/Input.cpp ${F8}/source/cart.cpp
    ${F8}/source/emojiconversion.cpp ${F8}/source/filehelpers.cpp ${F8}/source/filter.cpp
    ${F8}/source/fontdata.cpp ${F8}/source/graphics.cpp ${F8}/source/hostCommonFunctions.cpp
    ${F8}/source/logger.cpp ${F8}/source/mathhelpers.cpp ${F8}/source/nibblehelpers.cpp
    ${F8_API} ${F8}/source/printHelper.cpp
    ${F8}/source/stringToDataHelpers.cpp ${F8}/source/synth.cpp ${F8}/source/vm.cpp)

# fake-08 の Android.mk と同じく、.c も C++ としてコンパイルする(z8lua は C++ 前提)
set_source_files_properties(${F8_C} PROPERTIES LANGUAGE CXX)
add_library(fake08 STATIC ${F8_C} ${F8_CXX})
target_include_directories(fake08 PUBLIC
    ${F8}/source ${Z8} ${F8}/libs/lodepng ${F8}/libs/miniz ${F8}/libs/simpleini ${F8}/platform/libretro)
target_compile_definitions(fake08 PUBLIC __LIBRETRO__)
target_compile_options(fake08 PRIVATE -w -std=c++17 -fexceptions)
set_target_properties(fake08 PROPERTIES POSITION_INDEPENDENT_CODE ON)

if(ANDROID)
    add_library(elfcore SHARED elfcore.cpp elfcore_jni.cpp)
    target_link_libraries(elfcore fake08 log)
    target_compile_options(elfcore PRIVATE -std=c++17 -Wall)
else()
    add_library(elfcore STATIC elfcore.cpp)
    target_link_libraries(elfcore PUBLIC fake08)
    target_compile_options(elfcore PRIVATE -std=c++17 -Wall)
    add_executable(coretest coretest.cpp)
    target_link_libraries(coretest elfcore)
    target_compile_options(coretest PRIVATE -std=c++17)
endif()
