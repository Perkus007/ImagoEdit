cmake_minimum_required(VERSION 3.22.1)
project(imagoedit C)

set(CMAKE_BUILD_TYPE Release)
include(FetchContent)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(AVIF_CODEC_AOM LOCAL CACHE STRING "" FORCE)
set(AVIF_CODEC_AOM_DECODE OFF CACHE BOOL "" FORCE)
set(AVIF_LIBYUV OFF CACHE STRING "" FORCE)
set(AVIF_LIBSHARPYUV OFF CACHE STRING "" FORCE)
set(CONFIG_AV1_HIGHBITDEPTH 0 CACHE INTERNAL "")

if(CMAKE_HOST_WIN32)
    find_program(PERL_EXECUTABLE perl HINTS "$ENV{ProgramFiles}/Git/usr/bin" "$ENV{LOCALAPPDATA}/Programs/Git/usr/bin"
                 NO_CMAKE_FIND_ROOT_PATH)
endif()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(AOM_TARGET_CPU arm64 CACHE STRING "" FORCE)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(AOM_TARGET_CPU armv7 CACHE STRING "" FORCE)
else()
    # Portable x86/x86_64 build without a host NASM/Yasm dependency.
    set(AOM_TARGET_CPU generic CACHE STRING "" FORCE)
endif()

if(AOM_TARGET_CPU MATCHES "^arm")
    set(CMAKE_ASM_COMPILER "${CMAKE_C_COMPILER}" CACHE FILEPATH "NDK Clang integrated assembler" FORCE)
    set(CMAKE_ASM_COMPILER_TARGET "${CMAKE_C_COMPILER_TARGET}")
    enable_language(ASM)
endif()

FetchContent_Declare(libaom
    URL https://storage.googleapis.com/aom-releases/libaom-3.12.1.tar.gz
    URL_HASH SHA256=9e9775180dec7dfd61a79e00bda3809d43891aee6b2e331ff7f26986207ea22e)
FetchContent_Declare(libavif
    URL https://github.com/AOMediaCodec/libavif/archive/refs/tags/v1.3.0.tar.gz
    URL_HASH SHA256=0a545e953cc049bf5bcf4ee467306a2f113a75110edf59e61248873101cd26c1)
FetchContent_MakeAvailable(libavif)
FetchContent_GetProperties(libaom)

file(READ "${libaom_SOURCE_DIR}/LICENSE" license)
file(READ "${libaom_SOURCE_DIR}/PATENTS" patents)
set(notice "${license}\n${patents}")
string(REPLACE "\\" "\\\\" notice "${notice}")
string(REPLACE "\"" "\\\"" notice "${notice}")
string(REPLACE "\n" "\\n\"\n\"" notice "${notice}")
file(GENERATE OUTPUT "${CMAKE_CURRENT_BINARY_DIR}/aom_notice.h" CONTENT "static const char aom_notice[] = \"${notice}\";\n")

add_library(imagoedit SHARED kernels.c blur.c lanczos.c deformation.c heal.c avif.c)
set_property(SOURCE avif.c APPEND PROPERTY COMPILE_DEFINITIONS _GNU_SOURCE)
target_include_directories(imagoedit PRIVATE "${CMAKE_CURRENT_BINARY_DIR}")
target_link_libraries(imagoedit PRIVATE avif jnigraphics m)
target_link_options(imagoedit PRIVATE -Wl,--exclude-libs,ALL)
