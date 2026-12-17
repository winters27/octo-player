import Foundation

/// One step of a service mark's outline, in the mark's own 48 x 48 box.
public enum MarkCommand: Sendable, Equatable {
    case move(x: Double, y: Double)
    case line(x: Double, y: Double)
    case curve(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double)
    case close
}

/// A mark's outline from the shared fixture's form: absolute M, L, C and Z, each followed by its
/// numbers, separated by spaces. Nil for anything else, so a changed fixture cannot draw wrong.
public func parseMarkPath(_ d: String) -> [MarkCommand]? {
    let tokens = d.split(whereSeparator: { $0 == " " || $0 == "\n" || $0 == "," })
    var commands: [MarkCommand] = []
    var index = 0
    func numbers(_ count: Int) -> [Double]? {
        guard index + count <= tokens.count else { return nil }
        var values: [Double] = []
        for token in tokens[index..<(index + count)] {
            guard let value = Double(token), value.isFinite else { return nil }
            values.append(value)
        }
        index += count
        return values
    }
    while index < tokens.count {
        let letter = tokens[index]
        index += 1
        switch letter {
        case "M":
            guard let v = numbers(2) else { return nil }
            commands.append(.move(x: v[0], y: v[1]))
        case "L":
            guard let v = numbers(2) else { return nil }
            commands.append(.line(x: v[0], y: v[1]))
        case "C":
            guard let v = numbers(6) else { return nil }
            commands.append(.curve(x1: v[0], y1: v[1], x2: v[2], y2: v[3], x: v[4], y: v[5]))
        case "Z":
            commands.append(.close)
        default:
            return nil
        }
    }
    return commands.isEmpty ? nil : commands
}
