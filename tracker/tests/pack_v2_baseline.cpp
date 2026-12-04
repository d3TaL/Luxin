#include "bigmap_replay_io.hpp"
#include "luxin/pack_v2.hpp"

#include <opencv2/core.hpp>
#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>

#include <cmath>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <locale>
#include <sstream>
#include <string>
#include <vector>

namespace fs = std::filesystem;

namespace {

constexpr uint64_t kDeterministicRngSeed = 0xffffffffULL;

std::string fmtDouble(double v) {
    if (v == 0.0) v = 0.0; // normalize -0.0
    std::ostringstream os;
    os.imbue(std::locale::classic());
    os << std::setprecision(17) << v;
    return os.str();
}

std::vector<std::string> splitTabs(const std::string& line) {
    std::vector<std::string> cols;
    size_t start = 0;
    while (true) {
        const size_t tab = line.find('\t', start);
        if (tab == std::string::npos) {
            cols.push_back(line.substr(start));
            break;
        }
        cols.push_back(line.substr(start, tab - start));
        start = tab + 1;
    }
    return cols;
}

std::string joinTabs(const std::vector<std::string>& cols) {
    std::ostringstream os;
    for (size_t i = 0; i < cols.size(); ++i) {
        if (i > 0) os << '\t';
        os << cols[i];
    }
    return os.str();
}

bool validMinimapCrop(const luxin::MinimapSpec& spec, int width, int height) {
    if (width <= 0 || height <= 0 ||
        !std::isfinite(spec.center_x) || !std::isfinite(spec.center_y) ||
        !std::isfinite(spec.radius) || spec.radius <= 0.0 ||
        spec.radius < 6.0 * height / 1440.0 ||
        spec.radius > (std::min(width, height) / 2.0)) {
        return false;
    }
    const double pad = std::floor(spec.radius) + 4.0;
    const double cx = std::round(spec.center_x);
    const double cy = std::round(spec.center_y);
    return cx >= pad && cy >= pad && cx + pad <= width && cy + pad <= height;
}

bool buildHint(const luxin::BigMapGeometry& g, int frame_w, int frame_h,
               double drift_px, double scale_mul, luxin::BigMapRegistrationHint& out) {
    if (g.mode != "found" || g.space.empty() || g.matrix.empty() ||
        g.matrix.rows != 2 || g.matrix.cols != 3 || g.matrix.type() != CV_64F ||
        !cv::checkRange(g.matrix)) {
        return false;
    }
    const double scale = std::hypot(g.matrix.at<double>(0, 0), g.matrix.at<double>(1, 0));
    if (!std::isfinite(scale) || scale <= 1e-6) return false;
    cv::Mat inv;
    cv::invertAffineTransform(g.matrix, inv);
    if (inv.empty() || !cv::checkRange(inv)) return false;
    const double px = frame_w * 0.5 + drift_px;
    const double py = frame_h * 0.5 + drift_px;
    const double cx = inv.at<double>(0, 0) * px + inv.at<double>(0, 1) * py + inv.at<double>(0, 2);
    const double cy = inv.at<double>(1, 0) * px + inv.at<double>(1, 1) * py + inv.at<double>(1, 2);
    if (!std::isfinite(cx) || !std::isfinite(cy)) return false;
    out = luxin::BigMapRegistrationHint{};
    out.space = g.space;
    out.center_x = cx;
    out.center_y = cy;
    out.scale = scale * scale_mul;
    out.fallback_to_global = false;
    return true;
}

std::vector<std::string> bigMapRow(size_t frame_idx, const std::string& kind, const luxin::BigMapGeometry& g) {
    double m[6] = {0.0, 0.0, 0.0, 0.0, 0.0, 0.0};
    if (!g.matrix.empty() && g.matrix.rows == 2 && g.matrix.cols == 3 && g.matrix.type() == CV_64F) {
        for (int i = 0; i < 6; ++i) {
            m[i] = g.matrix.at<double>(i / 3, i % 3);
        }
    }
    return {
        std::to_string(frame_idx),
        kind,
        g.mode,
        g.space,
        g.reference,
        std::to_string(g.inliers),
        std::to_string(g.matches),
        fmtDouble(g.error_px),
        fmtDouble(g.support),
        fmtDouble(m[0]),
        fmtDouble(m[1]),
        fmtDouble(m[2]),
        fmtDouble(m[3]),
        fmtDouble(m[4]),
        fmtDouble(m[5]),
    };
}

std::vector<std::string> skippedBigMapRow(size_t frame_idx, const std::string& kind) {
    luxin::BigMapGeometry g;
    g.mode = "skipped";
    return bigMapRow(frame_idx, kind, g);
}

std::vector<std::string> minimapRow(size_t frame_idx, const std::string& kind, const luxin::TrackingStepResult& r) {
    return {
        std::to_string(frame_idx),
        kind,
        r.position_mode,
        r.search_mode,
        r.has_position ? "1" : "0",
        r.has_position ? r.position.space : "",
        fmtDouble(r.has_position ? r.position.x : 0.0),
        fmtDouble(r.has_position ? r.position.y : 0.0),
        fmtDouble(r.has_position ? r.position.scale : 0.0),
        fmtDouble(r.has_position ? r.position.rotation : 0.0),
        std::to_string(r.has_position ? r.position.inliers : 0),
        fmtDouble(r.has_position ? r.position.error_px : 0.0),
        fmtDouble(r.has_position ? r.position.support : 0.0),
        r.layer.mode,
        r.layer.layer,
        fmtDouble(r.layer.error),
        fmtDouble(r.layer.margin),
    };
}

std::vector<std::string> skippedMinimapRow(size_t frame_idx, const std::string& kind) {
    luxin::TrackingStepResult r;
    r.position_mode = "skipped";
    r.search_mode = "skipped";
    r.layer.mode = "skipped";
    r.layer.error = 0.0;
    r.layer.margin = 0.0;
    return minimapRow(frame_idx, kind, r);
}

bool isBigMapKind(const std::string& kind) {
    return kind == "bigmap_global" || kind == "bigmap_local" || kind == "bigmap_local_drift";
}

bool isMinimapKind(const std::string& kind) {
    return kind == "minimap_global_1" || kind == "minimap_global_2" || kind == "minimap_local";
}

void printUsage(std::ostream& out) {
    out << "Usage: pack_v2_baseline --pack <dir> [--index <index_v2.bin>] "
           "(--frames <img...> | --timeline <tsv>) "
           "(--write <golden.tsv> | --compare <golden.tsv>) [--tol <eps>]\n";
}

} // namespace

