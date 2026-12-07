#include "luxin/split_tracker.hpp"
#include "luxin/bigmap_detector.hpp"
#include "luxin/bigmap_geometry.hpp"
#include "luxin/bigmap_session.hpp"
#include "luxin/bigmap_motion.hpp"
#include "luxin/pack_v2.hpp"
#include "motion_rgba.hpp"
#include "motion_ui_guard.hpp"

#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <limits>
#include <iomanip>
#include <locale>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LuxinTrackerJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "LuxinTrackerJNI", __VA_ARGS__)

namespace {

struct NativeTrackerContext {
    std::mutex mutex;
    std::vector<std::shared_ptr<luxin::LayerReference>> models;
    std::shared_ptr<luxin::PackV2> pack_v2;
    std::unique_ptr<luxin::SplitTracker> tracker;
    std::unique_ptr<luxin::MinimapTrackerV2> minimap_v2;
    luxin::BigMapSession bigmap{luxin::registerBigMap};
    luxin::BigMapMotionSession motion;
    luxin::motion::MotionUiGuard motion_ui;
    double unit_scale_override = 0.0;
    double unit_scale = 0.75;
    int frame_width = 0;
    int frame_height = 0;
    luxin::MinimapSpec last_spec;
    struct PendingBigMapHint {
        bool valid = false;
        std::string space;
        double x = 0.0;
        double y = 0.0;
        double radius = 0.0;
        double timestamp_s = 0.0;
    } pending_bigmap_hint;
};

void recordBigMapSoftHint(NativeTrackerContext* ctx, const luxin::BigMapGeometry& g) {
    if (!ctx || g.mode != "found" || g.space.empty() ||
        g.frame_width <= 0 || g.frame_height <= 0 ||
        g.matrix.empty() || g.matrix.rows != 2 || g.matrix.cols != 3 ||
        g.matrix.type() != CV_64F || !cv::checkRange(g.matrix)) {
        return;
    }
    const double scale = std::hypot(g.matrix.at<double>(0, 0), g.matrix.at<double>(1, 0));
    if (!std::isfinite(scale) || scale <= 1e-6) return;
    cv::Mat inv;
    cv::invertAffineTransform(g.matrix, inv);
    if (inv.empty() || !cv::checkRange(inv)) return;
    const double px = g.frame_width * 0.5;
    const double py = g.frame_height * 0.5;
    const double cx = inv.at<double>(0, 0) * px + inv.at<double>(0, 1) * py + inv.at<double>(0, 2);
    const double cy = inv.at<double>(1, 0) * px + inv.at<double>(1, 1) * py + inv.at<double>(1, 2);
    const double half_diag = 0.5 * std::hypot(static_cast<double>(g.frame_width), static_cast<double>(g.frame_height)) / scale;
    if (!std::isfinite(cx) || !std::isfinite(cy) || !std::isfinite(half_diag) || !std::isfinite(g.timestamp_seconds)) {
        return;
    }
    const double radius = std::clamp(half_diag, 250.0, 1600.0);
    ctx->pending_bigmap_hint = NativeTrackerContext::PendingBigMapHint{
        true, g.space, cx, cy, radius, g.timestamp_seconds
    };
    if (ctx->minimap_v2) {
        ctx->minimap_v2->setBigMapSoftHint(g.space, cx, cy, radius, g.timestamp_seconds);
    }
}

// Match fromBgrFrame's padded crop, before any potentially overflowing integer casts.
bool validCrop(const luxin::MinimapSpec& spec, int width, int height) {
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

void ensureOpenCvThreadLimit() {
    static std::once_flag once;
    std::call_once(once, []() { cv::setNumThreads(1); });
}

struct BitmapPixelGuard {
    JNIEnv* env = nullptr;
    jobject bitmap = nullptr;
    bool locked = false;
    ~BitmapPixelGuard() {
        if (locked && env && bitmap) {
            AndroidBitmap_unlockPixels(env, bitmap);
        }
    }
};

bool bitmapToBgrMat(JNIEnv* env, jobject bitmap, cv::Mat& out_bgr) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) {
        return false;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return false;
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) {
        return false;
    }
    try {
        cv::Mat rgba(static_cast<int>(info.height), static_cast<int>(info.width), CV_8UC4, pixels, info.stride);
        cv::cvtColor(rgba, out_bgr, cv::COLOR_RGBA2BGR);
    } catch (...) {
        AndroidBitmap_unlockPixels(env, bitmap);
        throw;
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return true;
}

std::string jstringToStd(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    std::string res(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(jstr, chars);
    return res;
}

std::string jsonString(const std::string& text) {
    std::ostringstream out;
    out << '"';
    for (unsigned char c : text) {
        if (c == '"' || c == '\\') out << '\\' << c;
        else if (c < 0x20) out << "\\u" << std::hex << std::setw(4) << std::setfill('0') << int(c) << std::dec;
        else out << c;
    }
    out << '"';
    return out.str();
}

using DiagnosticClock = std::chrono::steady_clock;

double diagnosticMs(DiagnosticClock::time_point start) noexcept {
    return std::chrono::duration<double, std::milli>(DiagnosticClock::now() - start).count();
}

struct BigMapLogContext {
    double timestamp;
    int width;
    int height;
    double conversion_ms;
};

// Log only scalar quality/timing data. Never log pixels, reference paths, or JSON.
void logBigMapDiagnostics(const luxin::BigMapSessionResult& result,
    const BigMapLogContext& context, const char* stage, double session_ms = -1.0) noexcept {
    const auto& f = result.follow;
    LOGI("BigMap stage=%s ts=%.9f frame=%dx%d phase=%s mode=%s absolute=%d throttled=%d "
        "reset=%s anchorExpired=%d anchorAgeS=%.3f gapS=%.3f sinceAttemptS=%.3f "
        "follow=%s sparseOk=%d suspended=%d suspendedStill=%d followMs=%.1f movementPx=%.3f stable=%d convertMs=%.1f "
        "features=%.1f match=%.1f validate=%.1f ms keypoints=%d sessionMs=%.1f "
        "settle=%s settleMovementPx=%.3f settleStill=%d settleSpanS=%.3f settleMs=%.1f refresh=%s measuredMotion=%d "
        "tolerated=%d",
        stage, context.timestamp, context.width, context.height, result.phase.c_str(),
        result.geometry.mode.c_str(), result.absolute_attempted, result.absolute_throttled,
        result.reset_reason, result.anchor_expired, result.anchor_age_seconds,
        result.observation_gap_seconds, result.since_attempt_seconds, f.outcome,
        f.geometry_accepted, result.appearance_suspended, result.suspended_still_frames,
        result.follow_ms, result.movement_px, result.stable_frames, context.conversion_ms,
        result.registration.features_ms, result.registration.matching_ms,
        result.registration.validation_ms, result.registration.query_features, session_ms,
        result.acquisition_follow.outcome, result.acquisition_movement_px,
        result.acquisition_still_frames, result.acquisition_still_seconds, result.acquisition_follow_ms,
        result.refresh, result.measured_motion, result.appearance_tolerated);
    if (f.current_keypoints < 0) return; // follow was not attempted
    LOGI("BigMapFollow stage=%s ts=%.9f outcome=%s work=%dx%d kp=%d/%d desc=%d/%d "
        "matches=%d inliers=%d ratio=%.5f grid=%d errorPx=%.4f scale=%.5f angleDeg=%.4f "
        "hullFrac=%.5f overlap=%d overlapFrac=%.5f denseChanged=%d denseFrac=%.5f "
        "tilesVisited=%d worstVisitedTile=%d,%d,%d,%d tileChanged=%d tileValid=%d tileFrac=%.5f pixelOutcome=%s",
        stage, context.timestamp, f.outcome, f.working_size.width, f.working_size.height,
        f.anchor_keypoints, f.current_keypoints, f.anchor_descriptors, f.current_descriptors,
        f.matches, f.inliers, f.inlier_ratio, f.grid_cells, f.mean_error_px, f.scale, f.angle_degrees,
        f.hull_fraction, f.overlap_pixels, f.overlap_fraction, f.changed_pixels, f.changed_fraction,
        f.tiles_evaluated, f.worst_tile.x, f.worst_tile.y, f.worst_tile.width, f.worst_tile.height,
        f.worst_tile_changed_pixels, f.worst_tile_valid_pixels, f.worst_tile_changed_fraction,
        f.pixel_outcome);
    for (size_t i = 0; i < f.controls.size(); ++i) {
        const auto& c = f.controls[i];
        LOGI("BigMapControl stage=%s ts=%.9f roi=%d rect=%d,%d,%d,%d mean=%.4f changed=%d pixels=%d frac=%.5f",
            stage, context.timestamp, static_cast<int>(i), c.rect.x, c.rect.y, c.rect.width, c.rect.height,
            c.mean_delta, c.changed_pixels, c.pixels, c.changed_fraction);
    }
}

void logBeforeBigMapAbsolute(const luxin::BigMapSessionResult& result, void* context) noexcept {
    logBigMapDiagnostics(result, *static_cast<const BigMapLogContext*>(context), "before_absolute");
}

} // namespace

extern "C" {

static jstring motionUpdate(
    JNIEnv* env, jlong handle, jobject bitmap, jobject buffer, jint width, jint height, jint stride,
    jlong timestamp_ns, jlong generation, jboolean debug_points
) {
    auto* ctx=reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx) return env->NewStringUTF("{\"error\":\"closed tracker\"}");
    std::lock_guard<std::mutex> lock(ctx->mutex);
    try {
        const auto begin=DiagnosticClock::now();
        cv::Mat frame;
        if (buffer) frame=luxin::motion::borrowedRgba(env->GetDirectBufferAddress(buffer),env->GetDirectBufferCapacity(buffer),width,height,stride);
        else if (bitmap) bitmapToBgrMat(env,bitmap,frame);
        if (frame.empty() || timestamp_ns<0 || generation<0) {
            ctx->motion.reset();
            return env->NewStringUTF("{\"error\":\"invalid motion input\"}");
        }
        const double convert_ms=diagnosticMs(begin);
        luxin::BigMapMotionStats stats;
        const auto result=ctx->motion.update(frame,ctx->models,timestamp_ns,generation,&stats,debug_points,buffer!=nullptr);
        const auto& g=result.geometry;
        const auto& s=stats.step;
        LOGI("BigMapMotion stage=step ts=%.9f tsNs=%lld gen=%lld ok=%d reason=%s corners=%d tracked=%d inliers=%d "
             "scaleStep=%.9f txStep=%.6f tyStep=%.6f lkMs=%.3f ransacMs=%.3f totalMs=%.3f convertMs=%.3f "
             "pathSinceAbs=%.6f zoomSinceAbs=%.6f absAgeS=%.3f bridge=%d chainEpoch=%llu hidden=%d "
             "fallback_tried=%d fallback_ms=%.3f fallback_ok=%d fallback_inliers=%d fallback_matches=%d fallback_scale=%.6f recovery_ms=%.3f",
             timestamp_ns*1e-9,(long long)timestamp_ns,(long long)generation,s.ok,s.reason,s.corners,s.matches,s.inliers,
             s.work(0,0),s.work(0,2),s.work(1,2),s.lk_ms,s.ransac_ms,diagnosticMs(begin),convert_ms,
             stats.path_since_abs,stats.zoom_since_abs,stats.abs_age_s,stats.bridge,(unsigned long long)stats.epoch,stats.overlay_hidden,
             s.fallback_tried,s.fallback_ms,s.fallback_ok,s.fallback_inliers,s.fallback_matches,s.fallback_scale,stats.recovery_ms);
        if (stats.requested) LOGI("BigMapMotion stage=abs_request tsNs=%lld chainEpoch=%llu",(long long)timestamp_ns,(unsigned long long)stats.epoch);
        if (std::string(stats.absolute)!="none") {
            const char* search_mode = !stats.abs_registration.local_attempted
                ? "global"
                : (stats.abs_registration.global_fallback ? "local_fallback" : "local");
            LOGI("BigMapMotion stage=abs_result tsNs=%lld outcome=%s absReason=%s mode=%s searchMode=%s jumpPx=%.6f conflicts=%u chainEpoch=%llu "
                 "features=%.1f match=%.1f validate=%.1f keypoints=%d searchMs=%.1f "
                 "localRefs=%d globalRefs=%d refFeatures=%d chunks=%d houghHyps=%d "
                 "chunkGatherMs=%.1f verifyMatchMs=%.1f verifyMaskMs=%.1f",
                 (long long)timestamp_ns,stats.absolute,stats.abs_reason,stats.abs_mode,search_mode,stats.jump_3120,
                 stats.abs_conflicts,(unsigned long long)stats.epoch,
                 stats.abs_registration.features_ms,stats.abs_registration.matching_ms,
                 stats.abs_registration.validation_ms,stats.abs_registration.query_features,
                 stats.abs_search_ms,
                 stats.abs_registration.local_refs_checked,stats.abs_registration.global_refs_checked,
                 stats.abs_registration.ref_features_checked,stats.abs_registration.chunks_checked,
                 stats.abs_registration.hough_hyps,
                 stats.abs_registration.chunk_gather_ms,stats.abs_registration.verify_match_ms,
                 stats.abs_registration.verify_mask_ms);
            const std::string outcome(stats.absolute);
            if (outcome=="initial" || outcome=="blend_small" || outcome=="blend_three")
                LOGI("BigMapMotion stage=abs_apply tsNs=%lld outcome=%s recovery_ms=%.3f",(long long)timestamp_ns,stats.absolute,stats.recovery_ms);
            if (outcome=="suspect") LOGI("BigMapMotion stage=abs_conflict tsNs=%lld conflicts=%u",(long long)timestamp_ns,stats.abs_conflicts);
        }
        if (stats.lost) LOGI("BigMapMotion stage=lost tsNs=%lld reason=%s",(long long)timestamp_ns,stats.lost_reason);
        if (stats.overlay_hidden) LOGI("BigMapMotion stage=screen_change tsNs=%lld hidden=1",(long long)timestamp_ns);
        for(size_t i=0;i<stats.controls.size();++i) {
            const auto& c=stats.controls[i];
            const char* verdict=c.verdict==luxin::ControlVerdict::Map?"map":c.verdict==luxin::ControlVerdict::Overlay?"overlay":"unverifiable";
             LOGI("BigMapMotion stage=control tsNs=%lld roi=%d outcome=%s screenFixed=%d coverage=%.6f warpedResidual=%.6f fixedResidual=%.6f warpedFrac=%.6f fixedFrac=%.6f staticLatchFrames=%d staticReleaseFrames=%d latchReason=%s",
                  (long long)timestamp_ns,(int)i,verdict,c.screen_fixed,c.coverage,c.warped_residual,c.fixed_residual,c.warped_changed_fraction,c.fixed_changed_fraction,c.static_latch_frames,c.static_release_frames,c.latch_reason);
        }
        std::ostringstream out; out.imbue(std::locale::classic());
        out<<std::setprecision(17)<<"{\"version\":2,\"mode\":"<<jsonString(g.mode)<<",\"phase\":"<<jsonString(result.phase)
           <<",\"timings\":{\"lkMs\":"<<s.lk_ms<<",\"ransacMs\":"<<s.ransac_ms<<",\"fallbackMs\":"<<s.fallback_ms<<'}';
        if(g.mode=="found") {
            if (result.phase == "tracking") {
                recordBigMapSoftHint(ctx, g);
            }
            out<<",\"v2\":{\"space\":"<<jsonString(g.space)<<",\"reference\":"<<jsonString(g.reference)
               <<",\"frameWidth\":"<<g.frame_width<<",\"frameHeight\":"<<g.frame_height
               <<",\"timestampSeconds\":"<<g.timestamp_seconds<<",\"poseTimestampNs\":"<<timestamp_ns
               <<",\"inliers\":"<<g.inliers<<",\"matches\":"<<g.matches<<",\"errorPx\":"<<g.error_px
               <<",\"support\":"<<g.support<<",\"matrix\":[";
            for(int i=0;i<6;++i) {if(i)out<<',';out<<g.matrix.at<double>(i/3,i%3);}
            out<<"],\"velocity\":{\"dlogs_per_s\":"<<stats.velocity[0]<<",\"dtx_per_s\":"<<stats.velocity[1]<<",\"dty_per_s\":"<<stats.velocity[2]<<"}";
            if(stats.clip_right_px>0) out<<",\"clipRightPx\":"<<stats.clip_right_px;
            if (result.phase == "tracking" && !stats.content_layer.mode.empty()) {
                out<<",\"contentLayer\":{\"mode\":"<<jsonString(stats.content_layer.mode)
                   <<",\"layerId\":"<<(stats.content_layer.layer_id.empty() ? "null" : jsonString(stats.content_layer.layer_id))
                   <<",\"layerName\":"<<(stats.content_layer.layer_name.empty() ? "null" : jsonString(stats.content_layer.layer_name))
                   <<",\"isSurface\":"<<(stats.content_layer.is_surface ? "true" : "false")
                   <<",\"confirmed\":"<<(stats.content_layer_confirmed ? "true" : "false")
                   <<",\"score\":"<<stats.content_layer.score
                   <<",\"margin\":"<<stats.content_layer.margin
                   <<",\"inRatio\":"<<stats.content_layer.in_ratio
                   <<",\"ncc\":"<<stats.content_layer.ncc
                   <<",\"surfScore\":"<<stats.content_layer.surf_score
                   <<",\"classifyMs\":"<<stats.layer_classify_ms<<'}';
            }
            if(debug_points) {
                out<<",\"framePoints\":["; bool first=true;
                for(auto p:result.follow.debug_points) {
                    if(!first)out<<',';first=false;
                    out<<double(p.x)*g.frame_width/result.follow.working_size.width<<','<<double(p.y)*g.frame_height/result.follow.working_size.height;
                }
                out<<']';
            }
            out<<'}';
        }
        out<<'}';return env->NewStringUTF(out.str().c_str());
    } catch(const std::exception&) {
        ctx->motion.reset();
        LOGI("BigMapMotion stage=error reason=registration_exception");
        return env->NewStringUTF("{\"error\":\"motion update failed\"}");
    }
}

JNIEXPORT jstring JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeBigMapMotionUpdate(
    JNIEnv* env, jobject, jlong handle, jobject bitmap, jlong timestamp, jlong gen, jboolean debug) {
    return motionUpdate(env,handle,bitmap,nullptr,0,0,0,timestamp,gen,debug);
}

JNIEXPORT jstring JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeMotionRgba(
    JNIEnv* env, jobject, jlong handle, jobject buffer, jint w, jint h, jint stride, jlong ts, jlong gen, jboolean debug) {
    return motionUpdate(env,handle,nullptr,buffer,w,h,stride,ts,gen,debug);
}

JNIEXPORT jboolean JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeMotionGate(
    JNIEnv* env,jobject,jlong handle,jobject buffer,jint w,jint h,jint stride,jboolean force) {
    auto *ctx=reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx || !buffer) return false;
    std::lock_guard<std::mutex> lock(ctx->mutex);
    try { return ctx->motion_ui.check(luxin::motion::borrowedRgba(env->GetDirectBufferAddress(buffer),
        env->GetDirectBufferCapacity(buffer),w,h,stride),force); }
    catch (const std::exception &) { ctx->motion_ui={}; return false; }
}

