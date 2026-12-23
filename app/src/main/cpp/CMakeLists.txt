cmake_minimum_required(VERSION 3.22.1)
project(llama_classifier_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED LLAMA_CPP_DIR)
    set(LLAMA_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp")
endif()

if(NOT EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
    message(FATAL_ERROR
        "llama.cpp source not found at ${LLAMA_CPP_DIR}. "
        "Run scripts/download_qwen3_gguf.sh --setup-llamacpp."
    )
endif()

# Configure llama.cpp as minimal shared libraries for ARM64 Android inference.
# ggml builds one CPU backend library per set of CPU features and picks one at run time.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)

# Debug builds have no -O flag, which makes inference far too slow to use. These follow
# the build type's own flags, so they win in every build type. The -g flag stays.
add_compile_options(-O3 -DNDEBUG)

add_subdirectory("${LLAMA_CPP_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama.cpp")

add_library(llama_classifier_jni SHARED
    llama_classifier_jni.cpp
    decision.cpp
)

target_include_directories(llama_classifier_jni PRIVATE
    "${LLAMA_CPP_DIR}/include"
    "${LLAMA_CPP_DIR}/ggml/include"
)

target_compile_options(llama_classifier_jni PRIVATE
    -fvisibility=hidden
    -Wall
    -Wextra
)

target_link_libraries(llama_classifier_jni PRIVATE
    llama
    ggml
)

if(ANDROID)
    find_library(log-lib log)
    target_link_libraries(llama_classifier_jni PRIVATE ${log-lib})
else()
    # Development computer, for the opt-in real-model test: see docs/local-llm-setup.md.
    find_package(JNI REQUIRED)
    target_include_directories(llama_classifier_jni PRIVATE ${JNI_INCLUDE_DIRS})
    # The CPU backends are looked up beside this library. llama.cpp puts them in bin.
    set_target_properties(llama_classifier_jni PROPERTIES
        LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/bin"
    )
endif()
