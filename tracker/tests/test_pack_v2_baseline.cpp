#include "luxin/pack_v2.hpp"

#include <opencv2/core.hpp>
#include <opencv2/features2d.hpp>
#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <random>
#include <sstream>
#include <string>
#include <set>
#include <vector>

#ifdef __unix__
#include <sys/wait.h>
#include <unistd.h>
#endif

namespace fs = std::filesystem;

#define REQUIRE(cond)                                                                         \
    do {                                                                                      \
        if (!(cond)) {                                                                        \
            std::cerr << "REQUIRE failed at " << __FILE__ << ":" << __LINE__ << ": " #cond    \
                      << "\n";                                                                \
            return 1;                                                                         \
        }                                                                                     \
    } while (0)

namespace {

cv::Mat syntheticReference() {
    cv::Mat img(1200, 1200, CV_8UC1, cv::Scalar(120));
    cv::RNG rng(42);
    for (int i = 0; i < 600; ++i) {
        const cv::Point c(rng.uniform(40, 1160), rng.uniform(40, 1160));
        const int r = rng.uniform(6, 28);
        const int v = rng.uniform(20, 240);
        if (i % 3 == 0) {
            cv::circle(img, c, r, cv::Scalar(v), -1, cv::LINE_AA);
        } else if (i % 3 == 1) {
            cv::rectangle(img, cv::Rect(c.x - r, c.y - r / 2, r * 2, r), cv::Scalar(v), -1);
        } else {
            cv::line(img, c, cv::Point(c.x + rng.uniform(-35, 35), c.y + rng.uniform(-35, 35)),
                     cv::Scalar(v), rng.uniform(2, 5), cv::LINE_AA);
        }
    }
    return img;
}

bool writeSyntheticPackV2(const fs::path& pack_dir, const cv::Mat& reference) {
    fs::create_directories(pack_dir);
    cv::Mat mask(reference.size(), CV_8UC1, cv::Scalar(255));

    auto sift = cv::SIFT::create(0, 3, 0.02);
    std::vector<cv::KeyPoint> raw_kps;
    sift->detect(reference, raw_kps, mask);
    auto ukps = luxin::dedupeUprightKeypoints(raw_kps);
    cv::Mat bm_desc128;
    sift->compute(reference, ukps, bm_desc128);
    luxin::convertToRootSift(bm_desc128);

    std::vector<cv::KeyPoint> mm_kps;
    cv::Mat mm_desc128;
    sift->detectAndCompute(reference, mask, mm_kps, mm_desc128);
    if (ukps.size() < 100 || mm_kps.size() < 100) return false;

    const uint32_t n_bm = static_cast<uint32_t>(ukps.size());
    const uint32_t n_mm = static_cast<uint32_t>(mm_kps.size());
    std::vector<float> pca_mean(128, 0.0f);
    std::vector<float> pca_comp(64 * 128, 0.0f);
    for (int i = 0; i < 64; ++i) pca_comp[i * 128 + i] = 1.0f;

    const float q_scale = 127.0f;
    std::vector<float> bm_pca(n_bm * 64);
    std::vector<int8_t> bm_i8(n_bm * 64);
    std::vector<float> ivf_pts(n_bm * 3);
    std::vector<float> chk_bm_pts(n_bm * 2);
    std::vector<uint16_t> bm_layers(n_bm, 0);
    for (uint32_t i = 0; i < n_bm; ++i) {
        const float* src = bm_desc128.ptr<float>(static_cast<int>(i));
        float n2 = 0.0f;
        for (int c = 0; c < 64; ++c) n2 += src[c] * src[c];
        const float inv = 1.0f / std::max(std::sqrt(n2), 1e-12f);
        for (int c = 0; c < 64; ++c) {
            const float v = src[c] * inv;
            bm_pca[i * 64 + c] = v;
            bm_i8[i * 64 + c] = static_cast<int8_t>(std::clamp(static_cast<int>(std::lround(v * q_scale)), -127, 127));
        }
        ivf_pts[i * 3] = ukps[i].pt.x;
        ivf_pts[i * 3 + 1] = ukps[i].pt.y;
        ivf_pts[i * 3 + 2] = ukps[i].size;
        chk_bm_pts[i * 2] = ukps[i].pt.x;
        chk_bm_pts[i * 2 + 1] = ukps[i].pt.y;
    }

    std::vector<float> chk_mm_pts(n_mm * 2);
    std::vector<uint16_t> mm_layers(n_mm, 0);
    std::vector<uint8_t> mm_u8(n_mm * 128);
    for (uint32_t i = 0; i < n_mm; ++i) {
        chk_mm_pts[i * 2] = mm_kps[i].pt.x;
        chk_mm_pts[i * 2 + 1] = mm_kps[i].pt.y;
        const float* src = mm_desc128.ptr<float>(static_cast<int>(i));
        for (int c = 0; c < 128; ++c) {
            mm_u8[i * 128 + c] = cv::saturate_cast<uchar>(std::lround(src[c]));
        }
    }

    auto pad64 = [](std::vector<uint8_t>& buf) {
        while ((buf.size() & 63u) != 0) buf.push_back(0);
    };
    auto appendBytes = [&](std::vector<uint8_t>& buf, const void* ptr, size_t n) -> uint64_t {
        pad64(buf);
        const uint64_t off = buf.size();
        const auto* p = static_cast<const uint8_t*>(ptr);
        buf.insert(buf.end(), p, p + n);
        return off;
    };

    std::vector<uint8_t> cbuf(sizeof(luxin::ChunkV2Header), 0);
    luxin::ChunkV2Header ch {};
    std::memcpy(ch.magic, "LXNV2CHK", 8);
    ch.version = luxin::kPackV2BinaryVersion;
    ch.chunk_id = 0;
    ch.cell_x = 0;
    ch.cell_y = -1;
    ch.pca_dim = 64;
    ch.num_bm_features = n_bm;
    ch.num_mm_features = n_mm;
    ch.min_x = 1000.0;
    ch.min_y = -400.0;
    ch.max_x = 1000.0 + reference.cols * 2.0;
    ch.max_y = -400.0 + reference.rows * 2.0;
    ch.bm_pts_off = appendBytes(cbuf, chk_bm_pts.data(), chk_bm_pts.size() * sizeof(float));
    ch.bm_layers_off = appendBytes(cbuf, bm_layers.data(), bm_layers.size() * sizeof(uint16_t));
    ch.bm_desc_off = appendBytes(cbuf, bm_i8.data(), bm_i8.size());
    ch.mm_pts_off = appendBytes(cbuf, chk_mm_pts.data(), chk_mm_pts.size() * sizeof(float));
    ch.mm_layers_off = appendBytes(cbuf, mm_layers.data(), mm_layers.size() * sizeof(uint16_t));
    ch.mm_desc_off = appendBytes(cbuf, mm_u8.data(), mm_u8.size());
    pad64(cbuf);
    ch.total_file_size = cbuf.size();
    std::memcpy(cbuf.data(), &ch, sizeof(ch));
    {
        std::ofstream out(pack_dir / "chunk_0000.bin", std::ios::binary);
        out.write(reinterpret_cast<const char*>(cbuf.data()), static_cast<std::streamsize>(cbuf.size()));
        if (!out) return false;
    }

    std::string strings(1, '\0');
    auto addStr = [&](const std::string& s) -> uint32_t {
        const uint32_t off = static_cast<uint32_t>(strings.size());
        strings.append(s);
        strings.push_back('\0');
        return off;
    };
    cv::Mat t_gray, t_mask;
    cv::resize(reference, t_gray, cv::Size(256, 256), 0, 0, cv::INTER_AREA);
    cv::resize(mask, t_mask, cv::Size(256, 256), 0, 0, cv::INTER_NEAREST);
    std::vector<uint8_t> thumbs;
    const uint64_t g_off = 0;
    thumbs.insert(thumbs.end(), t_gray.data, t_gray.data + 256 * 256);
    const uint64_t a_off = thumbs.size();
    thumbs.insert(thumbs.end(), t_mask.data, t_mask.data + 256 * 256);
    const uint64_t c_off = thumbs.size();
    thumbs.insert(thumbs.end(), t_mask.data, t_mask.data + 256 * 256);

    luxin::LayerRecordV2 lr {};
    lr.id_str_off = addStr("surface");
    lr.name_str_off = addStr("ref");
    lr.space_str_off = addStr("space");
    lr.units_per_px = 2.0;
    lr.origin_x = 1000.0;
    lr.origin_y = -400.0;
    lr.width = static_cast<uint32_t>(reference.cols);
    lr.height = static_cast<uint32_t>(reference.rows);
    lr.thumb_w = 256;
    lr.thumb_h = 256;
    lr.thumb_gray_off = g_off;
    lr.thumb_active_off = a_off;
    lr.thumb_context_off = c_off;
    lr.num_bm_features = n_bm;
    lr.num_mm_features = n_mm;
    lr.layer_flags = luxin::kPackV2LayerFlagBigMap | luxin::kPackV2LayerFlagMinimap;

    luxin::ChunkDirRecordV2 cr {};
    cr.chunk_id = 0;
    cr.filename_str_off = addStr("chunk_0000.bin");
    cr.space_str_off = lr.space_str_off;
    cr.cell_x = 0;
    cr.cell_y = -1;
    cr.num_bm_features = n_bm;
    cr.num_mm_features = n_mm;
    cr.min_x = ch.min_x;
    cr.min_y = ch.min_y;
    cr.max_x = ch.max_x;
    cr.max_y = ch.max_y;

    std::vector<float> centroid(64, 0.0f);
    for (uint32_t i = 0; i < n_bm; ++i)
        for (int c = 0; c < 64; ++c) centroid[c] += bm_pca[i * 64 + c];
    float cn2 = 0.0f;
    for (int c = 0; c < 64; ++c) cn2 += centroid[c] * centroid[c];
    for (int c = 0; c < 64; ++c) centroid[c] /= std::max(std::sqrt(cn2), 1e-12f);
    uint32_t ivf_offs[2] = {0, n_bm};

    std::vector<uint8_t> ibuf(sizeof(luxin::IndexV2Header), 0);
    luxin::IndexV2Header ih {};
    std::memcpy(ih.magic, "LXNV2IDX", 8);
    ih.version = luxin::kPackV2BinaryVersion;
    ih.pca_dim = 64;
    ih.raw_dim = 128;
    ih.nlist = 1;
    ih.num_layers = 1;
    ih.num_chunks = 1;
    ih.num_bm_features = n_bm;
    ih.chunk_size_units = 4096;
    ih.q_scale = q_scale;
    ih.strings_off = appendBytes(ibuf, strings.data(), strings.size());
    ih.strings_size = strings.size();
    ih.layers_off = appendBytes(ibuf, &lr, sizeof(lr));
    ih.chunks_off = appendBytes(ibuf, &cr, sizeof(cr));
    ih.pca_mean_off = appendBytes(ibuf, pca_mean.data(), pca_mean.size() * sizeof(float));
    ih.pca_comp_off = appendBytes(ibuf, pca_comp.data(), pca_comp.size() * sizeof(float));
    ih.ivf_centroids_off = appendBytes(ibuf, centroid.data(), centroid.size() * sizeof(float));
    ih.ivf_offsets_off = appendBytes(ibuf, ivf_offs, sizeof(ivf_offs));
    ih.ivf_pts_off = appendBytes(ibuf, ivf_pts.data(), ivf_pts.size() * sizeof(float));
    ih.ivf_layers_off = appendBytes(ibuf, bm_layers.data(), bm_layers.size() * sizeof(uint16_t));
    ih.ivf_desc_off = appendBytes(ibuf, bm_i8.data(), bm_i8.size());
    ih.thumbs_off = appendBytes(ibuf, thumbs.data(), thumbs.size());
    ih.thumbs_size = thumbs.size();
    pad64(ibuf);
    ih.total_file_size = ibuf.size();
    std::memcpy(ibuf.data(), &ih, sizeof(ih));
    {
        std::ofstream out(pack_dir / "index_v2.bin", std::ios::binary);
        out.write(reinterpret_cast<const char*>(ibuf.data()), static_cast<std::streamsize>(ibuf.size()));
        if (!out) return false;
    }
    return true;
}

int runProcess(const std::vector<std::string>& args) {
#ifdef __unix__
    std::vector<char*> argv;
    argv.reserve(args.size() + 1);
    for (const auto& s : args) argv.push_back(const_cast<char*>(s.c_str()));
    argv.push_back(nullptr);
    const pid_t pid = ::fork();
    if (pid < 0) return -1;
    if (pid == 0) {
        ::execv(argv[0], argv.data());
        ::_exit(127);
    }
    int status = 0;
    if (::waitpid(pid, &status, 0) < 0) return -1;
    return WIFEXITED(status) ? WEXITSTATUS(status) : -1;
#else
    std::ostringstream cmd;
    for (size_t i = 0; i < args.size(); ++i) {
        if (i) cmd << ' ';
        cmd << '"' << args[i] << '"';
    }
    return std::system(cmd.str().c_str());
#endif
}

std::string readFileText(const fs::path& p) {
    std::ifstream ifs(p, std::ios::binary);
    std::ostringstream ss;
    ss << ifs.rdbuf();
    return ss.str();
}

void writeFileText(const fs::path& p, const std::string& content) {
    std::ofstream ofs(p, std::ios::binary | std::ios::trunc);
    ofs.write(content.data(), static_cast<std::streamsize>(content.size()));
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

std::string mutateField(const std::string& tsv, const std::string& target_frame,
                        const std::string& target_kind, size_t col_idx,
                        const std::string& new_val, bool& mutated) {
    mutated = false;
    std::istringstream iss(tsv);
    std::ostringstream oss;
    std::string line;
    while (std::getline(iss, line)) {
        if (!mutated && !line.empty() && line[0] != '#') {
            auto cols = splitTabs(line);
            if (cols.size() > std::max<size_t>(1, col_idx) &&
                cols[0] == target_frame && cols[1] == target_kind) {
                cols[col_idx] = new_val;
                for (size_t i = 0; i < cols.size(); ++i) {
                    if (i) oss << '\t';
                    oss << cols[i];
                }
                oss << '\n';
                mutated = true;
                continue;
            }
        }
        oss << line << '\n';
    }
    return oss.str();
}

int testSimdKernelsBitExact() {
    auto checkDot = [](const std::array<int8_t, 64>& a, const std::array<int8_t, 64>& b) -> int {
        const int32_t expected = luxin::pack_v2_simd::dotI8_64Scalar(a.data(), b.data());
        REQUIRE(luxin::pack_v2_simd::dotI8_64(a.data(), b.data()) == expected);
#if defined(__aarch64__)
        REQUIRE(luxin::pack_v2_simd::dotI8_64Neon(a.data(), b.data()) == expected);
        if (luxin::pack_v2_simd::hasArmDotProd()) {
            REQUIRE(luxin::pack_v2_simd::dotI8_64DotProd(a.data(), b.data()) == expected);
        }
#endif
        return 0;
    };

    auto checkL2 = [](const std::array<uint8_t, 128>& a, const std::array<uint8_t, 128>& b) -> int {
        const int32_t expected = luxin::pack_v2_simd::l2SqU8_128Scalar(a.data(), b.data());
        REQUIRE(luxin::pack_v2_simd::l2SqU8_128(a.data(), b.data()) == expected);
#if defined(__aarch64__)
        REQUIRE(luxin::pack_v2_simd::l2SqU8_128Neon(a.data(), b.data()) == expected);
        if (luxin::pack_v2_simd::hasArmDotProd()) {
            REQUIRE(luxin::pack_v2_simd::l2SqU8_128DotProd(a.data(), b.data()) == expected);
        }
#endif
        return 0;
    };

    // Extreme values for dotI8_64 (-128..127), including -128 * -128 which overflows naive int16 accumulation.
    {
        std::array<int8_t, 64> a{}, b{};
        a.fill(-128); b.fill(-128);
        REQUIRE(luxin::pack_v2_simd::dotI8_64Scalar(a.data(), b.data()) == 64 * 16384);
        if (checkDot(a, b) != 0) return 1;

        a.fill(127); b.fill(127);
        if (checkDot(a, b) != 0) return 1;

        a.fill(-128); b.fill(127);
        REQUIRE(luxin::pack_v2_simd::dotI8_64Scalar(a.data(), b.data()) == -64 * 16256);
        if (checkDot(a, b) != 0) return 1;

        for (size_t i = 0; i < 64; ++i) {
            a[i] = (i % 2 == 0) ? static_cast<int8_t>(-128) : static_cast<int8_t>(127);
            b[i] = (i % 2 == 0) ? static_cast<int8_t>(127) : static_cast<int8_t>(-128);
        }
        if (checkDot(a, b) != 0) return 1;

        a.fill(0); b.fill(0);
        if (checkDot(a, b) != 0) return 1;

        for (size_t i = 0; i < 64; ++i) {
            a.fill(0); b.fill(0);
            a[i] = -128; b[i] = -128;
            if (checkDot(a, b) != 0) return 1;
            a[i] = -128; b[i] = 127;
            if (checkDot(a, b) != 0) return 1;
        }

        std::mt19937 rng(1234567);
        std::uniform_int_distribution<int> dist(-128, 127);
        for (int t = 0; t < 500; ++t) {
            for (size_t i = 0; i < 64; ++i) {
                a[i] = static_cast<int8_t>(dist(rng));
                b[i] = static_cast<int8_t>(dist(rng));
            }
            if (checkDot(a, b) != 0) return 1;
        }
    }

    // Extreme values for l2SqU8_128 (0..255).
    {
        std::array<uint8_t, 128> a{}, b{};
        a.fill(0); b.fill(255);
        REQUIRE(luxin::pack_v2_simd::l2SqU8_128Scalar(a.data(), b.data()) == 128 * 255 * 255);
        if (checkL2(a, b) != 0) return 1;

        a.fill(255); b.fill(0);
        if (checkL2(a, b) != 0) return 1;

        a.fill(173); b.fill(173);
        REQUIRE(luxin::pack_v2_simd::l2SqU8_128Scalar(a.data(), b.data()) == 0);
        if (checkL2(a, b) != 0) return 1;

        for (size_t i = 0; i < 128; ++i) {
            a[i] = (i % 2 == 0) ? static_cast<uint8_t>(0) : static_cast<uint8_t>(255);
            b[i] = (i % 2 == 0) ? static_cast<uint8_t>(255) : static_cast<uint8_t>(0);
        }
        if (checkL2(a, b) != 0) return 1;

        for (size_t i = 0; i < 128; ++i) {
            a.fill(0); b.fill(0);
            a[i] = 255; b[i] = 0;
            if (checkL2(a, b) != 0) return 1;
            a[i] = 0; b[i] = 255;
            if (checkL2(a, b) != 0) return 1;
        }

        std::mt19937 rng(7654321);
        std::uniform_int_distribution<int> dist(0, 255);
        for (int t = 0; t < 500; ++t) {
            for (size_t i = 0; i < 128; ++i) {
                a[i] = static_cast<uint8_t>(dist(rng));
                b[i] = static_cast<uint8_t>(dist(rng));
            }
            if (checkL2(a, b) != 0) return 1;
        }
    }

    return 0;
}

int testSurfaceSeamStitchingAndLayerDedup(const fs::path& tmp_dir, const cv::Mat& reference) {
    // Split 1200x1200 reference along vertical seam x=600 into two butt-jointed surface_z12 tiles
    // at upp=2.0 (left: world x=[0..1200], right: world x=[1200..2400]), plus a coarse overlapping
    // surface_z11 tile at upp=4.0 covering [0..2400].
    // Mask each half so each tile has features ONLY on its side of the seam; verify that a minimap
    // crop centered right on the seam (x=1200, y=1200) stitches both halves into one match AND
    // classifyMinimapLayer resolves cleanly to a surface_z12 tile (never "ambiguous").
    const fs::path pack_dir = tmp_dir / "seam_pack";
    fs::create_directories(pack_dir);

    auto sift = cv::SIFT::create(0, 3, 0.02);
    cv::Mat left = reference(cv::Rect(0, 0, 600, 1200)).clone();
    cv::Mat right = reference(cv::Rect(600, 0, 600, 1200)).clone();
    cv::Mat coarse;
    cv::resize(reference, coarse, cv::Size(600, 600), 0, 0, cv::INTER_AREA);

    // Extract minimap SIFT on left & right halves separately (simulating disjoint z12 tiles).
    cv::Mat lmask(left.size(), CV_8UC1, cv::Scalar(255));
    cv::Mat rmask(right.size(), CV_8UC1, cv::Scalar(255));
    cv::Mat cmask(coarse.size(), CV_8UC1, cv::Scalar(255));
    std::vector<cv::KeyPoint> l_kps, r_kps;
    cv::Mat l_desc, r_desc;
    sift->detectAndCompute(left, lmask, l_kps, l_desc);
    sift->detectAndCompute(right, rmask, r_kps, r_desc);
    REQUIRE(l_kps.size() >= 50 && r_kps.size() >= 50);

    // Pick 5 spatially distinct features inside the annular minimap mask on each side of the
    // seam (5 left + 5 right = 10 total), while excluding the rest of the crop area, so NEITHER
    // tile alone can reach min_inliers=6 and ONLY cross-seam stitching succeeds!
    std::vector<float> mm_pts;
    std::vector<uint16_t> mm_layers;
    std::vector<uint8_t> mm_u8;
    auto pushKps = [&](const std::vector<cv::KeyPoint>& kps, const cv::Mat& desc, uint16_t lid,
                       int cap_in_crop, float x_off) {
        int in_crop = 0;
        std::set<std::pair<int, int>> used_pos;
        for (size_t i = 0; i < kps.size(); ++i) {
            const float gx = kps[i].pt.x + x_off;
            const float gy = kps[i].pt.y;
            const float dx = gx - 600.0f;
            const float dy = gy - 600.0f;
            const float dist = std::hypot(dx, dy);
            const bool inside_crop_box = (std::abs(dx) <= 105.0f && std::abs(dy) <= 105.0f);
            if (inside_crop_box) {
                // Only keep well-inside-annulus distinct points (outside center arrow mask, inside ring)
                if (dist < 22.0f || dist > 72.0f || std::abs(dx) < 8.0f) continue;
                const auto pos_key = std::make_pair(static_cast<int>(std::lround(gx / 6.0f)),
                                                    static_cast<int>(std::lround(gy / 6.0f)));
                if (in_crop >= cap_in_crop || !used_pos.insert(pos_key).second) continue;
                ++in_crop;
            }
            mm_pts.push_back(kps[i].pt.x);
            mm_pts.push_back(kps[i].pt.y);
            mm_layers.push_back(lid);
            const float* src = desc.ptr<float>(static_cast<int>(i));
            for (int c = 0; c < 128; ++c) {
                mm_u8.push_back(cv::saturate_cast<uchar>(std::lround(src[c])));
            }
        }
        return in_crop;
    };
    const int n_left_crop = pushKps(l_kps, l_desc, 0, 5, 0.0f);
    const int n_right_crop = pushKps(r_kps, r_desc, 1, 5, 600.0f);
    REQUIRE(n_left_crop == 5 && n_right_crop == 5);
    const uint32_t n_mm = static_cast<uint32_t>(mm_layers.size());
    uint32_t mm_cnt[3] = {0, 0, 0};
    for (uint16_t l : mm_layers) ++mm_cnt[l];

    auto pad64 = [](std::vector<uint8_t>& buf) {
        while ((buf.size() & 63u) != 0) buf.push_back(0);
    };
    auto appendBytes = [&](std::vector<uint8_t>& buf, const void* ptr, size_t n) -> uint64_t {
        pad64(buf);
        const uint64_t off = buf.size();
        const auto* p = static_cast<const uint8_t*>(ptr);
        buf.insert(buf.end(), p, p + n);
        return off;
    };

    // Minimal dummy 1 bigmap feature so IndexV2Header passes validation
    const uint32_t n_bm = 1;
    std::vector<float> pca_mean(128, 0.0f), pca_comp(64 * 128, 0.0f);
    for (int i = 0; i < 64; ++i) pca_comp[i * 128 + i] = 1.0f;
    std::vector<float> centroid(64, 0.0f); centroid[0] = 1.0f;
    std::vector<int8_t> bm_i8(64, 0); bm_i8[0] = 127;
    float bm_pt3[3] = {100.0f, 100.0f, 4.0f};
    float bm_pt2[2] = {100.0f, 100.0f};
    uint16_t bm_lay[1] = {2};
    uint32_t ivf_offs[2] = {0, 1};

    std::vector<uint8_t> cbuf(sizeof(luxin::ChunkV2Header), 0);
    luxin::ChunkV2Header ch {};
    std::memcpy(ch.magic, "LXNV2CHK", 8);
    ch.version = luxin::kPackV2BinaryVersion;
    ch.chunk_id = 0; ch.cell_x = 0; ch.cell_y = 0; ch.pca_dim = 64;
    ch.num_bm_features = n_bm; ch.num_mm_features = n_mm;
    ch.min_x = 0.0; ch.min_y = 0.0; ch.max_x = 2400.0; ch.max_y = 2400.0;
    ch.bm_pts_off = appendBytes(cbuf, bm_pt2, sizeof(bm_pt2));
    ch.bm_layers_off = appendBytes(cbuf, bm_lay, sizeof(bm_lay));
    ch.bm_desc_off = appendBytes(cbuf, bm_i8.data(), bm_i8.size());
    ch.mm_pts_off = appendBytes(cbuf, mm_pts.data(), mm_pts.size() * sizeof(float));
    ch.mm_layers_off = appendBytes(cbuf, mm_layers.data(), mm_layers.size() * sizeof(uint16_t));
    ch.mm_desc_off = appendBytes(cbuf, mm_u8.data(), mm_u8.size());
    pad64(cbuf);
    ch.total_file_size = cbuf.size();
    std::memcpy(cbuf.data(), &ch, sizeof(ch));
    {
        std::ofstream out(pack_dir / "chunk_0000.bin", std::ios::binary);
        out.write(reinterpret_cast<const char*>(cbuf.data()), static_cast<std::streamsize>(cbuf.size()));
        REQUIRE(static_cast<bool>(out));
    }

    std::string strings(1, '\0');
    auto addStr = [&](const std::string& s) -> uint32_t {
        const uint32_t off = static_cast<uint32_t>(strings.size());
        strings.append(s);
        strings.push_back('\0');
        return off;
    };
    std::vector<uint8_t> thumbs;
    auto addLayerRec = [&](const std::string& id, const cv::Mat& img, double upp, double ox, double oy,
                           uint32_t bm_n, uint32_t mm_n, uint32_t flags) -> luxin::LayerRecordV2 {
        cv::Mat tg, tm;
        cv::resize(img, tg, cv::Size(128, 128), 0, 0, cv::INTER_AREA);
        tm = cv::Mat(128, 128, CV_8UC1, cv::Scalar(255));
        luxin::LayerRecordV2 lr {};
        lr.id_str_off = addStr(id);
        lr.name_str_off = addStr(id);
        lr.space_str_off = addStr("twt702");
        lr.units_per_px = upp;
        lr.origin_x = ox;
        lr.origin_y = oy;
        lr.width = static_cast<uint32_t>(img.cols);
        lr.height = static_cast<uint32_t>(img.rows);
        lr.thumb_w = 128; lr.thumb_h = 128;
        lr.thumb_gray_off = thumbs.size();
        thumbs.insert(thumbs.end(), tg.data, tg.data + 128 * 128);
        lr.thumb_active_off = thumbs.size();
        thumbs.insert(thumbs.end(), tm.data, tm.data + 128 * 128);
        lr.thumb_context_off = thumbs.size();
        thumbs.insert(thumbs.end(), tm.data, tm.data + 128 * 128);
        lr.num_bm_features = bm_n;
        lr.num_mm_features = mm_n;
        lr.layer_flags = flags;
        return lr;
    };
    luxin::LayerRecordV2 lrs[3] = {
        addLayerRec("surface_z12_0_0", left, 2.0, 0.0, 0.0, 0, mm_cnt[0], luxin::kPackV2LayerFlagMinimap),
        addLayerRec("surface_z12_1_0", right, 2.0, 1200.0, 0.0, 0, mm_cnt[1], luxin::kPackV2LayerFlagMinimap),
        addLayerRec("surface_z11_0_0", coarse, 4.0, 0.0, 0.0, 1, 0,
                    luxin::kPackV2LayerFlagBigMap | luxin::kPackV2LayerFlagMinimap),
    };
    luxin::ChunkDirRecordV2 cr {};
    cr.chunk_id = 0;
    cr.filename_str_off = addStr("chunk_0000.bin");
    cr.space_str_off = lrs[0].space_str_off;
    cr.num_bm_features = n_bm; cr.num_mm_features = n_mm;
    cr.min_x = 0.0; cr.min_y = 0.0; cr.max_x = 2400.0; cr.max_y = 2400.0;

    std::vector<uint8_t> ibuf(sizeof(luxin::IndexV2Header), 0);
    luxin::IndexV2Header ih {};
    std::memcpy(ih.magic, "LXNV2IDX", 8);
    ih.version = luxin::kPackV2BinaryVersion;
    ih.pca_dim = 64; ih.raw_dim = 128; ih.nlist = 1;
    ih.num_layers = 3; ih.num_chunks = 1; ih.num_bm_features = n_bm;
    ih.chunk_size_units = 4096; ih.q_scale = 127.0f;
    ih.strings_off = appendBytes(ibuf, strings.data(), strings.size());
    ih.strings_size = strings.size();
    ih.layers_off = appendBytes(ibuf, lrs, sizeof(lrs));
    ih.chunks_off = appendBytes(ibuf, &cr, sizeof(cr));
    ih.pca_mean_off = appendBytes(ibuf, pca_mean.data(), pca_mean.size() * sizeof(float));
    ih.pca_comp_off = appendBytes(ibuf, pca_comp.data(), pca_comp.size() * sizeof(float));
    ih.ivf_centroids_off = appendBytes(ibuf, centroid.data(), centroid.size() * sizeof(float));
    ih.ivf_offsets_off = appendBytes(ibuf, ivf_offs, sizeof(ivf_offs));
    ih.ivf_pts_off = appendBytes(ibuf, bm_pt3, sizeof(bm_pt3));
    ih.ivf_layers_off = appendBytes(ibuf, bm_lay, sizeof(bm_lay));
    ih.ivf_desc_off = appendBytes(ibuf, bm_i8.data(), bm_i8.size());
    ih.thumbs_off = appendBytes(ibuf, thumbs.data(), thumbs.size());
    ih.thumbs_size = thumbs.size();
    pad64(ibuf);
    ih.total_file_size = ibuf.size();
    std::memcpy(ibuf.data(), &ih, sizeof(ih));
    {
        std::ofstream out(pack_dir / "index_v2.bin", std::ios::binary);
        out.write(reinterpret_cast<const char*>(ibuf.data()), static_cast<std::streamsize>(ibuf.size()));
        REQUIRE(static_cast<bool>(out));
    }

    auto pack = luxin::PackV2::open(pack_dir.string());
    REQUIRE(pack && pack->isValid());

    // Build minimap frame centered EXACTLY on the seam x=600 (world x=1200), y=600 (world y=1200).
    // Each half alone only has 5 features (< min_inliers=6), so ONLY cross-seam stitching can match!
    cv::Mat mm_gray(720, 1560, CV_8UC1, cv::Scalar(20));
    const auto spec = luxin::MinimapSpec::forFrameHeight(720);
    const int cx = static_cast<int>(std::lround(spec.center_x));
    const int cy = static_cast<int>(std::lround(spec.center_y));
    const int half = 96;
    reference(cv::Rect(600 - half, 600 - half, half * 2, half * 2))
        .copyTo(mm_gray(cv::Rect(cx - half, cy - half, half * 2, half * 2)));
    cv::Mat mm_bgr;
    cv::cvtColor(mm_gray, mm_bgr, cv::COLOR_GRAY2BGR);
    auto mm = luxin::MinimapCrop::fromBgrFrame(mm_bgr, spec);

    luxin::MinimapTrackerV2 tracker(pack, 0.75 * 720.0 / 1440.0);
    const auto r1 = tracker.update(mm, 1.0);
    REQUIRE(r1.position_mode == "pending");
    const auto r2 = tracker.update(mm, 1.5);
    REQUIRE(r2.has_position && r2.position_mode == "found");
    REQUIRE(r2.position.inliers >= 6);
    REQUIRE(std::abs(r2.position.x - 1200.0) < 3.0);
    REQUIRE(std::abs(r2.position.y - 1200.0) < 3.0);
    const auto r3 = tracker.update(mm, 2.0);
    REQUIRE(r3.has_position && r3.position_mode == "track");
    // Must prefer surface_z12_* over overlapping coarse surface_z11_0_0 and resolve cleanly on exact seam!
    REQUIRE(r3.layer.mode == "known");
    REQUIRE(r3.layer.layer.rfind("surface_z12_", 0) == 0);
    return 0;
}

int testBigMapSoftHint(const fs::path& pack_dir, const cv::Mat& reference) {
    // Reuses synthetic pack (reference 1200x1200, upp=2.0, origin=(1000, -400), space="space"):
    // Spot A: pixel (400, 400) -> world (1800, 400)
    // Spot B: pixel (800, 800) -> world (2600, 1200) (distance ~1131 world units from A, well past r=60 soft_hint!)
    auto pack = luxin::PackV2::open(pack_dir.string());
    REQUIRE(pack && pack->isValid());

    auto makeCropAt = [&](int ref_cx, int ref_cy) {
        cv::Mat mm_gray(720, 1560, CV_8UC1, cv::Scalar(20));
        const auto spec = luxin::MinimapSpec::forFrameHeight(720);
        const int cx = static_cast<int>(std::lround(spec.center_x));
        const int cy = static_cast<int>(std::lround(spec.center_y));
        const int half = 96;
        reference(cv::Rect(ref_cx - half, ref_cy - half, half * 2, half * 2))
            .copyTo(mm_gray(cv::Rect(cx - half, cy - half, half * 2, half * 2)));
        cv::Mat mm_bgr;
        cv::cvtColor(mm_gray, mm_bgr, cv::COLOR_GRAY2BGR);
        return luxin::MinimapCrop::fromBgrFrame(mm_bgr, spec);
    };

    const auto crop_a = makeCropAt(400, 400);
    const auto crop_b = makeCropAt(800, 800);
    const double unit = 0.75 * 720.0 / 1440.0;

    // 1. Track at A -> reset (enter big map) -> big map pans to near B -> TP to B ->
    //    minimap soft_hint (A) misses, bigmap soft_hint (near B) hits with search_mode="local" (NO global)!
    {
        luxin::MinimapTrackerV2 tr(pack, unit);
        const auto pa = tr.update(crop_a, 1.0);
        REQUIRE(pa.position_mode == "pending");
        const auto fa = tr.update(crop_a, 1.5);
        REQUIRE(fa.has_position && fa.position_mode == "found");
        REQUIRE(std::abs(fa.position.x - 1800.0) < 3.0 && std::abs(fa.position.y - 400.0) < 3.0);

        tr.reset();
        // Big map centered 220 world units from B (well inside radius=500, far from A)
        tr.setBigMapSoftHint("space", 2420.0, 1080.0, 500.0, 4.0);
        const auto p1 = tr.update(crop_b, 6.0);
        REQUIRE(p1.position_mode == "pending");
        REQUIRE(p1.search_mode == "local");
        const auto f1 = tr.update(crop_b, 6.5);
        REQUIRE(f1.has_position && f1.position_mode == "found" && f1.search_mode == "local");
        REQUIRE(std::abs(f1.position.x - 2600.0) < 3.0 && std::abs(f1.position.y - 1200.0) < 3.0);
    }

    // 2. TP outside big-map viewport -> both hints miss -> local_fallback -> pending -> found
    {
        luxin::MinimapTrackerV2 tr(pack, unit);
        tr.setBigMapSoftHint("space", 1800.0, 400.0, 300.0, 4.0);
        const auto p1 = tr.update(crop_b, 6.0);
        REQUIRE(p1.position_mode == "pending");
        REQUIRE(p1.search_mode == "local_fallback");
        const auto f1 = tr.update(crop_b, 6.5);
        REQUIRE(f1.has_position && f1.position_mode == "found" && f1.search_mode == "local");
        REQUIRE(std::abs(f1.position.x - 2600.0) < 3.0 && std::abs(f1.position.y - 1200.0) < 3.0);
    }

    // 3. Close big map without TP -> minimap soft_hint (A) hits first and consumes bigmap hint
    {
        luxin::MinimapTrackerV2 tr(pack, unit);
        REQUIRE(tr.update(crop_a, 1.0).position_mode == "pending");
        REQUIRE(tr.update(crop_a, 1.5).position_mode == "found");
        tr.reset();
        tr.setBigMapSoftHint("space", 2600.0, 1200.0, 400.0, 4.0);
        const auto p1 = tr.update(crop_a, 5.0);
        REQUIRE(p1.position_mode == "pending" && p1.search_mode == "local");
        // Now immediately reset without confirming: both one-shot hints were already consumed -> must go global!
        tr.reset();
        const auto p2 = tr.update(crop_b, 6.0);
        REQUIRE(p2.position_mode == "pending" && p2.search_mode == "global");
    }

    // 4. Expired big-map hint (>120s) -> ignored, straight to global
    {
        luxin::MinimapTrackerV2 tr(pack, unit);
        tr.setBigMapSoftHint("space", 2600.0, 1200.0, 400.0, 10.0);
        const auto p1 = tr.update(crop_b, 140.0);
        REQUIRE(p1.position_mode == "pending" && p1.search_mode == "global");
    }

    // 5. Dark AND bright/white loading screens preserve bigmap soft hint (brightness-agnostic)
    {
        auto makeFlatCrop = [&](int gray_val) {
            cv::Mat flat(720, 1560, CV_8UC3, cv::Scalar(gray_val, gray_val, gray_val));
            return luxin::MinimapCrop::fromBgrFrame(flat, luxin::MinimapSpec::forFrameHeight(720));
        };
        const auto dark_load = makeFlatCrop(12);
        const auto bright_load = makeFlatCrop(248);

        luxin::MinimapTrackerV2 tr(pack, unit);
        tr.setBigMapSoftHint("space", 2420.0, 1080.0, 500.0, 4.0);
        const auto d1 = tr.update(dark_load, 5.0);
        REQUIRE(!d1.has_position && d1.position_mode == "rejected" && d1.search_mode == "skipped");
        const auto w1 = tr.update(bright_load, 5.5);
        REQUIRE(!w1.has_position && w1.position_mode == "rejected" && w1.search_mode == "skipped");
        const auto p1 = tr.update(crop_b, 6.0);
        REQUIRE(p1.position_mode == "pending" && p1.search_mode == "local");
        const auto f1 = tr.update(crop_b, 6.5);
        REQUIRE(f1.has_position && f1.position_mode == "found" && f1.search_mode == "local");
    }
    return 0;
}

int testMmIvfSurfaceFloorAndLocalFilter(const fs::path& tmp_dir, const cv::Mat& reference) {
    // Build a synthetic PackV2 with:
    //  - surface_z12_0_0 (world [0..2400], upp=2.0, BigMap+Minimap)
    //  - ug_cave_1 (same world box [0..2400], different texture, BigMap+Minimap)
    //  - MmIvfHeaderV2 (kPackV2IndexFlagHasMmIvf) for fast minimap global search
    const fs::path pack_dir = tmp_dir / "mm_ivf_pack";
    std::error_code ec;
    fs::create_directories(pack_dir, ec);

    cv::Mat cave(reference.size(), CV_8UC1, cv::Scalar(40));
    cv::RNG rng(98765);
    for (int i = 0; i < 400; ++i) {
        cv::circle(cave, cv::Point(rng.uniform(40, cave.cols - 40), rng.uniform(40, cave.rows - 40)),
                   rng.uniform(8, 28), cv::Scalar(rng.uniform(120, 230)), -1, cv::LINE_AA);
    }

    auto sift = cv::SIFT::create(0, 3, 0.02);
    auto extractLayerFeats = [&](const cv::Mat& img, std::vector<cv::Point2f>& bm_pts,
                                 std::vector<float>& bm_sz, cv::Mat& bm_rs,
                                 std::vector<cv::Point2f>& mm_pts, cv::Mat& mm_desc) {
        std::vector<cv::KeyPoint> kps;
        sift->detect(img, kps);
        for (auto& kp : kps) kp.angle = 0.0f;
        sift->compute(img, kps, bm_rs);
        for (int r = 0; r < bm_rs.rows; ++r) {
            float* p = bm_rs.ptr<float>(r);
            float l1 = 1e-7f;
            for (int c = 0; c < 128; ++c) l1 += std::max(0.0f, p[c]);
            for (int c = 0; c < 128; ++c) p[c] = std::sqrt(std::max(0.0f, p[c]) / l1);
        }
        for (const auto& kp : kps) {
            bm_pts.push_back(kp.pt);
            bm_sz.push_back(kp.size);
        }
        std::vector<cv::KeyPoint> mkps;
        sift->detectAndCompute(img, cv::noArray(), mkps, mm_desc);
        for (const auto& kp : mkps) mm_pts.push_back(kp.pt);
    };

    std::vector<cv::Point2f> bm_pts[2], mm_pts[2];
    std::vector<float> bm_sz[2];
    cv::Mat bm_rs[2], mm_desc[2];
    extractLayerFeats(reference, bm_pts[0], bm_sz[0], bm_rs[0], mm_pts[0], mm_desc[0]);
    extractLayerFeats(cave, bm_pts[1], bm_sz[1], bm_rs[1], mm_pts[1], mm_desc[1]);
    REQUIRE(bm_pts[0].size() >= 100 && mm_pts[0].size() >= 100 && mm_pts[1].size() >= 100);

    std::vector<float> pca_mean(128, 0.0f);
    std::vector<float> pca_comp(64 * 128, 0.0f);
    for (int d = 0; d < 64; ++d) pca_comp[d * 128 + d] = 1.0f;

    auto project64 = [&](const cv::Mat& rs, std::vector<int8_t>& out_i8) {
        out_i8.resize(static_cast<size_t>(rs.rows) * 64);
        for (int r = 0; r < rs.rows; ++r) {
            const float* src = rs.ptr<float>(r);
            float n2 = 0.0f;
            for (int c = 0; c < 64; ++c) n2 += src[c] * src[c];
            const float inv = 1.0f / std::max(std::sqrt(n2), 1e-12f);
            for (int c = 0; c < 64; ++c) {
                out_i8[static_cast<size_t>(r) * 64 + c] = static_cast<int8_t>(
                    std::clamp(static_cast<int>(std::lround(src[c] * inv * 127.0f)), -127, 127));
            }
        }
    };

    std::vector<float> all_bm_pts2, all_bm_pts3;
    std::vector<uint16_t> all_bm_lay;
    std::vector<int8_t> all_bm_i8;
    for (uint16_t lid = 0; lid < 2; ++lid) {
        std::vector<int8_t> bi8;
        project64(bm_rs[lid], bi8);
        for (size_t i = 0; i < bm_pts[lid].size(); ++i) {
            all_bm_pts2.push_back(bm_pts[lid][i].x);
            all_bm_pts2.push_back(bm_pts[lid][i].y);
            all_bm_pts3.push_back(bm_pts[lid][i].x);
            all_bm_pts3.push_back(bm_pts[lid][i].y);
            all_bm_pts3.push_back(bm_sz[lid][i]);
            all_bm_lay.push_back(lid);
        }
        all_bm_i8.insert(all_bm_i8.end(), bi8.begin(), bi8.end());
    }

    std::vector<float> all_mm_pts2, all_mm_wxy;
    std::vector<uint16_t> all_mm_lay;
    std::vector<uint8_t> all_mm_u8;
    std::vector<int8_t> all_mm_i8;
    for (uint16_t lid = 0; lid < 2; ++lid) {
        cv::Mat mrs = mm_desc[lid].clone();
        for (int r = 0; r < mrs.rows; ++r) {
            float* p = mrs.ptr<float>(r);
            float l1 = 1e-7f;
            for (int c = 0; c < 128; ++c) l1 += std::max(0.0f, p[c]);
            for (int c = 0; c < 128; ++c) p[c] = std::sqrt(std::max(0.0f, p[c]) / l1);
        }
        std::vector<int8_t> mi8;
        project64(mrs, mi8);
        for (size_t i = 0; i < mm_pts[lid].size(); ++i) {
            all_mm_pts2.push_back(mm_pts[lid][i].x);
            all_mm_pts2.push_back(mm_pts[lid][i].y);
            all_mm_wxy.push_back(mm_pts[lid][i].x * 2.0f);
            all_mm_wxy.push_back(mm_pts[lid][i].y * 2.0f);
            all_mm_lay.push_back(lid);
            const float* src = mm_desc[lid].ptr<float>(static_cast<int>(i));
            for (int d = 0; d < 128; ++d) {
                all_mm_u8.push_back(cv::saturate_cast<uchar>(std::lround(src[d])));
            }
        }
        all_mm_i8.insert(all_mm_i8.end(), mi8.begin(), mi8.end());
    }

    const uint32_t n_bm = static_cast<uint32_t>(all_bm_lay.size());
    const uint32_t n_mm = static_cast<uint32_t>(all_mm_lay.size());

    auto pad64 = [](std::vector<uint8_t>& buf) {
        while ((buf.size() & 63u) != 0) buf.push_back(0);
    };
    auto appendBytes = [&](std::vector<uint8_t>& buf, const void* ptr, size_t n) -> uint64_t {
        pad64(buf);
        const uint64_t off = buf.size();
        const auto* p = static_cast<const uint8_t*>(ptr);
        buf.insert(buf.end(), p, p + n);
        return off;
    };

    // Write chunk_0000.bin
    std::vector<uint8_t> cbuf(sizeof(luxin::ChunkV2Header), 0);
    luxin::ChunkV2Header ch {};
    std::memcpy(ch.magic, "LXNV2CHK", 8);
    ch.version = luxin::kPackV2BinaryVersion;
    ch.chunk_id = 0; ch.pca_dim = 64;
    ch.num_bm_features = n_bm; ch.num_mm_features = n_mm;
    ch.min_x = 0.0; ch.min_y = 0.0; ch.max_x = 2400.0; ch.max_y = 2400.0;
    ch.bm_pts_off = appendBytes(cbuf, all_bm_pts2.data(), all_bm_pts2.size() * sizeof(float));
    ch.bm_layers_off = appendBytes(cbuf, all_bm_lay.data(), all_bm_lay.size() * sizeof(uint16_t));
    ch.bm_desc_off = appendBytes(cbuf, all_bm_i8.data(), all_bm_i8.size());
    ch.mm_pts_off = appendBytes(cbuf, all_mm_pts2.data(), all_mm_pts2.size() * sizeof(float));
    ch.mm_layers_off = appendBytes(cbuf, all_mm_lay.data(), all_mm_lay.size() * sizeof(uint16_t));
    ch.mm_desc_off = appendBytes(cbuf, all_mm_u8.data(), all_mm_u8.size());
    pad64(cbuf);
    ch.total_file_size = cbuf.size();
    std::memcpy(cbuf.data(), &ch, sizeof(ch));
    {
        std::ofstream out(pack_dir / "chunk_0000.bin", std::ios::binary);
        out.write(reinterpret_cast<const char*>(cbuf.data()), static_cast<std::streamsize>(cbuf.size()));
        REQUIRE(static_cast<bool>(out));
    }

    // Write index_v2.bin with MmIvfHeaderV2
    std::vector<char> strings = {'\0'};
    auto addStr = [&](const std::string& s) -> uint32_t {
        const uint32_t off = static_cast<uint32_t>(strings.size());
        strings.insert(strings.end(), s.begin(), s.end());
        strings.push_back('\0');
        return off;
    };
    std::vector<uint8_t> thumbs;
    auto addLayer = [&](const std::string& id, const std::string& name, const cv::Mat& img,
                        uint32_t bm_n, uint32_t mm_n) {
        cv::Mat tg;
        cv::resize(img, tg, cv::Size(128, 128), 0, 0, cv::INTER_AREA);
        cv::Mat tm(128, 128, CV_8UC1, cv::Scalar(255));
        luxin::LayerRecordV2 lr {};
        lr.id_str_off = addStr(id);
        lr.name_str_off = addStr(name);
        lr.space_str_off = addStr("twt702");
        lr.units_per_px = 2.0; lr.origin_x = 0.0; lr.origin_y = 0.0;
        lr.width = static_cast<uint32_t>(img.cols); lr.height = static_cast<uint32_t>(img.rows);
        lr.thumb_w = 128; lr.thumb_h = 128;
        lr.thumb_gray_off = thumbs.size();
        thumbs.insert(thumbs.end(), tg.data, tg.data + 128 * 128);
        lr.thumb_active_off = thumbs.size();
        thumbs.insert(thumbs.end(), tm.data, tm.data + 128 * 128);
        lr.thumb_context_off = thumbs.size();
        thumbs.insert(thumbs.end(), tm.data, tm.data + 128 * 128);
        lr.num_bm_features = bm_n;
        lr.num_mm_features = mm_n;
        lr.layer_flags = luxin::kPackV2LayerFlagBigMap | luxin::kPackV2LayerFlagMinimap;
        return lr;
    };
    luxin::LayerRecordV2 lrs[2] = {
        addLayer("surface_z12_0_0", "Surface Z12", reference,
                 static_cast<uint32_t>(bm_pts[0].size()), static_cast<uint32_t>(mm_pts[0].size())),
        addLayer("ug_cave_1", "Underground Cave", cave,
                 static_cast<uint32_t>(bm_pts[1].size()), static_cast<uint32_t>(mm_pts[1].size())),
    };
    luxin::ChunkDirRecordV2 cr {};
    cr.chunk_id = 0;
    cr.filename_str_off = addStr("chunk_0000.bin");
    cr.space_str_off = lrs[0].space_str_off;
    cr.num_bm_features = n_bm; cr.num_mm_features = n_mm;
    cr.min_x = 0.0; cr.min_y = 0.0; cr.max_x = 2400.0; cr.max_y = 2400.0;

    std::vector<float> centroid(64, 0.0f);
    centroid[0] = 1.0f;
    uint32_t bm_ivf_offs[2] = {0, n_bm};
    uint32_t mm_ivf_offs[2] = {0, n_mm};

    std::vector<uint8_t> ibuf(sizeof(luxin::IndexV2Header), 0);
    luxin::IndexV2Header ih {};
    std::memcpy(ih.magic, "LXNV2IDX", 8);
    ih.version = luxin::kPackV2BinaryVersion;
    ih.pca_dim = 64; ih.raw_dim = 128; ih.nlist = 1;
    ih.num_layers = 2; ih.num_chunks = 1; ih.num_bm_features = n_bm;
    ih.chunk_size_units = 4096; ih.q_scale = 127.0f;
    ih.flags = luxin::kPackV2IndexFlagHasMmIvf;
    ih.strings_off = appendBytes(ibuf, strings.data(), strings.size());
    ih.strings_size = strings.size();
    ih.layers_off = appendBytes(ibuf, lrs, sizeof(lrs));
    ih.chunks_off = appendBytes(ibuf, &cr, sizeof(cr));
    ih.pca_mean_off = appendBytes(ibuf, pca_mean.data(), pca_mean.size() * sizeof(float));
    ih.pca_comp_off = appendBytes(ibuf, pca_comp.data(), pca_comp.size() * sizeof(float));
    ih.ivf_centroids_off = appendBytes(ibuf, centroid.data(), centroid.size() * sizeof(float));
    ih.ivf_offsets_off = appendBytes(ibuf, bm_ivf_offs, sizeof(bm_ivf_offs));
    ih.ivf_pts_off = appendBytes(ibuf, all_bm_pts3.data(), all_bm_pts3.size() * sizeof(float));
    ih.ivf_layers_off = appendBytes(ibuf, all_bm_lay.data(), all_bm_lay.size() * sizeof(uint16_t));
    ih.ivf_desc_off = appendBytes(ibuf, all_bm_i8.data(), all_bm_i8.size());
    ih.thumbs_off = appendBytes(ibuf, thumbs.data(), thumbs.size());
    ih.thumbs_size = thumbs.size();
    pad64(ibuf);

    const uint64_t mm_ivf_off = ibuf.size();
    ibuf.resize(ibuf.size() + sizeof(luxin::MmIvfHeaderV2), 0);
    pad64(ibuf);
    luxin::MmIvfHeaderV2 mh {};
    std::memcpy(mh.magic, "LXNMMIVF", 8);
    mh.pca_dim = 64; mh.nlist = 1; mh.num_mm_features = n_mm; mh.q_scale = 127.0f;
    mh.pca_mean_off = appendBytes(ibuf, pca_mean.data(), pca_mean.size() * sizeof(float));
    mh.pca_comp_off = appendBytes(ibuf, pca_comp.data(), pca_comp.size() * sizeof(float));
    mh.centroids_off = appendBytes(ibuf, centroid.data(), centroid.size() * sizeof(float));
    mh.offsets_off = appendBytes(ibuf, mm_ivf_offs, sizeof(mm_ivf_offs));
    mh.world_xy_off = appendBytes(ibuf, all_mm_wxy.data(), all_mm_wxy.size() * sizeof(float));
    mh.layers_off = appendBytes(ibuf, all_mm_lay.data(), all_mm_lay.size() * sizeof(uint16_t));
    mh.desc_off = appendBytes(ibuf, all_mm_i8.data(), all_mm_i8.size());
    pad64(ibuf);
    std::memcpy(ibuf.data() + mm_ivf_off, &mh, sizeof(mh));

    ih.reserved[0] = mm_ivf_off;
    ih.reserved[1] = ibuf.size() - mm_ivf_off;
    ih.total_file_size = ibuf.size();
    std::memcpy(ibuf.data(), &ih, sizeof(ih));
    {
        std::ofstream out(pack_dir / "index_v2.bin", std::ios::binary);
        out.write(reinterpret_cast<const char*>(ibuf.data()), static_cast<std::streamsize>(ibuf.size()));
        REQUIRE(static_cast<bool>(out));
    }

    auto pack = luxin::PackV2::open(pack_dir.string());
    REQUIRE(pack && pack->isValid() && pack->hasMinimapIvf());

    // 1. Minimap IVF cold global search on surface over active underground cave:
    //    must find exact position via IVF AND classify floor as surface_z12_0_0 (known) via prefer_surface_from_match!
    cv::Mat mm_gray(720, 1560, CV_8UC1, cv::Scalar(20));
    const auto spec = luxin::MinimapSpec::forFrameHeight(720);
    const int cx = static_cast<int>(std::lround(spec.center_x));
    const int cy = static_cast<int>(std::lround(spec.center_y));
    const int half = 96;
    reference(cv::Rect(600 - half, 600 - half, half * 2, half * 2))
        .copyTo(mm_gray(cv::Rect(cx - half, cy - half, half * 2, half * 2)));
    cv::Mat mm_bgr;
    cv::cvtColor(mm_gray, mm_bgr, cv::COLOR_GRAY2BGR);
    const auto mm = luxin::MinimapCrop::fromBgrFrame(mm_bgr, spec);

    luxin::MinimapTrackerV2 tracker(pack, 0.75 * 720.0 / 1440.0);
    const auto p1 = tracker.update(mm, 1.0);
    REQUIRE(p1.position_mode == "pending" && p1.search_mode == "global");
    const auto f1 = tracker.update(mm, 1.5);
    REQUIRE(f1.has_position && f1.position_mode == "found");
    REQUIRE(std::abs(f1.position.x - 1200.0) < 3.0 && std::abs(f1.position.y - 1200.0) < 3.0);
    REQUIRE(f1.layer.mode == "pending");
    const auto f2 = tracker.update(mm, 2.0);
    REQUIRE(f2.has_position && f2.position_mode == "track");
    REQUIRE(f2.layer.mode == "known" && f2.layer.layer == "surface_z12_0_0");

    // 2. BigMap local search with preferred_reference="Surface Z12":
    //    must check ONLY the surface pass (local_refs_checked == 1), skipping overlapping ug_cave_1!
    cv::Mat bm_gray;
    cv::Mat tf = (cv::Mat_<double>(2, 3) << 0.9, 0.0, 180.0, 0.0, 0.9, 90.0);
    cv::warpAffine(reference, bm_gray, tf, cv::Size(1560, 720));
    cv::Mat bm_bgr;
    cv::cvtColor(bm_gray, bm_bgr, cv::COLOR_GRAY2BGR);

    luxin::BigMapRegistrationHint hint;
    hint.space = "twt702";
    hint.center_x = 1333.0;
    hint.center_y = 600.0;
    hint.scale = 0.45;
    hint.preferred_reference = "Surface Z12";
    hint.fallback_to_global = false;
    luxin::BigMapRegistrationStats st;
    const auto bg = pack->registerBigMap(bm_bgr, 1.0, &hint, &st);
    REQUIRE(bg.mode == "found" && bg.reference == "Surface Z12");
    REQUIRE(st.local_attempted && st.local_succeeded && st.local_refs_checked == 1);

    // 2b. BigMap content floor classification: surface frame -> "surface"; underground cave frame -> "ug_cave_1"
    {
        const auto cls_surf = pack->classifyBigMapLayer(bm_gray, bm_gray.size(), bg, 0);
        REQUIRE(cls_surf.mode == "surface" && cls_surf.is_surface);

        cv::Mat cave_frame;
        cv::warpAffine(cave, cave_frame, tf, cv::Size(1560, 720));
        const auto cls_cave = pack->classifyBigMapLayer(cave_frame, cave_frame.size(), bg, 0);
        REQUIRE(cls_cave.mode == "layer" && !cls_cave.is_surface && cls_cave.layer_id == "ug_cave_1");
        REQUIRE(cls_cave.layer_name == "Underground Cave");
    }

    // 3. Dense-unit dimension minimap (simulating Temple of Space kzsd2 where rel_scale ~= 0.667 < 0.8):
    //    0.5x downscaled 384x384 ref patch -> 192x192 minimap slot => scale=0.25 px/unit, rel_scale=0.667!
    {
        cv::Mat dense_gray(720, 1560, CV_8UC1, cv::Scalar(20));
        cv::Mat big_patch = reference(cv::Rect(600 - 192, 600 - 192, 384, 384));
        cv::Mat small_patch;
        cv::resize(big_patch, small_patch, cv::Size(192, 192), 0.0, 0.0, cv::INTER_AREA);
        small_patch.copyTo(dense_gray(cv::Rect(cx - half, cy - half, half * 2, half * 2)));
        cv::Mat dense_bgr;
        cv::cvtColor(dense_gray, dense_bgr, cv::COLOR_GRAY2BGR);
        const auto dense_mm = luxin::MinimapCrop::fromBgrFrame(dense_bgr, spec);

        luxin::MinimapTrackerV2 dense_tr(pack, 0.75 * 720.0 / 1440.0);
        const auto dp1 = dense_tr.update(dense_mm, 1.0);
        REQUIRE(dp1.position_mode == "pending" && dp1.search_mode == "global");
        const auto df1 = dense_tr.update(dense_mm, 1.5);
        REQUIRE(df1.has_position && df1.position_mode == "found" && df1.search_mode == "local");
        REQUIRE(std::abs(df1.position.x - 1200.0) < 4.0 && std::abs(df1.position.y - 1200.0) < 4.0);
        REQUIRE(df1.position.scale / (0.75 * 720.0 / 1440.0) < 0.75);
        const auto df2 = dense_tr.update(dense_mm, 2.0);
        REQUIRE(df2.has_position && df2.position_mode == "track" && df2.layer.mode == "known");
    }
    return 0;
}

} // namespace

int main(int argc, char** argv) {
    if (testSimdKernelsBitExact() != 0) return 1;
    REQUIRE(argc >= 2);
    const std::string cli_bin = argv[1];

#ifdef __unix__
    const std::string unique_suffix = std::to_string(static_cast<long long>(::getpid()));
#else
    const std::string unique_suffix = "0";
#endif
    const fs::path tmp_dir = fs::temp_directory_path() / ("luxin_pack_v2_baseline_test_" + unique_suffix);
    std::error_code ec;
    fs::remove_all(tmp_dir, ec);
    struct Cleanup {
        fs::path dir;
        ~Cleanup() {
            std::error_code e;
            fs::remove_all(dir, e);
        }
    } cleanup{tmp_dir};

    const cv::Mat reference = syntheticReference();
    const fs::path pack_dir = tmp_dir / "pack";
    REQUIRE(writeSyntheticPackV2(pack_dir, reference));

    // Frame 0: BigMap view (1560x720) warped from reference so global, local, and localDrift all succeed.
    cv::Mat bm_gray;
    cv::Mat transform = (cv::Mat_<double>(2, 3) << 0.9, 0.0, 180.0, 0.0, 0.9, 90.0);
    cv::warpAffine(reference, bm_gray, transform, cv::Size(1560, 720));
    cv::Mat bm_bgr;
    cv::cvtColor(bm_gray, bm_bgr, cv::COLOR_GRAY2BGR);
    const fs::path frame_bm = tmp_dir / "frame_bigmap.png";
    REQUIRE(cv::imwrite(frame_bm.string(), bm_bgr));

    // Frame 1: 1560x720 canvas with a synthetic minimap patch centered at MinimapSpec::forFrameHeight(720).
    // At height=720, unit_scale = 0.375; 1:1 ref patch has scale = 0.5 -> rel_scale = 1.333 in [0.8, 3.4].
    cv::Mat mm_gray(720, 1560, CV_8UC1, cv::Scalar(20));
    const auto spec = luxin::MinimapSpec::forFrameHeight(720);
    const int cx = static_cast<int>(std::lround(spec.center_x));
    const int cy = static_cast<int>(std::lround(spec.center_y));
    const int half = 96;
    cv::Mat patch = reference(cv::Rect(400 - half, 400 - half, half * 2, half * 2));
    patch.copyTo(mm_gray(cv::Rect(cx - half, cy - half, half * 2, half * 2)));
    cv::Mat mm_bgr;
    cv::cvtColor(mm_gray, mm_bgr, cv::COLOR_GRAY2BGR);
    const fs::path frame_mm = tmp_dir / "frame_minimap.png";
    REQUIRE(cv::imwrite(frame_mm.string(), mm_bgr));

    const fs::path timeline_path = tmp_dir / "timeline.tsv";
    writeFileText(timeline_path, "0.0\tframe_bigmap.png\n1.0\tframe_minimap.png\n");

    const fs::path golden_path = tmp_dir / "golden.tsv";

    // 1. Write golden baseline via --frames
    REQUIRE(runProcess({
        cli_bin, "--pack", pack_dir.string(),
        "--frames", frame_bm.string(), frame_mm.string(),
        "--write", golden_path.string()
    }) == 0);

    const std::string golden = readFileText(golden_path);
    REQUIRE(golden.find("0\tbigmap_global\tfound\tspace\tref\t") != std::string::npos);
    REQUIRE(golden.find("0\tbigmap_local\tfound\tspace\tref\t") != std::string::npos);
    REQUIRE(golden.find("0\tbigmap_local_drift\tfound\tspace\tref\t") != std::string::npos);
    REQUIRE(golden.find("1\tminimap_global_1\tpending\tglobal\t0\t") != std::string::npos);
    REQUIRE(golden.find("1\tminimap_global_2\tfound\tlocal\t1\tspace\t") != std::string::npos);
    REQUIRE(golden.find("1\tminimap_local\ttrack\tlocal\t1\tspace\t") != std::string::npos);

    // 2. Strict bit-exact --compare via --frames
    REQUIRE(runProcess({
        cli_bin, "--pack", pack_dir.string(),
        "--frames", frame_bm.string(), frame_mm.string(),
        "--compare", golden_path.string()
    }) == 0);

    // 3. Strict bit-exact --compare via --timeline
    REQUIRE(runProcess({
        cli_bin, "--pack", pack_dir.string(),
        "--timeline", timeline_path.string(),
        "--compare", golden_path.string()
    }) == 0);

    // 4. Breaking an integer field (inliers on bigmap_global) must fail --compare
    bool mutated = false;
    const fs::path broken_int = tmp_dir / "broken_int.tsv";
    writeFileText(broken_int, mutateField(golden, "0", "bigmap_global", 5, "999999", mutated));
    REQUIRE(mutated);
    REQUIRE(runProcess({
        cli_bin, "--pack", pack_dir.string(),
        "--frames", frame_bm.string(), frame_mm.string(),
        "--compare", broken_int.string()
    }) != 0);

    // 5. Perturbing a float (m00 on bigmap_global by +1e-5) fails strict --compare (tol=0) and passes with --tol 1e-4
    std::string orig_m00;
    {
        std::istringstream iss(golden);
        std::string line;
        while (std::getline(iss, line)) {
            if (!line.empty() && line[0] != '#') {
                auto cols = splitTabs(line);
                if (cols.size() == 15 && cols[0] == "0" && cols[1] == "bigmap_global") {
                    orig_m00 = cols[9];
                    break;
                }
            }
        }
    }
    REQUIRE(!orig_m00.empty());
    std::ostringstream perturbed;
    perturbed.imbue(std::locale::classic());
    perturbed << std::setprecision(17) << (std::stod(orig_m00) + 1e-5);
    const fs::path broken_float = tmp_dir / "broken_float.tsv";
    writeFileText(broken_float, mutateField(golden, "0", "bigmap_global", 9, perturbed.str(), mutated));
    REQUIRE(mutated);
    REQUIRE(runProcess({
        cli_bin, "--pack", pack_dir.string(),
        "--frames", frame_bm.string(), frame_mm.string(),
        "--compare", broken_float.string()
    }) != 0);
    REQUIRE(runProcess({
        cli_bin, "--pack", pack_dir.string(),
        "--frames", frame_bm.string(), frame_mm.string(),
        "--compare", broken_float.string(),
        "--tol", "1e-4"
    }) == 0);

    // 6. Breaking a minimap string field (position_mode on frame 1 minimap_local: track -> rejected) must fail --compare
    const fs::path broken_mm = tmp_dir / "broken_mm.tsv";
    writeFileText(broken_mm, mutateField(golden, "1", "minimap_local", 2, "rejected", mutated));
    REQUIRE(mutated);
    REQUIRE(runProcess({
        cli_bin, "--pack", pack_dir.string(),
        "--frames", frame_bm.string(), frame_mm.string(),
        "--compare", broken_mm.string()
    }) != 0);

    REQUIRE(testSurfaceSeamStitchingAndLayerDedup(tmp_dir, reference) == 0);
    REQUIRE(testBigMapSoftHint(pack_dir, reference) == 0);
    REQUIRE(testMmIvfSurfaceFloorAndLocalFilter(tmp_dir, reference) == 0);

    std::cout << "pack_v2_baseline tests passed\n";
    return 0;
}