JNIEXPORT jstring JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeRegisterBigMapV2(
    JNIEnv* env, jobject, jlong handle, jobject bitmap, jdouble timestamp, jboolean debug_points
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx) {
        LOGI("BigMapV2 stage=error ts=%.9f reason=closed_tracker", timestamp);
        return env->NewStringUTF("{\"error\":\"closed tracker\"}");
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (!bitmap) {
        ctx->bigmap.reset();
        LOGI("BigMapV2 stage=error ts=%.9f reset=null_bitmap", timestamp);
        return env->NewStringUTF("{\"error\":\"null bitmap\"}");
    }
    try {
        const auto conversion_start = DiagnosticClock::now();
        cv::Mat bgr;
        if (!bitmapToBgrMat(env, bitmap, bgr)) {
            ctx->bigmap.reset();
            LOGI("BigMapV2 stage=error ts=%.9f reset=bitmap_read_failed", timestamp);
            return env->NewStringUTF("{\"error\":\"cannot read bitmap\"}");
        }
        BigMapLogContext diagnostics{timestamp, bgr.cols, bgr.rows, diagnosticMs(conversion_start)};
        const auto session_start = DiagnosticClock::now();
        const auto result = ctx->bigmap.update(bgr, ctx->models, timestamp, logBeforeBigMapAbsolute, &diagnostics, debug_points);
        const double session_ms = diagnosticMs(session_start);
        const auto& g = result.geometry;
        logBigMapDiagnostics(result, diagnostics, "return", session_ms);
        std::ostringstream out;
        out.imbue(std::locale::classic());
        out << std::setprecision(17) << "{\"mode\":" << jsonString(g.mode)
            << ",\"phase\":" << jsonString(result.phase)
            << ",\"version\":2,\"measuredMotion\":" << (result.measured_motion ? "true" : "false");
        if (g.mode == "found") {
            if (result.phase == "tracking") {
                recordBigMapSoftHint(ctx, g);
            }
            out << ",\"v2\":{"
                << "\"space\":" << jsonString(g.space)
                << ",\"reference\":" << jsonString(g.reference)
                << ",\"frameWidth\":" << g.frame_width
                << ",\"frameHeight\":" << g.frame_height
                << ",\"timestampSeconds\":" << g.timestamp_seconds
                << ",\"inliers\":" << g.inliers
                << ",\"matches\":" << g.matches
                << ",\"errorPx\":" << g.error_px
                << ",\"support\":" << g.support
                << ",\"matrix\":[";
            for (int i = 0; i < 6; ++i) {
                if (i) out << ',';
                out << g.matrix.at<double>(i / 3, i % 3);
            }
            out << ']';
            if (debug_points && (result.phase == "tracking" || result.measured_motion) && !result.follow.debug_points.empty()) {
                out << ",\"framePoints\":[";
                bool first = true;
                for (const auto p : result.follow.debug_points) {
                    if (!first) out << ',';
                    first = false;
                    out << p.x * double(g.frame_width) / result.follow.working_size.width << ','
                        << p.y * double(g.frame_height) / result.follow.working_size.height;
                }
                out << ']';
            }
            out << "}";
        }
        out << '}';
        return env->NewStringUTF(out.str().c_str());
    } catch (const std::exception&) {
        ctx->bigmap.reset();
        LOGI("BigMapV2 stage=error ts=%.9f reset=registration_exception", timestamp);
        return env->NewStringUTF("{\"error\":\"big-map registration failed\"}");
    }
}

