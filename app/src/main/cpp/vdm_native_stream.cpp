#define _GNU_SOURCE
#define _LARGEFILE64_SOURCE

#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/sendfile.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>
#include <vector>

#define LOG_TAG "VdmNativeStream"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int64_t kDefaultRingBufferBytes = 32LL * 1024LL * 1024LL; // Fixed 32 MB ring buffer cap
constexpr int kPreferredSockBufBytes = 8 * 1024 * 1024;             // 8 MB
constexpr int kFallbackSockBufBytes = 4 * 1024 * 1024;              // 4 MB
constexpr int64_t kTelemetryBatchMs = 300;                          // Push C++ -> Kotlin every 300 ms
constexpr int64_t kMaxStallMs = 15000;                              // Bounded EAGAIN stall timeout (15s)
constexpr size_t kSendfileChunkBytes = 1024 * 1024;                 // 1 MB per sendfile64 syscall
constexpr size_t kCopyFallbackChunkBytes = 512 * 1024;              // 512 KB chunk for fallback copy

std::atomic<int64_t> g_totalBytesSent{0};
std::atomic<int32_t> g_activeStreams{0};
std::atomic<int64_t> g_ringBufferCapacity{kDefaultRingBufferBytes};

int64_t nowMillis() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

void tuneSocketInternal(int sockFd, int bufBytes) {
    if (sockFd < 0) return;
    int one = 1;
    setsockopt(sockFd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
    setsockopt(sockFd, SOL_SOCKET, SO_KEEPALIVE, &one, sizeof(one));

    int target = std::clamp(bufBytes, kFallbackSockBufBytes, kPreferredSockBufBytes);
    if (setsockopt(sockFd, SOL_SOCKET, SO_SNDBUF, &target, sizeof(target)) != 0) {
        int fb = kFallbackSockBufBytes;
        setsockopt(sockFd, SOL_SOCKET, SO_SNDBUF, &fb, sizeof(fb));
    }
    if (setsockopt(sockFd, SOL_SOCKET, SO_RCVBUF, &target, sizeof(target)) != 0) {
        int fb = kFallbackSockBufBytes;
        setsockopt(sockFd, SOL_SOCKET, SO_RCVBUF, &fb, sizeof(fb));
    }

#ifdef TCP_KEEPIDLE
    int idle = 15;
    setsockopt(sockFd, IPPROTO_TCP, TCP_KEEPIDLE, &idle, sizeof(idle));
#endif
#ifdef TCP_KEEPINTVL
    int intvl = 5;
    setsockopt(sockFd, IPPROTO_TCP, TCP_KEEPINTVL, &intvl, sizeof(intvl));
#endif
#ifdef TCP_KEEPCNT
    int cnt = 4;
    setsockopt(sockFd, IPPROTO_TCP, TCP_KEEPCNT, &cnt, sizeof(cnt));
#endif
}

/**
 * Bounded 32 MB ring buffer used when sendfile64 is unavailable on a given fd
 * (e.g., content:// pipe/virtual fd) so reads and writes decouple smoothly.
 */
class StreamRingBuffer {
public:
    explicit StreamRingBuffer(size_t capacityBytes)
        : buf_(std::clamp<size_t>(capacityBytes, 256 * 1024, static_cast<size_t>(kDefaultRingBufferBytes))) {}

    ssize_t readFromFd(int fd, uint64_t remaining) {
        size_t writable = buf_.size() - available_;
        if (writable == 0 || remaining == 0) return 0;
        uint64_t capped = std::min<uint64_t>(
            std::min<uint64_t>(writable, remaining),
            static_cast<uint64_t>(kCopyFallbackChunkBytes)
        );
        size_t contiguous = std::min<size_t>(static_cast<size_t>(capped), buf_.size() - writePos_);
        ssize_t n = ::read(fd, buf_.data() + writePos_, contiguous);
        if (n <= 0) return n;
        writePos_ = (writePos_ + static_cast<size_t>(n)) % buf_.size();
        available_ += static_cast<size_t>(n);
        return n;
    }

    ssize_t writeToSock(int sockFd) {
        if (available_ == 0) return 0;
        size_t contiguous = std::min(available_, buf_.size() - readPos_);
        ssize_t n = ::send(sockFd, buf_.data() + readPos_, contiguous, MSG_NOSIGNAL);
        if (n <= 0) return n;
        readPos_ = (readPos_ + static_cast<size_t>(n)) % buf_.size();
        available_ -= static_cast<size_t>(n);
        return n;
    }

    size_t available() const { return available_; }

private:
    std::vector<uint8_t> buf_;
    size_t readPos_ = 0;
    size_t writePos_ = 0;
    size_t available_ = 0;
};

void pushTelemetry(JNIEnv* env, jobject callback, jmethodID onProgressMethod,
                   int64_t bytesDelta, int64_t rateBps, int32_t activeStreams) {
    if (env == nullptr || callback == nullptr || onProgressMethod == nullptr) return;
    env->CallVoidMethod(callback, onProgressMethod,
                        static_cast<jlong>(bytesDelta),
                        static_cast<jlong>(rateBps),
                        static_cast<jint>(activeStreams));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

int64_t streamFdRangeImpl(JNIEnv* env,
                          int sockFd,
                          int fileFd,
                          int64_t offset64,
                          int64_t length64,
                          jobject telemetryCallback) {
    if (env == nullptr || sockFd < 0 || fileFd < 0 || offset64 < 0 || length64 <= 0) {
        return -EINVAL;
    }

    tuneSocketInternal(sockFd, kPreferredSockBufBytes);

    jmethodID onProgressMethod = nullptr;
    if (telemetryCallback != nullptr) {
        jclass cls = env->GetObjectClass(telemetryCallback);
        if (cls != nullptr) {
            onProgressMethod = env->GetMethodID(cls, "onNativeProgress", "(JJI)V");
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                onProgressMethod = nullptr;
            }
            env->DeleteLocalRef(cls);
        }
    }

    g_activeStreams.fetch_add(1);
    int64_t remaining = length64;
    off64_t currentOffset = static_cast<off64_t>(offset64);
    int64_t totalSentThisCall = 0;
    int64_t batchBytes = 0;
    int64_t lastTelemetryMs = nowMillis();
    int64_t stallStartMs = 0;
    useconds_t eagainBackoffUs = 2000;
    bool useFallbackCopy = false;
    bool fatalError = false;

    while (remaining > 0) {
        size_t chunk = static_cast<size_t>(std::min<int64_t>(remaining, static_cast<int64_t>(kSendfileChunkBytes)));
        ssize_t sent = ::sendfile64(sockFd, fileFd, &currentOffset, chunk);
        if (sent > 0) {
            stallStartMs = 0;
            eagainBackoffUs = 2000;
            remaining -= static_cast<int64_t>(sent);
            totalSentThisCall += static_cast<int64_t>(sent);
            batchBytes += static_cast<int64_t>(sent);
            g_totalBytesSent.fetch_add(static_cast<int64_t>(sent));

            int64_t now = nowMillis();
            int64_t elapsed = now - lastTelemetryMs;
            if (elapsed >= kTelemetryBatchMs) {
                int64_t rate = (batchBytes * 1000LL) / std::max<int64_t>(elapsed, 1LL);
                pushTelemetry(env, telemetryCallback, onProgressMethod, batchBytes, rate, g_activeStreams.load());
                batchBytes = 0;
                lastTelemetryMs = now;
            }
            continue;
        }
        if (sent == 0) {
            break;
        }
        if (errno == EINTR) {
            continue;
        }
        if (errno == EAGAIN || errno == EWOULDBLOCK) {
            int64_t now = nowMillis();
            if (stallStartMs == 0) stallStartMs = now;
            if (now - stallStartMs >= kMaxStallMs) {
                LOGW("sendfile64 stalled for %lld ms; aborting client stream", static_cast<long long>(kMaxStallMs));
                fatalError = (totalSentThisCall == 0);
                break;
            }
            usleep(eagainBackoffUs);
            eagainBackoffUs = std::min<useconds_t>(eagainBackoffUs + 2000, 10000);
            continue;
        }
        if (errno == EINVAL || errno == ENOSYS || errno == ESPIPE) {
            useFallbackCopy = true;
            break;
        }
        if (errno != EPIPE && errno != ECONNRESET) {
            fatalError = (totalSentThisCall == 0);
        }
        break;
    }

    if (useFallbackCopy && remaining > 0) {
        if (::lseek64(fileFd, currentOffset, SEEK_SET) < 0) {
            LOGW("lseek64 failed on fallback copy (errno=%d)", errno);
            fatalError = (totalSentThisCall == 0);
        } else {
            size_t ringSize = static_cast<size_t>(std::clamp<int64_t>(
                std::min<int64_t>(g_ringBufferCapacity.load(), remaining),
                1024LL * 1024LL,
                kDefaultRingBufferBytes
            ));
            StreamRingBuffer ring(ringSize);
            bool eof = false;
            stallStartMs = 0;
            useconds_t readBackoffUs = 2000;
            useconds_t sendBackoffUs = 2000;
            while (remaining > 0 || ring.available() > 0) {
                if (!eof && remaining > 0) {
                    ssize_t readRes = ring.readFromFd(fileFd, static_cast<uint64_t>(remaining));
                    if (readRes == 0) {
                        eof = true;
                    } else if (readRes < 0) {
                        if (errno == EINTR) continue;
                        if (errno == EAGAIN || errno == EWOULDBLOCK) {
                            usleep(readBackoffUs);
                            readBackoffUs = std::min<useconds_t>(readBackoffUs + 2000, 10000);
                            continue;
                        }
                        fatalError = (totalSentThisCall == 0);
                        break;
                    } else {
                        readBackoffUs = 2000;
                        remaining -= static_cast<int64_t>(readRes);
                    }
                }
                if (ring.available() > 0) {
                    ssize_t sent = ring.writeToSock(sockFd);
                    if (sent > 0) {
                        stallStartMs = 0;
                        sendBackoffUs = 2000;
                        totalSentThisCall += static_cast<int64_t>(sent);
                        batchBytes += static_cast<int64_t>(sent);
                        g_totalBytesSent.fetch_add(static_cast<int64_t>(sent));

                        int64_t now = nowMillis();
                        int64_t elapsed = now - lastTelemetryMs;
                        if (elapsed >= kTelemetryBatchMs) {
                            int64_t rate = (batchBytes * 1000LL) / std::max<int64_t>(elapsed, 1LL);
                            pushTelemetry(env, telemetryCallback, onProgressMethod, batchBytes, rate, g_activeStreams.load());
                            batchBytes = 0;
                            lastTelemetryMs = now;
                        }
                    } else if (sent < 0) {
                        if (errno == EINTR) continue;
                        if (errno == EAGAIN || errno == EWOULDBLOCK) {
                            int64_t now = nowMillis();
                            if (stallStartMs == 0) stallStartMs = now;
                            if (now - stallStartMs >= kMaxStallMs) {
                                LOGW("ring send stalled for %lld ms; aborting client stream", static_cast<long long>(kMaxStallMs));
                                fatalError = (totalSentThisCall == 0);
                                break;
                            }
                            usleep(sendBackoffUs);
                            sendBackoffUs = std::min<useconds_t>(sendBackoffUs + 2000, 10000);
                            continue;
                        }
                        if (errno != EPIPE && errno != ECONNRESET) {
                            fatalError = (totalSentThisCall == 0);
                        }
                        break;
                    }
                } else if (eof) {
                    break;
                }
            }
        }
    }

    int32_t remainingActive = g_activeStreams.fetch_sub(1) - 1;
    if (remainingActive < 0) remainingActive = 0;
    if (batchBytes > 0) {
        int64_t elapsed = std::max<int64_t>(nowMillis() - lastTelemetryMs, 1LL);
        int64_t rate = (batchBytes * 1000LL) / elapsed;
        pushTelemetry(env, telemetryCallback, onProgressMethod, batchBytes, rate, remainingActive);
    }
    return fatalError ? -EIO : totalSentThisCall;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_misterdownloadmanager_android_engine_NativeStreamEngine_nativeIsAvailable(
    JNIEnv*, jobject) {
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_com_misterdownloadmanager_android_engine_NativeStreamEngine_nativeGetActiveStreams(
    JNIEnv*, jobject) {
    return static_cast<jint>(std::max<int32_t>(0, g_activeStreams.load()));
}

JNIEXPORT jlong JNICALL
Java_com_misterdownloadmanager_android_engine_NativeStreamEngine_nativeGetTotalBytesSent(
    JNIEnv*, jobject) {
    return static_cast<jlong>(g_totalBytesSent.load());
}

JNIEXPORT void JNICALL
Java_com_misterdownloadmanager_android_engine_NativeStreamEngine_nativeSetRingBufferBytes(
    JNIEnv*, jobject, jlong capacityBytes) {
    // Strictly clamp to the fixed 32 MB ring buffer ceiling
    int64_t clamped = std::clamp<int64_t>(capacityBytes, 1024LL * 1024LL, kDefaultRingBufferBytes);
    g_ringBufferCapacity.store(clamped);
    LOGI("Ring buffer capacity set to %lld bytes", static_cast<long long>(clamped));
}

JNIEXPORT void JNICALL
Java_com_misterdownloadmanager_android_engine_NativeStreamEngine_nativeTuneSocket(
    JNIEnv*, jobject, jint sockFd, jint bufferBytes) {
    tuneSocketInternal(static_cast<int>(sockFd), static_cast<int>(bufferBytes));
}

JNIEXPORT jlong JNICALL
Java_com_misterdownloadmanager_android_engine_NativeStreamEngine_nativeSendFile64(
    JNIEnv* env, jobject, jint sockFd, jint fileFd, jlong offset64, jlong length64, jobject callback) {
    return static_cast<jlong>(streamFdRangeImpl(
        env,
        static_cast<int>(sockFd),
        static_cast<int>(fileFd),
        static_cast<int64_t>(offset64),
        static_cast<int64_t>(length64),
        callback
    ));
}

} // extern "C"
