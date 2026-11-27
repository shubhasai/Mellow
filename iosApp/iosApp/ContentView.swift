import SwiftUI
import UIKit
import ComposeApp
#if canImport(GoogleSignIn)
  import GoogleSignIn
#endif

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct ContentView: View {
    var body: some View {
        ComposeView()
            .ignoresSafeArea()
            #if canImport(GoogleSignIn)
            // Google sign-in returns to the app through its reversed-client-id URL scheme.
            .onOpenURL { url in _ = GIDSignIn.sharedInstance.handle(url) }
            #endif
    }
}