JNIEXPORT jstring JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeSnapshotBigMap(
    JNIEnv* env, jobject /*thiz*/, jlong handle
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx) {
        LOGI("BigMapSnapshot stage=error reason=closed_tracker");
        return env->NewStringUTF("{\"error\":\"closed tracker\"}");
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    const auto result = ctx->bigmap.snapshot();
    const auto& g = result.geometry;
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << std::setprecision(17) << "{\"mode\":" << jsonString(g.mode)
        << ",\"phase\":" << jsonString(result.phase)
        << ",\"version\":2"
        << ",\"snapshot_revision\":" << result.snapshot_revision;
    if (g.mode == "found") {
        out << ",\"v2\":{"
            << "\"space\":" << jsonString(g.space)
            << ",\"reference\":" << jsonString(g.reference)
            << ",\"frameWidth\":" << g.frame_width
            << ",\"frameHeight\":" << g.frame_height
            << ",\"timestampSeconds\":" << g.timestamp_seconds
            << ",\"inliers\":" << g.inliers
            << ",\"matches\":" << g.matches
            << ",\"errorPx\":" << g.error_px
            << ",\"support\":" << g.support
            << ",\"matrix\":[";
        for (int i = 0; i < 6; ++i) {
            if (i) out << ',';
            out << g.matrix.at<double>(i / 3, i % 3);
        }
        out << ']';
        out << "}";
    }
    out << '}';
    return env->NewStringUTF(out.str().c_str());
}

