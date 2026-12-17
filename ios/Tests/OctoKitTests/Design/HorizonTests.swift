import Foundation
@testable import OctoKit
import Testing

/// Where the sign-in page's scene and words sit, on every iPhone's screen.
@Suite struct HorizonGeometryTests {
    /// Each screen size an iPhone on iOS 26 has, with its status bar's and home indicator's heights.
    static let phones: [(width: Double, height: Double, top: Double, bottom: Double)] = [
        (375, 667, 20, 0), (375, 812, 50, 34), (390, 844, 47, 34), (393, 852, 59, 34), (402, 874, 62, 34),
        (414, 896, 48, 34), (420, 912, 68, 34), (428, 926, 47, 34), (430, 932, 59, 34), (440, 956, 62, 34), (320, 693, 48, 34),
    ]

    /// Red when the planet's edge moves off its place on a full-height phone, stops rising on a short
    /// one, or leaves its floor or its ceiling.
    @Test func theHorizonFollowsTheWindow() {
        for height in [800.0, 812, 874, 956] { #expect(HorizonGeometry(width: 402, height: height).horizon == 236) }
        #expect(HorizonGeometry(width: 375, height: 667).horizon == 189)
        #expect(HorizonGeometry(width: 360, height: 640).horizon == 180)
        #expect(HorizonGeometry(width: 375, height: 420).horizon == 112)
        #expect(HorizonGeometry(width: 1280, height: 900).horizon == 351)
        #expect(HorizonGeometry(width: 1280, height: 480).shape == .short)
        #expect(HorizonGeometry(width: 720, height: 500).horizon == 196)
        #expect(HorizonGeometry(width: 874, height: 402).horizon == 112)
        #expect(HorizonGeometry(width: 667, height: 375).horizon == 112)
    }

    /// Red when the octopus goes under the status bar, off the rim, or into the title.
    @Test func theOctopusStandsClearOnEveryPhone() {
        for phone in Self.phones {
            let g = HorizonGeometry(width: phone.width, height: phone.height)
            #expect(g.shape == .compact)
            #expect(g.octopusTop >= phone.top, "\(phone)")
            #expect(abs(g.octopusTop + g.octopusHeight - (g.horizon - 24)) < 0.001)
            #expect(g.titleTop == g.horizon + 36)
            #expect(g.octopusWidth == (g.horizon == 236 ? 138 : g.horizon * 0.62))
            #expect(abs(g.octopusLeft * 2 + g.octopusWidth - g.width) < 0.001)
        }
        let short = HorizonGeometry(width: 874, height: 402)
        #expect(short.octopusTop > 16 && short.titleTop < 402 * 0.4)
    }

    /// Red when the plain form, shut and with its connection note, no longer ends inside the window.
    @Test func thePlainFormFitsEveryPhoneWithoutScrolling() {
        for phone in Self.phones where phone.width >= 375 {
            let head = 41.0 + 8 + 20 + 28
            let fields = 3 * HorizonForm.rowHeight + 2
            let note = 8.0 + 20
            let foot = HorizonGeometry(width: phone.width, height: phone.height).titleTop + head + fields + note + 20 + HorizonForm.buttonHeight
            #expect(foot <= phone.height - phone.bottom, "\(phone): \(foot)")
        }
    }

    /// Red when pulling the page down, or the picture's own edges, would show light cut off.
    @Test func thePictureEndsWhereItsLightDoes() {
        let grain = HorizonGrain()
        for theme in ThemeChoice.allCases {
            let page = resolvePalette(theme, .octo, nil, false).page
            let picture = HorizonPaint.scene(HorizonGeometry(width: 402, height: 874), look: .of(light: theme.light),
                                             page: RGBA(argb: page), scale: 1, grain: grain)
            let last = picture.pixels.count - picture.width
            #expect(picture.pixels[..<picture.width].allSatisfy { $0 == page }, "\(theme)")
            #expect(picture.pixels[last...].allSatisfy { $0 == page }, "\(theme)")
            #expect(picture.y <= 0)
        }
    }

    @Test func theDropFollowsThePlanet() {
        let g = HorizonGeometry(width: 402, height: 874)
        #expect(g.drop(at: 201) == 0)
        #expect(abs(g.drop(at: 0) - 27.44) < 0.01)
        #expect(g.drop(at: 0) == g.drop(at: 402))
        #expect(g.rimStrength(x: 201, y: 236) == 1)
        #expect(g.rimStrength(x: 0, y: 263) > 0.4 && g.rimStrength(x: 0, y: 263) < 0.7)
    }

    @Test func placesLandOnWholePixels() {
        #expect(onPixel(10.2, scale: 3) == 31.0 / 3)
        #expect(onPixel(-10.2, scale: 2) == -10)
        #expect(onPixel(7.4, scale: 0) == 7.4)
    }
}

@Suite struct HorizonPaintTests {
    private static let parts = HorizonOctopus(parts: [
        .init(top: 0x815CFF, bottom: 0x5229CA, from: 0, to: 494, path: "M 0,0 L 537,0 L 537,494 L 0,494 Z M 200,200 L 200,300 L 300,300 L 300,200 Z"),
    ])

