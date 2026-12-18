import UIKit
import Capacitor
import LocalAuthentication

class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?
    private var backgroundedAt: Date?
    private var hasActivatedOnce = false

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options connectionOptions: UIScene.ConnectionOptions) {
        guard let windowScene = scene as? UIWindowScene else { return }

        window = UIWindow(windowScene: windowScene)
        let bridgeVC = CAPBridgeViewController()
        window?.rootViewController = bridgeVC
        window?.makeKeyAndVisible()
        AppLock.shared.bridgeViewController = bridgeVC
        AppLock.shared.startWatchingPages()

        SceneDelegateProxy.shared.scene(scene, willConnectTo: session, options: connectionOptions)
    }

    func sceneDidEnterBackground(_ scene: UIScene) {
        backgroundedAt = Date()
        // Refresh the signed-in flag from the page that's open, then cover
        // the content so the app-switcher snapshot and the screen behind
        // the unlock prompt never show the member's pages.
        AppLock.shared.refreshSessionFlag {
            AppLock.shared.cover(in: scene)
        }
    }

    func sceneDidBecomeActive(_ scene: UIScene) {
        let coldStart = !hasActivatedOnce
        hasActivatedOnce = true
        let awayLongEnough = backgroundedAt.map { Date().timeIntervalSince($0) >= 60 } ?? false
        backgroundedAt = nil
        if AppLock.shared.lockEngaged {
            // A lock is in force — most likely the Face ID prompt was
            // just dismissed without success: the prompt resigns and
            // reactivates the scene, and becoming active again must not
            // lift the cover. The lock screen stays up; its Unlock
            // button tries again.
            return
        }
        if coldStart || awayLongEnough {
            AppLock.shared.lock(in: scene)
        } else {
            // Short trip away (a permission alert, a quick app switch): the
            // cover was only for privacy, so lift it without a prompt.
            AppLock.shared.removeCover()
        }
    }

    func scene(_ scene: UIScene, openURLContexts URLContexts: Set<UIOpenURLContext>) {
        SceneDelegateProxy.shared.scene(scene, openURLContexts: URLContexts)
    }

    func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
        SceneDelegateProxy.shared.scene(scene, continue: userActivity)
    }
}

/// Face ID / passcode lock for the app.
///
/// The site session itself now lasts 30 days, so this lock is what guards it:
/// on a cold start, and after the app has spent a minute in the background,
/// the member unlocks with Face ID (or Touch ID, or the device passcode)
/// before the pages underneath can be seen or touched. Devices with no
/// biometrics and no passcode enrolled are never locked — there would be no
/// way back in. "Use password instead" ends the site session and drops the
/// member at the normal login form.
final class AppLock {
    static let shared = AppLock()

    weak var bridgeViewController: CAPBridgeViewController?
    private var lockWindow: UIWindow?
    private var authenticating = false
    /// True while a real lock is in force: the cover may then be lifted
    /// only by a successful authentication or by "Use password instead".
    /// The Face ID prompt's resign/reactivate round trip looks exactly
    /// like a short trip away — without this flag, sceneDidBecomeActive
    /// lifted the cover and let a cancelled prompt straight into the
    /// app (the cancel bypass, 2026-12-17).
    private(set) var lockEngaged = false
    private var urlObservation: NSKeyValueObservation?

    /// Whether the member is signed in, as last seen in the WebView. The
    /// lock only applies to signed-in members: a first-ever open, and any
    /// open while signed out, goes straight to the site with no prompt.
    private let sessionKey = "btwnflghts.hasSession"
    var hasSession: Bool {
        get { UserDefaults.standard.bool(forKey: sessionKey) }
        set { UserDefaults.standard.set(newValue, forKey: sessionKey) }
    }

