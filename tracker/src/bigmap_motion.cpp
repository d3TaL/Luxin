#include "bigmap_motion_math.hpp"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <deque>
#include <optional>
#include <numeric>
#include <random>
#include <string_view>
#include <opencv2/features2d.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/video/tracking.hpp>
#ifdef __linux__
#include <sys/resource.h>
#endif

namespace luxin::motion {
using Clock = std::chrono::steady_clock;
constexpr int kMin = 12;
double elapsed(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}
Pose similarity(double s, double tx, double ty) {
    return {s, 0, tx, 0, s, ty, 0, 0, 1};
}
cv::Point2d project(const Pose &m, cv::Point2d p) {
    return {m(0, 0) * p.x + m(0, 1) * p.y + m(0, 2), m(1, 0) * p.x + m(1, 1) * p.y + m(1, 2)};
}
cv::Point2d shift(const Pose &m, cv::Size size) {
    cv::Point2d c(size.width * .5, size.height * .5);
    return project(m, c) - c;
}
Pose predict(const Pose &previous, double dt_ratio, cv::Size size) {
    const double a = std::clamp(dt_ratio, .25, 2.5), s = std::pow(previous(0, 0), a);
    auto d = a * shift(previous, size);
    return similarity(s, d.x - (s - 1) * size.width * .5, d.y - (s - 1) * size.height * .5);
}
Pose correction(const Pose &snapshot_chain, const Pose &absolute) {
    return snapshot_chain.inv() * absolute;
}

static BigMapMotionStep fitRange(const Points &p, const Points &q, std::vector<uchar> &mask,
                                 double min_scale, double max_scale, int iterations) {
    BigMapMotionStep r;
    const int n = r.matches = static_cast<int>(p.size());
    mask.assign(n, 0);
    r.reason = "insufficient_fb_matches";
    if (n < kMin || q.size() != p.size())
        return r;
    std::mt19937 rng(0);
    std::uniform_int_distribution<int> first(0, n - 1), offset(1, n - 1);
    double best_cost = 0;
    int best = 0;
    std::vector<uchar> candidate(n);
    auto score = [&](double s, cv::Point2d t, std::vector<uchar> &flags, double &cost, double *sum) {
        int count = 0;
        cost = 0;
        if (sum)
            *sum = 0;
        for (int k = 0; k < n; ++k) {
            const auto residual = s * p[k] + t - q[k];
            const double d = residual.dot(residual);
            if ((flags[k] = (d <= 4.0))) {
                ++count;
                cost += d;
                if (sum)
                    *sum += std::sqrt(d);
            }
        }
        return count;
    };
    r.reason = "insufficient_inliers";
    for (int iter = 0; iter < iterations; ++iter) {
        const int i = first(rng), j = (i + offset(rng)) % n;
        const auto dp = p[j] - p[i];
        const double denom = dp.dot(dp);
        if (denom < 25)
            continue;
        const double s = dp.dot(q[j] - q[i]) / denom;
        if (!(s >= min_scale && s <= max_scale))
            continue;
        const auto t = .5 * (q[i] + q[j] - s * (p[i] + p[j]));
        double cost;
        const int count = score(s, t, candidate, cost, nullptr);
        if (count > best || (count == best && cost < best_cost)) {
            mask.swap(candidate);
            best = count;
            best_cost = cost;
        }
    }
    for (int pass = 0; pass < 2; ++pass) {
        if (best < kMin)
            return r;
        cv::Point2d pm{}, qm{};
        for (int i = 0; i < n; ++i)
            if (mask[i]) {
                pm += p[i];
                qm += q[i];
            }
        pm *= 1. / best;
        qm *= 1. / best;
        double numerator = 0, denom = 0;
        for (int i = 0; i < n; ++i)
            if (mask[i]) {
                const auto dp = p[i] - pm;
                numerator += dp.dot(q[i] - qm);
                denom += dp.dot(dp);
            }
        if (denom <= 1e-9) {
            r.reason = "degenerate_inliers";
            return r;
        }
        const double s = numerator / denom;
        if (!(s >= min_scale && s <= max_scale)) {
            r.reason = "scale_bounds";
            return r;
        }
        const auto t = qm - s * pm;
        double cost, sum;
        best = score(s, t, mask, cost, &sum);
        r.inliers = best;
        r.error_px = best ? sum / best : 0;
        r.work = similarity(s, t.x, t.y);
    }
    if (best < kMin)
        return r;
    if (best < .35 * n) {
        r.reason = "inlier_ratio";
        return r;
    }
    if (!(r.error_px <= 2)) {
        r.reason = "reprojection_error";
        return r;
    }
    r.ok = true;
    r.reason = "ok";
    return r;
}

BigMapMotionStep fit(const Points &p, const Points &q, std::vector<uchar> &mask) {
    return fitRange(p,q,mask,.5,2.,300);
}

void requireFixedAdvantage(MotionControlObservation &c, bool moving) {
    constexpr double kFixedHypothesisRatio = .5;
    if (moving && c.verdict == ControlVerdict::Overlay &&
        !(c.screen_fixed && c.fixed_residual <= kFixedHypothesisRatio * c.warped_residual &&
          c.fixed_changed_fraction <= kFixedHypothesisRatio * c.warped_changed_fraction))
        c.verdict = ControlVerdict::Unverifiable;
}

void classifyControl(MotionControlObservation &c, bool moving) {
    c.verdict = ControlVerdict::Unverifiable;
    c.screen_fixed = false;
    if (!(c.coverage >= .90)) return;
    const auto matches = [moving](double mean, double frac) {
        return mean >= 0 && mean <= (moving ? 12. : 6.) && frac >= 0 && frac <= .04;
    };
    c.verdict = matches(c.warped_residual, c.warped_changed_fraction) ? ControlVerdict::Map : ControlVerdict::Overlay;
    c.screen_fixed = moving && c.verdict == ControlVerdict::Overlay && matches(c.fixed_residual, c.fixed_changed_fraction);
    requireFixedAdvantage(c, moving);
}

void ControlLatch::observe(MotionControlObservation &c, bool moving) {
    // Provisional: the phone log contains map negatives but no labelled panel opening.
    constexpr int kStaticLatchFrames = 3, kStaticReleaseFrames = 2;
    constexpr double kStaticLatchFraction = .25, kStaticLatchResidual = 8.;
    strong = !moving && c.verdict == ControlVerdict::Overlay && c.warped_changed_fraction >= kStaticLatchFraction &&
             c.warped_residual >= kStaticLatchResidual ? std::min(strong + 1, kStaticLatchFrames) : 0;
    clean = hidden && !moving && c.verdict == ControlVerdict::Map ? std::min(clean + 1, kStaticReleaseFrames) : 0;
    if (moving && c.verdict != ControlVerdict::Unverifiable) hidden = c.verdict == ControlVerdict::Overlay;
    if (strong == kStaticLatchFrames) hidden = true;
    if (clean == kStaticReleaseFrames) hidden = false;
    c.static_latch_frames = strong;
    c.static_release_frames = clean;
    c.latch_reason = strong == kStaticLatchFrames ? "static_latch" : strong ? "static_latch_pending" :
                     clean == kStaticReleaseFrames ? "static_release" : clean ? "static_release_pending" : "none";
}

namespace {
std::atomic<bool> g_lk_pyramid_cache_enabled{true};

struct LkPyramid {
    std::vector<cv::Mat> mats;
    int max_level = -1;
    int requested_level = -1;
    cv::Size size;
    void clear() {
        mats.clear();
        max_level = -1;
        requested_level = -1;
        size = {};
    }
    bool validFor(const cv::Mat &img, int needed_level) const {
        return !mats.empty() && requested_level >= needed_level && size == img.size();
    }
};

void ensureLkPyramid(const cv::Mat &img, int needed_level, LkPyramid &pyr) {
    if (pyr.validFor(img, needed_level))
        return;
    pyr.clear();
    if (img.empty())
        return;
    pyr.max_level = cv::buildOpticalFlowPyramid(img, pyr.mats, {21, 21}, needed_level, true);
    pyr.requested_level = needed_level;
    pyr.size = img.size();
}

std::vector<cv::Mat> pyramidPrefix(const LkPyramid &pyr, int level) {
    const size_t wanted = static_cast<size_t>(level + 1) * 2;
    if (pyr.mats.size() <= wanted)
        return pyr.mats;
    return std::vector<cv::Mat>(pyr.mats.begin(), pyr.mats.begin() + wanted);
}

cv::Mat gray360(const cv::Mat &frame, bool rgba, cv::Mat &owned_full_gray) {
    cv::Mat gray, small;
    if (frame.channels() == 1) {
        owned_full_gray.release();
        gray = frame;
    } else {
        cv::cvtColor(frame, owned_full_gray,
                     frame.channels() == 3 ? cv::COLOR_BGR2GRAY : (rgba ? cv::COLOR_RGBA2GRAY : cv::COLOR_BGRA2GRAY));
        gray = owned_full_gray;
    }
    if (gray.rows <= 360)
        return gray.clone();
    cv::resize(gray, small, {cvRound(gray.cols * (360. / gray.rows)), 360}, 0, 0, cv::INTER_AREA);
    return small;
}
struct Masks {
    cv::Mat ui, corners, control_source;
    void prepare(cv::Size size) {
        if (ui.size() == size)
            return;
        ui = bigMapGeometryMask(size);
        control_source = bigMapControlSourceMask(size);
        cv::erode(ui, corners, cv::getStructuringElement(cv::MORPH_RECT, {23, 23}), {-1, -1}, 1,
                  cv::BORDER_CONSTANT, cv::Scalar(0));
        if (cv::countNonZero(corners) < 64)
            corners = ui.clone();
    }
};
// Pixel evidence only, never a threshold on the fitted LK transform. Exact repeats and
// bounded, uncorrelated 8-bit dither are static; coherent subpixel motion must accumulate.
// Symmetric gradients avoid correlating a noisy previous frame with its own residual.
bool staticPixels(const cv::Mat &prev, const cv::Mat &now, const cv::Mat &mask) {
    constexpr int kNoiseDelta = 2; // independent +/-1 gray-level dither in each frame
    constexpr double kNoiseSigma = 6.;
    double energy = 0;
    cv::Vec3d dot{}, gradient_energy{};
    int count = 0;
    for (int y = 1; y < prev.rows - 1; ++y) {
        for (int x = 1; x < prev.cols - 1; ++x) {
            if (!mask.at<uchar>(y, x))
                continue;
            const double delta = int(now.at<uchar>(y, x)) - int(prev.at<uchar>(y, x));
            if (std::abs(delta) > kNoiseDelta)
                return false;
            auto average = [&](int row, int col) {
                return .5 * (int(now.at<uchar>(row, col)) + int(prev.at<uchar>(row, col)));
            };
            const double gx = average(y, x + 1) - average(y, x - 1);
            const double gy = average(y + 1, x) - average(y - 1, x);
            const cv::Vec3d g(gx, gy, gx * (x - prev.cols * .5) + gy * (y - prev.rows * .5));
            for (int k = 0; k < 3; ++k) {
                dot[k] += delta * g[k];
                gradient_energy[k] += g[k] * g[k];
            }
            energy += delta * delta;
            ++count;
        }
    }
    if (count < 64)
        return false;
    for (int k = 0; k < 3; ++k)
        if (dot[k] * dot[k] > kNoiseSigma * kNoiseSigma * (energy / count) * gradient_energy[k])
            return false;
    return true;
}
BigMapMotionStep trackLK(const cv::Mat &prev, const cv::Mat &now, const Masks &masks,
                       const std::optional<Pose> &prediction, bool debug_points = false,
                       LkPyramid *prev_pyr = nullptr, LkPyramid *now_pyr = nullptr) {
    auto start = Clock::now();
    std::vector<cv::Point2f> points;
    cv::goodFeaturesToTrack(prev, points, 250, .01, std::max(6, prev.rows / 36), masks.corners, 7);
    const bool use_cache = prev_pyr != nullptr && now_pyr != nullptr &&
                           g_lk_pyramid_cache_enabled.load(std::memory_order_relaxed);
    auto attempt = [&](const Pose *pred) {
        BigMapMotionStep r;
        r.reason = "insufficient_corners";
        if (points.size() < kMin)
            return r;
        std::vector<cv::Point2f> forward, back;
        std::vector<uchar> valid, reverse;
        auto flow = [&](const cv::Mat &a, const cv::Mat &b, LkPyramid *pa, LkPyramid *pb,
                        const auto &from, auto &to, auto &status, const Pose *init) {
            if (init)
                for (auto p : from)
                    to.push_back(project(*init, p));
            const int level = !init && a.rows >= 540 ? 3 : 2;
            const auto criteria = cv::TermCriteria(cv::TermCriteria::COUNT | cv::TermCriteria::EPS, 30, .01);
            const int flags = init ? cv::OPTFLOW_USE_INITIAL_FLOW : 0;
            if (use_cache) {
                ensureLkPyramid(a, level, *pa);
                ensureLkPyramid(b, level, *pb);
                if (pa->max_level > level || pb->max_level > level) {
                    auto sa = pyramidPrefix(*pa, level);
                    auto sb = pyramidPrefix(*pb, level);
                    cv::calcOpticalFlowPyrLK(sa, sb, from, to, status, cv::noArray(), {21, 21}, level, criteria, flags);
                } else {
                    cv::calcOpticalFlowPyrLK(pa->mats, pb->mats, from, to, status, cv::noArray(), {21, 21}, level,
                                             criteria, flags);
                }
            } else {
                cv::calcOpticalFlowPyrLK(a, b, from, to, status, cv::noArray(), {21, 21}, level, criteria, flags);
            }
        };
        flow(prev, now, prev_pyr, now_pyr, points, forward, valid, pred);
        Pose inverse;
        if (pred)
            inverse = pred->inv();
        flow(now, prev, now_pyr, prev_pyr, forward, back, reverse, pred ? &inverse : nullptr);
        Points p, q;
        for (size_t i = 0; i < points.size(); ++i) {
            if (!valid[i] || !reverse[i] || !(cv::norm(points[i] - back[i]) <= 1.5))
                continue;
            cv::Point pixel = forward[i];
            if (cv::Rect({}, now.size()).contains(pixel) && masks.ui.at<uchar>(pixel)) {
                p.push_back(points[i]);
                q.push_back(forward[i]);
            }
        }
        auto begin_fit = Clock::now();
        std::vector<uchar> inliers;
        r = fit(p, q, inliers);
        if (debug_points && r.ok)
            for (size_t i = 0; i < q.size() && r.debug_points.size() < 48; ++i)
                if (inliers[i] && q[i].x >= 0 && q[i].y >= 0 && q[i].x < now.cols && q[i].y < now.rows)
                    r.debug_points.push_back(q[i]);
        r.ransac_ms = elapsed(begin_fit);
        return r;
    };
    auto r = attempt(prediction ? &*prediction : nullptr);
    if (!r.ok && prediction) {
        const double first_fit = r.ransac_ms;
        r = attempt(nullptr);
        r.ransac_ms += first_fit;
    }
    r.corners = static_cast<int>(points.size());
    if (r.ok && staticPixels(prev, now, masks.corners)) {
        r.work = Pose::eye();
        r.reason = "static_pixels";
    }
    r.lk_ms = elapsed(start) - r.ransac_ms;
    return r;
}

double maxTravel(const Pose &m, cv::Size size) {
    double maximum = 0;
    for (double x : {0., double(size.width)})
        for (double y : {0., double(size.height)}) {
            cv::Point2d p(x, y);
            maximum = std::max(maximum, cv::norm(project(m, p) - p));
        }
    return maximum;
}
const std::array<cv::Rect, 2> kControls = {cv::Rect(2790, 500, 170, 450), cv::Rect(2020, 540, 120, 350)};

MotionControlObservation observeControl(cv::Rect base, const cv::Mat &prev, const cv::Mat &now,
                                        const cv::Mat &allowed, const Pose &inverse, bool moving) {
    const double sx = now.cols / 3120., sy = now.rows / 1440.;
    cv::Rect box(cvRound(base.x * sx), cvRound(base.y * sy), std::max(1, cvRound(base.width * sx)),
                 std::max(1, cvRound(base.height * sy)));
    box &= cv::Rect({}, now.size());
    MotionControlObservation result;
    if (box.empty())
        return result;
    int count = 0, changed = 0, fixed_changed = 0;
    double sum = 0, fixed_sum = 0;
    for (int y = box.y; y < box.br().y; ++y) {
        for (int x = box.x; x < box.br().x; ++x) {
            // Test the actual bilinear footprint: no extrapolation or UI-masked neighbours.
            const auto p = project(inverse, {double(x), double(y)});
            if (!(p.x >= 0 && p.x <= prev.cols - 1 && p.y >= 0 && p.y <= prev.rows - 1))
                continue;
            const int x0 = cvFloor(p.x), x1 = cvCeil(p.x), y0 = cvFloor(p.y), y1 = cvCeil(p.y);
            if (!(allowed.at<uchar>(y0, x0) && allowed.at<uchar>(y0, x1) && allowed.at<uchar>(y1, x0) &&
                  allowed.at<uchar>(y1, x1)))
                continue;
            const double dx = p.x - x0, dy = p.y - y0;
            const auto sample = [&](int row) {
                return (1 - dx) * prev.at<uchar>(row, x0) + dx * prev.at<uchar>(row, x1);
            };
            const double current = now.at<uchar>(y, x);
            const double d = std::abs(current - ((1 - dy) * sample(y0) + dy * sample(y1)));
            const double fixed = std::abs(current - prev.at<uchar>(y, x));
            ++count;
            sum += d;
            changed += d > 24.;
            fixed_sum += fixed;
            fixed_changed += fixed > 24.;
        }
    }
    result.coverage = double(count) / box.area();
    if (count) {
        result.warped_residual = sum / count;
        result.fixed_residual = fixed_sum / count;
        result.warped_changed_fraction = double(changed) / count;
        result.fixed_changed_fraction = double(fixed_changed) / count;
    }
    classifyControl(result, moving);
    return result;
}
bool validSimilarity(const Pose &p) {
    const double scale = std::hypot(p(0, 0), p(1, 0));
    return cv::checkRange(cv::Mat(p)) && std::isfinite(scale * scale) && scale > 1e-8 &&
           std::abs(p(0, 0) - p(1, 1)) <= 1e-6 * scale && std::abs(p(1, 0) + p(0, 1)) <= 1e-6 * scale;
}

BigMapMotionStep track(const cv::Mat &prev, const cv::Mat &now, const Masks &masks,
                       const std::optional<Pose> &prediction, bool debug_points,
                       LkPyramid *prev_pyr = nullptr, LkPyramid *now_pyr = nullptr) {
    auto r = trackLK(prev, now, masks, prediction, debug_points, prev_pyr, now_pyr);
    if (r.ok) return r;
    const auto start = Clock::now();
    r.fallback_tried = true;
    auto sift = cv::SIFT::create(1500);
    std::vector<cv::KeyPoint> kp[2];
    cv::Mat desc[2];
    sift->detectAndCompute(prev, masks.ui, kp[0], desc[0]);
    sift->detectAndCompute(now, masks.ui, kp[1], desc[1]);
    Points p,q;
    if (!desc[0].empty() && desc[1].rows >= 2) {
        std::vector<std::vector<cv::DMatch>> pairs;
        cv::BFMatcher(cv::NORM_L2).knnMatch(desc[0],desc[1],pairs,2);
        // Repeated query features cannot vote multiple times for one destination.
        std::vector<cv::DMatch> best(desc[1].rows);
        for (const auto &v : pairs)
            if (v.size() == 2 && v[0].distance < .75 * v[1].distance && v[0].distance < best[v[0].trainIdx].distance)
                best[v[0].trainIdx] = v[0];
        for (auto m : best) if (m.queryIdx >= 0) {
            p.push_back(kp[0][m.queryIdx].pt);
            q.push_back(kp[1][m.trainIdx].pt);
        }
    }
    std::vector<uchar> inliers;
    auto b = fitRange(p,q,inliers,.3,3.5,1000);
    r.fallback_matches = b.matches;
    r.fallback_inliers = b.inliers;
    r.fallback_scale = b.inliers ? b.work(0,0) : 0;
    if (b.ok && b.inliers >= 24 && b.inliers >= .45 * b.matches && validSimilarity(b.work) &&
        !competingFallback(p,q,inliers,b,now.size())) {
        // Guard against a single icon or compact repeated decoration defining a map pose.
        std::vector<cv::Point2f> source,destination;
        for (size_t i=0; i<p.size(); ++i) if (inliers[i]) {
            source.emplace_back(p[i]); destination.emplace_back(q[i]);
        }
        auto supported = [&](const auto &points) {
            std::vector<cv::Point2f> hull;
            cv::convexHull(points,hull);
            return cv::contourArea(hull) >= .008 * now.total();
        };
        if (supported(source) && supported(destination)) {
            r.fallback_ok = r.ok = true;
            r.work = b.work; r.matches = b.matches; r.inliers = b.inliers; r.error_px = b.error_px;
            r.reason = "sift_fallback";
            if (debug_points) {
                destination.resize(std::min<size_t>(48,destination.size()));
                r.debug_points = std::move(destination);
            }
        }
    }
    r.fallback_ms = elapsed(start);
    return r;
}
double scaleOf(const Pose &p) {
    return std::hypot(p(0, 0), p(1, 0));
}
Pose interpolate(const Pose &a, const Pose &b, double f) {
    if (f >= 1)
        return b;
    double s = scaleOf(a) * std::pow(scaleOf(b) / scaleOf(a), f);
    double angle = std::atan2(a(1, 0), a(0, 0));
    angle += f * std::remainder(std::atan2(b(1, 0), b(0, 0)) - angle, 2 * CV_PI);
    const double c = s * std::cos(angle), d = s * std::sin(angle);
    return {c, -d, a(0, 2) + f * (b(0, 2) - a(0, 2)), d, c, a(1, 2) + f * (b(1, 2) - a(1, 2)), 0, 0, 1};
}
// Conjugating by the work/frame resize preserves uniform scale even for a rounded width.
Pose changeUnits(Pose p, double x, double y) {
    p(0, 2) *= x;
    p(1, 2) *= y;
    return p;
}
constexpr int64_t ms = 1000000;
constexpr int64_t kBridge = 600 * ms, kHistory = 5000 * ms, kRetain = kHistory;
constexpr int kFailures = 8, kLocalFailuresToLost = 3;
constexpr int64_t kRefresh = 2000 * ms, kCalmRefresh = 4000 * ms, kRetry = 1500 * ms, kIndependent = 1000 * ms;
constexpr double kSlow = 1, kPathBudget = 2400, kZoomBudget = 3;
constexpr double kCalmJump = 2.0, kCalmPath = 200.0, kCalmZoom = 0.15;
constexpr double kSmall = 15, kLarge = 120, kScaleJump = .05, kAgree = 20, kTau = .15;
constexpr double kAlpha = .6, kBeta = .2;
struct Sample {
    int64_t ts;
    Pose chain;
    double path, zoom;
};
struct Snapshot {
    uint64_t epoch;
    int64_t ts;
    cv::Mat gray;
    LkPyramid pyr;
    bool connected;
    bool bound;
    std::optional<Pose> expected; // K -> snapshot, retained solely for cross-epoch conflict checking
};
struct Suspicion {
    int64_t ts;
    Pose pose;
};
struct Epoch {
    cv::Size size;
    cv::Mat good;
    LkPyramid good_pyr;
    Masks masks;
    Pose chain = Pose::eye(), previous = Pose::eye();
    int64_t good_ts = -1, previous_dt = 0, request_ts = -1, abs_ts = -1;
    int failures = 0, blend_frames = 0, fallback_streak = 0, local_failures = 0, calm_abs_streak = 0;
    bool urgent = false;
    bool budget_was_exceeded = false;
    double path = 0, zoom = 0, abs_path = 0, abs_zoom = 0;
    unsigned conflicts = 0;
    std::optional<Pose> applied, target;
    std::optional<Suspicion> suspect;
    BigMapGeometry identity;
    cv::Vec3d measurement{}, filtered{}, velocity{};
    std::deque<Sample> history;
    bool overBudget() const { return path - abs_path > kPathBudget || zoom - abs_zoom > kZoomBudget; }
    void record(int64_t ts, const cv::Mat &gray, LkPyramid pyr = {}) {
        good_ts = ts;
        good = gray;
        good_pyr = std::move(pyr);
        history.push_back({ts, chain, path, zoom});
        // >=5s even at 240Hz, and at least 240 poses at slower normal capture rates.
        while (history.size() > 2048 || (history.size() > 240 && ts - history.front().ts > kHistory))
            history.pop_front();
    }
};
} // namespace
bool lkPyramidCacheEnabledForTest() { return g_lk_pyramid_cache_enabled.load(std::memory_order_relaxed); }
void setLkPyramidCacheEnabledForTest(bool enabled) {
    g_lk_pyramid_cache_enabled.store(enabled, std::memory_order_relaxed);
}
bool controlMoving(const Pose &step, cv::Size work_size) { return maxTravel(step, work_size) >= 2.; }
bool competingFallback(const Points &p, const Points &q, const std::vector<uchar> &mask,
                       const BigMapMotionStep &winner, cv::Size size) {
    const int competing = std::max(12, int(std::ceil(.75 * winner.inliers)));
    std::vector<int> outside;
    for (size_t i=0; i<p.size(); ++i) if (!mask[i]) outside.push_back(int(i));
    if (outside.empty()) return false;
    // Seed from non-winner votes but score ALL matches: two different zooms can
    // agree in the centre and disagree strongly near the frame boundaries.
    const Pose inverse = winner.work.inv();
    std::mt19937 rng(42);
    std::uniform_int_distribution<int> any(0,int(p.size())-1);
    for (int k=0;k<1000;++k) {
        const int i=outside[k%outside.size()], j=any(rng);
        const auto dp=p[i]-p[j]; const double length=dp.dot(dp);
        if (length<25) continue;
        const double s=dp.dot(q[i]-q[j])/length;
        if (!(s>=.3 && s<=3.5)) continue;
        const auto t=.5*(q[i]+q[j]-s*(p[i]+p[j]));
        if (maxTravel(similarity(s,t.x,t.y)*inverse,size)<=4.) continue;
        Points seed_p,seed_q;
        for (size_t n=0;n<p.size();++n) {
            const auto d=s*p[n]+t-q[n];
            if (d.dot(d)<=4.) { seed_p.push_back(p[n]); seed_q.push_back(q[n]); }
        }
        if (int(seed_p.size())<competing) continue;
        // Refit the consensus; a noisy two-point seed for the original model
        // is not a distinct hypothesis when its least-squares fit agrees.
        const auto pm=std::accumulate(seed_p.begin(),seed_p.end(),cv::Point2d{})*(1./seed_p.size());
        const auto qm=std::accumulate(seed_q.begin(),seed_q.end(),cv::Point2d{})*(1./seed_q.size());
        double num=0,den=0;
        for(size_t n=0;n<seed_p.size();++n){const auto d=seed_p[n]-pm; num+=d.dot(seed_q[n]-qm); den+=d.dot(d);}
        if (den<25.) continue;
        const double sr=num/den; const auto tr=qm-sr*pm;
        if (sr<.3 || sr>3.5 || maxTravel(similarity(sr,tr.x,tr.y)*inverse,size)<=4.) continue;
        int count=0, unique=0;
        for (size_t n=0;n<p.size();++n) {
            const auto d=sr*p[n]+tr-q[n]; if(d.dot(d)<=4.) { ++count; unique+=!mask[n]; }
        }
        if (count>=competing && unique>=2) return true;
    }
    return false;
}
} // namespace luxin::motion

