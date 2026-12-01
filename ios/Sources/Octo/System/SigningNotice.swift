import Foundation
import OctoSystem
import UserNotifications

/// The notice the day before a sideloaded copy's signing ends, on the system's clock. Only when Octo may
/// already notify (it never asks for this), and set again at every launch, one at a time. Tapping it opens About.
@MainActor
enum SigningNotice {
    static let id = "signing-ends"

    static func schedule(end: Date? = ProvisioningProfile.expiry(), now: Date = .now) {
        Task {
            let center = UNUserNotificationCenter.current()
            center.removePendingNotificationRequests(withIdentifiers: [id])
            center.removeDeliveredNotifications(withIdentifiers: [id])
            guard let at = signingNoticeDate(end, now: now), let day = signedUntilText(end, now: now) else { return }
            let status = await center.notificationSettings().authorizationStatus
            guard status == .authorized || status == .provisional || status == .ephemeral else { return }
            let content = UNMutableNotificationContent()
            content.title = "Octo may need refreshing"
            content.body = "Its signing ends tomorrow, \(day), unless the app you installed it with already refreshed it."
            content.userInfo = ["open": "about"]
            let when = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: at)
            try? await center.add(UNNotificationRequest(identifier: id, content: content,
                                                        trigger: UNCalendarNotificationTrigger(dateMatching: when, repeats: false)))
        }
    }
}
