import XCTest

@MainActor final class CockpitLabUITests: XCTestCase {
  func testGraphicalDetailAndTimedNotice() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments += ["-isolatedCockpit"]
    app.launch()
    func tap(_ id: String) {
      let button = app.buttons[id].firstMatch
      XCTAssertTrue(button.waitForExistence(timeout: 9), id)
      if !button.isHittable { app.swipeUp() }
      XCTAssertTrue(button.wait(for: \.isEnabled, toEqual: true, timeout: 4))
      button.tap()
    }
    tap("Fahren")
    tap("cockpit.lab")
    let page = app.staticTexts["lab.title"]
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Navigation", timeout: 8))
    tap("lab.open")
    XCTAssertTrue(page.wait(for: \.label, toEqual: "350 m", timeout: 6))
    tap("lab.next")
    XCTAssertTrue(page.wait(for: \.label, toEqual: "1,2 km", timeout: 6))
    tap("lab.hint.2")
    let notice = app.staticTexts["lab.notice"]
    XCTAssertTrue(notice.waitForExistence(timeout: 4))
    let shot = XCTAttachment(screenshot: app.screenshot())
    shot.lifetime = .keepAlways
    shot.name = "CockpitLabor17"
    add(shot)
    XCTAssertTrue(notice.waitForNonExistence(timeout: 10))
    XCTAssertEqual(page.label, "1,2 km")
    tap("lab.menu")
    XCTAssertTrue(page.wait(for: \.label, toEqual: "Navigation", timeout: 6))
    XCTAssertFalse(app.buttons["Trennen"].exists)
  }
}
