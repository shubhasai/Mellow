import ComposeApp
import SwiftUI

@main
struct iOSApp: App {
    init() {
        // Configures Firebase (App Check first) and hands the native services to the shared Kotlin
        // code. This has to happen before the first Compose screen is created.
        IosServices.shared.register(services: SwiftFirebaseAiBridge())
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
