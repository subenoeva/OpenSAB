import XCTest

@MainActor final class ClusterSmokeTests: XCTestCase {
  func testStandLayoutEditing() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    func tap(_ id: String) {
      let button = app.buttons[id].firstMatch
      XCTAssertTrue(button.waitForExistence(timeout: 8), id)
      button.tap()
    }
    func toggle(_ id: String) {
      let entry = app.switches["cluster.layout." + id].firstMatch
      XCTAssertTrue(entry.waitForExistence(timeout: 5))
      entry.coordinate(withNormalizedOffset: CGVector(dx: 0.79, dy: 0.5)).tap()
    }
    let line = app.staticTexts["cluster.text"]
    tap("cluster.offline")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Navigation", timeout: 6))
    tap("cluster.edit")
    toggle("navigation")
    toggle("weather")
    XCTAssertFalse(app.switches["cluster.layout.music"].firstMatch.isEnabled)
    tap("cluster.layout.save")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Musik", timeout: 6))
    XCTAssertFalse(app.buttons["cluster.NEXT"].exists)
    tap("cluster.SELECT")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Beispieltitel", timeout: 6))
    tap("cluster.edit")
    tap("cluster.layout.reset")
    tap("cluster.layout.cancel")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Beispieltitel", timeout: 6))
    tap("cluster.edit")
    tap("cluster.layout.reset")
    tap("cluster.layout.save")
    XCTAssertTrue(line.wait(for: \.label, toEqual: "Navigation", timeout: 6))
    XCTAssertTrue(app.buttons["cluster.NEXT"].exists)
  }

  func testOfflineStandMenu() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments.append("-isolatedCockpit")
    app.launch()
    XCTAssertTrue(app.buttons["hub.connect"].waitForExistence(timeout: 10))
    app.buttons["hub.connect"].tap()
    let open = app.buttons["cluster.offline"]
    XCTAssertTrue(open.waitForExistence(timeout: 10))
    open.tap()
    let line = app.staticTexts["cluster.text"]
    func check(_ text: String) {
      XCTAssertTrue(line.wait(for: \.label, toEqual: text, timeout: 6))
    }
    check("Navigation")
    app.buttons["cluster.SELECT"].tap()
    check("In 300 m rechts")
    app.buttons["cluster.NEXT"].tap()
    check("Sonnig 18 C")
    app.buttons["Zum Honda-Menü"].tap()
    XCTAssertTrue(app.buttons["RoadSync öffnen"].waitForExistence(timeout: 4))
    XCTAssertFalse(line.exists)
    app.buttons["RoadSync öffnen"].tap()
    check("Sonnig 18 C")
    app.buttons["cluster.BACK"].tap()
    check("Wetter")
    app.buttons["cluster.PREVIOUS"].tap()
    check("Navigation")
    XCTAssertFalse(app.buttons["Trennen"].exists)
  }
}