int main(int argc, char** argv) {
    try {
        std::string pack_dir;
        std::string index_file = "index_v2.bin";
        std::string timeline_path;
        std::vector<std::string> frame_paths;
        std::string write_path;
        std::string compare_path;
        double tol = 0.0;

        for (int i = 1; i < argc; ++i) {
            const std::string arg = argv[i];
            auto nextArg = [&](const std::string& flag) -> std::string {
                if (i + 1 >= argc) throw std::invalid_argument("Missing value for " + flag);
                return argv[++i];
            };
            if (arg == "--pack") {
                pack_dir = nextArg(arg);
            } else if (arg == "--index") {
                index_file = nextArg(arg);
            } else if (arg == "--timeline") {
                timeline_path = nextArg(arg);
            } else if (arg == "--frames") {
                int added = 0;
                while (i + 1 < argc) {
                    const std::string cand = argv[i + 1];
                    if (cand.rfind("--", 0) == 0) break;
                    frame_paths.push_back(cand);
                    ++i;
                    ++added;
                }
                if (added == 0) throw std::invalid_argument("Missing image paths after --frames");
            } else if (arg == "--write") {
                write_path = nextArg(arg);
            } else if (arg == "--compare") {
                compare_path = nextArg(arg);
            } else if (arg == "--tol") {
                tol = luxin::replay::number(nextArg(arg));
                if (tol < 0.0) throw std::invalid_argument("--tol must be nonnegative");
            } else if (arg == "--help" || arg == "-h") {
                printUsage(std::cout);
                return 0;
            } else {
                throw std::invalid_argument("Unknown argument: " + arg);
            }
        }

        if (pack_dir.empty()) throw std::invalid_argument("Missing --pack <dir>");
        if (timeline_path.empty() == frame_paths.empty()) {
            throw std::invalid_argument("Specify exactly one of --frames or --timeline");
        }
        if (write_path.empty() == compare_path.empty()) {
            throw std::invalid_argument("Specify exactly one of --write or --compare");
        }

        std::vector<luxin::replay::FrameInput> inputs;
        if (!timeline_path.empty()) {
            const fs::path tp(timeline_path);
            std::ifstream ifs(tp);
            if (!ifs) throw std::runtime_error("Cannot open timeline: " + timeline_path);
            inputs = luxin::replay::timeline(ifs, tp.parent_path());
        } else {
            inputs.reserve(frame_paths.size());
            for (size_t i = 0; i < frame_paths.size(); ++i) {
                inputs.push_back({static_cast<double>(i), fs::path(frame_paths[i])});
            }
        }

        cv::setNumThreads(1);
        auto pack = luxin::PackV2::open(pack_dir, index_file);
        if (!pack || !pack->isValid()) {
            throw std::runtime_error("Failed to open PackV2 in: " + pack_dir);
        }

        std::vector<std::vector<std::string>> rows;
        rows.reserve(inputs.size() * 6);

        for (size_t fi = 0; fi < inputs.size(); ++fi) {
            const cv::Mat bgr = cv::imread(inputs[fi].path.string(), cv::IMREAD_COLOR);
            if (bgr.empty()) {
                throw std::runtime_error("Failed to read frame image: " + inputs[fi].path.string());
            }

            // 1. BigMap global
            cv::theRNG().state = kDeterministicRngSeed;
            const auto g_res = pack->registerBigMap(bgr, inputs[fi].timestamp, nullptr, nullptr);
            rows.push_back(bigMapRow(fi, "bigmap_global", g_res));

            // 2. BigMap local (exact & drifted +80 px, x1.1) when global found
            luxin::BigMapRegistrationHint hint_exact;
            if (buildHint(g_res, bgr.cols, bgr.rows, 0.0, 1.0, hint_exact)) {
                cv::theRNG().state = kDeterministicRngSeed;
                const auto l_res = pack->registerBigMap(bgr, inputs[fi].timestamp, &hint_exact, nullptr);
                rows.push_back(bigMapRow(fi, "bigmap_local", l_res));

                luxin::BigMapRegistrationHint hint_drift;
                if (buildHint(g_res, bgr.cols, bgr.rows, 80.0, 1.1, hint_drift)) {
                    cv::theRNG().state = kDeterministicRngSeed;
                    const auto d_res = pack->registerBigMap(bgr, inputs[fi].timestamp, &hint_drift, nullptr);
                    rows.push_back(bigMapRow(fi, "bigmap_local_drift", d_res));
                } else {
                    rows.push_back(skippedBigMapRow(fi, "bigmap_local_drift"));
                }
            } else {
                rows.push_back(skippedBigMapRow(fi, "bigmap_local"));
                rows.push_back(skippedBigMapRow(fi, "bigmap_local_drift"));
            }

            // 3. Minimap global acquisition + subsequent local step
            const auto spec = luxin::MinimapSpec::forFrameHeight(bgr.rows);
            if (validMinimapCrop(spec, bgr.cols, bgr.rows)) {
                const double mm_unit = 0.75 * bgr.rows / 1440.0;
                const auto mm_crop = luxin::MinimapCrop::fromBgrFrame(bgr, spec);
                luxin::MinimapTrackerV2 mm_tracker(pack, mm_unit);

                cv::theRNG().state = kDeterministicRngSeed;
                const auto s1 = mm_tracker.update(mm_crop, 0.0);
                rows.push_back(minimapRow(fi, "minimap_global_1", s1));

                if (s1.position_mode == "pending") {
                    cv::theRNG().state = kDeterministicRngSeed;
                    const auto s2 = mm_tracker.update(mm_crop, 0.5);
                    rows.push_back(minimapRow(fi, "minimap_global_2", s2));

                    if (s2.has_position) {
                        cv::theRNG().state = kDeterministicRngSeed;
                        const auto s3 = mm_tracker.update(mm_crop, 1.0);
                        rows.push_back(minimapRow(fi, "minimap_local", s3));
                    } else {
                        rows.push_back(skippedMinimapRow(fi, "minimap_local"));
                    }
                } else {
                    rows.push_back(skippedMinimapRow(fi, "minimap_global_2"));
                    rows.push_back(skippedMinimapRow(fi, "minimap_local"));
                }
            } else {
                rows.push_back(skippedMinimapRow(fi, "minimap_global_1"));
                rows.push_back(skippedMinimapRow(fi, "minimap_global_2"));
                rows.push_back(skippedMinimapRow(fi, "minimap_local"));
            }
        }

        if (!write_path.empty()) {
            std::ofstream ofs(write_path, std::ios::binary | std::ios::trunc);
            if (!ofs) throw std::runtime_error("Cannot open output file: " + write_path);
            ofs << "# luxin_pack_v2_baseline v1\n";
            ofs << "# bigmap: frame_idx\tkind\tmode\tspace\treference\tinliers\tmatches\terror_px\tsupport\tm00\tm01\tm02\tm10\tm11\tm12\n";
            ofs << "# minimap: frame_idx\tkind\tposition_mode\tsearch_mode\thas_position\tspace\tx\ty\tscale\trotation\tinliers\terror_px\tsupport\tlayer_mode\tlayer_layer\tlayer_error\tlayer_margin\n";
            for (const auto& r : rows) {
                ofs << joinTabs(r) << '\n';
            }
            if (!ofs) throw std::runtime_error("Write failed: " + write_path);
            std::cout << "Wrote " << rows.size() << " baseline rows for " << inputs.size()
                      << " frames to " << write_path << "\n";
            return 0;
        }

        // Compare mode
        std::ifstream ifs(compare_path);
        if (!ifs) throw std::runtime_error("Cannot open golden baseline: " + compare_path);
        std::vector<std::vector<std::string>> expected;
        std::string line;
        while (std::getline(ifs, line)) {
            if (!line.empty() && line.back() == '\r') line.pop_back();
            if (line.empty() || line.front() == '#') continue;
            expected.push_back(splitTabs(line));
        }

        static const char* kBigMapFields[15] = {
            "frame_idx", "kind", "mode", "space", "reference",
            "inliers", "matches", "error_px", "support",
            "m00", "m01", "m02", "m10", "m11", "m12"
        };
        static const bool kBigMapIsFloat[15] = {
            false, false, false, false, false,
            false, false, true, true,
            true, true, true, true, true, true
        };
        static const char* kMinimapFields[17] = {
            "frame_idx", "kind", "position_mode", "search_mode", "has_position",
            "space", "x", "y", "scale", "rotation",
            "inliers", "error_px", "support",
            "layer.mode", "layer.layer", "layer.error", "layer.margin"
        };
        static const bool kMinimapIsFloat[17] = {
            false, false, false, false, false,
            false, true, true, true, true,
            false, true, true,
            false, false, true, true
        };

        size_t mismatches = 0;
        if (expected.size() != rows.size()) {
            std::cerr << "MISMATCH row_count expected=" << expected.size()
                      << " actual=" << rows.size() << "\n";
            ++mismatches;
        }
        const size_t n = std::min(expected.size(), rows.size());
        for (size_t ri = 0; ri < n; ++ri) {
            const auto& exp = expected[ri];
            const auto& act = rows[ri];
            if (exp.size() != act.size()) {
                std::cerr << "MISMATCH row=" << ri << " col_count expected=" << exp.size()
                          << " actual=" << act.size() << "\n";
                ++mismatches;
                continue;
            }
            const std::string kind = act.size() > 1 ? act[1] : "";
            const char* const* names = nullptr;
            const bool* is_float = nullptr;
            if (isBigMapKind(kind) && act.size() == 15) {
                names = kBigMapFields;
                is_float = kBigMapIsFloat;
            } else if (isMinimapKind(kind) && act.size() == 17) {
                names = kMinimapFields;
                is_float = kMinimapIsFloat;
            }
            for (size_t ci = 0; ci < act.size(); ++ci) {
                if (exp[ci] == act[ci]) continue;
                bool equal = false;
                double diff = 0.0;
                if (is_float && is_float[ci] && tol > 0.0) {
                    try {
                        const double ev = luxin::replay::number(exp[ci]);
                        const double av = luxin::replay::number(act[ci]);
                        diff = std::abs(av - ev);
                        equal = (diff <= tol);
                    } catch (...) {
                        equal = false;
                    }
                }
                if (!equal) {
                    const std::string fname = names ? names[ci] : ("col" + std::to_string(ci));
                    std::cerr << std::setprecision(17)
                              << "MISMATCH row=" << ri
                              << " frame=" << (act.empty() ? "?" : act[0])
                              << " kind=" << kind
                              << " field=" << fname
                              << " expected=" << exp[ci]
                              << " actual=" << act[ci];
                    if (is_float && is_float[ci]) {
                        try {
                            const double ev = luxin::replay::number(exp[ci]);
                            const double av = luxin::replay::number(act[ci]);
                            std::cerr << " diff=" << std::abs(av - ev);
                        } catch (...) {}
                    }
                    std::cerr << "\n";
                    ++mismatches;
                }
            }
        }

        if (mismatches > 0) {
            std::cerr << "FAILED: " << mismatches << " mismatch(es) (tol=" << fmtDouble(tol) << ")\n";
            return 1;
        }
        std::cout << "OK: matched " << rows.size() << " rows across " << inputs.size()
                  << " frames (tol=" << fmtDouble(tol) << ")\n";
        return 0;
    } catch (const std::exception& e) {
        std::cerr << "Error: " << e.what() << "\n";
        return 2;
    }
}
