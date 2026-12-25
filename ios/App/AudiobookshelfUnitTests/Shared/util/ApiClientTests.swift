//
//  ApiClientTests.swift
//  AudiobookshelfUnitTests
//

import XCTest
@testable import Audiobookshelf

final class ApiClientTests: XCTestCase {

    private func makeSession(id: String, updatedAt: Double?) -> PlaybackSession {
        let session = PlaybackSession()
        session.id = id
        session.updatedAt = updatedAt
        return session
    }

    func testSortSessionsForLocalSyncIsMostRecentlyUpdatedFirst() {
        let sessions = [
            makeSession(id: "old", updatedAt: 1_000),
            makeSession(id: "never-updated", updatedAt: nil),
            makeSession(id: "newest", updatedAt: 3_000),
            makeSession(id: "middle", updatedAt: 2_000)
        ]

        let sorted = ApiClient.sortSessionsForLocalSync(sessions)

        XCTAssertEqual(sorted.map { $0.id }, ["newest", "middle", "old", "never-updated"])
    }

    func testSortSessionsForLocalSyncWithNoSessions() {
        XCTAssertTrue(ApiClient.sortSessionsForLocalSync([]).isEmpty)
    }

}
