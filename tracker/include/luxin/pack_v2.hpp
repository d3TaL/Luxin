#pragma once

#include "luxin/bigmap_geometry.hpp"
#include "luxin/split_tracker.hpp"

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include <opencv2/core.hpp>

namespace luxin {

constexpr uint32_t kPackV2BinaryVersion = 1;
constexpr uint32_t kPackV2LayerFlagBigMap = 1u << 0;
constexpr uint32_t kPackV2LayerFlagMinimap = 1u << 1;
constexpr uint32_t kPackV2IndexFlagHasMmIvf = 1u << 0;

struct MmIvfHeaderV2 {
    char magic[8];           // "LXNMMIVF"
    uint32_t pca_dim;        // 64
    uint32_t nlist;          // coarse IVF list count
    uint32_t num_mm_features;
    float q_scale;
    uint64_t pca_mean_off;   // float32[128]
    uint64_t pca_comp_off;   // float32[pca_dim * 128]
    uint64_t centroids_off;  // float32[nlist * pca_dim]
    uint64_t offsets_off;    // uint32[nlist + 1]
    uint64_t world_xy_off;   // float32[num_mm * 2] (world wx, wy)
    uint64_t layers_off;     // uint16[num_mm]
    uint64_t desc_off;       // int8[num_mm * pca_dim]
    uint64_t reserved[2];
};
static_assert(sizeof(MmIvfHeaderV2) == 96, "MmIvfHeaderV2 must be 96 bytes");

struct IndexV2Header {
    char magic[8];
    uint32_t version;
    uint32_t pca_dim;
    uint32_t raw_dim;
    uint32_t nlist;
    uint32_t num_layers;
    uint32_t num_chunks;
    uint32_t num_bm_features;
    uint32_t chunk_size_units;
    float q_scale;
    uint32_t flags;
    uint64_t strings_off;
    uint64_t strings_size;
    uint64_t layers_off;
    uint64_t chunks_off;
    uint64_t pca_mean_off;
    uint64_t pca_comp_off;
    uint64_t ivf_centroids_off;
    uint64_t ivf_offsets_off;
    uint64_t ivf_pts_off;
    uint64_t ivf_layers_off;
    uint64_t ivf_desc_off;
    uint64_t thumbs_off;
    uint64_t thumbs_size;
    uint64_t total_file_size;
    uint64_t reserved[4];
};
static_assert(sizeof(IndexV2Header) == 192, "IndexV2Header must be 192 bytes");

struct LayerRecordV2 {
    uint32_t id_str_off;
    uint32_t name_str_off;
    uint32_t space_str_off;
    uint32_t reserved0;
    double units_per_px;
    double origin_x;
    double origin_y;
    uint32_t width;
    uint32_t height;
    uint32_t thumb_w;
    uint32_t thumb_h;
    uint64_t thumb_gray_off;
    uint64_t thumb_active_off;
    uint64_t thumb_context_off;
    uint32_t num_bm_features;
    uint32_t num_mm_features;
    uint32_t layer_flags;
    uint32_t reserved1;
};
static_assert(sizeof(LayerRecordV2) == 96, "LayerRecordV2 must be 96 bytes");

struct ChunkDirRecordV2 {
    uint32_t chunk_id;
    uint32_t filename_str_off;
    uint32_t space_str_off;
    uint32_t reserved0;
    int32_t cell_x;
    int32_t cell_y;
    uint32_t num_bm_features;
    uint32_t num_mm_features;
    double min_x;
    double min_y;
    double max_x;
    double max_y;
};
static_assert(sizeof(ChunkDirRecordV2) == 64, "ChunkDirRecordV2 must be 64 bytes");

struct ChunkV2Header {
    char magic[8];
    uint32_t version;
    uint32_t chunk_id;
    int32_t cell_x;
    int32_t cell_y;
    uint32_t pca_dim;
    uint32_t num_bm_features;
    uint32_t num_mm_features;
    uint32_t reserved0;
    double min_x;
    double min_y;
    double max_x;
    double max_y;
    uint64_t bm_pts_off;
    uint64_t bm_layers_off;
    uint64_t bm_desc_off;
    uint64_t mm_pts_off;
    uint64_t mm_layers_off;
    uint64_t mm_desc_off;
    uint64_t total_file_size;
};
static_assert(sizeof(ChunkV2Header) == 128, "ChunkV2Header must be 128 bytes");

struct PackV2LayerInfo {
    std::string id;
    std::string name;
    std::string space;
    double units_per_px = 1.0;
    double origin_x = 0.0;
    double origin_y = 0.0;
    int width = 0;
    int height = 0;
    uint32_t flags = 0;
};

struct MinimapSearchStats {
    int ref_features_checked = 0;
    int chunks_checked = 0;
    int layers_checked = 0;
};

struct BigMapLayerClassification {
    std::string mode = "unknown";   // "surface" | "layer" | "unknown"
    std::string layer_id;           // Kongying layer id (empty when surface/unknown)
    std::string layer_name;         // Localized layer name (empty when surface/unknown)
    bool is_surface = false;
    double score = 0.0;
    double margin = 0.0;
    double in_ratio = 0.0;
    double ncc = 0.0;
    double surf_score = 0.0;
    std::string reason;
};

/**
 * Memory-mapped offline Pack v2: zero PNG-SIFT on device.
 * - Global big-map search: PCA-64 + int8 IVF -> top-k -> 1-pt Hough -> top-5 spatial-chunk verification.
 * - Local big-map hint search: directly maps overlapping spatial chunks.
 * - Minimap SplitTracker support: lossless uint8[128] SIFT descriptors loaded lazily from spatial chunks.
 */
class PackV2 {
public:
    static std::shared_ptr<PackV2> open(const std::string& directory, const std::string& index_filename = "index_v2.bin");
    ~PackV2();

