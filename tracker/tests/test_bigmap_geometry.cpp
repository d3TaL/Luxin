#include "luxin/bigmap_geometry.hpp"
#include <cassert>
#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <thread>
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

    std::cout << "big-map geometry tests passed\n";
}
