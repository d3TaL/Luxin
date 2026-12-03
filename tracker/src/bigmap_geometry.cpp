#include "luxin/bigmap_geometry.hpp"

#include <algorithm>
#include <cmath>
#include <chrono>
#include <opencv2/imgproc.hpp>

namespace luxin {

bool bigMapGeometryQualityAccepted(int inliers, int matches, double error_px,
                                   double hull_area, int visible_pixels, cv::Size size) {
    return size.width > 0 && size.height > 0 && inliers >= 12 && matches >= inliers &&
        double(inliers) / matches >= 0.30 && std::isfinite(error_px) && error_px >= 0 &&
        error_px <= 2.5 * size.height / 1440.0 && std::isfinite(hull_area) &&
        visible_pixels > 0 && hull_area >= double(size.width) * size.height * 0.005 &&
        hull_area / visible_pixels >= 0.05;
}

namespace {
cv::Mat mapMask(cv::Size size, bool exclude_possible_panel) {
    if (size.width <= 0 || size.height <= 0) return {};
    cv::Mat mask(size, CV_8UC1, cv::Scalar(255));
    // Features exclude the entire possible panel. ROI comparisons must observe that area.
    const cv::Rect boxes[] = {
        {0, 0, 760, 520}, {140, 510, 120, 420}, {1460, 0, 1660, 140},
        {1190, 1270, 1930, 170}, {140, 1270, 140, 140}
    };
    auto exclude = [&](cv::Rect box) {
        const int x0 = static_cast<int>(std::floor(box.x * (size.width / 3120.0)));
        const int y0 = static_cast<int>(std::floor(box.y * (size.height / 1440.0)));
        const int x1 = static_cast<int>(std::ceil((box.x + box.width) * (size.width / 3120.0)));
        const int y1 = static_cast<int>(std::ceil((box.y + box.height) * (size.height / 1440.0)));
        mask(cv::Rect(x0, y0, x1 - x0, y1 - y0) & cv::Rect(0, 0, size.width, size.height)).setTo(0);
    };
    for (const auto& box : boxes) exclude(box);
    if (exclude_possible_panel) exclude({2020, 0, 1100, 1440});
    return mask;
}
} // namespace

cv::Mat bigMapGeometryMask(cv::Size size) { return mapMask(size, true); }
cv::Mat bigMapControlSourceMask(cv::Size size) { return mapMask(size, false); }

namespace {
struct Candidate {
    BigMapGeometry geometry;
    double score;
};

#ifdef LUXIN_BIGMAP_LEGACY_QUERY
constexpr bool kUseLegacyBigMapQuery = true;
#else
constexpr bool kUseLegacyBigMapQuery = false;
#endif

BigMapRegistrationConfig makeVNextConfig(int target_height) {
    BigMapRegistrationConfig cfg;
    cfg.pipeline = BigMapQueryPipeline::UprightRootSift;
    cfg.target_height = target_height;
    cfg.nfeatures = 12000;
    cfg.bucket_cols = 16;
    cfg.bucket_rows = 8;
    cfg.bucket_base_per_cell = 12;
    cfg.bucket_target_total = 640;
    cfg.bucket_max_per_cell = 48;
    cfg.ransac_reproj_px_1440 = 3.0;
    return cfg;
}

} // namespace

BigMapRegistrationConfig BigMapRegistrationConfig::legacy1440() {
    BigMapRegistrationConfig cfg;
    cfg.pipeline = BigMapQueryPipeline::Legacy1440;
    cfg.target_height = 1440;
    cfg.nfeatures = 12000;
    cfg.bucket_cols = 0;
    cfg.bucket_rows = 0;
    cfg.bucket_base_per_cell = 0;
    cfg.bucket_target_total = 0;
    cfg.bucket_max_per_cell = 0;
    cfg.ransac_reproj_px_1440 = 3.0;
    return cfg;
}

BigMapRegistrationConfig BigMapRegistrationConfig::vnext720() { return makeVNextConfig(720); }
BigMapRegistrationConfig BigMapRegistrationConfig::vnext540() { return makeVNextConfig(540); }
BigMapRegistrationConfig BigMapRegistrationConfig::vnext360() { return makeVNextConfig(360); }

BigMapRegistrationConfig defaultBigMapRegistrationConfig() {
    return kUseLegacyBigMapQuery
        ? BigMapRegistrationConfig::legacy1440()
        : BigMapRegistrationConfig::vnext540();
}

bool equivalentBigMapGeometry(const BigMapGeometry& a, const BigMapGeometry& b) {
    if (a.space.empty() || a.space != b.space || a.frame_width != b.frame_width ||
        a.frame_height != b.frame_height || a.frame_width <= 0 || a.frame_height <= 0) return false;
    for (const auto* m : {&a.matrix, &b.matrix}) {
        if (m->type() != CV_64F || m->size() != cv::Size(3, 2) || !cv::checkRange(*m)) return false;
        const double det = cv::determinant((*m)(cv::Rect(0, 0, 2, 2)));
        if (!std::isfinite(det) || det <= 1e-16) return false;
    }
    cv::Mat inverse;
    cv::invertAffineTransform(a.matrix, inverse);
    // Compare the entire frame, not just its centre (different scales may share a centre).
    for (const auto& p : std::vector<cv::Point2d>{{0, 0}, {double(a.frame_width), 0},
             {0, double(a.frame_height)}, {double(a.frame_width), double(a.frame_height)}}) {
        const double x = inverse.at<double>(0, 0) * p.x + inverse.at<double>(0, 1) * p.y + inverse.at<double>(0, 2);
        const double y = inverse.at<double>(1, 0) * p.x + inverse.at<double>(1, 1) * p.y + inverse.at<double>(1, 2);
        const double bx = b.matrix.at<double>(0, 0) * x + b.matrix.at<double>(0, 1) * y + b.matrix.at<double>(0, 2);
        const double by = b.matrix.at<double>(1, 0) * x + b.matrix.at<double>(1, 1) * y + b.matrix.at<double>(1, 2);
        const double error = std::hypot(bx - p.x, by - p.y);
        if (!std::isfinite(error) || error > 8.0 * a.frame_height / 1440.0) return false;
    }
    return true;
}

BigMapGeometry registerBigMap(const cv::Mat& frame,
    const std::vector<std::shared_ptr<LayerReference>>& references, double timestamp_seconds,
    BigMapRegistrationStats* stats) {
    return registerBigMapWithConfig(frame, references, timestamp_seconds, defaultBigMapRegistrationConfig(), stats);
}

BigMapGeometry registerBigMapWithConfig(const cv::Mat& frame,
    const std::vector<std::shared_ptr<LayerReference>>& references, double timestamp_seconds,
    const BigMapRegistrationConfig& config, BigMapRegistrationStats* stats,
    const BigMapRegistrationHint* hint) {
    if (stats) *stats = {};
    using Clock = std::chrono::steady_clock;
    auto milliseconds = [](Clock::time_point start) {
        return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
    };
    const auto featureStart = Clock::now();
    BigMapGeometry rejected;
    if (frame.empty() || frame.cols <= frame.rows || !std::isfinite(timestamp_seconds) || timestamp_seconds < 0 ||
        (frame.type() != CV_8UC1 && frame.type() != CV_8UC3)) return rejected;
    rejected.frame_width = frame.cols;
    rejected.frame_height = frame.rows;
    rejected.timestamp_seconds = timestamp_seconds;

    const bool is_vnext = config.pipeline == BigMapQueryPipeline::UprightRootSift;
    const int target_h = config.target_height > 0 ? config.target_height : (is_vnext ? 540 : 1440);
    cv::Mat gray;
    if (frame.channels() == 3) cv::cvtColor(frame, gray, cv::COLOR_BGR2GRAY);
    else gray = frame;
    cv::Mat query;
    if (double(target_h) < frame.rows) {
        const double scale = double(target_h) / frame.rows;
        const int qw = std::max(1, static_cast<int>(std::lround(frame.cols * scale)));
        const int qh = std::max(1, static_cast<int>(std::lround(frame.rows * scale)));
        cv::resize(gray, query, cv::Size(qw, qh), 0.0, 0.0, cv::INTER_AREA);
    } else {
        query = gray;
    }
    const double kx = double(query.cols) / frame.cols;
    const double ky = double(query.rows) / frame.rows;
    MinimapCrop crop;
    crop.gray = gray;
    crop.mask = bigMapGeometryMask(frame.size());
    crop.lx = frame.cols / 2.0;
    crop.ly = frame.rows / 2.0;

    std::vector<cv::KeyPoint> keypoints;
    cv::Mat descriptors;
    const int nfeatures = config.nfeatures > 0 ? config.nfeatures : 12000;
    auto sift = cv::SIFT::create(nfeatures, 3, 0.02);
    const cv::Mat query_mask = bigMapGeometryMask(query.size());
    if (is_vnext) {
        std::vector<cv::KeyPoint> raw_keypoints;
        sift->detect(query, raw_keypoints, query_mask);
        keypoints = dedupeUprightKeypoints(raw_keypoints);
        if (config.bucket_cols > 0 && config.bucket_rows > 0 && config.bucket_base_per_cell > 0) {
            keypoints = bucketKeypoints(
                keypoints, query.size(),
                config.bucket_cols, config.bucket_rows,
                config.bucket_base_per_cell,
                config.bucket_target_total,
                config.bucket_max_per_cell
            );
        }
        if (!keypoints.empty()) {
            sift->compute(query, keypoints, descriptors);
            convertToRootSift(descriptors);
        }
    } else {
        sift->detectAndCompute(query, query_mask, keypoints, descriptors);
    }
    if (stats) {
        stats->features_ms = milliseconds(featureStart);
        stats->query_features = descriptors.empty() ? 0 : descriptors.rows;
        stats->extraction_width = query.cols;
        stats->extraction_height = query.rows;
    }
    if (descriptors.empty() || keypoints.size() != static_cast<size_t>(descriptors.rows)) return rejected;
    std::vector<cv::Point2f> points;
    points.reserve(keypoints.size());
    for (const auto& kp : keypoints) points.emplace_back(kp.pt.x / kx, kp.pt.y / ky);

    const auto feat_space = is_vnext
        ? ReferenceFeatureSpace::UprightRootSift
        : ReferenceFeatureSpace::StandardSift;
    const auto ransac_space = is_vnext
        ? RansacErrorSpace::FramePixels
        : RansacErrorSpace::ReferenceMapUnits;
    const double unit_scale = frame.rows / 1440.0;

    auto evaluatePass = [&](const PositionFix* local_fix, double local_radius,
                            double win_half_x, double win_half_y,
                            double min_ratio, double max_ratio, int& refs_checked) -> BigMapGeometry {
        std::vector<Candidate> candidates;
        refs_checked = 0;
        for (const auto& ref : references) {
            if (!ref || !std::isfinite(ref->originX()) || !std::isfinite(ref->originY())) continue;
            if (local_fix != nullptr) {
                if (ref->space() != local_fix->space) continue;
                const double ref_x0 = ref->originX();
                const double ref_y0 = ref->originY();
                const double ref_x1 = ref_x0 + ref->gray().cols * ref->unitsPerPx();
                const double ref_y1 = ref_y0 + ref->gray().rows * ref->unitsPerPx();
                if (ref_x1 < local_fix->x - win_half_x || ref_x0 > local_fix->x + win_half_x ||
                    ref_y1 < local_fix->y - win_half_y || ref_y0 > local_fix->y + win_half_y) {
                    continue;
                }
            }
            ++refs_checked;
            Registration reg;
            const auto matchingStart = Clock::now();
            const bool registered = ref->registerQuery(
                points, descriptors, crop, unit_scale,
                local_fix, local_radius, reg, min_ratio, max_ratio,
                feat_space, ransac_space, config.ransac_reproj_px_1440
            );
            if (stats) stats->matching_ms += milliseconds(matchingStart);
            if (!registered) continue;
            const auto validationStart = Clock::now();
            // Account for early-rejected candidates as well as accepted candidates.
            struct ValidationTimer {
                BigMapRegistrationStats* stats;
                Clock::time_point start;
                ~ValidationTimer() {
                    if (stats) stats->validation_ms += std::chrono::duration<double, std::milli>(Clock::now() - start).count();
                }
            } validationTimer{stats, validationStart};
            // Reject cheap failures before allocating/warping a full-frame context mask.
            // The complete shared gate below remains authoritative for spatial quality.
            if (!bigMapGeometryQualityAccepted(reg.inliers, reg.matches, reg.error_px,
                    double(frame.cols) * frame.rows, 1, frame.size())) continue;
            std::vector<cv::Point2f> hull;
            cv::convexHull(reg.inlier_points, hull);
            const double area = cv::contourArea(hull);
            cv::Mat visible;
            cv::warpAffine(ref->contextMask(), visible, reg.matrix, frame.size(), cv::INTER_NEAREST | cv::WARP_INVERSE_MAP);
            cv::bitwise_and(visible, crop.mask, visible);
            const int visiblePixels = cv::countNonZero(visible);
            if (!bigMapGeometryQualityAccepted(reg.inliers, reg.matches, reg.error_px,
                    area, visiblePixels, frame.size())) continue;
            int supportedInliers = 0;
            for (const auto& point : reg.inlier_points) {
                const int x = cvRound(point.x), y = cvRound(point.y);
                if (x >= 0 && y >= 0 && x < visible.cols && y < visible.rows && visible.at<uchar>(y, x))
                    ++supportedInliers;
            }
            if (supportedInliers < reg.inliers * 0.8) continue;
            const double support = std::min(1.0, area / visiblePixels);
            cv::Mat inverse;
            cv::invertAffineTransform(reg.matrix, inverse); // reference px -> original frame px
            BigMapGeometry g = rejected;
            g.mode = "found";
            g.space = ref->space();
            g.reference = ref->name(); // Diagnostic only: does not identify the selected floor.
            g.matrix = inverse.clone();
            for (int row = 0; row < 2; ++row) {
                g.matrix.at<double>(row, 0) = inverse.at<double>(row, 0) / ref->unitsPerPx();
                g.matrix.at<double>(row, 1) = inverse.at<double>(row, 1) / ref->unitsPerPx();
                g.matrix.at<double>(row, 2) = (inverse.at<double>(row, 2) -
                    inverse.at<double>(row, 0) * ref->originX() / ref->unitsPerPx() -
                    inverse.at<double>(row, 1) * ref->originY() / ref->unitsPerPx());
            }
            if (!cv::checkRange(g.matrix)) continue;
            g.inliers = reg.inliers;
            g.matches = reg.matches;
            g.error_px = reg.error_px;
            g.support = support;
            candidates.push_back({g, reg.inliers * std::sqrt(support) / (1.0 + reg.error_px)});
        }
        if (candidates.empty()) return rejected;
        std::sort(candidates.begin(), candidates.end(), [](const Candidate& a, const Candidate& b) { return a.score > b.score; });
        for (size_t i = 1; i < candidates.size(); ++i) {
            if (candidates[i].score >= candidates[0].score * 0.8 &&
                !equivalentBigMapGeometry(candidates[0].geometry, candidates[i].geometry)) {
                BigMapGeometry amb = rejected;
                amb.mode = "ambiguous";
                return amb;
            }
        }
        return candidates[0].geometry;
    };

    if (hint != nullptr && !hint->space.empty() &&
        std::isfinite(hint->center_x) && std::isfinite(hint->center_y) &&
        std::isfinite(hint->scale) && hint->scale > 1e-6 &&
        std::isfinite(hint->drift_margin_units) && hint->drift_margin_units >= 0.0 &&
        std::isfinite(hint->window_scale) && hint->window_scale >= 1.0 &&
        std::isfinite(hint->scale_octaves) && hint->scale_octaves > 0.0) {
        const double half_w = frame.cols / (2.0 * hint->scale);
        const double half_h = frame.rows / (2.0 * hint->scale);
        const double local_radius = (hint->window_scale - 1.0) * half_w + hint->drift_margin_units;
        const double win_half_x = half_w + local_radius;
        const double win_half_y = half_h + local_radius;
        const double octave_factor = std::exp2(hint->scale_octaves);
        const double hint_ratio = hint->scale / unit_scale;
        const double local_min_ratio = std::max(0.1, hint_ratio / octave_factor);
        const double local_max_ratio = std::min(6.0, hint_ratio * octave_factor);

        if (local_min_ratio < local_max_ratio) {
            PositionFix local_fix;
            local_fix.space = hint->space;
            local_fix.x = hint->center_x;
            local_fix.y = hint->center_y;
            local_fix.scale = hint->scale;

            int local_checked = 0;
            auto local_res = evaluatePass(&local_fix, local_radius, win_half_x, win_half_y,
                                          local_min_ratio, local_max_ratio, local_checked);
            if (stats) {
                stats->local_attempted = true;
                stats->local_refs_checked = local_checked;
            }
            if (local_res.mode == "found") {
                if (stats) stats->local_succeeded = true;
                return local_res;
            }
            if (!hint->fallback_to_global) {
                return local_res;
            }
            if (stats) stats->global_fallback = true;
        }
    }

    int global_checked = 0;
    auto global_res = evaluatePass(nullptr, 0.0, 0.0, 0.0, 0.1, 6.0, global_checked);
    if (stats) stats->global_refs_checked = global_checked;
    return global_res;
}
} // namespace luxin

#include "pack_v2_impl.hpp"
