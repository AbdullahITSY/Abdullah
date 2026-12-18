cmake_minimum_required(VERSION 3.22.1)
project(vdm_native_stream LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(
    vdm_native_stream
    SHARED
    vdm_native_stream.cpp
)

target_compile_options(
    vdm_native_stream
    PRIVATE
    -O3
    -Wall
    -Wextra
    -fvisibility=hidden
    -D_FILE_OFFSET_BITS=64
    -D_LARGEFILE64_SOURCE
)

find_library(log-lib log)

target_link_libraries(
    vdm_native_stream
    ${log-lib}
    atomic
)
