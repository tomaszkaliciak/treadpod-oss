import Foundation

/// Minimal protobuf reader for the COROS messages: varint and length-delimited fields only.
struct ProtoMessage: Equatable, Sendable {
    enum Value: Equatable, Sendable {
        case varint(UInt64)
        case bytes(Data)
    }

    struct Field: Equatable, Sendable {
        let number: Int
        let value: Value
    }

    let fields: [Field]

    /// Parses `data`, or returns nil if it isn't well-formed protobuf of the supported wire types.
    init?(_ data: Data) {
        var fields: [Field] = []
        var reader = ByteReader(bytes: [UInt8](data))
        while !reader.isAtEnd {
            guard let key = reader.varint() else { return nil }
            let number = Int(key >> 3)
            switch key & 0x7 {
            case 0:
                guard let value = reader.varint() else { return nil }
                fields.append(Field(number: number, value: .varint(value)))
            case 2:
                guard let length = reader.varint(), let bytes = reader.take(Int(length)) else { return nil }
                fields.append(Field(number: number, value: .bytes(Data(bytes))))
            default:
                return nil
            }
        }
        self.fields = fields
    }

    func varint(_ number: Int) -> UInt64? {
        for field in fields where field.number == number {
            if case .varint(let value) = field.value { return value }
        }
        return nil
    }

    /// Zigzag-decoded signed value (protobuf `sint`).
    func signed(_ number: Int) -> Int64? {
        varint(number).map { Int64(bitPattern: ($0 >> 1) ^ (0 &- ($0 & 1))) }
    }

    func message(_ number: Int) -> ProtoMessage? {
        messages(number).first
    }

    func messages(_ number: Int) -> [ProtoMessage] {
        fields.compactMap { field in
            guard field.number == number, case .bytes(let data) = field.value else { return nil }
            return ProtoMessage(data)
        }
    }
}

private struct ByteReader {
    let bytes: [UInt8]
    var index = 0

    var isAtEnd: Bool { index >= bytes.count }

    mutating func varint() -> UInt64? {
        var value: UInt64 = 0
        var shift: UInt64 = 0
        while index < bytes.count, shift < 64 {
            let byte = bytes[index]
            index += 1
            value |= UInt64(byte & 0x7F) << shift
            if byte < 0x80 { return value }
            shift += 7
        }
        return nil
    }

    mutating func take(_ count: Int) -> ArraySlice<UInt8>? {
        guard count >= 0, index + count <= bytes.count else { return nil }
        defer { index += count }
        return bytes[index..<index + count]
    }
}
