import XCTest

#if OPENSAB_VOLUME_AUTOMATION && !targetEnvironment(simulator)
  import AVFAudio
#endif

@MainActor
final class InteractiveTests: XCTestCase {
  private func openCockpit(largeText: Bool = false) -> XCUIApplication {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    if largeText {
      app.launchArguments += [
        "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL",
      ]
    }
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    let button = app.buttons["KMP-Simulation"]
    if largeText {
      // The starting screen is a lazy List. Offscreen rows may not exist yet.
      XCTAssertTrue(app.navigationBars.firstMatch.waitForExistence(timeout: 10))
      for _ in 0..<4 {
        if button.exists && button.isHittable { break }
        app.swipeUp()
      }
    }
    XCTAssertTrue(button.waitForExistence(timeout: 10))
    button.tap()
    check("Wetter", app)
    return app
  }

  private func check(_ text: String, _ app: XCUIApplication) {
    XCTAssertTrue(app.staticTexts["kmp.title"].wait(for: \.label, toEqual: text, timeout: 6))
  }

  private func capture(_ name: String, _ app: XCUIApplication) {
    let image = XCTAttachment(screenshot: app.screenshot())
    image.name = name
    image.lifetime = .keepAlways
    add(image)
  }

  func testCockpit() {
    let app = openCockpit()
    capture("KMP-Menü", app)
    let select = app.buttons["kmp.SELECT"]
    let next = app.buttons["kmp.NEXT"]
    select.tap()
    check("19 °C", app)
    select.tap()
    XCTAssertTrue(app.staticTexts["kmp.speech"].waitForExistence(timeout: 3))
    app.buttons["kmp.nextSample"].tap()
    check("21 °C", app)
    app.buttons["kmp.BACK"].tap()
    check("Wetter", app)
    next.tap()
    check("Navigation", app)
    select.tap()
    check("350 m", app)
    capture("KMP-Navigation", app)
    app.buttons["kmp.nextSample"].tap()
    check("1,2 km", app)
    app.buttons["Hauptmenü"].tap()
    check("Navigation", app)
    next.tap()
    check("Musik", app)
    select.tap()
    check("Küstenstraße", app)
    let back = app.buttons["kmp.BACK"]
    back.tap()
    XCTAssertTrue(back.wait(for: \.label, toEqual: "Pause", timeout: 3))
    select.tap()
    check("Fernlicht", app)
    app.buttons["Stummschalten"].tap()
    XCTAssertTrue(app.buttons["Ton einschalten"].waitForExistence(timeout: 3))
    app.buttons["Ton einschalten"].tap()
    capture("KMP-Musik", app)
    app.buttons["Zum Honda-Menü"].tap()
    check("Honda-Menü", app)
    app.buttons["Zündungswechsel simulieren"].tap()
    XCTAssertTrue(app.buttons["Handymenü öffnen"].waitForExistence(timeout: 4))
    app.buttons["Handymenü öffnen"].tap()
    check("Fernlicht", app)
    app.buttons["Stopp"].tap()
    check("Simulation beendet", app)
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(app.buttons["Simulation starten"].waitForExistence(timeout: 4))
  }

  func testLargeTextControls() {
    let app = openCockpit(largeText: true)
    app.buttons["kmp.SELECT"].tap()
    check("19 °C", app)
    let quieter = app.buttons["kmp.minus"]
    let louder = app.buttons["kmp.plus"]
    if !quieter.isHittable { app.swipeUp() }
    quieter.tap()
    louder.tap()
    XCTAssertGreaterThan(louder.frame.midY, quieter.frame.midY)
    capture("KMP-Große-Schrift", app)
    app.buttons["Hauptmenü"].tap()
    check("Wetter", app)
  }

  func testDataAndPopup() {
    let app = openCockpit()
    app.buttons["kmp.weather"].tap()
    let query = app.textFields["weather.query"]
    XCTAssertTrue(query.waitForExistence(timeout: 4))
    XCTAssertFalse(app.buttons["weather.search"].isEnabled)
    capture("KMP-Ortswahl", app)
    app.buttons["kmp.done"].tap()
    check("19 °C", app)
    app.buttons["kmp.route"].tap()
    XCTAssertTrue(app.buttons["gpx.play"].waitForExistence(timeout: 4))
    capture("KMP-GPX", app)
    app.buttons["gpx.play"].tap()
    app.buttons["gpx.finish"].tap()
    app.buttons["kmp.done"].tap()
    check("Ziel erreicht", app)
    app.buttons["kmp.notice"].tap()
    XCTAssertTrue(app.staticTexts["kmp.popup"].waitForExistence(timeout: 4))
    capture("KMP-Hinweis", app)
    app.buttons["kmp.BACK"].tap()
    XCTAssertTrue(app.staticTexts["kmp.popup"].waitForNonExistence(timeout: 4))
    check("Ziel erreicht", app)
    app.buttons["kmp.full"].tap()
    XCTAssertTrue(app.buttons["kmp.exit"].waitForExistence(timeout: 4))
    capture("KMP-Vollbild", app)
    app.buttons["kmp.exit"].tap()
    check("Ziel erreicht", app)
  }

