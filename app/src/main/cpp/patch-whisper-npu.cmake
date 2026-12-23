# NPU build only: cmake -DSRC=<whisper.cpp source dir> -P patch-whisper-npu.cmake
#
# 1. The Hexagon backend cannot convert F32 -> F16 and reshape in the same copy, and whisper does both when it
#    stores keys and values in its caches ("pre-allocated tensor ... cannot run the operation (CPY)").
#    A 2D view of the same memory has the shape of the source, so only the conversion is left.
# 2. llama.cpp brings another version of the DSP library under the same name: give ours its own.
function(patch file from to expected)
    file(READ "${SRC}/${file}" text)
    string(FIND "${text}" "${to}" done)
    if (NOT done EQUAL -1)
        return()                                    # already patched
    endif()
    string(REPLACE "${from}" "" without "${text}")
    string(LENGTH "${text}" a)
    string(LENGTH "${without}" b)
    string(LENGTH "${from}" n)
    math(EXPR count "(${a} - ${b}) / ${n}")
    if (NOT count EQUAL expected)
        message(FATAL_ERROR "patch-whisper-npu: ${count} instead of ${expected} matches in ${file} for: ${from}")
    endif()
    string(REPLACE "${from}" "${to}" text "${text}")
    file(WRITE "${SRC}/${file}" "${text}")
endfunction()

set(w src/whisper.cpp)
foreach(x k v)
    patch(${w} "ggml_view_1d(ctx0, kv_pad.${x}, n_ctx*n_state, 0)"
               "ggml_view_2d(ctx0, kv_pad.${x}, n_state, n_ctx, ggml_element_size(kv_pad.${x})*n_state, 0)" 1)
endforeach()
patch(${w} "ggml_view_1d(ctx0, wstate.kv_cross.k, n_state*n_ctx,"
           "ggml_view_2d(ctx0, wstate.kv_cross.k, n_state, n_ctx, ggml_element_size(wstate.kv_cross.k)*n_state," 2)
patch(${w} "ggml_view_1d(ctx0, wstate.kv_cross.v, n_state*n_ctx,"
           "ggml_view_2d(ctx0, wstate.kv_cross.v, n_state, n_ctx, ggml_element_size(wstate.kv_cross.v)*n_state," 1)
patch(${w} "ggml_view_1d(ctx0, kv_self.k, n_tokens*n_state,"
           "ggml_view_2d(ctx0, kv_self.k, n_state, n_tokens, ggml_element_size(kv_self.k)*n_state," 2)
patch(${w} "ggml_view_1d(ctx0, kv_self.v, n_tokens*n_state,"
           "ggml_view_2d(ctx0, kv_self.v, n_state, n_tokens, ggml_element_size(kv_self.v)*n_state," 1)
patch(ggml/src/ggml-hexagon/ggml-hexagon.cpp "libggml-htp-v%u" "libwhisper-htp-v%u" 1)