JNIEXPORT jboolean JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeIsBigMap(
    JNIEnv* env, jobject /*thiz*/, jobject bitmap
) {
    ensureOpenCvThreadLimit();
    try {
        AndroidBitmapInfo info;
        if (!bitmap || AndroidBitmap_getInfo(env, bitmap, &info) < 0 ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
            env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Cannot read scene bitmap");
            return JNI_FALSE;
        }
        void* pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0 || !pixels) {
            env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Cannot read scene bitmap");
            return JNI_FALSE;
        }
        BitmapPixelGuard guard{env, bitmap, true};
        cv::Mat rgba(static_cast<int>(info.height), static_cast<int>(info.width), CV_8UC4, pixels, info.stride);
        return luxin::detectBigMapRgba(rgba).detected ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception& e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
        return JNI_FALSE;
    }
}

JNIEXPORT jlong JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeCreate(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jdouble unit_scale
) {
    ensureOpenCvThreadLimit();
    auto* ctx = new NativeTrackerContext();
    if (std::isfinite(unit_scale) && unit_scale > 0.0) {
        ctx->unit_scale_override = unit_scale;
        ctx->unit_scale = unit_scale;
    }
    ctx->tracker = std::make_unique<luxin::SplitTracker>(ctx->models, ctx->unit_scale);
#ifdef __OPTIMIZE__
    constexpr int kOpt = 1;
#else
    constexpr int kOpt = 0;
#endif
#ifdef __clang_major__
    LOGI("BigMapMotion stage=init opencv=%s threads=%d opt=%d clang=%d",
         cv::getVersionString().c_str(), cv::getNumThreads(), kOpt, __clang_major__);
#else
    LOGI("BigMapMotion stage=init opencv=%s threads=%d opt=%d",
         cv::getVersionString().c_str(), cv::getNumThreads(), kOpt);
#endif
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeDestroy(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    delete ctx;
    LOGI("BigMap stage=reset reason=tracker_destroy");
}

JNIEXPORT void JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeReset(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx) return;
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->tracker) {
        ctx->tracker->reset();
    }
    if (ctx->minimap_v2) {
        ctx->minimap_v2->reset();
    }
    ctx->bigmap.reset();
    ctx->motion.reset();
    LOGI("BigMap stage=reset reason=tracker_reset");
}

