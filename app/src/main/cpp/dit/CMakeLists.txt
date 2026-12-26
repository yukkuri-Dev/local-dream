cmake_minimum_required(VERSION 3.18)
project(dit_engine C CXX)

# Built as its own project, not a subdirectory of the core: stable-diffusion.cpp
# and the ggml Hexagon backend want a newer -march and a higher API level than
# the core, which still has to run on every device we support. The two only
# share include/DitEngine.h.

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(SDCPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../3rdparty/stable-diffusion.cpp")

# Local fixes that have not landed in the pinned upstream revisions. A patch
# that already reverse-applies is left alone, so reconfiguring is idempotent.
function(apply_local_patch patch_file work_dir)
    execute_process(
        COMMAND git apply --reverse --check "${patch_file}"
        WORKING_DIRECTORY "${work_dir}"
        RESULT_VARIABLE already_applied
        OUTPUT_QUIET ERROR_QUIET
    )
    if(NOT already_applied EQUAL 0)
        execute_process(
            COMMAND git apply "${patch_file}"
            WORKING_DIRECTORY "${work_dir}"
            RESULT_VARIABLE patch_result
            ERROR_VARIABLE patch_error
        )
        if(NOT patch_result EQUAL 0)
            message(FATAL_ERROR "${patch_file}: ${patch_error}")
        endif()
    endif()
endfunction()
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp.patch" "${SDCPP_DIR}")
# Qwen Image 2.1 had no graph cuts, so its 3.5 GB DiT always ran as one segment
# and failed wherever the HTP budget is smaller (the Xperia 1 V, v73, maps ~2 GiB).
# Cut the prelude and every block so --max-vram can stream it like FLUX.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-qwen21-graph-cut.patch" "${SDCPP_DIR}")
# Optional per-segment compute buffer ceiling on HTP backends (LOCALDREAM_HTP_MAX_COMPUTE_MIB, set
# by DitEngine on v73 only). Unset, nothing changes.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-htp-compute-limit.patch" "${SDCPP_DIR}")
# Anima rope without GGML_OP_REPEAT: apply_rope() grew a size-1 first dimension to 2 and multiplied
# 2-float rows, which the HTP kernels run element by element (~60% of DiT time on v73). The rope is
# now x*C + swap_halves(x)*S on d_head-long rows, from tables built on the host.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-anima-rope-table.patch" "${SDCPP_DIR}")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml.patch" "${SDCPP_DIR}/ggml")
# v73 (8 Gen 2) DMA push: keep one ring entry per push when a transfer exceeds
# the 16-bit 2d descriptor fields. Kept separate so trees that already carry
# ggml.patch pick it up without a reset. Only libggml-htp-v73.so changes.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-v73-dma.patch" "${SDCPP_DIR}/ggml")
# Pre-v79 (8 Gen 2/3) GroupNorm: keep f16 accumulators in qf32 like the f32
# path, as accum_finish() expects. Fixes black/solid-colour DiT VAE output.
# v79+ is bit-identical.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-pre-v79-groupnorm.patch" "${SDCPP_DIR}/ggml")
# Single HTP device (always below v75, ndev 1 on v75+): measure how much the
# session can map (256 MiB steps, up to the old 3000 MiB, or the v75+ default)
# instead of assuming it, and expose it through ggml_backend_hexagon_dev_get_vmem
# so DitEngine can size --max-vram from it.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-v73-vmem-measure.patch" "${SDCPP_DIR}/ggml")
# v73 (8 Gen 2): a dspqueue read/write failure marks the session lost and returns an error to the
# caller instead of GGML_ABORT, so the host process survives (and DitEngine can say why). v75+ keeps
# the upstream abort. Must come after ggml-v73-vmem-measure.patch, whose proc-address hook it extends.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-soft-fail.patch" "${SDCPP_DIR}/ggml")
# HTP concat along dim 0 (3-D and up) copied one element at a time; copy it row by row. Used by the
# Anima rope table above.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-concat-rows.patch" "${SDCPP_DIR}/ggml")
# RMS_NORM_MUL_SILU (Wan VAE) on v73: its 2d DMA needs a plane-sized stride that the 16-bit descriptor
# cannot hold, so every transfer took the DSP's row-by-row cpu copy. Queue one 1d descriptor per row.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-rmsnorm-silu-dma.patch" "${SDCPP_DIR}/ggml")
# One log line with the HTP arch, HMX state, VTCM size and the mm/fa selects, for bug reports.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-device-info.patch" "${SDCPP_DIR}/ggml")
# MUL_MAT_CONVROT on the CPU, and GGML_HEXAGON_CONVROT_CPU=1 to send it there instead of the HMX kernel.
# A slow reference path (int8 dotprod) for telling whether the HMX ConvRot matmul is what breaks the image.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-convrot-cpu.patch" "${SDCPP_DIR}/ggml")
# Anima attention: one Hexagon op for QK norm + rotate-half RoPE (ggml_qknorm_rope_ext, with f16 output
# for k) instead of RMS_NORM, MUL, CONT, MUL, CONCAT, MUL, ADD and CPY. Backends without it keep the
# table path of stable-diffusion.cpp-anima-rope-table.patch.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-qknorm-rope-half.patch" "${SDCPP_DIR}/ggml")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-anima-fused-rope.patch" "${SDCPP_DIR}")

# Anima adaLN: LayerNorm + modulate as one Hexagon op (ggml_norm_modulate) and the gated residuals
# as ggml_gated_residual, instead of NORM, MUL, ADD, ADD and MUL, ADD round trips through DDR.
# Backends without the ops keep the separate ones.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-norm-modulate.patch" "${SDCPP_DIR}/ggml")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-anima-fused-adaln.patch" "${SDCPP_DIR}")

# FastKernel: a DMA/VTCM kernel for the rotate-half QKNORM_ROPE, and GELU inside the ConvRot matmul's
# output stage. The sd.cpp side also adds the LOCALDREAM_FAST_* switches for these and for the two
# fusions above; switched off, Anima builds the same graph as before.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-fast-kernels.patch" "${SDCPP_DIR}/ggml")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-anima-fast-kernels.patch" "${SDCPP_DIR}")

# Also under FastKernel (LOCALDREAM_FAST_ATTN): an HMX flash attention for the unmasked case whose
# softmax stays in the tile layout, whose heads overlap, and which reads q, k and v as f32 through
# permuted views, so the CONT and f16 CPY ops in front of it go away. v73 to v79.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-fast-flash-attn.patch" "${SDCPP_DIR}/ggml")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-anima-fast-flash-attn.patch" "${SDCPP_DIR}")

# RMS_NORM_MUL_SILU (Wan VAE) with one DMA pipeline per worker and a table SiLU (LOCALDREAM_FAST_VAE);
# a vectorized ConvRot repack and parallel weight upload (LOCALDREAM_FAST_LOAD); GGML_HEXAGON_PROFILE=4,
# which logs totals per op type and stage; "[timing]" lines for loading, every compute and sampling.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-fast-vae-load.patch" "${SDCPP_DIR}/ggml")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-fast-load-timing.patch" "${SDCPP_DIR}")

# Qwen Image 2.1: SwiGLU inside the ConvRot matmul's output stage (a 400 MB intermediate at 1024 px went
# through DDR several times), LayerNorm + modulate with separate text and image parameters, a DMA kernel
# for the interleaved QKNORM_ROPE and the fast flash attention (the LOCALDREAM_FAST_* switches of the
# Anima kernels). LOCALDREAM_FAST_STREAM: DiT weights evicted from the DSP's address space are
# kept as a plain copy in RAM and copied back when needed, instead of being read from storage and
# repacked in every step; what does come from the file is read ahead while the previous segments compute.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-qwen21-fast.patch" "${SDCPP_DIR}/ggml")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-qwen21-fast.patch" "${SDCPP_DIR}")

# Streamed models wait less for their weights: the next graph segment is filled on another thread while
# the DSP computes, large tensors are read and repacked in parts by several threads, buffers just freed
# stay mapped for the next one of the same size, large token tables are mapped, and idle storage reads
# the text encoder (after loading) and the VAE (during the last step) ahead; all LOCALDREAM_FAST_STREAM
# or _LOAD. A segment writes its result straight into the cache the next one reads. Unchanged prompts
# reuse the text encoder's result (LOCALDREAM_FAST_COND). Qwen Image 2.1: every block is one DSP graph
# (no I32 copies on the CPU in between), fewer copies in attention and patchify, no scaling around
# ConvRot matmuls, CONCAT by whole rows.
# Weights that are read only once go past the page cache, memory for them is allocated ahead, and those
# of the last step are freed as soon as they were used, which lets the VAE load during that step.
# The DSP does the steps between the ConvRot matmuls of a block in the matmuls themselves and hands
# results over as packed F16: norm + modulation, SwiGLU, QK norm + RoPE and attention
# (LOCALDREAM_FAST_FUSE, off: separate ops).
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-stream-ahead.patch" "${SDCPP_DIR}/ggml")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-stream-ahead.patch" "${SDCPP_DIR}")
# MiniMax-H3-Image on 8 Gen 2/3: the fused steps for its blocks, the text encoder of Qwen Image 2.1 with
# the ClipProj layers in place of the 27B one, and its VAE. The published INT4 file is used as it is: the
# loader reorders the rows of q and k, and the token refiner is converted to INT4 once, to a file beside it.
# Also for all models: on v75 a qf32 value that is live in an HVX register across a load or store in DDR
# sometimes changes, which gave coloured spots and pictures that differ between equal requests. The ConvRot
# kernels and the 2x upscale of the VAE now keep memory access and arithmetic apart.
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/ggml-hexagon-h3-image.patch" "${SDCPP_DIR}/ggml")
apply_local_patch("${CMAKE_CURRENT_SOURCE_DIR}/stable-diffusion.cpp-h3-image.patch" "${SDCPP_DIR}")