namespace luxin {
using namespace motion;

struct BigMapMotionSession::State {
    Launch launch;
    std::shared_ptr<const PackV2> pack_v2;
    uint64_t epoch = 1, generation = 0;
    int64_t last_ts = -1;
    int64_t first_failure = -1;
    Epoch e;
    // Tracking loss/rebase or a delayed absolute result cannot clear an overlay latch.
    std::array<ControlLatch, 2> overlay{};
    // Immutable grayscale immediately before strong evidence, for a still panel
    // whose appearance changes just once. Each ROI owns its own short-lived baseline.
    struct ControlBase { cv::Mat gray; Pose to_now = Pose::eye(); };
    std::array<ControlBase, 2> control_base{};
    std::optional<Snapshot> snapshot;
    std::string bound_space; // survives a tracking rebase, never a capture/context reset
    struct WorkerStats {
        BigMapRegistrationStats reg{};
        double search_ms = -1;
    };
    std::shared_ptr<WorkerStats> worker_stats;
    std::future<BigMapGeometry> worker;
    bool debug_points = false;

    struct LayerLatchState {
        bool has_last = false;
        bool confirmed = false;
        bool has_unknown = false;
        bool was_static = false;
        std::string space;
        std::string mode;
        std::string layer_id;
        BigMapLayerClassification last_cls{};
        int64_t ts_ns = -1;
        void reset() {
            has_last = false;
            confirmed = false;
            has_unknown = false;
            was_static = false;
            space.clear();
            mode.clear();
            layer_id.clear();
            last_cls = {};
            ts_ns = -1;
        }
    } layer_latch;
    std::optional<BigMapRegistrationHint> recovery_hint;
    int64_t recovery_hint_ts = -1;