  func testCustomizeMenu() {
    let app = openCockpit()
    app.buttons["kmp.layout"].tap()
    let weather = app.switches["layout.weather"].firstMatch
    XCTAssertTrue(weather.waitForExistence(timeout: 4))
    capture("KMP-Einträge", app)
    weather.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
    app.buttons["kmp.done"].tap()
    check("Navigation", app)
    app.buttons["kmp.layout"].tap()
    app.buttons["layout.reset"].tap()
    app.buttons["kmp.done"].tap()
    app.buttons["kmp.PREVIOUS"].tap()
    check("Wetter", app)
  }

  private func localSection(_ title: String) -> XCUIApplication {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    XCTAssertTrue(app.navigationBars.firstMatch.waitForExistence(timeout: 10))
    let entry = app.buttons[title]
    for _ in 0..<4 {
      if entry.exists && entry.isHittable { break }
      app.swipeUp()
    }
    XCTAssertTrue(entry.waitForExistence(timeout: 4))
    entry.tap()
    return app
  }

  #if OPENSAB_VOLUME_AUTOMATION && !targetEnvironment(simulator)
    // Only with an attended phone, active local music and explicit consent.
    func testPhysicalMediaButtons() throws {
      let app = localSection("media.diagnostics")
      XCTAssertTrue(app.buttons["trace.phone"].waitForExistence(timeout: 5))
      app.buttons["trace.phone"].tap()
      let stop = app.buttons["trace.stop"]
      XCTAssertTrue(stop.waitForExistence(timeout: 5))
      defer { if stop.exists { stop.tap() } }
      let level = app.descendants(matching: .any)["trace.level"].firstMatch
      XCTAssertTrue(level.waitForExistence(timeout: 5))
      func percent() -> Int? {
        guard let value = level.value as? String else { return nil }
        return Int(value.filter { $0.isNumber })
      }
      func waitForLevel(_ check: (Int) -> Bool) -> Bool {
        let deadline = ContinuousClock.now.advanced(by: .seconds(4))
        repeat {
          if let current = percent(), check(current) { return true }
          RunLoop.current.run(until: Date(timeIntervalSinceNow: 0.1))
        } while ContinuousClock.now < deadline
        return false
      }
      let baseline = try XCTUnwrap(percent())
      let audio = AVAudioSession.sharedInstance()
      let detected = audio.isOtherAudioPlaying
      // The runner is a separate process. Only an attended, explicitly
      // confirmed run can substitute for its audio hint.
      #if !OPENSAB_AUDIBLE_CONFIRMED
        guard detected else { throw XCTSkip("Testprozess erkennt keine andere Audio-App.") }
      #endif
      guard baseline > 6 else { throw XCTSkip("Pegel zu niedrig. Keine Tasteneingabe.") }
      func readyForButton() -> Bool {
        app.state == .runningForeground && stop.exists && level.exists
          && (!detected || audio.isOtherAudioPlaying)
      }
      guard readyForButton(), percent() == baseline else {
        throw XCTSkip("Ausgabe hat sich geändert.")
      }
      XCUIDevice.shared.press(.volumeDown)
      guard waitForLevel({ $0 < baseline }), let lower = percent(), lower < baseline else {
        XCTFail("Keine messbare Absenkung. Pegel am Gerät prüfen.")
        return
      }
      RunLoop.current.run(until: Date(timeIntervalSinceNow: 2))
      guard readyForButton(), percent() == lower else {
        XCTFail("Ausgabe geändert. Keine weitere Taste ausgelöst.")
        return
      }
      XCUIDevice.shared.press(.volumeUp)
      XCTAssertTrue(waitForLevel { $0 == baseline })
    }
  #endif

