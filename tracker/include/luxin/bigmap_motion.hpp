#pragma once

#include "luxin/bigmap_geometry.hpp"
#include "luxin/pack_v2.hpp"

#include <array>
#include <cstdint>
#include <functional>
#include <future>
#include <memory>
#include <string>
#include <vector>

namespace luxin {

struct BigMapFollowDebug {
    cv::Size working_size;
    std::vector<cv::Point2f> debug_points; // accepted inlier destinations in working-image pixels, max 48
};

struct BigMapSessionResult {
    BigMapGeometry geometry;
    std::string phase = "acquiring";
    bool measured_motion = false;
    BigMapFollowDebug follow;
};

struct BigMapMotionStep {
    const char *reason = "no_previous_frame";
    bool ok = false;
    int corners = 0, matches = 0, inliers = 0;
    double error_px = 0, lk_ms = 0, ransac_ms = 0;
    double fallback_ms = 0, fallback_scale = 0;
    int fallback_matches = 0, fallback_inliers = 0;
    bool fallback_tried = false, fallback_ok = false;
    cv::Matx33d work = cv::Matx33d::eye(); // last good -> current, working pixels
    std::vector<cv::Point2f> debug_points; // optional inlier destinations, at most 48 working-pixel pairs
};

enum class ControlVerdict { Unverifiable, Map, Overlay };
struct MotionControlObservation {
    ControlVerdict verdict = ControlVerdict::Unverifiable;
    double coverage = 0.;
    bool screen_fixed = false; // unwarped comparison passed while the map prediction failed during motion
    double warped_residual = -1., fixed_residual = -1.; // mean absolute gray-level error; -1 = no samples
    double warped_changed_fraction = -1., fixed_changed_fraction = -1.; // residual >24, same covered pixels
    int static_latch_frames = 0, static_release_frames = 0;
    const char *latch_reason = "none";
};

struct BigMapMotionStats {
    BigMapMotionStep step;
    cv::Matx33d chain = cv::Matx33d::eye(); // frame_0 -> current captured pixels; only valid on success
    cv::Vec3d velocity{};                   // d(log s)/s, dx/s, dy/s at the captured frame centre
    uint64_t epoch = 0;
    bool bridge = false, lost = false, overlay_hidden = false, requested = false;
    int clip_right_px = 0; // > 0 when right panel is latched: clip overlay drawing to x in [0, clip_right_px]
    std::array<MotionControlObservation, 2> controls{};
    const char *absolute = "none";
    const char *abs_reason = "none", *lost_reason = "none", *abs_mode = "none";
    double recovery_ms = -1;
    double jump_3120 = 0, path_since_abs = 0, zoom_since_abs = 0, abs_age_s = -1;
    unsigned abs_conflicts = 0;
    BigMapRegistrationStats abs_registration{};
    double abs_search_ms = -1;
    BigMapLayerClassification content_layer{};
    bool content_layer_confirmed = false;
    double layer_classify_ms = 0.0;
};

// Single serialized owner. Workers own their snapshot/refs and never touch session state.
// update/reset do not wait for SIFT. Destruction joins the last outstanding worker.
class BigMapMotionSession {
  public:
    using Refs = std::vector<std::shared_ptr<LayerReference>>;
    using Launch = std::function<std::future<BigMapGeometry>(cv::Mat, Refs, double)>;
    explicit BigMapMotionSession(Launch launch = {});
    ~BigMapMotionSession();
    BigMapMotionSession(const BigMapMotionSession &) = delete;
    BigMapMotionSession &operator=(const BigMapMotionSession &) = delete;

    // Frame timestamp is monotonic capture time (ns); generation is monotonic across restarts.
    // Call reset on pause, reference mutation and external map invalidation, even within a generation.
    void reset();
    void setPackV2(std::shared_ptr<const PackV2> pack);
    BigMapSessionResult update(const cv::Mat &frame, const Refs &refs, int64_t timestamp_ns,
                               uint64_t generation, BigMapMotionStats *stats = nullptr,
                                bool debug_points = false, bool rgba = false);

  private:
    struct State;
    std::unique_ptr<State> state_;
};

} // namespace luxin
