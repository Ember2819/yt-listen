import AVFoundation
import MediaToolbox
import Accelerate
import os

/// Spectrum and loudness shared between the audio thread and the visualizer. The audio thread only does FFT work
/// while [analyze] is on (Now Playing visible, app in the foreground), so playback in the background costs nothing extra.
final class SpectrumBus: @unchecked Sendable {
    static let bandCount = 16

    private var lock = os_unfair_lock()
    private var bands = [Float](repeating: 0, count: SpectrumBus.bandCount)
    private var level: Float = 0
    private var beat: Float = 0
    private var beatTime: Double = 0

    private var enabled = false
    private var haptics = false
    func setHaptics(_ on: Bool) {
        os_unfair_lock_lock(&lock)
        haptics = on
        os_unfair_lock_unlock(&lock)
    }
    var analyze: Bool {
        get {
            guard os_unfair_lock_trylock(&lock) else { return false }
            defer { os_unfair_lock_unlock(&lock) }
            return enabled || haptics
        }
        set {
            os_unfair_lock_lock(&lock)
            enabled = newValue
            os_unfair_lock_unlock(&lock)
        }
    }

    struct Frame {
        var bands: [Float]
        var level: Float
        var beat: Float         // 0...1, jumps on a beat and decays
        var beatAge: Double     // seconds since the last beat
    }

    func publish(bands newBands: [Float], level newLevel: Float, beatNow: Bool) {
        // A late visual frame is preferable to blocking a real-time audio callback.
        guard os_unfair_lock_trylock(&lock) else { return }
        for i in 0..<min(newBands.count, bands.count) {
            // Fast attack, slow release, so motion reads as smooth on screen.
            let v = newBands[i]
            bands[i] = v > bands[i] ? bands[i] * 0.35 + v * 0.65 : bands[i] * 0.86 + v * 0.14
        }
        level = level * 0.8 + newLevel * 0.2
        if beatNow { beat = 1; beatTime = CACurrentMediaTime() } else { beat *= 0.9 }
        os_unfair_lock_unlock(&lock)
    }

    func snapshot() -> Frame {
        os_unfair_lock_lock(&lock)
        defer { os_unfair_lock_unlock(&lock) }
        // Copy on the UI side so the audio callback never has to copy shared array storage.
        return Frame(bands: bands.map { $0 }, level: level, beat: beat, beatAge: CACurrentMediaTime() - beatTime)
    }

    func reset() {
        os_unfair_lock_lock(&lock)
        for i in bands.indices { bands[i] = 0 }
        level = 0
        beat = 0
        os_unfair_lock_unlock(&lock)
    }
}

/// State of one tap: format, FFT scratch space, gain and silence tracking. Owned by the tap (retained in its storage).
final class TapContext {
    let bus: SpectrumBus
    // The player can change these while the tap is running. The audio thread
    // keeps its last snapshot if the UI is in the middle of updating it.
    private var settingsLock = os_unfair_lock()
    private var requested: (gain: Float, skip: Bool) = (1, false)
    private var targetGain: Float = 1
    private var skipSilence = false

    func configure(gain: Float, skipSilence: Bool) {
        os_unfair_lock_lock(&settingsLock)
        requested = (gain, skipSilence)
        os_unfair_lock_unlock(&settingsLock)
    }

    var onSilenceChanged: ((Bool) -> Void)?

    fileprivate var sampleRate: Double = 44_100
    fileprivate var isFloat = true
    fileprivate var isNonInterleaved = true
    fileprivate var channels = 2
    fileprivate var gainNow: Float = 1

    fileprivate let fftSize = 1024
    fileprivate var fftSetup: FFTSetup?
    fileprivate var window: [Float]
    fileprivate var mono: [Float]
    fileprivate var windowed: [Float]
    fileprivate var fill = 0
    fileprivate var real: [Float]
    fileprivate var imag: [Float]
    fileprivate var mags: [Float]
    fileprivate var bandEdges: [Int] = []
    fileprivate var measured = [Float](repeating: 0, count: SpectrumBus.bandCount)
    fileprivate var energyHistory = [Float](repeating: 0, count: 43)
    fileprivate var energyIndex = 0
    fileprivate var lastBeat: Double = 0
    fileprivate var silentFrames = 0
    fileprivate var silent = false