  func testMediaDiagnostics() {
    let app = localSection("media.diagnostics")
    XCTAssertTrue(app.buttons["trace.phone"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["trace.bike"].exists)
    app.buttons["trace.example"].tap()
    XCTAssertTrue(app.buttons["trace.clear"].waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["Beispiel · simulierte Werte"].firstMatch.exists)
    let pairs = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Zeitliche Paare"))
      .firstMatch
    XCTAssertTrue(pairs.waitForExistence(timeout: 5))
    pairs.tap()
    let matching = app.staticTexts.matching(
      NSPredicate(format: "label CONTAINS %@", "passende Richtung")
    ).firstMatch
    XCTAssertTrue(matching.waitForExistence(timeout: 5))
    capture("KMP-HID14", app)
    pairs.tap()
    app.buttons["trace.export"].tap()
    let cancel = app.buttons.matching(NSPredicate(format: "label IN %@", ["Abbrechen", "Cancel"]))
      .firstMatch
    let save = app.buttons.matching(NSPredicate(format: "label IN %@", ["Sichern", "Save"]))
      .firstMatch
    XCTAssertTrue(save.waitForExistence(timeout: 15))
    if cancel.exists && cancel.isHittable {
      cancel.tap()
    } else {
      app.navigationBars["FullDocumentManagerViewControllerNavigationBar"].swipeDown()
    }
    XCTAssertTrue(save.waitForNonExistence(timeout: 5))
    app.buttons["trace.clear"].tap()
    app.buttons["trace.phone"].tap()
    XCTAssertTrue(app.buttons["trace.stop"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["trace.export"].exists)
    app.buttons["trace.stop"].tap()
    XCTAssertTrue(app.buttons["trace.clear"].waitForExistence(timeout: 5))
    app.buttons["trace.clear"].tap()
    app.buttons["trace.phone"].tap()
    XCTAssertTrue(app.buttons["trace.stop"].waitForExistence(timeout: 5))
    app.navigationBars.buttons.firstMatch.tap()
    app.buttons["media.diagnostics"].tap()
    XCTAssertTrue(app.buttons["trace.clear"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["trace.stop"].exists)
    app.buttons["trace.clear"].tap()
    app.buttons["trace.phone"].tap()
    XCTAssertTrue(app.buttons["trace.stop"].waitForExistence(timeout: 5))
    XCUIDevice.shared.press(.home)
    app.activate()
    XCTAssertTrue(app.buttons["trace.clear"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["trace.stop"].exists)
    XCTAssertTrue(app.staticTexts["Ansicht verlassen oder iPhone inaktiv"].firstMatch.exists)
  }

  func testJumpInAndReturn() {
    let app = localSection("rides.open")
    func tap(_ id: String) {
      let button = app.buttons[id].firstMatch
      // On compact screens List creates the lower rows only after scrolling.
      for _ in 0..<3 {
        if button.waitForExistence(timeout: 1) && button.isHittable { break }
        app.swipeUp()
      }
      XCTAssertTrue(button.isHittable, id)
      button.tap()
    }
    tap("rides.demo")
    tap("rides.navigate")
    tap("guidance.demo")
    XCTAssertTrue(app.buttons["guidance.jump.0"].waitForExistence(timeout: 3))
    capture("KMP-Einstieg10", app)
    tap("guidance.jump.0")
    tap("guidance.advance")
    tap("guidance.detour")
    XCTAssertTrue(app.buttons["guidance.return"].waitForExistence(timeout: 3))
    XCTAssertFalse(app.buttons["guidance.route"].exists)
    capture("KMP-Rueckkehr10", app)
    tap("guidance.return")
    XCTAssertTrue(app.buttons["guidance.advance"].waitForExistence(timeout: 3))
    tap("guidance.change")
    tap("guidance.start")
    tap("guidance.return")
    app.swipeUp()
    tap("guidance.stop")
    app.swipeDown()
    XCTAssertTrue(app.buttons["guidance.demo"].waitForExistence(timeout: 3))
  }

  func testPrepareAndResume() {
    let app = localSection("rides.open")
    func tap(_ id: String) {
      let button = app.buttons[id].firstMatch
      for _ in 0..<3 {
        if button.waitForExistence(timeout: 1) && button.isHittable { break }
        app.swipeUp()
      }
      XCTAssertTrue(button.isHittable, id)
      button.tap()
    }
    tap("rides.demo")
    tap("rides.prepare")
    let direction = app.switches["prepare.reverse"].firstMatch
    XCTAssertTrue(direction.waitForExistence(timeout: 4))
    direction.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
    XCTAssertEqual(direction.value as? String, "1")
    capture("KMP-Tour11", app)
    tap("prepare.go")
    let reversed = app.switches["guidance.reverse"].firstMatch
    XCTAssertTrue(reversed.waitForExistence(timeout: 4))
    XCTAssertEqual(reversed.value as? String, "1")
    tap("guidance.demo")
    tap("guidance.jump.0")
    tap("guidance.advance")
    let activity = app.switches["guidance.activity"].firstMatch
    if !activity.exists || !activity.isHittable { app.swipeUp() }
    XCTAssertTrue(activity.waitForExistence(timeout: 4))
    activity.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
    XCTAssertEqual(activity.value as? String, "1")
    capture("KMP-Aktivitaet11", app)
    activity.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
    XCTAssertEqual(activity.value as? String, "0")
    tap("guidance.stop")
    app.swipeDown()
    tap("guidance.demo")
    tap("guidance.continue")
    tap("guidance.return")
    XCTAssertTrue(app.buttons["guidance.advance"].waitForExistence(timeout: 4))
    tap("guidance.focus")
    XCTAssertTrue(app.buttons["focus.music"].waitForExistence(timeout: 4))
    capture("KMP-Fahransicht11", app)
    tap("focus.music")
    XCTAssertFalse(app.buttons["music.play"].exists)
    if !app.buttons["music.enable"].exists { tap("Apple Musik") }
    XCTAssertTrue(app.buttons["music.enable"].waitForExistence(timeout: 4))
    tap("focus.done")
    tap("guidance.focus")
    XCTAssertTrue(app.buttons["guidance.advance"].waitForExistence(timeout: 4))
  }

  #if DEBUG && targetEnvironment(simulator)
    func testTourContactsAndTemplates() {
      let app = localSection("contacts.open")
      app.buttons["contacts.add"].tap()
      let name = app.textFields["contacts.name"]
      XCTAssertTrue(name.waitForExistence(timeout: 4))
      name.tap()
      name.typeText("Testperson")
      let number = app.textFields["contacts.number"]
      number.tap()
      number.typeText("03000000000")
      app.buttons["contacts.save"].tap()
      let phrase = app.buttons["contacts.phrase"]
      XCTAssertTrue(phrase.waitForExistence(timeout: 4))
      phrase.tap()
      app.buttons["Ich bin gut angekommen."].tap()
      app.buttons["contacts.save"].tap()
      let clear = app.buttons["contacts.clear"]
      XCTAssertTrue(clear.waitForExistence(timeout: 4))
      XCTAssertTrue(app.buttons["Ich bin gut angekommen."].exists)
      capture("KMP-Kontakte12", app)
      clear.tap()
      app.buttons["Alle löschen"].tap()
      XCTAssertTrue(clear.waitForNonExistence(timeout: 4))
    }
  #endif

  func testSilentAudioCheck() {
    let app = localSection("rides.open")
    app.buttons["rides.demo"].tap()
    app.buttons["rides.navigate"].tap()
    app.buttons["guidance.audio"].tap()
    XCTAssertTrue(
      app.descendants(matching: .any)["helmet.output"].firstMatch.waitForExistence(timeout: 5))
    XCTAssertTrue(app.buttons["helmet.test"].exists)
    XCTAssertFalse(app.buttons["helmet.stop"].exists)
    capture("KMP-Helm12", app)
    app.buttons["helmet.done"].tap()
    app.buttons["guidance.demo"].tap()
    app.buttons["guidance.jump.0"].tap()
    let speech = app.switches["guidance.speech"].firstMatch
    if !speech.exists { app.swipeUp() }
    XCTAssertEqual(speech.value as? String, "0")
  }

  #if DEBUG && targetEnvironment(simulator)
    func testPhoneMediaIsExplicitAndIndependent() {
      let app = localSection("music.open")
      XCTAssertTrue(app.buttons["music.enable"].waitForExistence(timeout: 5))
      app.buttons["iPhone"].firstMatch.tap()
      let play = app.buttons["phone.toggle"]
      XCTAssertTrue(play.waitForExistence(timeout: 4))
      XCTAssertFalse(play.isEnabled)
      XCTAssertFalse(app.buttons["music.enable"].exists)
      XCTAssertFalse(app.buttons["spotify.connect"].exists)
      XCTAssertFalse(app.switches["music.share"].exists)
      XCTAssertTrue(
        app.staticTexts["phone.simulator"].exists
          || app.descendants(matching: .any)["phone.simulator"].firstMatch.exists)
      app.buttons["phone.setup"].tap()
      let enable = app.switches["phone.enable"].firstMatch
      let manual = app.staticTexts["template.manual"]
      let export = app.buttons["template.export"]
      XCTAssertTrue(app.buttons["phone.done"].waitForExistence(timeout: 5))
      let hasTemplates = export.exists
      for title in ["OpenSAB Back", "OpenSAB Play", "OpenSAB Next"] {
        XCTAssertTrue(app.staticTexts[title].firstMatch.exists)
      }
      capture("KMP-MedienSetup13", app)
      if hasTemplates {
        for id in ["template.previous", "template.toggle", "template.next"] {
          XCTAssertTrue(app.buttons[id].firstMatch.exists, id)
        }
        app.buttons["template.export"].tap()
        let cancel = app.buttons.matching(
          NSPredicate(format: "label IN %@", ["Abbrechen", "Cancel"])
        ).firstMatch
        let save = app.buttons.matching(
          NSPredicate(format: "label IN %@", ["Sichern", "Save"])
        ).firstMatch
        XCTAssertTrue(save.waitForExistence(timeout: 15))
        capture("KMP-MedienExport13", app)
        if cancel.exists && cancel.isHittable {
          cancel.tap()
        } else {
          // On iOS 26, Files may place Cancel in its overflow menu.
          let bar = app.navigationBars["FullDocumentManagerViewControllerNavigationBar"]
          XCTAssertTrue(bar.exists)
          bar.swipeDown()
        }
        XCTAssertTrue(save.waitForNonExistence(timeout: 5))
      } else {
        XCTAssertTrue(manual.waitForExistence(timeout: 4))
        for id in ["template.previous", "template.toggle", "template.next"] {
          XCTAssertFalse(app.buttons[id].firstMatch.exists, id)
        }
      }
      if !enable.exists || !enable.isHittable { app.swipeUp() }
      XCTAssertTrue(enable.waitForExistence(timeout: 5))
      enable.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
      app.buttons["phone.done"].tap()
      XCTAssertTrue(play.wait(for: \.isEnabled, toEqual: true, timeout: 5))
      XCTAssertTrue(app.buttons["phone.previous"].isEnabled)
      XCTAssertTrue(app.buttons["phone.next"].isEnabled)
      capture("KMP-Medien13", app)
      app.buttons["Spotify"].firstMatch.tap()
      XCTAssertTrue(app.textFields["spotify.client"].waitForExistence(timeout: 4))
      XCTAssertFalse(play.exists)
      app.buttons["iPhone"].firstMatch.tap()
      XCTAssertTrue(play.waitForExistence(timeout: 4))
      XCTAssertTrue(play.isEnabled)
      app.buttons["phone.setup"].tap()
      XCTAssertTrue((hasTemplates ? export : manual).waitForExistence(timeout: 5))
      if !enable.exists || !enable.isHittable { app.swipeUp() }
      XCTAssertTrue(enable.waitForExistence(timeout: 5))
      enable.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
      app.buttons["phone.done"].tap()
      XCTAssertTrue(play.waitForExistence(timeout: 4))
      XCTAssertFalse(play.isEnabled)
      app.buttons["Apple Musik"].firstMatch.tap()
      XCTAssertTrue(app.buttons["music.enable"].waitForExistence(timeout: 4))
    }
  #endif

  func testSpotifySetupAndHome() {
    let app = localSection("music.open")
    let spotify = app.buttons["Spotify"].firstMatch
    XCTAssertTrue(spotify.waitForExistence(timeout: 4))
    spotify.tap()
    XCTAssertTrue(app.textFields["spotify.client"].waitForExistence(timeout: 4))
    XCTAssertFalse(app.buttons["spotify.connect"].isEnabled)
    capture("KMP-Spotify11", app)
    app.navigationBars.buttons.firstMatch.tap()
    let home = app.buttons["home.open"]
    if !home.exists || !home.isHittable { app.swipeUp() }
    home.tap()
    XCTAssertTrue(app.textFields["home.query"].waitForExistence(timeout: 4))
    XCTAssertFalse(app.buttons["home.search"].isEnabled)
    XCTAssertFalse(app.buttons["home.go"].exists)
  }

  func testNoAutomaticAccess() {
    let app = localSection("recording.open")
    XCTAssertTrue(app.buttons["recording.start"].waitForExistence(timeout: 4))
    XCTAssertFalse(app.buttons["recording.stop"].exists)
    capture("KMP-Aufnahme10", app)
    app.navigationBars.buttons.firstMatch.tap()
    let music = app.buttons["music.open"]
    if !music.exists || !music.isHittable { app.swipeUp() }
    music.tap()
    XCTAssertFalse(app.buttons["music.play"].exists)
    if !app.buttons["music.enable"].exists { app.buttons["Apple Musik"].firstMatch.tap() }
    XCTAssertTrue(app.buttons["music.enable"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["music.play"].exists)
  }

  func testRideDemo() {
    let app = localSection("rides.open")
    XCTAssertTrue(app.buttons["rides.demo"].waitForExistence(timeout: 5))
    app.buttons["rides.demo"].tap()
    XCTAssertTrue(app.buttons["rides.replay"].waitForExistence(timeout: 5))
    capture("KMP-Tour", app)
    app.buttons["rides.export"].tap()
    XCTAssertTrue(app.images["rides.postcard"].waitForExistence(timeout: 8))
    capture("KMP-Postkarte", app)
    let save = app.buttons["rides.save"]
    if !save.exists || !save.isHittable { app.swipeUp() }
    XCTAssertTrue(save.waitForExistence(timeout: 4) && save.isEnabled)
    app.navigationBars.buttons.firstMatch.tap()
    app.buttons["rides.replay"].tap()
    XCTAssertTrue(app.buttons["kmp.exit"].waitForExistence(timeout: 6))
    XCTAssertTrue(app.buttons["kmp.play"].waitForExistence(timeout: 6))
    app.buttons["kmp.play"].tap()
    XCTAssertTrue(app.buttons["kmp.play"].wait(for: \.label, toEqual: "Abspielen", timeout: 3))
    capture("KMP-Tourwiedergabe", app)
    app.buttons["kmp.exit"].tap()
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(app.buttons["rides.replay"].waitForExistence(timeout: 5))
  }

  func testLocalTools() {
    let app = localSection("Lokale Sicherung")
    XCTAssertTrue(app.buttons["backup.restore"].waitForExistence(timeout: 4))
    XCTAssertTrue(app.switches["backup.rides"].firstMatch.value as? String == "0")
    capture("KMP-Sicherung", app)
    app.navigationBars.buttons.firstMatch.tap()
    app.buttons["Wartung"].tap()
    XCTAssertTrue(app.buttons["maintenance.addBike"].waitForExistence(timeout: 4))
    app.buttons["maintenance.addBike"].tap()
    XCTAssertTrue(app.textFields["maintenance.name"].waitForExistence(timeout: 4))
    app.buttons["maintenance.saveBike"].tap()
    XCTAssertTrue(
      app.staticTexts["Trage den Kilometerstand als ganze Zahl von 0 bis 9.999.999 ein."]
        .waitForExistence(timeout: 4))
  }

  func testManualExercises() {
    let app = openCockpit()
    app.buttons["kmp.layout"].tap()
    for feature in ["garage", "sosTest"] {
      let toggle = app.switches["layout." + feature].firstMatch
      XCTAssertTrue(toggle.waitForExistence(timeout: 4))
      toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
    }
    app.buttons["kmp.done"].tap()
    let previous = app.buttons["kmp.PREVIOUS"]
    previous.tap()
    check("SOS-Test", app)
    let select = app.buttons["kmp.SELECT"]
    select.tap()
    check("Test starten", app)
    select.tap()
    XCTAssertTrue(app.buttons["kmp.cancelTest"].waitForExistence(timeout: 3))
    capture("KMP-SOS", app)
    app.buttons["kmp.cancelTest"].tap()
    check("Test abgebrochen", app)
    app.buttons["kmp.BACK"].tap()
    check("SOS-Test", app)
    previous.tap()
    check("Garage · Test", app)
    select.tap()
    check("Tor A", app)
    select.tap()
    XCTAssertTrue(select.wait(for: \.label, toEqual: "Bestätigen", timeout: 3))
    capture("KMP-Garage", app)
    select.tap()
    XCTAssertTrue(app.staticTexts["Test #1 · nur lokal"].waitForExistence(timeout: 4))
  }

  func testEngineSwitch() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    let picker = app.buttons["session.engine"]
    XCTAssertTrue(picker.waitForExistence(timeout: 10))
    picker.tap()
    app.buttons["KMP"].tap()
    app.buttons["Simulation starten"].tap()
    let page = app.staticTexts["page"]
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test A", timeout: 8))
    XCTAssertFalse(picker.exists)
    let active = app.staticTexts["active.engine"]
    XCTAssertTrue(active.waitForExistence(timeout: 4) && active.label.contains("KMP"))
    app.buttons["Weiter"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test B", timeout: 4))
    app.buttons["Zündungswechsel simulieren"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test A", timeout: 4))
    app.buttons["Trennen"].tap()
    picker.tap()
    app.buttons["Swift"].tap()
    app.buttons["Simulation starten"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test A", timeout: 8))
    XCTAssertTrue(active.waitForExistence(timeout: 4) && active.label.contains("Swift"))
    app.buttons["Trennen"].tap()
  }

  #if targetEnvironment(simulator)
    // Keep this test off real phones. Switching tabs initializes the Bluetooth manager.
    func testMotorcycleEngineSelection() {
      continueAfterFailure = false
      let app = XCUIApplication()
      app.launchArguments.append("-isolatedCockpit")
      app.launch()
      XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
      app.buttons["hub.connect"].tap()
      let picker = app.buttons["session.engine"]
      XCTAssertTrue(picker.waitForExistence(timeout: 10))
      picker.tap()
      app.buttons["KMP"].tap()
      app.buttons["Motorrad"].tap()
      let diagnostic = app.switches.matching(NSPredicate(format: "label == ''")).firstMatch
      XCTAssertTrue(diagnostic.waitForExistence(timeout: 5))
      XCTAssertFalse(picker.exists)
      diagnostic.tap()
      XCTAssertTrue(picker.waitForExistence(timeout: 4))
      XCTAssertTrue(picker.label.contains("Swift"))
      picker.tap()
      app.buttons["KMP"].tap()
      XCTAssertTrue(picker.label.contains("KMP"))
      capture("Motorrad-KMP", app)
      diagnostic.tap()
      XCTAssertFalse(picker.exists)
      diagnostic.tap()
      XCTAssertTrue(picker.label.contains("Swift"))
    }
  #endif

  func testScenarios() {
    let app = openCockpit()
    app.buttons["Test A/B"].tap()
    check("Test A", app)
    app.buttons["kmp.NEXT"].tap()
    check("Test B", app)
    app.buttons["kmp.scenario"].tap()
    app.buttons["Zuweisung abgelehnt"].tap()
    check("Test angehalten", app)
    app.buttons["kmp.scenario"].tap()
    app.buttons["Keine Freigabe"].tap()
    check("Freigabe fehlt", app)
    let retry = app.buttons["Anzeige erneut anfordern"]
    XCTAssertTrue(retry.waitForExistence(timeout: 19))
    retry.tap()
    XCTAssertTrue(retry.waitForNonExistence(timeout: 3))
    app.buttons["Freigabe simulieren"].tap()
    check("Test A", app)
    app.buttons["Zündungswechsel simulieren"].tap()
    check("Freigabe fehlt", app)
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(app.buttons["KMP-Simulation"].waitForExistence(timeout: 4))
    app.buttons["KMP-Simulation"].tap()
    check("Wetter", app)
  }
}

#if OPENSAB_MAP_CHECKS && targetEnvironment(simulator)
  extension InteractiveTests {
    func testMapReplay() {
      let app = localSection("rides.open")
      app.buttons["rides.demo"].tap()
      let open = app.buttons["rides.map"]
      if !open.exists || !open.isHittable { app.swipeUp() }
      open.tap()
      let play = app.buttons["tourmap.play"]
      XCTAssertTrue(play.waitForExistence(timeout: 10))
      app.buttons["3D-Relief"].tap()
      app.buttons["tourmap.center"].tap()
      play.tap()
      XCTAssertTrue(play.wait(for: \.label, toEqual: "Pause", timeout: 4))
      app.buttons["tourmap.rate"].tap()
      play.tap()
      XCTAssertTrue(play.wait(for: \.label, toEqual: "Abspielen", timeout: 4))
      capture("KMP-Tourkarte10", app)
    }

    func testMapSelection() {
      let app = localSection("rides.open")
      app.buttons["rides.demo"].tap()
      app.buttons["rides.navigate"].tap()
      app.buttons["guidance.demo"].tap()
      app.swipeUp()
      app.buttons["guidance.map"].tap()
      XCTAssertTrue(app.buttons["tourmap.fit"].waitForExistence(timeout: 10))
      app.buttons["tourmap.center"].tap()
      app.buttons["Satellit"].tap()
      app.buttons["3D-Relief"].tap()
      app.buttons["tourmap.fit"].tap()
      capture("KMP-Streckenkarte10", app)
      app.buttons["tourmap.select"].tap()
      XCTAssertTrue(app.buttons["guidance.manual"].waitForExistence(timeout: 5))
      app.buttons["guidance.manual"].tap()
      XCTAssertTrue(app.buttons["guidance.focus"].waitForExistence(timeout: 5))
    }
  }
#endif

#if OPENSAB_LOCATION_CHECKS && targetEnvironment(simulator)
  import CoreLocation

  extension InteractiveTests {
    /// Dedicated simulator only. Never change the real phone's permissions or location.
    func testSimulatedLocation() {
      let device = XCUIDevice.shared
      let previous = device.location
      defer { device.location = previous }
      func move(_ lat: Double, _ lon: Double) {
        device.location = XCUILocation(location: CLLocation(latitude: lat, longitude: lon))
      }
      move(53.544, 9.982)
      let app = localSection("rides.open")
      app.buttons["rides.demo"].tap()
      app.buttons["rides.navigate"].tap()
      app.buttons["guidance.gps"].tap()
      let system = XCUIApplication(bundleIdentifier: "com.apple.springboard")
      let once = system.buttons.matching(
        NSPredicate(format: "label IN %@", ["Allow Once", "Einmal erlauben"])
      ).firstMatch
      if once.waitForExistence(timeout: 4) { once.tap() }
      let jump = app.buttons["guidance.jump.0"]
      XCTAssertTrue(jump.waitForExistence(timeout: 12))
      jump.tap()
      let calculate = app.buttons["guidance.route"]
      XCTAssertFalse(calculate.exists)
      move(53.5529, 10.0064)
      XCTAssertTrue(calculate.waitForExistence(timeout: 10))
      XCTAssertFalse(app.buttons["guidance.return"].exists)
      capture("KMP-GPS10", app)
      #if OPENSAB_MAP_CHECKS
        calculate.tap()
        let map = app.buttons["Anfahrt auf Karte zeigen"]
        // The extra routing consent row can push the map action below the visible list.
        if !map.waitForExistence(timeout: 3) || !map.isHittable { app.swipeUp() }
        XCTAssertTrue(map.waitForExistence(timeout: 12))
        map.tap()
        XCTAssertTrue(app.staticTexts["tourmap.instruction"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["Anfahrt"].exists)
        capture("KMP-Anfahrt10", app)
        app.buttons["Fertig"].tap()
      #endif
      move(53.5450, 9.9860)
      XCTAssertTrue(calculate.waitForNonExistence(timeout: 8))
      XCTAssertTrue(app.buttons["guidance.focus"].exists)
      device.press(.home)
      app.activate()
      let resume = app.buttons["guidance.resume"]
      XCTAssertTrue(resume.waitForExistence(timeout: 6))
      resume.tap()
      move(53.5465, 9.9888)
      XCTAssertTrue(resume.waitForNonExistence(timeout: 8))
      XCTAssertFalse(app.buttons["guidance.gps"].exists)
      XCTAssertTrue(app.buttons["guidance.focus"].exists)
      let background = app.switches["guidance.background"].firstMatch
      if !background.exists || !background.isHittable { app.swipeUp() }
      XCTAssertTrue(background.waitForExistence(timeout: 4))
      XCTAssertEqual(background.value as? String, "0")
      background.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
      XCTAssertEqual(background.value as? String, "1")
      device.press(.home)
      move(53.5470, 9.9930)
      app.activate()
      XCTAssertTrue(app.buttons["guidance.focus"].waitForExistence(timeout: 5))
      XCTAssertFalse(resume.exists)
      XCTAssertEqual(background.value as? String, "1")
      background.coordinate(withNormalizedOffset: CGVector(dx: 0.81, dy: 0.5)).tap()
      XCTAssertEqual(background.value as? String, "0")
    }
  }
#endif

#if DEBUG && targetEnvironment(simulator)
  extension InteractiveTests {
    func testTourBreaksAndSavedPlan() {
      continueAfterFailure = false
      let app = XCUIApplication()
      app.launchArguments += ["-isolatedCockpit", "-seedRideMerge"]
      app.launch()
      XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
      app.buttons["hub.connect"].tap()
      XCTAssertTrue(app.navigationBars.firstMatch.waitForExistence(timeout: 10))
      func tap(_ key: String, upwards: Bool = false) {
        let button = app.buttons[key].firstMatch
        for _ in 0..<5 {
          if button.waitForExistence(timeout: 0.6) && button.isHittable { break }
          if upwards { app.swipeDown() } else { app.swipeUp() }
        }
        XCTAssertTrue(button.isHittable, key)
        button.tap()
      }
      tap("rides.open")
      let entry = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Etappe 1"))
        .firstMatch
      XCTAssertTrue(entry.waitForExistence(timeout: 5))
      entry.tap()
      tap("rides.prepare")
      tap("prepare.add")
      XCTAssertTrue(app.textFields["break.name"].waitForExistence(timeout: 3))
      capture("Halt15", app)
      let name = app.textFields["break.name"]
      name.coordinate(withNormalizedOffset: CGVector(dx: 0.99, dy: 0.5)).tap()
      name.typeText(" am See")
      XCTAssertEqual(name.value as? String, "Pause am See")
      tap("break.done")
      tap("prepare.add")
      tap("break.done")
      tap("prepare.stop.1", upwards: true)
      tap("break.cancel")
      XCTAssertTrue(app.buttons["prepare.stop.2"].waitForExistence(timeout: 3))
      capture("Zeitplan15", app)
      tap("prepare.save")
      XCTAssertTrue(app.buttons["prepare.delete"].waitForExistence(timeout: 3))
      app.navigationBars.buttons.firstMatch.tap()
      tap("rides.prepare")
      tap("prepare.stop.2")
      XCTAssertTrue(app.textFields["break.name"].waitForExistence(timeout: 3))
      XCTAssertEqual(name.value as? String, "Pause am See")
      tap("break.delete")
      app.buttons["Entfernen"].firstMatch.tap()
      tap("Änderungen verwerfen")
      XCTAssertTrue(app.buttons["prepare.stop.2"].waitForExistence(timeout: 3))
      tap("prepare.delete")
      app.buttons["Plan löschen"].firstMatch.tap()
      XCTAssertTrue(app.buttons["prepare.delete"].waitForNonExistence(timeout: 4))
      XCTAssertFalse(app.buttons["prepare.stop.1"].exists)
    }
  }
#endif
