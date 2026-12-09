#pragma once

#include "luxin/pack_v2.hpp"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <list>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include <opencv2/calib3d.hpp>
#include <opencv2/features2d.hpp>
#include <opencv2/imgproc.hpp>

#if defined(__aarch64__)
#include <arm_neon.h>
#if defined(__linux__) || defined(__ANDROID__)
#include <sys/auxv.h>
#include <asm/hwcap.h>
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1UL << 20)
#endif
#endif
#if defined(__clang__)
#define LUXIN_AARCH64_DOTPROD_ATTR __attribute__((target("dotprod")))
#else
#define LUXIN_AARCH64_DOTPROD_ATTR __attribute__((target("+dotprod")))
#endif
#endif

namespace luxin {

namespace pack_v2_simd {

int32_t dotI8_64Scalar(const int8_t* a, const int8_t* b) {
    int32_t acc = 0;
    for (int i = 0; i < 64; ++i) {
        acc += static_cast<int32_t>(a[i]) * static_cast<int32_t>(b[i]);
    }
    return acc;
}

int32_t l2SqU8_128Scalar(const uint8_t* a, const uint8_t* b) {
    int32_t acc = 0;
    for (int i = 0; i < 128; ++i) {
        const int32_t d = static_cast<int32_t>(a[i]) - static_cast<int32_t>(b[i]);
        acc += d * d;
    }
    return acc;
}

#if defined(__aarch64__)

bool hasArmDotProd() {
#if defined(__linux__) || defined(__ANDROID__)
    static const bool supported = (::getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0;
    return supported;
#elif defined(__ARM_FEATURE_DOTPROD)
    return true;
#else
    return false;
#endif
}

int32_t dotI8_64Neon(const int8_t* a, const int8_t* b) {
    int32x4_t acc0 = vdupq_n_s32(0);
    int32x4_t acc1 = vdupq_n_s32(0);
    for (int i = 0; i < 64; i += 16) {
        const int8x16_t va = vld1q_s8(a + i);
        const int8x16_t vb = vld1q_s8(b + i);
        const int16x8_t p_lo = vmull_s8(vget_low_s8(va), vget_low_s8(vb));
        const int16x8_t p_hi = vmull_s8(vget_high_s8(va), vget_high_s8(vb));
        acc0 = vpadalq_s16(acc0, p_lo);
        acc1 = vpadalq_s16(acc1, p_hi);
    }
    return vaddvq_s32(vaddq_s32(acc0, acc1));
}

LUXIN_AARCH64_DOTPROD_ATTR
int32_t dotI8_64DotProd(const int8_t* a, const int8_t* b) {
    int32x4_t acc0 = vdupq_n_s32(0);
    int32x4_t acc1 = vdupq_n_s32(0);
    acc0 = vdotq_s32(acc0, vld1q_s8(a + 0), vld1q_s8(b + 0));
    acc1 = vdotq_s32(acc1, vld1q_s8(a + 16), vld1q_s8(b + 16));
    acc0 = vdotq_s32(acc0, vld1q_s8(a + 32), vld1q_s8(b + 32));
    acc1 = vdotq_s32(acc1, vld1q_s8(a + 48), vld1q_s8(b + 48));
    return vaddvq_s32(vaddq_s32(acc0, acc1));
}

int32_t l2SqU8_128Neon(const uint8_t* a, const uint8_t* b) {
    uint32x4_t acc0 = vdupq_n_u32(0);
    uint32x4_t acc1 = vdupq_n_u32(0);
    for (int i = 0; i < 128; i += 16) {
        const uint8x16_t diff = vabdq_u8(vld1q_u8(a + i), vld1q_u8(b + i));
        const uint8x8_t d_lo = vget_low_u8(diff);
        const uint8x8_t d_hi = vget_high_u8(diff);
        acc0 = vpadalq_u16(acc0, vmull_u8(d_lo, d_lo));
        acc1 = vpadalq_u16(acc1, vmull_u8(d_hi, d_hi));
    }
    return static_cast<int32_t>(vaddvq_u32(vaddq_u32(acc0, acc1)));
}

LUXIN_AARCH64_DOTPROD_ATTR
int32_t l2SqU8_128DotProd(const uint8_t* a, const uint8_t* b) {
    uint32x4_t acc0 = vdupq_n_u32(0);
    uint32x4_t acc1 = vdupq_n_u32(0);
    for (int i = 0; i < 128; i += 32) {
        const uint8x16_t d0 = vabdq_u8(vld1q_u8(a + i), vld1q_u8(b + i));
        const uint8x16_t d1 = vabdq_u8(vld1q_u8(a + i + 16), vld1q_u8(b + i + 16));
        acc0 = vdotq_u32(acc0, d0, d0);
        acc1 = vdotq_u32(acc1, d1, d1);
    }
    return static_cast<int32_t>(vaddvq_u32(vaddq_u32(acc0, acc1)));
}

int32_t dotI8_64(const int8_t* a, const int8_t* b) {
    return hasArmDotProd() ? dotI8_64DotProd(a, b) : dotI8_64Neon(a, b);
}

int32_t l2SqU8_128(const uint8_t* a, const uint8_t* b) {
    return hasArmDotProd() ? l2SqU8_128DotProd(a, b) : l2SqU8_128Neon(a, b);
}

#else

int32_t dotI8_64(const int8_t* a, const int8_t* b) {
    return dotI8_64Scalar(a, b);
}

int32_t l2SqU8_128(const uint8_t* a, const uint8_t* b) {
    return l2SqU8_128Scalar(a, b);
}

#endif

} // namespace pack_v2_simd

namespace pack_v2_detail {

using PackClock = std::chrono::steady_clock;

bool checkRange(uint64_t off, uint64_t len, uint64_t total) {
    return off <= total && len <= total - off;
}

bool checkAligned(uint64_t off, uint64_t align) {
    return (off % align) == 0;
}

struct MappedFile {
    void* data = nullptr;
    size_t size = 0;

    MappedFile() = default;
    ~MappedFile() { close(); }

    MappedFile(const MappedFile&) = delete;
    MappedFile& operator=(const MappedFile&) = delete;

    MappedFile(MappedFile&& other) noexcept : data(other.data), size(other.size) {
        other.data = nullptr;
        other.size = 0;
    }
    MappedFile& operator=(MappedFile&& other) noexcept {
        if (this != &other) {
            close();
            data = other.data;
            size = other.size;
            other.data = nullptr;
            other.size = 0;
        }
        return *this;
    }

    bool openReadOnly(const std::string& path) {
        close();
        const int fd = ::open(path.c_str(), O_RDONLY);
        if (fd < 0) return false;
        struct stat st {};
        if (::fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0) {
            ::close(fd);
            return false;
        }
        const size_t file_size = static_cast<size_t>(st.st_size);
        void* mapped = ::mmap(nullptr, file_size, PROT_READ, MAP_PRIVATE, fd, 0);
        ::close(fd);
        if (mapped == MAP_FAILED) {
            return false;
        }
        data = mapped;
        size = file_size;
        return true;
    }

    void close() {
        if (data != nullptr && size > 0) {
            ::munmap(data, size);
        }
        data = nullptr;
        size = 0;
    }

    const uint8_t* bytes() const { return static_cast<const uint8_t*>(data); }
};

bool readCString(const uint8_t* base, uint64_t strings_off, uint64_t strings_size,
                 uint32_t str_off, std::string& out) {
    if (str_off >= strings_size) return false;
    const char* start = reinterpret_cast<const char*>(base + strings_off + str_off);
    const size_t max_len = static_cast<size_t>(strings_size - str_off);
    const void* nul = std::memchr(start, '\0', max_len);
    if (nul == nullptr) return false;
    out.assign(start, static_cast<const char*>(nul) - start);
    return true;
}

bool isSafeFlatFilename(const std::string& name) {
    if (name.empty() || name.size() > 128 || name == ".") return false;
    if (name.find("..") != std::string::npos) return false;
    for (unsigned char c : name) {
        const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                        (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-';
        if (!ok) return false;
    }
    return true;
}

inline int32_t dotI8_64(const int8_t* a, const int8_t* b) {
    return pack_v2_simd::dotI8_64(a, b);
}

inline int32_t norm2I8_64(const int8_t* a) {
    return pack_v2_simd::dotI8_64(a, a);
}

inline int32_t l2SqU8_128(const uint8_t* a, const uint8_t* b) {
    return pack_v2_simd::l2SqU8_128(a, b);
}

struct MatchItem {
    int q;
    int r;
    int32_t d2;
};

struct AnnHit {
    int32_t d2;
    uint32_t idx;
};

struct Best2State {
    int32_t best1 = std::numeric_limits<int32_t>::max();
    int32_t best2 = std::numeric_limits<int32_t>::max();
    int best_r = -1;
};

template <typename DotFn>
void matchSingleWindowI8_64Impl(
    const int8_t* q_i8,
    const int32_t* q_n2,
    size_t n_q,
    const int8_t* const* ref_descs,
    const int32_t* ref_n2,
    size_t n_r,
    std::vector<MatchItem>& good,
    DotFn&& dot_fn
) {
    good.clear();
    good.reserve(n_q);
    for (size_t qi = 0; qi < n_q; ++qi) {
        const int8_t* qp = q_i8 + qi * 64;
        const int32_t qn = q_n2[qi];
        int32_t best1 = std::numeric_limits<int32_t>::max();
        int32_t best2 = std::numeric_limits<int32_t>::max();
        int best_r = -1;
        for (size_t ri = 0; ri < n_r; ++ri) {
            const int32_t d2 = qn + ref_n2[ri] - 2 * dot_fn(qp, ref_descs[ri]);
            if (d2 < best1) {
                best2 = best1;
                best1 = d2;
                best_r = static_cast<int>(ri);
            } else if (d2 < best2) {
                best2 = d2;
            }
        }
        if (best_r >= 0 && best2 > 0 &&
            static_cast<int64_t>(best1) * 25 < static_cast<int64_t>(best2) * 16) {
            good.push_back({static_cast<int>(qi), best_r, best1});
        }
    }
}

#if defined(__aarch64__)

LUXIN_AARCH64_DOTPROD_ATTR
void matchSingleWindowI8_64DotProd(
    const int8_t* q_i8,
    const int32_t* q_n2,
    size_t n_q,
    const int8_t* const* ref_descs,
    const int32_t* ref_n2,
    size_t n_r,
    std::vector<MatchItem>& good
) {
    good.clear();
    good.reserve(n_q);
    auto updateBest = [](int32_t d2, int ri, int32_t& b1, int32_t& b2, int& br) {
        if (d2 < b1) {
            b2 = b1;
            b1 = d2;
            br = ri;
        } else if (d2 < b2) {
            b2 = d2;
        }
    };
    auto emitIfGood = [&](size_t qi, int32_t b1, int32_t b2, int br) {
        if (br >= 0 && b2 > 0 && static_cast<int64_t>(b1) * 25 < static_cast<int64_t>(b2) * 16) {
            good.push_back({static_cast<int>(qi), br, b1});
        }
    };

    size_t qi = 0;
    for (; qi + 4 <= n_q; qi += 4) {
        const int8_t* qp0 = q_i8 + (qi + 0) * 64;
        const int8_t* qp1 = q_i8 + (qi + 1) * 64;
        const int8_t* qp2 = q_i8 + (qi + 2) * 64;
        const int8_t* qp3 = q_i8 + (qi + 3) * 64;
        const int8x16_t q0_0 = vld1q_s8(qp0 + 0), q0_1 = vld1q_s8(qp0 + 16), q0_2 = vld1q_s8(qp0 + 32), q0_3 = vld1q_s8(qp0 + 48);
        const int8x16_t q1_0 = vld1q_s8(qp1 + 0), q1_1 = vld1q_s8(qp1 + 16), q1_2 = vld1q_s8(qp1 + 32), q1_3 = vld1q_s8(qp1 + 48);
        const int8x16_t q2_0 = vld1q_s8(qp2 + 0), q2_1 = vld1q_s8(qp2 + 16), q2_2 = vld1q_s8(qp2 + 32), q2_3 = vld1q_s8(qp2 + 48);
        const int8x16_t q3_0 = vld1q_s8(qp3 + 0), q3_1 = vld1q_s8(qp3 + 16), q3_2 = vld1q_s8(qp3 + 32), q3_3 = vld1q_s8(qp3 + 48);
        const int32_t qn0 = q_n2[qi + 0], qn1 = q_n2[qi + 1], qn2 = q_n2[qi + 2], qn3 = q_n2[qi + 3];
        int32_t b1_0 = std::numeric_limits<int32_t>::max(), b2_0 = b1_0; int br_0 = -1;
        int32_t b1_1 = std::numeric_limits<int32_t>::max(), b2_1 = b1_1; int br_1 = -1;
        int32_t b1_2 = std::numeric_limits<int32_t>::max(), b2_2 = b1_2; int br_2 = -1;
        int32_t b1_3 = std::numeric_limits<int32_t>::max(), b2_3 = b1_3; int br_3 = -1;
        for (size_t ri = 0; ri < n_r; ++ri) {
            const int8_t* rp = ref_descs[ri];
            const int8x16_t r0 = vld1q_s8(rp + 0);
            const int8x16_t r1 = vld1q_s8(rp + 16);
            const int8x16_t r2 = vld1q_s8(rp + 32);
            const int8x16_t r3 = vld1q_s8(rp + 48);
            int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
            a0 = vdotq_s32(a0, q0_0, r0); a1 = vdotq_s32(a1, q1_0, r0); a2 = vdotq_s32(a2, q2_0, r0); a3 = vdotq_s32(a3, q3_0, r0);
            a0 = vdotq_s32(a0, q0_1, r1); a1 = vdotq_s32(a1, q1_1, r1); a2 = vdotq_s32(a2, q2_1, r1); a3 = vdotq_s32(a3, q3_1, r1);
            a0 = vdotq_s32(a0, q0_2, r2); a1 = vdotq_s32(a1, q1_2, r2); a2 = vdotq_s32(a2, q2_2, r2); a3 = vdotq_s32(a3, q3_2, r2);
            a0 = vdotq_s32(a0, q0_3, r3); a1 = vdotq_s32(a1, q1_3, r3); a2 = vdotq_s32(a2, q2_3, r3); a3 = vdotq_s32(a3, q3_3, r3);
            const int32x4_t dots = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
            const int32_t rn = ref_n2[ri];
            const int r_idx = static_cast<int>(ri);
            updateBest(qn0 + rn - 2 * vgetq_lane_s32(dots, 0), r_idx, b1_0, b2_0, br_0);
            updateBest(qn1 + rn - 2 * vgetq_lane_s32(dots, 1), r_idx, b1_1, b2_1, br_1);
            updateBest(qn2 + rn - 2 * vgetq_lane_s32(dots, 2), r_idx, b1_2, b2_2, br_2);
            updateBest(qn3 + rn - 2 * vgetq_lane_s32(dots, 3), r_idx, b1_3, b2_3, br_3);
        }
        emitIfGood(qi + 0, b1_0, b2_0, br_0);
        emitIfGood(qi + 1, b1_1, b2_1, br_1);
        emitIfGood(qi + 2, b1_2, b2_2, br_2);
        emitIfGood(qi + 3, b1_3, b2_3, br_3);
    }
    for (; qi < n_q; ++qi) {
        const int8_t* qp = q_i8 + qi * 64;
        const int8x16_t qa0 = vld1q_s8(qp + 0);
        const int8x16_t qa1 = vld1q_s8(qp + 16);
        const int8x16_t qa2 = vld1q_s8(qp + 32);
        const int8x16_t qa3 = vld1q_s8(qp + 48);
        const int32_t qn = q_n2[qi];
        int32_t best1 = std::numeric_limits<int32_t>::max();
        int32_t best2 = std::numeric_limits<int32_t>::max();
        int best_r = -1;
        for (size_t ri = 0; ri < n_r; ++ri) {
            const int8_t* rp = ref_descs[ri];
            int32x4_t acc0 = vdupq_n_s32(0);
            int32x4_t acc1 = vdupq_n_s32(0);
            acc0 = vdotq_s32(acc0, qa0, vld1q_s8(rp + 0));
            acc1 = vdotq_s32(acc1, qa1, vld1q_s8(rp + 16));
            acc0 = vdotq_s32(acc0, qa2, vld1q_s8(rp + 32));
            acc1 = vdotq_s32(acc1, qa3, vld1q_s8(rp + 48));
            const int32_t dot = vaddvq_s32(vaddq_s32(acc0, acc1));
            updateBest(qn + ref_n2[ri] - 2 * dot, static_cast<int>(ri), best1, best2, best_r);
        }
        emitIfGood(qi, best1, best2, best_r);
    }
}

void matchSingleWindowI8_64Neon(
    const int8_t* q_i8,
    const int32_t* q_n2,
    size_t n_q,
    const int8_t* const* ref_descs,
    const int32_t* ref_n2,
    size_t n_r,
    std::vector<MatchItem>& good
) {
    good.clear();
    good.reserve(n_q);
    for (size_t qi = 0; qi < n_q; ++qi) {
        const int8_t* qp = q_i8 + qi * 64;
        const int8x16_t qa0 = vld1q_s8(qp + 0);
        const int8x16_t qa1 = vld1q_s8(qp + 16);
        const int8x16_t qa2 = vld1q_s8(qp + 32);
        const int8x16_t qa3 = vld1q_s8(qp + 48);
        const int32_t qn = q_n2[qi];
        int32_t best1 = std::numeric_limits<int32_t>::max();
        int32_t best2 = std::numeric_limits<int32_t>::max();
        int best_r = -1;
        for (size_t ri = 0; ri < n_r; ++ri) {
            const int8_t* rp = ref_descs[ri];
            const int8x16_t rb0 = vld1q_s8(rp + 0);
            const int8x16_t rb1 = vld1q_s8(rp + 16);
            const int8x16_t rb2 = vld1q_s8(rp + 32);
            const int8x16_t rb3 = vld1q_s8(rp + 48);
            int32x4_t acc0 = vpaddlq_s16(vmull_s8(vget_low_s8(qa0), vget_low_s8(rb0)));
            int32x4_t acc1 = vpaddlq_s16(vmull_s8(vget_high_s8(qa0), vget_high_s8(rb0)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa1), vget_low_s8(rb1)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa1), vget_high_s8(rb1)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa2), vget_low_s8(rb2)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa2), vget_high_s8(rb2)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa3), vget_low_s8(rb3)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa3), vget_high_s8(rb3)));
            const int32_t dot = vaddvq_s32(vaddq_s32(acc0, acc1));
            const int32_t d2 = qn + ref_n2[ri] - 2 * dot;
            if (d2 < best1) {
                best2 = best1;
                best1 = d2;
                best_r = static_cast<int>(ri);
            } else if (d2 < best2) {
                best2 = d2;
            }
        }
        if (best_r >= 0 && best2 > 0 &&
            static_cast<int64_t>(best1) * 25 < static_cast<int64_t>(best2) * 16) {
            good.push_back({static_cast<int>(qi), best_r, best1});
        }
    }
}

