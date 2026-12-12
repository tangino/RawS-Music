#include "stereo_spectrum_analyzer.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <vector>

namespace {
constexpr float kPi = 3.14159265358979323846f;
constexpr int kSampleRate = 48000;
constexpr int kPcmFloat32Le = 4;

std::vector<std::uint8_t> makeSineFloatPcm(
    float frequencyHz,
    float amplitude,
    float dcOffset,
    int frames,
    int startFrame = 0
) {
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(frames) * sizeof(float));
    for (int i = 0; i < frames; ++i) {
        const float sample = dcOffset + amplitude * std::sin(
            2.0f * kPi * frequencyHz * static_cast<float>(startFrame + i) / static_cast<float>(kSampleRate)
        );
        std::memcpy(bytes.data() + static_cast<std::size_t>(i) * sizeof(float), &sample, sizeof(float));
    }
    return bytes;
}

float maxBand(const std::array<float, MonoSpectrumAnalyzer::kBandCount>& bands) {
    return *std::max_element(bands.begin(), bands.end());
}

bool feedChunksAndMeasure(
    MonoSpectrumAnalyzer& analyzer,
    float frequencyHz,
    float amplitude,
    float dcOffset,
    int totalFrames,
    int chunkFrames,
    std::array<float, MonoSpectrumAnalyzer::kBandCount>& outBands,
    float& outMinPeakAfterWarmup,
    float& outMaxPeakAfterWarmup
) {
    analyzer.reset();
    outMinPeakAfterWarmup = 1.0f;
    outMaxPeakAfterWarmup = 0.0f;
    for (int pos = 0; pos < totalFrames; pos += chunkFrames) {
        const int n = std::min(chunkFrames, totalFrames - pos);
        auto pcm = makeSineFloatPcm(frequencyHz, amplitude, dcOffset, n, pos);
        if (!analyzer.analyzePcm(
                pcm.data(),
                static_cast<int>(pcm.size()),
                1,
                kSampleRate,
                kPcmFloat32Le,
                32,
                outBands.data(),
                static_cast<int>(outBands.size())
            )) {
            return false;
        }
        if (pos >= 16384) {
            const float peak = maxBand(outBands);
            outMinPeakAfterWarmup = std::min(outMinPeakAfterWarmup, peak);
            outMaxPeakAfterWarmup = std::max(outMaxPeakAfterWarmup, peak);
        }
    }
    return true;
}
} // namespace

int main() {
    MonoSpectrumAnalyzer analyzer;
    std::array<float, MonoSpectrumAnalyzer::kBandCount> bands{};
    float minPeak = 0.0f;
    float maxPeak = 0.0f;

    // 1. 纯直流偏移 + 15 Hz 次声波（-12 dBFS）：人耳听不见，应保持静音/极低状态
    if (!feedChunksAndMeasure(analyzer, 15.0f, 0.25f, 0.15f, 32768, 384, bands, minPeak, maxPeak)) {
        std::cerr << "FAIL: infrasonic analyzePcm failed\n";
        return 1;
    }
    std::cout << "DC + 15Hz (-12 dBFS) maxBand=" << maxPeak << "\n";
    if (maxPeak > 0.05f) {
        std::cerr << "FAIL: infrasonic/DC leaked into spectrum: " << maxPeak << "\n";
        return 1;
    }

    // 2. 30 Hz 极低频录音底噪（-30 dBFS ≈ 0.0316）：应被听感加权大幅抑制
    if (!feedChunksAndMeasure(analyzer, 30.0f, 0.0316f, 0.0f, 32768, 384, bands, minPeak, maxPeak)) {
        std::cerr << "FAIL: 30Hz quiet rumble analyzePcm failed\n";
        return 1;
    }
    std::cout << "30Hz quiet rumble (-30 dBFS) maxBand=" << maxPeak << "\n";
    if (maxPeak > 0.05f) {
        std::cerr << "FAIL: 30Hz quiet rumble too high: " << maxPeak << "\n";
        return 1;
    }

    // 3. 1 kHz 正常中等响度信号（-18 dBFS ≈ 0.1259）：应有清晰饱满响应
    if (!feedChunksAndMeasure(analyzer, 1000.0f, 0.1259f, 0.0f, 32768, 384, bands, minPeak, maxPeak)) {
        std::cerr << "FAIL: 1kHz signal analyzePcm failed\n";
        return 1;
    }
    std::cout << "1kHz medium signal (-18 dBFS) maxBand=" << maxPeak << "\n";
    if (maxPeak < 0.25f) {
        std::cerr << "FAIL: 1kHz medium signal too weak: " << maxPeak << "\n";
        return 1;
    }

    // 4. 60 Hz 有力鼓点（-10 dBFS ≈ 0.316）：重低音仍应保持充足动感
    if (!feedChunksAndMeasure(analyzer, 60.0f, 0.316f, 0.0f, 32768, 384, bands, minPeak, maxPeak)) {
        std::cerr << "FAIL: 60Hz kick analyzePcm failed\n";
        return 1;
    }
    std::cout << "60Hz punchy kick (-10 dBFS) minPeak=" << minPeak << " maxPeak=" << maxPeak << "\n";
    if (maxPeak < 0.18f) {
        std::cerr << "FAIL: 60Hz punchy kick too weak: " << maxPeak << "\n";
        return 1;
    }
    if ((maxPeak - minPeak) > 0.08f) {
        std::cerr << "FAIL: 60Hz 8ms chunking ripple too large: " << (maxPeak - minPeak) << "\n";
        return 1;
    }

    std::cout << "ALL SPECTRUM TESTS PASSED\n";
    return 0;
}
