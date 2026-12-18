cmake_minimum_required(VERSION 3.13.1)
project("gpulab")

get_filename_component(MINER_CPP_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../../app/src/main/cpp" ABSOLUTE)

set(SHADER_SCALAR_SRC "${MINER_CPP_DIR}/miner.comp")
set(SHADER_SCALAR_SPV "${CMAKE_CURRENT_BINARY_DIR}/miner.spv")
set(SHADER_SCALAR_H   "${CMAKE_CURRENT_BINARY_DIR}/miner_spv.h")
set(SHADER_UVEC2_SRC "${MINER_CPP_DIR}/miner_uvec2.comp")
set(SHADER_UVEC2_SPV "${CMAKE_CURRENT_BINARY_DIR}/miner_uvec2.spv")
set(SHADER_UVEC2_H   "${CMAKE_CURRENT_BINARY_DIR}/miner_uvec2_spv.h")
set(SHADER_UVEC4_SRC "${MINER_CPP_DIR}/miner_uvec4.comp")
set(SHADER_UVEC4_SPV "${CMAKE_CURRENT_BINARY_DIR}/miner_uvec4.spv")
set(SHADER_UVEC4_H   "${CMAKE_CURRENT_BINARY_DIR}/miner_uvec4_spv.h")

find_program(GLSLANG_VALIDATOR NAMES glslangValidator glslc)
if(NOT GLSLANG_VALIDATOR)
    set(VULKAN_SDK_PATHS
        "D:/VulkanSDK/1.4.341.1/Bin/glslangValidator.exe"
        "C:/VulkanSDK/1.4.341.1/Bin/glslangValidator.exe"
        "C:/VulkanSDK/1.4.0/Bin/glslangValidator.exe"
        "C:/VulkanSDK/1.3.0/Bin/glslangValidator.exe"
        "$ENV{VULKAN_SDK}/Bin/glslangValidator.exe"
    )
    foreach(PATH ${VULKAN_SDK_PATHS})
        if(EXISTS "${PATH}")
            set(GLSLANG_VALIDATOR "${PATH}")
            break()
        endif()
    endforeach()
endif()

if(GLSLANG_VALIDATOR)
    set(GLSLANG_FLAGS "-V" "-o")
    set(SHADER_SCALAR_INC "${MINER_CPP_DIR}/sha256_compress_scalar.inc")
    set(SHADER_SECOND_SCALAR_INC "${MINER_CPP_DIR}/sha256_compress_second_scalar.inc")
    set(SHADER_SECOND_CPU_INC "${MINER_CPP_DIR}/sha256_compress_second_cpu.inc")
    set(SHADER_SECOND_UVEC2_INC "${MINER_CPP_DIR}/sha256_compress_second_uvec2.inc")
    set(SHADER_SECOND_UVEC4_INC "${MINER_CPP_DIR}/sha256_compress_second_uvec4.inc")
    set(SHADER_SECOND_GEN "${MINER_CPP_DIR}/tools/gen_sha256_second_compress.py")
    set(SHADER_FIRST_MID_SCALAR_INC "${MINER_CPP_DIR}/sha256_compress_first_mid_scalar.inc")
    set(SHADER_FIRST_MID_CPU_INC "${MINER_CPP_DIR}/sha256_compress_first_mid_cpu.inc")
    set(SHADER_FIRST_MID_UVEC2_INC "${MINER_CPP_DIR}/sha256_compress_first_mid_uvec2.inc")
    set(SHADER_FIRST_MID_UVEC4_INC "${MINER_CPP_DIR}/sha256_compress_first_mid_uvec4.inc")
    set(SHADER_FIRST_MID_GEN "${MINER_CPP_DIR}/tools/gen_sha256_first_mid_compress.py")
    set(SHADER_CODEGEN "${MINER_CPP_DIR}/tools/sha256_compress_codegen.py")
    find_package(Python3 COMPONENTS Interpreter)
    if(Python3_Interpreter_FOUND)
        add_custom_command(
            OUTPUT "${SHADER_SECOND_SCALAR_INC}" "${SHADER_SECOND_CPU_INC}" "${SHADER_SECOND_UVEC2_INC}" "${SHADER_SECOND_UVEC4_INC}"
            COMMAND ${Python3_EXECUTABLE} "${SHADER_SECOND_GEN}"
            DEPENDS "${SHADER_SECOND_GEN}" "${SHADER_CODEGEN}"
            COMMENT "Generating sha256_compress_second_*.inc"
            WORKING_DIRECTORY "${MINER_CPP_DIR}"
        )
        add_custom_command(
            OUTPUT "${SHADER_FIRST_MID_SCALAR_INC}" "${SHADER_FIRST_MID_CPU_INC}" "${SHADER_FIRST_MID_UVEC2_INC}" "${SHADER_FIRST_MID_UVEC4_INC}"
            COMMAND ${Python3_EXECUTABLE} "${SHADER_FIRST_MID_GEN}"
            DEPENDS "${SHADER_FIRST_MID_GEN}" "${SHADER_CODEGEN}"
            COMMENT "Generating sha256_compress_first_mid_*.inc"
            WORKING_DIRECTORY "${MINER_CPP_DIR}"
        )
    endif()
    add_custom_command(
        OUTPUT "${SHADER_SCALAR_SPV}"
        COMMAND ${GLSLANG_VALIDATOR} ${GLSLANG_FLAGS} "${SHADER_SCALAR_SPV}" "${SHADER_SCALAR_SRC}"
        DEPENDS "${SHADER_SCALAR_SRC}" "${SHADER_SCALAR_INC}" "${SHADER_SECOND_SCALAR_INC}" "${SHADER_FIRST_MID_SCALAR_INC}" "${SHADER_SECOND_CPU_INC}" "${SHADER_FIRST_MID_CPU_INC}"
        COMMENT "Compiling miner.comp to SPIR-V (gpulab)"
    )
    add_custom_command(
        OUTPUT "${SHADER_SCALAR_H}"
        COMMAND ${CMAKE_COMMAND} -DSPV_FILE="${SHADER_SCALAR_SPV}" -DOUT_FILE="${SHADER_SCALAR_H}"
            -P "${MINER_CPP_DIR}/embed_spv.cmake"
        DEPENDS "${SHADER_SCALAR_SPV}"
        COMMENT "Embedding SPIR-V into miner_spv.h"
    )
    add_custom_target(gpulab_miner_shader ALL DEPENDS "${SHADER_SCALAR_H}")

    set(SHADER_UVEC4_INC "${MINER_CPP_DIR}/sha256_compress_uvec4.inc")
    add_custom_command(
        OUTPUT "${SHADER_UVEC4_SPV}"
        COMMAND ${GLSLANG_VALIDATOR} ${GLSLANG_FLAGS} "${SHADER_UVEC4_SPV}" "${SHADER_UVEC4_SRC}"
        DEPENDS "${SHADER_UVEC4_SRC}" "${SHADER_UVEC4_INC}"
            "${SHADER_SECOND_UVEC4_INC}" "${SHADER_FIRST_MID_UVEC4_INC}"
            "${SHADER_SECOND_GEN}" "${SHADER_FIRST_MID_GEN}" "${SHADER_CODEGEN}"
        COMMENT "Compiling miner_uvec4.comp to SPIR-V (gpulab)"
    )
    add_custom_command(
        OUTPUT "${SHADER_UVEC4_H}"
        COMMAND ${CMAKE_COMMAND} -DSPV_FILE="${SHADER_UVEC4_SPV}" -DOUT_FILE="${SHADER_UVEC4_H}"
            -DARRAY_NAME=g_miner_uvec4_spv -DHEADER_GUARD=MINER_UVEC4_SPV_H
            -P "${MINER_CPP_DIR}/embed_spv.cmake"
        DEPENDS "${SHADER_UVEC4_SPV}"
        COMMENT "Embedding SPIR-V into miner_uvec4_spv.h"
    )
    add_custom_target(gpulab_miner_uvec4_shader ALL DEPENDS "${SHADER_UVEC4_H}")

    set(SHADER_UVEC2_INC "${MINER_CPP_DIR}/sha256_compress_uvec2.inc")
    add_custom_command(
        OUTPUT "${SHADER_UVEC2_SPV}"
        COMMAND ${GLSLANG_VALIDATOR} ${GLSLANG_FLAGS} "${SHADER_UVEC2_SPV}" "${SHADER_UVEC2_SRC}"
        DEPENDS "${SHADER_UVEC2_SRC}" "${SHADER_UVEC2_INC}"
            "${SHADER_SECOND_UVEC2_INC}" "${SHADER_FIRST_MID_UVEC2_INC}"
            "${SHADER_SECOND_GEN}" "${SHADER_FIRST_MID_GEN}" "${SHADER_CODEGEN}"
        COMMENT "Compiling miner_uvec2.comp to SPIR-V (gpulab)"
    )
    add_custom_command(
        OUTPUT "${SHADER_UVEC2_H}"
        COMMAND ${CMAKE_COMMAND} -DSPV_FILE="${SHADER_UVEC2_SPV}" -DOUT_FILE="${SHADER_UVEC2_H}"
            -DARRAY_NAME=g_miner_uvec2_spv -DHEADER_GUARD=MINER_UVEC2_SPV_H
            -P "${MINER_CPP_DIR}/embed_spv.cmake"
        DEPENDS "${SHADER_UVEC2_SPV}"
        COMMENT "Embedding SPIR-V into miner_uvec2_spv.h"
    )
    add_custom_target(gpulab_miner_uvec2_shader ALL DEPENDS "${SHADER_UVEC2_H}")
else()
    message(FATAL_ERROR "glslangValidator or glslc required for GpuLab. Install Vulkan SDK.")
endif()

set(MINER_SRCS
    "${MINER_CPP_DIR}/miner.c"
    "${MINER_CPP_DIR}/sha256.c"
    "${MINER_CPP_DIR}/sha256_btc_fast.c"
    "${MINER_CPP_DIR}/sha256_scan.c"
    "${MINER_CPP_DIR}/btc_header_sha256.c"
    "${MINER_CPP_DIR}/vulkan_miner.c"
    "${CMAKE_CURRENT_SOURCE_DIR}/gpu_lab_jni.c"
)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    list(APPEND MINER_SRCS "${MINER_CPP_DIR}/sha256_arm_sha2.c" "${MINER_CPP_DIR}/sha256_neon_4way.c")
endif()

add_library(gpulab SHARED ${MINER_SRCS})
target_include_directories(gpulab PRIVATE "${CMAKE_CURRENT_BINARY_DIR}" "${MINER_CPP_DIR}")
add_dependencies(gpulab gpulab_miner_shader gpulab_miner_uvec2_shader gpulab_miner_uvec4_shader)
target_compile_features(gpulab PRIVATE c_std_11)
target_compile_definitions(gpulab PRIVATE GPU_LAB=1)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(gpulab PRIVATE -march=armv8-a+crypto)
endif()

find_library(LOG_LIB log)
target_link_libraries(gpulab ${LOG_LIB} vulkan)
target_link_options(gpulab PRIVATE "LINKER:-z,max-page-size=16384")