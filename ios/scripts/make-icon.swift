// Draws LinDeck's app icon at 1024 × 1024, as the Android launcher icon: the white screen outline and
// stand of ic_launcher_foreground.xml (108 × 108 viewport) on #1E3A5F.
// swift scripts/make-icon.swift OUTPUT.png
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

let size = 1024
let ctx = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0,
                    space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
ctx.setFillColor(CGColor(red: 0x1E / 255, green: 0x3A / 255, blue: 0x5F / 255, alpha: 1))
ctx.fill(CGRect(x: 0, y: 0, width: size, height: size))
// The viewport's 108 units fill the icon; y runs down in the vector, up in Core Graphics.
let s = CGFloat(size) / 108
ctx.translateBy(x: 0, y: CGFloat(size))
ctx.scaleBy(x: s, y: -s)
ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
let screen = CGMutablePath()
screen.addRoundedRect(in: CGRect(x: 27, y: 36, width: 54, height: 32), cornerWidth: 3, cornerHeight: 3)
screen.addRect(CGRect(x: 32, y: 41, width: 44, height: 22))
ctx.addPath(screen)
ctx.fillPath(using: .evenOdd)
ctx.fill(CGRect(x: 44, y: 72, width: 20, height: 4))
let url = URL(fileURLWithPath: CommandLine.arguments[1])
let dest = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil)!
CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
CGImageDestinationFinalize(dest)
