import XCTest

@MainActor final class ProfilesUITests: XCTestCase {
  func testNamedProfileInOfflineCockpit() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    func tap(_ id: String) {
      let button = app.buttons[id].firstMatch
      for _ in 0..<4 {
        if button.waitForExistence(timeout: 1) && button.isHittable { break }
        app.swipeUp()
      }
      XCTAssertTrue(button.isHittable, id)
      button.tap()
    }
    tap("cluster.offline")
    let line = app.staticTexts["cluster.text"]
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Navigation", timeout: 7))
    tap("cluster.edit")
    tap("cluster.profiles.samples")
    let template = app.descendants(matching: .any)["Musik vor Wetter und Navigation"].firstMatch
    XCTAssertTrue(template.waitForExistence(timeout: 5))
    template.tap()
    tap("cluster.profiles.add")
    let name = app.alerts.textFields.firstMatch
    XCTAssertTrue(name.waitForExistence(timeout: 4))
    name.tap()
    name.typeText("Feierabend")
    tap("Anlegen")
    tap("cluster.layout.save")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Musik", timeout: 7))
    tap("cluster.edit")
    tap("cluster.layout.reset")
    tap("cluster.layout.save")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Navigation", timeout: 7))
    tap("cluster.edit")
    tap("cluster.profiles.use")
    tap("cluster.layout.cancel")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Navigation", timeout: 7))
    tap("cluster.edit")
    tap("cluster.profiles.use")
    tap("cluster.layout.save")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Musik", timeout: 7))
    XCTAssertFalse(app.buttons["Trennen"].exists)
  }

  func testEditAndRemoveProfile() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    func tap(_ id: String) {
      let button = app.buttons[id].firstMatch
      XCTAssertTrue(button.waitForExistence(timeout: 6), id)
      if !button.isHittable { app.swipeUp() }
      button.tap()
    }
    tap("cluster.offline")
    tap("cluster.edit")
    tap("cluster.profiles.add")
    let name = app.alerts.textFields.firstMatch
    XCTAssertTrue(name.waitForExistence(timeout: 4))
    name.tap()
    name.typeText("Tag")
    tap("Anlegen")
    tap("cluster.profiles.more")
    tap("Umbenennen")
    XCTAssertTrue(name.waitForExistence(timeout: 4))
    name.tap()
    name.typeText("estour")
    app.alerts.buttons["Umbenennen"].tap()
    let profile = app.buttons["cluster.profiles.use"].firstMatch
    XCTAssertTrue(profile.waitForExistence(timeout: 4))
    XCTAssertTrue(profile.label.contains("Tagestour"))
    tap("cluster.profiles.samples")
    tap("Nur Navigation")
    tap("Durch Entwurf ersetzen")
    tap("Ersetzen")
    tap("cluster.layout.save")
    tap("cluster.edit")
    XCTAssertTrue(profile.waitForExistence(timeout: 4))
    XCTAssertFalse(profile.label.contains("Musik"))
    tap("cluster.profiles.more")
    tap("Profil löschen")
    tap("Löschen")
    XCTAssertTrue(profile.waitForNonExistence(timeout: 4))
    tap("cluster.layout.save")
    tap("cluster.edit")
    XCTAssertTrue(app.buttons["cluster.profiles.add"].waitForExistence(timeout: 4))
    XCTAssertFalse(profile.exists)
  }
}
