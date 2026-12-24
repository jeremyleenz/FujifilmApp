cmake_minimum_required(VERSION 3.22)
project(fieldraw LANGUAGES C CXX)
include(ExternalProject)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
get_filename_component(project_root "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
set(vendor "${project_root}/third_party")
set(raw_archive "${vendor}/libraw-0.22.3.tar.gz")
file(SHA256 "${raw_archive}" raw_hash)
if(NOT raw_hash STREQUAL "7edf96c5b70cff88980a02ab0fc8af125cb6a4a377985573c654439d9d02355c")
  message(FATAL_ERROR "LibRaw source archive does not match the pinned release")
endif()
set(raw_src "${CMAKE_BINARY_DIR}/vendor/LibRaw-0.22.3")
if(NOT EXISTS "${raw_src}/libraw/libraw.h")
  file(ARCHIVE_EXTRACT INPUT "${raw_archive}" DESTINATION "${CMAKE_BINARY_DIR}/vendor")
endif()

file(GLOB_RECURSE raw_sources CONFIGURE_DEPENDS "${raw_src}/src/*.cpp")
# The separately distributed postprocessing-pack implementations are unused.
list(FILTER raw_sources EXCLUDE REGEX "_ph\\.cpp$")
add_library(field_libraw SHARED ${raw_sources})
target_include_directories(field_libraw PUBLIC "${raw_src}")
target_compile_options(field_libraw PRIVATE -O2)

set(jpeg_build "${CMAKE_BINARY_DIR}/vendor/jpeg-build")
set(jpeg_src "${CMAKE_BINARY_DIR}/vendor/jpeg-src")
file(MAKE_DIRECTORY "${jpeg_build}" "${jpeg_src}/src")
set(jpeg_toolchain_args)
if(ANDROID)
  list(APPEND jpeg_toolchain_args
    "-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}"
    "-DANDROID_ABI=${ANDROID_ABI}"
    "-DANDROID_PLATFORM=${ANDROID_PLATFORM}")
endif()
ExternalProject_Add(jpeg_project
  URL "${vendor}/libjpeg-turbo-3.1.3.tar.gz"
  URL_HASH SHA256=3a13a5ba767dc8264bc40b185e41368a80d5d5f945944d1dbaa4b2fb0099f4e5
  SOURCE_DIR "${jpeg_src}"
  BINARY_DIR "${jpeg_build}"
  CMAKE_ARGS ${jpeg_toolchain_args}
    "-DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}"
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
    -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DWITH_TURBOJPEG=OFF
    -DWITH_TOOLS=OFF -DWITH_TESTS=OFF -DWITH_SIMD=OFF
  BUILD_COMMAND "${CMAKE_COMMAND}" --build <BINARY_DIR> --target jpeg-static --parallel 2
  INSTALL_COMMAND ""
  BUILD_BYPRODUCTS "${jpeg_build}/libjpeg.a")
add_library(field_jpeg STATIC IMPORTED)
set_target_properties(field_jpeg PROPERTIES IMPORTED_LOCATION "${jpeg_build}/libjpeg.a")
add_dependencies(field_jpeg jpeg_project)

if(ANDROID)
  add_library(fieldraw SHARED render.cpp regional_match.cpp dng_decoder.cpp bridge.cpp)
  target_link_libraries(fieldraw PRIVATE jnigraphics)
else()
  add_executable(fieldraw render.cpp regional_match.cpp dng_decoder.cpp render_cli.cpp)
  add_executable(editor_preview_test render.cpp regional_match.cpp dng_decoder.cpp editor_preview_test.cpp)
  target_compile_options(editor_preview_test PRIVATE -O3)
  target_include_directories(editor_preview_test PRIVATE "${jpeg_src}/src" "${jpeg_build}")
  target_link_libraries(editor_preview_test PRIVATE field_libraw field_jpeg)
endif()
target_compile_options(fieldraw PRIVATE -O3)
target_include_directories(fieldraw PRIVATE "${jpeg_src}/src" "${jpeg_build}")
target_link_libraries(fieldraw PRIVATE field_libraw field_jpeg)