JNIEXPORT jboolean JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeLoadPackV2(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jstring jdirectory,
    jstring jindex_file
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx) return JNI_FALSE;
    const std::string dir = jstringToStd(env, jdirectory);
    const std::string index_file = jindex_file ? jstringToStd(env, jindex_file) : "index_v2.bin";
    try {
        const auto load_start = DiagnosticClock::now();
        auto pack = luxin::PackV2::open(dir, index_file);
        if (!pack || !pack->isValid()) {
            LOGE("Failed to open Pack v2 binary index");
            return JNI_FALSE;
        }
        std::lock_guard<std::mutex> lock(ctx->mutex);
        ctx->models.clear();
        ctx->tracker.reset();
        ctx->pack_v2 = std::move(pack);
        ctx->minimap_v2 = std::make_unique<luxin::MinimapTrackerV2>(ctx->pack_v2, ctx->unit_scale);
        ctx->pending_bigmap_hint = {};
        ctx->bigmap.reset();
        ctx->motion.setPackV2(ctx->pack_v2);
        LOGI("BigMap stage=reset reason=reference_added schemaVersion=2 layers=%zu chunks=%zu bmFeatures=%zu nativeMs=%.1f",
             ctx->pack_v2->layerCount(), ctx->pack_v2->chunkCount(), ctx->pack_v2->totalBigMapFeatures(),
             diagnosticMs(load_start));
        return JNI_TRUE;
    } catch (const std::exception& e) {
        LOGE("Exception in nativeLoadPackV2: %s", e.what());
        return JNI_FALSE;
    }
}

JNIEXPORT void JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeResetBigMap(
    JNIEnv*, jobject, jlong handle
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx) return;
    std::lock_guard<std::mutex> lock(ctx->mutex);
    ctx->bigmap.reset();
    ctx->motion.reset();
    LOGI("BigMap stage=reset reason=bigmap_reset");
}

JNIEXPORT jboolean JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeAddLayerReferenceFromFiles(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jstring jname,
    jstring jspace,
    jstring jlayer,
    jstring jgray_path,
    jstring jactive_mask_path,
    jstring jcontext_mask_path,
    jdouble units_per_px,
    jdouble origin_x,
    jdouble origin_y
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx) return JNI_FALSE;

    const std::string name = jstringToStd(env, jname);
    const std::string space = jstringToStd(env, jspace);
    const std::string layer = jstringToStd(env, jlayer);
    const std::string gray_path = jstringToStd(env, jgray_path);
    const std::string active_path = jstringToStd(env, jactive_mask_path);
    const std::string context_path = jstringToStd(env, jcontext_mask_path);

    try {
        cv::Mat gray = cv::imread(gray_path, cv::IMREAD_GRAYSCALE);
        cv::Mat active = cv::imread(active_path, cv::IMREAD_GRAYSCALE);
        cv::Mat context = cv::imread(context_path, cv::IMREAD_GRAYSCALE);
        if (gray.empty() || active.empty() || context.empty()) {
            LOGE("Failed to load reference files for %s", layer.c_str());
            return JNI_FALSE;
        }
        auto ref = std::make_shared<luxin::LayerReference>(
            name, space, layer, gray, active, context,
            static_cast<double>(units_per_px),
            static_cast<double>(origin_x),
            static_cast<double>(origin_y)
        );
        if (luxin::defaultBigMapRegistrationConfig().pipeline == luxin::BigMapQueryPipeline::UprightRootSift) {
            ref->prepareBigMapIndex();
        }
        std::lock_guard<std::mutex> lock(ctx->mutex);
        if (ctx->pack_v2) {
            ctx->pack_v2.reset();
            ctx->minimap_v2.reset();
            ctx->motion.setPackV2(nullptr);
        }
        ctx->models.push_back(std::move(ref));
        ctx->bigmap.reset();
        ctx->motion.reset();
        LOGI("BigMap stage=reset reason=reference_added");
        ctx->tracker = std::make_unique<luxin::SplitTracker>(ctx->models, ctx->unit_scale);
        LOGI("Added layer reference %s/%s (total=%zu)", space.c_str(), layer.c_str(), ctx->models.size());
        return JNI_TRUE;
    } catch (const std::exception& e) {
        LOGE("Exception in nativeAddLayerReferenceFromFiles: %s", e.what());
        return JNI_FALSE;
    }
}

