import ComposeApp
import FirebaseAILogic
import FirebaseAppCheck
import FirebaseAuth
import FirebaseCore
import FirebaseRemoteConfig
import Foundation
import Network
import UIKit
#if canImport(GoogleSignIn)
  import GoogleSignIn
#endif

/// The Swift half of the iOS platform services. Firebase's Apple SDKs are Swift-only, so the
/// shared Kotlin code reaches them through the `IosNativeServices` protocol exported by ComposeApp.
///
/// Inference uses Firebase AI Logic's hybrid model: Apple Foundation Models on device, with cloud
/// Gemini as the fallback, according to the mode Kotlin's HybridRouter picked.
final class SwiftFirebaseAiBridge: NSObject, IosNativeServices {
  private static let generateTimeout: TimeInterval = 60
  private static let cloudTimeout: TimeInterval = 180

  private static let configDefaults: [String: NSObject] = [
    "fast_model": "gemini-3.5-flash-lite" as NSString,
    "deep_model": "gemini-4-hydrogen" as NSString,
    "cloud_thinking": "MEDIUM" as NSString,
    "ios_input_token_budget": 2500 as NSNumber,
    "android_input_token_budget": 2500 as NSNumber,
    "web_input_token_budget": 6000 as NSNumber,
  ]

  private let firebaseReady: Bool
  private let appCheckProvider: String
  private let monitor = NWPathMonitor()
  private let voice = SwiftVoiceBridge()
  private let health = SwiftHealthKitBridge()
  private let reminders = SwiftReminderScheduler()
  private let stateLock = NSLock()
  private var online = true

  /// Configures Firebase. Must run before any other Firebase call, so create this in `App.init()`.
  override init() {
    // Without GoogleService-Info.plist `FirebaseApp.configure()` would crash; run unconfigured instead.
    if Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil {
      // App Check has to be set up before `configure()`. Debug and simulator builds print a debug
      // token to the Xcode console; register it in the Firebase console.
      #if DEBUG || targetEnvironment(simulator)
        AppCheck.setAppCheckProviderFactory(AppCheckDebugProviderFactory())
        appCheckProvider = "debug"
      #else
        AppCheck.setAppCheckProviderFactory(AppAttestProviderFactory())
        appCheckProvider = "appAttest"
      #endif
      FirebaseApp.configure()
      firebaseReady = true
    } else {
      print("[mellow] GoogleService-Info.plist is missing; Firebase is not configured.")
      appCheckProvider = "none"
      firebaseReady = false
    }
    super.init()

    monitor.pathUpdateHandler = { [weak self] path in
      guard let self else { return }
      self.stateLock.lock()
      self.online = path.status == .satisfied
      self.stateLock.unlock()
    }
    monitor.start(queue: DispatchQueue(label: "com.olyxit.mellow.network"))

    // Guest sign-in is best effort: the app works without it.
    if firebaseReady, Auth.auth().currentUser == nil {
      Auth.auth().signInAnonymously { _, error in
        if let error { print("[mellow] Anonymous sign-in unavailable: \(error.localizedDescription)") }
      }
    }
  }

  // MARK: IosNativeServices

