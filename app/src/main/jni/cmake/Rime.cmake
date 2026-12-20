# SPDX-FileCopyrightText: 2015 - 2024 Rime community
#
# SPDX-License-Identifier: GPL-3.0-or-later

# 应用 Lua 5.4 Android 兼容性补丁（修复 32 位设备上 fseeko/ftello 不可用的问题）
# 对 liolib.c 中 l_fseek 配置块做条件增强，使 32 位 Android < API 24 能编译
# 使用 CMake 原生方式修补，无需依赖 git/patch
string(ASCII 10 LUA_NL)
set(LUA_LIOLIB_SRC "${CMAKE_SOURCE_DIR}/librime-lua-deps/lua5.4/liolib.c")
if(EXISTS "${LUA_LIOLIB_SRC}")
  file(READ "${LUA_LIOLIB_SRC}" LUA_LIOLIB_CONTENT)
  # 检查补丁是否已应用
  string(FIND "${LUA_LIOLIB_CONTENT}" "ANDROID" LUA_ALREADY_PATCHED)
  if(LUA_ALREADY_PATCHED EQUAL -1)
    string(FIND "${LUA_LIOLIB_CONTENT}" "#if !defined(l_fseek)" LUA_ANCHOR_POS)
    if(LUA_ANCHOR_POS GREATER -1)
      string(SUBSTRING "${LUA_LIOLIB_CONTENT}" ${LUA_ANCHOR_POS} -1 LUA_SUB_CONTENT)
      string(FIND "${LUA_SUB_CONTENT}" "#if defined(LUA_USE_POSIX)" LUA_REL_POS)
      if(LUA_REL_POS GREATER -1)
        math(EXPR LUA_TARGET_POS "${LUA_ANCHOR_POS} + ${LUA_REL_POS}")
        string(SUBSTRING "${LUA_LIOLIB_CONTENT}" ${LUA_TARGET_POS} -1 LUA_TARGET_CONTENT)
        string(FIND "${LUA_TARGET_CONTENT}" "${LUA_NL}" LUA_REL_NL_POS)
        if(LUA_REL_NL_POS GREATER -1)
          math(EXPR LUA_NL_POS "${LUA_TARGET_POS} + ${LUA_REL_NL_POS}")
          string(SUBSTRING "${LUA_LIOLIB_CONTENT}" 0 ${LUA_TARGET_POS} LUA_HEAD)
          string(SUBSTRING "${LUA_LIOLIB_CONTENT}" ${LUA_NL_POS} -1 LUA_TAIL)
          math(EXPR LUA_SUFFIX_START "${LUA_TARGET_POS} + 26")
          math(EXPR LUA_SUFFIX_LEN "${LUA_NL_POS} - ${LUA_SUFFIX_START}")
          string(SUBSTRING "${LUA_LIOLIB_CONTENT}" ${LUA_SUFFIX_START} ${LUA_SUFFIX_LEN} LUA_SUFFIX)
          set(LUA_PATCHED_LINE
            "#if defined(LUA_USE_POSIX) && \\${LUA_NL}   (!defined(ANDROID) || (defined(__LP64__) || ANDROID_PLATFORM >= 24))${LUA_SUFFIX}")
          set(LUA_LIOLIB_CONTENT "${LUA_HEAD}${LUA_PATCHED_LINE}${LUA_TAIL}")
          file(WRITE "${LUA_LIOLIB_SRC}" "${LUA_LIOLIB_CONTENT}")
        endif()
      endif()
    endif()
  endif()
endif()

# 已集成的普通插件（librime-t9 与 librime-correction 在下方按平台接入）
set(RIME_PLUGINS librime-octagram librime-predict)

# 将插件复制到 plugins/ 目录。
# 顶层插件目录（librime-octagram 等）是唯一权威源码，这里在每次 configure 时
# 都全量同步，确保插件编译副本与顶层一致（file(COPY) 保留源文件时间戳，
# 内容未变的文件不会触发重编译）。
foreach(plugin ${RIME_PLUGINS})
  file(COPY "${CMAKE_SOURCE_DIR}/${plugin}/"
       DESTINATION "${CMAKE_SOURCE_DIR}/librime/plugins/${plugin}")
endforeach()

# librime-t9 源码在顶层 jni/librime-t9。Windows 的 CMake 插件 glob 会忽略
# 目录符号链接，因此 Windows 构建目录使用同步副本；其他平台继续用符号链接。
# 顶层源码始终是唯一编辑来源，每次配置都会刷新副本。
set(T9_PLUGIN_LINK "${CMAKE_SOURCE_DIR}/librime/plugins/librime-t9")
if(IS_SYMLINK "${T9_PLUGIN_LINK}")
  file(REMOVE "${T9_PLUGIN_LINK}")
