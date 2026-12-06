import Foundation
#if canImport(SQLite3)
import SQLite3
#else
import CSQLite
#endif
#if canImport(os)
import os
#endif

/// One value going into or coming out of the database.
public enum SQLValue: Sendable, Equatable {
    case null
    case int(Int64)
    case real(Double)
    case text(String)
    case blob(Data)
}

/// Anything that can be bound to a `?` in a statement.
public protocol SQLBindable {
    var sqlValue: SQLValue { get }
}

extension String: SQLBindable { public var sqlValue: SQLValue { .text(self) } }
extension Int: SQLBindable { public var sqlValue: SQLValue { .int(Int64(self)) } }
extension Int64: SQLBindable { public var sqlValue: SQLValue { .int(self) } }
extension Int32: SQLBindable { public var sqlValue: SQLValue { .int(Int64(self)) } }
extension Double: SQLBindable { public var sqlValue: SQLValue { .real(self) } }
extension Float: SQLBindable { public var sqlValue: SQLValue { .real(Double(self)) } }
extension Bool: SQLBindable { public var sqlValue: SQLValue { .int(self ? 1 : 0) } }
extension Data: SQLBindable { public var sqlValue: SQLValue { .blob(self) } }
extension SQLValue: SQLBindable { public var sqlValue: SQLValue { self } }

extension Optional: SQLBindable where Wrapped: SQLBindable {
    public var sqlValue: SQLValue {
        switch self {
        case .some(let value): value.sqlValue
        case .none: .null
        }
    }
}

public struct SQLiteError: Error, CustomStringConvertible, Equatable {
    public var code: Int32
    public var message: String

    public var description: String { "SQLite error \(code): \(message)" }
}

/// SQLite's own word for "copy the bytes now".
private let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

#if canImport(os)
private let catalogLog = Logger(subsystem: "app.winters.octo", category: "catalog")
#endif

/// The statement count and missed columns of the catalog in use, for the memory line. The catalog's
/// database tells them as they change; anything may read them, without waiting on the catalog.
public enum CatalogReadouts {
    static let shared = CatalogReadoutBox()

    /// The counts of the catalog opened last, or nil before one is open.
    public static func current() -> (statements: Int, missedColumns: Int)? { shared.read() }
}

/// Counts handed across threads: written by the database's owner, read by the memory line.
final class CatalogReadoutBox: @unchecked Sendable {
    private let lock = NSLock()
    private var counts: (statements: Int, missedColumns: Int)?

    func set(statements: Int, missedColumns: Int) {
        lock.lock()
        counts = (statements, missedColumns)
        lock.unlock()
    }

    func read() -> (statements: Int, missedColumns: Int)? {
        lock.lock()
        defer { lock.unlock() }
        return counts
    }
}

/// One open database. Not safe to share between threads: the catalog's actor owns it.
public final class SQLiteDatabase {
    /// Statements kept for reuse: the ones used last, up to this many.
    static let keptStatements = 128
    /// A statement binding more values than this is used once and let go: the long id lookups,
    /// each length its own text, are seldom asked twice alike.
    static let singleUseValues = 100

    private var handle: OpaquePointer?
    private var statements: [String: Statement] = [:]
    /// Goes up by one each time a statement is taken, so the one used longest ago can be found.
    private var useClock = 0
    private var depth = 0
    /// Columns a read asked for that its query does not answer, as "<column> in: <query>".
    private(set) var missedColumns: Set<String> = []
    /// Where the statement count and missed columns are told, for the catalog in use.
    var readout: CatalogReadoutBox?

    /// Opens (or makes) the database at `path`; ":memory:" keeps it in memory.
    public init(path: String) throws {
        var db: OpaquePointer?
        let flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_NOMUTEX
        let status = sqlite3_open_v2(path, &db, flags, nil)
        guard status == SQLITE_OK, let db else {
            let message = db.map { String(cString: sqlite3_errmsg($0)) } ?? "could not open"
            sqlite3_close(db)
            throw SQLiteError(code: status, message: message)
        }
        handle = db
        sqlite3_busy_timeout(db, 5_000)
        do {
            try execute("PRAGMA foreign_keys = ON")
            if path != ":memory:" { try execute("PRAGMA journal_mode = WAL") }
        } catch {
            // A file that fails here is let go at once, so it can be moved aside.
            close()
            throw error
        }
    }

