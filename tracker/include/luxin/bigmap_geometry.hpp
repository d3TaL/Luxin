#pragma once

#include "luxin/split_tracker.hpp"

namespace luxin {

// Independent of the selected floor and player position. Never authorizes item markers.
struct BigMapGeometry {
    std::string mode = "rejected";
    std::string space;
    std::string reference;
    cv::Mat matrix; // 2x3 CV_64F: Kongying coordinates -> ORIGINAL captured frame pixels
    int frame_width = 0;
    int frame_height = 0;
    double timestamp_seconds = 0.0;
    int inliers = 0;
    int matches = 0;
    double error_px = 0.0;
    double support = 0.0;
};

// Conservative union of plain/layer/panel UI masks, scaled from the research frame.
cv::Mat bigMapGeometryMask(cv::Size size);
// Same fixed UI exclusions, but leaves the optional panel observable for temporal ROI checks.
// This mask is NOT for feature extraction or absolute registration.
cv::Mat bigMapControlSourceMask(cv::Size size);

// Both transforms map Kongying units to captured pixels. Compare over the entire frame.
bool equivalentBigMapGeometry(const BigMapGeometry& a, const BigMapGeometry& b);

// Shared quality gate, exposed for deterministic boundary regressions without private images.
bool bigMapGeometryQualityAccepted(int inliers, int matches, double error_px,
                                   double hull_area, int visible_pixels, cv::Size frame_size);

struct BigMapRegistrationStats {
    double features_ms = 0.0;
    double matching_ms = 0.0;
    double validation_ms = 0.0;
    int query_features = 0;
    int extraction_width = 0;
    int extraction_height = 0;
    bool local_attempted = false;
    bool local_succeeded = false;
    bool global_fallback = false;
    int local_refs_checked = 0;
    int global_refs_checked = 0;
    int ref_features_checked = 0;
    int chunks_checked = 0;
    int hough_hyps = 0;
    double chunk_gather_ms = 0.0;
    double verify_match_ms = 0.0;
    double verify_mask_ms = 0.0;
};

struct BigMapRegistrationHint {
    std::string space;
    std::string preferred_reference;
    double center_x = 0.0;
    double center_y = 0.0;
    double scale = 0.0; // original frame px per Kongying unit
    double drift_margin_units = 200.0;
    double window_scale = 1.5;
    double scale_octaves = 1.5;
    bool fallback_to_global = true;
};

enum class BigMapQueryPipeline {
    Legacy1440,      // Rollback: <=1440 rows, oriented SIFT(12000), RANSAC 3.0/upp in ref px
    UprightRootSift, // Stage 3: downscaled query, upright+dedup+waterfill-bucket+RootSIFT, frame-px RANSAC
};

struct BigMapRegistrationConfig {
    BigMapQueryPipeline pipeline = BigMapQueryPipeline::UprightRootSift;
    int target_height = 540;       // Measured sweet spot across 1, 4, and 8 u/px (presets for 720 / 540 / 360)
    int nfeatures = 12000;
    int bucket_cols = 16;
    int bucket_rows = 8;
    int bucket_base_per_cell = 12;
    int bucket_target_total = 640; // Water-fill budget for small/sparse scenes (e.g. dungeons); 0 = fixed cap
    int bucket_max_per_cell = 48;
    double ransac_reproj_px_1440 = 3.0;

    static BigMapRegistrationConfig legacy1440();
    static BigMapRegistrationConfig vnext720();
    static BigMapRegistrationConfig vnext540();
    static BigMapRegistrationConfig vnext360();
};

BigMapRegistrationConfig defaultBigMapRegistrationConfig();

BigMapGeometry registerBigMap(
    const cv::Mat& frame,
    const std::vector<std::shared_ptr<LayerReference>>& references,
    double timestamp_seconds,
    BigMapRegistrationStats* stats = nullptr
);

BigMapGeometry registerBigMapWithConfig(
    const cv::Mat& frame,
    const std::vector<std::shared_ptr<LayerReference>>& references,
    double timestamp_seconds,
    const BigMapRegistrationConfig& config,
    BigMapRegistrationStats* stats = nullptr,
    const BigMapRegistrationHint* hint = nullptr
);

} // namespace luxin
