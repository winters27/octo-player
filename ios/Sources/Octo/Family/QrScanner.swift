@preconcurrency import AVFoundation
import CoreImage
import OctoKit
import SwiftUI
import Vision

/// The family QR scanner: the back camera full screen behind a square guide, the line saying
/// what to do, and Cancel. The first family link read closes it with that link.
struct QrScanner: View {
    let found: (FamilyLink) -> Void
    let cancel: () -> Void
    @State private var reader = QrReader()
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        ZStack {
            Color.black.ignoresSafeArea()
            if reader.allowed == true, !reader.problem {
                CameraPreview(session: reader.session)
                    .ignoresSafeArea()
                    .accessibilityHidden(true)
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .strokeBorder(Color.white.opacity(0.8), lineWidth: 2)
                    .frame(width: 240, height: 240)
                    .accessibilityHidden(true)
            }
            VStack(spacing: 12) {
                Spacer()
                Text(line)
                    .font(.octoBody)
                    .foregroundStyle(OctoColor.textPrimary)
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.updatesFrequently)
                GlazeButton(language.t("action.cancel"), size: .medium, lines: 2) {
                    reader.stop()
                    cancel()
                }
            }
            .padding(24)
        }
        .octoOverArt()
        .task {
            reader.found = { [weak reader] link in
                reader?.stop()
                found(link)
            }
            await reader.start()
        }
        .onDisappear { reader.stop() }
    }

    /// In priority: the camera not starting, the camera refused, not yet allowed, a code that
    /// is not a family link, then the hold line.
    private var line: String {
        if reader.problem { return language.t("family.scan.no_camera") }
        if reader.allowed == false { return language.t("family.scan.refused") }
        if reader.allowed == nil { return language.t("family.scan.allow") }
        if reader.wrongCode { return language.t("family.scan.wrong_code") }
        return language.t("family.scan.hold")
    }
}

/// Runs the back camera and reads QR codes from its frames, the latest one only, as they are
/// and with light and dark swapped.
@MainActor
@Observable
final class QrReader {
    /// Nil until the camera permission is answered.
    private(set) var allowed: Bool?
    private(set) var problem = false
    /// A code was read that is not a family link; stays until a family link is read.
    private(set) var wrongCode = false
    @ObservationIgnored var found: ((FamilyLink) -> Void)?
    @ObservationIgnored let session = AVCaptureSession()
    @ObservationIgnored private let sessionQueue = DispatchQueue(label: "app.winters.octo.qr.session")
    @ObservationIgnored private let frames = QrFrames()
    @ObservationIgnored private var done = false

    func start() async {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: allowed = true
        case .notDetermined: allowed = await AVCaptureDevice.requestAccess(for: .video)
        default: allowed = false
        }
        guard allowed == true, !frames.isStopped, !Task.isCancelled else { return }
        frames.setRead { [weak self] text in
            Task { @MainActor in self?.take(text) }
        }
        let session = session
        let frames = frames
        let sessionQueue = sessionQueue
        let started: Bool = await withCheckedContinuation { continuation in
            sessionQueue.async {
                guard !frames.isStopped else {
                    continuation.resume(returning: false)
                    return
                }
                guard let camera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
                      let input = try? AVCaptureDeviceInput(device: camera) else {
                    continuation.resume(returning: false)
                    return
                }
                session.beginConfiguration()
                session.sessionPreset = .high
                guard session.canAddInput(input) else {
                    session.commitConfiguration()
                    continuation.resume(returning: false)
                    return
                }
                session.addInput(input)
                let output = AVCaptureVideoDataOutput()
                output.alwaysDiscardsLateVideoFrames = true
                output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange]
                output.setSampleBufferDelegate(frames, queue: frames.queue)
                guard session.canAddOutput(output) else {
                    session.commitConfiguration()
                    continuation.resume(returning: false)
                    return
                }
                session.addOutput(output)
                session.commitConfiguration()
                guard !frames.isStopped else {
                    output.setSampleBufferDelegate(nil, queue: nil)
                    session.beginConfiguration()
                    for existing in session.inputs { session.removeInput(existing) }
                    for existing in session.outputs { session.removeOutput(existing) }
                    session.commitConfiguration()
                    continuation.resume(returning: false)
                    return
                }
                session.startRunning()
                continuation.resume(returning: session.isRunning)
            }
        }
        if !started && !frames.isStopped { problem = true }
    }

    func stop() {
        found = nil
        frames.stop()
        let session = session
        sessionQueue.async {
            if session.isRunning { session.stopRunning() }
            for output in session.outputs {
                if let video = output as? AVCaptureVideoDataOutput {
                    video.setSampleBufferDelegate(nil, queue: nil)
                }
            }
            if !session.inputs.isEmpty || !session.outputs.isEmpty {
                session.beginConfiguration()
                for input in session.inputs { session.removeInput(input) }
                for output in session.outputs { session.removeOutput(output) }
                session.commitConfiguration()
            }
        }
    }

    private func take(_ text: String) {
        guard !done else { return }
        if let link = parseFamilyLink(text) {
            done = true
            wrongCode = false
            found?(link)
        } else {
            wrongCode = true
        }
    }
}