elseif(EXISTS "${T9_PLUGIN_LINK}")
  file(REMOVE_RECURSE "${T9_PLUGIN_LINK}")
endif()
if(CMAKE_HOST_WIN32)
  file(COPY "${CMAKE_SOURCE_DIR}/librime-t9/"
       DESTINATION "${T9_PLUGIN_LINK}")
else()
  file(CREATE_LINK "../../librime-t9"
       "${T9_PLUGIN_LINK}" SYMBOLIC)
endif()

# Windows 的插件扫描不遍历目录符号链接。只同步入口，Ninja 直接跟踪顶层源码。
set(CORRECTION_PLUGIN_LINK "${CMAKE_SOURCE_DIR}/librime/plugins/librime-correction")
if(IS_SYMLINK "${CORRECTION_PLUGIN_LINK}")
  file(REMOVE "${CORRECTION_PLUGIN_LINK}")
elseif(NOT CMAKE_HOST_WIN32 AND EXISTS "${CORRECTION_PLUGIN_LINK}")
  file(REMOVE_RECURSE "${CORRECTION_PLUGIN_LINK}")
endif()
if(CMAKE_HOST_WIN32)
  configure_file("${CMAKE_SOURCE_DIR}/librime-correction/CMakeLists.txt"
                 "${CORRECTION_PLUGIN_LINK}/CMakeLists.txt" COPYONLY)
else()
  file(CREATE_LINK "../../librime-correction"
       "${CORRECTION_PLUGIN_LINK}" SYMBOLIC)
endif()

# librime-lua 需要特殊命名 lua
file(COPY "${CMAKE_SOURCE_DIR}/librime-lua/"
     DESTINATION "${CMAKE_SOURCE_DIR}/librime/plugins/lua")

# librime-lua thirdparty 依赖（Lua 5.4 源码）
if(NOT EXISTS "${CMAKE_SOURCE_DIR}/librime/plugins/lua/thirdparty")
  file(COPY "${CMAKE_SOURCE_DIR}/librime-lua-deps/"
       DESTINATION "${CMAKE_SOURCE_DIR}/librime/plugins/lua/thirdparty")
endif()

option(BUILD_TEST "" OFF)
option(BUILD_STATIC "" ON)
add_subdirectory(librime)

# 仅在构建目录适配 librime。私密输入仍能用中文，但不能改变词频或跨输入框留存历史。
get_target_property(rime_sources rime-static SOURCES)
foreach(unit IN ITEMS gear/memory engine)
  set(src "${CMAKE_SOURCE_DIR}/librime/src/rime/${unit}.cc")
  if(NOT src IN_LIST rime_sources)
    message(FATAL_ERROR "Review private input integration: missing ${src}")
  endif()
  set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${src}")
  file(READ "${src}" code)
  if(unit STREQUAL "gear/memory")
    string(REGEX MATCHALL "void Memory::On(Commit|DeleteEntry|UnhandledKey)\\([^\n]*\\) \\{" sites "${code}")
    foreach(site IN LISTS sites)
      string(REPLACE "${site}" "${site}\n  if (XimePrivateInput()) return;" code "${code}")
    endforeach()
  else()
    string(REGEX MATCHALL "context_->commit_history\\(\\)\\.Push" sites "${code}")
    string(REPLACE "context_->commit_history().Push"
                   "if (!XimePrivateInput()) context_->commit_history().Push" code "${code}")
  endif()
  list(LENGTH sites site_count)
  if(NOT site_count EQUAL 3)
    message(FATAL_ERROR "Review private input integration in ${unit}: ${site_count} hooks")
  endif()
  string(REPLACE "/" "_" name "${unit}")
  set(copy "${CMAKE_CURRENT_BINARY_DIR}/xime_private_${name}.cc")
  file(CONFIGURE OUTPUT "${copy}" CONTENT "#include \"${CMAKE_SOURCE_DIR}/librime_jni/private_input.h\"\n${code}" @ONLY)
  set_source_files_properties("${src}" TARGET_DIRECTORY rime-static PROPERTIES HEADER_FILE_ONLY TRUE)
  target_sources(rime-static PRIVATE "${copy}")
endforeach()

target_compile_options(
  rime-static PRIVATE "-ffile-prefix-map=${CMAKE_SOURCE_DIR}=." "-Wno-error=deprecated-declarations")

target_compile_options(
  rime-lua-objs PRIVATE "-ffile-prefix-map=${CMAKE_SOURCE_DIR}=.")
