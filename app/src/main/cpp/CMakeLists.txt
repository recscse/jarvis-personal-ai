cmake_minimum_required(VERSION 3.22.1)
project(jarvis_asr C)

# libtinyasr.a is built by scripts/build-tinyasr.sh. Without it this library is skipped and the app falls back to
# Android's own speech recogniser at run time.
set(TINYASR_LIB "${TINYASR_LIB_DIR}/${ANDROID_ABI}/libtinyasr.a")
if(EXISTS "${TINYASR_LIB}" AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/include/tinyasr.h")
  add_library(tinyasr STATIC IMPORTED)
  set_target_properties(tinyasr PROPERTIES IMPORTED_LOCATION "${TINYASR_LIB}")
  add_library(jarvis_asr SHARED jarvis_asr.c)
  target_include_directories(jarvis_asr PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/include")
  target_link_libraries(jarvis_asr tinyasr log m dl)
else()
  message(WARNING "TinyASR static library not found for ${ANDROID_ABI}; speech engine disabled in this build")
  add_library(jarvis_asr_stub SHARED stub.c)
endif()
