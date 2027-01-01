import XCTest

@MainActor
final class PreviewFlowTests: XCTestCase {
    func testEnglish() {
        checkDemo(language: "en", locale: "en_US", mode: "Offline simulation",
                  stopped: "Simulation stopped", inactive: "Honda menu", active: "OpenSAB display",
                  start: "Start simulation", grant: "Show OpenSAB", release: "Return to Honda",
                  stop: "Stop simulation")
    }

    func testGerman() {
        checkDemo(language: "de", locale: "de_DE", mode: "Offline-Simulation",
                  stopped: "Simulation beendet", inactive: "Honda-Menü", active: "OpenSAB-Anzeige",
                  start: "Simulation starten", grant: "OpenSAB anzeigen", release: "Zurück zu Honda",
                  stop: "Simulation beenden")
    }

    func testMenuRestoresTheOpenCardUntilStop() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        let title = app.staticTexts["demo.menu.title"]
        let detail = app.staticTexts["demo.menu.detail"]
        tap(app, "demo.start")
        tap(app, "demo.grant")
        XCTAssertTrue(title.wait(for: \.label, toEqual: "Weather", timeout: 5))
        XCTAssertTrue(app.buttons["demo.menu.previous"].exists)
        XCTAssertFalse(app.buttons["demo.menu.previous"].isEnabled)
        tap(app, "demo.menu.next")
        XCTAssertTrue(title.wait(for: \.label, toEqual: "Navigation", timeout: 5))
        tap(app, "demo.menu.open")
        XCTAssertTrue(detail.waitForExistence(timeout: 5))
        tap(app, "demo.release")
        XCTAssertTrue(detail.waitForNonExistence(timeout: 5))
        tap(app, "demo.grant")
        XCTAssertTrue(detail.waitForExistence(timeout: 5))
        XCTAssertEqual(title.label, "Navigation")
        tap(app, "demo.menu.back")
        XCTAssertTrue(detail.waitForNonExistence(timeout: 5))
        XCTAssertEqual(title.label, "Navigation")
        tap(app, "demo.stop")
        XCTAssertTrue(title.waitForNonExistence(timeout: 5))
        tap(app, "demo.start")
        tap(app, "demo.grant")
        XCTAssertTrue(title.wait(for: \.label, toEqual: "Weather", timeout: 5))
        tap(app, "demo.stop")
    }

    func testRideIsTheLastCardAndRestoresAfterReentry() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        tap(app, "demo.start")
        tap(app, "demo.grant")
        let title = app.staticTexts["demo.menu.title"]
        for entry in ["Navigation", "Phone", "Messages", "Music", "Volume", "Ride"] {
            tap(app, "demo.menu.next")
            XCTAssertTrue(title.wait(for: \.label, toEqual: entry, timeout: 5))
        }
        XCTAssertFalse(app.buttons["demo.menu.next"].isEnabled)
        tap(app, "demo.menu.open")
        let detail = app.staticTexts["demo.menu.detail"]
        XCTAssertTrue(detail.wait(for: \.label, toEqual: "Sample ride · 24 km in 32 min", timeout: 5))
        tap(app, "demo.release")
        XCTAssertTrue(detail.waitForNonExistence(timeout: 5))
        tap(app, "demo.grant")
        XCTAssertTrue(detail.waitForExistence(timeout: 5))
        XCTAssertEqual(title.label, "Ride")
        tap(app, "demo.menu.back")
        tap(app, "demo.menu.previous")
        XCTAssertTrue(title.wait(for: \.label, toEqual: "Volume", timeout: 5))
        tap(app, "demo.stop")
    }

    func testGermanMenuAtLargeTextSize() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryXXXL"]
        app.launch()
        tap(app, "demo.start")
        tap(app, "demo.grant")
        let title = app.staticTexts["demo.menu.title"]
        let next = app.buttons["demo.menu.next"]
        let open = app.buttons["demo.menu.open"]
        XCTAssertTrue(title.wait(for: \.label, toEqual: "Wetter", timeout: 5))
        XCTAssertEqual(app.buttons["demo.menu.previous"].label, "Vorherige Seite")
        XCTAssertEqual(next.label, "Nächste Seite")
        for entry in ["Navigation", "Telefon", "Nachrichten", "Musik", "Lautstärke"] {
            tap(app, "demo.menu.next")
            XCTAssertTrue(title.wait(for: \.label, toEqual: entry, timeout: 5))
            XCTAssertEqual(open.label, "Vorschau öffnen")
            XCTAssertEqual(open.isEnabled, entry != "Nachrichten")
            if entry == "Nachrichten" {
                XCTAssertTrue(app.staticTexts["Keine Nachrichten in der Demo."].exists)
            }
        }
        XCTAssertTrue(next.isEnabled)
        tap(app, "demo.menu.open")
        let detail = app.staticTexts["demo.menu.detail"]
        XCTAssertTrue(detail.wait(for: \.label, toEqual: "Nur Vorschau. Die Lautstärke bleibt unverändert.",
                                  timeout: 5))
        tap(app, "demo.menu.back")
        tap(app, "demo.menu.next")
        XCTAssertTrue(title.wait(for: \.label, toEqual: "Fahrt", timeout: 5))
        XCTAssertFalse(next.isEnabled)
        tap(app, "demo.menu.open")
        XCTAssertTrue(detail.wait(for: \.label, toEqual: "Beispielfahrt · 24 km in 32 Min.", timeout: 5))
        tap(app, "demo.menu.back")
        tap(app, "demo.menu.previous")
        XCTAssertTrue(title.wait(for: \.label, toEqual: "Lautstärke", timeout: 5))
        tap(app, "demo.menu.previous")
        XCTAssertTrue(title.wait(for: \.label, toEqual: "Musik", timeout: 5))
        tap(app, "demo.stop")
    }

    private func tap(_ app: XCUIApplication, _ id: String) {
        let item = app.buttons[id]
        XCTAssertTrue(item.waitForExistence(timeout: 5))
        if !item.isHittable {
            if id.hasPrefix("demo.menu.") { app.swipeUp() } else { app.swipeDown() }
            XCTAssertTrue(item.wait(for: \.isHittable, toEqual: true, timeout: 3))
        }
        item.tap()
    }

    private func checkDemo(language: String, locale: String, mode: String,
                           stopped: String, inactive: String, active: String,
                           start: String, grant: String, release: String, stop: String) {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", locale]
        if language == "de" {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryXXXL"]
        }
        app.launch()
        let badge = app.staticTexts["demo.mode"]
        XCTAssertTrue(badge.waitForExistence(timeout: 10))
        XCTAssertEqual(badge.label, mode)
        let state = app.staticTexts["demo.state"]
        XCTAssertEqual(state.label, stopped)

        func tap(_ id: String, _ label: String, expecting status: String) {
            let button = app.buttons[id]
            XCTAssertTrue(button.waitForExistence(timeout: 3))
            XCTAssertEqual(button.label, label)
            button.tap()
            XCTAssertTrue(state.wait(for: \.label, toEqual: status, timeout: 3))
        }

        tap("demo.start", start, expecting: inactive)
        tap("demo.grant", grant, expecting: active)
        XCTAssertEqual(app.staticTexts["demo.menu.title"].label, language == "de" ? "Wetter" : "Weather")
        tap("demo.release", release, expecting: inactive)
        tap("demo.grant", grant, expecting: active)
        tap("demo.stop", stop, expecting: stopped)
    }
}