    deinit { close() }

    /// Lets go of the file now: every kept statement, then the connection.
    func close() {
        for statement in statements.values { sqlite3_finalize(statement.pointer) }
        statements = [:]
        sqlite3_close(handle)
        handle = nil
    }

    /// Runs one or more statements with nothing bound and nothing read back.
    public func execute(_ sql: String) throws {
        var error: UnsafeMutablePointer<CChar>?
        let status = sqlite3_exec(handle, sql, nil, nil, &error)
        if status != SQLITE_OK {
            let message = error.map { String(cString: $0) } ?? lastMessage
            sqlite3_free(error)
            throw SQLiteError(code: status, message: message)
        }
    }

    /// Runs one statement with its `?` marks bound in order.
    public func run(_ sql: String, _ args: [any SQLBindable] = []) throws {
        let statement = try take(sql)
        defer { release(statement) }
        try statement.bind(args)
        try statement.stepToEnd(self)
    }

    /// Runs one statement once for each set of values, as in a batch insert.
    public func runEach(_ sql: String, _ rows: [[any SQLBindable]]) throws {
        guard !rows.isEmpty else { return }
        let statement = try take(sql)
        defer { release(statement) }
        for args in rows {
            defer { statement.reset() }
            try statement.bind(args)
            try statement.stepToEnd(self)
        }
    }

    /// Runs one statement once for each element without materializing every bound row in memory.
    public func runEach<S: Sequence>(_ sql: String, _ items: S, bind: (S.Element) -> [any SQLBindable]) throws {
        var statement: Statement?
        defer {
            if let statement { release(statement) }
        }
        for item in items {
            let stmt: Statement
            if let existing = statement {
                stmt = existing
            } else {
                stmt = try take(sql)
                statement = stmt
            }
            defer { stmt.reset() }
            try stmt.bind(bind(item))
            try stmt.stepToEnd(self)
        }
    }

    /// Reads every row a query answers.
    public func query<T>(_ sql: String, _ args: [any SQLBindable] = [], _ read: (SQLRow) throws -> T) throws -> [T] {
        let statement = try take(sql)
        defer { release(statement) }
        try statement.bind(args)
        var rows: [T] = []
        while true {
            let status = sqlite3_step(statement.pointer)
            if status == SQLITE_DONE { break }
            guard status == SQLITE_ROW else { throw SQLiteError(code: status, message: lastMessage) }
            rows.append(try read(SQLRow(statement: statement)))
        }
        return rows
    }

    /// The first row a query answers, or nil.
    public func first<T>(_ sql: String, _ args: [any SQLBindable] = [], _ read: (SQLRow) throws -> T) throws -> T? {
        try query(sql, args, read).first
    }

    /// One whole number a query answers, such as a count; 0 when it answers nothing.
    public func scalar(_ sql: String, _ args: [any SQLBindable] = []) throws -> Int64 {
        try first(sql, args) { $0.int64(at: 0) } ?? 0
    }

    /// Strings from a query's first column.
    public func strings(_ sql: String, _ args: [any SQLBindable] = []) throws -> [String] {
        try query(sql, args) { $0.string(at: 0) }
    }

    /// Runs `body` inside one transaction: everything it writes lands at once, or nothing does.
    /// Nested calls join the outer transaction.
    public func transaction<T>(_ body: () throws -> T) throws -> T {
        if depth > 0 {
            depth += 1
            defer { depth -= 1 }
            return try body()
        }
        try execute("BEGIN IMMEDIATE")
        depth = 1
        do {
            let value = try body()
            depth = 0
            try execute("COMMIT")
            return value
        } catch {
            depth = 0
            try? execute("ROLLBACK")
            throw error
        }
    }

    /// Rows the last write changed.
    public var changes: Int { Int(sqlite3_changes(handle)) }

    /// The row id the last insert made.
    public var lastInsertRowId: Int64 { sqlite3_last_insert_rowid(handle) }