    private func authenticationAvailable() -> Bool {
        var error: NSError?
        return LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: &error)
    }

    private func shouldLock() -> Bool {
        return hasSession && authenticationAvailable()
    }

    /// Watch the WebView's URL: every navigation is a chance to re-check
    /// whether the member is signed in (a login or a logout both navigate).
    func startWatchingPages() {
        guard urlObservation == nil, let webView = bridgeViewController?.bridge?.webView else { return }
        urlObservation = webView.observe(\.url, options: [.new]) { [weak self] _, _ in
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) {
                self?.refreshSessionFlag()
            }
        }
    }

    /// Signed-in pages carry the Menu button; the login form carries the
    /// Log in button. Anything else (public pages) leaves the flag as is.
    func refreshSessionFlag(completion: (() -> Void)? = nil) {
        guard let webView = bridgeViewController?.bridge?.webView else {
            completion?()
            return
        }
        let script = "(function(){ if (document.querySelector('#menu_btn')) return 'in'; if (document.querySelector('#login_btn')) return 'out'; return ''; })()"
        webView.evaluateJavaScript(script) { [weak self] result, _ in
            if let state = result as? String {
                if state == "in" { self?.hasSession = true }
                if state == "out" { self?.hasSession = false }
            }
            completion?()
        }
    }

    func cover(in scene: UIScene) {
        guard shouldLock() else { return }
        showLockWindow(in: scene)
    }

    func lock(in scene: UIScene) {
        guard shouldLock() else {
            lockEngaged = false
            removeCover()
            return
        }
        lockEngaged = true
        showLockWindow(in: scene)
        authenticate()
    }

    func removeCover() {
        lockWindow?.isHidden = true
        lockWindow = nil
    }

    private func showLockWindow(in scene: UIScene) {
        guard lockWindow == nil, let windowScene = scene as? UIWindowScene else { return }
        let lockVC = LockViewController()
        lockVC.onUnlockTapped = { [weak self] in self?.authenticate() }
        lockVC.onUsePasswordTapped = { [weak self] in self?.usePasswordInstead() }
        let w = UIWindow(windowScene: windowScene)
        w.windowLevel = .alert + 1
        w.rootViewController = lockVC
        w.isHidden = false
        lockWindow = w
    }

    func authenticate() {
        guard !authenticating else { return }
        authenticating = true
        let context = LAContext()
        context.localizedFallbackTitle = "Use passcode"
        context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: "Unlock BtwnFlghts") { [weak self] success, _ in
            DispatchQueue.main.async {
                self?.authenticating = false
                if success {
                    self?.lockEngaged = false
                    self?.removeCover()
                }
                // Failure or cancel: the lock screen stays up (and
                // lockEngaged stays set, so reactivating the scene can't
                // lift it); its Unlock button tries again.
            }
        }
    }

    private func usePasswordInstead() {
        lockEngaged = false
        hasSession = false
        removeCover()
        // End the site session so the member lands on the login form.
        if let webView = bridgeViewController?.bridge?.webView,
           let url = URL(string: "https://btwnflghts.com/logout") {
            webView.load(URLRequest(url: url))
        }
    }
}

final class LockViewController: UIViewController {
    var onUnlockTapped: (() -> Void)?
    var onUsePasswordTapped: (() -> Void)?

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(red: 0.016, green: 0.094, blue: 0.18, alpha: 1) // #04182e, the app's dark blue

        let title = UILabel()
        title.text = "BtwnFlghts"
        title.font = UIFont.systemFont(ofSize: 28, weight: .bold)
        title.textColor = .white
        title.textAlignment = .center

        let subtitle = UILabel()
        subtitle.text = "Locked"
        subtitle.font = UIFont.systemFont(ofSize: 16)
        subtitle.textColor = UIColor(white: 1, alpha: 0.7)
        subtitle.textAlignment = .center

        let unlockButton = UIButton(type: .system)
        unlockButton.setTitle("Unlock", for: .normal)
        unlockButton.titleLabel?.font = UIFont.systemFont(ofSize: 17, weight: .semibold)
        unlockButton.setTitleColor(.white, for: .normal)
        unlockButton.backgroundColor = UIColor(red: 0.008, green: 0.51, blue: 0.91, alpha: 1) // #0284c7-ish sky
        unlockButton.layer.cornerRadius = 12
        unlockButton.contentEdgeInsets = UIEdgeInsets(top: 13, left: 44, bottom: 13, right: 44)
        unlockButton.addTarget(self, action: #selector(unlockTapped), for: .touchUpInside)

        let passwordButton = UIButton(type: .system)
        passwordButton.setTitle("Use password instead", for: .normal)
        passwordButton.titleLabel?.font = UIFont.systemFont(ofSize: 15)
        passwordButton.setTitleColor(UIColor(red: 0.49, green: 0.83, blue: 0.99, alpha: 1), for: .normal)
        passwordButton.addTarget(self, action: #selector(usePasswordTapped), for: .touchUpInside)

        let stack = UIStackView(arrangedSubviews: [title, subtitle, unlockButton, passwordButton])
        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 14
        stack.setCustomSpacing(30, after: subtitle)
        stack.setCustomSpacing(10, after: unlockButton)
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: view.leadingAnchor, constant: 32),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: view.trailingAnchor, constant: -32),
        ])
    }

    @objc private func unlockTapped() { onUnlockTapped?() }
    @objc private func usePasswordTapped() { onUsePasswordTapped?() }
}
