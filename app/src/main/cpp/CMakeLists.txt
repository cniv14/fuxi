cmake_minimum_required(VERSION 3.22)
project(fuxi LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(PREBUILT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/rime-prebuilt")
add_library(fuxi SHARED fuxi/lang.cpp fuxi/android.cpp rime.cpp dependencies.cpp compute.cpp ../../../../shared/profile_sync.cpp)
target_compile_options(fuxi PRIVATE -O2 -fvisibility=hidden -fvisibility-inlines-hidden)
# Only JNI entry points are public. Avoid shipping dynamic symbols for static dependencies.
target_link_options(fuxi PRIVATE "-Wl,--exclude-libs,ALL" "-Wl,--gc-sections")

target_include_directories(fuxi PRIVATE include "${PREBUILT}/yaml-cpp/${ANDROID_ABI}/include" "${PREBUILT}/boost/include" "${PREBUILT}/librime/${ANDROID_ABI}/include")
target_link_libraries(fuxi PRIVATE
    -Wl,--whole-archive "${PREBUILT}/librime/${ANDROID_ABI}/lib/librime.a" -Wl,--no-whole-archive
    "${PREBUILT}/glog/${ANDROID_ABI}/lib/libglog.a"
    "${PREBUILT}/leveldb/${ANDROID_ABI}/lib/libleveldb.a"
    "${PREBUILT}/lua/${ANDROID_ABI}/lib/liblua_static.a"
    "${PREBUILT}/marisa/${ANDROID_ABI}/lib/libmarisa.a"
    "${PREBUILT}/opencc/${ANDROID_ABI}/lib/libopencc.a"
    "${PREBUILT}/yaml-cpp/${ANDROID_ABI}/lib/libyaml-cpp.a" log EGL GLESv3)
