# Usage: cmake -DGGML_CPU_C=<path to ggml-cpu.c> -P patch-ggml-barrier.cmake
#
# ggml's threads wait for each other in a pure busy loop. With the app in the background or the
# screen off, Android moves it to fewer cores than there are threads; the waiting threads then burn
# the time slices the working ones need, and transcription practically stops. After a short spin
# the loop now gives its core away. (OpenMP would do the same, but whisper and llama are separate
# libraries and two static copies of the OpenMP runtime in one process abort the app.)
file(READ "${GGML_CPU_C}" src)
if (src MATCHES "miniichat: yield")
    return()
endif()
set(old "    while (atomic_load_explicit(&tp->n_barrier_passed, memory_order_relaxed) == n_passed) {
        ggml_thread_cpu_relax();
    }")
set(new "    // miniichat: yield after a short spin (fewer cores than threads)
    for (int spins = 0; atomic_load_explicit(&tp->n_barrier_passed, memory_order_relaxed) == n_passed; ++spins) {
        if (spins < 2000) {
            ggml_thread_cpu_relax();
        } else {
            sched_yield();
        }
    }")
string(FIND "${src}" "${old}" at)
if (at EQUAL -1)
    message(FATAL_ERROR "patch-ggml-barrier: wait loop not found in ${GGML_CPU_C}; adapt the patch to this ggml version")
endif()
string(REPLACE "${old}" "${new}" src "${src}")
file(WRITE "${GGML_CPU_C}" "${src}")