JNIEXPORT jstring JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeUpdateFrame(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jobject frame_bitmap,
    jdouble timestamp_s,
    jfloatArray excluded_circles_xyr,
    jfloatArray ring_xyr
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx || !frame_bitmap) {
        return env->NewStringUTF("{\"error\":\"null context or bitmap\"}");
    }

    try {
        cv::Mat frame_bgr;
        if (!bitmapToBgrMat(env, frame_bitmap, frame_bgr)) {
            return env->NewStringUTF("{\"error\":\"failed to lock RGBA_8888 bitmap\"}");
        }

        auto spec = luxin::MinimapSpec::forFrameHeight(frame_bgr.rows);
        if (ring_xyr != nullptr) {
            if (env->GetArrayLength(ring_xyr) != 3) {
                return env->NewStringUTF("{\"error\":\"invalid minimap ring\"}");
            }
            jfloat ring[3];
            env->GetFloatArrayRegion(ring_xyr, 0, 3, ring);
            if (env->ExceptionCheck()) return nullptr;
            spec.center_x = ring[0];
            spec.center_y = ring[1];
            spec.radius = ring[2];
        }
        if (!validCrop(spec, frame_bgr.cols, frame_bgr.rows)) {
            return env->NewStringUTF("{\"error\":\"invalid minimap ring or crop bounds\"}");
        }

        std::vector<luxin::MaskCircle> circles;
        if (excluded_circles_xyr != nullptr) {
            const jsize len = env->GetArrayLength(excluded_circles_xyr);
            if (len % 3 != 0) {
                return env->NewStringUTF("{\"error\":\"invalid excluded circles\"}");
            }
            std::vector<jfloat> elems(len);
            if (len > 0) {
                env->GetFloatArrayRegion(excluded_circles_xyr, 0, len, elems.data());
                if (env->ExceptionCheck()) return nullptr;
            }
            // Keep fromBgrFrame's rounding and integer circle arithmetic in range.
            const double limit = std::numeric_limits<int>::max() / 4.0;
            for (jsize i = 0; i < len; i += 3) {
                if (!std::isfinite(elems[i]) || !std::isfinite(elems[i + 1]) ||
                    !std::isfinite(elems[i + 2]) || std::abs(elems[i]) > limit ||
                    std::abs(elems[i + 1]) > limit || elems[i + 2] < 0.0f ||
                    elems[i + 2] > limit) {
                    return env->NewStringUTF("{\"error\":\"invalid excluded circles\"}");
                }
                circles.push_back(luxin::MaskCircle{elems[i], elems[i + 1], elems[i + 2]});
            }
        }

        std::lock_guard<std::mutex> lock(ctx->mutex);
        const bool use_v2 = (ctx->pack_v2 && ctx->pack_v2->isValid());
        if (!use_v2 && (!ctx->tracker || ctx->models.empty())) {
            return env->NewStringUTF("{\"error\":\"no reference models loaded\"}");
        }
        auto mm = luxin::MinimapCrop::fromBgrFrame(frame_bgr, spec, circles);
        if (ctx->frame_width != frame_bgr.cols || ctx->frame_height != frame_bgr.rows ||
            ctx->last_spec.center_x != spec.center_x ||
            ctx->last_spec.center_y != spec.center_y || ctx->last_spec.radius != spec.radius) {
            const double scale = ctx->unit_scale_override > 0.0
                ? ctx->unit_scale_override : 0.75 * frame_bgr.rows / 1440.0;
            // Recreate only tracking state; shared reference models remain loaded.
            if (use_v2) {
                ctx->minimap_v2 = std::make_unique<luxin::MinimapTrackerV2>(ctx->pack_v2, scale);
                if (ctx->pending_bigmap_hint.valid) {
                    const auto& h = ctx->pending_bigmap_hint;
                    ctx->minimap_v2->setBigMapSoftHint(h.space, h.x, h.y, h.radius, h.timestamp_s);
                    ctx->pending_bigmap_hint.valid = false;
                }
            } else {
                ctx->tracker = std::make_unique<luxin::SplitTracker>(ctx->models, scale);
            }
            ctx->unit_scale = scale;
            ctx->frame_width = frame_bgr.cols;
            ctx->frame_height = frame_bgr.rows;
            ctx->last_spec = spec;
        }
        const auto update_start = DiagnosticClock::now();
        auto res = use_v2
            ? ctx->minimap_v2->update(mm, static_cast<double>(timestamp_s))
            : ctx->tracker->update(mm, static_cast<double>(timestamp_s));
        ctx->pending_bigmap_hint.valid = false;
        LOGI("BigMap stage=minimap frame=%dx%d mode=%s searchMode=%s inliers=%d nativeMs=%.1f "
             "featuresMs=%.1f matchMs=%.1f keypoints=%d refFeatures=%d chunks=%d layers=%d",
            frame_bgr.cols, frame_bgr.rows, res.position_mode.c_str(), res.search_mode.c_str(),
            res.has_position ? res.position.inliers : 0, diagnosticMs(update_start),
            res.features_ms, res.match_ms, res.query_features,
            res.ref_features_checked, res.chunks_checked, res.layers_checked);

        std::ostringstream os;
        os << "{"
           << "\"hasPosition\":" << (res.has_position ? "true" : "false") << ","
           << "\"positionMode\":\"" << res.position_mode << "\","
           << "\"searchMode\":\"" << res.search_mode << "\","
           << "\"space\":\"" << (res.has_position ? res.position.space : "") << "\","
           << "\"x\":" << (res.has_position ? res.position.x : 0.0) << ","
           << "\"y\":" << (res.has_position ? res.position.y : 0.0) << ","
           << "\"scale\":" << (res.has_position ? res.position.scale : 0.0) << ","
           << "\"rotation\":" << (res.has_position ? res.position.rotation : 0.0) << ","
           << "\"support\":" << (res.has_position ? res.position.support : 0.0) << ","
           << "\"inliers\":" << (res.has_position ? res.position.inliers : 0) << ","
           << "\"layer\":\"" << res.layer.layer << "\","
           << "\"layerMode\":\"" << res.layer.mode << "\","
           << "\"layerReason\":\"" << res.layer.reason << "\","
           << "\"layerError\":" << res.layer.error << ","
           << "\"layerMargin\":" << res.layer.margin << ","
           << "\"overlayReady\":" << (res.overlayReady() ? "true" : "false")
           << "}";
        return env->NewStringUTF(os.str().c_str());
    } catch (const std::exception& e) {
        LOGE("Exception in nativeUpdateFrame: %s", e.what());
        return env->NewStringUTF("{\"error\":\"native frame update failed\"}");
    } catch (...) {
        return env->NewStringUTF("{\"error\":\"native frame update failed\"}");
    }
}