    /// The whole tile against the web sign-in's `grain.png`: its first opacities, their sum, and a
    /// hash (FNV-1a) of every one.
    @Test func theGrainIsTheWebsOwn() {
        let alpha = HorizonGrain().alpha
        #expect(alpha.count == 512 * 512)
        #expect(alpha.prefix(16) == [170, 153, 34, 0, 0, 51, 68, 85, 153, 17, 85, 119, 51, 34, 85, 85])
        #expect(alpha.reduce(0) { $0 + Int($1) } == 23_913_322)
        #expect(alpha.reduce(0xCBF2_9CE4_8422_2325 as UInt64) { ($0 ^ UInt64($1)) &* 0x100_0000_01B3 } == 0xBF61_7DF7_F4AD_B5CB)
    }

    /// Red when a speck is ever wider than one pixel, or the grain is read off its own pixel: where
    /// both layers are clear the pixel is the smooth light's, and where the first is full it differs.
    @Test func aSpeckIsOnePixelAtEveryScale() {
        let grain = HorizonGrain()
        let geometry = HorizonGeometry(width: 390, height: 844)
        let page = RGBA(argb: resolvePalette(.octo, .octo, nil, false).page)
        for scale in [1, 1.25, 1.5, 2, 2.75, 3] {
            let grained = HorizonPaint.scene(geometry, look: .night, page: page, scale: scale, grain: grain)
            let smooth = HorizonPaint.scene(geometry, look: .night, page: page, scale: scale, grain: nil)
            #expect(grained.width == Int((390 * scale).rounded(.up)))
            #expect(grained.width == smooth.width && grained.height == smooth.height)
            let top = Int((geometry.pictureTop * scale).rounded())
            var clear = 0, full = 0, off = 0
            for row in stride(from: Int(150 * scale) - top, to: Int(200 * scale) - top, by: 1) {
                for column in Int(170 * scale)..<Int(220 * scale) {
                    let first = grain.at(column, row + top), second = grain.at(column - 131, row + top - 77)
                    let apart = Self.apart(grained.pixels[row * grained.width + column], smooth.pixels[row * grained.width + column])
                    if first == 0, second == 0 { clear += 1; if apart > 1 { off += 1 } }
                    if first > 0.9, second == 0 { full += 1; if apart < 20 { off += 1 } }
                }
            }
            #expect(clear > 10 && full > 10 && off == 0, "\(scale): \(clear), \(full), \(off)")
        }
    }

    /// Red when grain is laid where there is no light.
    @Test func thereIsNoGrainWithoutLight() {
        let page = resolvePalette(.octo, .octo, nil, false).page
        let geometry = HorizonGeometry(width: 402, height: 874)
        let picture = HorizonPaint.scene(geometry, look: .night, page: RGBA(argb: page), scale: 2, grain: HorizonGrain())
        let from = Int((geometry.horizon + 151 - geometry.pictureTop) * 2) * picture.width
        #expect(picture.pixels[from...].allSatisfy { $0 == page })
    }

    /// Red when the rim is not the brightest line of the scene, or its sides lose their colors.
    @Test func theRimIsWhiteWithColdAndWarmShoulders() {
        let geometry = HorizonGeometry(width: 402, height: 874)
        for theme in ThemeChoice.allCases {
            let page = RGBA(argb: resolvePalette(theme, .octo, nil, false).page)
            let picture = HorizonPaint.scene(geometry, look: .of(light: theme.light), page: page, scale: 3, grain: HorizonGrain())
            func at(_ x: Double, _ y: Double) -> RGBA {
                RGBA(argb: picture.pixels[Int((y - picture.y) * 3) * picture.width + Int(x * 3)])
            }
            #expect(at(201, 236.8).luminance > 0.95, "\(theme)")
            let left = at(60, geometry.horizon + geometry.drop(at: 60) + 4)
            let right = at(342, geometry.horizon + geometry.drop(at: 342) + 4)
            #expect(left.blue > left.red && left.green > right.green, "\(theme)")
            #expect(right.red > left.red && right.red > right.green, "\(theme)")
        }
    }

