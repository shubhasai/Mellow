import ComposeApp
import Foundation
import PhotosUI
import UIKit
import UniformTypeIdentifiers

/// Photos on notes: the system picker, the copies kept on this device, and requests to the sync server.
/// These are the photo methods of `IosNativeServices`; bytes cross to Kotlin as base64 text.
extension SwiftFirebaseAiBridge {

  // MARK: Picker

  func pickPhoto(maxEdge: Int32, maxBytes: Int64, onDone: @escaping (String?, String?) -> Void) {
    DispatchQueue.main.async {
      guard let presenter = PhotoPicker.topViewController() else {
        onDone(nil, "There is no screen to show the photo picker on.")
        return
      }
      // PHPicker runs out of process and hands over only the chosen photo, so no permission is asked.
      var configuration = PHPickerConfiguration()
      configuration.filter = .images
      configuration.selectionLimit = 1
      let picker = PHPickerViewController(configuration: configuration)
      let coordinator = PhotoPicker(maxEdge: CGFloat(maxEdge), maxBytes: Int(maxBytes), onDone: onDone)
      PhotoPicker.active = coordinator
      picker.delegate = coordinator
      presenter.present(picker, animated: true)
    }
  }

  // MARK: Files on this device

  private static var mediaDirectory: URL? {
    FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?.appendingPathComponent("media", isDirectory: true)
  }

  private static func mediaFile(_ id: String) -> URL? {
    // Ids are UUIDs; anything else is refused so an id can never point outside the folder.
    guard id.range(of: "^[A-Za-z0-9_-]{1,128}$", options: .regularExpression) != nil else { return nil }
    return mediaDirectory?.appendingPathComponent("\(id).jpg")
  }

  func mediaRead(id: String) -> String? {
    guard let file = Self.mediaFile(id), let data = try? Data(contentsOf: file) else { return nil }
    return data.base64EncodedString()
  }

  func mediaWrite(id: String, base64: String) {
    guard let directory = Self.mediaDirectory, let file = Self.mediaFile(id), let data = Data(base64Encoded: base64) else { return }
    try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    try? data.write(to: file, options: .atomic)
  }

  func mediaDelete(id: String) {
    guard let file = Self.mediaFile(id) else { return }
    try? FileManager.default.removeItem(at: file)
  }

  func mediaClear() {
    guard let directory = Self.mediaDirectory else { return }
    try? FileManager.default.removeItem(at: directory)
  }

  // MARK: Sync server

  func httpBytes(method: String, url: String, bearerToken: String, bodyBase64: String?, onDone: @escaping (String, String?) -> Void) {
    guard let target = URL(string: url) else {
      onDone("0", nil)
      return
    }
    var request = URLRequest(url: target, timeoutInterval: 60)
    request.httpMethod = method
    request.setValue("Bearer \(bearerToken)", forHTTPHeaderField: "Authorization")
    if let bodyBase64 {
      guard let body = Data(base64Encoded: bodyBase64) else {
        onDone("0", nil)
        return
      }
      request.setValue("image/jpeg", forHTTPHeaderField: "Content-Type")
      request.httpBody = body
    }
    URLSession.shared.dataTask(with: request) { data, response, _ in
      guard let http = response as? HTTPURLResponse else {
        onDone("0", nil)
        return
      }
      // Only a photo is worth handing back; error bodies are short JSON nobody shows.
      let photo = method == "GET" && (200...299).contains(http.statusCode) ? data?.base64EncodedString() : nil
      onDone(String(http.statusCode), photo)
    }.resume()
  }
}

/// Holds the picker's delegate while it is on screen and turns the chosen photo into a small JPEG.
private final class PhotoPicker: NSObject, PHPickerViewControllerDelegate {
  static var active: PhotoPicker?

  private let maxEdge: CGFloat
  private let maxBytes: Int
  private let onDone: (String?, String?) -> Void

  init(maxEdge: CGFloat, maxBytes: Int, onDone: @escaping (String?, String?) -> Void) {
    self.maxEdge = maxEdge
    self.maxBytes = maxBytes
    self.onDone = onDone
  }

  static func topViewController() -> UIViewController? {
    let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
    let window = scenes.flatMap(\.windows).first(where: \.isKeyWindow) ?? scenes.flatMap(\.windows).first
    var top = window?.rootViewController
    while let presented = top?.presentedViewController { top = presented }
    return top
  }

  func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
    picker.dismiss(animated: true)
    PhotoPicker.active = nil
    guard let provider = results.first?.itemProvider else {
      onDone(nil, nil)
      return
    }
    provider.loadDataRepresentation(forTypeIdentifier: UTType.image.identifier) { data, _ in
      let jpeg = data.flatMap { UIImage(data: $0) }.flatMap { self.smallJpeg($0) }
      DispatchQueue.main.async {
        if let jpeg {
          self.onDone(jpeg.base64EncodedString(), nil)
        } else {
          self.onDone(nil, "That photo could not be read.")
        }
      }
    }
  }

  /// Redraws upright at the edge limit and encodes as JPEG, which leaves the EXIF data (and any location) behind.
  private func smallJpeg(_ image: UIImage) -> Data? {
    let longest = max(image.size.width, image.size.height)
    guard longest > 0 else { return nil }
    let scale = min(1, maxEdge / longest)
    let size = CGSize(width: (image.size.width * scale).rounded(), height: (image.size.height * scale).rounded())
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    format.opaque = true
    let redrawn = UIGraphicsImageRenderer(size: size, format: format).image { _ in
      image.draw(in: CGRect(origin: .zero, size: size))
    }
    for quality in [0.82, 0.7, 0.55, 0.4] {
      if let data = redrawn.jpegData(compressionQuality: quality), data.count <= maxBytes { return data }
    }
    return nil
  }
}