JNIEXPORT jstring JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeBenchmarkPackV2(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jobject frame_bitmap,
    jint warmup_runs,
    jint measured_runs,
    jfloatArray ring_xyr
) {
    auto* ctx = reinterpret_cast<NativeTrackerContext*>(handle);
    if (!ctx || !frame_bitmap) {
        return env->NewStringUTF("{\"error\":\"null context or bitmap\"}");
    }

    try {
        cv::setNumThreads(1);

        std::shared_ptr<luxin::PackV2> pack;
        double unit_scale_override = 0.0;
        {
            std::lock_guard<std::mutex> lock(ctx->mutex);
            pack = ctx->pack_v2;
            unit_scale_override = ctx->unit_scale_override;
        }
        if (!pack || !pack->isValid()) {
            return env->NewStringUTF("{\"error\":\"pack v2 not loaded\"}");
        }

        cv::Mat frame_bgr;
        if (!bitmapToBgrMat(env, frame_bitmap, frame_bgr)) {
            return env->NewStringUTF("{\"error\":\"failed to lock RGBA_8888 bitmap\"}");
        }

        auto spec = luxin::MinimapSpec::forFrameHeight(frame_bgr.rows);
        if (ring_xyr != nullptr) {
            if (env->GetArrayLength(ring_xyr) != 3) {
                return env->NewStringUTF("{\"error\":\"invalid minimap ring\"}");
            }
            jfloat ring[3];
            env->GetFloatArrayRegion(ring_xyr, 0, 3, ring);
            if (env->ExceptionCheck()) return nullptr;
            if (!std::isfinite(ring[0]) || !std::isfinite(ring[1]) || !std::isfinite(ring[2]) || ring[2] <= 0.0f) {
                return env->NewStringUTF("{\"error\":\"invalid minimap ring\"}");
            }
            spec.center_x = ring[0];
            spec.center_y = ring[1];
            spec.radius = ring[2];
        }

        const int warmup_eff = std::clamp(static_cast<int>(warmup_runs), 0, 10);
        const int measured_eff = std::clamp(static_cast<int>(measured_runs), 1, 20);
        const int total_runs = warmup_eff + measured_eff;

        auto buildHint = [&](const luxin::BigMapGeometry& g, double drift_px, double scale_mul,
                             luxin::BigMapRegistrationHint& out_hint) -> bool {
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
            const double px = frame_bgr.cols * 0.5 + drift_px;
            const double py = frame_bgr.rows * 0.5 + drift_px;
            const double cx = inv.at<double>(0, 0) * px + inv.at<double>(0, 1) * py + inv.at<double>(0, 2);
            const double cy = inv.at<double>(1, 0) * px + inv.at<double>(1, 1) * py + inv.at<double>(1, 2);
            if (!std::isfinite(cx) || !std::isfinite(cy)) return false;
            out_hint = luxin::BigMapRegistrationHint{};
            out_hint.space = g.space;
            out_hint.center_x = cx;
            out_hint.center_y = cy;
            out_hint.scale = scale * scale_mul;
            out_hint.fallback_to_global = false;
            return true;
        };

        struct StageBench {
            std::string mode = "skipped";
            int inliers = 0;
            int keypoints = 0;
            int ref_features = 0;
            int chunks = 0;
            int refs_checked = 0;
            std::vector<double> total_ms;
            std::vector<double> feat_ms;
            std::vector<double> match_ms;
            std::vector<double> val_ms;

            void add(const std::string& m, int inl, int kp, int rf, int ch, int rc,
                     double tot, double ft, double mt, double vl) {
                mode = m;
                inliers = inl;
                keypoints = kp;
                ref_features = rf;
                chunks = ch;
                refs_checked = rc;
                total_ms.push_back(tot);
                feat_ms.push_back(ft);
                match_ms.push_back(mt);
                val_ms.push_back(vl);
            }

            static double calcMin(const std::vector<double>& v) {
                return v.empty() ? 0.0 : *std::min_element(v.begin(), v.end());
            }
            static double calcMax(const std::vector<double>& v) {
                return v.empty() ? 0.0 : *std::max_element(v.begin(), v.end());
            }
            static double calcMed(std::vector<double> v) {
                if (v.empty()) return 0.0;
                const size_t mid = v.size() / 2;
                std::nth_element(v.begin(), v.begin() + mid, v.end());
                const double hi = v[mid];
                if (v.size() % 2 == 1) return hi;
                const double lo = *std::max_element(v.begin(), v.begin() + mid);
                return 0.5 * (lo + hi);
            }

            void writeJson(std::ostringstream& out) const {
                out << "{"
                    << "\"mode\":" << jsonString(mode)
                    << ",\"inliers\":" << inliers
                    << ",\"keypoints\":" << keypoints
                    << ",\"refFeatures\":" << ref_features
                    << ",\"chunks\":" << chunks
                    << ",\"refsChecked\":" << refs_checked
                    << ",\"minMs\":" << calcMin(total_ms)
                    << ",\"medMs\":" << calcMed(total_ms)
                    << ",\"maxMs\":" << calcMax(total_ms)
                    << ",\"featuresMedMs\":" << calcMed(feat_ms)
                    << ",\"matchMedMs\":" << calcMed(match_ms)
                    << ",\"validateMedMs\":" << calcMed(val_ms)
                    << "}";
            }
        };

        StageBench b_global, b_local, b_local_drift, b_mm_global, b_mm_local;

        for (int r = 0; r < total_runs; ++r) {
            const bool record = (r >= warmup_eff);

            luxin::BigMapRegistrationStats g_stats;
            const auto t_g0 = DiagnosticClock::now();
            const auto g_res = pack->registerBigMap(frame_bgr, 1.0 + r, nullptr, &g_stats);
            const double g_ms = diagnosticMs(t_g0);
            if (record) {
                b_global.add(g_res.mode, g_res.inliers, g_stats.query_features,
                             g_stats.ref_features_checked, g_stats.chunks_checked,
                             g_stats.global_refs_checked,
                             g_ms, g_stats.features_ms, g_stats.matching_ms, g_stats.validation_ms);
            }

            luxin::BigMapRegistrationHint hint_exact;
            if (buildHint(g_res, 0.0, 1.0, hint_exact)) {
                luxin::BigMapRegistrationStats l_stats;
                const auto t_l0 = DiagnosticClock::now();
                const auto l_res = pack->registerBigMap(frame_bgr, 100.0 + r, &hint_exact, &l_stats);
                const double l_ms = diagnosticMs(t_l0);
                if (record) {
                    b_local.add(l_res.mode, l_res.inliers, l_stats.query_features,
                                l_stats.ref_features_checked, l_stats.chunks_checked,
                                l_stats.local_refs_checked,
                                l_ms, l_stats.features_ms, l_stats.matching_ms, l_stats.validation_ms);
                }

                luxin::BigMapRegistrationHint hint_drift;
                if (buildHint(g_res, 80.0, 1.1, hint_drift)) {
                    luxin::BigMapRegistrationStats d_stats;
                    const auto t_d0 = DiagnosticClock::now();
                    const auto d_res = pack->registerBigMap(frame_bgr, 200.0 + r, &hint_drift, &d_stats);
                    const double d_ms = diagnosticMs(t_d0);
                    if (record) {
                        b_local_drift.add(d_res.mode, d_res.inliers, d_stats.query_features,
                                          d_stats.ref_features_checked, d_stats.chunks_checked,
                                          d_stats.local_refs_checked,
                                          d_ms, d_stats.features_ms, d_stats.matching_ms, d_stats.validation_ms);
                    }
                }
            }
        }

        if (validCrop(spec, frame_bgr.cols, frame_bgr.rows)) {
            const double mm_unit = unit_scale_override > 0.0
                ? unit_scale_override : 0.75 * frame_bgr.rows / 1440.0;
            const auto mm_crop = luxin::MinimapCrop::fromBgrFrame(frame_bgr, spec);
            for (int r = 0; r < total_runs; ++r) {
                const bool record = (r >= warmup_eff);
                luxin::MinimapTrackerV2 mm_tracker(pack, mm_unit);

                const auto t_m1 = DiagnosticClock::now();
                auto s1 = mm_tracker.update(mm_crop, 0.0);
                const double m1_ms = diagnosticMs(t_m1);

                if (s1.position_mode == "pending") {
                    const auto t_m2 = DiagnosticClock::now();
                    auto s2 = mm_tracker.update(mm_crop, 0.5);
                    const double m2_ms = diagnosticMs(t_m2);
                    if (record) {
                        b_mm_global.add(s2.position_mode, s2.has_position ? s2.position.inliers : 0,
                                        s2.query_features, s2.ref_features_checked,
                                        s2.chunks_checked, s2.layers_checked,
                                        m2_ms, s2.features_ms, s2.match_ms, 0.0);
                    }
                    if (s2.has_position) {
                        const auto t_m3 = DiagnosticClock::now();
                        auto s3 = mm_tracker.update(mm_crop, 1.0);
                        const double m3_ms = diagnosticMs(t_m3);
                        if (record) {
                            b_mm_local.add(s3.position_mode, s3.has_position ? s3.position.inliers : 0,
                                           s3.query_features, s3.ref_features_checked,
                                           s3.chunks_checked, s3.layers_checked,
                                           m3_ms, s3.features_ms, s3.match_ms, 0.0);
                        }
                    }
                } else if (record) {
                    b_mm_global.add(s1.position_mode, s1.has_position ? s1.position.inliers : 0,
                                    s1.query_features, s1.ref_features_checked,
                                    s1.chunks_checked, s1.layers_checked,
                                    m1_ms, s1.features_ms, s1.match_ms, 0.0);
                }
            }
        }

#ifdef __OPTIMIZE__
        constexpr int kOpt = 1;
#else
        constexpr int kOpt = 0;
#endif
#ifdef __clang_major__
        constexpr int kClang = __clang_major__;
#else
        constexpr int kClang = 0;
#endif

        std::ostringstream out;
        out.imbue(std::locale::classic());
        out << std::fixed << std::setprecision(2)
            << "{"
            << "\"opt\":" << kOpt
            << ",\"clang\":" << kClang
            << ",\"threads\":" << cv::getNumThreads()
            << ",\"frameWidth\":" << frame_bgr.cols
            << ",\"frameHeight\":" << frame_bgr.rows
            << ",\"layers\":" << pack->layerCount()
            << ",\"chunks\":" << pack->chunkCount()
            << ",\"bmFeatures\":" << pack->totalBigMapFeatures()
            << ",\"global\":";
        b_global.writeJson(out);
        out << ",\"local\":";
        b_local.writeJson(out);
        out << ",\"localDrift\":";
        b_local_drift.writeJson(out);
        out << ",\"minimapGlobal\":";
        b_mm_global.writeJson(out);
        out << ",\"minimapLocal\":";
        b_mm_local.writeJson(out);
        out << "}";
        return env->NewStringUTF(out.str().c_str());
    } catch (const std::exception& e) {
        LOGE("Exception in nativeBenchmarkPackV2: %s", e.what());
        return env->NewStringUTF("{\"error\":\"pack v2 benchmark failed\"}");
    } catch (...) {
        return env->NewStringUTF("{\"error\":\"pack v2 benchmark failed\"}");
    }
}

JNIEXPORT jstring JNICALL
Java_io_github_d3tal_luxin_tracker_NativeSplitTracker_nativeRunSelfTest(
    JNIEnv* env,
    jobject /*thiz*/
) {
    try {
        luxin::SplitGates gates;
        luxin::PositionFix p1{"twt702", 50.0, 50.0, 1.125, 0.0, 0.5, 12, 0.3, 0.80};
        luxin::PositionFix p2{"twt702", 50.2, 50.0, 1.125, 0.0, 0.5, 12, 0.3, 0.81};
        luxin::PositionFix best;
        auto [ok, mode] = luxin::choosePosition({p1, p2}, gates, best);
        if (!ok || mode != "candidate") {
            return env->NewStringUTF("FAIL: choosePosition");
        }
        return env->NewStringUTF("OK: C++17 SplitTracker + OpenCV 4.10 SIFT JNI ready");
    } catch (const std::exception& e) {
        return env->NewStringUTF(e.what());
    }
}

} // extern "C"
