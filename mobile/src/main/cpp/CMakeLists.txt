cmake_minimum_required(VERSION 3.22.1)
project("llama_jni" C CXX)

# Force Release build type and -O3 optimization flags even when Android Studio builds Debug variant
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE "Release" CACHE STRING "Choose the type of build." FORCE)
endif()

set(CMAKE_CXX_FLAGS_RELEASE "-O3 -DNDEBUG" CACHE STRING "Flags used by the CXX compiler during Release builds." FORCE)
set(CMAKE_C_FLAGS_RELEASE "-O3 -DNDEBUG" CACHE STRING "Flags used by the C compiler during Release builds." FORCE)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "Build shared libs" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "Build examples" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "Build tests" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "Build server" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "Build tools" FORCE)

add_subdirectory(llama.cpp llama_build)

add_library(llama_jni SHARED llama-bridge.cpp)

target_compile_options(llama_jni PRIVATE -O3 -DNDEBUG)

target_include_directories(llama_jni PRIVATE
    llama.cpp/include
    llama.cpp/ggml/include
    llama.cpp/src
)

find_library(log-lib log)
find_library(android-lib android)

target_link_libraries(llama_jni
    llama
    ggml
    ${log-lib}
    ${android-lib}
)
