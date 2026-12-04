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

namespace luxin {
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
    int32_t acc = 0;
    for (int i = 0; i < 64; ++i) {
        acc += static_cast<int32_t>(a[i]) * static_cast<int32_t>(b[i]);
    }
    return acc;
}

inline int32_t norm2I8_64(const int8_t* a) {
    int32_t acc = 0;
    for (int i = 0; i < 64; ++i) {
        const int32_t v = static_cast<int32_t>(a[i]);
        acc += v * v;
    }
    return acc;
}

inline int32_t l2SqU8_128(const uint8_t* a, const uint8_t* b) {
    int32_t acc = 0;
    for (int i = 0; i < 128; ++i) {
        const int32_t d = static_cast<int32_t>(a[i]) - static_cast<int32_t>(b[i]);
        acc += d * d;
    }
    return acc;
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

    // Lazy LRU cache of mmap'd spatial chunks
    static constexpr size_t kMaxOpenChunks = 32;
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
                const int8_t* dp = mc->bm_desc + static_cast<size_t>(i) * 64;
                ref_pts.emplace_back(rx, ry);
                ref_descs.push_back(dp);
                ref_n2.push_back(norm2I8_64(dp));
            }
        }
        if (stats) {
            stats->ref_features_checked += static_cast<int>(ref_pts.size());
            stats->chunk_gather_ms += std::chrono::duration<double, std::milli>(PackClock::now() - t_gather0).count();
        }
        if (ref_pts.size() < 12) return false;

        ScopeTimer match_timer{stats ? &stats->verify_match_ms : nullptr, PackClock::now()};

        // Exact int8[64] k=2 matching + ratio 0.8 (d1^2 * 25 < d2^2 * 16)
        struct MatchItem { int q; int r; int32_t d2; };
        std::vector<MatchItem> good;
        good.reserve(q_pts.size());
        const size_t n_q = q_pts.size();
        const size_t n_r = ref_pts.size();
        for (size_t qi = 0; qi < n_q; ++qi) {
            const int8_t* qp = q_i8.data() + qi * 64;
            const int32_t qn = q_n2[qi];
            int32_t best1 = std::numeric_limits<int32_t>::max();
            int32_t best2 = std::numeric_limits<int32_t>::max();
            int best_r = -1;
            for (size_t ri = 0; ri < n_r; ++ri) {
                const int32_t d2 = qn + ref_n2[ri] - 2 * dotI8_64(qp, ref_descs[ri]);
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
        if (good.size() < 12) return false;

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

    return std::shared_ptr<PackV2>(new PackV2(std::move(impl)));
}

bool PackV2::isValid() const { return impl_ != nullptr && !impl_->layers.empty(); }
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

    cv::Mat ui_mask = bigMapGeometryMask(frame.size());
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
            const auto t_loc1 = PackClock::now();
            if (stats) {
                const double local_total_ms = std::chrono::duration<double, std::milli>(t_loc1 - t_loc0).count();
                const double local_mask_ms = std::max(0.0, stats->verify_mask_ms - mask_before);
                stats->local_attempted = true;
                stats->local_refs_checked = local_checked;
                stats->matching_ms += std::max(0.0, local_total_ms - local_mask_ms);
                stats->validation_ms += local_mask_ms;
            }
            auto loc_res = selectBest(local_cands);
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
    struct AnnHit { int32_t d2; uint32_t idx; };
    std::vector<std::vector<AnnHit>> q_hits(n_q);
    for (int qi = 0; qi < n_q; ++qi) q_hits[qi].reserve(static_cast<size_t>(topk_eff) * 2);

    std::vector<int32_t> list_n2;
    for (uint32_t cid = 0; cid < nlist; ++cid) {
        const auto& qs = list_to_queries[cid];
        if (qs.empty()) continue;
        const uint32_t s = impl_->ivf_offsets[cid];
        const uint32_t e = impl_->ivf_offsets[cid + 1];
        if (e <= s) continue;
        const uint32_t len = e - s;
        list_n2.resize(len);
        for (uint32_t j = 0; j < len; ++j) {
            list_n2[j] = norm2I8_64(impl_->ivf_desc + static_cast<size_t>(s + j) * 64);
        }
        for (int qi : qs) {
            const int8_t* qp = q_i8.data() + static_cast<size_t>(qi) * 64;
            const int32_t qn = q_n2[static_cast<size_t>(qi)];
            auto& hits = q_hits[qi];
            for (uint32_t j = 0; j < len; ++j) {
                const int8_t* rp = impl_->ivf_desc + static_cast<size_t>(s + j) * 64;
                const int32_t d2 = qn + list_n2[j] - 2 * dotI8_64(qp, rp);
                if (static_cast<int>(hits.size()) < topk_eff) {
                    hits.push_back({d2, s + j});
                    if (static_cast<int>(hits.size()) == topk_eff) {
                        std::make_heap(hits.begin(), hits.end(),
                                       [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                    }
                } else if (d2 < hits.front().d2) {
                    std::pop_heap(hits.begin(), hits.end(),
                                  [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                    hits.back() = {d2, s + j};
                    std::push_heap(hits.begin(), hits.end(),
                                   [](const AnnHit& a, const AnnHit& b) { return a.d2 < b.d2; });
                }
            }
        }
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

    // Verify top-K Hough hypotheses against spatial chunks
    std::vector<VerifiedCand> global_cands;
    int global_checked = 0;
    for (const auto& hyp : hyps) {
        ++global_checked;
        const double s_est = unit_scale * std::exp2(hyp.log2_s);
        const double half_w = 0.85 * frame.cols / std::max(s_est, 1e-6);
        const double half_h = 0.85 * frame.rows / std::max(s_est, 1e-6);
        BigMapGeometry g;
        double sc = 0.0;
        if (impl_->verifyLayerFromChunks(
                hyp.lid, q_pts, q_i8, q_n2, frame.size(), ui_mask, timestamp_seconds, unit_scale,
                hyp.xc - half_w, hyp.yc - half_h, hyp.xc + half_w, hyp.yc + half_h,
                0.1, 6.0, g, sc, stats)) {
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

    // Group candidate minimap features per layer from relevant spatial chunks
    std::vector<std::shared_ptr<const MappedChunk>> pinned;
    std::unordered_map<uint16_t, std::vector<std::pair<cv::Point2f, const uint8_t*>>> per_layer;

    const double pad = hint ? (radius + 200.0) : 0.0;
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
            if (hint != nullptr) {
                const double wx = rx * lm.info.units_per_px + lm.info.origin_x;
                const double wy = ry * lm.info.units_per_px + lm.info.origin_y;
                if (std::abs(wx - hint->x) > pad || std::abs(wy - hint->y) > pad) continue;
            }
            per_layer[lid].emplace_back(cv::Point2f(rx, ry), mc->mm_desc + static_cast<size_t>(i) * 128);
            if (stats) ++stats->ref_features_checked;
        }
    }

    for (const auto& [lid, rfeats] : per_layer) {
        if (rfeats.size() < 6) continue;
        if (stats) ++stats->layers_checked;
        const auto& lm = impl_->layers[lid];
        struct MHit { int q; int r; int32_t d2; };
        std::vector<MHit> good;
        good.reserve(n_q);
        for (size_t qi = 0; qi < n_q; ++qi) {
            const uint8_t* qp = q_u8.data() + qi * 128;
            int32_t best1 = std::numeric_limits<int32_t>::max();
            int32_t best2 = std::numeric_limits<int32_t>::max();
            int best_r = -1;
            for (size_t ri = 0; ri < rfeats.size(); ++ri) {
                const int32_t d2 = l2SqU8_128(qp, rfeats[ri].second);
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
        if (good.size() < 6) continue;
        std::sort(good.begin(), good.end(), [](const MHit& a, const MHit& b) { return a.d2 < b.d2; });

        std::vector<cv::Point2f> src;
        std::vector<cv::Point2f> dst;
        std::set<std::pair<int, int>> used_q;
        std::set<std::pair<int, int>> used_r;
        for (const auto& m : good) {
            const auto& qp = query_points[m.q];
            const auto& rp = rfeats[m.r].first;
            const auto qk = std::make_pair(static_cast<int>(std::llround(qp.x * 2.0f)),
                                           static_cast<int>(std::llround(qp.y * 2.0f)));
            const auto rk = std::make_pair(static_cast<int>(std::llround(rp.x * lm.info.units_per_px * 2.0)),
                                           static_cast<int>(std::llround(rp.y * lm.info.units_per_px * 2.0)));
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
        const double scale = 1.0 / (size * lm.info.units_per_px);
        const double rotation = std::atan2(m10, m00) * (180.0 / CV_PI);
        if (std::abs(rotation) > 2.0 || !(scale / unit_scale >= 0.8 && scale / unit_scale <= 3.4)) {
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
        const double wx = center_rx * lm.info.units_per_px + lm.info.origin_x;
        const double wy = center_ry * lm.info.units_per_px + lm.info.origin_y;
        if (hint != nullptr && std::hypot(wx - hint->x, wy - hint->y) > radius) continue;

        // Support & gates via layer context thumbnail
        cv::Mat projected;
        cv::warpAffine(lm.thumbContextMat(), projected, lm.scaledMatrixForThumb(M),
                       mm.gray.size(), cv::WARP_INVERSE_MAP | cv::INTER_NEAREST);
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
        fix.space = lm.info.space;
        fix.x = wx;
        fix.y = wy;
        fix.scale = scale;
        fix.rotation = rotation;
        fix.support = support;
        fix.inliers = static_cast<int>(inlier_pts.size());
        fix.error_px = err_px;
        fix.score = 0.5 * support + 0.3 * fraction + 0.2 * std::exp(-err_px);
        out_positions.push_back(std::move(fix));
    }
}

LayerDecision PackV2::classifyMinimapLayer(
    const MinimapCrop& mm,
    const PositionFix& fix,
    const SplitGates& gates
) const {
    if (!isValid()) return LayerDecision{};
    std::vector<const LayerMeta*> available;
    for (const auto& lm : impl_->layers) {
        if ((lm.info.flags & kPackV2LayerFlagMinimap) == 0 || lm.info.space != fix.space) continue;
        const double mx0 = lm.info.origin_x;
        const double my0 = lm.info.origin_y;
        const double mx1 = mx0 + lm.info.width * lm.info.units_per_px;
        const double my1 = my0 + lm.info.height * lm.info.units_per_px;
        if (fix.x >= mx0 && fix.x <= mx1 && fix.y >= my0 && fix.y <= my1) {
            available.push_back(&lm);
        }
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

    std::vector<cv::Mat> images;
    std::vector<cv::Mat> footprints;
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
        cv::Mat w_gray, w_act, bin_act;
        cv::warpAffine(lm->thumbGrayMat(), w_gray, Mt, mm.gray.size(), cv::WARP_INVERSE_MAP | cv::INTER_LINEAR);
        cv::warpAffine(lm->thumbActiveMat(), w_act, Mt, mm.gray.size(), cv::WARP_INVERSE_MAP | cv::INTER_NEAREST);
        cv::threshold(w_act, bin_act, 127, 255, cv::THRESH_BINARY);
        images.push_back(std::move(w_gray));
        footprints.push_back(std::move(bin_act));
    }

    auto [evidence, reason] = appearanceErrors(mm.gray, images, footprints, mm.mask, gates);
    if (evidence.empty()) {
        LayerDecision d;
        d.reason = reason;
        return d;
    }
    for (size_t i = 0; i < available.size(); ++i) {
        evidence[i].layer = available[i]->info.id;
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
    if (best.error > gates.max_layer_error || margin < gates.min_layer_margin ||
        best.correlation < gates.min_layer_correlation || best.active_pixels < gates.min_active_pixels) {
        d.reason = "weak or ambiguous floor appearance";
        return d;
    }
    d.layer = best.layer;
    d.mode = "candidate";
    d.reason = "appearance";
    return d;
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

TrackingStepResult MinimapTrackerV2::update(const MinimapCrop& mm, double timestamp_s) {
    const double dt = has_last_t_ ? (timestamp_s - last_t_) : 0.0;
    if (dt > 2.0) has_hint_ = false;

    const auto t0 = PackClock::now();
    const int up = (mm.gray.rows >= 256 && mm.gray.cols >= 256) ? 1 : 2;
    std::vector<cv::Point2f> q_pts;
    cv::Mat q_desc;
    extractMinimapQueryU8(mm, up, q_pts, q_desc);
    const auto t_feat = PackClock::now();

    const double radius = std::max(30.0, 35.0 * std::max(0.0, dt));
    const std::string search = has_hint_ ? "local" : "global";

    std::vector<PositionFix> positions;
    MinimapSearchStats mm_stats;
    if (pack_) {
        pack_->findMinimapCandidates(
            q_pts, q_desc, mm, unit_, has_hint_ ? &hint_ : nullptr, radius, gates_, positions, &mm_stats);
    }
    const auto t_match = PackClock::now();

    PositionFix best;
    auto [has_best, mode] = choosePosition(positions, gates_, best);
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
        confirmed = (best.space == pending_.space) && (elapsed > 0.0 && elapsed <= 2.0) &&
            (std::hypot(best.x - pending_.x, best.y - pending_.y) <= 35.0 * elapsed + 2.0);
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
    has_pending_ = false;
    failures_ = 0;

    out.has_position = true;
    out.position = best;
    out.position_mode = continuous ? "track" : "found";
    out.layer = layer_latch_.update(pack_->classifyMinimapLayer(mm, best, gates_), timestamp_s);
    return out;
}

} // namespace luxin
