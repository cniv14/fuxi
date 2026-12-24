cmake_minimum_required(VERSION 3.22)
project(fuxi LANGUAGES C CXX)
# SakuraMotion/PurismCore 1069334965522df5d0b791e97f01e26b19c45456 (MIT)
set(CORE arena artmesh blendshape core debug deformer glue interpolate math2 moc3 model offscreen param part render update verify)
list(TRANSFORM CORE PREPEND "purism/src/")
list(TRANSFORM CORE APPEND ".c")
add_library(fuxipet SHARED pet.cpp ${CORE})
target_include_directories(fuxipet PRIVATE purism/include purism/src)
target_compile_features(fuxipet PRIVATE c_std_11 cxx_std_17)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # Avoid scalar SIMD conversions that older Android ARM translators cannot decode.
    target_compile_options(fuxipet PRIVATE -mtune=cortex-a53 -fno-vectorize -fno-slp-vectorize)
endif()
target_link_libraries(fuxipet PRIVATE jnigraphics m)
set(CMAKE_CXX_STANDARD 17)
set(PREBUILT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/rime-prebuilt")
add_library(fuxi SHARED fuxi/android.cpp rime.cpp dependencies.cpp compute.cpp ../../../../shared/profile_sync.cpp)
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