set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
# The skels are cross-compiled for the DSP by the Hexagon toolchain; keep the
# prebuilt FastRPC libraries for the Android host side.
set(PREBUILT_LIB_DIR "android_aarch64" CACHE STRING "" FORCE)

add_subdirectory("${SDCPP_DIR}" sdcpp EXCLUDE_FROM_ALL)

add_library(dit_engine SHARED DitEngine.cpp)

target_include_directories(dit_engine PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/../include"
    "${SDCPP_DIR}/include"
    "${SDCPP_DIR}/src"
    "${SDCPP_DIR}/ggml/include"
)

target_link_libraries(dit_engine PRIVATE stable-diffusion log)

# One exported symbol; everything else stays internal so the core cannot drift
# into calling stable-diffusion.cpp directly. -fvisibility only covers this
# file's own objects, so the version script is what actually hides the symbols
# pulled in from libstable-diffusion.a and ggml.
target_compile_options(dit_engine PRIVATE -fvisibility=hidden)
target_link_options(dit_engine PRIVATE
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/dit_engine.map"
    "-Wl,-s"
)

set_target_properties(dit_engine PROPERTIES
    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/lib/${CMAKE_ANDROID_ARCH_ABI}"
)

# The DSP-side skels are loaded by FastRPC at run time, so nothing links them
# and EXCLUDE_FROM_ALL would otherwise leave them unbuilt. They ship in the
# same package as the engine, so tie them to this target.
foreach(htp_version v73 v75 v79 v81 v85)
    if(TARGET htp-${htp_version})
        add_dependencies(dit_engine htp-${htp_version})
    endif()
endforeach()
