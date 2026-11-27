import Foundation
import UserNotifications

/// Local notifications for the reminders the shared `ReminderPlanner` asks for. Scheduling is a
/// full replace: whatever is pending from Mellow is removed and the new plan is added, so a dose
/// that has been logged simply disappears on the next sync.
final class SwiftReminderScheduler: NSObject, UNUserNotificationCenterDelegate {
  private static let prefix = "mellow."
  /// iOS keeps at most 64 pending local notifications per app.
  private static let limit = 60

  private let center = UNUserNotificationCenter.current()

  private struct Reminder: Decodable {
    let id: String
    let title: String
    let body: String
    let year: Int
    let month: Int
    let day: Int
    let hour: Int
    let minute: Int
  }

  override init() {
    super.init()
    center.delegate = self
  }

  func schedule(json: String, onDone: @escaping (String) -> Void) {
    guard let data = json.data(using: .utf8), let reminders = try? JSONDecoder().decode([Reminder].self, from: data) else {
      onDone("Could not read the reminder plan.")
      return
    }
    center.requestAuthorization(options: [.alert, .sound, .badge]) { granted, _ in
      guard granted else {
        onDone("Notifications are not allowed. Enable them in Settings → Mellow.")
        return
      }
      self.center.getPendingNotificationRequests { pending in
        let ours = pending.map(\.identifier).filter { $0.hasPrefix(Self.prefix) }
        self.center.removePendingNotificationRequests(withIdentifiers: ours)

        let kept = reminders.prefix(Self.limit)
        for reminder in kept {
          let content = UNMutableNotificationContent()
          content.title = reminder.title
          content.body = reminder.body
          content.sound = .default
          var when = DateComponents()
          when.year = reminder.year
          when.month = reminder.month
          when.day = reminder.day
          when.hour = reminder.hour
          when.minute = reminder.minute
          let trigger = UNCalendarNotificationTrigger(dateMatching: when, repeats: false)
          self.center.add(UNNotificationRequest(identifier: Self.prefix + reminder.id, content: content, trigger: trigger))
        }
        var summary = "scheduled \(kept.count), replacing \(ours.count) pending"
        if reminders.count > kept.count { summary += " (\(reminders.count - kept.count) beyond iOS's limit were left out)" }
        onDone(summary + ".")
      }
    }
  }

  /// Show reminders even while the app is open.
  func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async
    -> UNNotificationPresentationOptions {
    [.banner, .list, .sound]
  }
}