  func generate(mode: String, cloudModel: String, prompt: String, thinking: String?, plainText: Bool,
                onDone: @escaping (String?, String?, String?, String?) -> Void) {
    guard firebaseReady else {
      onDone(nil, nil, "OTHER", "Firebase is not configured: add GoogleService-Info.plist.")
      return
    }
    let timeout = mode == "ONLY_IN_CLOUD" ? Self.cloudTimeout : Self.generateTimeout
    let started = Date()

    Task {
      do {
        let (text, modelVersion) = try await Self.withTimeout(seconds: timeout) {
          let ai = FirebaseAI.firebaseAI(backend: .googleAI())
          // A fresh session per call: every prompt is stateless and carries its own context.
          let session = ai.generativeModelSession(model: Self.provider(mode: mode, cloudModel: cloudModel))
          // How hard the cloud model thinks. It only reaches Gemini; the on-device model ignores it.
          let options = Self.options(thinking: thinking)
          #if canImport(FoundationModels)
            // A plain-text request (Milo's router and chat answers) skips guided generation.
            if !plainText, #available(iOS 26.0, *) {
              // Guided generation: the model can only produce Milo's reply shape. The prompt
              // already describes every field, so the schema is not repeated in it.
              do {
                let response = try await session.respond(
                  to: prompt, generating: MiloReply.self, includeSchemaInPrompt: false, options: options
                )
                let json = try JSONEncoder().encode(response.content)
                return (String(decoding: json, as: UTF8.self), response.rawResponse.modelVersion)
              } catch is CancellationError {
                throw CancellationError()
              } catch {
                // Guided generation is not dependable everywhere (it fails in the Simulator), so
                // fall back to free text; the shared parser is tolerant of imperfect JSON.
                print("[mellow] guided generation failed, retrying as plain text: \(error)")
              }
            }
          #endif
          // A session that already failed a turn is not reused.
          let plain = ai.generativeModelSession(model: Self.provider(mode: mode, cloudModel: cloudModel))
          let response = try await plain.respond(to: prompt, options: options)
          return (response.content, response.rawResponse.modelVersion)
        }
        print("[mellow] generate done in \(Int(Date().timeIntervalSince(started) * 1000)) ms, model=\(modelVersion)")
        onDone(text, modelVersion, nil, nil)
      } catch {
        print("[mellow] generate failed after \(Int(Date().timeIntervalSince(started) * 1000)) ms: \(error)")
        onDone(nil, nil, self.kind(for: error, mode: mode), Self.describe(error))
      }
    }
  }

  private static func options(thinking: String?) -> GenerationConfig {
    let level: ThinkingConfig.ThinkingLevel?
    switch thinking {
    case "MINIMAL": level = .minimal
    case "LOW": level = .low
    case "MEDIUM": level = .medium
    case "HIGH": level = .high
    default: level = nil
    }
    guard let level else { return GenerationConfig() }
    return GenerationConfig(thinkingConfig: ThinkingConfig(thinkingLevel: level))
  }

  func statusLine() -> String {
    guard firebaseReady else { return "configured=false (GoogleService-Info.plist missing)" }
    let onDevice: String
    switch FirebaseAI.SystemLanguageModel.default.availability {
    case .available: onDevice = "available"
    case let .unavailable(reason): onDevice = "unavailable(\(reason))"
    }
    return [
      "configured=true",
      "onDevice=\(onDevice)",
      "appCheck=\(appCheckProvider)",
      "auth=\(Auth.auth().currentUser.map { $0.isAnonymous ? "guest" : "google" } ?? "none")",
      "online=\(isOnline())",
    ].joined(separator: " · ")
  }

  func fetchRemoteConfig(onDone: @escaping (String?) -> Void) {
    guard firebaseReady else {
      onDone(nil)
      return
    }
    let remoteConfig = RemoteConfig.remoteConfig()
    let settings = RemoteConfigSettings()
    settings.minimumFetchInterval = 3600
    remoteConfig.configSettings = settings
    remoteConfig.setDefaults(Self.configDefaults)
    remoteConfig.fetchAndActivate { _, error in
      // A failed fetch still leaves the defaults (or the last activated values) readable.
      if let error { print("[mellow] Remote Config fetch failed: \(error.localizedDescription)") }
      var values: [String: Any] = [:]
      for (key, fallback) in Self.configDefaults {
        let value = remoteConfig.configValue(forKey: key)
        values[key] = fallback is NSNumber ? value.numberValue : (value.stringValue as Any)
      }
      let data = try? JSONSerialization.data(withJSONObject: values)
      onDone(data.flatMap { String(data: $0, encoding: .utf8) })
    }
  }

  func isOnline() -> Bool {
    stateLock.lock()
    defer { stateLock.unlock() }
    return online
  }

  // MARK: Voice, health and reminders

  func startVoice(onPartial: @escaping (String) -> Void, onDone: @escaping (String?, String?) -> Void) {
    voice.start(onPartial: onPartial, onDone: onDone)
  }

  func stopVoice() {
    voice.stop()
  }

  func readHealth(days: Int32, onDone: @escaping (String?) -> Void) {
    health.read(days: Int(days), onDone: onDone)
  }

  func healthAvailable() -> Bool {
    health.available
  }

  func scheduleReminders(json: String, onDone: @escaping (String) -> Void) {
    reminders.schedule(json: json, onDone: onDone)
  }

  // MARK: Sync

  func idToken(onDone: @escaping (String?) -> Void) {
    guard firebaseReady, let user = Auth.auth().currentUser else {
      onDone(nil)
      return
    }
    user.getIDToken { token, _ in onDone(token) }
  }

  func httpPost(url: String, bearerToken: String, body: String, onDone: @escaping (String, String) -> Void) {
    guard let target = URL(string: url) else {
      onDone("0", "Invalid URL")
      return
    }
    var request = URLRequest(url: target, timeoutInterval: 30)
    request.httpMethod = "POST"
    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    request.setValue("Bearer \(bearerToken)", forHTTPHeaderField: "Authorization")
    request.httpBody = body.data(using: .utf8)
    URLSession.shared.dataTask(with: request) { data, response, error in
      guard let http = response as? HTTPURLResponse else {
        onDone("0", error?.localizedDescription ?? "No response")
        return
      }
      onDone(String(http.statusCode), data.flatMap { String(data: $0, encoding: .utf8) } ?? "")
    }.resume()
  }

  // MARK: Account

  func account() -> String? {
    guard firebaseReady, let user = Auth.auth().currentUser else { return nil }
    var fields: [String: Any] = ["uid": user.uid, "isGuest": user.isAnonymous]
    if let label = user.email ?? user.providerData.first(where: { $0.providerID == "google.com" })?.email ?? user.displayName {
      fields["label"] = label
    }
    let data = try? JSONSerialization.data(withJSONObject: fields)
    return data.flatMap { String(data: $0, encoding: .utf8) }
  }

  func signInWithGoogle(onDone: @escaping (String?, String?) -> Void) {
    guard firebaseReady else {
      onDone(nil, "Firebase is not configured: add GoogleService-Info.plist.")
      return
    }
    #if canImport(GoogleSignIn)
      DispatchQueue.main.async {
        guard let clientID = FirebaseApp.app()?.options.clientID else {
          onDone(self.account(), "GoogleService-Info.plist has no CLIENT_ID. Enable Google sign-in in Firebase and download it again.")
          return
        }
        // GoogleSignIn raises an exception when the callback URL scheme is missing; check first.
        let scheme = clientID.split(separator: ".").reversed().joined(separator: ".")
        let urlTypes = Bundle.main.object(forInfoDictionaryKey: "CFBundleURLTypes") as? [[String: Any]] ?? []
        let schemes = urlTypes.flatMap { $0["CFBundleURLSchemes"] as? [String] ?? [] }
        guard schemes.contains(where: { $0.caseInsensitiveCompare(scheme) == .orderedSame }) else {
          onDone(self.account(), "Set GOOGLE_REVERSED_CLIENT_ID in iosApp/Local.xcconfig to the REVERSED_CLIENT_ID from GoogleService-Info.plist, then rebuild.")
          return
        }
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first { $0.activationState == .foregroundActive }
          ?? UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        guard var presenter = scene?.windows.first(where: \.isKeyWindow)?.rootViewController ?? scene?.windows.first?.rootViewController else {
          onDone(self.account(), "There is no screen to show the sign-in on.")
          return
        }
        while let presented = presenter.presentedViewController { presenter = presented }

        GIDSignIn.sharedInstance.configuration = GIDConfiguration(clientID: clientID)
        GIDSignIn.sharedInstance.signIn(withPresenting: presenter) { result, error in
          if let error {
            let cancelled = (error as NSError).code == GIDSignInError.canceled.rawValue
            onDone(self.account(), cancelled ? "Sign-in was cancelled." : error.localizedDescription)
            return
          }
          guard let user = result?.user, let idToken = user.idToken?.tokenString else {
            onDone(self.account(), "Google did not return an ID token.")
            return
          }
          let credential = GoogleAuthProvider.credential(withIDToken: idToken, accessToken: user.accessToken.tokenString)
          let finish: (Error?) -> Void = { error in onDone(self.account(), error?.localizedDescription) }
          // Upgrade the guest in place so its user id is kept; if this Google account already
          // has a Mellow user, switch to that one instead.
          if let current = Auth.auth().currentUser, current.isAnonymous {
            current.link(with: credential) { _, error in
              if let error = error as NSError?, error.code == AuthErrorCode.credentialAlreadyInUse.rawValue {
                let existing = error.userInfo[AuthErrorUserInfoUpdatedCredentialKey] as? AuthCredential ?? credential
                Auth.auth().signIn(with: existing) { _, error in finish(error) }
              } else {
                finish(error)
              }
            }
          } else {
            Auth.auth().signIn(with: credential) { _, error in finish(error) }
          }
        }
      }
    #else
      onDone(account(), "This build does not include the GoogleSignIn package.")
    #endif
  }

  func signOut(onDone: @escaping (String?, String?) -> Void) {
    guard firebaseReady else {
      onDone(nil, "Firebase is not configured: add GoogleService-Info.plist.")
      return
    }
    do {
      #if canImport(GoogleSignIn)
        GIDSignIn.sharedInstance.signOut()
      #endif
      try Auth.auth().signOut()
    } catch {
      onDone(account(), error.localizedDescription)
      return
    }
    Auth.auth().signInAnonymously { _, error in onDone(self.account(), error?.localizedDescription) }
  }

  // MARK: Helpers

  private static func provider(mode: String, cloudModel: String) -> any LanguageModelProvider {
    // The Simulator lacks the assets for the default guardrails' sensitive-content check and
    // fails every request with "data couldn't be read because it is missing". Real devices keep
    // the default guardrails.
    #if targetEnvironment(simulator)
      let guardrails = FirebaseAI.SystemLanguageModel.Guardrails.permissiveContentTransformations
    #else
      let guardrails = FirebaseAI.SystemLanguageModel.Guardrails.default
    #endif
    let system = FirebaseAI.SystemLanguageModel(useCase: .general, guardrails: guardrails)
    let cloud = GeminiModelProvider.geminiModel(name: cloudModel)
    switch mode {
    case "ONLY_ON_DEVICE": return system
    case "ONLY_IN_CLOUD": return cloud
    default: return HybridModelProvider.hybridModel(primary: system, secondary: cloud)
    }
  }

  private func kind(for error: Error, mode: String) -> String {
    let text = "\(error)".lowercased()
    // An overloaded model counts as rate limited, so Plan Builder retries once on the fast model.
    let busy = ["429", "quota", "resource_exhausted", "503", "high demand", "overloaded"]
    if busy.contains(where: text.contains) { return "RATE_LIMITED" }
    if case GenerativeModelSession.GenerationError.assetsUnavailable = error { return "ON_DEVICE_UNAVAILABLE" }
    if mode == "ONLY_ON_DEVICE" { return "ON_DEVICE_UNAVAILABLE" }
    if !isOnline() { return "OFFLINE" }
    return "OTHER"
  }

  private static func describe(_ error: Error) -> String {
    if error is TimeoutError { return error.localizedDescription }
    return "\(error)"
  }

  private struct TimeoutError: LocalizedError {
    let seconds: TimeInterval
    var errorDescription: String? { "The model did not answer within \(Int(seconds)) seconds." }
  }

  /// A small model can occasionally run away; never leave the app waiting forever.
  private static func withTimeout<T: Sendable>(seconds: TimeInterval,
                                               _ work: @escaping @Sendable () async throws -> T) async throws -> T {
    try await withThrowingTaskGroup(of: T.self) { group in
      group.addTask { try await work() }
      group.addTask {
        try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
        throw TimeoutError(seconds: seconds)
      }
      defer { group.cancelAll() }
      return try await group.next()!
    }
  }
}
