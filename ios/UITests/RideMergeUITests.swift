#if DEBUG && targetEnvironment(simulator)
  import XCTest

  @MainActor final class RideMergeUITests: XCTestCase {
    func testPreviewAndSaveIndependentCopy() {
      continueAfterFailure = false
      let app = XCUIApplication()
      app.launchArguments += ["-isolatedCockpit", "-seedRideMerge"]
      app.launch()
      XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
      app.buttons["hub.connect"].tap()
      XCTAssertTrue(app.navigationBars.firstMatch.waitForExistence(timeout: 10))
      func tap(_ key: String) {
        let button = app.buttons[key].firstMatch
        for _ in 0..<4 {
          if button.waitForExistence(timeout: 1) && button.isHittable { break }
          app.swipeUp()
        }
        XCTAssertTrue(button.isHittable, key)
        button.tap()
      }
      tap("rides.open")
      tap("rides.merge")
      let next = app.buttons["merge.preview"]
      XCTAssertTrue(next.waitForExistence(timeout: 4))
      XCTAssertFalse(next.isEnabled)
      tap("merge.choose.00000000-0000-0000-0000-000000000001")
      XCTAssertFalse(next.isEnabled)
      tap("merge.choose.00000000-0000-0000-0000-000000000002")
      XCTAssertTrue(next.isEnabled)
      tap("merge.preview")
      XCTAssertTrue(app.staticTexts["1. Etappe 1"].waitForExistence(timeout: 4))
      XCTAssertTrue(app.staticTexts["2. Etappe 2"].exists)
      let preview = XCTAttachment(screenshot: app.screenshot())
      preview.name = "KMP-Etappen12"
      preview.lifetime = .keepAlways
      add(preview)
      tap("merge.save")
      let copy = app.buttons.matching(
        NSPredicate(format: "label CONTAINS %@", "Tour aus 2 Fahrten")
      ).firstMatch
      XCTAssertTrue(copy.waitForExistence(timeout: 6))
      for label in ["Etappe 1", "Etappe 2"] {
        XCTAssertTrue(
          app.buttons.matching(NSPredicate(format: "label CONTAINS %@", label)).firstMatch.exists)
      }
      copy.tap()
      XCTAssertTrue(app.buttons["rides.export"].waitForExistence(timeout: 5))
    }
  }
#endif
