#include "luxin/bigmap_geometry.hpp"
#include "luxin/pack_v2.hpp"
#include <cassert>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <limits>
#include <thread>
#include <opencv2/features2d.hpp>
#include <opencv2/imgproc.hpp>

using namespace luxin;

#define REQUIRE(cond)                                                                          \
    do {                                                                                       \
        if (!(cond)) {                                                                         \
            std::cerr << "FAILED: " #cond " at " << __FILE__ << ":" << __LINE__ << '\n';       \
            std::exit(1);                                                                      \
        }                                                                                      \
    } while (false)

namespace {

void testRootSiftHelper() {
    cv::Mat desc = cv::Mat::zeros(3, 128, CV_32F);
    desc.at<float>(0, 0) = 1.0f;
    desc.at<float>(0, 1) = 3.0f;
    desc.at<float>(1, 0) = -5.0f;
    desc.at<float>(1, 2) = 4.0f;

    convertToRootSift(desc);
    REQUIRE(std::abs(desc.at<float>(0, 0) - 0.5f) < 1e-5f);
    REQUIRE(std::abs(desc.at<float>(0, 1) - std::sqrt(0.75f)) < 1e-5f);
    REQUIRE(std::abs(cv::norm(desc.row(0), cv::NORM_L2) - 1.0) < 1e-5);
    REQUIRE(desc.at<float>(1, 0) == 0.0f);
    REQUIRE(std::abs(desc.at<float>(1, 2) - 1.0f) < 1e-5f);
    REQUIRE(cv::checkRange(desc));
    REQUIRE(cv::norm(desc.row(2), cv::NORM_L2) == 0.0);
}

void testDedupeUprightKeypointsHelper() {
    std::vector<cv::KeyPoint> raw;
    raw.emplace_back(100.0f, 200.0f, 12.0f, 45.0f, 0.3f, 1);
    raw.emplace_back(100.0f, 200.0f, 12.0f, 180.0f, 0.8f, 1);
    raw.emplace_back(100.0f, 200.0f, 12.0f, 270.0f, 0.4f, 2);
    raw.emplace_back(150.0f, 200.0f, 12.0f, 90.0f, 0.5f, 1);

    auto out = dedupeUprightKeypoints(raw);
    REQUIRE(out.size() == 3);
    for (const auto& kp : out) {
        REQUIRE(kp.angle == 0.0f);
    }
    REQUIRE(std::abs(out[0].response - 0.8f) < 1e-6f);
    REQUIRE(out[1].octave == 2);
    REQUIRE(std::abs(out[2].pt.x - 150.0f) < 1e-5f);
}

void testBucketKeypointsWaterfillHelper() {
    const cv::Size imgSize(1560, 720);
    std::vector<cv::KeyPoint> kps;
    for (int cellY : {1, 2}) {
        for (int cellX : {1, 2}) {
            const float x = (cellX + 0.5f) * (imgSize.width / 16.0f);
            const float y = (cellY + 0.5f) * (imgSize.height / 8.0f);
            for (int r = 0; r < 40; ++r) {
                kps.emplace_back(x + 0.01f * r, y, 8.0f, 0.0f, 1.0f + r * 0.1f, 0);
            }
        }
    }

    auto fixedCap = bucketKeypoints(kps, imgSize, 16, 8, 12, 0, 0);
    REQUIRE(fixedCap.size() == 48);
    for (const auto& kp : fixedCap) {
        REQUIRE(kp.response >= 3.79f);
    }

    auto waterfill = bucketKeypoints(kps, imgSize, 16, 8, 12, 120, 48);
    REQUIRE(waterfill.size() == 120);
}

void testStage3PresetsAndMinimapIsolation(const cv::Mat& reference, const std::shared_ptr<LayerReference>& ref) {
    cv::Mat frame3120;
    cv::Mat transform3120 = (cv::Mat_<double>(2, 3) << 1.8, 0, 360, 0, 1.8, 80);
    cv::warpAffine(reference, frame3120, transform3120, cv::Size(3120, 1440));

    BigMapRegistrationStats stLegacy, st720, st540, st360;
    auto gLegacy = registerBigMapWithConfig(frame3120, {ref}, 1.0, BigMapRegistrationConfig::legacy1440(), &stLegacy);
    auto g720 = registerBigMapWithConfig(frame3120, {ref}, 2.0, BigMapRegistrationConfig::vnext720(), &st720);
    auto g540 = registerBigMapWithConfig(frame3120, {ref}, 3.0, BigMapRegistrationConfig::vnext540(), &st540);
    auto g360 = registerBigMapWithConfig(frame3120, {ref}, 4.0, BigMapRegistrationConfig::vnext360(), &st360);

    REQUIRE(gLegacy.mode == "found" && g720.mode == "found" && g540.mode == "found" && g360.mode == "found");
    REQUIRE(equivalentBigMapGeometry(gLegacy, g720));
    REQUIRE(equivalentBigMapGeometry(gLegacy, g540));
    REQUIRE(equivalentBigMapGeometry(gLegacy, g360));
    REQUIRE(stLegacy.extraction_height == 1440);
    REQUIRE(st720.extraction_height == 720);
    REQUIRE(st540.extraction_height == 540);
    REQUIRE(st360.extraction_height == 360);
    REQUIRE(st540.query_features < stLegacy.query_features);
    REQUIRE(st720.query_features < stLegacy.query_features);
    REQUIRE(ref->bigMapFeatureCount() > 0 && ref->standardFeatureCount() >= ref->bigMapFeatureCount());

    // Ensure minimap SplitTracker standard descriptors remain intact after prepareBigMapIndex().
    cv::Mat cropGray = reference(cv::Rect(200, 150, 220, 220)).clone();
    cv::Mat cropMask(220, 220, CV_8UC1, cv::Scalar(255));
    MinimapCrop mm = MinimapCrop::fromGrayCrop(cropGray, cropMask, 110.0, 110.0, 1.0);
    std::vector<cv::KeyPoint> mkps;
    cv::Mat mdesc;
    cv::SIFT::create(0, 3, 0.02)->detectAndCompute(mm.gray, mm.mask, mkps, mdesc);
    std::vector<cv::Point2f> mpts;
    mpts.reserve(mkps.size());
    for (const auto& kp : mkps) mpts.push_back(kp.pt);
    Registration mreg;
    REQUIRE(ref->registerQuery(
        mpts, mdesc, mm, 1.0, nullptr, 0.0, mreg, 0.4, 2.0,
        ReferenceFeatureSpace::StandardSift, RansacErrorSpace::ReferenceMapUnits
    ));
    REQUIRE(std::hypot(mreg.x - (1000.0 + 310.0 * 2.0), mreg.y - (-400.0 + 260.0 * 2.0)) < 2.0);
}

void testCoarseEightUnitsPerPxFrameRansac() {
    cv::Mat coarseRef(400, 600, CV_8UC1);
    cv::randu(coarseRef, 0, 255);
    cv::GaussianBlur(coarseRef, coarseRef, cv::Size(3, 3), 0.9);
    for (int i = 0; i < 40; ++i) {
        cv::line(coarseRef, cv::Point((i * 73) % 600, (i * 29) % 400),
                 cv::Point((i * 137 + 90) % 600, (i * 83 + 50) % 400), (i * 53) % 255, 2, cv::LINE_AA);
    }
    cv::Mat mask(coarseRef.size(), CV_8UC1, cv::Scalar(255));
    auto coarse = std::make_shared<LayerReference>("coarse", "world", "base", coarseRef, mask, mask, 8.0, 0.0, 0.0);

    cv::Mat coarseFrame;
    cv::Mat T = (cv::Mat_<double>(2, 3) << 2.5, 0.0, 60.0, 0.0, 2.5, -40.0);
    cv::warpAffine(coarseRef, coarseFrame, T, cv::Size(1560, 720));
    auto g = registerBigMapWithConfig(coarseFrame, {coarse}, 1.0, BigMapRegistrationConfig::vnext540());
    REQUIRE(g.mode == "found");
    REQUIRE(std::abs(g.matrix.at<double>(0, 0) - (2.5 / 8.0)) < 0.01);
}

void testMultithreadedLayerReference(const cv::Mat& reference) {
    cv::Mat mask(reference.size(), CV_8UC1, cv::Scalar(255));
    auto fresh = std::make_shared<LayerReference>("mt", "space", "surface", reference, mask, mask, 2.0, 1000.0, -400.0);
    cv::Mat frame3120;
    cv::Mat T = (cv::Mat_<double>(2, 3) << 1.8, 0, 360, 0, 1.8, 80);
    cv::warpAffine(reference, frame3120, T, cv::Size(3120, 1440));

    cv::Mat cropGray = reference(cv::Rect(200, 150, 220, 220)).clone();
    cv::Mat cropMask(220, 220, CV_8UC1, cv::Scalar(255));
    MinimapCrop mm = MinimapCrop::fromGrayCrop(cropGray, cropMask, 110.0, 110.0, 1.0);
    std::vector<cv::KeyPoint> mkps;
    cv::Mat mdesc;
    cv::SIFT::create(0, 3, 0.02)->detectAndCompute(mm.gray, mm.mask, mkps, mdesc);
    std::vector<cv::Point2f> mpts;
    for (const auto& kp : mkps) mpts.push_back(kp.pt);

    std::thread t1([&]() {
        for (int i = 0; i < 4; ++i) {
            REQUIRE(registerBigMap(frame3120, {fresh}, 1.0 + i).mode == "found");
        }
    });
    std::thread t2([&]() {
        for (int i = 0; i < 4; ++i) {
            REQUIRE(registerBigMap(frame3120, {fresh}, 10.0 + i).mode == "found");
        }
    });
    std::thread t3([&]() {
        for (int i = 0; i < 4; ++i) {
            Registration mreg;
            REQUIRE(fresh->registerQuery(
                mpts, mdesc, mm, 1.0, nullptr, 0.0, mreg, 0.4, 2.0,
                ReferenceFeatureSpace::StandardSift, RansacErrorSpace::ReferenceMapUnits
            ));
        }
    });
    t1.join();
    t2.join();
    t3.join();
}

void testStage4LocalHintSearch(const cv::Mat& reference, const std::shared_ptr<LayerReference>& ref) {
    cv::Mat frame3120;
    cv::Mat T = (cv::Mat_<double>(2, 3) << 1.8, 0.0, 360.0, 0.0, 1.8, 80.0);
    cv::warpAffine(reference, frame3120, T, cv::Size(3120, 1440));

    BigMapRegistrationStats stGlobal;
    auto gGlobal = registerBigMapWithConfig(frame3120, {ref}, 1.0, BigMapRegistrationConfig::vnext540(), &stGlobal);
    REQUIRE(gGlobal.mode == "found");
    REQUIRE(!stGlobal.local_attempted && !stGlobal.local_succeeded && !stGlobal.global_fallback);
    REQUIRE(stGlobal.global_refs_checked == 1);

    cv::Mat inv;
    cv::invertAffineTransform(gGlobal.matrix, inv);
    const double cx = inv.at<double>(0, 0) * 1560.0 + inv.at<double>(0, 1) * 720.0 + inv.at<double>(0, 2);
    const double cy = inv.at<double>(1, 0) * 1560.0 + inv.at<double>(1, 1) * 720.0 + inv.at<double>(1, 2);
    const double scale = std::hypot(gGlobal.matrix.at<double>(0, 0), gGlobal.matrix.at<double>(1, 0));

    cv::Mat mask(reference.size(), CV_8UC1, cv::Scalar(255));
    // Distant tile in the same space + identical appearance in another space (global would be ambiguous!).
    auto distant = std::make_shared<LayerReference>("distant", "space", "surface", reference, mask, mask, 2.0, 20000.0, 20000.0);
    auto otherSpace = std::make_shared<LayerReference>("other", "other_space", "surface", reference, mask, mask, 2.0, 1000.0, -400.0);
    const std::vector<std::shared_ptr<LayerReference>> multiRefs{otherSpace, ref, distant};

    // 1. Exact hint prunes both distant same-space ref and wrong-space ref.
    BigMapRegistrationHint hint;
    hint.space = "space";
    hint.center_x = cx;
    hint.center_y = cy;
    hint.scale = scale;

    BigMapRegistrationStats stLocal;
    auto gLocal = registerBigMapWithConfig(frame3120, multiRefs, 2.0, BigMapRegistrationConfig::vnext540(), &stLocal, &hint);
    REQUIRE(gLocal.mode == "found");
    REQUIRE(gLocal.space == "space" && gLocal.reference == "test");
    REQUIRE(stLocal.local_attempted && stLocal.local_succeeded && !stLocal.global_fallback);
    REQUIRE(stLocal.local_refs_checked == 1 && stLocal.global_refs_checked == 0);
    REQUIRE(equivalentBigMapGeometry(gGlobal, gLocal));

    // 2. Drifted pose + scale within +-1.5 octaves still succeeds locally.
    BigMapRegistrationHint drifted = hint;
    drifted.center_x += 120.0;
    drifted.center_y -= 90.0;
    drifted.scale *= 1.35;
    BigMapRegistrationStats stDrifted;
    auto gDrifted = registerBigMapWithConfig(frame3120, multiRefs, 3.0, BigMapRegistrationConfig::vnext540(), &stDrifted, &drifted);
    REQUIRE(gDrifted.mode == "found" && stDrifted.local_attempted && stDrifted.local_succeeded && !stDrifted.global_fallback);
    REQUIRE(equivalentBigMapGeometry(gGlobal, gDrifted));

    // 3. Scale outside +-1.5 octaves (4x off) fails local; reuses features for global fallback when allowed.
    BigMapRegistrationHint badScale = hint;
    badScale.scale = scale * 4.0;
    badScale.fallback_to_global = false;
    BigMapRegistrationStats stNoFallback;
    auto gNoFallback = registerBigMapWithConfig(frame3120, {ref}, 4.0, BigMapRegistrationConfig::vnext540(), &stNoFallback, &badScale);
    REQUIRE(gNoFallback.mode == "rejected");
    REQUIRE(stNoFallback.local_attempted && !stNoFallback.local_succeeded && !stNoFallback.global_fallback);

    badScale.fallback_to_global = true;
    BigMapRegistrationStats stScaleFallback;
    auto gScaleFallback = registerBigMapWithConfig(frame3120, {ref}, 5.0, BigMapRegistrationConfig::vnext540(), &stScaleFallback, &badScale);
    REQUIRE(gScaleFallback.mode == "found");
    REQUIRE(stScaleFallback.local_attempted && !stScaleFallback.local_succeeded && stScaleFallback.global_fallback);
    REQUIRE(stScaleFallback.local_refs_checked == 1 && stScaleFallback.global_refs_checked == 1);
    REQUIRE(equivalentBigMapGeometry(gGlobal, gScaleFallback));

    // 4. Wrong-position hint falls back to global and checks all references.
    BigMapRegistrationHint offMap = hint;
    offMap.center_x = 20500.0;
    offMap.center_y = 20500.0;
    // Use a separate appearance for the distant tile or test against {ref, wrongPosOther} without ambiguity:
    cv::Mat blankRef(reference.size(), CV_8UC1, cv::Scalar(128));
    auto blankDist = std::make_shared<LayerReference>("blank_dist", "space", "surface", blankRef, mask, mask, 2.0, 20000.0, 20000.0);
    BigMapRegistrationStats stPosFallback;
    auto gPosFallback = registerBigMapWithConfig(frame3120, {ref, blankDist}, 6.0, BigMapRegistrationConfig::vnext540(), &stPosFallback, &offMap);
    REQUIRE(gPosFallback.mode == "found" && gPosFallback.reference == "test");
    REQUIRE(stPosFallback.local_attempted && !stPosFallback.local_succeeded && stPosFallback.global_fallback);
    REQUIRE(stPosFallback.local_refs_checked == 1 && stPosFallback.global_refs_checked == 2);
    REQUIRE(equivalentBigMapGeometry(gGlobal, gPosFallback));

    // 5. Concurrent local-hinted and global searches on the same LayerReference.
    std::thread tl1([&]() {
        for (int i = 0; i < 4; ++i) {
            BigMapRegistrationStats st;
            auto g = registerBigMapWithConfig(frame3120, multiRefs, 10.0 + i, BigMapRegistrationConfig::vnext540(), &st, &hint);
            REQUIRE(g.mode == "found" && st.local_succeeded);
        }
    });
    std::thread tl2([&]() {
        for (int i = 0; i < 4; ++i) {
            REQUIRE(registerBigMap(frame3120, {ref}, 20.0 + i).mode == "found");
        }
    });
    tl1.join();
    tl2.join();
}

} // namespace

