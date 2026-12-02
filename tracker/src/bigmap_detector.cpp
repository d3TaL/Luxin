#include "luxin/bigmap_detector.hpp"
#include "bigmap_templates.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <vector>
#include <opencv2/imgproc.hpp>

namespace luxin {
namespace {
constexpr int kHeight = 720;
constexpr int kSize = 24;
constexpr int kGap = 160; // 320 px at 1440p, between '+' and '-'
constexpr int kHalfSize = kSize / 2;
constexpr int kHalfGap = kGap / 2;

struct MaskedTemplate {
    struct Tap {
        int dy = 0;
        int dx = 0;
        float w = 0.0f;
    };
    std::vector<Tap> taps;
    float inv_n = 0.0f;
};

MaskedTemplate buildMaskedTemplate(const cv::Mat& tpl, const cv::Mat& mask) {
    MaskedTemplate out;
    double sum = 0.0;
    int n = 0;
    for (int y = 0; y < tpl.rows; ++y) {
        for (int x = 0; x < tpl.cols; ++x) {
            if (mask.at<uint8_t>(y, x)) {
                sum += tpl.at<uint8_t>(y, x);
                ++n;
            }
        }
    }
    if (n == 0) return out;
    const double mean = sum / n;
    double sq = 0.0;
    for (int y = 0; y < tpl.rows; ++y) {
        for (int x = 0; x < tpl.cols; ++x) {
            if (mask.at<uint8_t>(y, x)) {
                const double d = tpl.at<uint8_t>(y, x) - mean;
                sq += d * d;
            }
        }
    }
    if (sq <= 1e-12) return out;
    const double inv_norm = 1.0 / std::sqrt(sq);
    out.taps.reserve(static_cast<size_t>(n));
    for (int y = 0; y < tpl.rows; ++y) {
        for (int x = 0; x < tpl.cols; ++x) {
            if (mask.at<uint8_t>(y, x)) {
                out.taps.push_back({y, x, static_cast<float>((tpl.at<uint8_t>(y, x) - mean) * inv_norm)});
            }
        }
    }
    out.inv_n = 1.0f / static_cast<float>(n);
    return out;
}

struct DetectorTemplates {
    MaskedTemplate plus24;
    MaskedTemplate minus24;
    MaskedTemplate plus12;
    MaskedTemplate minus12;
    cv::Mat dilate_kernel = cv::Mat::ones(3, 3, CV_8U);
    cv::Mat nms_kernel = cv::Mat::ones(5, 5, CV_8U);

