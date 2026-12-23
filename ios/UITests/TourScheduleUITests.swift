import XCTest

#if targetEnvironment(simulator)
  @MainActor final class TourScheduleUITests: XCTestCase {
    func testDraftAndApproach() {
      continueAfterFailure = false
      let app = XCUIApplication()
      app.launchArguments += ["-isolatedCockpit"]
      app.launch()
      XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
      app.buttons["hub.connect"].tap()
      XCTAssertTrue(app.navigationBars.firstMatch.waitForExistence(timeout: 10))
      func tap(_ key: String, up: Bool = false) {
        let button = app.buttons[key].firstMatch
        for _ in 0..<4 {
          if button.waitForExistence(timeout: 1) && button.isHittable { break }
          if up { app.swipeDown() } else { app.swipeUp() }
        }
        XCTAssertTrue(button.isHittable, key)
        button.tap()
      }
      tap("rides.open")
      tap("rides.demo")
      tap("rides.prepare")
      tap("prepare.add")
      tap("break.done")
      tap("prepare.go", up: true)
      tap("guidance.demo")
      tap("guidance.jump.0")
      tap("guidance.advance")
      tap("guidance.focus")
      let close = app.descendants(matching: .any)["tour.approaching"].firstMatch
      XCTAssertTrue(close.waitForExistence(timeout: 5))
      XCTAssertTrue(app.staticTexts["tour.arrival"].firstMatch.waitForExistence(timeout: 4))
      let shot = XCTAttachment(screenshot: app.screenshot())
      shot.name = "HaltUnterwegs16"
      shot.lifetime = .keepAlways
      add(shot)
      tap("guidance.focus")
      tap("guidance.detour")
      XCTAssertTrue(app.buttons["guidance.return"].waitForExistence(timeout: 4))
      XCTAssertTrue(close.waitForNonExistence(timeout: 4))
    }
  }
#endif
