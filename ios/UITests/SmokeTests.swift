import XCTest

final class SmokeTests: XCTestCase {
  @MainActor func testCockpitPreview() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    let preview = app.buttons["Cockpit-Vorschau"]
    XCTAssertTrue(preview.waitForExistence(timeout: 10))
    preview.tap()
    let title = app.staticTexts["cockpit.title"]
    XCTAssertTrue(title.wait(for: \.label, toEqual: "Wetter", timeout: 4))
    app.buttons["Nächster Eintrag"].tap()
    app.buttons["Öffnen"].tap()
    XCTAssertTrue(title.wait(for: \.label, toEqual: "350 m", timeout: 3))
    let image = XCTAttachment(screenshot: app.screenshot())
    image.lifetime = .keepAlways
    image.name = "Cockpit"
    add(image)
    app.buttons["Nächstes Manöver"].tap()
    XCTAssertTrue(title.wait(for: \.label, toEqual: "1,2 km", timeout: 3))
    app.buttons["Hauptmenü"].tap()
    app.buttons["Nächster Eintrag"].tap()
    app.buttons["Öffnen"].tap()
    app.buttons["Abspielen"].tap()
    XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 3))
    app.buttons["Nächster Titel"].tap()
    XCTAssertTrue(title.wait(for: \.label, toEqual: "Fernlicht", timeout: 3))
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(app.buttons["Simulation starten"].waitForExistence(timeout: 3))
    XCTAssertFalse(app.buttons["Trennen"].exists)
  }

  @MainActor func testDelayedGrant() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    let picker = app.buttons["scenario"]
    XCTAssertTrue(picker.waitForExistence(timeout: 10))
    picker.tap()
    app.buttons["Keine Freigabe"].tap()
    app.buttons["Simulation starten"].tap()
    let release = app.buttons["Freigabe simulieren"]
    XCTAssertTrue(release.waitForExistence(timeout: 7))
    let retry = app.buttons["Anzeige erneut anfordern"]
    XCTAssertFalse(retry.exists)
    XCTAssertTrue(retry.waitForExistence(timeout: 18))
    retry.tap()
    XCTAssertTrue(retry.waitForNonExistence(timeout: 3))
    XCTAssertTrue(release.waitForExistence(timeout: 5))
    release.tap()
    XCTAssertTrue(app.staticTexts["page"].wait(for: \.label, toEqual: "Test A", timeout: 4))
    XCTAssertFalse(release.exists)
    app.buttons["Trennen"].tap()
  }

  @MainActor func testOffline() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    XCTAssertTrue(app.buttons["Simulation starten"].waitForExistence(timeout: 10))
    app.buttons["Simulation starten"].tap()
    let page = app.staticTexts["page"]
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test A", timeout: 8))
    let attachment = XCTAttachment(screenshot: app.screenshot())
    attachment.lifetime = .keepAlways
    attachment.name = "Simulation"
    add(attachment)
    app.buttons["Weiter"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test B", timeout: 3))
    app.buttons["Zurück"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test A", timeout: 3))
    app.buttons["Weiter"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test B", timeout: 3))
    app.buttons["Zündungswechsel simulieren"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test A", timeout: 3))
    app.buttons["Zum Honda-Menü"].tap()
    XCTAssertTrue(app.staticTexts["Honda-Menü"].waitForExistence(timeout: 3))
    app.buttons["Handymenü öffnen"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test A", timeout: 3))
    app.buttons["Weiter"].tap()
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Test B", timeout: 3))
    app.buttons["Zum Honda-Menü"].tap()
    XCTAssertTrue(app.buttons["Handymenü öffnen"].waitForExistence(timeout: 3))
    app.buttons["Trennen"].tap()
    XCTAssertTrue(app.buttons["Simulation starten"].waitForExistence(timeout: 3))
    app.terminate()
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    XCTAssertTrue(app.buttons["Simulation starten"].waitForExistence(timeout: 8))
  }
}
