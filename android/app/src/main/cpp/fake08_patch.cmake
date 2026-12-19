# fake-08 のソースのうち、直して使うものを、ビルド用のフォルダに作る。
# サブモジュールは書き換えず、決まった箇所を置き換えて使う(見つからなければ止める)。
#
# 1. z8lua(PICO-8 向けの Lua)の lparser.c: 1 行で書く if / while(「if(c) 文」)を入れ子にすると、内側が行の終わりを先に使ってしまい、
# 外側が次の行まで飲み込む。例:
#     if(climbing) if(btnp(4)) dy=1
#     move()          <- climbing でないと、ここまで飛ばされる
# PICO-8 では、行の終わりで同じ行のものが全部終わる。そこで、同じ行で外側の 1 行 if / while が開いているあいだは、
# 内側は行の終わりを残して外側に渡す。
#
# 2. picoluaapi.cpp: peek(addr, n) の n と poke(addr, ...) の値の数を 8192 までに絞っている。BBS には、それより長く読むカートがある
#    (Into Ruins は 1 本目が上のメモリに残したデータを、2 本目が 10019 バイトまとめて読む)。PICO-8 0.2.5 からの上限 32767 にする。
# 3. z8lua の lpico8lib.c: chr(...) も 8192 文字までに絞っている。32767 までにする
#    (z8lua の新しい版では直っているが、fake-08 はまだ古い版を使っている)。

function(z8_replace content_var old new)
    string(FIND "${${content_var}}" "${old}" at)
    if(at EQUAL -1)
        message(FATAL_ERROR "z8lua の lparser.c に、直す箇所が見つかりません:\n${old}")
    endif()
    string(REPLACE "${old}" "${new}" out "${${content_var}}")
    set(${content_var} "${out}" PARENT_SCOPE)
endfunction()

function(z8lua_patched_parser src dst)
    file(READ "${src}" LP)
    # 開いている 1 行 if / while の行(0 = ない)
    z8_replace(LP [=[static void whilestat (LexState *ls, int line) {]=] [=[/* elf-monitor: the line of the enclosing short IF/WHILE (0 = none) */
static int z8_shortline = 0;

static void whilestat (LexState *ls, int line) {]=])
    # then の部分
    z8_replace(LP [=[  statlist(ls);  /* `then' part */]=] [=[  { int z8_saved = z8_shortline; if (short_if) z8_shortline = line;
    statlist(ls);  /* `then' part */
    z8_shortline = z8_saved; }]=])
    # else の部分
    z8_replace(LP [=[    block(ls);  /* `else' part */]=] [=[    { int z8_saved = z8_shortline; if (short_if) z8_shortline = line;
    block(ls);  /* `else' part */
    z8_shortline = z8_saved; }]=])
    # if の行の終わり: 同じ行の外側が開いていれば残す
    z8_replace(LP [=[    if (ls->t.token == TK_EOL || ls->t.token == TK_EOS)
      luaX_next(ls);  /* eat EOL or EOS */
    else if (block_follow(ls, 1))
      ls->emiteol = 0;  /* close the short IF */]=] [=[    if (ls->t.token == TK_EOL && z8_shortline == line)
      ;  /* leave the EOL to the enclosing short IF/WHILE on the same line */
    else if (ls->t.token == TK_EOL || ls->t.token == TK_EOS)
      luaX_next(ls);  /* eat EOL or EOS */
    else if (block_follow(ls, 1))
      ls->emiteol = 0;  /* close the short IF */]=])
    # while の中身と、行の終わり
    z8_replace(LP [=[    checknext(ls, TK_DO);
  block(ls);
  luaK_jumpto(fs, whileinit);]=] [=[    checknext(ls, TK_DO);
  { int z8_saved = z8_shortline; if (short_while) z8_shortline = line;
  block(ls);
  z8_shortline = z8_saved; }
  luaK_jumpto(fs, whileinit);]=])
    z8_replace(LP [=[  else if (ls->t.token == TK_EOL || ls->t.token == TK_EOS)
    luaX_next(ls);  /* eat EOL or EOS */
  else if (block_follow(ls, 1))
    ls->emiteol = 0;  /* close the short WHILE */]=] [=[  else if (ls->t.token == TK_EOL && z8_shortline == line)
    ;  /* leave the EOL to the enclosing short IF/WHILE on the same line */
  else if (ls->t.token == TK_EOL || ls->t.token == TK_EOS)
    luaX_next(ls);  /* eat EOL or EOS */
  else if (block_follow(ls, 1))
    ls->emiteol = 0;  /* close the short WHILE */]=])
    # 読み込みのたびに戻す(エラーで途中から抜けたときのため)
    z8_replace(LP [=[  luaX_setinput(L, &lexstate, z, funcstate.f->source, firstchar);
  mainfunc(&lexstate, &funcstate);]=] [=[  luaX_setinput(L, &lexstate, z, funcstate.f->source, firstchar);
  z8_shortline = 0;
  mainfunc(&lexstate, &funcstate);]=])
    file(WRITE "${dst}" "${LP}")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${src}" "${CMAKE_CURRENT_FUNCTION_LIST_FILE}")
endfunction()

function(fake08_patched_api src dst)
    file(READ "${src}" API)
    z8_replace(API [=[numToReturn = tmpNumToReturn > 8192 ? 8192 : tmpNumToReturn;]=]
                   [=[numToReturn = tmpNumToReturn > 32767 ? 32767 : tmpNumToReturn;  /* elf-monitor: PICO-8 0.2.5+ allows 32767 (was 8192) */]=])
    z8_replace(API [=[        if (effectiveNumArgs > 8192) {
            effectiveNumArgs = 8192;]=] [=[        if (effectiveNumArgs > 32767) {  /* elf-monitor: PICO-8 0.2.5+ allows 32767 (was 8192) */
            effectiveNumArgs = 32767;]=])
    file(WRITE "${dst}" "${API}")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${src}" "${CMAKE_CURRENT_FUNCTION_LIST_FILE}")
endfunction()

function(z8lua_patched_pico8lib src dst)
    file(READ "${src}" LIB)
    z8_replace(LIB [=[    char s[8192];
    size_t numargs = lua_gettop(l);
    if (numargs > sizeof(s)) numargs = sizeof(s);
    for (size_t i = 0; i < numargs; i++) {
        s[i] = (char)(uint8_t)lua_tonumber(l, i + 1);
    }
    lua_pushlstring(l, s, numargs);]=] [=[    /* elf-monitor: PICO-8 0.2.5+ allows 32767 (was 8192), as in newer z8lua */
    size_t numargs = lua_gettop(l);
    if (numargs > 32767) numargs = 32767;
    char *s = (char *)malloc(numargs > 0 ? numargs : 1);
    for (size_t i = 0; i < numargs; i++) {
        s[i] = (char)(uint8_t)lua_tonumber(l, i + 1);
    }
    lua_pushlstring(l, s, numargs);
    free(s);]=])
    file(WRITE "${dst}" "#include <stdlib.h>\n${LIB}")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${src}" "${CMAKE_CURRENT_FUNCTION_LIST_FILE}")
endfunction()
