# iOS Host App (`com.olyxit.mellow`)

This folder contains the SwiftUI host shell for **Mellow by Olyxit**, configured for iOS 18+ (iPhone 16) and `firebase-ios-sdk` v12.13.0+ via Swift Package Manager.

## Setup (Phase 3)

1. Copy `iosApp/GoogleService-Info.plist.example` to `iosApp/GoogleService-Info.plist` with your Firebase iOS app configuration.
2. Generate the Xcode project using [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`xcodegen generate` inside `iosApp/`) or open `iosApp/` in Xcode and add the `Firebase` SPM package (`https://github.com/firebase/firebase-ios-sdk`, `12.13.0+`).
3. Uncomment `FirebaseApp.configure()` and `AppCheckDebugProviderFactory` in `iosApp/iOSApp.swift` once `GoogleService-Info.plist` is in place.