    /// The schema version kept in the file.
    public var userVersion: Int {
        get { Int((try? scalar("PRAGMA user_version")) ?? 0) }
        set { try? execute("PRAGMA user_version = \(newValue)") }
    }

    /// Statements kept now.
    var cachedStatementCount: Int { statements.count }

    /// The statement kept for `sql`, for tests that follow one through the cache.
    func keptStatement(_ sql: String) -> AnyObject? { statements[sql] }

    /// Notes a column a read asked for that its query does not answer: once per column and query.
    func missed(_ column: String, in sql: String) {
        guard missedColumns.insert("\(column) in: \(sql)").inserted else { return }
        #if canImport(os)
        catalogLog.fault("No column \(column, privacy: .public) in a catalog query")
        #endif
        tellReadout()
    }

    /// Hands the counts to the readout, when this database has one.
    func tellReadout() { readout?.set(statements: statements.count, missedColumns: missedColumns.count) }

    /// The `user_version` of the file at `path`, read on a connection opened read-only that sets
    /// nothing: it writes no page and makes no `-wal`; SQLite may make or rewrite the `-shm` index.
    static func readOnlyUserVersion(path: String) throws -> Int {
        var db: OpaquePointer?
        let status = sqlite3_open_v2(path, &db, SQLITE_OPEN_READONLY | SQLITE_OPEN_NOMUTEX, nil)
        defer { sqlite3_close(db) }
        guard status == SQLITE_OK, let db else {
            throw SQLiteError(code: status, message: db.map { String(cString: sqlite3_errmsg($0)) } ?? "could not open")
        }
        sqlite3_busy_timeout(db, 5_000)
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        let prepared = sqlite3_prepare_v2(db, "PRAGMA user_version", -1, &statement, nil)
        guard prepared == SQLITE_OK, let statement else {
            throw SQLiteError(code: prepared, message: String(cString: sqlite3_errmsg(db)))
        }
        let stepped = sqlite3_step(statement)
        guard stepped == SQLITE_ROW else { throw SQLiteError(code: stepped, message: String(cString: sqlite3_errmsg(db))) }
        return Int(sqlite3_column_int64(statement, 0))
    }

    fileprivate var lastMessage: String { String(cString: sqlite3_errmsg(handle)) }

    /// A statement for `sql`, marked in use until `release`. A kept one is reused when free; one
    /// already running is never handed out again, so a read that runs its own query once more gets
    /// a statement of its own.
    private func take(_ sql: String) throws -> Statement {
        useClock += 1
        if let kept = statements[sql], kept.inUse == 0 {
            kept.inUse = 1
            kept.lastUse = useClock
            return kept
        }
        var pointer: OpaquePointer?
        let status = sqlite3_prepare_v2(handle, sql, -1, &pointer, nil)
        guard status == SQLITE_OK, let pointer else { throw SQLiteError(code: status, message: lastMessage + " in: " + sql) }
        let keep = statements[sql] == nil && sqlite3_bind_parameter_count(pointer) <= Self.singleUseValues
        let statement = Statement(pointer, sql: sql, database: self, kept: keep)
        statement.inUse = 1
        statement.lastUse = useClock
        if keep {
            statements[sql] = statement
            trim()
            tellReadout()
        }
        return statement
    }

    /// A call is done with `statement`: a kept one is reset for the next, any other let go.
    private func release(_ statement: Statement) {
        statement.inUse -= 1
        guard statement.kept else {
            sqlite3_finalize(statement.pointer)
            return
        }
        statement.reset()
        if statements.count > Self.keptStatements {
            trim()
            tellReadout()
        }
    }

    /// Lets go of the statements used longest ago until no more than `keptStatements` are kept.
    /// One in use stays, so while every kept statement runs the cache grows past the limit, and
    /// it shrinks back as they end.
    private func trim() {
        while statements.count > Self.keptStatements {
            var oldest: (sql: String, lastUse: Int)?
            for (sql, statement) in statements where statement.inUse == 0 && statement.lastUse < (oldest?.lastUse ?? .max) {
                oldest = (sql, statement.lastUse)
            }
            guard let oldest, let statement = statements.removeValue(forKey: oldest.sql) else { return }
            sqlite3_finalize(statement.pointer)
        }
    }
}

