import OpenSABKit
import XCTest
@testable import OpenSAB

@MainActor
final class PreviewModelTests: XCTestCase {
    func testSharedSessionFromSwift() async throws {
        let model = PreviewModel()
        model.attach()
        defer { model.detach() }
        XCTAssertEqual(model.state, .stopped)
        for _ in 0..<2 {
            model.session.start()
            try await waitFor(.honda, in: model)
            model.session.grant()
            XCTAssertEqual(model.state, .display)
            model.session.releaseScreen()
            XCTAssertEqual(model.state, .honda)
            model.session.stop()
            model.session.stop()
            try await waitFor(.stopped, in: model)
        }
    }

    func testDetachStopsWithoutDeliveringFurtherCallbacks() async throws {
        let model = PreviewModel()
        model.attach()
        model.session.start()
        try await waitFor(.honda, in: model)
        model.detach()
        // The view snapshot stays frozen until reattachment. A new subscription
        // synchronously replays the owner's state, even during teardown.
        XCTAssertEqual(model.state, .honda)
        model.attach()
        defer { model.detach() }
        try await waitFor(.stopped, in: model)
    }

    func testDelayedPressCannotNavigateANewerDrawing() async throws {
        let model = PreviewModel()
        model.attach()
        defer { model.detach() }
        model.session.start()
        try await waitFor(.honda, in: model)
        model.session.grant()
        let weather = try XCTUnwrap(model.menu)
        model.press(.next, on: weather)
        XCTAssertEqual(model.menu?.entry, .navigation)
        model.press(.select, on: weather)
        XCTAssertEqual(model.menu?.detail, false)
        let navigation = try XCTUnwrap(model.menu)
        model.session.releaseScreen()
        XCTAssertNil(model.menu)
        model.session.grant()
        model.press(.select, on: navigation)
        XCTAssertEqual(model.menu?.detail, false)
        model.press(.select, on: try XCTUnwrap(model.menu))
        XCTAssertEqual(model.menu?.detail, true)
        model.session.stop()
        XCTAssertNil(model.menu)
        try await waitFor(.stopped, in: model)
    }

    private func waitFor(_ state: PreviewState, in model: PreviewModel) async throws {
        for _ in 0..<200 {
            if model.state == state { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertEqual(model.state, state)
    }
}
