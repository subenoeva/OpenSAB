import XCTest

@MainActor final class HubUITests: XCTestCase {
  func testOverviewAndTabs() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments += ["-isolatedCockpit"]
    app.launch()
    func tap(_ id: String) {
      let button = app.buttons[id].firstMatch
      XCTAssertTrue(button.waitForExistence(timeout: 9), id)
      if !button.isHittable { app.swipeUp() }
      button.tap()
    }
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    let shot = XCTAttachment(screenshot: app.screenshot())
    shot.lifetime = .keepAlways
    shot.name = "Uebersicht18"
    add(shot)
    tap("hub.connect")
    XCTAssertTrue(app.buttons["Simulation starten"].waitForExistence(timeout: 6))
    tap("hub.close")
    tap("hub.tours")
    XCTAssertTrue(app.buttons["hub.demo"].waitForExistence(timeout: 5))
    tap("Fahren")
    XCTAssertTrue(app.buttons["hub.music"].waitForExistence(timeout: 5))
    tap("Fahrtenbuch")
    XCTAssertTrue(app.buttons["rides.demo"].waitForExistence(timeout: 5))
    tap("Garage")
    XCTAssertTrue(app.buttons["hub.expert"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["Trennen"].exists)
    tap("hub.history")
    XCTAssertTrue(app.switches["history.enabled"].firstMatch.waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["Noch keine abgeschlossenen Versuche"].exists)
  }
}

#if OPENSAB_WATCH_CHECKS && targetEnvironment(simulator)
  extension HubUITests {
    /// Requires a paired watchOS simulator with the matching companion already running.
    func testWatchHandoff() {
      continueAfterFailure = false
      let app = XCUIApplication()
      app.launchArguments += ["-isolatedCockpit"]
      app.launch()
      for key in ["Fahrtenbuch", "rides.demo", "rides.navigate", "guidance.demo", "guidance.jump.0"] {
        let control = app.buttons[key].firstMatch
        XCTAssertTrue(control.waitForExistence(timeout: 8), key)
        control.tap()
      }
      let toggle = app.switches["guidance.wrist"].firstMatch
      for _ in 0..<4 {
        if toggle.exists && toggle.isHittable { break }
        app.swipeUp()
      }
      XCTAssertTrue(toggle.isHittable)
      XCTAssertEqual(toggle.value as? String, "0")
      toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5)).tap()
      let sent = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Bereitgestellt.'")).firstMatch
      if !sent.exists { app.swipeUp() }
      XCTAssertTrue(sent.waitForExistence(timeout: 12))
      // Confirms submission to WCSession only. Inspect the paired watch separately for delivery.
    }
  }
#endif

extension HubUITests {
  func testPersonalOverview() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments += ["-isolatedCockpit"]
    app.launch()
    func tap(_ key: String) {
      let button = app.buttons[key].firstMatch
      XCTAssertTrue(button.waitForExistence(timeout: 8), key)
      if !button.isHittable { app.swipeUp() }
      button.tap()
    }
    tap("hub.edit")
    tap("home.remove.tours")
    tap("home.add.home")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertFalse(app.buttons["hub.tours"].exists)
    XCTAssertTrue(app.buttons["hub.home"].waitForExistence(timeout: 5))
    tap("hub.edit")
    tap("home.reset")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(app.buttons["hub.tours"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["hub.home"].exists)
  }
}

extension HubUITests {
  func testBackupProtectionIsOptionalAndExplicit() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments += ["-isolatedCockpit"]
    app.launch()
    XCTAssertTrue(app.buttons["Garage"].waitForExistence(timeout: 10))
    app.buttons["Garage"].tap()
    let backup = app.buttons["Lokale Sicherung"].firstMatch
    XCTAssertTrue(backup.waitForExistence(timeout: 5))
    backup.tap()
    let protect = app.switches["backup.protect"].firstMatch
    let create = app.buttons["backup.create"].firstMatch
    XCTAssertTrue(protect.waitForExistence(timeout: 5))
    XCTAssertEqual(protect.value as? String, "0")
    XCTAssertTrue(create.isEnabled)
    func toggle() {
      protect.coordinate(withNormalizedOffset: CGVector(dx: 0.88, dy: 0.5)).tap()
    }
    toggle()
    XCTAssertTrue(app.secureTextFields["backup.password"].waitForExistence(timeout: 4))
    XCTAssertFalse(create.isEnabled)
    XCTAssertTrue(app.secureTextFields["backup.confirm"].exists)
    toggle()
    XCTAssertTrue(create.isEnabled)
    XCTAssertFalse(app.secureTextFields["backup.password"].exists)
  }
}

#if DEBUG && targetEnvironment(simulator)
  extension HubUITests {
    func testPrivateAtlasAndNotices() {
      continueAfterFailure = false
      let app = XCUIApplication()
      app.launchArguments += ["-isolatedCockpit", "-seedRideMerge"]
      app.launch()
      func tap(_ id: String) {
        let control = app.buttons[id].firstMatch
        XCTAssertTrue(control.waitForExistence(timeout: 8), id)
        if !control.isHittable { app.swipeUp() }
        control.tap()
      }
      tap("Fahrtenbuch")
      tap("rides.atlas")
      XCTAssertTrue(app.staticTexts["Felder"].waitForExistence(timeout: 6))
      XCTAssertFalse(app.buttons["rides.shareRecap"].exists)
      let shot = XCTAttachment(screenshot: app.screenshot())
      shot.lifetime = .keepAlways
      shot.name = "Regionskarte18"
      add(shot)
      app.navigationBars.buttons.firstMatch.tap()
      tap("Garage")
      tap("hub.info")
      XCTAssertTrue(app.navigationBars["Datenschutz & Quellen"].waitForExistence(timeout: 6))
      app.swipeUp()
      tap("Kotlin-2.5.0")
      XCTAssertTrue(app.navigationBars["Kotlin-2.5.0"].waitForExistence(timeout: 6))
      XCTAssertFalse(app.staticTexts["Lizenztext konnte nicht geladen werden."].exists)
    }
  }
#endif
