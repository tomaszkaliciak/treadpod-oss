import Foundation

/// Saves runs on the phone.
@MainActor
protocol RunStore: AnyObject {
    /// Saves or replaces a run. Called during the run as a backup and once more when it ends.
    func save(_ run: RunRecord) throws
    /// All saved runs, newest first.
    func loadAll() throws -> [RunRecord]
    func delete(_ run: RunRecord) throws
}

/// Saves each run as JSON in Documents/Runs, which shows up in the Files app.
@MainActor
final class FileRunStore: RunStore {
    let directory: URL
    private let encoder: JSONEncoder = {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return encoder
    }()
    private let decoder: JSONDecoder = {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return decoder
    }()
    private let fileNameFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd-HHmmss"
        return formatter
    }()

    init(directory: URL = URL.documentsDirectory.appending(path: "Runs")) {
        self.directory = directory
    }

    func save(_ run: RunRecord) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try encoder.encode(run).write(to: file(for: run), options: .atomic)
    }

    func loadAll() throws -> [RunRecord] {
        guard FileManager.default.fileExists(atPath: directory.path()) else { return [] }
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        // A file that can't be read (edited by hand, or from a newer version) is skipped, not fatal.
        let runs = files
            .filter { $0.pathExtension == "json" }
            .compactMap { try? decoder.decode(RunRecord.self, from: Data(contentsOf: $0)) }
        return runs.sorted { $0.startedAt > $1.startedAt }
    }

    func delete(_ run: RunRecord) throws {
        let url = file(for: run)
        if FileManager.default.fileExists(atPath: url.path()) {
            try FileManager.default.removeItem(at: url)
        }
    }

    private func file(for run: RunRecord) -> URL {
        directory.appending(path: "\(fileNameFormatter.string(from: run.startedAt))-\(run.id.uuidString.prefix(8)).json")
    }
}

/// Keeps runs in memory, for previews and tests.
@MainActor
final class InMemoryRunStore: RunStore {
    private(set) var saved: [RunRecord] = []

    init(runs: [RunRecord] = []) {
        saved = runs
    }

    func save(_ run: RunRecord) throws {
        saved.removeAll { $0.id == run.id }
        saved.append(run)
    }

    func loadAll() throws -> [RunRecord] {
        saved.sorted { $0.startedAt > $1.startedAt }
    }

    func delete(_ run: RunRecord) throws {
        saved.removeAll { $0.id == run.id }
    }
}