    PackV2(const PackV2&) = delete;
    PackV2& operator=(const PackV2&) = delete;

    bool isValid() const;
    bool hasMinimapIvf() const;
    size_t layerCount() const;
    size_t chunkCount() const;
    size_t totalBigMapFeatures() const;
    const std::vector<PackV2LayerInfo>& layers() const;

    BigMapGeometry registerBigMap(
        const cv::Mat& frame,
        double timestamp_seconds = 0.0,
        const BigMapRegistrationHint* hint = nullptr,
        BigMapRegistrationStats* stats = nullptr,
        int nprobe = 12,
        int ivf_topk = 4,
        int hough_top_candidates = 5
    ) const;

    // Query minimap against mmap'd spatial chunks (local when hint != nullptr, global otherwise).
    void findMinimapCandidates(
        const std::vector<cv::Point2f>& query_points,
        const cv::Mat& query_descriptors_f32,
        const MinimapCrop& mm,
        double unit_scale,
        const PositionFix* hint,
        double radius,
        const SplitGates& gates,
        std::vector<PositionFix>& out_positions,
        MinimapSearchStats* stats = nullptr
    ) const;

    LayerDecision classifyMinimapLayer(
        const MinimapCrop& mm,
        const PositionFix& fix,
        const SplitGates& gates,
        bool prefer_surface_from_match = false
    ) const;

    // Content-based floor classification for a tracked BigMap frame using active_mask & thumbnails.
    // frame_gray may be full-res or downscaled (e.g. 360p); orig_frame_size matches geom.matrix.
    BigMapLayerClassification classifyBigMapLayer(
        const cv::Mat& frame_gray,
        const cv::Size& orig_frame_size,
        const BigMapGeometry& geom,
        int clip_right_px = 0
    ) const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
    explicit PackV2(std::unique_ptr<Impl> impl);
};

/**
 * Stateful minimap tracker backed by a PackV2 (same confirmation/latch rules as SplitTracker).
 */
class MinimapTrackerV2 {
public:
    MinimapTrackerV2(
        std::shared_ptr<const PackV2> pack,
        double unit_scale,
        SplitGates gates = SplitGates()
    );

    void reset();
    void setBigMapSoftHint(
        const std::string& space,
        double x,
        double y,
        double radius,
        double timestamp_s
    );
    TrackingStepResult update(const MinimapCrop& mm, double timestamp_s);

private:
    std::shared_ptr<const PackV2> pack_;
    double unit_ = 0.75;
    SplitGates gates_;

    bool has_hint_ = false;
    PositionFix hint_;
    bool has_last_t_ = false;
    double last_t_ = 0.0;
    bool has_soft_hint_ = false;
    PositionFix soft_hint_;
    double soft_hint_t_ = 0.0;
    bool has_bigmap_hint_ = false;
    PositionFix bigmap_hint_;
    double bigmap_hint_radius_ = 0.0;
    double bigmap_hint_t_ = 0.0;
    int bigmap_hint_misses_ = 0;
    bool has_pending_ = false;
    PositionFix pending_;
    double pending_t_ = 0.0;
    int failures_ = 0;
    LayerLatch layer_latch_;
};

namespace pack_v2_simd {

int32_t dotI8_64Scalar(const int8_t* a, const int8_t* b);
int32_t dotI8_64(const int8_t* a, const int8_t* b);
int32_t l2SqU8_128Scalar(const uint8_t* a, const uint8_t* b);
int32_t l2SqU8_128(const uint8_t* a, const uint8_t* b);

#if defined(__aarch64__)
bool hasArmDotProd();
int32_t dotI8_64Neon(const int8_t* a, const int8_t* b);
int32_t dotI8_64DotProd(const int8_t* a, const int8_t* b);
int32_t l2SqU8_128Neon(const uint8_t* a, const uint8_t* b);
int32_t l2SqU8_128DotProd(const uint8_t* a, const uint8_t* b);
#endif

} // namespace pack_v2_simd

} // namespace luxin