    /// Red when the octopus fills its holes (its eyes show the light behind it), or stops reading
    /// against that light.
    @Test func theOctopusIsDarkWithTheLightThroughItsHoles() {
        let geometry = HorizonGeometry(width: 402, height: 874)
        for light in [false, true] {
            let look = HorizonLook.of(light: light)
            let picture = HorizonPaint.octopus(Self.parts, geometry, look: look, scale: 2)
            func at(_ artX: Double, _ artY: Double) -> RGBA {
                let zoom = geometry.octopusWidth / HorizonOctopus.artWidth
                let column = Int((geometry.octopusLeft + artX * zoom - picture.x) * 2)
                let row = Int((geometry.octopusTop + artY * zoom - picture.y) * 2)
                return RGBA(argb: picture.pixels[row * picture.width + column])
            }
            #expect(at(100, 250).alpha == 1)
            #expect(at(250, 250).alpha < 0.75 && at(250, 250).alpha > 0.1)
            #expect(picture.pixels[0] == 0)
            let page = RGBA(argb: resolvePalette(light ? .daylight : .octo, .octo, nil, false).page)
            let sky = HorizonPaint.scene(geometry, look: look, page: page, scale: 1, grain: nil)
            let halo = at(-12, 250)
            let behind = sky.pixels[Int(170 - sky.y) * sky.width + Int(geometry.octopusLeft) - 3]
            func lit(_ ink: Double, _ shift: UInt32) -> Double { ink + Double(behind >> shift & 0xFF) / 255 * (1 - halo.alpha) }
            let beside = RGBA(red: lit(halo.red, 16), green: lit(halo.green, 8), blue: lit(halo.blue, 0))
            let contrast = contrastRatio(0xFF00_0000 | at(100, 250).hex, 0xFF00_0000 | beside.hex)
            #expect(contrast >= 2, "\(light): \(contrast)")
        }
    }

    private static func apart(_ a: UInt32, _ b: UInt32) -> Int {
        [16, 8, 0].map { abs(Int(a >> $0 & 0xFF) - Int(b >> $0 & 0xFF)) }.max() ?? 0
    }
}

/// Every word of the page against what is under it, in every theme.
@Suite struct HorizonContrastTests {
    /// Red when the title or the line under it stops reading over the glow inside the planet, its
    /// brightest and darkest speck included.
    @Test func theWordsOnThePlanetRead() {
        let geometry = HorizonGeometry(width: 402, height: 874)
        for theme in ThemeChoice.allCases {
            let p = resolvePalette(theme, .octo, nil, false)
            let picture = HorizonPaint.scene(geometry, look: .of(light: p.light), page: RGBA(argb: p.page), scale: 2, grain: HorizonGrain())
            var title = 21.0, line = 21.0
            for row in Int((geometry.titleTop - picture.y) * 2)..<picture.height {
                for column in 48..<(picture.width - 48) {
                    let under = picture.pixels[row * picture.width + column]
                    title = min(title, contrastRatio(p.text, under))
                    line = min(line, contrastRatio(p.secondary, under))
                }
            }
            #expect(title >= 7, "\(theme): \(title)")
            #expect(line >= 4.5, "\(theme): \(line)")
        }
    }