/// Reads one frame at a time on its own queue; frames that arrive while one is read are dropped.
final class QrFrames: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, @unchecked Sendable {
    let queue = DispatchQueue(label: "app.winters.octo.qr")
    private let lock = NSLock()
    private var read: (@Sendable (String) -> Void)?
    private var stopped = false
    private let context = CIContext(options: [.cacheIntermediates: false])
    private let invert = CIFilter(name: "CIColorInvert")

    var isStopped: Bool { lock.withLock { stopped } }

    func setRead(_ handler: (@Sendable (String) -> Void)?) {
        lock.withLock { read = handler }
    }

    func stop() {
        lock.withLock {
            stopped = true
            read = nil
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        let shouldDecode = lock.withLock { !stopped }
        guard shouldDecode, let pixels = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        guard let text = decode(CIImage(cvPixelBuffer: pixels)) else { return }
        let handler = lock.withLock { stopped ? nil : read }
        handler?(text)
    }

    /// The text of the first QR code in a frame, read as it is and then with light and dark
    /// swapped, or nil when there is none.
    private func decode(_ image: CIImage) -> String? {
        if let text = detect(image) { return text }
        guard let invert else { return nil }
        invert.setValue(image, forKey: kCIInputImageKey)
        defer { invert.setValue(nil, forKey: kCIInputImageKey) }
        guard let swapped = invert.outputImage, let drawn = context.createCGImage(swapped, from: image.extent) else { return nil }
        return detect(CIImage(cgImage: drawn))
    }

    private func detect(_ image: CIImage) -> String? {
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        let handler = VNImageRequestHandler(ciImage: image, options: [:])
        guard (try? handler.perform([request])) != nil else { return nil }
        return request.results?.lazy.compactMap(\.payloadStringValue).first
    }
}

/// The camera's picture, filling its frame.
private struct CameraPreview: UIViewRepresentable {
    let session: AVCaptureSession

    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        view.preview.session = session
        view.preview.videoGravity = .resizeAspectFill
        return view
    }

    func updateUIView(_ view: PreviewView, context: Context) {}

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        private var rotationCoordinator: AVCaptureDevice.RotationCoordinator?
        private var rotationObservation: NSKeyValueObservation?
        private var startObserver: NSObjectProtocol?

        var preview: AVCaptureVideoPreviewLayer {
            // The layer class above makes this layer a preview layer.
            layer as? AVCaptureVideoPreviewLayer ?? AVCaptureVideoPreviewLayer()
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil {
                rotationObservation = nil
                rotationCoordinator = nil
                if let startObserver {
                    NotificationCenter.default.removeObserver(startObserver)
                    self.startObserver = nil
                }
            } else {
                attachRotation()
            }
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            attachRotation()
            applyRotation()
        }

        private func attachRotation() {
            guard window != nil else { return }
            if startObserver == nil, let session = preview.session {
                startObserver = NotificationCenter.default.addObserver(
                    forName: AVCaptureSession.didStartRunningNotification,
                    object: session,
                    queue: .main
                ) { [weak self] _ in
                    MainActor.assumeIsolated {
                        self?.attachRotation()
                        self?.applyRotation()
                    }
                }
            }
            guard rotationCoordinator == nil,
                  let camera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back) else { return }
            let coordinator = AVCaptureDevice.RotationCoordinator(device: camera, previewLayer: preview)
            rotationCoordinator = coordinator
            rotationObservation = coordinator.observe(\.videoRotationAngleForHorizonLevelPreview, options: [.initial, .new]) { [weak self] _, _ in
                Task { @MainActor [weak self] in
                    self?.applyRotation()
                }
            }
            applyRotation()
        }

        private func applyRotation() {
            guard let coordinator = rotationCoordinator,
                  let connection = preview.connection else { return }
            let angle = coordinator.videoRotationAngleForHorizonLevelPreview
            if connection.isVideoRotationAngleSupported(angle) {
                connection.videoRotationAngle = angle
            }
        }
    }
}