    DetectorTemplates() {
        const cv::Mat p24(kSize, kSize, CV_8U, const_cast<uint8_t*>(bigmap_templates::plus));
        const cv::Mat m24(kSize, kSize, CV_8U, const_cast<uint8_t*>(bigmap_templates::minus));
        cv::Mat mask24(kSize, kSize, CV_8U, cv::Scalar(0));
        for (int y = 0; y < kSize; ++y) {
            for (int x = 0; x < kSize; ++x) {
                // Map icons can overlap corners outside the button's diamond.
                if (std::abs(x - 11.5) + std::abs(y - 11.5) <= 11) {
                    mask24.at<uint8_t>(y, x) = 255;
                }
            }
        }
        plus24 = buildMaskedTemplate(p24, mask24);
        minus24 = buildMaskedTemplate(m24, mask24);

        cv::Mat p12, m12;
        cv::resize(p24, p12, cv::Size(kHalfSize, kHalfSize), 0, 0, cv::INTER_AREA);
        cv::resize(m24, m12, cv::Size(kHalfSize, kHalfSize), 0, 0, cv::INTER_AREA);
        cv::Mat mask12(kHalfSize, kHalfSize, CV_8U, cv::Scalar(0));
        for (int y = 0; y < kHalfSize; ++y) {
            for (int x = 0; x < kHalfSize; ++x) {
                if (mask24.at<uint8_t>(2 * y, 2 * x) && mask24.at<uint8_t>(2 * y, 2 * x + 1) &&
                    mask24.at<uint8_t>(2 * y + 1, 2 * x) && mask24.at<uint8_t>(2 * y + 1, 2 * x + 1)) {
                    mask12.at<uint8_t>(y, x) = 255;
                }
            }
        }
        plus12 = buildMaskedTemplate(p12, mask12);
        minus12 = buildMaskedTemplate(m12, mask12);
    }
};

const DetectorTemplates& detectorTemplates() {
    static const DetectorTemplates kTemplates;
    return kTemplates;
}

cv::Mat matchMaskedDirect(const cv::Mat& img, const MaskedTemplate& tpl, int ksize) {
    const int out_h = img.rows - ksize + 1;
    const int out_w = img.cols - ksize + 1;
    if (out_h <= 0 || out_w <= 0 || tpl.taps.empty()) return {};
    const int step = static_cast<int>(img.step);
    const int n_taps = static_cast<int>(tpl.taps.size());
    std::vector<int> off(static_cast<size_t>(n_taps));
    std::vector<float> wt(static_cast<size_t>(n_taps));
    for (int i = 0; i < n_taps; ++i) {
        off[i] = tpl.taps[i].dy * step + tpl.taps[i].dx;
        wt[i] = tpl.taps[i].w;
    }
    cv::Mat out(out_h, out_w, CV_32F);
    for (int y = 0; y < out_h; ++y) {
        const uint8_t* base_row = img.ptr<uint8_t>(y);
        float* dst = out.ptr<float>(y);
        for (int x = 0; x < out_w; ++x) {
            const uint8_t* p = base_row + x;
            float num = 0.0f;
            int32_t s1 = 0;
            int32_t s2 = 0;
            for (int k = 0; k < n_taps; ++k) {
                const int32_t v = p[off[k]];
                s1 += v;
                s2 += v * v;
                num += wt[k] * static_cast<float>(v);
            }
            const float var = static_cast<float>(s2) - static_cast<float>(s1) * static_cast<float>(s1) * tpl.inv_n;
            if (var > 1e-3f) {
                const float val = num / std::sqrt(var);
                dst[x] = std::isfinite(val) ? std::clamp(val, -1.0f, 1.0f) : -1.0f;
            } else {
                dst[x] = 0.0f;
            }
        }
    }
    return out;
}

int columnMax(const cv::Mat& gray, int y, int x) {
    return std::max({gray.at<uint8_t>(y, x - 1), gray.at<uint8_t>(y, x),
                     gray.at<uint8_t>(y, x + 1)});
}

// Match Python round's ties-to-even for the half-pixel track-column offset.
int roundEven(double v) {
    const double lo = std::floor(v);
    if (v - lo == 0.5) return static_cast<int>(lo) % 2 == 0 ? static_cast<int>(lo) : static_cast<int>(lo + 1);
    return static_cast<int>(std::round(v));
}
int snapDstCoord(int lo, int hi, double scale) {
    int best = lo;
    double best_err = std::numeric_limits<double>::infinity();
    for (int d = lo; d <= hi; ++d) {
        const double scaled = d * scale;
        const double err = std::abs(scaled - std::round(scaled));
        if (err < best_err) {
            best_err = err;
            best = d;
        }
    }
    return best;
}

BigMapSignal detectBigMapCore(const cv::Mat& input, int color_code) {
    BigMapSignal signal;
    if (input.empty() || input.depth() != CV_8U ||
        input.cols <= input.rows || input.rows < 240 ||
        input.cols > input.rows * 4LL) return signal;

    // Crop only the left search strip (covering x in [0, 230), y in [201, 518) at 720p)
    // before color conversion and INTER_AREA resizing so frames do not pay full-screen cost.
    constexpr int x0 = 0, x1 = 230;   // int(0.32 * 720)
    constexpr int y0 = 201, y1 = 518; // int(0.28/0.72 * 720)
    const int full_w = roundEven(input.cols * 720.0 / input.rows);
    const double fx = static_cast<double>(input.cols) / full_w;
    const double fy = static_cast<double>(input.rows) / kHeight;
    const int dst_y0 = snapDstCoord(192, y0, fy);
    const int dst_y1 = snapDstCoord(y1, 528, fy);
    const int dst_x1 = snapDstCoord(x1, std::min(full_w, 240), fx);
    const int src_y0 = std::clamp(static_cast<int>(std::lround(dst_y0 * fy)), 0, input.rows - 1);
    const int src_y1 = std::clamp(static_cast<int>(std::lround(dst_y1 * fy)), src_y0 + 1, input.rows);
    const int src_x1 = std::clamp(static_cast<int>(std::lround(dst_x1 * fx)), 1, input.cols);

    const cv::Mat crop = input(cv::Rect(0, src_y0, src_x1, src_y1 - src_y0));
    cv::Mat crop_gray;
    if (color_code >= 0) cv::cvtColor(crop, crop_gray, color_code);
    else crop_gray = crop;

    cv::Mat resized;
    const cv::Size dst_size(dst_x1, dst_y1 - dst_y0);
    if (crop_gray.size() == dst_size) resized = crop_gray;
    else cv::resize(crop_gray, resized, dst_size, 0, 0, cv::INTER_AREA);

    cv::Mat roi = resized(cv::Rect(x0, y0 - dst_y0, x1 - x0, y1 - y0));
    const auto& tpl = detectorTemplates();
    const int half_w = roi.cols / 2;
    const int half_h = roi.rows / 2;
    cv::Mat half;
    cv::resize(roi(cv::Rect(0, 0, half_w * 2, half_h * 2)), half, cv::Size(half_w, half_h), 0, 0, cv::INTER_AREA);
    auto p12 = matchMaskedDirect(half.rowRange(0, half.rows - kHalfGap), tpl.plus12, kHalfSize);
    auto m12 = matchMaskedDirect(half.rowRange(kHalfGap - 1, half.rows), tpl.minus12, kHalfSize);
    if (p12.empty() || m12.empty()) return signal;
    cv::dilate(m12, m12, tpl.dilate_kernel);
    const int hrows = std::min(p12.rows, m12.rows - 1);
    if (hrows <= 0) return signal;
    cv::Mat j12;
    cv::min(p12.rowRange(0, hrows), m12.rowRange(1, 1 + hrows), j12);

    cv::Mat j12_dil;
    cv::dilate(j12, j12_dil, tpl.nms_kernel);
    struct CoarseCandidate {
        float score;
        int x;
        int y;
    };
    std::vector<CoarseCandidate> candidates;
    candidates.reserve(32);
    for (int y = 0; y < j12.rows; ++y) {
        const float* jr = j12.ptr<float>(y);
        const float* dr = j12_dil.ptr<float>(y);
        for (int x = 0; x < j12.cols; ++x) {
            if (jr[x] >= dr[x] && jr[x] > 0.15f) {
                candidates.push_back({jr[x], x, y});
            }
        }
    }
    if (candidates.empty()) return signal;
    std::sort(candidates.begin(), candidates.end(), [](const CoarseCandidate& a, const CoarseCandidate& b) {
        return a.score > b.score;
    });

    double best_joint = -2.0;
    double best_plus = -1.0;
    double best_minus = -1.0;
    cv::Point best(0, 0);
    const int max_px = roi.cols - kSize;
    const int max_py = roi.rows - kSize - kGap;
    const size_t n_refine = std::min<size_t>(candidates.size(), 16);
    for (size_t i = 0; i < n_refine; ++i) {
        if (i >= 4 && candidates[i].score < 0.30f) break;
        const int px0 = std::clamp(candidates[i].x * 2 - 2, 0, max_px);
        const int px1 = std::clamp(candidates[i].x * 2 + 3, 0, max_px);
        const int py0 = std::clamp(candidates[i].y * 2 - 2, 0, max_py);
        const int py1 = std::clamp(candidates[i].y * 2 + 3, 0, max_py);
        auto p24 = matchMaskedDirect(
            roi(cv::Rect(px0, py0, (px1 - px0) + kSize, (py1 - py0) + kSize)),
            tpl.plus24, kSize
        );
        const int mx0 = std::max(0, px0 - 1);
        const int mx1 = std::min(max_px, px1 + 1);
        const int my0 = std::max(0, py0 + kGap - 1);
        const int my1 = std::min(roi.rows - kSize, py1 + kGap + 1);
        auto m24 = matchMaskedDirect(
            roi(cv::Rect(mx0, my0, (mx1 - mx0) + kSize, (my1 - my0) + kSize)),
            tpl.minus24, kSize
        );
        if (p24.empty() || m24.empty()) continue;
        cv::dilate(m24, m24, tpl.dilate_kernel);
        const int ox = px0 - mx0;
        const int oy = (py0 + kGap) - my0;
        for (int dy = 0; dy < p24.rows; ++dy) {
            const float* pr = p24.ptr<float>(dy);
            const float* mr = m24.ptr<float>(oy + dy) + ox;
            for (int dx = 0; dx < p24.cols; ++dx) {
                const double pv = pr[dx];
                const double mv = mr[dx];
                const double jv = std::min(pv, mv);
                if (jv > best_joint) {
                    best_joint = jv;
                    best_plus = pv;
                    best_minus = mv;
                    best = cv::Point(px0 + dx, py0 + dy);
                }
            }
        }
    }
    if (best_joint < -1.5) return signal;
    signal.plus_score = best_plus;
    signal.minus_score = best_minus;

    const int cx = best.x + x0 + kSize / 2;
    const int cy = best.y + kSize / 2;
    const int xl = roundEven(cx - 4.5), xr = roundEven(cx + 4.5);
    const int top = cy + 20, bottom = cy + kGap - 20;
    if (xl < 1 || xr + 2 >= roi.cols || top < 0 || bottom > roi.rows) return signal;
    int count = 0;
    for (int y = top; y < bottom; ++y) {
        double inner = 0.0;
        for (int x = xl + 3; x < xr - 2; ++x) inner += roi.at<uint8_t>(y, x);
        inner /= xr - xl - 5;
        if (columnMax(roi, y, xl) - inner > 12 && columnMax(roi, y, xr) - inner > 12) ++count;
    }
    signal.track_fraction = static_cast<double>(count) / (bottom - top);
    signal.detected = signal.plus_score >= 0.70 && signal.minus_score >= 0.70 && signal.track_fraction >= 0.60;
    return signal;
}
} // namespace

BigMapSignal detectBigMap(const cv::Mat& input) {
    if (input.channels() != 1 && input.channels() != 3) return {};
    return detectBigMapCore(input, input.channels() == 3 ? cv::COLOR_BGR2GRAY : -1);
}

BigMapSignal detectBigMapRgba(const cv::Mat& rgba) {
    if (rgba.channels() != 4) return {};
    return detectBigMapCore(rgba, cv::COLOR_RGBA2GRAY);
}
} // namespace luxin