    init(bus: SpectrumBus) {
        self.bus = bus
        window = [Float](repeating: 0, count: fftSize)
        vDSP_hann_window(&window, vDSP_Length(fftSize), Int32(vDSP_HANN_NORM))
        mono = [Float](repeating: 0, count: fftSize)
        windowed = [Float](repeating: 0, count: fftSize)
        real = [Float](repeating: 0, count: fftSize / 2)
        imag = [Float](repeating: 0, count: fftSize / 2)
        mags = [Float](repeating: 0, count: fftSize / 2)
        fftSetup = vDSP_create_fftsetup(vDSP_Length(log2(Float(fftSize))), FFTRadix(kFFTRadix2))
    }

    deinit { if let s = fftSetup { vDSP_destroy_fftsetup(s) } }

    fileprivate func prepare(_ asbd: AudioStreamBasicDescription) {
        sampleRate = asbd.mSampleRate > 0 ? asbd.mSampleRate : 44_100
        isFloat = asbd.mFormatFlags & kAudioFormatFlagIsFloat != 0 && asbd.mBitsPerChannel == 32
        isNonInterleaved = asbd.mFormatFlags & kAudioFormatFlagIsNonInterleaved != 0
        channels = Int(max(1, asbd.mChannelsPerFrame))
        // Log-spaced bands from ~40 Hz to ~16 kHz.
        let bins = fftSize / 2
        let lo = 40.0, hi = min(16_000.0, sampleRate / 2 - 1)
        bandEdges = (0...SpectrumBus.bandCount).map { i in
            let f = lo * pow(hi / lo, Double(i) / Double(SpectrumBus.bandCount))
            return min(bins - 1, max(1, Int(f / (sampleRate / Double(fftSize)))))
        }
        fill = 0
    }

    fileprivate func process(_ list: UnsafeMutableAudioBufferListPointer, frames: Int) {
        guard isFloat, frames > 0 else { return }
        if os_unfair_lock_trylock(&settingsLock) {
            targetGain = requested.gain
            skipSilence = requested.skip
            os_unfair_lock_unlock(&settingsLock)
            if !skipSilence { silentFrames = 0; silent = false }
        }
        // Gain with a gentle peak limiter.
        if targetGain != 1 || gainNow != 1 {
            var peak: Float = 0
            for buf in list {
                guard let p = buf.mData?.assumingMemoryBound(to: Float.self) else { continue }
                var m: Float = 0
                vDSP_maxmgv(p, 1, &m, vDSP_Length(Int(buf.mDataByteSize) / 4))
                peak = max(peak, m)
            }
            var g = targetGain
            if peak * g > 0.97 { g = 0.97 / max(peak, 0.0001) }
            gainNow = g < gainNow ? g : gainNow + (g - gainNow) * 0.05
            if abs(gainNow - g) < 0.0001 { gainNow = g }
            var gg = gainNow
            for buf in list {
                guard let p = buf.mData?.assumingMemoryBound(to: Float.self) else { continue }
                vDSP_vsmul(p, 1, &gg, p, 1, vDSP_Length(Int(buf.mDataByteSize) / 4))
            }
        }

        let analyze = bus.analyze
        guard analyze || skipSilence else { return }

        // Mono mix of the first channel(s).
        guard let first = list.first?.mData?.assumingMemoryBound(to: Float.self) else { return }
        let stride = isNonInterleaved ? 1 : channels
        var rms: Float = 0
        vDSP_rmsqv(first, vDSP_Stride(stride), &rms, vDSP_Length(frames))

        if skipSilence {
            let isQuiet = rms < 0.004
            silentFrames = isQuiet ? silentFrames + frames : 0
            let nowSilent = silentFrames > Int(sampleRate * 0.35)
            if nowSilent != silent {
                silent = nowSilent
                let cb = onSilenceChanged
                DispatchQueue.main.async { cb?(nowSilent) }
            }
        }
        guard analyze, let setup = fftSetup else { fill = 0; return }

        var i = 0
        while i < frames {
            let n = min(fftSize - fill, frames - i)
            mono.withUnsafeMutableBufferPointer { m in
                for k in 0..<n { m[fill + k] = first[(i + k) * stride] }
            }
            fill += n
            i += n
            if fill == fftSize {
                fill = 0
                analyzeBlock(setup, rms: rms)
            }
        }
    }