LUXIN_AARCH64_DOTPROD_ATTR
void matchMultiWindowI8_64DotProd(
    const int8_t* q_i8,
    const int32_t* q_n2,
    size_t n_q,
    const int8_t* const* union_descs,
    const int32_t* union_n2,
    const uint64_t* union_masks,
    size_t n_u,
    int num_windows,
    uint64_t active_mask,
    std::vector<MatchItem>* good_out
) {
    Best2State st0[64], st1[64], st2[64], st3[64];
    for (int k = 0; k < num_windows; ++k) {
        if ((active_mask & (1ULL << k)) != 0) good_out[k].reserve(n_q);
    }
    auto updateSt = [](Best2State& s, int32_t d2, int ui) {
        if (d2 < s.best1) {
            s.best2 = s.best1;
            s.best1 = d2;
            s.best_r = ui;
        } else if (d2 < s.best2) {
            s.best2 = d2;
        }
    };
    auto emitSt = [&](size_t qi, const Best2State* st) {
        uint64_t am = active_mask;
        while (am != 0) {
            const int k = __builtin_ctzll(am);
            am &= (am - 1);
            const auto& s = st[k];
            if (s.best_r >= 0 && s.best2 > 0 &&
                static_cast<int64_t>(s.best1) * 25 < static_cast<int64_t>(s.best2) * 16) {
                good_out[k].push_back({static_cast<int>(qi), s.best_r, s.best1});
            }
        }
    };

    size_t qi = 0;
    for (; qi + 4 <= n_q; qi += 4) {
        const int8_t* qp0 = q_i8 + (qi + 0) * 64;
        const int8_t* qp1 = q_i8 + (qi + 1) * 64;
        const int8_t* qp2 = q_i8 + (qi + 2) * 64;
        const int8_t* qp3 = q_i8 + (qi + 3) * 64;
        const int8x16_t q0_0 = vld1q_s8(qp0 + 0), q0_1 = vld1q_s8(qp0 + 16), q0_2 = vld1q_s8(qp0 + 32), q0_3 = vld1q_s8(qp0 + 48);
        const int8x16_t q1_0 = vld1q_s8(qp1 + 0), q1_1 = vld1q_s8(qp1 + 16), q1_2 = vld1q_s8(qp1 + 32), q1_3 = vld1q_s8(qp1 + 48);
        const int8x16_t q2_0 = vld1q_s8(qp2 + 0), q2_1 = vld1q_s8(qp2 + 16), q2_2 = vld1q_s8(qp2 + 32), q2_3 = vld1q_s8(qp2 + 48);
        const int8x16_t q3_0 = vld1q_s8(qp3 + 0), q3_1 = vld1q_s8(qp3 + 16), q3_2 = vld1q_s8(qp3 + 32), q3_3 = vld1q_s8(qp3 + 48);
        const int32_t qn0 = q_n2[qi + 0], qn1 = q_n2[qi + 1], qn2 = q_n2[qi + 2], qn3 = q_n2[qi + 3];
        for (int k = 0; k < num_windows; ++k) {
            st0[k] = Best2State{};
            st1[k] = Best2State{};
            st2[k] = Best2State{};
            st3[k] = Best2State{};
        }
        for (size_t ui = 0; ui < n_u; ++ui) {
            uint64_t m = union_masks[ui] & active_mask;
            if (m == 0) continue;
            const int8_t* rp = union_descs[ui];
            const int8x16_t r0 = vld1q_s8(rp + 0);
            const int8x16_t r1 = vld1q_s8(rp + 16);
            const int8x16_t r2 = vld1q_s8(rp + 32);
            const int8x16_t r3 = vld1q_s8(rp + 48);
            int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
            a0 = vdotq_s32(a0, q0_0, r0); a1 = vdotq_s32(a1, q1_0, r0); a2 = vdotq_s32(a2, q2_0, r0); a3 = vdotq_s32(a3, q3_0, r0);
            a0 = vdotq_s32(a0, q0_1, r1); a1 = vdotq_s32(a1, q1_1, r1); a2 = vdotq_s32(a2, q2_1, r1); a3 = vdotq_s32(a3, q3_1, r1);
            a0 = vdotq_s32(a0, q0_2, r2); a1 = vdotq_s32(a1, q1_2, r2); a2 = vdotq_s32(a2, q2_2, r2); a3 = vdotq_s32(a3, q3_2, r2);
            a0 = vdotq_s32(a0, q0_3, r3); a1 = vdotq_s32(a1, q1_3, r3); a2 = vdotq_s32(a2, q2_3, r3); a3 = vdotq_s32(a3, q3_3, r3);
            const int32x4_t dots = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
            const int32_t rn = union_n2[ui];
            const int32_t d0 = qn0 + rn - 2 * vgetq_lane_s32(dots, 0);
            const int32_t d1 = qn1 + rn - 2 * vgetq_lane_s32(dots, 1);
            const int32_t d2 = qn2 + rn - 2 * vgetq_lane_s32(dots, 2);
            const int32_t d3 = qn3 + rn - 2 * vgetq_lane_s32(dots, 3);
            const int u_idx = static_cast<int>(ui);
            while (m != 0) {
                const int k = __builtin_ctzll(m);
                m &= (m - 1);
                updateSt(st0[k], d0, u_idx);
                updateSt(st1[k], d1, u_idx);
                updateSt(st2[k], d2, u_idx);
                updateSt(st3[k], d3, u_idx);
            }
        }
        emitSt(qi + 0, st0);
        emitSt(qi + 1, st1);
        emitSt(qi + 2, st2);
        emitSt(qi + 3, st3);
    }
    for (; qi < n_q; ++qi) {
        const int8_t* qp = q_i8 + qi * 64;
        const int8x16_t qa0 = vld1q_s8(qp + 0);
        const int8x16_t qa1 = vld1q_s8(qp + 16);
        const int8x16_t qa2 = vld1q_s8(qp + 32);
        const int8x16_t qa3 = vld1q_s8(qp + 48);
        const int32_t qn = q_n2[qi];
        for (int k = 0; k < num_windows; ++k) st0[k] = Best2State{};
        for (size_t ui = 0; ui < n_u; ++ui) {
            uint64_t m = union_masks[ui] & active_mask;
            if (m == 0) continue;
            const int8_t* rp = union_descs[ui];
            int32x4_t acc0 = vdupq_n_s32(0);
            int32x4_t acc1 = vdupq_n_s32(0);
            acc0 = vdotq_s32(acc0, qa0, vld1q_s8(rp + 0));
            acc1 = vdotq_s32(acc1, qa1, vld1q_s8(rp + 16));
            acc0 = vdotq_s32(acc0, qa2, vld1q_s8(rp + 32));
            acc1 = vdotq_s32(acc1, qa3, vld1q_s8(rp + 48));
            const int32_t dot = vaddvq_s32(vaddq_s32(acc0, acc1));
            const int32_t d2 = qn + union_n2[ui] - 2 * dot;
            const int u_idx = static_cast<int>(ui);
            while (m != 0) {
                const int k = __builtin_ctzll(m);
                m &= (m - 1);
                updateSt(st0[k], d2, u_idx);
            }
        }
        emitSt(qi, st0);
    }
}

void matchMultiWindowI8_64Neon(
    const int8_t* q_i8,
    const int32_t* q_n2,
    size_t n_q,
    const int8_t* const* union_descs,
    const int32_t* union_n2,
    const uint64_t* union_masks,
    size_t n_u,
    int num_windows,
    uint64_t active_mask,
    std::vector<MatchItem>* good_out
) {
    Best2State st[64];
    for (int k = 0; k < num_windows; ++k) {
        if ((active_mask & (1ULL << k)) != 0) good_out[k].reserve(n_q);
    }
    for (size_t qi = 0; qi < n_q; ++qi) {
        const int8_t* qp = q_i8 + qi * 64;
        const int8x16_t qa0 = vld1q_s8(qp + 0);
        const int8x16_t qa1 = vld1q_s8(qp + 16);
        const int8x16_t qa2 = vld1q_s8(qp + 32);
        const int8x16_t qa3 = vld1q_s8(qp + 48);
        const int32_t qn = q_n2[qi];
        for (int k = 0; k < num_windows; ++k) st[k] = Best2State{};
        for (size_t ui = 0; ui < n_u; ++ui) {
            uint64_t m = union_masks[ui] & active_mask;
            if (m == 0) continue;
            const int8_t* rp = union_descs[ui];
            const int8x16_t rb0 = vld1q_s8(rp + 0);
            const int8x16_t rb1 = vld1q_s8(rp + 16);
            const int8x16_t rb2 = vld1q_s8(rp + 32);
            const int8x16_t rb3 = vld1q_s8(rp + 48);
            int32x4_t acc0 = vpaddlq_s16(vmull_s8(vget_low_s8(qa0), vget_low_s8(rb0)));
            int32x4_t acc1 = vpaddlq_s16(vmull_s8(vget_high_s8(qa0), vget_high_s8(rb0)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa1), vget_low_s8(rb1)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa1), vget_high_s8(rb1)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa2), vget_low_s8(rb2)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa2), vget_high_s8(rb2)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa3), vget_low_s8(rb3)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa3), vget_high_s8(rb3)));
            const int32_t dot = vaddvq_s32(vaddq_s32(acc0, acc1));
            const int32_t d2 = qn + union_n2[ui] - 2 * dot;
            while (m != 0) {
                const int k = __builtin_ctzll(m);
                m &= (m - 1);
                auto& s = st[k];
                if (d2 < s.best1) {
                    s.best2 = s.best1;
                    s.best1 = d2;
                    s.best_r = static_cast<int>(ui);
                } else if (d2 < s.best2) {
                    s.best2 = d2;
                }
            }
        }
        uint64_t am = active_mask;
        while (am != 0) {
            const int k = __builtin_ctzll(am);
            am &= (am - 1);
            const auto& s = st[k];
            if (s.best_r >= 0 && s.best2 > 0 &&
                static_cast<int64_t>(s.best1) * 25 < static_cast<int64_t>(s.best2) * 16) {
                good_out[k].push_back({static_cast<int>(qi), s.best_r, s.best1});
            }
        }
    }
}