    void invalidate(bool new_context = true, bool tracking_loss = false) {
        ++epoch;
        e = {};
        control_base = {};
        layer_latch.reset();
        for (auto &c : overlay) c.clean = c.strong = 0;
        if (new_context)
            overlay = {};
        if (!tracking_loss) {
            first_failure = -1;
            bound_space.clear();
            recovery_hint.reset();
            recovery_hint_ts = -1;
            snapshot.reset(); // keep future: reset/pause/resize can never be bridged
        }
    }
    Pose toFrame(Pose p) const {
        return changeUnits(p, double(e.size.width) / e.masks.ui.cols, double(e.size.height) / e.masks.ui.rows);
    }
    Pose toWork(Pose p) const {
        return changeUnits(p, double(e.masks.ui.cols) / e.size.width, double(e.masks.ui.rows) / e.size.height);
    }
    void advance(const cv::Mat &gray, int64_t ts, BigMapMotionStep &step, LkPyramid now_pyr = {}) {
        const auto dt = ts - e.good_ts;
        const auto frame_step = toFrame(step.work);
        e.chain = frame_step * e.chain;
        e.path += cv::norm(shift(step.work, gray.size()));
        e.zoom += std::abs(std::log(step.work(0, 0)));
        // Integrate centre displacements and log-scale; velocity is in original frame px/s.
        const auto d = shift(frame_step, e.size);
        const cv::Vec3d delta(std::log(frame_step(0, 0)), d.x, d.y);
        const double seconds = dt * 1e-9;
        e.measurement += delta;
        if (!e.previous_dt) {
            e.filtered = e.measurement;
            e.velocity = delta / seconds;
        } else {
            const auto prior = e.filtered + seconds * e.velocity;
            const auto residual = e.measurement - prior;
            e.filtered = prior + kAlpha * residual;
            e.velocity += (kBeta / seconds) * residual;
        }
        e.previous_dt = dt;
        e.previous = step.work;
        e.record(ts, gray, std::move(now_pyr));
    }
    std::optional<Pose> prediction(int64_t dt, bool bridge = false) const {
        if (e.previous_dt <= 0)
            return {};
        if (!bridge)
            return predict(e.previous, double(dt) / e.previous_dt, e.good.size());
        // Across missed frames use the alpha-beta velocity instead of extending the last noisy
        // measurement. Ordinary adjacent frames retain the Python constant-last-step predictor.
        const double seconds = std::clamp(double(dt) / e.previous_dt, .25, 2.5) * e.previous_dt * 1e-9;
        const double scale = std::exp(e.velocity[0] * seconds);
        const Pose forecast = similarity(scale, e.velocity[1] * seconds + (1 - scale) * e.size.width * .5,
                                         e.velocity[2] * seconds + (1 - scale) * e.size.height * .5);
        return validSimilarity(forecast) ? std::optional<Pose>(toWork(forecast)) : std::nullopt;
    }
    void request(const cv::Mat &frame, cv::Mat &full_gray, const cv::Mat &gray, const LkPyramid &now_pyr,
                 const Refs &refs, int64_t ts, bool connected, BigMapMotionStats &out, bool rgba) {
        if (worker.valid() || (refs.empty() && (!pack_v2 || !pack_v2->isValid())))
            return;
        const bool slow = out.step.ok && maxTravel(out.step.work, gray.size()) <= kSlow;
        if (e.failures > 0 || e.local_failures > 0 || e.fallback_streak > 0 ||
            (e.path - e.abs_path) > kCalmPath || (e.zoom - e.abs_zoom) > kCalmZoom) {
            e.calm_abs_streak = 0;
        }
        const int64_t refresh_period = (e.calm_abs_streak >= 2) ? kCalmRefresh : kRefresh;
        const int64_t age = ts - e.request_ts;
        if (!e.urgent && e.request_ts >= 0) {
            if (!e.applied || e.failures || e.overBudget()) {
                if (age < kRetry)
                    return;
            } else if (age < refresh_period || !slow)
                return;
        }
        e.request_ts = ts;
        e.urgent = false;
        if (launch) {
            cv::Mat owned;
            if (frame.channels() == 4)
                cv::cvtColor(frame, owned, rgba ? cv::COLOR_RGBA2BGR : cv::COLOR_BGRA2BGR);
            else
                owned = frame.clone();
            worker_stats.reset();
            worker = launch(std::move(owned), refs, ts * 1e-9);
        } else {
            cv::Mat owned = !full_gray.empty() ? std::move(full_gray) : frame.clone();
            std::optional<BigMapRegistrationHint> hint;
            if (e.applied && connected && !bound_space.empty() && !e.overBudget() &&
                e.local_failures < kLocalFailuresToLost) {
                const Pose predicted = e.chain * *e.applied;
                if (validSimilarity(predicted)) {
                    const double scale = scaleOf(predicted);
                    if (std::isfinite(scale) && scale > 1e-6) {
                        const Pose inv = predicted.inv();
                        const auto center = project(inv, {e.size.width * 0.5, e.size.height * 0.5});
                        if (std::isfinite(center.x) && std::isfinite(center.y)) {
                            BigMapRegistrationHint h;
                            h.space = bound_space;
                            h.preferred_reference = e.identity.reference;
                            h.center_x = center.x;
                            h.center_y = center.y;
                            h.scale = scale;
                            hint = std::move(h);
                        }
                    }
                }
            } else if (recovery_hint && recovery_hint_ts >= 0 && ts >= recovery_hint_ts &&
                       (ts - recovery_hint_ts) <= 3000000000LL) {
                // One-shot local-first hint after LK tracking loss (e.g. floor switch on isolated island);
                // preferred_reference is intentionally empty so all floors at the pose are verified,
                // and fallback_to_global=true handles teleports/region switches on the same SIFT features.
                hint = std::move(recovery_hint);
                recovery_hint.reset();
                recovery_hint_ts = -1;
            }
            auto stats = std::make_shared<WorkerStats>();
            worker_stats = stats;
            auto pack = pack_v2;
            worker = std::async(std::launch::async, [owned = std::move(owned), refs, pack = std::move(pack), t = ts * 1e-9, stats, hint = std::move(hint)] {
#ifdef __linux__
                setpriority(PRIO_PROCESS, 0, 10); // current worker thread, best effort
#endif
                const auto start = Clock::now();
                auto geometry = (pack && pack->isValid())
                    ? pack->registerBigMap(owned, t, hint ? &*hint : nullptr, &stats->reg)
                    : registerBigMapWithConfig(
                        owned, refs, t, defaultBigMapRegistrationConfig(), &stats->reg, hint ? &*hint : nullptr
                    );
                stats->search_ms = elapsed(start);
                return geometry;
            });
        }
        if (worker.valid()) {
            snapshot = Snapshot{epoch, ts, gray, now_pyr, connected, bool(e.applied),
                                e.applied && connected ? std::optional<Pose>(e.chain * *e.applied) : std::nullopt};
            out.requested = true;
        } else {
            worker_stats.reset();
        }
    }
    double jump(const Pose &from, const Pose &to) const {
        // Evaluate at the corners currently visible, not at Kongying coordinates (0,0)..(w,h).
        return maxTravel((e.chain * to) * (e.chain * from).inv(), e.size) * 3120. / e.size.width;
    }
    bool adopt(const Pose &candidate, const BigMapGeometry &a, const Sample &sample, BigMapMotionStats &out) {
        if (!validSimilarity(candidate))
            return false;
        if (e.applied) {
            const double distance = out.jump_3120 = jump(*e.applied, candidate);
            if (distance > kLarge || std::abs(scaleOf(candidate) / scaleOf(*e.applied) - 1) > kScaleJump) {
                if (!e.suspect || sample.ts - e.suspect->ts < kIndependent ||
                    jump(e.suspect->pose, candidate) > kAgree) {
                    if (e.suspect)
                        ++e.conflicts;
                    e.suspect = Suspicion{sample.ts, candidate};
                    out.absolute = "suspect";
                    return false;
                }
            } else if (e.suspect)
                ++e.conflicts;
            e.blend_frames = distance > kSmall ? 3 : 0;
            out.absolute = e.blend_frames ? "blend_three" : "blend_small";
        } else {
            e.applied = candidate;
            out.absolute = "initial";
        }
        e.suspect.reset();
        e.target = candidate;
        e.identity = a;
        bound_space = a.space;
        recovery_hint.reset();
        recovery_hint_ts = -1;
        // Charge motion that happened AFTER this snapshot, even if SIFT took seconds.
        e.abs_ts = sample.ts;
        e.abs_path = sample.path;
        e.abs_zoom = sample.zoom;
        return true;
    }
    bool collectResult(const cv::Mat &gray, LkPyramid &now_pyr, int64_t ts, std::optional<Snapshot> &snap,
                       const BigMapGeometry &a, BigMapMotionStats &out) {
        if (!snap) { out.abs_reason = "epoch_mismatch"; return false; }
        if (a.mode != "found") { out.abs_reason = "not_found"; return false; }
        if (a.timestamp_seconds != snap->ts * 1e-9 || a.frame_width != e.size.width || a.frame_height != e.size.height) {
            out.abs_reason = "frame_mismatch"; return false;
        }
        if (ts <= snap->ts || ts - snap->ts > kRetain) { out.abs_reason = "retain_expired"; return false; }
        out.abs_reason = "invalid";
        if (a.space.empty() ||
            a.reference.empty() || a.inliers < kMin || a.matches < a.inliers ||
            !(a.support >= 0 && a.support <= 1) || !std::isfinite(a.error_px) || a.error_px < 0 ||
            a.matrix.type() != CV_64F || a.matrix.size() != cv::Size(3, 2))
            return false;
        Pose abs = Pose::eye();
        for (int i = 0; i < 2; ++i)
            for (int j = 0; j < 3; ++j)
                abs(i, j) = a.matrix.at<double>(i, j);
        if (!validSimilarity(abs))
            return false;
        if (!bound_space.empty() && bound_space != a.space) {
            invalidate(false);
            out.bridge = false;
            out.step.ok = false;
            out.step.reason = "space_change";
            out.absolute = "space_change";
            out.abs_reason = "space_change";
            return false;
        }
        auto it =
            std::find_if(e.history.begin(), e.history.end(), [&](const Sample &s) { return s.ts == snap->ts; });
        if (snap->epoch == epoch && snap->connected && it != e.history.end() && e.good_ts == ts) {
            out.abs_reason = "continuous";
            return adopt(correction(it->chain, abs), a, *it, out);
        }
        // No continuous chain. A fresh snapshot-to-current LK measurement is required;
        // never stamp the absolute result with the consumption time. Rebase only on success.
        auto bridge = track(snap->gray, gray, e.masks, prediction(ts - snap->ts, true), debug_points,
                            &snap->pyr, &now_pyr);
        if (!bridge.ok) { out.abs_reason = "bridge_failed"; return false; }
        if (snap->epoch != epoch && snap->bound) {
            if (!snap->expected) { out.abs_reason = "unbound_conflict"; return false; }
            const auto discrepancy = abs * snap->expected->inv();
            out.jump_3120 = maxTravel(discrepancy,e.size) * 3120. / e.size.width;
            if (out.jump_3120 > kLarge || std::abs(scaleOf(discrepancy)-1) > kScaleJump) {
                out.abs_reason = "snapshot_conflict";
                return false;
            }
        }
        out.abs_reason = "measured_bridge";
        if (snap->epoch == epoch && snap->connected && it != e.history.end() && e.applied) {
            // Retained history allows the normal conflict gate even after a dropout.
            const Sample s = *it;
            if (!adopt(correction(s.chain, abs), a, s, out))
                return false;
            e.chain = s.chain;
            e.path = s.path;
            e.zoom = s.zoom;
            e.history.clear();
            e.good_ts = s.ts;
            e.previous_dt = 0;
        } else if (e.applied) {
            // A disconnected refresh must not bypass the existing conflict gate. With a
            // measured current chain, compare at NOW but keep the snapshot time/budget origin.
            if (e.good_ts != ts) { out.abs_reason = "frame_mismatch"; return false; }
            const Pose candidate = correction(e.chain, toFrame(bridge.work) * abs);
            // No chain sample at the snapshot: conservatively keep all prior budget charges.
            return adopt(candidate,a,Sample{snap->ts, {}, e.abs_path,e.abs_zoom},out);
        } else {
            // The old and new chains have no measured relation. No old D may cross this boundary.
            auto size = e.size;
            invalidate(false,true);
            e.size = size;
            e.masks.prepare(gray.size());
            e.record(snap->ts, snap->gray, snap->pyr);
            adopt(abs, a, e.history.back(), out);
        }
        advance(gray, ts, bridge, now_pyr);
        e.failures = 0;
        out.step = bridge;
        out.bridge = true;
        return true;
    }
    void collect(const cv::Mat &gray, LkPyramid &now_pyr, int64_t ts, BigMapMotionStats &out) {
        if (!worker.valid() || worker.wait_for(std::chrono::seconds(0)) != std::future_status::ready)
            return;
        auto snap = std::move(snapshot);
        snapshot.reset();
        auto ws = std::move(worker_stats);
        worker_stats.reset();
        const bool local_attempted = ws && ws->reg.local_attempted;
        const bool local_succeeded = ws && ws->reg.local_succeeded;
        BigMapGeometry a;
        bool adopted = false;
        try {
            a = worker.get();
            if (ws) {
                out.abs_registration = ws->reg;
                out.abs_search_ms = ws->search_ms;
            }
            out.abs_mode = a.mode == "found" ? "found" : a.mode == "ambiguous" ? "ambiguous" :
                           a.mode == "rejected" ? "rejected" : "none";
            out.absolute = "discarded";
            adopted = collectResult(gray, now_pyr, ts, snap, a, out);
        } catch (const std::exception &) {
            out.absolute = "search_failed";
            out.abs_reason = "search_failed";
        }
        const bool calm_update = adopted &&
            std::string(out.abs_reason) == "continuous" &&
            std::string(out.absolute) == "blend_small" &&
            out.jump_3120 < kCalmJump &&
            e.local_failures == 0 && e.failures == 0 && e.fallback_streak == 0 &&
            (!ws || ws->reg.local_succeeded);
        if (calm_update) {
            e.calm_abs_streak = std::min(e.calm_abs_streak + 1, 2);
        } else if (snap && snap->epoch == epoch) {
            e.calm_abs_streak = 0;
        }
        if (local_attempted) {
            if (local_succeeded || adopted) {
                e.local_failures = 0;
            } else if (snap && snap->epoch == epoch && e.applied) {
                e.calm_abs_streak = 0;
                ++e.local_failures;
                if (e.local_failures >= kLocalFailuresToLost) {
                    out.lost = true;
                    out.lost_reason = "local_failures";
                    const auto frame_size = e.size;
                    invalidate(false, true);
                    bound_space.clear();
                    recovery_hint.reset();
                    recovery_hint_ts = -1;
                    e.size = frame_size;
                    e.masks.prepare(gray.size());
                    e.record(ts, gray, now_pyr);
                    e.urgent = true;
                }
            }
        }
    }
    BigMapSessionResult update(const cv::Mat &frame, const Refs &refs, int64_t ts, uint64_t gen,
                               BigMapMotionStats &out, bool rgba) {
        BigMapSessionResult r;
        if (gen < generation) {
            out.step.reason = "old_generation";
            return r;
        }
        if (gen != generation) {
            invalidate();
            generation = gen;
            last_ts = -1;
        }
        if (ts < 0 || ts <= last_ts) {
            out.step.reason = "invalid_timestamp";
            return r;
        }
        const int64_t interval = last_ts < 0 ? 0 : ts - last_ts;
        last_ts = ts;
        if (frame.empty() || frame.cols <= frame.rows || frame.depth() != CV_8U ||
            (frame.channels() != 1 && frame.channels() != 3 && frame.channels() != 4)) {
            invalidate(false);
            out.step.reason = "invalid_frame";
            return r;
        }
        if (!e.size.empty() && frame.size() != e.size)
            invalidate();
        e.size = frame.size();
        cv::Mat full_gray;
        auto gray = gray360(frame, rgba, full_gray);
        e.masks.prepare(gray.size());
        // An LK bridge is measured against last_good (or a snapshot), not the preceding
        // capture. Never apply that transform to the intervening frame for ROI evidence.
        cv::Mat previous_gray;
        LkPyramid now_pyr;
        if (e.good.empty())
            e.record(ts, gray);
        else {
            const int64_t gap = ts - e.good_ts;
            if (gap <= kBridge)
                out.step = track(e.good, gray, e.masks, prediction(gap, e.failures > 0), debug_points,
                                 &e.good_pyr, &now_pyr);
            else
                out.step.reason = "bridge_expired";
            if (out.step.ok) {
                out.bridge = e.failures > 0;
                e.failures = 0;
                if (!out.bridge)
                    previous_gray = e.good;
                advance(gray, ts, out.step, now_pyr);
                e.fallback_streak = out.step.fallback_ok ? e.fallback_streak + 1 : 0;
                if (e.fallback_streak > 0 || (e.path - e.abs_path) > kCalmPath || (e.zoom - e.abs_zoom) > kCalmZoom)
                    e.calm_abs_streak = 0;
                if (e.fallback_streak == 3) e.urgent = true;
                if (!validSimilarity(e.chain)) {
                    invalidate(false);
                    out.step.ok = false;
                    out.step.reason = "invalid_chain";
                    return r;
                }
            } else {
                if (first_failure < 0) first_failure = ts;
                e.fallback_streak = 0;
                e.calm_abs_streak = 0;
                ++e.failures;
                if (gap > kBridge || e.failures >= kFailures) {
                    out.lost = true;
                    out.lost_reason = gap > kBridge ? "bridge_expired" : "failures";
                    if (e.applied && !bound_space.empty() && e.local_failures == 0) {
                        const Pose predicted = e.chain * *e.applied;
                        if (validSimilarity(predicted)) {
                            const double sc = scaleOf(predicted);
                            if (std::isfinite(sc) && sc > 1e-6) {
                                const Pose inv = predicted.inv();
                                const auto center = project(inv, {e.size.width * 0.5, e.size.height * 0.5});
                                if (std::isfinite(center.x) && std::isfinite(center.y)) {
                                    BigMapRegistrationHint h;
                                    h.space = bound_space;
                                    h.center_x = center.x;
                                    h.center_y = center.y;
                                    h.scale = sc;
                                    h.fallback_to_global = true;
                                    recovery_hint = std::move(h);
                                    recovery_hint_ts = ts;
                                }
                            }
                        }
                    }
                    invalidate(false,true); // only an internal tracking rebase retains the outstanding snapshot
                    e.size = frame.size();
                    e.masks.prepare(gray.size());
                    e.record(ts, gray, now_pyr);
                    e.urgent = true;
                }
            }
        }
        const auto before = epoch;
        collect(gray, now_pyr, ts, out);
        if (before != epoch && !out.bridge && !out.lost)
            return r;
        const bool adjacent = !out.lost && !previous_gray.empty() && out.step.ok && !out.bridge;
        const bool moving = adjacent && controlMoving(out.step.work, gray.size());
        for (size_t i = 0; i < kControls.size(); ++i) {
            auto &base = control_base[i];
            if (!adjacent || moving) base = {};
            if (adjacent) {
                base.to_now = out.step.work * base.to_now;
                if (!base.gray.empty() && controlMoving(base.to_now, gray.size())) {
                    base = {};
                    overlay[i].strong = overlay[i].clean = 0;
                    base.to_now = out.step.work;
                }
                out.controls[i] = observeControl(kControls[i], base.gray.empty() ? previous_gray : base.gray,
                    gray, e.masks.control_source, base.to_now.inv(), moving);
            }
            const bool was_hidden = overlay[i].hidden;
            overlay[i].observe(out.controls[i], moving);
            if (!was_hidden && overlay[i].strong && base.gray.empty()) base.gray = previous_gray;
            if (base.gray.empty() || (!overlay[i].strong && !overlay[i].hidden)) base = {};
        }
        out.overlay_hidden = overlay[0].hidden || overlay[1].hidden;
        if (out.overlay_hidden && e.size.width >= 2 && e.size.height >= 1) {
            const int by_width = static_cast<int>(std::floor(2020.0 * (e.size.width / 3120.0)));
            const int by_height = static_cast<int>(std::floor(e.size.width - 960.0 * (e.size.height / 1440.0)));
            out.clip_right_px = std::clamp(std::min(by_width, by_height), 1, e.size.width - 1);
        } else {
            out.clip_right_px = 0;
        }
        if (e.target && e.applied && *e.applied != *e.target) {
            const double f = e.blend_frames ? 1. / e.blend_frames-- : -std::expm1(-interval * 1e-9 / kTau);
            e.applied = interpolate(*e.applied, *e.target, f);
        }
        if (e.overBudget() && !e.budget_was_exceeded)
            e.urgent = true;
        e.budget_was_exceeded = e.overBudget();
        request(frame, full_gray, gray, now_pyr, refs, ts, e.good_ts == ts, out, rgba);
        out.chain = e.chain;
        out.path_since_abs = e.path - e.abs_path;
        out.zoom_since_abs = e.zoom - e.abs_zoom;
        out.abs_age_s = e.abs_ts < 0 ? -1 : (ts - e.abs_ts) * 1e-9;
        out.abs_conflicts = e.conflicts;
        // Right panel sits inside bigMapGeometryMask's excluded strip, so LK/SIFT tracking
        // stays valid while the panel is open; UI clips drawing at out.clip_right_px.
        if (!out.step.ok || !e.applied || e.overBudget()) {
            layer_latch.reset();
            return r;
        }
        const Pose current = e.chain * *e.applied;
        if (!validSimilarity(current)) {
            layer_latch.reset();
            return r;
        }
        r.geometry = e.identity;
        r.geometry.matrix = cv::Mat(current).rowRange(0, 2).clone();
        r.geometry.timestamp_seconds = ts * 1e-9;
        r.geometry.matches = out.step.matches;
        r.geometry.inliers = out.step.inliers;
        r.geometry.error_px = out.step.error_px * e.size.height / gray.rows;
        r.phase = "tracking";
        r.follow.working_size = gray.size();
        r.follow.debug_points = out.step.debug_points;
        r.measured_motion = true;
        out.velocity = e.velocity;
        if (first_failure >= 0) {
            out.recovery_ms = (ts - first_failure) * 1e-6;
            first_failure = -1;
        }
        if (pack_v2 && pack_v2->isValid()) {
            const bool is_static = (out.step.reason != nullptr &&
                                    std::string_view(out.step.reason) == "static_pixels");
            const bool changed_from_static = layer_latch.was_static && !is_static;
            const int64_t age_ns = (ts > layer_latch.ts_ns && layer_latch.ts_ns >= 0) ? (ts - layer_latch.ts_ns) : -1;
            const int64_t confirmed_ttl_ns = is_static ? 500000000LL : 150000000LL;
            const bool can_reuse_confirmed = !changed_from_static &&
                layer_latch.confirmed &&
                layer_latch.space == r.geometry.space &&
                age_ns >= 0 && age_ns < confirmed_ttl_ns;
            const bool can_reuse_unknown = is_static &&
                layer_latch.has_unknown &&
                layer_latch.space == r.geometry.space &&
                age_ns >= 0 && age_ns < 500000000LL;
            if (can_reuse_confirmed) {
                out.content_layer = layer_latch.last_cls;
                out.content_layer_confirmed = true;
                layer_latch.was_static = is_static;
            } else if (can_reuse_unknown) {
                out.content_layer = layer_latch.last_cls;
                out.content_layer_confirmed = false;
                layer_latch.was_static = true;
            } else {
                const auto t_lc0 = Clock::now();
                auto cls = pack_v2->classifyBigMapLayer(gray, e.size, r.geometry, out.clip_right_px);
                out.layer_classify_ms = std::chrono::duration<double, std::milli>(Clock::now() - t_lc0).count();
                if (cls.mode == "surface" || (cls.mode == "layer" && !cls.layer_id.empty())) {
                    const bool confirmed = layer_latch.has_last &&
                        layer_latch.space == r.geometry.space &&
                        layer_latch.mode == cls.mode &&
                        layer_latch.layer_id == cls.layer_id &&
                        ts > layer_latch.ts_ns &&
                        (ts - layer_latch.ts_ns) <= 2000000000LL;
                    layer_latch.has_last = true;
                    layer_latch.confirmed = confirmed;
                    layer_latch.has_unknown = false;
                    layer_latch.was_static = is_static;
                    layer_latch.space = r.geometry.space;
                    layer_latch.mode = cls.mode;
                    layer_latch.layer_id = cls.layer_id;
                    layer_latch.last_cls = cls;
                    layer_latch.ts_ns = ts;
                    out.content_layer = std::move(cls);
                    out.content_layer_confirmed = confirmed;
                } else {
                    layer_latch.reset();
                    layer_latch.has_unknown = true;
                    layer_latch.was_static = is_static;
                    layer_latch.space = r.geometry.space;
                    layer_latch.last_cls = cls;
                    layer_latch.ts_ns = ts;
                    out.content_layer = std::move(cls);
                    out.content_layer_confirmed = false;
                }
            }
        }
        return r;
    }
};

BigMapMotionSession::BigMapMotionSession(Launch launch) : state_(std::make_unique<State>()) {
    state_->launch = std::move(launch);
}
BigMapMotionSession::~BigMapMotionSession() = default;
void BigMapMotionSession::reset() {
    state_->invalidate();
}
void BigMapMotionSession::setPackV2(std::shared_ptr<const PackV2> pack) {
    state_->pack_v2 = std::move(pack);
    state_->invalidate();
}
BigMapSessionResult BigMapMotionSession::update(const cv::Mat &frame, const Refs &refs, int64_t timestamp_ns,
                                                uint64_t generation, BigMapMotionStats *stats,
                                                bool debug_points, bool rgba) {
    BigMapMotionStats out;
    state_->debug_points = debug_points;
    auto r = state_->update(frame, refs, timestamp_ns, generation, out, rgba);
    out.epoch = state_->epoch;
    if (stats)
        *stats = out;
    return r;
}
} // namespace luxin