    /// Red when a name, a value or a placeholder stops reading on the panel, at rest or typed in. The
    /// glass is taken as its film over the page, and a step lighter than that again, as Apple's
    /// own glass may draw it.
    @Test func theWordsOnThePanelRead() {
        for theme in ThemeChoice.allCases {
            let p = resolvePalette(theme, .octo, nil, false)
            let look = HorizonLook.of(light: p.light)
            func over(_ film: RGBA, _ under: UInt32) -> UInt32 { overArgb(alphaArgb(0xFF00_0000 | film.hex, Int(film.alpha * 1000)), under) }
            let rest = over(look.panelFilm, p.page)
            let lighter = overArgb(alphaArgb(0xFFFF_FFFF, 60), rest)
            for under in [rest, lighter, over(look.focusedRow, rest), over(look.focusedRow, lighter)] {
                #expect(contrastRatio(p.text, under) >= 7, "\(theme) value")
                #expect(contrastOn(p.muted, under) >= 4.5, "\(theme) name \(String(under, radix: 16))")
                #expect(contrastRatio(p.secondary, under) >= 4.5, "\(theme) strength")
            }
            #expect(contrastRatio(p.secondary, p.page) >= 4.5 && contrastRatio(p.errorWords, p.page) >= 4.5, "\(theme) notes")
            #expect(over(look.focusedRow, rest) != rest)
        }
    }

    @Test func theButtonsWordsRead() {
        for look in [HorizonLook.night, .dawn] {
            for fill in [look.buttonTop, look.buttonBottom] {
                #expect(contrastRatio(0xFF00_0000 | look.buttonInk.hex, 0xFF00_0000 | fill.hex) >= 7)
            }
        }
        for theme in ThemeChoice.allCases {
            let fill = HorizonLook.of(light: theme.light).buttonBottom.hex | 0xFF00_0000
            #expect(contrastRatio(fill, theme.base.page) >= 7, "\(theme)")
            #expect(contrastRatio(overArgb(alphaArgb(fill, 500), theme.base.page), theme.base.page) < contrastRatio(fill, theme.base.page) / 2,
                    "\(theme): off reads as on")
        }
    }
}

@Suite struct HorizonMotionTests {
    /// Red when the streak shows at either end of its run, goes backward, or never rests.
    @Test func theStreakRunsLeftToRightThenRests() throws {
        let first = try #require(HorizonStreak.center(0, width: 402))
        #expect(first <= -HorizonStreak.length)
        var last = first
        for step in 1..<130 {
            let at = try #require(HorizonStreak.center(Double(step) / 100, width: 402))
            #expect(at >= last)
            last = at
        }
        #expect(last > 402 + HorizonStreak.length / 2)
        #expect(HorizonStreak.center(1.5, width: 402) == nil)
        #expect(HorizonStreak.center(1.6 + 0.5, width: 402) == HorizonStreak.center(1.6 * 2 + 0.5, width: 402))
    }

    /// Red when the page moves with the button already clear of the keyboard, or moves the field being
    /// typed in under the top fade to show the button.
    @Test func thePageLiftsTheButtonOnlyWhereBothFit() {
        #expect(horizonButtonLift(buttonBottom: 672, fieldTop: 444, visibleTop: 118, visibleBottom: 538) == 134)
        #expect(horizonButtonLift(buttonBottom: 530, fieldTop: 300, visibleTop: 118, visibleBottom: 538) == nil)
        #expect(horizonButtonLift(buttonBottom: 900, fieldTop: 444, visibleTop: 118, visibleBottom: 538) == nil)
    }

    /// Red when anything but the busy streak draws on a clock, the streak's clock runs under reduced
    /// motion, the scene is painted on the main actor, or a scroll redraws more than the move.
    @Test func nothingIsDrawnAgainAtRest() throws {
        let backdrop = try SourceText.read("Octo/SignIn/HorizonBackdrop.swift")
        #expect(SourceText.count("TimelineView(", in: backdrop) == 1)
        let streak = SourceText.squashed(try SourceText.slice(backdrop, from: "private struct RimStreak: View {", to: "\n}\n"))
        #expect(streak.contains("if motion.still { Canvas {"))
        #expect(streak.contains("} else { TimelineView(.animation("))
        let squashed = SourceText.squashed(backdrop)
        #expect(squashed.contains("if busy { RimStreak("))
        #expect(squashed.contains("await Task.detached(priority: .userInitiated) { HorizonArt(order) }.value"))
        #expect(SourceText.count("scroll.moved", in: backdrop) == 1)
        #expect(!backdrop.contains("repeatForever"))
        let view = try SourceText.read("Octo/SignIn/SignInView.swift")
        #expect(SourceText.count("scroll.moved", in: view) == 1)
        #expect(view.contains("action: { _, moved in scroll.moved = moved }"))
        #expect(view.contains("HorizonBackdrop(geometry: fit.geometry, scroll: scroll, busy: model.busy)"))
        for path in ["Octo/SignIn/SignInView.swift", "Octo/SignIn/JoinedFields.swift"] {
            #expect(!(try SourceText.read(path)).contains("TimelineView"), "\(path)")
        }
    }