/// A prepared statement, kept for reuse unless it binds more values than the cache keeps.
final class Statement {
    let pointer: OpaquePointer
    let sql: String
    let kept: Bool
    unowned let database: SQLiteDatabase
    /// Calls running it now. One in use is never let go.
    var inUse = 0
    /// When it was last taken, for letting go of the one used longest ago.
    var lastUse = 0
    private var columns: [String: Int32]?

    init(_ pointer: OpaquePointer, sql: String, database: SQLiteDatabase, kept: Bool) {
        self.pointer = pointer
        self.sql = sql
        self.database = database
        self.kept = kept
    }

    func reset() {
        sqlite3_reset(pointer)
        sqlite3_clear_bindings(pointer)
    }

    func bind(_ args: [any SQLBindable]) throws {
        for (offset, arg) in args.enumerated() {
            let index = Int32(offset + 1)
            let status: Int32 = switch arg.sqlValue {
            case .null: sqlite3_bind_null(pointer, index)
            case .int(let value): sqlite3_bind_int64(pointer, index, value)
            case .real(let value): sqlite3_bind_double(pointer, index, value)
            case .text(let value): sqlite3_bind_text(pointer, index, value, -1, transient)
            case .blob(let value): value.withUnsafeBytes { bytes in
                sqlite3_bind_blob(pointer, index, bytes.baseAddress, Int32(bytes.count), transient)
            }
            }
            guard status == SQLITE_OK else { throw SQLiteError(code: status, message: "could not bind value \(index)") }
        }
    }

    func stepToEnd(_ db: SQLiteDatabase) throws {
        while true {
            let status = sqlite3_step(pointer)
            if status == SQLITE_DONE { return }
            if status != SQLITE_ROW { throw SQLiteError(code: status, message: db.lastMessage) }
        }
    }

    func column(_ name: String) -> Int32? {
        if columns == nil {
            var found: [String: Int32] = [:]
            for index in 0..<sqlite3_column_count(pointer) {
                let name = String(cString: sqlite3_column_name(pointer, index))
                // The first column of a name wins, as in `t.*` followed by extras.
                if found[name] == nil { found[name] = index }
            }
            columns = found
        }
        return columns?[name]
    }
}

/// One row of an answer, read by column name or place. A name the query does not answer is noted
/// on the database and reads as empty (0, "", false, nil), never stopping the app.
public struct SQLRow {
    let statement: Statement

    private var pointer: OpaquePointer { statement.pointer }

    private func index(_ name: String) -> Int32? {
        if let index = statement.column(name) { return index }
        statement.database.missed(name, in: statement.sql)
        return nil
    }

    public func has(_ name: String) -> Bool { statement.column(name) != nil }

    public func isNull(at index: Int32) -> Bool { sqlite3_column_type(pointer, index) == SQLITE_NULL }
    public func isNull(_ name: String) -> Bool { index(name).map { isNull(at: $0) } ?? true }

    public func string(at index: Int32) -> String {
        guard let text = sqlite3_column_text(pointer, index) else { return "" }
        return String(cString: text)
    }

    public func int64(at index: Int32) -> Int64 { sqlite3_column_int64(pointer, index) }

    public func string(_ name: String) -> String { index(name).map { string(at: $0) } ?? "" }
    public func optionalString(_ name: String) -> String? { isNull(name) ? nil : string(name) }
    public func int(_ name: String) -> Int { Int(int64(name)) }
    public func optionalInt(_ name: String) -> Int? { isNull(name) ? nil : int(name) }
    public func int64(_ name: String) -> Int64 { index(name).map { int64(at: $0) } ?? 0 }
    public func optionalInt64(_ name: String) -> Int64? { isNull(name) ? nil : int64(name) }
    public func double(_ name: String) -> Double { index(name).map { sqlite3_column_double(pointer, $0) } ?? 0 }
    public func optionalFloat(_ name: String) -> Float? { isNull(name) ? nil : Float(double(name)) }
    public func float(_ name: String) -> Float { Float(double(name)) }
    public func bool(_ name: String) -> Bool { int64(name) != 0 }
    public func optionalBool(_ name: String) -> Bool? { isNull(name) ? nil : bool(name) }
}
