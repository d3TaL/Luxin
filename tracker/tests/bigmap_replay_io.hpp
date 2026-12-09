#pragma once

// Desktop diagnostics only. No dependency from the Android library or session policy.
#include <opencv2/core.hpp>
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

} // namespace luxin::replay