    /// Red when the panel stops being Apple's own glass, or the scene's colors are typed into a view.
    @Test func theViewsTakeTheirGlassAndColorsFromTheirOwners() throws {
        let fields = try SourceText.read("Octo/SignIn/JoinedFields.swift")
        #expect(fields.contains(".octoGlass(shape, film: film)"))
        for path in ["Octo/SignIn/JoinedFields.swift", "Octo/SignIn/HorizonBackdrop.swift"] {
            let text = try SourceText.read(path)
            for literal in ["Color(hex:", "Color.white", "Color.black", ".white", "0xFF"] { #expect(!text.contains(literal), "\(path): \(literal)") }
        }
        #expect(fields.contains(".accessibilityLabel(revealed ? OctoStrings.t(\"signin.secret.hide\") : OctoStrings.t(\"signin.secret.show\"))"))
    }
}

/// The page's title and lines, for every way to come to it.
@Suite struct SignInHeadTests {
    private static let forms: [SignInPageForm] = [
        .plain(host: nil), .plain(host: "music.example.com"), .add, .edit(name: "Home"), .again(name: "Home", account: "mina at music.example.com"), .connection,
    ]

    @Test func aPlainSignInWelcomesByWhatIsFilledIn() {
        #expect(signInHead(.plain(host: nil), join: nil) == SignInHead(title: "Welcome to Octo", line: "Sign in to your music server"))
        #expect(signInHead(.plain(host: ""), join: nil).title == "Welcome to Octo")
        #expect(signInHead(.plain(host: "music.example.com"), join: nil)
            == SignInHead(title: "Welcome back", line: "Sign in to the music at music.example.com"))
    }

    @Test func aKeptServersFormsNameIt() {
        #expect(signInHead(.again(name: "Home", account: "mina at music.example.com"), join: nil)
            == SignInHead(title: "Welcome back", line: "Sign in to Home", account: "mina at music.example.com"))
        #expect(signInHead(.edit(name: "Home"), join: nil)
            == SignInHead(title: "Edit Home", line: "Octo signs in with the new details before it saves them."))
        #expect(signInHead(.add, join: nil) == SignInHead(title: "Add a server", line: "Keep another server here and switch to it in one tap."))
        #expect(signInHead(.connection, join: nil) == SignInHead(title: "Your connection", line: "Change how Octo connects"))
    }

    @Test func aFamilyLinkSaysWhatItIsDoing() {
        for form in [SignInPageForm.plain(host: nil), .plain(host: "music.example.com"), .connection] {
            #expect(signInHead(form, join: .invite) == SignInHead(title: "You're invited", line: "Sign up for your family's server"))
            #expect(signInHead(form, join: .handOver) == SignInHead(title: "Signing you in", line: "Signing in with your other device's login"))
            #expect(signInHead(form, join: .scan)
                == SignInHead(title: "Join a family server", line: "Scan the QR code from your invite or your other device"))
        }
        for form in [SignInPageForm.add, .edit(name: "Home"), .again(name: "Home", account: "")] {
            for join in [SignInJoin.invite, .handOver, .scan] { #expect(signInHead(form, join: join) == signInHead(form, join: nil)) }
        }
    }

    @Test func everyFormSaysSomething() {
        for form in Self.forms {
            for join in [nil, SignInJoin.invite, .handOver, .scan] {
                let head = signInHead(form, join: join)
                #expect(!head.title.isEmpty && !head.line.isEmpty)
            }
        }
    }

    /// Red when the line follows the address as it is typed: the host is taken only as a link fills
    /// the form in, or as a finished sign-up's server is left.
    @Test func theLineKeepsTheFilledServer() throws {
        let model = try SourceText.read("Octo/SignIn/SignInModel.swift")
        #expect(SourceText.count("filledHost = ", in: model) == 2)
        #expect(model.contains("filledHost = url?.host"))
        #expect(model.contains("if let main = signedUp?.main { filledHost = main.host }"))
        let view = SourceText.squashed(try SourceText.read("Octo/SignIn/SignInView.swift"))
        #expect(view.contains(".font(.octoFormValue) .foregroundStyle(OctoColor.textSecondary) .multilineTextAlignment(.center) .fixedSize(horizontal: false, vertical: true)"))
    }
}
