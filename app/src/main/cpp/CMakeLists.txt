cmake_minimum_required(VERSION 3.22.1)
project("velvet_llama" C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp source location. The Gradle build passes -DLLAMA_SRC_DIR after
# downloading the pinned release (see app/build.gradle.kts, task fetchLlamaCpp).
if(NOT DEFINED LLAMA_SRC_DIR)
    set(LLAMA_SRC_DIR ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp)
endif()
if(NOT EXISTS ${LLAMA_SRC_DIR}/CMakeLists.txt)
    message(FATAL_ERROR "llama.cpp not found at ${LLAMA_SRC_DIR}. Run ./gradlew fetchLlamaCpp")
endif()

# Lean llama.cpp build: library only, CPU backend with runtime-selected
# ARM64 variants (NEON / dotprod / i8mm / SVE) loaded from nativeLibraryDir.
set(LLAMA_BUILD_COMMON   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD     OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL        OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL           OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE          OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE       OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP          OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI    OFF CACHE BOOL "" FORCE)
if(ANDROID)
    set(BUILD_SHARED_LIBS     ON CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL       ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
endif()

add_subdirectory(${LLAMA_SRC_DIR} build-llama)

add_library(velvet_llama SHARED velvet_llama.cpp engine_core.cpp)
target_include_directories(velvet_llama PRIVATE ${LLAMA_SRC_DIR}/include ${LLAMA_SRC_DIR}/ggml/include)
target_link_libraries(velvet_llama PRIVATE llama ggml)
if(ANDROID)
    target_link_libraries(velvet_llama PRIVATE android log)
endif()