LUXIN_AARCH64_DOTPROD_ATTR
void probeIvfListDotProd(
    const std::vector<int>& qs,
    const int8_t* q_i8,
    const int32_t* q_n2,
    const int8_t* ivf_desc,
    const int32_t* ivf_n2,
    uint32_t s,
    uint32_t len,
    int topk_eff,
    std::vector<std::vector<AnnHit>>& q_hits
) {
    for (int qi : qs) {
        const int8_t* qp = q_i8 + static_cast<size_t>(qi) * 64;
        const int8x16_t qa0 = vld1q_s8(qp + 0);
        const int8x16_t qa1 = vld1q_s8(qp + 16);
        const int8x16_t qa2 = vld1q_s8(qp + 32);
        const int8x16_t qa3 = vld1q_s8(qp + 48);
        const int32_t qn = q_n2[static_cast<size_t>(qi)];
        auto& hits = q_hits[qi];
        for (uint32_t j = 0; j < len; ++j) {
            const uint32_t idx = s + j;
            const int8_t* rp = ivf_desc + static_cast<size_t>(idx) * 64;
            int32x4_t acc0 = vdupq_n_s32(0);
            int32x4_t acc1 = vdupq_n_s32(0);
            acc0 = vdotq_s32(acc0, qa0, vld1q_s8(rp + 0));
            acc1 = vdotq_s32(acc1, qa1, vld1q_s8(rp + 16));
            acc0 = vdotq_s32(acc0, qa2, vld1q_s8(rp + 32));
            acc1 = vdotq_s32(acc1, qa3, vld1q_s8(rp + 48));
            const int32_t dot = vaddvq_s32(vaddq_s32(acc0, acc1));
            const int32_t d2 = qn + ivf_n2[idx] - 2 * dot;
            if (static_cast<int>(hits.size()) < topk_eff) {
                hits.push_back({d2, idx});
                if (static_cast<int>(hits.size()) == topk_eff) {
                    std::make_heap(hits.begin(), hits.end(),
                                   [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                }
            } else if (d2 < hits.front().d2) {
                std::pop_heap(hits.begin(), hits.end(),
                              [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                hits.back() = {d2, idx};
                std::push_heap(hits.begin(), hits.end(),
                               [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
            }
        }
    }
}

void probeIvfListNeon(
    const std::vector<int>& qs,
    const int8_t* q_i8,
    const int32_t* q_n2,
    const int8_t* ivf_desc,
    const int32_t* ivf_n2,
    uint32_t s,
    uint32_t len,
    int topk_eff,
    std::vector<std::vector<AnnHit>>& q_hits
) {
    for (int qi : qs) {
        const int8_t* qp = q_i8 + static_cast<size_t>(qi) * 64;
        const int8x16_t qa0 = vld1q_s8(qp + 0);
        const int8x16_t qa1 = vld1q_s8(qp + 16);
        const int8x16_t qa2 = vld1q_s8(qp + 32);
        const int8x16_t qa3 = vld1q_s8(qp + 48);
        const int32_t qn = q_n2[static_cast<size_t>(qi)];
        auto& hits = q_hits[qi];
        for (uint32_t j = 0; j < len; ++j) {
            const uint32_t idx = s + j;
            const int8_t* rp = ivf_desc + static_cast<size_t>(idx) * 64;
            const int8x16_t rb0 = vld1q_s8(rp + 0);
            const int8x16_t rb1 = vld1q_s8(rp + 16);
            const int8x16_t rb2 = vld1q_s8(rp + 32);
            const int8x16_t rb3 = vld1q_s8(rp + 48);
            int32x4_t acc0 = vpaddlq_s16(vmull_s8(vget_low_s8(qa0), vget_low_s8(rb0)));
            int32x4_t acc1 = vpaddlq_s16(vmull_s8(vget_high_s8(qa0), vget_high_s8(rb0)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa1), vget_low_s8(rb1)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa1), vget_high_s8(rb1)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa2), vget_low_s8(rb2)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa2), vget_high_s8(rb2)));
            acc0 = vpadalq_s16(acc0, vmull_s8(vget_low_s8(qa3), vget_low_s8(rb3)));
            acc1 = vpadalq_s16(acc1, vmull_s8(vget_high_s8(qa3), vget_high_s8(rb3)));
            const int32_t dot = vaddvq_s32(vaddq_s32(acc0, acc1));
            const int32_t d2 = qn + ivf_n2[idx] - 2 * dot;
            if (static_cast<int>(hits.size()) < topk_eff) {
                hits.push_back({d2, idx});
                if (static_cast<int>(hits.size()) == topk_eff) {
                    std::make_heap(hits.begin(), hits.end(),
                                   [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                }
            } else if (d2 < hits.front().d2) {
                std::pop_heap(hits.begin(), hits.end(),
                              [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                hits.back() = {d2, idx};
                std::push_heap(hits.begin(), hits.end(),
                               [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
            }
        }
    }
}

LUXIN_AARCH64_DOTPROD_ATTR
void matchMinimapLayerU8_128DotProd(
    const uint8_t* q_u8,
    size_t n_q,
    const std::vector<std::pair<cv::Point2f, const uint8_t*>>& rfeats,
    std::vector<MatchItem>& good
) {
    good.clear();
    good.reserve(n_q);
    const size_t n_r = rfeats.size();
    auto updateBest = [](int32_t d2, int ri, int32_t& b1, int32_t& b2, int& br) {
        if (d2 < b1) {
            b2 = b1;
            b1 = d2;
            br = ri;
        } else if (d2 < b2) {
            b2 = d2;
        }
    };
    auto emitIfGood = [&](size_t qi, int32_t b1, int32_t b2, int br) {
        if (br >= 0 && b2 > 0 && static_cast<int64_t>(b1) * 25 < static_cast<int64_t>(b2) * 16) {
            good.push_back({static_cast<int>(qi), br, b1});
        }
    };

    size_t qi = 0;
    for (; qi + 2 <= n_q; qi += 2) {
        const uint8_t* qa = q_u8 + (qi + 0) * 128;
        const uint8_t* qb = q_u8 + (qi + 1) * 128;
        const uint8x16_t qa0 = vld1q_u8(qa + 0), qa1 = vld1q_u8(qa + 16), qa2 = vld1q_u8(qa + 32), qa3 = vld1q_u8(qa + 48);
        const uint8x16_t qa4 = vld1q_u8(qa + 64), qa5 = vld1q_u8(qa + 80), qa6 = vld1q_u8(qa + 96), qa7 = vld1q_u8(qa + 112);
        const uint8x16_t qb0 = vld1q_u8(qb + 0), qb1 = vld1q_u8(qb + 16), qb2 = vld1q_u8(qb + 32), qb3 = vld1q_u8(qb + 48);
        const uint8x16_t qb4 = vld1q_u8(qb + 64), qb5 = vld1q_u8(qb + 80), qb6 = vld1q_u8(qb + 96), qb7 = vld1q_u8(qb + 112);
        int32_t b1a = std::numeric_limits<int32_t>::max(), b2a = b1a; int bra = -1;
        int32_t b1b = std::numeric_limits<int32_t>::max(), b2b = b1b; int brb = -1;
        for (size_t ri = 0; ri < n_r; ++ri) {
            const uint8_t* rp = rfeats[ri].second;
            uint32x4_t accA = vdupq_n_u32(0), accB = vdupq_n_u32(0);
#define LUXIN_MM_STEP16(VA, VB, OFF)                                     \
    do {                                                                 \
        const uint8x16_t rv_ = vld1q_u8(rp + (OFF));                     \
        const uint8x16_t da_ = vabdq_u8((VA), rv_);                      \
        const uint8x16_t db_ = vabdq_u8((VB), rv_);                      \
        accA = vdotq_u32(accA, da_, da_);                                \
        accB = vdotq_u32(accB, db_, db_);                                \
    } while (0)
            LUXIN_MM_STEP16(qa0, qb0, 0);
            LUXIN_MM_STEP16(qa1, qb1, 16);
            LUXIN_MM_STEP16(qa2, qb2, 32);
            LUXIN_MM_STEP16(qa3, qb3, 48);
            LUXIN_MM_STEP16(qa4, qb4, 64);
            LUXIN_MM_STEP16(qa5, qb5, 80);
            LUXIN_MM_STEP16(qa6, qb6, 96);
            LUXIN_MM_STEP16(qa7, qb7, 112);
#undef LUXIN_MM_STEP16
            const uint32x4_t p = vpaddq_u32(accA, accB);
            const uint32x4_t s = vpaddq_u32(p, p);
            const int r_idx = static_cast<int>(ri);
            updateBest(static_cast<int32_t>(vgetq_lane_u32(s, 0)), r_idx, b1a, b2a, bra);
            updateBest(static_cast<int32_t>(vgetq_lane_u32(s, 1)), r_idx, b1b, b2b, brb);
        }
        emitIfGood(qi + 0, b1a, b2a, bra);
        emitIfGood(qi + 1, b1b, b2b, brb);
    }
    for (; qi < n_q; ++qi) {
        const uint8_t* qp = q_u8 + qi * 128;
        const uint8x16_t q0 = vld1q_u8(qp + 0), q1 = vld1q_u8(qp + 16), q2 = vld1q_u8(qp + 32), q3 = vld1q_u8(qp + 48);
        const uint8x16_t q4 = vld1q_u8(qp + 64), q5 = vld1q_u8(qp + 80), q6 = vld1q_u8(qp + 96), q7 = vld1q_u8(qp + 112);
        int32_t best1 = std::numeric_limits<int32_t>::max(), best2 = best1;
        int best_r = -1;
        for (size_t ri = 0; ri < n_r; ++ri) {
            const uint8_t* rp = rfeats[ri].second;
            uint32x4_t acc0 = vdupq_n_u32(0), acc1 = vdupq_n_u32(0);
            const uint8x16_t d0 = vabdq_u8(q0, vld1q_u8(rp + 0));
            const uint8x16_t d1 = vabdq_u8(q1, vld1q_u8(rp + 16));
            acc0 = vdotq_u32(acc0, d0, d0); acc1 = vdotq_u32(acc1, d1, d1);
            const uint8x16_t d2v = vabdq_u8(q2, vld1q_u8(rp + 32));
            const uint8x16_t d3 = vabdq_u8(q3, vld1q_u8(rp + 48));
            acc0 = vdotq_u32(acc0, d2v, d2v); acc1 = vdotq_u32(acc1, d3, d3);
            const uint8x16_t d4 = vabdq_u8(q4, vld1q_u8(rp + 64));
            const uint8x16_t d5 = vabdq_u8(q5, vld1q_u8(rp + 80));
            acc0 = vdotq_u32(acc0, d4, d4); acc1 = vdotq_u32(acc1, d5, d5);
            const uint8x16_t d6 = vabdq_u8(q6, vld1q_u8(rp + 96));
            const uint8x16_t d7 = vabdq_u8(q7, vld1q_u8(rp + 112));
            acc0 = vdotq_u32(acc0, d6, d6); acc1 = vdotq_u32(acc1, d7, d7);
            updateBest(static_cast<int32_t>(vaddvq_u32(vaddq_u32(acc0, acc1))), static_cast<int>(ri), best1, best2, best_r);
        }
        emitIfGood(qi, best1, best2, best_r);
    }
}

void matchMinimapLayerU8_128Neon(
    const uint8_t* q_u8,
    size_t n_q,
    const std::vector<std::pair<cv::Point2f, const uint8_t*>>& rfeats,
    std::vector<MatchItem>& good
) {
    good.clear();
    good.reserve(n_q);
    const size_t n_r = rfeats.size();
    for (size_t qi = 0; qi < n_q; ++qi) {
        const uint8_t* qp = q_u8 + qi * 128;
        const uint8x16_t q0 = vld1q_u8(qp + 0);
        const uint8x16_t q1 = vld1q_u8(qp + 16);
        const uint8x16_t q2 = vld1q_u8(qp + 32);
        const uint8x16_t q3 = vld1q_u8(qp + 48);
        const uint8x16_t q4 = vld1q_u8(qp + 64);
        const uint8x16_t q5 = vld1q_u8(qp + 80);
        const uint8x16_t q6 = vld1q_u8(qp + 96);
        const uint8x16_t q7 = vld1q_u8(qp + 112);
        int32_t best1 = std::numeric_limits<int32_t>::max();
        int32_t best2 = std::numeric_limits<int32_t>::max();
        int best_r = -1;
        for (size_t ri = 0; ri < n_r; ++ri) {
            const uint8_t* rp = rfeats[ri].second;
            uint32x4_t acc0 = vdupq_n_u32(0);
            uint32x4_t acc1 = vdupq_n_u32(0);
            auto accum = [&](uint8x16_t qv, const uint8_t* rptr) {
                const uint8x16_t diff = vabdq_u8(qv, vld1q_u8(rptr));
                const uint8x8_t lo = vget_low_u8(diff);
                const uint8x8_t hi = vget_high_u8(diff);
                acc0 = vpadalq_u16(acc0, vmull_u8(lo, lo));
                acc1 = vpadalq_u16(acc1, vmull_u8(hi, hi));
            };
            accum(q0, rp + 0);
            accum(q1, rp + 16);
            accum(q2, rp + 32);
            accum(q3, rp + 48);
            accum(q4, rp + 64);
            accum(q5, rp + 80);
            accum(q6, rp + 96);
            accum(q7, rp + 112);
            const int32_t d2 = static_cast<int32_t>(vaddvq_u32(vaddq_u32(acc0, acc1)));
            if (d2 < best1) {
                best2 = best1;
                best1 = d2;
                best_r = static_cast<int>(ri);
            } else if (d2 < best2) {
                best2 = d2;
            }
        }
        if (best_r >= 0 && best2 > 0 &&
            static_cast<int64_t>(best1) * 25 < static_cast<int64_t>(best2) * 16) {
            good.push_back({static_cast<int>(qi), best_r, best1});
        }
    }
}

#endif // __aarch64__

void matchSingleWindowI8_64(
    const int8_t* q_i8,
    const int32_t* q_n2,
    size_t n_q,
    const int8_t* const* ref_descs,
    const int32_t* ref_n2,
    size_t n_r,
    std::vector<MatchItem>& good
) {
#if defined(__aarch64__)
    if (pack_v2_simd::hasArmDotProd()) {
        matchSingleWindowI8_64DotProd(q_i8, q_n2, n_q, ref_descs, ref_n2, n_r, good);
    } else {
        matchSingleWindowI8_64Neon(q_i8, q_n2, n_q, ref_descs, ref_n2, n_r, good);
    }
#else
    matchSingleWindowI8_64Impl(q_i8, q_n2, n_q, ref_descs, ref_n2, n_r, good, pack_v2_simd::dotI8_64Scalar);
#endif
}

void matchMultiWindowI8_64(
    const int8_t* q_i8,
    const int32_t* q_n2,
    size_t n_q,
    const int8_t* const* union_descs,
    const int32_t* union_n2,
    const uint64_t* union_masks,
    size_t n_u,
    int num_windows,
    uint64_t active_mask,
    std::vector<MatchItem>* good_out
) {
#if defined(__aarch64__)
    if (pack_v2_simd::hasArmDotProd()) {
        matchMultiWindowI8_64DotProd(
            q_i8, q_n2, n_q, union_descs, union_n2, union_masks, n_u, num_windows, active_mask, good_out);
    } else {
        matchMultiWindowI8_64Neon(
            q_i8, q_n2, n_q, union_descs, union_n2, union_masks, n_u, num_windows, active_mask, good_out);
    }
#else
    Best2State st[64];
    for (int k = 0; k < num_windows; ++k) {
        if ((active_mask & (1ULL << k)) != 0) good_out[k].reserve(n_q);
    }
    for (size_t qi = 0; qi < n_q; ++qi) {
        const int8_t* qp = q_i8 + qi * 64;
        const int32_t qn = q_n2[qi];
        for (int k = 0; k < num_windows; ++k) st[k] = Best2State{};
        for (size_t ui = 0; ui < n_u; ++ui) {
            uint64_t m = union_masks[ui] & active_mask;
            if (m == 0) continue;
            const int32_t d2 = qn + union_n2[ui] - 2 * pack_v2_simd::dotI8_64Scalar(qp, union_descs[ui]);
            while (m != 0) {
                const int k = __builtin_ctzll(m);
                m &= (m - 1);
                auto& s = st[k];
                if (d2 < s.best1) {
                    s.best2 = s.best1;
                    s.best1 = d2;
                    s.best_r = static_cast<int>(ui);
                } else if (d2 < s.best2) {
                    s.best2 = d2;
                }
            }
        }
        uint64_t am = active_mask;
        while (am != 0) {
            const int k = __builtin_ctzll(am);
            am &= (am - 1);
            const auto& s = st[k];
            if (s.best_r >= 0 && s.best2 > 0 &&
                static_cast<int64_t>(s.best1) * 25 < static_cast<int64_t>(s.best2) * 16) {
                good_out[k].push_back({static_cast<int>(qi), s.best_r, s.best1});
            }
        }
    }
#endif
}

void probeIvfList(
    const std::vector<int>& qs,
    const int8_t* q_i8,
    const int32_t* q_n2,
    const int8_t* ivf_desc,
    const int32_t* ivf_n2,
    uint32_t s,
    uint32_t len,
    int topk_eff,
    std::vector<std::vector<AnnHit>>& q_hits
) {
#if defined(__aarch64__)
    if (pack_v2_simd::hasArmDotProd()) {
        probeIvfListDotProd(qs, q_i8, q_n2, ivf_desc, ivf_n2, s, len, topk_eff, q_hits);
    } else {
        probeIvfListNeon(qs, q_i8, q_n2, ivf_desc, ivf_n2, s, len, topk_eff, q_hits);
    }
#else
    for (int qi : qs) {
        const int8_t* qp = q_i8 + static_cast<size_t>(qi) * 64;
        const int32_t qn = q_n2[static_cast<size_t>(qi)];
        auto& hits = q_hits[qi];
        for (uint32_t j = 0; j < len; ++j) {
            const uint32_t idx = s + j;
            const int8_t* rp = ivf_desc + static_cast<size_t>(idx) * 64;
            const int32_t d2 = qn + ivf_n2[idx] - 2 * pack_v2_simd::dotI8_64Scalar(qp, rp);
            if (static_cast<int>(hits.size()) < topk_eff) {
                hits.push_back({d2, idx});
                if (static_cast<int>(hits.size()) == topk_eff) {
                    std::make_heap(hits.begin(), hits.end(),
                                   [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                }
            } else if (d2 < hits.front().d2) {
                std::pop_heap(hits.begin(), hits.end(),
                              [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                hits.back() = {d2, idx};
                std::push_heap(hits.begin(), hits.end(),
                               [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
            }
        }
    }
#endif
}

void matchMinimapLayerU8_128(
    const uint8_t* q_u8,
    size_t n_q,
    const std::vector<std::pair<cv::Point2f, const uint8_t*>>& rfeats,
    std::vector<MatchItem>& good
) {
#if defined(__aarch64__)
    if (pack_v2_simd::hasArmDotProd()) {
        matchMinimapLayerU8_128DotProd(q_u8, n_q, rfeats, good);
    } else {
        matchMinimapLayerU8_128Neon(q_u8, n_q, rfeats, good);
    }
#else
    good.clear();
    good.reserve(n_q);
    const size_t n_r = rfeats.size();
    for (size_t qi = 0; qi < n_q; ++qi) {
        const uint8_t* qp = q_u8 + qi * 128;
        int32_t best1 = std::numeric_limits<int32_t>::max();
        int32_t best2 = std::numeric_limits<int32_t>::max();
        int best_r = -1;
        for (size_t ri = 0; ri < n_r; ++ri) {
            const int32_t d2 = pack_v2_simd::l2SqU8_128Scalar(qp, rfeats[ri].second);
            if (d2 < best1) {
                best2 = best1;
                best1 = d2;
                best_r = static_cast<int>(ri);
            } else if (d2 < best2) {
                best2 = d2;
            }
        }
        if (best_r >= 0 && best2 > 0 &&
            static_cast<int64_t>(best1) * 25 < static_cast<int64_t>(best2) * 16) {
            good.push_back({static_cast<int>(qi), best_r, best1});
        }
    }
#endif
}

double medianDouble(std::vector<double> vals) {
    if (vals.empty()) return 0.0;
    const size_t mid = vals.size() / 2;
    std::nth_element(vals.begin(), vals.begin() + mid, vals.end());
    const double hi = vals[mid];
    if (vals.size() % 2 == 1) return hi;
    const double lo = *std::max_element(vals.begin(), vals.begin() + mid);
    return 0.5 * (lo + hi);
}

struct MappedChunk {
    MappedFile file;
    ChunkV2Header header {};
    const float* bm_pts = nullptr;     // [num_bm * 2]
    const uint16_t* bm_layers = nullptr;
    const int8_t* bm_desc = nullptr;   // [num_bm * 64]
    std::vector<int32_t> bm_n2;        // precomputed norm2I8_64 [num_bm]
    const float* mm_pts = nullptr;     // [num_mm * 2]
    const uint16_t* mm_layers = nullptr;
    const uint8_t* mm_desc = nullptr;  // [num_mm * 128]
};

struct ChunkMeta {
    uint32_t chunk_id = 0;
    std::string filename;
    std::string space;
    int32_t cell_x = 0;
    int32_t cell_y = 0;
    uint32_t num_bm_features = 0;
    uint32_t num_mm_features = 0;
    double min_x = 0.0;
    double min_y = 0.0;
    double max_x = 0.0;
    double max_y = 0.0;
};

struct LayerMeta {
    PackV2LayerInfo info;
    int thumb_w = 0;
    int thumb_h = 0;
    const uint8_t* thumb_gray = nullptr;
    const uint8_t* thumb_active = nullptr;
    const uint8_t* thumb_context = nullptr;
    uint32_t num_bm_features = 0;
    uint32_t num_mm_features = 0;

    cv::Mat thumbGrayMat() const {
        return cv::Mat(thumb_h, thumb_w, CV_8UC1, const_cast<uint8_t*>(thumb_gray));
    }
    cv::Mat thumbActiveMat() const {
        return cv::Mat(thumb_h, thumb_w, CV_8UC1, const_cast<uint8_t*>(thumb_active));
    }
    cv::Mat thumbContextMat() const {
        return cv::Mat(thumb_h, thumb_w, CV_8UC1, const_cast<uint8_t*>(thumb_context));
    }
    cv::Mat scaledMatrixForThumb(const cv::Mat& frame_to_ref) const {
        cv::Mat m = frame_to_ref.clone();
        const double sx = static_cast<double>(thumb_w) / static_cast<double>(info.width);
        const double sy = static_cast<double>(thumb_h) / static_cast<double>(info.height);
        m.at<double>(0, 0) *= sx;
        m.at<double>(0, 1) *= sx;
        m.at<double>(0, 2) *= sx;
        m.at<double>(1, 0) *= sy;
        m.at<double>(1, 1) *= sy;
        m.at<double>(1, 2) *= sy;
        return m;
    }
};

struct HoughKey {
    uint16_t lid;
    int32_t bx;
    int32_t by;
    int32_t bs;
    bool operator==(const HoughKey& o) const {
        return lid == o.lid && bx == o.bx && by == o.by && bs == o.bs;
    }
};

struct HoughKeyHash {
    size_t operator()(const HoughKey& k) const {
        uint64_t h = static_cast<uint64_t>(k.lid) * 0x9e3779b97f4a7c15ULL;
        h ^= static_cast<uint64_t>(static_cast<uint32_t>(k.bx)) * 0xbf58476d1ce4e5b9ULL;
        h ^= static_cast<uint64_t>(static_cast<uint32_t>(k.by)) * 0x94d049bb133111ebULL;
        h ^= static_cast<uint64_t>(static_cast<uint32_t>(k.bs)) * 0x517cc1b727220a95ULL;
        h ^= (h >> 33);
        return static_cast<size_t>(h);
    }
};

struct HoughAccum {
    double w = 0.0;
    double w_xc = 0.0;
    double w_yc = 0.0;
    double w_log2s = 0.0;
};

struct HoughHypothesis {
    uint16_t lid = 0;
    double votes = 0.0;
    double xc = 0.0;
    double yc = 0.0;
    double log2_s = 0.0;
};

void extractBigMapQueryWithSizes(
    const cv::Mat& gray_frame,
    const cv::Mat& ui_mask,
    std::vector<cv::Point2f>& out_points,
    std::vector<float>& out_sizes,
    cv::Mat& out_descriptors
) {
    out_points.clear();
    out_sizes.clear();
    out_descriptors.release();
    if (gray_frame.empty() || ui_mask.empty()) return;

    constexpr int kTargetHeight = 540;
    cv::Mat work_gray;
    cv::Mat work_mask;
    double scale = 1.0;
    if (gray_frame.rows > kTargetHeight) {
        scale = static_cast<double>(kTargetHeight) / static_cast<double>(gray_frame.rows);
        const int work_w = std::max(1, static_cast<int>(std::lround(gray_frame.cols * scale)));
        cv::resize(gray_frame, work_gray, cv::Size(work_w, kTargetHeight), 0.0, 0.0, cv::INTER_AREA);
        cv::resize(ui_mask, work_mask, cv::Size(work_w, kTargetHeight), 0.0, 0.0, cv::INTER_NEAREST);
    } else {
        work_gray = gray_frame;
        work_mask = ui_mask;
    }

    auto sift = cv::SIFT::create(12000, 3, 0.02);
    std::vector<cv::KeyPoint> kps;
    sift->detect(work_gray, kps, work_mask);
    if (kps.empty()) return;

    kps = dedupeUprightKeypoints(kps);
    kps = bucketKeypoints(kps, work_gray.size(), 16, 8, 12, 640, 48);
    if (kps.empty()) return;

    sift->compute(work_gray, kps, out_descriptors);
    if (kps.empty() || out_descriptors.empty()) {
        out_descriptors.release();
        return;
    }
    convertToRootSift(out_descriptors);

    const float inv_scale = static_cast<float>(1.0 / scale);
    out_points.reserve(kps.size());
    out_sizes.reserve(kps.size());
    for (const auto& kp : kps) {
        out_points.emplace_back(kp.pt.x * inv_scale, kp.pt.y * inv_scale);
        out_sizes.push_back(kp.size * inv_scale);
    }
}

void extractMinimapQueryU8(
    const MinimapCrop& mm,
    int up,
    std::vector<cv::Point2f>& out_points,
    cv::Mat& out_desc_f32
) {
    out_points.clear();
    out_desc_f32.release();
    if (mm.gray.empty() || mm.mask.empty() || up < 1) return;
    cv::Mat img_up;
    cv::Mat mask_up;
    if (up == 1) {
        img_up = mm.gray;
        mask_up = mm.mask;
    } else {
        cv::resize(mm.gray, img_up, cv::Size(), up, up, cv::INTER_CUBIC);
        cv::resize(mm.mask, mask_up, cv::Size(), up, up, cv::INTER_NEAREST);
    }
    std::vector<cv::KeyPoint> kps;
    cv::SIFT::create(0, 3, 0.02)->detectAndCompute(img_up, mask_up, kps, out_desc_f32);
    if (kps.empty() || out_desc_f32.empty()) {
        out_desc_f32.release();
        return;
    }
    out_points.reserve(kps.size());
    const float inv_up = 1.0f / static_cast<float>(up);
    for (const auto& kp : kps) {
        out_points.emplace_back(kp.pt.x * inv_up, kp.pt.y * inv_up);
    }
}

} // namespace pack_v2_detail

using namespace pack_v2_detail;

struct PackV2::Impl {
    std::string directory;
    MappedFile index_file;
    IndexV2Header header {};

    std::vector<LayerMeta> layers;
    std::vector<PackV2LayerInfo> public_layers;
    std::vector<ChunkMeta> chunks;

    // Non-owning views into index_file.bytes()
    cv::Mat pca_mean;       // (1, 128) CV_32F
    cv::Mat pca_comp_t;     // (128, 64) CV_32F (transposed copy for single GEMM)
    cv::Mat ivf_centroids;  // (nlist, 64) CV_32F
    std::vector<float> ivf_centroid_n2;
    const uint32_t* ivf_offsets = nullptr;
    const float* ivf_pts_size = nullptr; // [num_bm * 3]
    const uint16_t* ivf_layers = nullptr;
    const int8_t* ivf_desc = nullptr;    // [num_bm * 64]
    std::vector<int32_t> ivf_n2;         // precomputed norm2I8_64 [num_bm]

    // Optional minimap global IVF index (kPackV2IndexFlagHasMmIvf)
    bool has_mm_ivf = false;
    MmIvfHeaderV2 mm_ivf_header {};
    cv::Mat mm_pca_mean;        // (1, 128) CV_32F
    cv::Mat mm_pca_comp_t;      // (128, 64) CV_32F
    cv::Mat mm_ivf_centroids;   // (nlist, 64) CV_32F
    std::vector<float> mm_ivf_centroid_n2;
    const uint32_t* mm_ivf_offsets = nullptr;
    const float* mm_ivf_world_xy = nullptr; // [num_mm * 2]
    const uint16_t* mm_ivf_layers = nullptr;
    const int8_t* mm_ivf_desc = nullptr;    // [num_mm * 64]
    std::vector<int32_t> mm_ivf_n2;         // precomputed norm2I8_64 [num_mm]
    std::vector<std::string> unique_spaces;
    std::vector<uint16_t> layer_space_idx;

    // Thread-safe cache for bigMapGeometryMask(frame.size())
    mutable std::mutex ui_mask_mutex;
    mutable cv::Size cached_ui_mask_size;
    mutable cv::Mat cached_ui_mask;

    cv::Mat getUiMask(const cv::Size& frame_size) const {
        std::lock_guard<std::mutex> lock(ui_mask_mutex);
        if (cached_ui_mask_size == frame_size && !cached_ui_mask.empty()) {
            return cached_ui_mask;
        }
        cached_ui_mask = bigMapGeometryMask(frame_size);
        cached_ui_mask_size = frame_size;
        return cached_ui_mask;
    }

    // Lazy LRU cache of mmap'd spatial chunks
    static constexpr size_t kMaxOpenChunks = 128;
    mutable std::mutex chunk_mutex;
    mutable std::list<uint32_t> lru_order;
    mutable std::unordered_map<uint32_t, std::pair<std::shared_ptr<const MappedChunk>, std::list<uint32_t>::iterator>> chunk_cache;

    std::shared_ptr<const MappedChunk> getChunk(uint32_t chunk_id) const {
        if (chunk_id >= chunks.size()) return nullptr;
        {
            std::lock_guard<std::mutex> lock(chunk_mutex);
            auto it = chunk_cache.find(chunk_id);
            if (it != chunk_cache.end()) {
                lru_order.splice(lru_order.begin(), lru_order, it->second.second);
                return it->second.first;
            }
        }
        // Load outside lock to avoid blocking concurrent readers on I/O.
        const std::string path = directory + "/" + chunks[chunk_id].filename;
        auto mc = std::make_shared<MappedChunk>();
        if (!mc->file.openReadOnly(path)) return nullptr;
        if (mc->file.size < sizeof(ChunkV2Header)) return nullptr;
        std::memcpy(&mc->header, mc->file.bytes(), sizeof(ChunkV2Header));
        const auto& h = mc->header;
        if (std::memcmp(h.magic, "LXNV2CHK", 8) != 0 || h.version != kPackV2BinaryVersion ||
            h.chunk_id != chunk_id || h.pca_dim != 64 || h.total_file_size != mc->file.size) {
            return nullptr;
        }
        const uint64_t total = h.total_file_size;
        const uint64_t bm_n = h.num_bm_features;
        const uint64_t mm_n = h.num_mm_features;
        if (!checkAligned(h.bm_pts_off, 4) || !checkRange(h.bm_pts_off, bm_n * 8, total) ||
            !checkAligned(h.bm_layers_off, 2) || !checkRange(h.bm_layers_off, bm_n * 2, total) ||
            !checkRange(h.bm_desc_off, bm_n * 64, total) ||
            !checkAligned(h.mm_pts_off, 4) || !checkRange(h.mm_pts_off, mm_n * 8, total) ||
            !checkAligned(h.mm_layers_off, 2) || !checkRange(h.mm_layers_off, mm_n * 2, total) ||
            !checkRange(h.mm_desc_off, mm_n * 128, total)) {
            return nullptr;
        }
        const uint8_t* base = mc->file.bytes();
        mc->bm_pts = reinterpret_cast<const float*>(base + h.bm_pts_off);
        mc->bm_layers = reinterpret_cast<const uint16_t*>(base + h.bm_layers_off);
        mc->bm_desc = reinterpret_cast<const int8_t*>(base + h.bm_desc_off);
        mc->bm_n2.resize(static_cast<size_t>(bm_n));
        for (uint64_t i = 0; i < bm_n; ++i) {
            mc->bm_n2[static_cast<size_t>(i)] = norm2I8_64(mc->bm_desc + static_cast<size_t>(i) * 64);
        }
        mc->mm_pts = reinterpret_cast<const float*>(base + h.mm_pts_off);
        mc->mm_layers = reinterpret_cast<const uint16_t*>(base + h.mm_layers_off);
        mc->mm_desc = base + h.mm_desc_off;

        std::lock_guard<std::mutex> lock(chunk_mutex);
        auto it = chunk_cache.find(chunk_id);
        if (it != chunk_cache.end()) {
            lru_order.splice(lru_order.begin(), lru_order, it->second.second);
            return it->second.first;
        }
        lru_order.push_front(chunk_id);
        chunk_cache.emplace(chunk_id, std::make_pair(mc, lru_order.begin()));
        while (chunk_cache.size() > kMaxOpenChunks && !lru_order.empty()) {
            const uint32_t evict = lru_order.back();
            lru_order.pop_back();
            chunk_cache.erase(evict);
        }
        return mc;
    }

    // Project RootSIFT (N, 128) -> L2-normalized PCA-64 float32 + quantized int8[64] + int32 squared norms
    void projectQuery(
        const cv::Mat& desc_128,
        cv::Mat& out_pca_f32,
        std::vector<int8_t>& out_i8,
        std::vector<int32_t>& out_n2
    ) const {
        const int n = desc_128.rows;
        out_pca_f32.create(n, 64, CV_32F);
        out_i8.resize(static_cast<size_t>(n) * 64);
        out_n2.resize(static_cast<size_t>(n));
        if (n == 0) return;

        cv::Mat centered(n, 128, CV_32F);
        const float* mean_ptr = pca_mean.ptr<float>(0);
        for (int r = 0; r < n; ++r) {
            const float* src = desc_128.ptr<float>(r);
            float* dst = centered.ptr<float>(r);
            for (int c = 0; c < 128; ++c) {
                dst[c] = src[c] - mean_ptr[c];
            }
        }
        cv::gemm(centered, pca_comp_t, 1.0, cv::Mat(), 0.0, out_pca_f32);

        const float q_scale = header.q_scale;
        for (int r = 0; r < n; ++r) {
            float* row = out_pca_f32.ptr<float>(r);
            float norm2 = 0.0f;
            for (int c = 0; c < 64; ++c) norm2 += row[c] * row[c];
            const float inv_n = 1.0f / std::max(std::sqrt(norm2), 1e-12f);
            int8_t* qrow = out_i8.data() + static_cast<size_t>(r) * 64;
            int32_t qn2 = 0;
            for (int c = 0; c < 64; ++c) {
                const float v = row[c] * inv_n;
                row[c] = v;
                const int qi = std::clamp(static_cast<int>(std::lround(v * q_scale)), -127, 127);
                qrow[c] = static_cast<int8_t>(qi);
                qn2 += qi * qi;
            }
            out_n2[static_cast<size_t>(r)] = qn2;
        }
    }

    // Project minimap RootSIFT (N, 128) -> L2-normalized PCA-64 float32 + quantized int8[64] + int32 squared norms
    void projectMinimapQuery(
        const cv::Mat& desc_128,
        cv::Mat& out_pca_f32,
        std::vector<int8_t>& out_i8,
        std::vector<int32_t>& out_n2
    ) const {
        const int n = desc_128.rows;
        out_pca_f32.create(n, 64, CV_32F);
        out_i8.resize(static_cast<size_t>(n) * 64);
        out_n2.resize(static_cast<size_t>(n));
        if (n == 0) return;

        cv::Mat centered(n, 128, CV_32F);
        const float* mean_ptr = mm_pca_mean.ptr<float>(0);
        for (int r = 0; r < n; ++r) {
            const float* src = desc_128.ptr<float>(r);
            float* dst = centered.ptr<float>(r);
            for (int c = 0; c < 128; ++c) {
                dst[c] = src[c] - mean_ptr[c];
            }
        }
        cv::gemm(centered, mm_pca_comp_t, 1.0, cv::Mat(), 0.0, out_pca_f32);

        const float q_scale = mm_ivf_header.q_scale;
        for (int r = 0; r < n; ++r) {
            float* row = out_pca_f32.ptr<float>(r);
            float norm2 = 0.0f;
            for (int c = 0; c < 64; ++c) norm2 += row[c] * row[c];
            const float inv_n = 1.0f / std::max(std::sqrt(norm2), 1e-12f);
            int8_t* qrow = out_i8.data() + static_cast<size_t>(r) * 64;
            int32_t qn2 = 0;
            for (int c = 0; c < 64; ++c) {
                const float v = row[c] * inv_n;
                row[c] = v;
                const int qi = std::clamp(static_cast<int>(std::lround(v * q_scale)), -127, 127);
                qrow[c] = static_cast<int8_t>(qi);
                qn2 += qi * qi;
            }
            out_n2[static_cast<size_t>(r)] = qn2;
        }
    }

    // Verify pre-matched query->ref pairs on a single layer via 3-DoF FramePixels RANSAC + thumbnail mask.
    bool verifyLayerMatches(
        uint16_t lid,
        const std::vector<cv::Point2f>& q_pts,
        const std::vector<cv::Point2f>& ref_pts,
        std::vector<MatchItem>& good,
        const cv::Size& frame_size,
        const cv::Mat& ui_mask,
        double timestamp_seconds,
        double unit_scale,
        double min_scale_ratio,
        double max_scale_ratio,
        BigMapGeometry& out_geom,
        double& out_score,
        BigMapRegistrationStats* stats = nullptr
    ) const {
        if (lid >= layers.size() || good.size() < 12) return false;
        const auto& lm = layers[lid];

        struct ScopeTimer {
            double* target = nullptr;
            PackClock::time_point start = PackClock::now();
            void finish() {
                if (target) {
                    *target += std::chrono::duration<double, std::milli>(PackClock::now() - start).count();
                    target = nullptr;
                }
            }
            ~ScopeTimer() { finish(); }
        };

        ScopeTimer match_timer{stats ? &stats->verify_match_ms : nullptr, PackClock::now()};

        std::sort(good.begin(), good.end(), [](const MatchItem& a, const MatchItem& b) {
            return a.d2 < b.d2;
        });

        std::vector<cv::Point2f> src;
        std::vector<cv::Point2f> dst;
        src.reserve(good.size());
        dst.reserve(good.size());
        std::set<std::pair<int, int>> used_q;
        std::set<std::pair<int, int>> used_r;
        for (const auto& m : good) {
            const auto& qp = q_pts[m.q];
            const auto& rp = ref_pts[m.r];
            const auto qk = std::make_pair(static_cast<int>(std::llround(qp.x * 2.0f)),
                                           static_cast<int>(std::llround(qp.y * 2.0f)));
            const auto rk = std::make_pair(static_cast<int>(std::llround(rp.x * lm.info.units_per_px * 2.0)),
                                           static_cast<int>(std::llround(rp.y * lm.info.units_per_px * 2.0)));
            if (used_q.insert(qk).second && used_r.insert(rk).second) {
                src.push_back(qp);
                dst.push_back(rp);
            }
        }
        if (src.size() < 12) return false;

        // 3-DoF similarity RANSAC in FramePixels (3.0 * unit_scale)
        cv::Mat inliers;
        const double thresh_px = std::max(0.5, 3.0 * unit_scale);
        cv::Mat M_r2f = cv::estimateAffinePartial2D(dst, src, inliers, cv::RANSAC, thresh_px);
        if (M_r2f.empty() || inliers.empty() || M_r2f.rows != 2 || M_r2f.cols != 3 || !cv::checkRange(M_r2f)) {
            return false;
        }
        const double r_scale = std::hypot(M_r2f.at<double>(0, 0), M_r2f.at<double>(1, 0));
        if (!std::isfinite(r_scale) || r_scale < 1e-6) return false;

        cv::Mat M;
        cv::invertAffineTransform(M_r2f, M); // frame px -> ref px
        if (M.empty() || !cv::checkRange(M)) return false;

        const double m00 = M.at<double>(0, 0);
        const double m01 = M.at<double>(0, 1);
        const double m02 = M.at<double>(0, 2);
        const double m10 = M.at<double>(1, 0);
        const double m11 = M.at<double>(1, 1);
        const double m12 = M.at<double>(1, 2);
        const double size = std::hypot(m00, m10);
        if (!std::isfinite(size) || size < 1e-6) return false;

        const double scale = 1.0 / (size * lm.info.units_per_px);
        const double rotation = std::atan2(m10, m00) * (180.0 / CV_PI);
        const double rel_scale = scale / unit_scale;
        if (std::abs(rotation) > 2.0 || !(rel_scale >= min_scale_ratio && rel_scale <= max_scale_ratio)) {
            return false;
        }

        std::vector<cv::Point2f> inlier_pts;
        std::vector<double> errors;
        for (size_t i = 0; i < src.size(); ++i) {
            if (inliers.at<uchar>(static_cast<int>(i)) != 0) {
                inlier_pts.push_back(src[i]);
                const double px = m00 * src[i].x + m01 * src[i].y + m02;
                const double py = m10 * src[i].x + m11 * src[i].y + m12;
                errors.push_back(std::hypot(px - dst[i].x, py - dst[i].y) / size);
            }
        }
        if (inlier_pts.size() < 12) return false;

        const double err_px = medianDouble(std::move(errors));
        std::vector<cv::Point2f> hull;
        cv::convexHull(inlier_pts, hull);
        const double area = cv::contourArea(hull);
        match_timer.finish();

        ScopeTimer mask_timer{stats ? &stats->verify_mask_ms : nullptr, PackClock::now()};
        cv::Mat visible;
        const cv::Mat M_thumb = lm.scaledMatrixForThumb(M);
        cv::warpAffine(lm.thumbContextMat(), visible, M_thumb, frame_size,
                       cv::INTER_NEAREST | cv::WARP_INVERSE_MAP);
        cv::bitwise_and(visible, ui_mask, visible);
        const int visible_pixels = cv::countNonZero(visible);
        if (!bigMapGeometryQualityAccepted(static_cast<int>(inlier_pts.size()),
                static_cast<int>(src.size()), err_px, area, visible_pixels, frame_size)) {
            return false;
        }

        int supported = 0;
        for (const auto& pt : inlier_pts) {
            const int x = cvRound(pt.x), y = cvRound(pt.y);
            if (x >= 0 && y >= 0 && x < visible.cols && y < visible.rows && visible.at<uchar>(y, x)) {
                ++supported;
            }
        }
        if (supported < static_cast<int>(inlier_pts.size()) * 0.8) return false;

        const double support = std::min(1.0, area / visible_pixels);
        // Build Kongying units -> original frame px matrix from M_r2f
        BigMapGeometry g;
        g.mode = "found";
        g.space = lm.info.space;
        g.reference = lm.info.name;
        g.frame_width = frame_size.width;
        g.frame_height = frame_size.height;
        g.timestamp_seconds = timestamp_seconds;
        g.matrix = M_r2f.clone();
        for (int row = 0; row < 2; ++row) {
            g.matrix.at<double>(row, 0) = M_r2f.at<double>(row, 0) / lm.info.units_per_px;
            g.matrix.at<double>(row, 1) = M_r2f.at<double>(row, 1) / lm.info.units_per_px;
            g.matrix.at<double>(row, 2) = (M_r2f.at<double>(row, 2) -
                M_r2f.at<double>(row, 0) * lm.info.origin_x / lm.info.units_per_px -
                M_r2f.at<double>(row, 1) * lm.info.origin_y / lm.info.units_per_px);
        }
        if (!cv::checkRange(g.matrix)) return false;

        g.inliers = static_cast<int>(inlier_pts.size());
        g.matches = static_cast<int>(src.size());
        g.error_px = err_px;
        g.support = support;

        out_geom = std::move(g);
        out_score = out_geom.inliers * std::sqrt(support) / (1.0 + err_px);
        return true;
    }

    // Match query int8[64] against a filtered subset of spatial chunk BigMap features on a single layer,
    // verify with 3-DoF FramePixels RANSAC + bigMapGeometryQualityAccepted using the layer thumbnail.
    bool verifyLayerFromChunks(
        uint16_t lid,
        const std::vector<cv::Point2f>& q_pts,
        const std::vector<int8_t>& q_i8,
        const std::vector<int32_t>& q_n2,
        const cv::Size& frame_size,
        const cv::Mat& ui_mask,
        double timestamp_seconds,
        double unit_scale,
        double win_min_x,
        double win_min_y,
        double win_max_x,
        double win_max_y,
        double min_scale_ratio,
        double max_scale_ratio,
        BigMapGeometry& out_geom,
        double& out_score,
        BigMapRegistrationStats* stats = nullptr
    ) const {
        if (lid >= layers.size()) return false;
        const auto& lm = layers[lid];
        if ((lm.info.flags & kPackV2LayerFlagBigMap) == 0) return false;

        // Collect matching chunk features in world AABB for layer `lid`
        const auto t_gather0 = PackClock::now();
        std::vector<cv::Point2f> ref_pts;
        std::vector<const int8_t*> ref_descs;
        std::vector<int32_t> ref_n2;
        std::vector<std::shared_ptr<const MappedChunk>> pinned_chunks;

        const double ref_min_x = (win_min_x - lm.info.origin_x) / lm.info.units_per_px;
        const double ref_max_x = (win_max_x - lm.info.origin_x) / lm.info.units_per_px;
        const double ref_min_y = (win_min_y - lm.info.origin_y) / lm.info.units_per_px;
        const double ref_max_y = (win_max_y - lm.info.origin_y) / lm.info.units_per_px;

        for (const auto& cm : chunks) {
            if (cm.num_bm_features == 0 || cm.space != lm.info.space) continue;
            if (cm.max_x < win_min_x || cm.min_x > win_max_x ||
                cm.max_y < win_min_y || cm.min_y > win_max_y) {
                continue;
            }
            if (stats) ++stats->chunks_checked;
            auto mc = getChunk(cm.chunk_id);
            if (!mc) continue;
            pinned_chunks.push_back(mc);
            const uint32_t n = mc->header.num_bm_features;
            for (uint32_t i = 0; i < n; ++i) {
                if (mc->bm_layers[i] != lid) continue;
                const float rx = mc->bm_pts[i * 2];
                const float ry = mc->bm_pts[i * 2 + 1];
                if (rx < ref_min_x || rx > ref_max_x || ry < ref_min_y || ry > ref_max_y) continue;
                ref_pts.emplace_back(rx, ry);
                ref_descs.push_back(mc->bm_desc + static_cast<size_t>(i) * 64);
                ref_n2.push_back(mc->bm_n2[static_cast<size_t>(i)]);
            }
        }
        if (stats) {
            stats->ref_features_checked += static_cast<int>(ref_pts.size());
            stats->chunk_gather_ms += std::chrono::duration<double, std::milli>(PackClock::now() - t_gather0).count();
        }
        if (ref_pts.size() < 12) return false;

        const auto t_match0 = PackClock::now();
        std::vector<MatchItem> good;
        matchSingleWindowI8_64(
            q_i8.data(), q_n2.data(), q_pts.size(),
            ref_descs.data(), ref_n2.data(), ref_pts.size(), good);
        if (stats) {
            stats->verify_match_ms += std::chrono::duration<double, std::milli>(PackClock::now() - t_match0).count();
        }
        if (good.size() < 12) return false;

        return verifyLayerMatches(
            lid, q_pts, ref_pts, good, frame_size, ui_mask, timestamp_seconds, unit_scale,
            min_scale_ratio, max_scale_ratio, out_geom, out_score, stats);
    }
};

PackV2::PackV2(std::unique_ptr<Impl> impl) : impl_(std::move(impl)) {}
PackV2::~PackV2() = default;

std::shared_ptr<PackV2> PackV2::open(const std::string& directory, const std::string& index_filename) {
    if (directory.empty() || !isSafeFlatFilename(index_filename)) return nullptr;
    auto impl = std::make_unique<Impl>();
    impl->directory = directory;
    if (!impl->index_file.openReadOnly(directory + "/" + index_filename)) {
        return nullptr;
    }
    const size_t fsize = impl->index_file.size;
    if (fsize < sizeof(IndexV2Header)) return nullptr;
    const uint8_t* base = impl->index_file.bytes();
    std::memcpy(&impl->header, base, sizeof(IndexV2Header));
    const auto& h = impl->header;

    if (std::memcmp(h.magic, "LXNV2IDX", 8) != 0 ||
        h.version != kPackV2BinaryVersion ||
        h.pca_dim != 64 || h.raw_dim != 128 ||
        h.nlist == 0 || h.num_layers == 0 || h.num_chunks == 0 ||
        h.chunk_size_units == 0 ||
        !std::isfinite(h.q_scale) || h.q_scale <= 0.0f ||
        h.total_file_size != fsize) {
        return nullptr;
    }

    const uint64_t total = h.total_file_size;
    const uint64_t nlist = h.nlist;
    const uint64_t n_bm = h.num_bm_features;
    if (!checkRange(h.strings_off, h.strings_size, total) || h.strings_size == 0 ||
        !checkAligned(h.layers_off, 8) || !checkRange(h.layers_off, static_cast<uint64_t>(h.num_layers) * sizeof(LayerRecordV2), total) ||
        !checkAligned(h.chunks_off, 8) || !checkRange(h.chunks_off, static_cast<uint64_t>(h.num_chunks) * sizeof(ChunkDirRecordV2), total) ||
        !checkAligned(h.pca_mean_off, 4) || !checkRange(h.pca_mean_off, 128ULL * 4, total) ||
        !checkAligned(h.pca_comp_off, 4) || !checkRange(h.pca_comp_off, 64ULL * 128ULL * 4, total) ||
        !checkAligned(h.ivf_centroids_off, 4) || !checkRange(h.ivf_centroids_off, nlist * 64ULL * 4, total) ||
        !checkAligned(h.ivf_offsets_off, 4) || !checkRange(h.ivf_offsets_off, (nlist + 1) * 4, total) ||
        !checkAligned(h.ivf_pts_off, 4) || !checkRange(h.ivf_pts_off, n_bm * 12ULL, total) ||
        !checkAligned(h.ivf_layers_off, 2) || !checkRange(h.ivf_layers_off, n_bm * 2ULL, total) ||
        !checkRange(h.ivf_desc_off, n_bm * 64ULL, total) ||
        !checkRange(h.thumbs_off, h.thumbs_size, total)) {
        return nullptr;
    }

    // Validate IVF offsets monotonicity
    const uint32_t* offs = reinterpret_cast<const uint32_t*>(base + h.ivf_offsets_off);
    if (offs[0] != 0 || offs[nlist] != h.num_bm_features) return nullptr;
    for (uint32_t i = 0; i < h.nlist; ++i) {
        if (offs[i] > offs[i + 1]) return nullptr;
    }
    impl->ivf_offsets = offs;
    impl->ivf_pts_size = reinterpret_cast<const float*>(base + h.ivf_pts_off);
    impl->ivf_layers = reinterpret_cast<const uint16_t*>(base + h.ivf_layers_off);
    impl->ivf_desc = reinterpret_cast<const int8_t*>(base + h.ivf_desc_off);
    impl->ivf_n2.resize(h.num_bm_features);
    for (uint32_t i = 0; i < h.num_bm_features; ++i) {
        impl->ivf_n2[i] = norm2I8_64(impl->ivf_desc + static_cast<size_t>(i) * 64);
    }

    // PCA views
    impl->pca_mean = cv::Mat(1, 128, CV_32F, const_cast<uint8_t*>(base + h.pca_mean_off)).clone();
    cv::Mat pca_comp(64, 128, CV_32F, const_cast<uint8_t*>(base + h.pca_comp_off));
    impl->pca_comp_t = pca_comp.t();
    impl->ivf_centroids = cv::Mat(static_cast<int>(h.nlist), 64, CV_32F,
                                  const_cast<uint8_t*>(base + h.ivf_centroids_off));
    impl->ivf_centroid_n2.resize(h.nlist);
    for (uint32_t c = 0; c < h.nlist; ++c) {
        const float* cp = impl->ivf_centroids.ptr<float>(static_cast<int>(c));
        float n2 = 0.0f;
        for (int d = 0; d < 64; ++d) n2 += cp[d] * cp[d];
        impl->ivf_centroid_n2[c] = n2;
    }

    // Parse layers
    const auto* lrecs = reinterpret_cast<const LayerRecordV2*>(base + h.layers_off);
    impl->layers.reserve(h.num_layers);
    impl->public_layers.reserve(h.num_layers);
    for (uint32_t i = 0; i < h.num_layers; ++i) {
        const auto& lr = lrecs[i];
        LayerMeta lm;
        if (!readCString(base, h.strings_off, h.strings_size, lr.id_str_off, lm.info.id) ||
            !readCString(base, h.strings_off, h.strings_size, lr.name_str_off, lm.info.name) ||
            !readCString(base, h.strings_off, h.strings_size, lr.space_str_off, lm.info.space) ||
            !std::isfinite(lr.units_per_px) || lr.units_per_px <= 0.0 ||
            !std::isfinite(lr.origin_x) || !std::isfinite(lr.origin_y) ||
            lr.width == 0 || lr.height == 0 || lr.thumb_w == 0 || lr.thumb_h == 0) {
            return nullptr;
        }
        const uint64_t tbytes = static_cast<uint64_t>(lr.thumb_w) * lr.thumb_h;
        if (!checkRange(lr.thumb_gray_off, tbytes, h.thumbs_size) ||
            !checkRange(lr.thumb_active_off, tbytes, h.thumbs_size) ||
            !checkRange(lr.thumb_context_off, tbytes, h.thumbs_size)) {
            return nullptr;
        }
        lm.info.units_per_px = lr.units_per_px;
        lm.info.origin_x = lr.origin_x;
        lm.info.origin_y = lr.origin_y;
        lm.info.width = static_cast<int>(lr.width);
        lm.info.height = static_cast<int>(lr.height);
        lm.info.flags = lr.layer_flags;
        lm.thumb_w = static_cast<int>(lr.thumb_w);
        lm.thumb_h = static_cast<int>(lr.thumb_h);
        lm.thumb_gray = base + h.thumbs_off + lr.thumb_gray_off;
        lm.thumb_active = base + h.thumbs_off + lr.thumb_active_off;
        lm.thumb_context = base + h.thumbs_off + lr.thumb_context_off;
        lm.num_bm_features = lr.num_bm_features;
        lm.num_mm_features = lr.num_mm_features;
        impl->public_layers.push_back(lm.info);
        impl->layers.push_back(std::move(lm));
    }

    // Validate IVF layer indices
    for (uint32_t i = 0; i < h.num_bm_features; ++i) {
        if (impl->ivf_layers[i] >= h.num_layers) return nullptr;
    }

    // Parse chunk directory
    const auto* crecs = reinterpret_cast<const ChunkDirRecordV2*>(base + h.chunks_off);
    impl->chunks.reserve(h.num_chunks);
    for (uint32_t i = 0; i < h.num_chunks; ++i) {
        const auto& cr = crecs[i];
        ChunkMeta cm;
        if (cr.chunk_id != i ||
            !readCString(base, h.strings_off, h.strings_size, cr.filename_str_off, cm.filename) ||
            !readCString(base, h.strings_off, h.strings_size, cr.space_str_off, cm.space) ||
            !isSafeFlatFilename(cm.filename) ||
            !std::isfinite(cr.min_x) || !std::isfinite(cr.min_y) ||
            !std::isfinite(cr.max_x) || !std::isfinite(cr.max_y)) {
            return nullptr;
        }
        cm.chunk_id = cr.chunk_id;
        cm.cell_x = cr.cell_x;
        cm.cell_y = cr.cell_y;
        cm.num_bm_features = cr.num_bm_features;
        cm.num_mm_features = cr.num_mm_features;
        cm.min_x = cr.min_x;
        cm.min_y = cr.min_y;
        cm.max_x = cr.max_x;
        cm.max_y = cr.max_y;
        impl->chunks.push_back(std::move(cm));
    }

    // Optional minimap global IVF index (backward-compatible extension in reserved[0..1])
    if ((h.flags & kPackV2IndexFlagHasMmIvf) != 0) {
        const uint64_t mm_off = h.reserved[0];
        const uint64_t mm_sz = h.reserved[1];
        if (!checkAligned(mm_off, 8) || mm_sz < sizeof(MmIvfHeaderV2) || !checkRange(mm_off, mm_sz, total)) {
            return nullptr;
        }
        MmIvfHeaderV2 mh {};
        std::memcpy(&mh, base + mm_off, sizeof(MmIvfHeaderV2));
        if (std::memcmp(mh.magic, "LXNMMIVF", 8) != 0 ||
            mh.pca_dim != 64 || mh.nlist == 0 || mh.num_mm_features == 0 ||
            !std::isfinite(mh.q_scale) || mh.q_scale <= 0.0f) {
            return nullptr;
        }
        const uint64_t mnlist = mh.nlist;
        const uint64_t n_mm = mh.num_mm_features;
        if (!checkAligned(mh.pca_mean_off, 4) || !checkRange(mh.pca_mean_off, 128ULL * 4, total) ||
            !checkAligned(mh.pca_comp_off, 4) || !checkRange(mh.pca_comp_off, 64ULL * 128ULL * 4, total) ||
            !checkAligned(mh.centroids_off, 4) || !checkRange(mh.centroids_off, mnlist * 64ULL * 4, total) ||
            !checkAligned(mh.offsets_off, 4) || !checkRange(mh.offsets_off, (mnlist + 1) * 4, total) ||
            !checkAligned(mh.world_xy_off, 4) || !checkRange(mh.world_xy_off, n_mm * 8ULL, total) ||
            !checkAligned(mh.layers_off, 2) || !checkRange(mh.layers_off, n_mm * 2ULL, total) ||
            !checkRange(mh.desc_off, n_mm * 64ULL, total)) {
            return nullptr;
        }
        const uint32_t* moffs = reinterpret_cast<const uint32_t*>(base + mh.offsets_off);
        if (moffs[0] != 0 || moffs[mnlist] != mh.num_mm_features) return nullptr;
        for (uint32_t i = 0; i < mh.nlist; ++i) {
            if (moffs[i] > moffs[i + 1]) return nullptr;
        }
        const uint16_t* mlays = reinterpret_cast<const uint16_t*>(base + mh.layers_off);
        for (uint32_t i = 0; i < mh.num_mm_features; ++i) {
            if (mlays[i] >= h.num_layers) return nullptr;
        }
        impl->has_mm_ivf = true;
        impl->mm_ivf_header = mh;
        impl->mm_pca_mean = cv::Mat(1, 128, CV_32F, const_cast<uint8_t*>(base + mh.pca_mean_off)).clone();
        cv::Mat mpca_comp(64, 128, CV_32F, const_cast<uint8_t*>(base + mh.pca_comp_off));
        impl->mm_pca_comp_t = mpca_comp.t();
        impl->mm_ivf_centroids = cv::Mat(static_cast<int>(mh.nlist), 64, CV_32F,
                                         const_cast<uint8_t*>(base + mh.centroids_off));
        impl->mm_ivf_centroid_n2.resize(mh.nlist);
        for (uint32_t c = 0; c < mh.nlist; ++c) {
            const float* cp = impl->mm_ivf_centroids.ptr<float>(static_cast<int>(c));
            float n2 = 0.0f;
            for (int d = 0; d < 64; ++d) n2 += cp[d] * cp[d];
            impl->mm_ivf_centroid_n2[c] = n2;
        }
        impl->mm_ivf_offsets = moffs;
        impl->mm_ivf_world_xy = reinterpret_cast<const float*>(base + mh.world_xy_off);
        impl->mm_ivf_layers = mlays;
        impl->mm_ivf_desc = reinterpret_cast<const int8_t*>(base + mh.desc_off);
        impl->mm_ivf_n2.resize(mh.num_mm_features);
        for (uint32_t i = 0; i < mh.num_mm_features; ++i) {
            impl->mm_ivf_n2[i] = norm2I8_64(impl->mm_ivf_desc + static_cast<size_t>(i) * 64);
        }
    }

    // Build compact space index table for fast integer spatial hashing
    std::unordered_map<std::string, uint16_t> space_to_idx;
    impl->layer_space_idx.resize(impl->layers.size(), 0);
    for (size_t lid = 0; lid < impl->layers.size(); ++lid) {
        const auto& sp = impl->layers[lid].info.space;
        auto it = space_to_idx.find(sp);
        if (it == space_to_idx.end()) {
            const uint16_t idx = static_cast<uint16_t>(impl->unique_spaces.size());
            space_to_idx.emplace(sp, idx);
            impl->unique_spaces.push_back(sp);
            impl->layer_space_idx[lid] = idx;
        } else {
            impl->layer_space_idx[lid] = it->second;
        }
    }

    return std::shared_ptr<PackV2>(new PackV2(std::move(impl)));
}

bool PackV2::isValid() const { return impl_ != nullptr && !impl_->layers.empty(); }
bool PackV2::hasMinimapIvf() const { return isValid() && impl_->has_mm_ivf; }
size_t PackV2::layerCount() const { return impl_ ? impl_->layers.size() : 0; }
size_t PackV2::chunkCount() const { return impl_ ? impl_->chunks.size() : 0; }
size_t PackV2::totalBigMapFeatures() const { return impl_ ? impl_->header.num_bm_features : 0; }
const std::vector<PackV2LayerInfo>& PackV2::layers() const { return impl_->public_layers; }

BigMapGeometry PackV2::registerBigMap(
    const cv::Mat& frame,
    double timestamp_seconds,
    const BigMapRegistrationHint* hint,
    BigMapRegistrationStats* stats,
    int nprobe,
    int ivf_topk,
    int hough_top_candidates
) const {
    if (stats) *stats = BigMapRegistrationStats{};
    BigMapGeometry rejected;
    rejected.frame_width = frame.cols;
    rejected.frame_height = frame.rows;
    rejected.timestamp_seconds = timestamp_seconds;
    if (!isValid() || frame.empty() || frame.cols < 200 || frame.rows < 200) {
        return rejected;
    }

    const auto t0 = PackClock::now();
    cv::Mat gray;
    if (frame.channels() == 1) gray = frame;
    else if (frame.channels() == 3) cv::cvtColor(frame, gray, cv::COLOR_BGR2GRAY);
    else if (frame.channels() == 4) cv::cvtColor(frame, gray, cv::COLOR_BGRA2GRAY);
    else return rejected;

    cv::Mat ui_mask = impl_->getUiMask(frame.size());
    std::vector<cv::Point2f> q_pts;
    std::vector<float> q_sizes;
    cv::Mat q_desc_128;
    extractBigMapQueryWithSizes(gray, ui_mask, q_pts, q_sizes, q_desc_128);
    if (q_pts.size() < 12 || q_desc_128.empty()) {
        if (stats) {
            stats->features_ms = std::chrono::duration<double, std::milli>(PackClock::now() - t0).count();
        }
        return rejected;
    }

    cv::Mat q_pca_f32;
    std::vector<int8_t> q_i8;
    std::vector<int32_t> q_n2;
    impl_->projectQuery(q_desc_128, q_pca_f32, q_i8, q_n2);
    const auto t_feat = PackClock::now();
    if (stats) {
        stats->query_features = static_cast<int>(q_pts.size());
        stats->features_ms = std::chrono::duration<double, std::milli>(t_feat - t0).count();
    }

    const double unit_scale = static_cast<double>(frame.rows) / 1440.0;
    struct VerifiedCand { BigMapGeometry geom; double score; };

    auto selectBest = [&](std::vector<VerifiedCand>& cands) -> BigMapGeometry {
        if (cands.empty()) return rejected;
        std::sort(cands.begin(), cands.end(), [](const VerifiedCand& a, const VerifiedCand& b) {
            return a.score > b.score;
        });
        for (size_t i = 1; i < cands.size(); ++i) {
            if (cands[i].score >= cands[0].score * 0.8 &&
                !equivalentBigMapGeometry(cands[0].geom, cands[i].geom)) {
                BigMapGeometry amb = rejected;
                amb.mode = "ambiguous";
                return amb;
            }
        }
        return cands[0].geom;
    };

    // Stage 4: Local spatial-chunk search around hint pose
    if (hint != nullptr && !hint->space.empty() &&
        std::isfinite(hint->center_x) && std::isfinite(hint->center_y) &&
        std::isfinite(hint->scale) && hint->scale > 1e-6 &&
        std::isfinite(hint->drift_margin_units) && hint->drift_margin_units >= 0.0 &&
        std::isfinite(hint->window_scale) && hint->window_scale >= 1.0 &&
        std::isfinite(hint->scale_octaves) && hint->scale_octaves > 0.0) {
        const double half_w = frame.cols / (2.0 * hint->scale);
        const double half_h = frame.rows / (2.0 * hint->scale);
        const double local_radius = (hint->window_scale - 1.0) * half_w + hint->drift_margin_units;
        const double win_hx = half_w + local_radius;
        const double win_hy = half_h + local_radius;
        const double octave_f = std::exp2(hint->scale_octaves);
        const double hint_ratio = hint->scale / unit_scale;
        const double min_r = std::max(0.1, hint_ratio / octave_f);
        const double max_r = std::min(6.0, hint_ratio * octave_f);

        if (min_r < max_r) {
            const auto t_loc0 = PackClock::now();
            const double mask_before = stats ? stats->verify_mask_ms : 0.0;
            std::vector<VerifiedCand> local_cands;
            int local_checked = 0;
            // Prioritize the layer class matching the current big-map session (surface vs underground)
            // so viewing a surface viewport never wastes 200ms scanning 100 underground caves inside it.
            bool prefer_underground = false;
            if (!hint->preferred_reference.empty()) {
                for (const auto& lm : impl_->layers) {
                    if (lm.info.space == hint->space && lm.info.name == hint->preferred_reference) {
                        prefer_underground = (lm.info.id.rfind("surface_", 0) != 0);
                        break;
                    }
                }
            }
            std::vector<uint16_t> pass1_lids;
            std::vector<uint16_t> pass2_lids;
            for (uint16_t lid = 0; lid < impl_->layers.size(); ++lid) {
                const auto& lm = impl_->layers[lid];
                if ((lm.info.flags & kPackV2LayerFlagBigMap) == 0 || lm.info.space != hint->space) {
                    continue;
                }
                const double lx0 = lm.info.origin_x;
                const double ly0 = lm.info.origin_y;
                const double lx1 = lx0 + lm.info.width * lm.info.units_per_px;
                const double ly1 = ly0 + lm.info.height * lm.info.units_per_px;
                if (lx1 < hint->center_x - win_hx || lx0 > hint->center_x + win_hx ||
                    ly1 < hint->center_y - win_hy || ly0 > hint->center_y + win_hy) {
                    continue;
                }
                const bool is_surf = (lm.info.id.rfind("surface_", 0) == 0);
                const bool center_inside =
                    (hint->center_x >= lx0 && hint->center_x <= lx1 &&
                     hint->center_y >= ly0 && hint->center_y <= ly1);
                if (!prefer_underground) {
                    if (is_surf) pass1_lids.push_back(lid);
                    else if (center_inside) pass2_lids.push_back(lid);
                } else {
                    if (!is_surf && center_inside) pass1_lids.push_back(lid);
                    else if (is_surf) pass2_lids.push_back(lid);
                }
            }
            auto runPass = [&](const std::vector<uint16_t>& lids) {
                for (uint16_t lid : lids) {
                    ++local_checked;
                    BigMapGeometry g;
                    double sc = 0.0;
                    if (impl_->verifyLayerFromChunks(
                            lid, q_pts, q_i8, q_n2, frame.size(), ui_mask, timestamp_seconds, unit_scale,
                            hint->center_x - win_hx, hint->center_y - win_hy,
                            hint->center_x + win_hx, hint->center_y + win_hy,
                            min_r, max_r, g, sc, stats)) {
                        local_cands.push_back({std::move(g), sc});
                    }
                }
            };
            runPass(pass1_lids);
            auto loc_res = selectBest(local_cands);
            if (loc_res.mode != "found" && !pass2_lids.empty()) {
                runPass(pass2_lids);
                loc_res = selectBest(local_cands);
            }
            const auto t_loc1 = PackClock::now();
            if (stats) {
                const double local_total_ms = std::chrono::duration<double, std::milli>(t_loc1 - t_loc0).count();
                const double local_mask_ms = std::max(0.0, stats->verify_mask_ms - mask_before);
                stats->local_attempted = true;
                stats->local_refs_checked = local_checked;
                stats->matching_ms += std::max(0.0, local_total_ms - local_mask_ms);
                stats->validation_ms += local_mask_ms;
            }
            if (loc_res.mode == "found") {
                if (stats) stats->local_succeeded = true;
                return loc_res;
            }
            if (!hint->fallback_to_global) {
                return loc_res;
            }
            if (stats) stats->global_fallback = true;
        }
    }

    // Global Search: IVF -> top-k -> 1-point Hough -> Top-5 spatial chunk verification
    const auto t_glob0 = PackClock::now();
    const uint32_t nlist = impl_->header.nlist;
    const int nprobe_eff = std::clamp(nprobe, 1, static_cast<int>(nlist));
    const int topk_eff = std::clamp(ivf_topk, 1, 8);
    const int n_q = static_cast<int>(q_pts.size());

    // Coarse IVF distances via single GEMM: dots = q_pca_f32 * ivf_centroids^T
    cv::Mat coarse_dots;
    cv::gemm(q_pca_f32, impl_->ivf_centroids, 1.0, cv::Mat(), 0.0, coarse_dots, cv::GEMM_2_T);

    std::vector<std::vector<int>> list_to_queries(nlist);
    std::vector<std::pair<float, uint32_t>> c_scores(nlist);
    for (int qi = 0; qi < n_q; ++qi) {
        const float* drow = coarse_dots.ptr<float>(qi);
        for (uint32_t cid = 0; cid < nlist; ++cid) {
            // Minimize ||q - c||^2 = 1 + ||c||^2 - 2*(q.c)
            c_scores[cid] = {impl_->ivf_centroid_n2[cid] - 2.0f * drow[cid], cid};
        }
        if (nprobe_eff < static_cast<int>(nlist)) {
            std::nth_element(c_scores.begin(), c_scores.begin() + nprobe_eff, c_scores.end(),
                             [](const auto& a, const auto& b) { return a.first < b.first; });
        }
        for (int p = 0; p < nprobe_eff; ++p) {
            list_to_queries[c_scores[p].second].push_back(qi);
        }
    }

    // Fine int8[64] top-k per query across probed IVF lists
    std::vector<std::vector<AnnHit>> q_hits(n_q);
    for (int qi = 0; qi < n_q; ++qi) q_hits[qi].reserve(static_cast<size_t>(topk_eff) * 2);

    for (uint32_t cid = 0; cid < nlist; ++cid) {
        const auto& qs = list_to_queries[cid];
        if (qs.empty()) continue;
        const uint32_t s = impl_->ivf_offsets[cid];
        const uint32_t e = impl_->ivf_offsets[cid + 1];
        if (e <= s) continue;
        probeIvfList(
            qs, q_i8.data(), q_n2.data(), impl_->ivf_desc, impl_->ivf_n2.data(),
            s, e - s, topk_eff, q_hits);
    }

    // 1-point Hough voting over (layer_id, bx, by, bs)
    std::unordered_map<HoughKey, HoughAccum, HoughKeyHash> hough_bins;
    hough_bins.reserve(static_cast<size_t>(n_q) * topk_eff * 2);
    const double hw = frame.cols * 0.5;
    const double hh = frame.rows * 0.5;
    constexpr double kScaleStep = 0.5;

    for (int qi = 0; qi < n_q; ++qi) {
        auto& hits = q_hits[qi];
        if (hits.empty()) continue;
        std::sort(hits.begin(), hits.end(), [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
        const double xq = q_pts[qi].x;
        const double yq = q_pts[qi].y;
        const double sq = std::max(static_cast<double>(q_sizes[qi]), 1e-3);

        for (size_t rank = 0; rank < hits.size(); ++rank) {
            const uint32_t r_idx = hits[rank].idx;
            const uint16_t lid = impl_->ivf_layers[r_idx];
            const auto& lm = impl_->layers[lid];
            const double xr = impl_->ivf_pts_size[r_idx * 3];
            const double yr = impl_->ivf_pts_size[r_idx * 3 + 1];
            const double sr = impl_->ivf_pts_size[r_idx * 3 + 2];
            const double s_f2r = sr / sq;
            if (s_f2r <= 1e-6) continue;
            const double s_fpu = 1.0 / (s_f2r * lm.info.units_per_px);
            const double rel_scale = s_fpu / unit_scale;
            if (rel_scale < 0.08 || rel_scale > 7.5) continue;

            const double xc_ref = xr - s_f2r * (xq - hw);
            const double yc_ref = yr - s_f2r * (yq - hh);
            const double xc = xc_ref * lm.info.units_per_px + lm.info.origin_x;
            const double yc = yc_ref * lm.info.units_per_px + lm.info.origin_y;
            const double log2_s = std::log2(rel_scale);

            const double w = 1.0 / (1.0 + static_cast<double>(rank));
            const double bs_f = log2_s / kScaleStep;
            const int32_t bs0 = static_cast<int32_t>(std::floor(bs_f));
            for (int32_t bs = bs0; bs <= bs0 + 1; ++bs) {
                const double ws = w * std::max(0.0, 1.0 - std::abs(bs_f - bs));
                if (ws <= 0.0) continue;
                const double s_bin = unit_scale * std::exp2(bs * kScaleStep);
                const double xy_step = std::max(20.0, 0.25 * frame.cols / s_bin);
                const double bx_f = xc / xy_step;
                const double by_f = yc / xy_step;
                const int32_t bx0 = static_cast<int32_t>(std::floor(bx_f));
                const int32_t by0 = static_cast<int32_t>(std::floor(by_f));
                for (int32_t bx = bx0; bx <= bx0 + 1; ++bx) {
                    const double wx = std::max(0.0, 1.0 - std::abs(bx_f - bx));
                    if (wx <= 0.0) continue;
                    for (int32_t by = by0; by <= by0 + 1; ++by) {
                        const double wy = std::max(0.0, 1.0 - std::abs(by_f - by));
                        const double weight = ws * wx * wy;
                        if (weight <= 0.0) continue;
                        auto& acc = hough_bins[HoughKey{lid, bx, by, bs}];
                        acc.w += weight;
                        acc.w_xc += weight * xc;
                        acc.w_yc += weight * yc;
                        acc.w_log2s += weight * log2_s;
                    }
                }
            }
        }
    }

    // NMS over Hough bins -> top-K distinct hypotheses
    std::vector<std::pair<HoughKey, HoughAccum>> sorted_bins(hough_bins.begin(), hough_bins.end());
    std::sort(sorted_bins.begin(), sorted_bins.end(), [](const auto& a, const auto& b) {
        return a.second.w > b.second.w;
    });

    std::vector<HoughHypothesis> hyps;
    hyps.reserve(static_cast<size_t>(std::max(1, hough_top_candidates)));
    for (const auto& [bkey, acc] : sorted_bins) {
        if (acc.w <= 0.0) continue;
        const double xc = acc.w_xc / acc.w;
        const double yc = acc.w_yc / acc.w;
        const double log2_s = acc.w_log2s / acc.w;
        const double s_est = unit_scale * std::exp2(log2_s);
        const double view_w = frame.cols / std::max(s_est, 1e-6);
        bool dup = false;
        for (const auto& ex : hyps) {
            if (ex.lid == bkey.lid &&
                std::hypot(xc - ex.xc, yc - ex.yc) <= 0.55 * view_w &&
                std::abs(log2_s - ex.log2_s) <= 0.75) {
                dup = true;
                break;
            }
        }
        if (dup) continue;
        hyps.push_back({bkey.lid, acc.w, xc, yc, log2_s});
        if (static_cast<int>(hyps.size()) >= hough_top_candidates) break;
    }

    const auto t_hough = PackClock::now();
    if (stats) {
        stats->hough_hyps = static_cast<int>(hyps.size());
    }

    // Verify top-K Hough hypotheses against spatial chunks.
    // Deduplicate chunk feature matching across hypotheses that land on the same layer while
    // preserving exact canonical (chunk, i) scan order and exact original hypothesis order for RANSAC/RNG.
    std::vector<VerifiedCand> global_cands;
    const size_t num_hyps = hyps.size();
    const int global_checked = static_cast<int>(num_hyps);

    struct HypWindow {
        double win_min_x, win_min_y, win_max_x, win_max_y;
        double ref_min_x, ref_min_y, ref_max_x, ref_max_y;
    };
    std::vector<HypWindow> hyp_wins(num_hyps);
    std::unordered_map<uint16_t, std::vector<size_t>> by_layer;
    std::vector<uint16_t> layer_order;
    for (size_t hi = 0; hi < num_hyps; ++hi) {
        const auto& hyp = hyps[hi];
        const double s_est = unit_scale * std::exp2(hyp.log2_s);
        const double half_w = 0.85 * frame.cols / std::max(s_est, 1e-6);
        const double half_h = 0.85 * frame.rows / std::max(s_est, 1e-6);
        auto& w = hyp_wins[hi];
        w.win_min_x = hyp.xc - half_w;
        w.win_min_y = hyp.yc - half_h;
        w.win_max_x = hyp.xc + half_w;
        w.win_max_y = hyp.yc + half_h;
        if (hyp.lid < impl_->layers.size()) {
            const auto& lm = impl_->layers[hyp.lid];
            w.ref_min_x = (w.win_min_x - lm.info.origin_x) / lm.info.units_per_px;
            w.ref_max_x = (w.win_max_x - lm.info.origin_x) / lm.info.units_per_px;
            w.ref_min_y = (w.win_min_y - lm.info.origin_y) / lm.info.units_per_px;
            w.ref_max_y = (w.win_max_y - lm.info.origin_y) / lm.info.units_per_px;
        }
        auto& vec = by_layer[hyp.lid];
        if (vec.empty()) layer_order.push_back(hyp.lid);
        vec.push_back(hi);
    }

    // Per-hypothesis precomputed matches + pointer to the layer's union ref_pts buffer
    struct LayerUnionBuffer {
        std::vector<cv::Point2f> pts;
    };
    std::vector<LayerUnionBuffer> union_buffers;
    union_buffers.reserve(layer_order.size());
    std::vector<int> hyp_buf_idx(num_hyps, -1);
    std::vector<std::vector<MatchItem>> hyp_goods(num_hyps);

    for (uint16_t lid : layer_order) {
        if (lid >= impl_->layers.size()) continue;
        const auto& lm = impl_->layers[lid];
        if ((lm.info.flags & kPackV2LayerFlagBigMap) == 0) continue;
        const auto& hlist = by_layer[lid];
        if (hlist.size() < 2) continue; // handled directly in the hypothesis loop below

        for (size_t base_k = 0; base_k < hlist.size(); base_k += 64) {
            const int k_count = static_cast<int>(std::min<size_t>(64, hlist.size() - base_k));
            double u_min_x = std::numeric_limits<double>::infinity();
            double u_min_y = std::numeric_limits<double>::infinity();
            double u_max_x = -std::numeric_limits<double>::infinity();
            double u_max_y = -std::numeric_limits<double>::infinity();
            for (int k = 0; k < k_count; ++k) {
                const auto& w = hyp_wins[hlist[base_k + k]];
                u_min_x = std::min(u_min_x, w.win_min_x);
                u_min_y = std::min(u_min_y, w.win_min_y);
                u_max_x = std::max(u_max_x, w.win_max_x);
                u_max_y = std::max(u_max_y, w.win_max_y);
            }

            const auto t_g0 = PackClock::now();
            union_buffers.emplace_back();
            const int buf_id = static_cast<int>(union_buffers.size() - 1);
            auto& u_pts = union_buffers.back().pts;
            std::vector<const int8_t*> u_descs;
            std::vector<int32_t> u_n2;
            std::vector<uint64_t> u_masks;
            std::vector<std::shared_ptr<const MappedChunk>> pinned_chunks;
            size_t ref_counts[64] = {};

            for (const auto& cm : impl_->chunks) {
                if (cm.num_bm_features == 0 || cm.space != lm.info.space) continue;
                if (cm.max_x < u_min_x || cm.min_x > u_max_x ||
                    cm.max_y < u_min_y || cm.min_y > u_max_y) {
                    continue;
                }
                uint64_t cmask = 0;
                for (int k = 0; k < k_count; ++k) {
                    const auto& w = hyp_wins[hlist[base_k + k]];
                    if (!(cm.max_x < w.win_min_x || cm.min_x > w.win_max_x ||
                          cm.max_y < w.win_min_y || cm.min_y > w.win_max_y)) {
                        cmask |= (1ULL << k);
                    }
                }
                if (cmask == 0) continue;
                if (stats) ++stats->chunks_checked;
                auto mc = impl_->getChunk(cm.chunk_id);
                if (!mc) continue;
                pinned_chunks.push_back(mc);
                const uint32_t n = mc->header.num_bm_features;
                for (uint32_t i = 0; i < n; ++i) {
                    if (mc->bm_layers[i] != lid) continue;
                    const float rx = mc->bm_pts[i * 2];
                    const float ry = mc->bm_pts[i * 2 + 1];
                    uint64_t fmask = 0;
                    uint64_t rem = cmask;
                    while (rem != 0) {
                        const int k = __builtin_ctzll(rem);
                        rem &= (rem - 1);
                        const auto& w = hyp_wins[hlist[base_k + k]];
                        if (!(rx < w.ref_min_x || rx > w.ref_max_x || ry < w.ref_min_y || ry > w.ref_max_y)) {
                            fmask |= (1ULL << k);
                            ++ref_counts[k];
                        }
                    }
                    if (fmask == 0) continue;
                    u_pts.emplace_back(rx, ry);
                    u_descs.push_back(mc->bm_desc + static_cast<size_t>(i) * 64);
                    u_n2.push_back(mc->bm_n2[static_cast<size_t>(i)]);
                    u_masks.push_back(fmask);
                }
            }
            if (stats) {
                stats->ref_features_checked += static_cast<int>(u_pts.size());
                stats->chunk_gather_ms += std::chrono::duration<double, std::milli>(PackClock::now() - t_g0).count();
            }

            uint64_t active_mask = 0;
            for (int k = 0; k < k_count; ++k) {
                hyp_buf_idx[hlist[base_k + k]] = buf_id;
                if (ref_counts[k] >= 12) active_mask |= (1ULL << k);
            }
            if (active_mask != 0 && !u_pts.empty()) {
                const auto t_m0 = PackClock::now();
                std::vector<MatchItem> batch_good[64];
                matchMultiWindowI8_64(
                    q_i8.data(), q_n2.data(), q_pts.size(),
                    u_descs.data(), u_n2.data(), u_masks.data(), u_pts.size(),
                    k_count, active_mask, batch_good);
                if (stats) {
                    stats->verify_match_ms += std::chrono::duration<double, std::milli>(PackClock::now() - t_m0).count();
                }
                for (int k = 0; k < k_count; ++k) {
                    if ((active_mask & (1ULL << k)) != 0) {
                        hyp_goods[hlist[base_k + k]] = std::move(batch_good[k]);
                    }
                }
            }
        }
    }

    for (size_t hi = 0; hi < num_hyps; ++hi) {
        const auto& hyp = hyps[hi];
        BigMapGeometry g;
        double sc = 0.0;
        bool ok = false;
        if (hyp_buf_idx[hi] >= 0) {
            if (hyp_goods[hi].size() >= 12) {
                ok = impl_->verifyLayerMatches(
                    hyp.lid, q_pts, union_buffers[hyp_buf_idx[hi]].pts, hyp_goods[hi],
                    frame.size(), ui_mask, timestamp_seconds, unit_scale,
                    0.1, 6.0, g, sc, stats);
            }
        } else {
            const auto& w = hyp_wins[hi];
            ok = impl_->verifyLayerFromChunks(
                hyp.lid, q_pts, q_i8, q_n2, frame.size(), ui_mask, timestamp_seconds, unit_scale,
                w.win_min_x, w.win_min_y, w.win_max_x, w.win_max_y,
                0.1, 6.0, g, sc, stats);
        }
        if (ok) {
            global_cands.push_back({std::move(g), sc});
        }
    }
    const auto t_ver = PackClock::now();
    if (stats) {
        stats->matching_ms += std::chrono::duration<double, std::milli>(t_hough - t_glob0).count();
        stats->validation_ms += std::chrono::duration<double, std::milli>(t_ver - t_hough).count();
        stats->global_refs_checked = global_checked;
    }
    return selectBest(global_cands);
}

void PackV2::findMinimapCandidates(
    const std::vector<cv::Point2f>& query_points,
    const cv::Mat& query_descriptors_f32,
    const MinimapCrop& mm,
    double unit_scale,
    const PositionFix* hint,
    double radius,
    const SplitGates& gates,
    std::vector<PositionFix>& out_positions,
    MinimapSearchStats* stats
) const {
    out_positions.clear();
    if (stats) *stats = MinimapSearchStats{};
    if (!isValid() || query_points.size() < 6 || query_descriptors_f32.empty() ||
        query_descriptors_f32.cols != 128) {
        return;
    }

    // Fast global search via optional minimap PCA-64 int8 IVF -> 2D spatial voting -> Top-K lossless local verification.
    if (hint == nullptr && impl_->has_mm_ivf && impl_->mm_ivf_header.num_mm_features > 0) {
        const int total_q = static_cast<int>(query_points.size());
        constexpr int kMaxVoteQueries = 512;
        cv::Mat q_rs;
        if (total_q <= kMaxVoteQueries) {
            q_rs = query_descriptors_f32.clone();
        } else {
            q_rs.create(kMaxVoteQueries, 128, CV_32F);
            for (int i = 0; i < kMaxVoteQueries; ++i) {
                const int src_row = static_cast<int>((static_cast<int64_t>(i) * total_q) / kMaxVoteQueries);
                std::memcpy(q_rs.ptr<float>(i), query_descriptors_f32.ptr<float>(src_row), 128 * sizeof(float));
            }
        }
        convertToRootSift(q_rs);

        cv::Mat q_pca_f32;
        std::vector<int8_t> q_i8;
        std::vector<int32_t> q_n2;
        impl_->projectMinimapQuery(q_rs, q_pca_f32, q_i8, q_n2);

        const uint32_t nlist = impl_->mm_ivf_header.nlist;
        const int nprobe_eff = std::clamp(12, 1, static_cast<int>(nlist));
        constexpr int kMmIvfTopK = 3;
        const int n_vq = q_rs.rows;

        cv::Mat coarse_dots;
        cv::gemm(q_pca_f32, impl_->mm_ivf_centroids, 1.0, cv::Mat(), 0.0, coarse_dots, cv::GEMM_2_T);

        std::vector<std::vector<int>> list_to_queries(nlist);
        std::vector<std::pair<float, uint32_t>> c_scores(nlist);
        for (int qi = 0; qi < n_vq; ++qi) {
            const float* drow = coarse_dots.ptr<float>(qi);
            for (uint32_t cid = 0; cid < nlist; ++cid) {
                c_scores[cid] = {impl_->mm_ivf_centroid_n2[cid] - 2.0f * drow[cid], cid};
            }
            if (nprobe_eff < static_cast<int>(nlist)) {
                std::nth_element(c_scores.begin(), c_scores.begin() + nprobe_eff, c_scores.end(),
                                 [](const auto& a, const auto& b) { return a.first < b.first; });
            }
            for (int p = 0; p < nprobe_eff; ++p) {
                list_to_queries[c_scores[p].second].push_back(qi);
            }
        }

        std::vector<std::vector<AnnHit>> q_hits(n_vq);
        for (int qi = 0; qi < n_vq; ++qi) q_hits[qi].reserve(static_cast<size_t>(kMmIvfTopK) * 2);
        for (uint32_t cid = 0; cid < nlist; ++cid) {
            const auto& qs = list_to_queries[cid];
            if (qs.empty()) continue;
            const uint32_t s = impl_->mm_ivf_offsets[cid];
            const uint32_t e = impl_->mm_ivf_offsets[cid + 1];
            if (e <= s) continue;
            probeIvfList(
                qs, q_i8.data(), q_n2.data(), impl_->mm_ivf_desc, impl_->mm_ivf_n2.data(),
                s, e - s, kMmIvfTopK, q_hits);
        }

        struct VoteKey {
            uint16_t sp;
            int32_t bx;
            int32_t by;
            bool operator==(const VoteKey& o) const { return sp == o.sp && bx == o.bx && by == o.by; }
        };
        struct VoteKeyHash {
            size_t operator()(const VoteKey& k) const {
                uint64_t h = static_cast<uint64_t>(k.sp) * 0x9e3779b97f4a7c15ULL;
                h ^= static_cast<uint64_t>(static_cast<uint32_t>(k.bx)) * 0xbf58476d1ce4e5b9ULL;
                h ^= static_cast<uint64_t>(static_cast<uint32_t>(k.by)) * 0x94d049bb133111ebULL;
                h ^= (h >> 33);
                return static_cast<size_t>(h);
            }
        };
        struct VoteAccum {
            double w = 0.0;
            double w_x = 0.0;
            double w_y = 0.0;
        };

        constexpr double kCellUnits = 320.0;
        std::unordered_map<VoteKey, VoteAccum, VoteKeyHash> vote_bins;
        vote_bins.reserve(static_cast<size_t>(n_vq) * kMmIvfTopK * 2);
        for (int qi = 0; qi < n_vq; ++qi) {
            auto& hits = q_hits[qi];
            if (hits.empty()) continue;
            std::sort(hits.begin(), hits.end(), [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
            for (size_t rank = 0; rank < hits.size(); ++rank) {
                const uint32_t r_idx = hits[rank].idx;
                const uint16_t lid = impl_->mm_ivf_layers[r_idx];
                const uint16_t sp = impl_->layer_space_idx[lid];
                const double wx = impl_->mm_ivf_world_xy[static_cast<size_t>(r_idx) * 2];
                const double wy = impl_->mm_ivf_world_xy[static_cast<size_t>(r_idx) * 2 + 1];
                const double w_base = 1.0 / (1.0 + static_cast<double>(rank));
                const double bx_f = wx / kCellUnits;
                const double by_f = wy / kCellUnits;
                const int32_t bx0 = static_cast<int32_t>(std::floor(bx_f));
                const int32_t by0 = static_cast<int32_t>(std::floor(by_f));
                for (int32_t bx = bx0; bx <= bx0 + 1; ++bx) {
                    const double fx = std::max(0.0, 1.0 - std::abs(bx_f - bx));
                    if (fx <= 0.0) continue;
                    for (int32_t by = by0; by <= by0 + 1; ++by) {
                        const double fy = std::max(0.0, 1.0 - std::abs(by_f - by));
                        const double weight = w_base * fx * fy;
                        if (weight <= 0.0) continue;
                        auto& acc = vote_bins[VoteKey{sp, bx, by}];
                        acc.w += weight;
                        acc.w_x += weight * wx;
                        acc.w_y += weight * wy;
                    }
                }
            }
        }

        std::vector<std::pair<VoteKey, VoteAccum>> sorted_bins(vote_bins.begin(), vote_bins.end());
        std::sort(sorted_bins.begin(), sorted_bins.end(), [](const auto& a, const auto& b) {
            if (a.second.w != b.second.w) return a.second.w > b.second.w;
            if (a.first.sp != b.first.sp) return a.first.sp < b.first.sp;
            if (a.first.bx != b.first.bx) return a.first.bx < b.first.bx;
            return a.first.by < b.first.by;
        });

        struct SpatialPeak {
            uint16_t sp = 0;
            double x = 0.0;
            double y = 0.0;
            double votes = 0.0;
        };
        std::vector<SpatialPeak> peaks;
        constexpr size_t kMaxPeaks = 6;
        constexpr double kNmsDist = 420.0;
        for (const auto& [k, acc] : sorted_bins) {
            if (peaks.size() >= kMaxPeaks || acc.w <= 0.0) break;
            const double px = acc.w_x / acc.w;
            const double py = acc.w_y / acc.w;
            bool close = false;
            for (const auto& prev : peaks) {
                if (prev.sp == k.sp && std::hypot(px - prev.x, py - prev.y) < kNmsDist) {
                    close = true;
                    break;
                }
            }
            if (!close) {
                peaks.push_back(SpatialPeak{k.sp, px, py, acc.w});
            }
        }

        if (!peaks.empty()) {
            const double top_votes = peaks[0].votes;
            for (size_t pi = 0; pi < peaks.size(); ++pi) {
                if (pi >= 3 && peaks[pi].votes < 0.25 * top_votes) break;
                PositionFix peak_hint;
                peak_hint.space = impl_->unique_spaces[peaks[pi].sp];
                peak_hint.x = peaks[pi].x;
                peak_hint.y = peaks[pi].y;
                std::vector<PositionFix> peak_pos;
                MinimapSearchStats peak_stats;
                findMinimapCandidates(
                    query_points, query_descriptors_f32, mm, unit_scale,
                    &peak_hint, 450.0, gates, peak_pos, &peak_stats);
                if (stats) {
                    stats->ref_features_checked += peak_stats.ref_features_checked;
                    stats->chunks_checked += peak_stats.chunks_checked;
                    stats->layers_checked += peak_stats.layers_checked;
                }
                for (auto& cand : peak_pos) {
                    bool dup = false;
                    for (auto& existing : out_positions) {
                        if (existing.space == cand.space &&
                            existing.matched_surface == cand.matched_surface &&
                            std::hypot(existing.x - cand.x, existing.y - cand.y) <= 3.0 &&
                            std::abs(std::log(existing.scale / cand.scale)) <= 0.03) {
                            if (cand.score > existing.score) existing = cand;
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        out_positions.push_back(std::move(cand));
                    }
                }
            }
            return;
        }
    }

    // Convert query SIFT float32 descriptors to lossless uint8[128]
    const size_t n_q = query_points.size();
    std::vector<uint8_t> q_u8(n_q * 128);
    for (size_t qi = 0; qi < n_q; ++qi) {
        const float* src = query_descriptors_f32.ptr<float>(static_cast<int>(qi));
        uint8_t* dst = q_u8.data() + qi * 128;
        for (int d = 0; d < 128; ++d) {
            dst[d] = cv::saturate_cast<uchar>(std::lround(src[d]));
        }
    }

    // Group candidate minimap features from relevant spatial chunks.
    // Non-surface (underground/multi-floor) layers stay isolated per layer_id so overlapping
    // floors never compete in Lowe's ratio test. Surface mosaic tiles (id "surface_*") with the
    // same (space, units_per_px) are stitched into one virtual mosaic grid so minimap crops
    // straddling tile seams match seamlessly in a single RANSAC pass.
    auto isSurfaceLayer = [](const PackV2LayerInfo& info) -> bool {
        return info.id.rfind("surface_", 0) == 0;
    };
    struct GroupKey {
        bool is_surface = false;
        uint16_t lid = 0;
        std::string space;
        int64_t upp_milli = 0;
        bool operator<(const GroupKey& o) const {
            if (is_surface != o.is_surface) return is_surface < o.is_surface;
            if (!is_surface) return lid < o.lid;
            if (space != o.space) return space < o.space;
            return upp_milli < o.upp_milli;
        }
    };
    struct SurfaceGroupMeta {
        double base_ox = 0.0;
        double base_oy = 0.0;
        double upp = 1.0;
        std::string space;
        std::vector<uint16_t> all_lids;
    };
    std::map<GroupKey, SurfaceGroupMeta> surface_meta;
    for (uint16_t lid = 0; lid < static_cast<uint16_t>(impl_->layers.size()); ++lid) {
        const auto& lm = impl_->layers[lid];
        if ((lm.info.flags & kPackV2LayerFlagMinimap) == 0 || !isSurfaceLayer(lm.info)) continue;
        GroupKey gk{true, 0, lm.info.space, static_cast<int64_t>(std::llround(lm.info.units_per_px * 1000.0))};
        auto it = surface_meta.find(gk);
        if (it == surface_meta.end()) {
            surface_meta.emplace(gk, SurfaceGroupMeta{
                lm.info.origin_x, lm.info.origin_y, lm.info.units_per_px, lm.info.space, {lid}
            });
        } else {
            it->second.base_ox = std::min(it->second.base_ox, lm.info.origin_x);
            it->second.base_oy = std::min(it->second.base_oy, lm.info.origin_y);
            it->second.all_lids.push_back(lid);
        }
    }

    struct GroupFeatures {
        std::vector<std::pair<cv::Point2f, const uint8_t*>> rfeats;
        std::set<uint16_t> active_lids;
    };
    std::vector<std::shared_ptr<const MappedChunk>> pinned;
    std::map<GroupKey, GroupFeatures> per_group;

    // Scale-aware spatial feature padding so dense-unit spaces (e.g. Temple of Space kzsd2 where
    // rel_scale ~0.66 gives a ~355-unit minimap radius) never clip outer minimap features.
    const double mm_pad = (hint && hint->scale > 1e-6)
        ? std::clamp(0.8 * std::max(mm.gray.cols, mm.gray.rows) / hint->scale, 200.0, 600.0)
        : 450.0;
    const double pad = hint ? (radius + mm_pad) : 0.0;
    for (const auto& cm : impl_->chunks) {
        if (cm.num_mm_features == 0) continue;
        if (hint != nullptr) {
            if (cm.space != hint->space) continue;
            if (hint->x < cm.min_x - pad || hint->x > cm.max_x + pad ||
                hint->y < cm.min_y - pad || hint->y > cm.max_y + pad) {
                continue;
            }
        }
        if (stats) ++stats->chunks_checked;
        auto mc = impl_->getChunk(cm.chunk_id);
        if (!mc) continue;
        pinned.push_back(mc);
        const uint32_t n = mc->header.num_mm_features;
        for (uint32_t i = 0; i < n; ++i) {
            const uint16_t lid = mc->mm_layers[i];
            if (lid >= impl_->layers.size()) continue;
            const auto& lm = impl_->layers[lid];
            if ((lm.info.flags & kPackV2LayerFlagMinimap) == 0) continue;
            const float rx = mc->mm_pts[i * 2];
            const float ry = mc->mm_pts[i * 2 + 1];
            const double wx = rx * lm.info.units_per_px + lm.info.origin_x;
            const double wy = ry * lm.info.units_per_px + lm.info.origin_y;
            if (hint != nullptr) {
                if (std::abs(wx - hint->x) > pad || std::abs(wy - hint->y) > pad) continue;
            }
            const bool surf = isSurfaceLayer(lm.info);
            GroupKey gk = surf
                ? GroupKey{true, 0, lm.info.space, static_cast<int64_t>(std::llround(lm.info.units_per_px * 1000.0))}
                : GroupKey{false, lid, {}, 0};
            auto& gf = per_group[gk];
            gf.active_lids.insert(lid);
            if (surf) {
                const auto& sm = surface_meta.at(gk);
                const float mx = (sm.all_lids.size() == 1)
                    ? rx
                    : static_cast<float>((wx - sm.base_ox) / sm.upp);
                const float my = (sm.all_lids.size() == 1)
                    ? ry
                    : static_cast<float>((wy - sm.base_oy) / sm.upp);
                gf.rfeats.emplace_back(cv::Point2f(mx, my), mc->mm_desc + static_cast<size_t>(i) * 128);
            } else {
                gf.rfeats.emplace_back(cv::Point2f(rx, ry), mc->mm_desc + static_cast<size_t>(i) * 128);
            }
            if (stats) ++stats->ref_features_checked;
        }
    }

    for (const auto& [gk, gf] : per_group) {
        const auto& rfeats = gf.rfeats;
        if (rfeats.size() < 6) continue;
        if (stats) stats->layers_checked += static_cast<int>(gf.active_lids.size());
        const double upp = gk.is_surface ? surface_meta.at(gk).upp : impl_->layers[gk.lid].info.units_per_px;
        const double base_ox = gk.is_surface ? surface_meta.at(gk).base_ox : impl_->layers[gk.lid].info.origin_x;
        const double base_oy = gk.is_surface ? surface_meta.at(gk).base_oy : impl_->layers[gk.lid].info.origin_y;
        const std::string& space = gk.is_surface ? surface_meta.at(gk).space : impl_->layers[gk.lid].info.space;

        std::vector<MatchItem> good;
        matchMinimapLayerU8_128(q_u8.data(), n_q, rfeats, good);
        if (good.size() < 6) continue;
        std::sort(good.begin(), good.end(), [](const MatchItem& a, const MatchItem& b) { return a.d2 < b.d2; });

        std::vector<cv::Point2f> src;
        std::vector<cv::Point2f> dst;
        std::set<std::pair<int, int>> used_q;
        std::set<std::pair<int, int>> used_r;
        for (const auto& m : good) {
            const auto& qp = query_points[m.q];
            const auto& rp = rfeats[m.r].first;
            const auto qk = std::make_pair(static_cast<int>(std::llround(qp.x * 2.0f)),
                                           static_cast<int>(std::llround(qp.y * 2.0f)));
            const auto rk = std::make_pair(static_cast<int>(std::llround(rp.x * upp * 2.0)),
                                           static_cast<int>(std::llround(rp.y * upp * 2.0)));
            if (used_q.insert(qk).second && used_r.insert(rk).second) {
                src.push_back(qp);
                dst.push_back(rp);
            }
        }
        if (src.size() < 6) continue;

        cv::Mat inliers;
        const double thresh_px = std::max(0.5, 4.0 * unit_scale);
        cv::Mat M_r2f = cv::estimateAffinePartial2D(dst, src, inliers, cv::RANSAC, thresh_px);
        if (M_r2f.empty() || inliers.empty() || M_r2f.rows != 2 || M_r2f.cols != 3 || !cv::checkRange(M_r2f)) {
            continue;
        }
        const double r_scale = std::hypot(M_r2f.at<double>(0, 0), M_r2f.at<double>(1, 0));
        if (!std::isfinite(r_scale) || r_scale < 1e-6) continue;
        cv::Mat M;
        cv::invertAffineTransform(M_r2f, M);
        if (M.empty() || !cv::checkRange(M)) continue;

        const double m00 = M.at<double>(0, 0), m01 = M.at<double>(0, 1), m02 = M.at<double>(0, 2);
        const double m10 = M.at<double>(1, 0), m11 = M.at<double>(1, 1), m12 = M.at<double>(1, 2);
        const double size = std::hypot(m00, m10);
        if (!std::isfinite(size) || size < 1e-6) continue;
        const double scale = 1.0 / (size * upp);
        const double rotation = std::atan2(m10, m00) * (180.0 / CV_PI);
        if (std::abs(rotation) > 2.0 || !(scale / unit_scale >= 0.4 && scale / unit_scale <= 3.8)) {
            continue;
        }

        std::vector<cv::Point2f> inlier_pts;
        std::vector<double> errors;
        for (size_t i = 0; i < src.size(); ++i) {
            if (inliers.at<uchar>(static_cast<int>(i)) != 0) {
                inlier_pts.push_back(src[i]);
                const double px = m00 * src[i].x + m01 * src[i].y + m02;
                const double py = m10 * src[i].x + m11 * src[i].y + m12;
                errors.push_back(std::hypot(px - dst[i].x, py - dst[i].y) / size);
            }
        }
        if (static_cast<int>(inlier_pts.size()) < gates.min_inliers) continue;

        const double center_rx = m00 * mm.lx + m01 * mm.ly + m02;
        const double center_ry = m10 * mm.lx + m11 * mm.ly + m12;
        const double wx = center_rx * upp + base_ox;
        const double wy = center_ry * upp + base_oy;
        if (hint != nullptr && std::hypot(wx - hint->x, wy - hint->y) > radius) continue;

        // Support & gates via layer context thumbnail(s)
        cv::Mat projected;
        if (!gk.is_surface || surface_meta.at(gk).all_lids.size() == 1) {
            const uint16_t single_lid = gk.is_surface ? surface_meta.at(gk).all_lids[0] : gk.lid;
            const auto& lm = impl_->layers[single_lid];
            cv::warpAffine(lm.thumbContextMat(), projected, lm.scaledMatrixForThumb(M),
                           mm.gray.size(), cv::WARP_INVERSE_MAP | cv::INTER_NEAREST);
        } else {
            projected = cv::Mat::zeros(mm.gray.size(), CV_8UC1);
            const double r_world = 0.75 * std::hypot(mm.gray.cols, mm.gray.rows) / std::max(scale, 1e-6);
            for (uint16_t lid : surface_meta.at(gk).all_lids) {
                const auto& lm = impl_->layers[lid];
                const double lx0 = lm.info.origin_x;
                const double ly0 = lm.info.origin_y;
                const double lx1 = lx0 + lm.info.width * lm.info.units_per_px;
                const double ly1 = ly0 + lm.info.height * lm.info.units_per_px;
                if (wx + r_world < lx0 || wx - r_world > lx1 ||
                    wy + r_world < ly0 || wy - r_world > ly1) {
                    continue;
                }
                cv::Mat M_tile = M.clone();
                M_tile.at<double>(0, 2) -= (lm.info.origin_x - base_ox) / upp;
                M_tile.at<double>(1, 2) -= (lm.info.origin_y - base_oy) / upp;
                cv::Mat tile_proj;
                cv::warpAffine(lm.thumbContextMat(), tile_proj, lm.scaledMatrixForThumb(M_tile),
                               mm.gray.size(), cv::WARP_INVERSE_MAP | cv::INTER_NEAREST);
                cv::bitwise_or(projected, tile_proj, projected);
            }
        }
        cv::Mat scene = cv::Mat::zeros(mm.gray.size(), CV_8UC1);
        for (int y = 0; y < scene.rows; ++y) {
            const uchar* p_row = projected.ptr<uchar>(y);
            const uchar* m_row = mm.mask.ptr<uchar>(y);
            uchar* s_row = scene.ptr<uchar>(y);
            for (int x = 0; x < scene.cols; ++x) {
                if (p_row[x] > 127 && m_row[x] > 0) s_row[x] = 255;
            }
        }
        std::vector<cv::Point> footprint;
        cv::findNonZero(scene, footprint);
        if (footprint.size() < 3) continue;
        std::vector<cv::Point> scene_hull;
        cv::convexHull(footprint, scene_hull);
        const double total_area = cv::contourArea(scene_hull);
        if (total_area <= 0.0) continue;

        cv::Mat near_scene;
        cv::dilate(scene, near_scene, cv::Mat::ones(5, 5, CV_8UC1));
        std::vector<cv::Point2f> pts;
        for (const auto& pt : inlier_pts) {
            const int ix = static_cast<int>(std::llround(pt.x));
            const int iy = static_cast<int>(std::llround(pt.y));
            if (ix >= 0 && ix < near_scene.cols && iy >= 0 && iy < near_scene.rows &&
                near_scene.at<uchar>(iy, ix) > 0) {
                pts.push_back(pt);
            }
        }
        if (static_cast<int>(pts.size()) < gates.min_inliers) continue;
        std::vector<cv::Point2f> pts_hull;
        cv::convexHull(pts, pts_hull);
        const double support = std::min(1.0, cv::contourArea(pts_hull) / total_area);
        const double err_px = medianDouble(std::move(errors));
        const double fraction = static_cast<double>(inlier_pts.size()) / static_cast<double>(src.size());
        if (support < gates.min_scene_support || err_px > gates.max_error_px ||
            fraction < gates.min_inlier_fraction) {
            continue;
        }

        PositionFix fix;
        fix.space = space;
        fix.x = wx;
        fix.y = wy;
        fix.scale = scale;
        fix.rotation = rotation;
        fix.support = support;
        fix.inliers = static_cast<int>(inlier_pts.size());
        fix.error_px = err_px;
        fix.score = 0.5 * support + 0.3 * fraction + 0.2 * std::exp(-err_px);
        fix.matched_surface = gk.is_surface;
        out_positions.push_back(std::move(fix));
    }
}

LayerDecision PackV2::classifyMinimapLayer(
    const MinimapCrop& mm,
    const PositionFix& fix,
    const SplitGates& gates,
    bool prefer_surface_from_match
) const {
    if (!isValid()) return LayerDecision{};
    std::vector<const LayerMeta*> available;
    const LayerMeta* best_surface = nullptr;
    double best_surface_margin = -1.0;
    for (const auto& lm : impl_->layers) {
        if ((lm.info.flags & kPackV2LayerFlagMinimap) == 0 || lm.info.space != fix.space) continue;
        const double mx0 = lm.info.origin_x;
        const double my0 = lm.info.origin_y;
        const double mx1 = mx0 + lm.info.width * lm.info.units_per_px;
        const double my1 = my0 + lm.info.height * lm.info.units_per_px;
        if (fix.x >= mx0 && fix.x <= mx1 && fix.y >= my0 && fix.y <= my1) {
            if (lm.info.id.rfind("surface_", 0) == 0) {
                const double margin = std::min({fix.x - mx0, mx1 - fix.x, fix.y - my0, my1 - fix.y});
                const bool better = (best_surface == nullptr) ||
                    (lm.info.units_per_px < best_surface->info.units_per_px - 1e-6) ||
                    (std::abs(lm.info.units_per_px - best_surface->info.units_per_px) <= 1e-6 &&
                     (margin > best_surface_margin + 1e-6 ||
                      (std::abs(margin - best_surface_margin) <= 1e-6 && lm.info.id < best_surface->info.id)));
                if (better) {
                    best_surface = &lm;
                    best_surface_margin = margin;
                }
            } else {
                const double tx_f = (fix.x - mx0) / (lm.info.width * lm.info.units_per_px) * lm.thumb_w;
                const double ty_f = (fix.y - my0) / (lm.info.height * lm.info.units_per_px) * lm.thumb_h;
                const int tx = static_cast<int>(std::floor(tx_f));
                const int ty = static_cast<int>(std::floor(ty_f));
                const cv::Mat act = lm.thumbActiveMat();
                bool on_active = false;
                for (int dy = -1; dy <= 1 && !on_active; ++dy) {
                    const int py = ty + dy;
                    if (py < 0 || py >= act.rows) continue;
                    const uchar* row = act.ptr<uchar>(py);
                    for (int dx = -1; dx <= 1; ++dx) {
                        const int px = tx + dx;
                        if (px >= 0 && px < act.cols && row[px] > 127) {
                            on_active = true;
                            break;
                        }
                    }
                }
                if (on_active) {
                    available.push_back(&lm);
                }
            }
        }
    }
    if (best_surface != nullptr) {
        if (prefer_surface_from_match) {
            LayerDecision d;
            d.layer = best_surface->info.id;
            d.mode = "known";
            d.reason = "surface geometric match";
            return d;
        }
        available.push_back(best_surface);
    }
    if (available.empty()) {
        LayerDecision d;
        d.reason = "no models for position coordinates";
        return d;
    }
    if (available.size() == 1) {
        LayerDecision d;
        d.layer = available[0]->info.id;
        d.mode = "known";
        d.reason = "single layer for position";
        return d;
    }

    std::vector<const LayerMeta*> filtered;
    std::vector<cv::Mat> images;
    std::vector<cv::Mat> footprints;
    filtered.reserve(available.size());
    images.reserve(available.size());
    footprints.reserve(available.size());
    const double angle = fix.rotation * (CV_PI / 180.0);
    for (const auto* lm : available) {
        const double denom = fix.scale * lm->info.units_per_px;
        const double a = std::cos(angle) / denom;
        const double b = std::sin(angle) / denom;
        const double cx = (fix.x - lm->info.origin_x) / lm->info.units_per_px;
        const double cy = (fix.y - lm->info.origin_y) / lm->info.units_per_px;
        cv::Mat M(2, 3, CV_64F);
        M.at<double>(0, 0) = a;  M.at<double>(0, 1) = -b; M.at<double>(0, 2) = cx - (a * mm.lx - b * mm.ly);
        M.at<double>(1, 0) = b;  M.at<double>(1, 1) = a;  M.at<double>(1, 2) = cy - (b * mm.lx + a * mm.ly);
        const cv::Mat Mt = lm->scaledMatrixForThumb(M);
        cv::Mat w_gray, w_act, bin_act, masked_act;
        cv::warpAffine(lm->thumbActiveMat(), w_act, Mt, mm.gray.size(), cv::WARP_INVERSE_MAP | cv::INTER_NEAREST);
        cv::threshold(w_act, bin_act, 127, 255, cv::THRESH_BINARY);
        cv::bitwise_and(bin_act, mm.mask, masked_act);
        const bool is_surf = (lm->info.id.rfind("surface_", 0) == 0);
        if (!is_surf && cv::countNonZero(masked_act) < gates.min_active_pixels) {
            continue;
        }
        cv::warpAffine(lm->thumbGrayMat(), w_gray, Mt, mm.gray.size(), cv::WARP_INVERSE_MAP | cv::INTER_LINEAR);
        filtered.push_back(lm);
        images.push_back(std::move(w_gray));
        footprints.push_back(std::move(bin_act));
    }
    if (filtered.empty()) {
        LayerDecision d;
        d.reason = "no active layer pixels in minimap";
        return d;
    }
    if (filtered.size() == 1) {
        LayerDecision d;
        d.layer = filtered[0]->info.id;
        d.mode = "known";
        d.reason = "single active layer for position";
        return d;
    }

    auto [evidence, reason] = appearanceErrors(mm.gray, images, footprints, mm.mask, gates);
    if (evidence.empty()) {
        LayerDecision d;
        d.reason = reason;
        return d;
    }
    for (size_t i = 0; i < filtered.size(); ++i) {
        evidence[i].layer = filtered[i]->info.id;
    }
    std::sort(evidence.begin(), evidence.end(), [](const LayerScore& a, const LayerScore& b) {
        return a.error < b.error;
    });
    const LayerScore& best = evidence[0];
    const LayerScore& runner = evidence[1];
    const double margin = runner.error - best.error;
    LayerDecision d;
    d.error = best.error;
    d.margin = margin;
    d.evidence = evidence;
    const bool strong_corr_win = (best.error <= gates.max_layer_error &&
                                  best.correlation >= 0.50 &&
                                  (best.correlation - runner.correlation) >= 0.15 &&
                                  margin >= 3.0 &&
                                  best.active_pixels >= gates.min_active_pixels);
    if (!strong_corr_win &&
        (best.error > gates.max_layer_error || margin < gates.min_layer_margin ||
         best.correlation < gates.min_layer_correlation || best.active_pixels < gates.min_active_pixels)) {
        d.reason = "weak or ambiguous floor appearance";
        return d;
    }
    d.layer = best.layer;
    d.mode = "candidate";
    d.reason = "appearance";
    return d;
}

BigMapLayerClassification PackV2::classifyBigMapLayer(
    const cv::Mat& frame_gray,
    const cv::Size& orig_frame_size,
    const BigMapGeometry& geom,
    int clip_right_px
) const {
    BigMapLayerClassification out;
    if (!isValid() || frame_gray.empty() || frame_gray.type() != CV_8UC1 ||
        orig_frame_size.width <= 0 || orig_frame_size.height <= 0 ||
        geom.space.empty() || geom.matrix.empty() ||
        geom.matrix.rows != 2 || geom.matrix.cols != 3) {
        out.reason = "invalid input";
        return out;
    }

    constexpr int kWorkH = 180;
    const double ws = static_cast<double>(kWorkH) / static_cast<double>(orig_frame_size.height);
    const int ww = std::max(1, static_cast<int>(std::lround(orig_frame_size.width * ws)));
    cv::Mat gray;
    if (frame_gray.rows == kWorkH && frame_gray.cols == ww) {
        gray = frame_gray;
    } else {
        cv::resize(frame_gray, gray, cv::Size(ww, kWorkH), 0.0, 0.0, cv::INTER_AREA);
    }

    // Detect right side panel from bright uniform gray (or explicit clip_right_px)
    bool panel_open = (clip_right_px > 0 && clip_right_px < orig_frame_size.width);
    if (!panel_open) {
        const int py0 = static_cast<int>(kWorkH * 0.35);
        const int py1 = static_cast<int>(kWorkH * 0.75);
        const int px0 = static_cast<int>(ww * 0.78);
        const int px1 = static_cast<int>(ww * 0.96);
        int bright = 0, total = 0;
        for (int y = py0; y < py1; ++y) {
            const uchar* row = gray.ptr<uchar>(y);
            for (int x = px0; x < px1; ++x) {
                if (row[x] >= 190 && row[x] <= 245) ++bright;
                ++total;
            }
        }
        if (total > 0 && static_cast<double>(bright) / static_cast<double>(total) > 0.45) {
            panel_open = true;
        }
    }

    int right_cut = static_cast<int>(ww * (panel_open ? 0.63 : 0.87));
    if (clip_right_px > 0 && clip_right_px < orig_frame_size.width) {
        right_cut = std::min(right_cut, static_cast<int>(std::floor(clip_right_px * ws)));
    }
    const int y_top = static_cast<int>(kWorkH * 0.14);
    const int y_bot = static_cast<int>(kWorkH * 0.88);
    const int x_left = static_cast<int>(ww * 0.12);

    cv::Mat valid_px = cv::Mat::zeros(kWorkH, ww, CV_8UC1);
    for (int y = y_top; y < y_bot; ++y) {
        const uchar* grow = gray.ptr<uchar>(y);
        uchar* vrow = valid_px.ptr<uchar>(y);
        for (int x = x_left; x < right_cut; ++x) {
            if (grow[x] < 215) vrow[x] = 255;
        }
    }

    cv::Mat M_k2w = geom.matrix * ws;
    cv::Mat M_w2k;
    cv::invertAffineTransform(M_k2w, M_w2k);
    if (M_w2k.empty() || !cv::checkRange(M_w2k)) {
        out.reason = "singular matrix";
        return out;
    }

    const double a00 = M_w2k.at<double>(0, 0), a01 = M_w2k.at<double>(0, 1), a02 = M_w2k.at<double>(0, 2);
    const double a10 = M_w2k.at<double>(1, 0), a11 = M_w2k.at<double>(1, 1), a12 = M_w2k.at<double>(1, 2);
    double wx0 = std::numeric_limits<double>::infinity();
    double wy0 = std::numeric_limits<double>::infinity();
    double wx1 = -std::numeric_limits<double>::infinity();
    double wy1 = -std::numeric_limits<double>::infinity();
    const double cx_arr[4] = {0.0, static_cast<double>(ww), 0.0, static_cast<double>(ww)};
    const double cy_arr[4] = {0.0, 0.0, static_cast<double>(kWorkH), static_cast<double>(kWorkH)};
    for (int i = 0; i < 4; ++i) {
        const double wx = a00 * cx_arr[i] + a01 * cy_arr[i] + a02;
        const double wy = a10 * cx_arr[i] + a11 * cy_arr[i] + a12;
        wx0 = std::min(wx0, wx); wy0 = std::min(wy0, wy);
        wx1 = std::max(wx1, wx); wy1 = std::max(wy1, wy);
    }

    auto buildMt = [&](const LayerMeta& lm) {
        const double sx = (static_cast<double>(lm.thumb_w) / static_cast<double>(lm.info.width)) / lm.info.units_per_px;
        const double sy = (static_cast<double>(lm.thumb_h) / static_cast<double>(lm.info.height)) / lm.info.units_per_px;
        cv::Mat Mt(2, 3, CV_64F);
        Mt.at<double>(0, 0) = a00 * sx;
        Mt.at<double>(0, 1) = a01 * sx;
        Mt.at<double>(0, 2) = (a02 - lm.info.origin_x) * sx;
        Mt.at<double>(1, 0) = a10 * sy;
        Mt.at<double>(1, 1) = a11 * sy;
        Mt.at<double>(1, 2) = (a12 - lm.info.origin_y) * sy;
        return Mt;
    };

    // Quick check if any non-surface layer in geom.space overlaps the visible world AABB.
    std::vector<const LayerMeta*> ug_overlapping;
    for (const auto& lm : impl_->layers) {
        if (lm.info.space != geom.space) continue;
        if (lm.info.id.rfind("surface_", 0) == 0) continue;
        const double lx0 = lm.info.origin_x;
        const double ly0 = lm.info.origin_y;
        const double lx1 = lx0 + lm.info.width * lm.info.units_per_px;
        const double ly1 = ly0 + lm.info.height * lm.info.units_per_px;
        if (lx1 < wx0 || lx0 > wx1 || ly1 < wy0 || ly0 > wy1) continue;
        ug_overlapping.push_back(&lm);
    }
    if (ug_overlapping.empty()) {
        out.mode = "surface";
        out.is_surface = true;
        out.score = 1.0;
        out.margin = 1.0;
        out.reason = "no overlapping non-surface layers";
        return out;
    }

    // Build surface baseline thumbnail composite at 180p
    cv::Mat surf_gray = cv::Mat::zeros(kWorkH, ww, CV_8UC1);
    cv::Mat surf_mask = cv::Mat::zeros(kWorkH, ww, CV_8UC1);
    for (const auto& lm : impl_->layers) {
        if (lm.info.space != geom.space) continue;
        if (lm.info.id.rfind("surface_", 0) != 0) continue;
        if ((lm.info.flags & kPackV2LayerFlagBigMap) == 0) continue;
        const double lx0 = lm.info.origin_x;
        const double ly0 = lm.info.origin_y;
        const double lx1 = lx0 + lm.info.width * lm.info.units_per_px;
        const double ly1 = ly0 + lm.info.height * lm.info.units_per_px;
        if (lx1 < wx0 || lx0 > wx1 || ly1 < wy0 || ly0 > wy1) continue;
        cv::Mat wg, wa;
        const cv::Mat Mt = buildMt(lm);
        cv::warpAffine(lm.thumbGrayMat(), wg, Mt, cv::Size(ww, kWorkH), cv::WARP_INVERSE_MAP | cv::INTER_LINEAR);
        cv::warpAffine(lm.thumbActiveMat(), wa, Mt, cv::Size(ww, kWorkH), cv::WARP_INVERSE_MAP | cv::INTER_NEAREST);
        for (int y = y_top; y < y_bot; ++y) {
            const uchar* gr = wg.ptr<uchar>(y);
            const uchar* ar = wa.ptr<uchar>(y);
            uchar* sg = surf_gray.ptr<uchar>(y);
            uchar* sm = surf_mask.ptr<uchar>(y);
            for (int x = x_left; x < right_cut; ++x) {
                if (ar[x] > 127 && gr[x] > 5) {
                    sg[x] = gr[x];
                    sm[x] = 255;
                }
            }
        }
    }

    auto evalNccAndErr = [](const std::vector<double>& q, const std::vector<double>& p,
                            double& out_ncc, double& out_err) {
        const size_t n = q.size();
        if (n < 20) {
            out_ncc = 0.0;
            out_err = 999.0;
            return;
        }
        double qm = 0.0, pm = 0.0;
        for (size_t i = 0; i < n; ++i) {
            qm += q[i];
            pm += p[i];
        }
        qm /= static_cast<double>(n);
        pm /= static_cast<double>(n);
        double cov = 0.0, vq = 0.0, vp = 0.0;
        for (size_t i = 0; i < n; ++i) {
            const double dq = q[i] - qm;
            const double dp = p[i] - pm;
            cov += dq * dp;
            vq += dq * dq;
            vp += dp * dp;
        }
        out_ncc = (vq > 1e-3 && vp > 1e-3) ? (cov / std::sqrt(vq * vp)) : 0.0;
        const double gain = (vp > 1e-3) ? std::clamp(cov / vp, 0.3, 2.5) : 1.0;
        std::vector<double> diff(n);
        for (size_t i = 0; i < n; ++i) diff[i] = q[i] - gain * p[i];
        const double off = medianDouble(diff);
        std::vector<double> aerr(n);
        for (size_t i = 0; i < n; ++i) aerr[i] = std::abs(q[i] - (gain * p[i] + off));
        out_err = medianDouble(std::move(aerr));
    };

    // Separable MORPH_RECT dilation is O(1) per pixel (~10x faster than MORPH_ELLIPSE) with equivalent border ring.
    const cv::Mat k_dil = cv::getStructuringElement(cv::MORPH_RECT, cv::Size(15, 15));
    struct ScoredUg {
        double score = -1e9;
        double surf_score = -1e9;
        double ncc_r = 0.0;
        double in_ratio = 0.0;
        const LayerMeta* lm = nullptr;
    };
    std::vector<ScoredUg> scored;
    scored.reserve(ug_overlapping.size());

    std::vector<double> q_vals, p_vals, sq_vals, sp_vals, ratios;
    for (const auto* lm : ug_overlapping) {
        const cv::Mat Mt = buildMt(*lm);
        cv::Mat wa;
        cv::warpAffine(lm->thumbActiveMat(), wa, Mt, cv::Size(ww, kWorkH), cv::WARP_INVERSE_MAP | cv::INTER_NEAREST);
        int n_act = 0;
        for (int y = y_top; y < y_bot; ++y) {
            const uchar* ar = wa.ptr<uchar>(y);
            const uchar* vr = valid_px.ptr<uchar>(y);
            for (int x = x_left; x < right_cut; ++x) {
                if (ar[x] > 127 && vr[x] > 0) ++n_act;
            }
        }
        if (n_act < 25) continue;

        cv::Mat wg, wc, wa_bin, dil;
        cv::warpAffine(lm->thumbGrayMat(), wg, Mt, cv::Size(ww, kWorkH), cv::WARP_INVERSE_MAP | cv::INTER_LINEAR);
        cv::warpAffine(lm->thumbContextMat(), wc, Mt, cv::Size(ww, kWorkH), cv::WARP_INVERSE_MAP | cv::INTER_NEAREST);
        cv::threshold(wa, wa_bin, 127, 255, cv::THRESH_BINARY);
        cv::dilate(wa_bin, dil, k_dil);

        int n_ctx_roi = 0;
        for (int y = y_top; y < y_bot; ++y) {
            const uchar* ar = wa_bin.ptr<uchar>(y);
            const uchar* dr = dil.ptr<uchar>(y);
            const uchar* cr = wc.ptr<uchar>(y);
            const uchar* vr = valid_px.ptr<uchar>(y);
            const uchar* gr = wg.ptr<uchar>(y);
            for (int x = x_left; x < right_cut; ++x) {
                if (vr[x] > 0 && gr[x] > 0 && (ar[x] > 0 || (dr[x] > 0 && cr[x] > 127))) {
                    ++n_ctx_roi;
                }
            }
        }
        const bool expand_single_floor = (n_ctx_roi < static_cast<int>(n_act * 1.3));

        q_vals.clear(); p_vals.clear();
        sq_vals.clear(); sp_vals.clear();
        ratios.clear();
        for (int y = y_top; y < y_bot; ++y) {
            const uchar* frow = gray.ptr<uchar>(y);
            const uchar* grow = wg.ptr<uchar>(y);
            const uchar* arow = wa_bin.ptr<uchar>(y);
            const uchar* drow = dil.ptr<uchar>(y);
            const uchar* crow = wc.ptr<uchar>(y);
            const uchar* vrow = valid_px.ptr<uchar>(y);
            const uchar* sgrow = surf_gray.ptr<uchar>(y);
            const uchar* smrow = surf_mask.ptr<uchar>(y);
            for (int x = x_left; x < right_cut; ++x) {
                if (vrow[x] == 0 || grow[x] == 0) continue;
                const bool in_roi = expand_single_floor
                    ? (arow[x] > 0 || drow[x] > 0)
                    : (arow[x] > 0 || (drow[x] > 0 && crow[x] > 127));
                if (!in_roi) continue;
                const double fv = static_cast<double>(frow[x]);
                const double gv = static_cast<double>(grow[x]);
                q_vals.push_back(fv);
                p_vals.push_back(gv);
                if (arow[x] > 0 && grow[x] > 25) {
                    ratios.push_back(fv / gv);
                }
                if (smrow[x] > 0) {
                    sq_vals.push_back(fv);
                    sp_vals.push_back(static_cast<double>(sgrow[x]));
                }
            }
        }
        if (q_vals.size() < 40) continue;

        const double in_ratio = (ratios.size() >= 20) ? medianDouble(std::move(ratios)) : 0.0;
        double ncc_r = 0.0, err_r = 999.0;
        evalNccAndErr(q_vals, p_vals, ncc_r, err_r);
        double ncc_s = 0.0, err_s = 999.0;
        if (sq_vals.size() >= 30) {
            evalNccAndErr(sq_vals, sp_vals, ncc_s, err_s);
        }
        const double ug_score = ncc_r * std::min(1.15, in_ratio) - 0.012 * err_r;
        const double surf_score = ncc_s - 0.012 * err_s;
        scored.push_back(ScoredUg{ug_score, surf_score, ncc_r, in_ratio, lm});
    }

    if (scored.empty()) {
        out.mode = "surface";
        out.is_surface = true;
        out.score = 1.0;
        out.margin = 1.0;
        out.reason = "no active non-surface pixels in viewport";
        return out;
    }

    std::sort(scored.begin(), scored.end(), [](const ScoredUg& a, const ScoredUg& b) {
        return a.score > b.score;
    });
    const auto& top = scored[0];
    const double m_run = (scored.size() > 1) ? (top.score - scored[1].score) : 1.0;
    const double m_surf = top.score - top.surf_score;
    out.score = top.score;
    out.margin = std::min(m_run, m_surf);
    out.in_ratio = top.in_ratio;
    out.ncc = top.ncc_r;
    out.surf_score = top.surf_score;

    const bool strong_layer = (top.in_ratio >= 0.68 && top.ncc_r >= 0.55 && m_surf >= 0.02 && m_run >= 0.03);
    const bool clear_contrast_layer = (top.in_ratio >= 0.68 && top.in_ratio <= 1.15 &&
                                       top.ncc_r >= 0.44 && m_surf >= 0.15 && m_run >= 0.025);
    if (strong_layer || clear_contrast_layer) {
        out.mode = "layer";
        out.is_surface = false;
        out.layer_id = top.lm->info.id;
        out.layer_name = top.lm->info.name;
        out.reason = "content active_mask match";
        return out;
    }
    if (top.ncc_r < 0.45 || top.surf_score >= top.score) {
        out.mode = "surface";
        out.is_surface = true;
        out.reason = "surface baseline dominates";
        return out;
    }
    out.mode = "unknown";
    out.is_surface = false;
    out.reason = "ambiguous floor appearance";
    return out;
}

MinimapTrackerV2::MinimapTrackerV2(
    std::shared_ptr<const PackV2> pack,
    double unit_scale,
    SplitGates gates
) : pack_(std::move(pack)), unit_(unit_scale), gates_(gates) {
    reset();
}

void MinimapTrackerV2::reset() {
    has_hint_ = false;
    has_last_t_ = false;
    has_pending_ = false;
    failures_ = 0;
    layer_latch_.reset();
}

void MinimapTrackerV2::setBigMapSoftHint(
    const std::string& space,
    double x,
    double y,
    double radius,
    double timestamp_s
) {
    if (space.empty() || !std::isfinite(x) || !std::isfinite(y) ||
        !std::isfinite(radius) || radius <= 0.0 || !std::isfinite(timestamp_s)) {
        return;
    }
    has_bigmap_hint_ = true;
    bigmap_hint_ = PositionFix{};
    bigmap_hint_.space = space;
    bigmap_hint_.x = x;
    bigmap_hint_.y = y;
    bigmap_hint_radius_ = std::clamp(radius, 250.0, 1600.0);
    bigmap_hint_t_ = timestamp_s;
    bigmap_hint_misses_ = 0;
}

TrackingStepResult MinimapTrackerV2::update(const MinimapCrop& mm, double timestamp_s) {
    const double dt = has_last_t_ ? (timestamp_s - last_t_) : 0.0;
    if (dt > 2.0) has_hint_ = false;
    if (has_soft_hint_) {
        const double soft_age = timestamp_s - soft_hint_t_;
        if (soft_age < 0.0 || soft_age > 120.0) {
            has_soft_hint_ = false;
        }
    }
    if (has_bigmap_hint_) {
        const double bm_age = timestamp_s - bigmap_hint_t_;
        if (bm_age < 0.0 || bm_age > 120.0) {
            has_bigmap_hint_ = false;
        }
    }

    const auto t0 = PackClock::now();
    const int up = (mm.gray.rows >= 256 && mm.gray.cols >= 256) ? 1 : 2;
    std::vector<cv::Point2f> q_pts;
    cv::Mat q_desc;
    extractMinimapQueryU8(mm, up, q_pts, q_desc);
    const auto t_feat = PackClock::now();

    auto speedForScale = [&](double s) -> double {
        return (s > 1e-6) ? std::clamp(35.0 * (unit_ / s), 35.0, 90.0) : 55.0;
    };
    const double track_speed = has_hint_ ? speedForScale(hint_.scale) : 35.0;
    const double min_track_radius = (has_hint_ && hint_.scale > 1e-6)
        ? std::clamp(30.0 * (unit_ / hint_.scale), 30.0, 75.0)
        : 30.0;
    const double radius = std::max(min_track_radius, track_speed * std::max(0.0, dt));
    std::string search = "global";
    std::vector<PositionFix> positions;
    MinimapSearchStats mm_stats;
    PositionFix best;
    bool has_best = false;
    std::string mode = "rejected";

    auto runLocalWithFallback = [&](const PositionFix& probe_hint, double probe_radius) {
        if (pack_) {
            pack_->findMinimapCandidates(
                q_pts, q_desc, mm, unit_, &probe_hint, probe_radius, gates_, positions, &mm_stats);
        }
        std::tie(has_best, mode) = choosePosition(positions, gates_, best);
        if (has_best) {
            search = "local";
            return;
        }
        MinimapSearchStats fb_stats;
        positions.clear();
        if (pack_) {
            pack_->findMinimapCandidates(
                q_pts, q_desc, mm, unit_, nullptr, radius, gates_, positions, &fb_stats);
        }
        mm_stats.ref_features_checked += fb_stats.ref_features_checked;
        mm_stats.chunks_checked += fb_stats.chunks_checked;
        mm_stats.layers_checked += fb_stats.layers_checked;
        std::tie(has_best, mode) = choosePosition(positions, gates_, best);
        search = "local_fallback";
    };

    const double pending_elapsed = has_pending_ ? (timestamp_s - pending_t_) : -1.0;
    cv::Scalar mm_mean, mm_stddev;
    cv::meanStdDev(mm.gray, mm_mean, mm_stddev, mm.mask);
    // Brightness-agnostic loading/blank frame guard (catches both dark and bright/white loading screens).
    const bool low_texture_frame = (q_pts.size() < 25) || (mm_stddev[0] < 12.0);
    if (has_hint_) {
        search = "local";
        if (pack_) {
            pack_->findMinimapCandidates(
                q_pts, q_desc, mm, unit_, &hint_, radius, gates_, positions, &mm_stats);
        }
        std::tie(has_best, mode) = choosePosition(positions, gates_, best);
    } else if (has_pending_ && pending_elapsed > 0.0 && pending_elapsed <= 3.0) {
        const double p_speed = speedForScale(pending_.scale);
        const double p_min_r = (pending_.scale > 1e-6)
            ? std::clamp(30.0 * (unit_ / pending_.scale), 30.0, 75.0)
            : 30.0;
        const double p_max_r = (pending_.scale > 1e-6)
            ? std::clamp(120.0 * (unit_ / pending_.scale), 120.0, 260.0)
            : 180.0;
        const double pending_radius = std::min(p_max_r, std::max(p_min_r, p_speed * pending_elapsed + 2.0));
        runLocalWithFallback(pending_, pending_radius);
    } else if (!has_pending_ && (has_soft_hint_ || has_bigmap_hint_) && low_texture_frame) {
        // Blank/loading frame (dark or bright/white): skip matching and preserve hints for gameplay resume.
        search = "skipped";
        has_best = false;
        mode = "rejected";
    } else if (!has_pending_ && (has_soft_hint_ || has_bigmap_hint_)) {
        // Probe soft hints before global search:
        // 1) Pre-pause minimap pose (closed big map without TP).
        // 2) Last confirmed big-map viewport center (TP within viewport).
        // 3) Global search on the same already-extracted SIFT descriptors.
        const bool try_soft = has_soft_hint_;
        const PositionFix probe_soft = soft_hint_;
        const bool try_bm = has_bigmap_hint_;
        const PositionFix probe_bm = bigmap_hint_;
        const double probe_bm_radius = bigmap_hint_radius_;

        if (try_soft && pack_) {
            const double soft_r = (probe_soft.scale > 1e-6)
                ? std::clamp(60.0 * (unit_ / probe_soft.scale), 60.0, 140.0)
                : 60.0;
            pack_->findMinimapCandidates(
                q_pts, q_desc, mm, unit_, &probe_soft, soft_r, gates_, positions, &mm_stats);
            std::tie(has_best, mode) = choosePosition(positions, gates_, best);
        }
        if (has_best) {
            search = "local";
            has_soft_hint_ = false;
            has_bigmap_hint_ = false;
            bigmap_hint_misses_ = 0;
        } else {
            if (try_bm && pack_) {
                MinimapSearchStats bm_stats;
                positions.clear();
                pack_->findMinimapCandidates(
                    q_pts, q_desc, mm, unit_, &probe_bm, probe_bm_radius, gates_, positions, &bm_stats);
                mm_stats.ref_features_checked += bm_stats.ref_features_checked;
                mm_stats.chunks_checked += bm_stats.chunks_checked;
                mm_stats.layers_checked += bm_stats.layers_checked;
                std::tie(has_best, mode) = choosePosition(positions, gates_, best);
            }
            if (has_best) {
                search = "local";
                has_soft_hint_ = false;
                has_bigmap_hint_ = false;
                bigmap_hint_misses_ = 0;
            } else {
                MinimapSearchStats fb_stats;
                positions.clear();
                if (pack_) {
                    pack_->findMinimapCandidates(
                        q_pts, q_desc, mm, unit_, nullptr, radius, gates_, positions, &fb_stats);
                }
                mm_stats.ref_features_checked += fb_stats.ref_features_checked;
                mm_stats.chunks_checked += fb_stats.chunks_checked;
                mm_stats.layers_checked += fb_stats.layers_checked;
                std::tie(has_best, mode) = choosePosition(positions, gates_, best);
                search = "local_fallback";
                if (has_best) {
                    // Found real gameplay outside hints -> consume both hints immediately.
                    has_soft_hint_ = false;
                    has_bigmap_hint_ = false;
                    bigmap_hint_misses_ = 0;
                } else {
                    // Frame matched nowhere (e.g. mid-fade / cutscene / menu) -> preserve hints for up to 3 tries.
                    ++bigmap_hint_misses_;
                    if (bigmap_hint_misses_ >= 3) {
                        has_soft_hint_ = false;
                        has_bigmap_hint_ = false;
                        bigmap_hint_misses_ = 0;
                    }
                }
            }
        }
    } else {
        search = "global";
        if (pack_) {
            pack_->findMinimapCandidates(
                q_pts, q_desc, mm, unit_, nullptr, radius, gates_, positions, &mm_stats);
        }
        std::tie(has_best, mode) = choosePosition(positions, gates_, best);
    }
    const auto t_match = PackClock::now();

    TrackingStepResult out;
    out.search_mode = search;
    out.candidates = positions;
    out.features_ms = std::chrono::duration<double, std::milli>(t_feat - t0).count();
    out.match_ms = std::chrono::duration<double, std::milli>(t_match - t_feat).count();
    out.query_features = static_cast<int>(q_pts.size());
    out.ref_features_checked = mm_stats.ref_features_checked;
    out.chunks_checked = mm_stats.chunks_checked;
    out.layers_checked = mm_stats.layers_checked;
    if (!has_best) {
        has_pending_ = false;
        ++failures_;
        if (failures_ >= 3) has_hint_ = false;
        layer_latch_.reset();
        out.has_position = false;
        out.position_mode = mode;
        out.layer.reason = "no confirmed position";
        return out;
    }

    const bool continuous = has_hint_ && best.space == hint_.space &&
        std::hypot(best.x - hint_.x, best.y - hint_.y) <= radius;
    bool confirmed = false;
    if (has_pending_) {
        const double elapsed = timestamp_s - pending_t_;
        const double p_speed = speedForScale(pending_.scale);
        const double p_max_r = (pending_.scale > 1e-6)
            ? std::clamp(120.0 * (unit_ / pending_.scale), 120.0, 260.0)
            : 180.0;
        confirmed = (best.space == pending_.space) && (elapsed > 0.0 && elapsed <= 3.0) &&
            (std::hypot(best.x - pending_.x, best.y - pending_.y) <= std::min(p_max_r, p_speed * elapsed + 2.0));
    }
    if (!(continuous || confirmed)) {
        has_pending_ = true;
        pending_ = best;
        pending_t_ = timestamp_s;
        ++failures_;
        if (failures_ >= 3) has_hint_ = false;
        layer_latch_.reset();
        out.has_position = false;
        out.position_mode = "pending";
        out.layer.reason = "position not confirmed";
        return out;
    }

    has_hint_ = true;
    hint_ = best;
    has_last_t_ = true;
    last_t_ = timestamp_s;
    has_soft_hint_ = true;
    soft_hint_ = best;
    soft_hint_t_ = timestamp_s;
    has_bigmap_hint_ = false;
    bigmap_hint_misses_ = 0;
    has_pending_ = false;
    failures_ = 0;

    bool prefer_surface_from_match = best.matched_surface;
    if (prefer_surface_from_match) {
        const int competing_inliers = std::max(gates_.min_inliers, best.inliers / 2);
        for (const auto& c : positions) {
            if (!c.matched_surface && c.space == best.space &&
                std::hypot(c.x - best.x, c.y - best.y) <= 15.0 &&
                c.inliers >= competing_inliers) {
                prefer_surface_from_match = false;
                break;
            }
        }
    }

    out.has_position = true;
    out.position = best;
    out.position_mode = continuous ? "track" : "found";
    out.layer = layer_latch_.update(
        pack_->classifyMinimapLayer(mm, best, gates_, prefer_surface_from_match), timestamp_s);
    return out;
}

} // namespace luxin
