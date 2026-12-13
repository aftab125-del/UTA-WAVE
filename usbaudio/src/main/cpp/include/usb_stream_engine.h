#pragma once

#include "spsc_ring_buffer.h"
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <linux/usbdevice_fs.h>
#include <thread>
#include <vector>

namespace uta::wave::usbaudio {

/**
 * Isochronous USB Streaming Engine managing URB allocation, submission, and reaping
 * with explicit feedback synchronization over Linux usbdevfs.
 */
class UsbStreamEngine {
public:
    static constexpr size_t NUM_URBS = 8;
    static constexpr size_t PACKETS_PER_URB = 8;
    static constexpr uint32_t MICROFRAMES_PER_SEC = 8000;

    UsbStreamEngine();
    ~UsbStreamEngine();

    UsbStreamEngine(const UsbStreamEngine&) = delete;
    UsbStreamEngine& operator=(const UsbStreamEngine&) = delete;

    static uint32_t calculateNominalPacketSamples(uint32_t sampleRate);

    int startStream(
        int fd,
        int interfaceNumber,
        int altSetting,
        int dataEp,
        int syncEp,
        uint32_t sampleRate,
        uint32_t bitDepth,
        uint32_t channels
    );

    int startStream(int fd, int dataEp, int syncEp, uint32_t sampleRate, uint32_t bitDepth, uint32_t channels) {
        return startStream(fd, 0, 1, dataEp, syncEp, sampleRate, bitDepth, channels);
    }

    int stopStream();

    size_t writeAudio(const uint8_t* buffer, size_t size);

    [[nodiscard]] size_t availableWrite() const { return ring_buffer_.availableWrite(); }

    void setVolumeMultiplier(double multiplier) {
        volume_multiplier_.store(multiplier, std::memory_order_relaxed);
    }

    [[nodiscard]] double getVolumeMultiplier() const {
        return volume_multiplier_.load(std::memory_order_relaxed);
    }

    void flush() {
        if (!streaming_.load(std::memory_order_relaxed)) {
            ring_buffer_.flush();
            fractional_accum_ = 0;
            frames_played_.store(0, std::memory_order_release);
        } else {
            flush_requested_.store(true, std::memory_order_release);
        }
    }

    [[nodiscard]] uint64_t getFramesPlayed() const {
        return frames_played_.load(std::memory_order_relaxed);
    }

    [[nodiscard]] bool isStreaming() const { return streaming_.load(std::memory_order_relaxed); }
    [[nodiscard]] SpscRingBuffer& ringBuffer() { return ring_buffer_; }

private:
    std::atomic<double> volume_multiplier_{1.0};
    std::atomic<uint64_t> frames_played_{0};
    std::atomic<bool> flush_requested_{false};
    void streamLoop();

    std::atomic<bool> streaming_{false};
    std::thread stream_thread_;

    int fd_{-1};
    int interface_number_{0};
    int alt_setting_{1};
    int data_ep_{0};
    int sync_ep_{-1};
    uint32_t sample_rate_{44100};
    uint32_t bit_depth_{16};
    uint32_t channels_{2};
    uint32_t bytes_per_sample_{2};
    uint32_t bytes_per_frame_{4};
    uint32_t intervals_per_sec_{MICROFRAMES_PER_SEC};

    uint32_t fractional_step_{0};
    uint32_t fractional_accum_{0};
    uint32_t feedback_rate_q16_{0};

    SpscRingBuffer ring_buffer_{SpscRingBuffer::DEFAULT_CAPACITY};

    struct UrbContext {
        std::vector<uint8_t> urb_storage;
        std::vector<uint8_t> buffer;
        bool submitted{false};

        usbdevfs_urb* urb() {
            return reinterpret_cast<usbdevfs_urb*>(urb_storage.data());
        }
    };

    std::vector<UrbContext> data_urbs_;
    std::vector<UrbContext> sync_urbs_;
};

} // namespace uta::wave::usbaudio
