import SwiftUI
import UIKit

/// Desktop View: the Linux desktop on the screen, as DesktopViewActivity on Android. Touch points
/// directly: a tap clicks, a long press clicks with the right button, a drag moves the pointer, two
/// fingers scroll. The hardware keyboard's keys go to Linux here too.
final class DesktopUIView: KeyCaptureUIView {
    private var client: RFBClient?
    private let imageLayer = CALayer()
    private var displayLink: CADisplayLink?
    private var dirty = false
    private let dirtyLock = NSLock()
    private var lastPoint = CGPoint.zero
    /// Touch: DIRECT (direct pointing), TOUCHPAD (moves the pointer, taps click where it is), VIEW
    /// (view only: no pointer events), as Desktop View Touch on Android.
    var mode = "DIRECT"
    /// The pointer in the framebuffer's pixels, for touchpad mode.
    private var cursor = (x: 0, y: 0)

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        imageLayer.contentsGravity = .resizeAspect
        imageLayer.magnificationFilter = .nearest
        layer.addSublayer(imageLayer)
        isMultipleTouchEnabled = true
        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tap(_:))))
        let long = UILongPressGestureRecognizer(target: self, action: #selector(longPress(_:)))
        addGestureRecognizer(long)
        let pan = UIPanGestureRecognizer(target: self, action: #selector(pan(_:)))
        pan.maximumNumberOfTouches = 1
        addGestureRecognizer(pan)
        let scroll = UIPanGestureRecognizer(target: self, action: #selector(scroll(_:)))
        scroll.minimumNumberOfTouches = 2
        addGestureRecognizer(scroll)
        accessibilityLabel = "Linux desktop"
    }

    required init?(coder: NSCoder) { fatalError() }

    func connect(_ client: RFBClient) {
        self.client?.stop()
        self.client = client
        client.onUpdate = { [weak self] in self?.markDirty() }
        client.onResize = { [weak self] _, _ in self?.markDirty() }
        client.start()
        if displayLink == nil {
            displayLink = CADisplayLink(target: self, selector: #selector(frameTick))
            displayLink?.preferredFrameRateRange = CAFrameRateRange(minimum: 10, maximum: 30)
            displayLink?.add(to: .main, forMode: .common)
        }
    }

    func disconnect() {
        displayLink?.invalidate()
        displayLink = nil
        client?.stop()
        client = nil
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        imageLayer.frame = bounds
    }

    private func markDirty() {
        dirtyLock.lock()
        dirty = true
        dirtyLock.unlock()
    }

    @objc private func frameTick() {
        dirtyLock.lock()
        let update = dirty
        dirty = false
        dirtyLock.unlock()
        guard update, let client else { return }
        let image: CGImage? = client.withPixels { buffer, w, h in
            guard w > 0, h > 0, let base = buffer.baseAddress else { return nil }
            let data = Data(bytes: base, count: w * h * 4) as CFData
            guard let provider = CGDataProvider(data: data) else { return nil }
            return CGImage(width: w, height: h, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: w * 4,
                           space: CGColorSpaceCreateDeviceRGB(),
                           bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue),
                           provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent)
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        imageLayer.contents = image
        CATransaction.commit()
    }

    /// A point of the view in the framebuffer's pixels (the image is fitted, aspect kept).
    private func desktopPoint(_ p: CGPoint) -> (Int, Int) {
        guard let client, client.width > 0, client.height > 0 else { return (0, 0) }
        let w = CGFloat(client.width), h = CGFloat(client.height)
        let scale = min(bounds.width / w, bounds.height / h)
        let ox = (bounds.width - w * scale) / 2, oy = (bounds.height - h * scale) / 2
        return (Int((p.x - ox) / scale), Int((p.y - oy) / scale))
    }

    private func click(_ mask: UInt8, at p: CGPoint) {
        guard mode != "VIEW" else { return }
        let (x, y) = mode == "TOUCHPAD" ? cursor : desktopPoint(p)
        client?.pointer(mask: 0, x: x, y: y)
        client?.pointer(mask: mask, x: x, y: y)
        client?.pointer(mask: 0, x: x, y: y)
    }

    @objc private func tap(_ g: UITapGestureRecognizer) {
        becomeFirstResponder()
        click(1, at: g.location(in: self))
    }

    @objc private func longPress(_ g: UILongPressGestureRecognizer) {
        if g.state == .began { click(4, at: g.location(in: self)) }
    }

    @objc private func pan(_ g: UIPanGestureRecognizer) {
        guard mode != "VIEW", let client else { return }
        if mode == "TOUCHPAD" {
            // Relative movement, 1.5 framebuffer pixels per point.
            let d = g.translation(in: self)
            g.setTranslation(.zero, in: self)
            cursor.x = max(0, min(client.width - 1, cursor.x + Int(d.x * 1.5)))
            cursor.y = max(0, min(client.height - 1, cursor.y + Int(d.y * 1.5)))
            client.pointer(mask: 0, x: cursor.x, y: cursor.y)
            return
        }
        let (x, y) = desktopPoint(g.location(in: self))
        client.pointer(mask: g.state == .began || g.state == .changed ? 1 : 0, x: x, y: y)
    }

    @objc private func scroll(_ g: UIPanGestureRecognizer) {
        guard mode != "VIEW" else { return }
        let p = g.location(in: self)
        let dy = g.translation(in: self).y
        guard abs(dy) > 20 else { return }
        let (x, y) = mode == "TOUCHPAD" ? cursor : desktopPoint(p)
        let mask: UInt8 = dy > 0 ? 8 : 16
        client?.pointer(mask: mask, x: x, y: y)
        client?.pointer(mask: 0, x: x, y: y)
        g.setTranslation(.zero, in: self)
    }
}

struct DesktopView: UIViewRepresentable {
    @EnvironmentObject private var session: SessionController

    func makeUIView(context: Context) -> DesktopUIView {
        let v = DesktopUIView()
        v.bridge = session.keys
        v.mode = session.viewMode
        if let client = session.desktopClient() { v.connect(client) }
        return v
    }

    func updateUIView(_ view: DesktopUIView, context: Context) {}

    static func dismantleUIView(_ view: DesktopUIView, coordinator: ()) {
        view.disconnect()
    }
}

struct DesktopViewScreen: View {
    var body: some View {
        DesktopView()
            .ignoresSafeArea(edges: .bottom)
            .navigationTitle("Desktop View")
            .navigationBarTitleDisplayMode(.inline)
    }
}
