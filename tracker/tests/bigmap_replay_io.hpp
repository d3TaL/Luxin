#pragma once

// Desktop diagnostics only. No dependency from the Android library or session policy.
#include "luxin/bigmap_session.hpp"
#include <cmath>
#include <filesystem>
#include <iomanip>
#include <istream>
#include <locale>
#include <ostream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

namespace luxin::replay {

struct FrameInput {
    double timestamp;
    std::filesystem::path path;
};

inline double number(const std::string& text) {
    std::istringstream input(text);
    input.imbue(std::locale::classic());
    double value = 0;
    if (!(input >> value) || !std::isfinite(value)) throw std::invalid_argument("Invalid numeric input");
    input >> std::ws;
    if (!input.eof()) throw std::invalid_argument("Invalid numeric input");
    return value;
}

// TSV: PTS seconds TAB image path. No index/fps timestamp synthesis. Paths may
// contain spaces, but not tabs/newlines; relative paths are relative to the TSV.
inline std::vector<FrameInput> timeline(std::istream& input, const std::filesystem::path& base) {
    std::vector<FrameInput> frames;
    std::string line;
    while (std::getline(input, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.empty() || line.front() == '#') continue;
        const auto tab = line.find('\t');
        if (tab == std::string::npos || tab + 1 == line.size() || line.find('\t', tab + 1) != std::string::npos ||
            line.find('\0') != std::string::npos) throw std::invalid_argument("Invalid timeline row");
        const double timestamp = number(line.substr(0, tab));
        if (timestamp < 0 || (!frames.empty() && timestamp <= frames.back().timestamp))
            throw std::invalid_argument("Timeline timestamps must be nonnegative and strictly increasing");
        std::filesystem::path path(line.substr(tab + 1));
        frames.push_back({timestamp, path.is_absolute() ? path : base / path});
    }
    if (input.bad() || frames.empty()) throw std::invalid_argument("Empty or unreadable timeline");
    return frames;
}

inline void validateReference(const cv::Mat& gray, const cv::Mat& active, const cv::Mat& context,
                              double units, double x, double y) {
    if (gray.empty() || gray.type() != CV_8UC1 || active.type() != CV_8UC1 || context.type() != CV_8UC1 ||
        active.size() != gray.size() || context.size() != gray.size() ||
        !std::isfinite(units) || units <= 0 || !std::isfinite(x) || !std::isfinite(y))
        throw std::invalid_argument("Invalid reference or masks");
    // Do NOT derive/threshold authentic masks from the image, or replace empty
    // support with a full mask. Zero support is legitimate input to fail-closed CV.
}

inline void followHeader(std::ostream& out, const std::string& prefix) {
    for (const auto* field : {"outcome", "sparse_ok", "width", "height", "anchor_kp", "current_kp",
             "anchor_desc", "current_desc", "matches", "inliers", "ratio", "grid", "error_px", "scale",
             "angle_deg", "hull_fraction", "overlap_pixels", "overlap_fraction", "changed_pixels",
             "changed_fraction", "tiles_visited", "tile_x", "tile_y", "tile_w", "tile_h",
             "tile_valid", "tile_changed", "tile_fraction"}) out << ',' << prefix << field;
    for (int i = 0; i < 2; ++i) {
        for (const auto* field : {"x", "y", "w", "h", "mean_delta", "changed", "pixels", "fraction"})
            out << ',' << prefix << "control" << i << '_' << field;
    }
}

inline void followRow(std::ostream& out, const BigMapFollowStats& f) {
    out << ',' << f.outcome << ',' << int(f.geometry_accepted) << ',' << f.working_size.width << ',' << f.working_size.height
        << ',' << f.anchor_keypoints << ',' << f.current_keypoints << ',' << f.anchor_descriptors << ',' << f.current_descriptors
        << ',' << f.matches << ',' << f.inliers << ',' << f.inlier_ratio << ',' << f.grid_cells << ',' << f.mean_error_px
        << ',' << f.scale << ',' << f.angle_degrees << ',' << f.hull_fraction << ',' << f.overlap_pixels
        << ',' << f.overlap_fraction << ',' << f.changed_pixels << ',' << f.changed_fraction << ',' << f.tiles_evaluated
        << ',' << f.worst_tile.x << ',' << f.worst_tile.y << ',' << f.worst_tile.width << ',' << f.worst_tile.height
        << ',' << f.worst_tile_valid_pixels << ',' << f.worst_tile_changed_pixels << ',' << f.worst_tile_changed_fraction;
    for (const auto& c : f.controls) out << ',' << c.rect.x << ',' << c.rect.y << ',' << c.rect.width << ',' << c.rect.height
        << ',' << c.mean_delta << ',' << c.changed_pixels << ',' << c.pixels << ',' << c.changed_fraction;
}

inline void csvHeader(std::ostream& out) {
    out << "input,timestamp_s,phase,mode,has_geometry,absolute,throttled,reset,anchor_expired,anchor_age_s,gap_s,since_attempt_s,"
           "movement_px,stable,suspended,suspended_still,settle_movement_px,settle_still,settle_span_s,"
           "session_ms,follow_ms,settle_ms,features_ms,matching_ms,validation_ms,query_features,extraction_w,extraction_h";
    followHeader(out, "follow_");
    followHeader(out, "settle_");
    out << '\n';
}

inline void csvRow(std::ostream& out, size_t index, double timestamp, const BigMapSessionResult& r, double ms) {
    // No filenames, UID, source pixels, player coordinates or user-provided names.
    out.imbue(std::locale::classic());
    out << std::setprecision(17) << index << ',' << timestamp << ',' << r.phase << ',' << r.geometry.mode
        << ',' << int(!r.geometry.matrix.empty()) << ',' << int(r.absolute_attempted) << ',' << int(r.absolute_throttled)
        << ',' << r.reset_reason << ',' << int(r.anchor_expired) << ',' << r.anchor_age_seconds
        << ',' << r.observation_gap_seconds << ',' << r.since_attempt_seconds << ',' << r.movement_px
        << ',' << r.stable_frames << ',' << int(r.appearance_suspended) << ',' << r.suspended_still_frames
        << ',' << r.acquisition_movement_px << ',' << r.acquisition_still_frames << ',' << r.acquisition_still_seconds
        << ',' << ms << ',' << r.follow_ms << ',' << r.acquisition_follow_ms << ',' << r.registration.features_ms
        << ',' << r.registration.matching_ms << ',' << r.registration.validation_ms << ',' << r.registration.query_features
        << ',' << r.registration.extraction_width << ',' << r.registration.extraction_height;
    followRow(out, r.follow);
    followRow(out, r.acquisition_follow);
    out << '\n';
}

} // namespace luxin::replay
