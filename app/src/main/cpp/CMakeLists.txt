cmake_minimum_required(VERSION 3.22.1)
project("livebilingual_tinyasr")

set(TINYASR_PREBUILT "${CMAKE_CURRENT_LIST_DIR}/prebuilt/${ANDROID_ABI}/libtinyasr.a")
if (NOT EXISTS "${TINYASR_PREBUILT}")
    message(FATAL_ERROR "Missing ${TINYASR_PREBUILT}. Build libtinyasr.a with cargo build --release --features c-api --target aarch64-linux-android.")
endif()

add_library(tinyasr STATIC IMPORTED)
set_target_properties(tinyasr PROPERTIES IMPORTED_LOCATION "${TINYASR_PREBUILT}")

add_library(tinyasr_jni SHARED tinyasr_jni.c)
target_include_directories(tinyasr_jni PRIVATE "${CMAKE_CURRENT_LIST_DIR}/include")
target_link_options(tinyasr_jni PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(tinyasr_jni tinyasr log android m dl)