int main() {
    const cv::Size qualityFrame(2000, 1440);
    assert(bigMapGeometryQualityAccepted(12, 40, 2.5, 14400, 288000, qualityFrame));
    assert(!bigMapGeometryQualityAccepted(11, 40, 2.5, 14400, 288000, qualityFrame));
    assert(!bigMapGeometryQualityAccepted(12, 41, 2.5, 14400, 288000, qualityFrame));
    assert(!bigMapGeometryQualityAccepted(12, 40, 2.501, 14400, 288000, qualityFrame));
    assert(!bigMapGeometryQualityAccepted(12, 40, 2.5, 14399, 200000, qualityFrame));
    assert(!bigMapGeometryQualityAccepted(12, 40, 2.5, 14400, 288001, qualityFrame));
    assert(!bigMapGeometryQualityAccepted(12, 40, 0, 14400, 0, qualityFrame));
    assert(!bigMapGeometryQualityAccepted(12, 40, std::numeric_limits<double>::quiet_NaN(), 14400, 288000, qualityFrame));
    cv::setNumThreads(1);
    cv::setRNGSeed(42);
    cv::Mat reference(720, 1100, CV_8UC1);
    cv::randu(reference, 0, 255);
    cv::GaussianBlur(reference, reference, cv::Size(5, 5), 1.0);
    cv::Mat mask(reference.size(), CV_8UC1, cv::Scalar(255));
    auto ref = std::make_shared<LayerReference>("test", "space", "surface", reference, mask, mask, 2.0, 1000, -400);
    const cv::Size size(1560, 720);
    cv::Mat image;
    cv::Mat transform = (cv::Mat_<double>(2, 3) << 0.9, 0, 180, 0, 0.9, 40);
    cv::warpAffine(reference, image, transform, size);
    auto g = registerBigMap(image, {ref}, 12.5);
    assert(g.mode == "found");
    assert(g.space == "space" && g.frame_width == 1560 && g.timestamp_seconds == 12.5);
    assert(g.inliers >= 12 && g.support >= 0.1);
    for (const auto& p : std::vector<cv::Point2d>{{1100, -200}, {1800, 400}, {2500, 700}}) {
        double x = g.matrix.at<double>(0, 0) * p.x + g.matrix.at<double>(0, 1) * p.y + g.matrix.at<double>(0, 2);
        double y = g.matrix.at<double>(1, 0) * p.x + g.matrix.at<double>(1, 1) * p.y + g.matrix.at<double>(1, 2);
        assert(std::hypot(x - (0.45 * (p.x - 1000) + 180), y - (0.45 * (p.y + 400) + 40)) < 2.0);
    }
    // Same appearance in different coordinate spaces must not select one arbitrarily.
    auto other = std::make_shared<LayerReference>("other", "other_space", "surface", reference, mask, mask, 2, 1000, -400);
    assert(registerBigMap(image, {ref, other}, 1).mode == "ambiguous");
    auto shifted = std::make_shared<LayerReference>("shifted", "space", "shifted", reference, mask, mask, 2, 1500, -400);
    assert(registerBigMap(image, {ref, shifted}, 1).mode == "ambiguous");
    // Equivalent references for different floors do not imply floor knowledge or ambiguity.
    auto floor = std::make_shared<LayerReference>("floor", "space", "UG1", reference, mask, mask, 2, 1000, -400);
    assert(registerBigMap(image, {ref, floor}, 1).mode == "found");
    assert(registerBigMap(cv::Mat(size, CV_8UC1, cv::Scalar(0)), {ref}, 1).mode == "rejected");
    assert(registerBigMap(image, {}, 1).mode == "rejected");
    cv::Mat emptyMask = cv::Mat::zeros(reference.size(), CV_8UC1);
    auto noContext = std::make_shared<LayerReference>("empty", "space", "surface", reference, emptyMask, emptyMask, 2, 1000, -400);
    assert(registerBigMap(image, {noContext}, 1).mode == "rejected");
    assert(registerBigMap(image, {ref}, -1).mode == "rejected");
    assert(registerBigMap(cv::Mat(), {ref}, 1).mode == "rejected");
    assert(registerBigMap(cv::Mat(size, CV_8UC4), {ref}, 1).mode == "rejected");
    cv::Mat colour;
    cv::cvtColor(image, colour, cv::COLOR_GRAY2BGR);
    assert(registerBigMap(colour, {ref}, 1).mode == "found");
    auto ui = bigMapGeometryMask(size);
    assert(ui.at<uchar>(100, 1400) == 0); // potential side panel
    assert(ui.at<uchar>(280, 100) == 0); // zoom slider
    assert(ui.at<uchar>(400, 700) == 255);
    // Fewer than twelve spatially unique matches must not produce a registration.
    cv::Mat tinyPatch(size, CV_8UC1, cv::Scalar(0));
    image(cv::Rect(650, 400, 10, 10)).copyTo(tinyPatch(cv::Rect(650, 400, 10, 10)));
    assert(registerBigMap(tinyPatch, {ref}, 1).mode == "rejected");
    // Even a perfectly matching reference only inside UI must not localize the map.
    cv::Mat uiOnly(size, CV_8UC1, cv::Scalar(0));
    image.copyTo(uiOnly, ui == 0);
    assert(registerBigMap(uiOnly, {ref}, 1).mode == "rejected");
    cv::Mat rotated;
    cv::warpAffine(reference, rotated, cv::getRotationMatrix2D(cv::Point2f(500, 360), 10, 1), size);
    assert(registerBigMap(rotated, {ref}, 1).mode == "rejected");
    // Exercise extraction downscaling and conversion back to original frame pixels.
    cv::Mat large;
    cv::resize(image, large, cv::Size(4680, 2160));
    auto big = registerBigMap(large, {ref}, 2);
    assert(big.mode == "found");
    assert(std::abs(big.matrix.at<double>(0, 0) - 1.35) < 0.01);
    assert(std::abs(big.matrix.at<double>(0, 2) - (540 - 1350)) < 3);
    cv::Mat odd;
    cv::resize(image, odd, cv::Size(3121, 1441));
    auto oddGeometry = registerBigMap(odd, {ref}, 2);
    assert(oddGeometry.mode == "found");
    assert(std::abs(oddGeometry.matrix.at<double>(0, 0) - 0.45 * 3121 / 1560) < 0.01);
    cv::Mat zoomed;
    cv::Mat zoomTransform = (cv::Mat_<double>(2, 3) << 1.4, 0, -200, 0, 1.4, -100);
    cv::warpAffine(reference, zoomed, zoomTransform, size);
    auto zoom = registerBigMap(zoomed, {ref}, 3);
    assert(zoom.mode == "found");
    assert(std::abs(zoom.matrix.at<double>(0, 0) - 0.7) < 0.01);

    testRootSiftHelper();
    testDedupeUprightKeypointsHelper();
    testBucketKeypointsWaterfillHelper();
    testStage3PresetsAndMinimapIsolation(reference, ref);
    testCoarseEightUnitsPerPxFrameRansac();
    testMultithreadedLayerReference(reference);
    testStage4LocalHintSearch(reference, ref);

    // Stage 6: Binary Pack v2 mmap + IVF/Hough global + spatial-chunk local + MinimapTrackerV2
    {
        namespace fs = std::filesystem;
        const fs::path tmp_dir = fs::temp_directory_path() / "luxin_pack_v2_unit_test";
        fs::remove_all(tmp_dir);
        fs::create_directories(tmp_dir);

        // Corrupt / missing file must safely return nullptr
        REQUIRE(PackV2::open(tmp_dir.string()) == nullptr);
        {
            std::ofstream bad(tmp_dir / "index_v2.bin", std::ios::binary);
            bad.write("BADMAGIC", 8);
        }
        REQUIRE(PackV2::open(tmp_dir.string()) == nullptr);

        // Extract upright RootSIFT (bigmap) and standard SIFT (minimap) from synthetic reference (upp=2, origin=(1000,-400))
        auto sift = cv::SIFT::create(0, 3, 0.02);
        std::vector<cv::KeyPoint> raw_kps;
        sift->detect(reference, raw_kps, mask);
        auto ukps = dedupeUprightKeypoints(raw_kps);
        cv::Mat bm_desc128;
        sift->compute(reference, ukps, bm_desc128);
        convertToRootSift(bm_desc128);

        std::vector<cv::KeyPoint> mm_kps;
        cv::Mat mm_desc128;
        sift->detectAndCompute(reference, mask, mm_kps, mm_desc128);
        REQUIRE(ukps.size() >= 100 && mm_kps.size() >= 100);

        // Simple deterministic projection: first 64 components of RootSIFT, unit-L2 normalized, int8 quantized.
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

        // Write chunk_0000.bin
        std::vector<uint8_t> cbuf(sizeof(ChunkV2Header), 0);
        ChunkV2Header ch {};
        std::memcpy(ch.magic, "LXNV2CHK", 8);
        ch.version = kPackV2BinaryVersion;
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
            std::ofstream out(tmp_dir / "chunk_0000.bin", std::ios::binary);
            out.write(reinterpret_cast<const char*>(cbuf.data()), static_cast<std::streamsize>(cbuf.size()));
        }

        // Write index_v2.bin (nlist=1)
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

        LayerRecordV2 lr {};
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
        lr.layer_flags = kPackV2LayerFlagBigMap | kPackV2LayerFlagMinimap;

        ChunkDirRecordV2 cr {};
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

        std::vector<uint8_t> ibuf(sizeof(IndexV2Header), 0);
        IndexV2Header ih {};
        std::memcpy(ih.magic, "LXNV2IDX", 8);
        ih.version = kPackV2BinaryVersion;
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
            std::ofstream out(tmp_dir / "index_v2.bin", std::ios::binary);
            out.write(reinterpret_cast<const char*>(ibuf.data()), static_cast<std::streamsize>(ibuf.size()));
        }

        auto pack = PackV2::open(tmp_dir.string());
        REQUIRE(pack != nullptr && pack->isValid());
        REQUIRE(pack->layerCount() == 1 && pack->chunkCount() == 1);

        // 1. Global IVF + 1-pt Hough + spatial chunk verify
        BigMapRegistrationStats g_stats;
        auto g_res = pack->registerBigMap(image, 5.0, nullptr, &g_stats);
        REQUIRE(g_res.mode == "found");
        REQUIRE(g_res.space == "space");
        REQUIRE(std::abs(g_res.matrix.at<double>(0, 0) - 0.45) < 0.01);
        REQUIRE(std::abs(g_res.matrix.at<double>(0, 2) - (180.0 - 450.0)) < 4.0);
        REQUIRE(g_stats.hough_hyps >= 1);
        REQUIRE(g_stats.global_refs_checked >= 1);
        REQUIRE(g_stats.chunks_checked >= 1);
        REQUIRE(g_stats.ref_features_checked >= 12);
        REQUIRE(g_stats.chunk_gather_ms >= 0.0);
        REQUIRE(g_stats.verify_match_ms >= 0.0);
        REQUIRE(g_stats.verify_mask_ms > 0.0);
        REQUIRE(g_stats.validation_ms >= g_stats.verify_mask_ms * 0.5);

        // 2. Local hint search via spatial chunks (no global fallback)
        BigMapRegistrationHint hint;
        hint.space = "space";
        hint.center_x = 1000.0 + (780.0 - 180.0) / 0.9 * 2.0;
        hint.center_y = -400.0 + (360.0 - 90.0) / 0.9 * 2.0;
        hint.scale = 0.45;
        BigMapRegistrationStats l_stats;
        auto l_res = pack->registerBigMap(image, 6.0, &hint, &l_stats);
        REQUIRE(l_res.mode == "found");
        REQUIRE(l_stats.local_attempted && l_stats.local_succeeded && !l_stats.global_fallback);
        REQUIRE(l_stats.local_refs_checked == 1);
        REQUIRE(l_stats.chunks_checked >= 1);
        REQUIRE(l_stats.ref_features_checked >= 12);
        REQUIRE(l_stats.verify_mask_ms > 0.0);
        REQUIRE(l_stats.validation_ms > 0.0);

        // 3. MinimapTrackerV2 backed by spatial chunk uint8[128] SIFT
        MinimapTrackerV2 mm_tracker(pack, 0.5);
        cv::Mat mm_crop_gray = reference(cv::Rect(300, 300, 180, 180)).clone();
        cv::Mat mm_ring = cv::Mat::zeros(180, 180, CV_8UC1);
        cv::circle(mm_ring, cv::Point(90, 90), 82, cv::Scalar(255), -1);
        cv::circle(mm_ring, cv::Point(90, 90), 14, cv::Scalar(0), -1);
        MinimapCrop mm = MinimapCrop::fromGrayCrop(mm_crop_gray, mm_ring, 90.0, 90.0, 1.0);
        auto s1 = mm_tracker.update(mm, 0.0);
        REQUIRE(!s1.has_position && s1.position_mode == "pending" && s1.search_mode == "global");
        REQUIRE(s1.query_features > 0 && s1.ref_features_checked >= 6 && s1.chunks_checked == 1 && s1.layers_checked == 1);
        REQUIRE(s1.features_ms >= 0.0 && s1.match_ms >= 0.0);
        auto s2 = mm_tracker.update(mm, 0.5);
        REQUIRE(s2.has_position && s2.position_mode == "found" && s2.search_mode == "local");
        REQUIRE(s2.query_features > 0 && s2.ref_features_checked >= 6 && s2.chunks_checked == 1 && s2.layers_checked == 1);
        // ref center (390, 390) -> Kongying (1000 + 390*2, -400 + 390*2) = (1780, 380)
        REQUIRE(std::abs(s2.position.x - 1780.0) < 3.0);
        REQUIRE(std::abs(s2.position.y - 380.0) < 3.0);
        auto s3 = mm_tracker.update(mm, 1.0);
        REQUIRE(s3.has_position && s3.position_mode == "track" && s3.search_mode == "local");
        REQUIRE(s3.query_features > 0 && s3.ref_features_checked >= 6 && s3.chunks_checked == 1 && s3.layers_checked == 1);
        REQUIRE(s3.overlayReady());

        // Soft hint survives reset() on same location: pending(local) -> found(local), no global scan.
        mm_tracker.reset();
        auto sr1 = mm_tracker.update(mm, 10.0);
        REQUIRE(!sr1.has_position && sr1.position_mode == "pending" && sr1.search_mode == "local");
        auto sr2 = mm_tracker.update(mm, 10.5);
        REQUIRE(sr2.has_position && sr2.position_mode == "found" && sr2.search_mode == "local");
        REQUIRE(std::abs(sr2.position.x - 1780.0) < 3.0);
        REQUIRE(std::abs(sr2.position.y - 380.0) < 3.0);

        // Soft hint after reset() + teleport to distant location: local_fallback -> pending -> found(local).
        cv::Mat tp_crop_gray = reference(cv::Rect(760, 440, 180, 180)).clone();
        MinimapCrop mm_tp = MinimapCrop::fromGrayCrop(tp_crop_gray, mm_ring, 90.0, 90.0, 1.0);
        mm_tracker.reset();
        auto tp1 = mm_tracker.update(mm_tp, 20.0);
        REQUIRE(!tp1.has_position && tp1.position_mode == "pending" && tp1.search_mode == "local_fallback");
        auto tp2 = mm_tracker.update(mm_tp, 20.5);
        REQUIRE(tp2.has_position && tp2.position_mode == "found" && tp2.search_mode == "local");
        // ref center (850, 530) -> Kongying (1000 + 850*2, -400 + 530*2) = (2700, 660)
        REQUIRE(std::abs(tp2.position.x - 2700.0) < 3.0);
        REQUIRE(std::abs(tp2.position.y - 660.0) < 3.0);

        // Soft hint expires after > 120s: goes directly to global search.
        mm_tracker.reset();
        auto exp1 = mm_tracker.update(mm_tp, 150.0);
        REQUIRE(!exp1.has_position && exp1.position_mode == "pending" && exp1.search_mode == "global");

        fs::remove_all(tmp_dir);
    }

    std::cout << "big-map geometry tests passed\n";
}
