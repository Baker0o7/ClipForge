cmake_minimum_required(VERSION 3.22.1)
project(clipforge_whisper C CXX)

# Speech recognition: whisper.cpp, fetched at a fixed version and linked into one library.
include(FetchContent)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach(option WHISPER_BUILD_TESTS WHISPER_BUILD_EXAMPLES WHISPER_BUILD_SERVER
        GGML_NATIVE GGML_OPENMP GGML_LLAMAFILE
        # Kept off so that older processors (and the test emulator) do not crash.
        GGML_AVX GGML_AVX2 GGML_FMA GGML_F16C GGML_BMI2)
    set(${option} OFF CACHE BOOL "" FORCE)
endforeach()
FetchContent_Declare(whisper
    GIT_REPOSITORY https://github.com/ggml-org/whisper.cpp
    GIT_TAG v1.9.6
    GIT_SHALLOW TRUE)
FetchContent_MakeAvailable(whisper)

add_library(clipforge_whisper SHARED whisper_jni.cpp)
target_link_libraries(clipforge_whisper whisper)
# Needed by phones that use 16 KB memory pages.
target_link_options(clipforge_whisper PRIVATE "-Wl,-z,max-page-size=16384")
