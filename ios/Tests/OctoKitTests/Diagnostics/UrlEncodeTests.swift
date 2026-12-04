import Foundation
import Testing
@testable import OctoKit

@Suite struct UrlEncodeTests {
    @Test func percentEncodesUtf8Bytes() {
        #expect(UrlEncode.component("Az09-._~") == "Az09-._~")
        #expect(UrlEncode.component("a b&c/d") == "a%20b%26c%2Fd")
        #expect(UrlEncode.component("\u{00E9}") == "%C3%A9")
        #expect(UrlEncode.component("\u{1F600}") == "%F0%9F%98%80")
        #expect(UrlEncode.component("\n") == "%0A")
    }
}
