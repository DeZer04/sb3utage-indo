#pragma once

#include <atomic>
#include <cstdint>

#define MKW_RESTRICT __restrict
#if defined(__x86_64__)
#include <immintrin.h>
#elif defined(__aarch64__)
#include <arm_neon.h>
#else
#error "ppc_isa_config.h has no SIMD intrinsics header for this architecture"
#endif

inline constexpr bool MkwStateFreeAbiEnabled(uint32_t) noexcept
{
    return true;
}

#if defined(_WIN32)
#define MKW_PPC_FORCE_INLINE __forceinline
#define MKW_PPC_NO_INLINE __declspec(noinline)
#define MKW_PPC_INTERNAL_CALL __regcall
#else
// __forceinline/__declspec are MS-extension keywords Clang only recognizes when targeting
// Windows (MSVC or mingw); native Linux Clang needs the GNU-attribute spellings instead.
// __regcall has no portable non-Windows equivalent worth chasing here - the extra register
// args it saves matter for the hot PPC interpreter loop on Windows, but plain calls are fine
// elsewhere.
#define MKW_PPC_FORCE_INLINE __attribute__((always_inline)) inline
#define MKW_PPC_NO_INLINE __attribute__((noinline))
#define MKW_PPC_INTERNAL_CALL
#endif
#define MKW_PPC_ALWAYS_INLINE_BODY __attribute__((always_inline))
#define MKW_PPC_COLD __attribute__((cold))

// Single-precision fast paths: fadds/fsubs/fdivs/frsp narrow with a plain float conversion on
// AArch64, and fmuls, the fmadds family and stfs use float arithmetic when every input already is
// exactly a float (ppc_isa_float.h, memory_access.h). They are inlined into every translated
// function, so a toggle per call would cost more than it saves: building with
// -DMKW_FP_SINGLE_FAST=0 keeps the double-precision paths everywhere, for an A/B pair of builds.
#ifndef MKW_FP_SINGLE_FAST
#define MKW_FP_SINGLE_FAST 1
#endif

using MkwStateFreeResult2 = uint64_t __attribute__((ext_vector_type(2)));
