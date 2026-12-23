import XCTest

@MainActor final class HondaServiceOverviewUITests: XCTestCase {
  func testOfflineServiceExample() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    XCTAssertTrue(app.navigationBars.firstMatch.waitForExistence(timeout: 10))
    let open = app.buttons["services.example"]
    for _ in 0..<4 {
      if open.exists && open.isHittable { break }
      app.swipeUp()
    }
    XCTAssertTrue(open.isHittable)
    open.tap()
    XCTAssertTrue(
      app.descendants(matching: .any)["services.example.notice"].firstMatch.waitForExistence(
        timeout: 5))
    XCTAssertTrue(app.staticTexts["DE01"].waitForExistence(timeout: 3))
    XCTAssertFalse(app.buttons["services.check"].exists)
    XCTAssertFalse(app.buttons["Trennen"].exists)
  }
}
