import Foundation
#if canImport(SQLite3)
import SQLite3
#else
import CSQLite
#endif

/// How an open of the library database failed: a file SQLite cannot read (set aside, a fresh one
/// opened), a file a newer Octo saved (left as it is), or anything that may pass (tried again).
public enum CatalogOpenClass: Sendable, Equatable {
    case unreadable, unavailable, newer
}

/// How an open answered, as the launch log writes it.
public enum CatalogOpenResult: String, Sendable {
    case ok, unreadable, empty, newer, unavailable
}

/// The library database cannot be opened now (a missing or read-only folder, a read-only file, a
/// full disk, the disk itself): it is tried again. `code` is SQLite's primary code.
public struct CatalogUnavailable: Error, Sendable, Equatable {
    public let code: Int32

    public init(code: Int32) { self.code = code }
}

/// Which failures of an open are which, and how long to wait before the next try.
public enum CatalogOpenPolicy {
    /// The code a failure outside SQLite (a file that would not move) stands as.
    static let fileError: Int32 = SQLITE_IOERR

    /// The class of SQLite's code, read on its primary part: only "not a database" and "damaged"
    /// mean the file itself cannot be read.
    public static func classify(code: Int32) -> CatalogOpenClass {
        switch code & 0xFF {
        case SQLITE_NOTADB, SQLITE_CORRUPT: .unreadable
        default: .unavailable
        }
    }

    public static func classify(_ error: any Error) -> CatalogOpenClass {
        switch error {
        case is NewerCatalogFile: .newer
        case let error as SQLiteError: classify(code: error.code)
        default: .unavailable
        }
    }

    /// The primary code an open's failure carries: SQLite's own, an unavailable answer's, or the
    /// file error for anything else.
    public static func code(of error: any Error) -> Int32 {
        switch error {
        case let error as SQLiteError: error.code & 0xFF
        case let error as CatalogUnavailable: error.code
        default: fileError
        }
    }

    /// Seconds to wait after this many failures in a row: 1, 2, 4, 8 and 16, then every 30.
    public static func wait(afterFailures failures: Int) -> Double {
        failures >= 6 ? 30 : Double(1 << max(0, failures - 1))
    }
}
