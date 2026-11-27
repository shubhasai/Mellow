import AVFoundation
import Foundation
import Speech

/// Voice input with Apple's speech recognizer, restricted to on-device recognition so audio never
/// leaves the phone and it keeps working in Airplane Mode.
final class SwiftVoiceBridge {
  private let recognizer = SFSpeechRecognizer(locale: Locale(identifier: "en-US"))
  private let engine = AVAudioEngine()
  private var request: SFSpeechAudioBufferRecognitionRequest?
  private var task: SFSpeechRecognitionTask?
  private var onDone: ((String?, String?) -> Void)?
  private var latest = ""
  /// Counts recordings, so a late fallback from one cannot end the next.
  private var session = 0

  /// Callbacks arrive on the main thread. `onDone` fires exactly once with (text, error).
  func start(onPartial: @escaping (String) -> Void, onDone: @escaping (String?, String?) -> Void) {
    DispatchQueue.main.async {
      guard self.onDone == nil else {
        onDone(nil, "Already listening.")
        return
      }
      self.onDone = onDone
      self.latest = ""
      self.session += 1
      SFSpeechRecognizer.requestAuthorization { status in
        guard status == .authorized else {
          self.finish(text: nil, error: "Speech recognition is not allowed. Enable it in Settings → Mellow.")
          return
        }
        AVAudioApplication.requestRecordPermission { granted in
          DispatchQueue.main.async {
            guard granted else {
              self.finish(text: nil, error: "Microphone access is not allowed. Enable it in Settings → Mellow.")
              return
            }
            self.begin(onPartial: onPartial)
          }
        }
      }
    }
  }

  /// Stops the microphone; the recognizer then delivers its final transcript.
  func stop() {
    DispatchQueue.main.async {
      guard self.onDone != nil else { return }
      self.stopAudio()
      // If the recognizer never reports a final result, hand back what was heard so far.
      let stopped = self.session
      DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
        guard self.session == stopped else { return }
        self.finish(text: self.latest.isEmpty ? nil : self.latest, error: self.latest.isEmpty ? "Nothing was heard." : nil)
      }
    }
  }

  private func begin(onPartial: @escaping (String) -> Void) {
    guard let recognizer, recognizer.isAvailable else {
      finish(text: nil, error: "Speech recognition is not available right now.")
      return
    }
    guard recognizer.supportsOnDeviceRecognition else {
      finish(text: nil, error: "On-device speech recognition is not available on this device, so nothing was recorded.")
      return
    }
    do {
      let session = AVAudioSession.sharedInstance()
      try session.setCategory(.record, mode: .measurement, options: .duckOthers)
      try session.setActive(true, options: .notifyOthersOnDeactivation)

      let request = SFSpeechAudioBufferRecognitionRequest()
      request.shouldReportPartialResults = true
      request.requiresOnDeviceRecognition = true
      self.request = request

      let input = engine.inputNode
      let format = input.outputFormat(forBus: 0)
      guard format.sampleRate > 0, format.channelCount > 0 else {
        finish(text: nil, error: "No microphone input is available.")
        return
      }
      input.removeTap(onBus: 0)
      input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
        request.append(buffer)
      }
      engine.prepare()
      try engine.start()

      task = recognizer.recognitionTask(with: request) { [weak self] result, error in
        DispatchQueue.main.async {
          guard let self, self.onDone != nil else { return }
          if let result {
            self.latest = result.bestTranscription.formattedString
            onPartial(self.latest)
            if result.isFinal { self.finish(text: self.latest, error: nil) }
          } else if let error {
            // Stopping the microphone can surface as an error after speech was already captured.
            if self.latest.isEmpty {
              self.finish(text: nil, error: error.localizedDescription)
            } else {
              self.finish(text: self.latest, error: nil)
            }
          }
        }
      }
    } catch {
      finish(text: nil, error: "Could not start the microphone: \(error.localizedDescription)")
    }
  }

  private func stopAudio() {
    if engine.isRunning {
      engine.stop()
      engine.inputNode.removeTap(onBus: 0)
    }
    request?.endAudio()
  }

  private func finish(text: String?, error: String?) {
    DispatchQueue.main.async {
      guard let done = self.onDone else { return }
      self.onDone = nil
      self.stopAudio()
      self.task?.cancel()
      self.task = nil
      self.request = nil
      try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
      done(text, error)
    }
  }
}
