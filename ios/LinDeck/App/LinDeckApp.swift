import SwiftUI

@main
struct LinDeckApp: App {
    @StateObject private var session = SessionController()

    var body: some Scene {
        WindowGroup {
            MainView()
                .environmentObject(session)
                .environmentObject(session.jit)
                // lindeck:// returns from LocalDevVPN (where installed) once its tunnel is connected.
                .onOpenURL { _ in }
                .onAppear {
                    // Profile actions that open LinDeck's screens.
                    KeyInput.shared.onAction = { action in
                        switch action.type {
                        case .typeTextDialog: session.showTypeText = true
                        case .gesturePad: session.showGesturePad = true
                        default: break
                        }
                    }
                }
        }
    }
}
