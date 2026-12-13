#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace uta::wave::usbaudio {

/**
 * Lock-free Single-Producer Single-Consumer (SPSC) FIFO ring buffer for low-latency PCM
 * delivery between Media3's Sink thread and the real-time isochronous URB loop.
 */
class SpscRingBuffer {
public:
    static constexpr size_t DEFAULT_CAPACITY = 128 * 1024;

    explicit SpscRingBuffer(size_t capacity = DEFAULT_CAPACITY);
    ~SpscRingBuffer() = default;

    SpscRingBuffer(const SpscRingBuffer&) = delete;
    SpscRingBuffer& operator=(const SpscRingBuffer&) = delete;
    SpscRingBuffer(SpscRingBuffer&&) = delete;
    SpscRingBuffer& operator=(SpscRingBuffer&&) = delete;

    size_t write(const uint8_t* data, size_t size);
    size_t read(uint8_t* dest, size_t size);

    [[nodiscard]] size_t availableRead() const;
    [[nodiscard]] size_t availableWrite() const;

    void flush();

    [[nodiscard]] size_t capacity() const { return capacity_; }

private:
    const size_t capacity_;
    const size_t mask_;
    std::vector<uint8_t> buffer_;

    alignas(64) std::atomic<size_t> write_index_{0};
    alignas(64) std::atomic<size_t> read_index_{0};
};

} // namespace uta::wave::usbaudio