    private func analyzeBlock(_ setup: FFTSetup, rms: Float) {
        vDSP_vmul(mono, 1, window, 1, &windowed, 1, vDSP_Length(fftSize))
        let half = fftSize / 2
        real.withUnsafeMutableBufferPointer { rp in
            imag.withUnsafeMutableBufferPointer { ip in
                var split = DSPSplitComplex(realp: rp.baseAddress!, imagp: ip.baseAddress!)
                windowed.withUnsafeBufferPointer { wp in
                    wp.baseAddress!.withMemoryRebound(to: DSPComplex.self, capacity: half) { cp in
                        vDSP_ctoz(cp, 2, &split, 1, vDSP_Length(half))
                    }
                }
                vDSP_fft_zrip(setup, &split, 1, vDSP_Length(log2(Float(fftSize))), FFTDirection(FFT_FORWARD))
                vDSP_zvabs(&split, 1, &mags, 1, vDSP_Length(half))
            }
        }
        var scale: Float = 2.0 / Float(fftSize)
        vDSP_vsmul(mags, 1, &scale, &mags, 1, vDSP_Length(half))

        for b in 0..<SpectrumBus.bandCount {
            let lo = bandEdges[b], hi = max(bandEdges[b] + 1, bandEdges[b + 1])
            var sum: Float = 0
            for k in lo..<min(hi, half) { sum = max(sum, mags[k]) }
            // Perceptual scaling: dB, mapped to 0...1.
            let db = 20 * log10(max(sum, 1e-6))
            measured[b] = max(0, min(1, (db + 62) / 50))
        }
        // Beat: low-band energy well above its recent average.
        let low = measured[0..<3].reduce(0, +) / 3
        let avg = energyHistory.reduce(0, +) / Float(energyHistory.count)
        energyHistory[energyIndex] = low
        energyIndex = (energyIndex + 1) % energyHistory.count
        let now = CACurrentMediaTime()
        let isBeat = low > avg * 1.28 && low > 0.32 && now - lastBeat > 0.28
        if isBeat { lastBeat = now }
        bus.publish(bands: measured, level: min(1, rms * 4), beatNow: isBeat)
    }
}

enum AudioTap {
    /// An audio mix running [context] over [track]'s decoded audio; nil if the tap can't be made.
    static func mix(for track: AVAssetTrack, context: TapContext) -> AVAudioMix? {
        var callbacks = MTAudioProcessingTapCallbacks(
            version: kMTAudioProcessingTapCallbacksVersion_0,
            clientInfo: UnsafeMutableRawPointer(Unmanaged.passRetained(context).toOpaque()),
            init: tapInit,
            finalize: tapFinalize,
            prepare: tapPrepare,
            unprepare: nil,
            process: tapProcess
        )
        var tap: Unmanaged<MTAudioProcessingTap>?
        let status = MTAudioProcessingTapCreate(kCFAllocatorDefault, &callbacks, kMTAudioProcessingTapCreationFlag_PostEffects, &tap)
        guard status == noErr, let t = tap?.takeRetainedValue() else {
            Unmanaged<TapContext>.fromOpaque(callbacks.clientInfo!).release()
            return nil
        }
        let params = AVMutableAudioMixInputParameters(track: track)
        params.audioTapProcessor = t
        let mix = AVMutableAudioMix()
        mix.inputParameters = [params]
        return mix
    }
}

private let tapInit: MTAudioProcessingTapInitCallback = { _, clientInfo, storageOut in
    storageOut.pointee = clientInfo
}

private let tapFinalize: MTAudioProcessingTapFinalizeCallback = { tap in
    Unmanaged<TapContext>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).release()
}

private let tapPrepare: MTAudioProcessingTapPrepareCallback = { tap, _, format in
    let ctx = Unmanaged<TapContext>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
    ctx.prepare(format.pointee)
}

private let tapProcess: MTAudioProcessingTapProcessCallback = { tap, frames, _, bufferList, framesOut, flagsOut in
    let status = MTAudioProcessingTapGetSourceAudio(tap, frames, bufferList, flagsOut, nil, framesOut)
    guard status == noErr else { return }
    let ctx = Unmanaged<TapContext>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
    ctx.process(UnsafeMutableAudioBufferListPointer(bufferList), frames: Int(framesOut.pointee))
}
