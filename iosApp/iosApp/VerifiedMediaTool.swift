import Foundation
import CryptoKit

struct VerifiedMediaTool {
    struct Proof: Codable {
        let tag: String
        let sha256: String
    }
    private struct Activation: Codable {
        let proof: Proof
        let previousDigest: String?
        let previousVersion: String?
    }

    let root: URL
    private let fm = FileManager.default
    var live: URL { root.appendingPathComponent("yt-dlp") }
    var previous: URL { root.appendingPathComponent("yt-dlp.previous") }
    var versionFile: URL { root.appendingPathComponent("yt-dlp.version") }
    private var pending: URL { root.appendingPathComponent("yt-dlp.pending", isDirectory: true) }
    private var marker: URL { root.appendingPathComponent("yt-dlp.activation.json") }
    private var payload: URL { pending.appendingPathComponent("tool") }
    private var proofFile: URL { pending.appendingPathComponent("proof.json") }

    static func validTag(_ tag: String) -> Bool {
        tag.range(of: "^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$", options: .regularExpression) != nil &&
        tag.lowercased() != "latest" && !tag.contains("..")
    }
    static func validDigest(_ value: String) -> Bool {
        value.range(of: "^[A-Fa-f0-9]{64}$", options: .regularExpression) != nil
    }
    static func publishedDigest(_ manifest: String, asset: String) -> String? {
        guard validTag(asset), manifest.utf8.count <= 1_048_576 else { return nil }
        let entries = manifest.split(whereSeparator: \.isNewline).compactMap { line -> String? in
            let fields = line.split(maxSplits: 1, whereSeparator: \.isWhitespace)
            guard fields.count == 2, validDigest(String(fields[0])) else { return nil }
            var name = fields[1].trimmingCharacters(in: .whitespaces)
            if name.hasPrefix("*") { name.removeFirst() }
            return name == asset ? fields[0].lowercased() : nil
        }
        return entries.count == 1 ? entries.first : nil
    }
    static func hash(_ file: URL, maxBytes: Int = 64 * 1024 * 1024) throws -> String {
        let info = try file.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard info.isRegularFile == true, info.isSymbolicLink != true,
              let size = info.fileSize, size > 0, size <= maxBytes else { throw error("Invalid media tool file") }
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        var digest = SHA256()
        var total = 0
        while let bytes = try handle.read(upToCount: 65_536), !bytes.isEmpty {
            total += bytes.count
            guard total <= maxBytes else { throw error("Media tool exceeds size limit") }
            digest.update(data: bytes)
        }
        guard total == size else { throw error("Media tool size changed") }
        return digest.finalize().map { String(format: "%02x", $0) }.joined()
    }
    static func error(_ text: String) -> NSError {
        NSError(domain: "FetchJet.MediaTool", code: 1, userInfo: [NSLocalizedDescriptionKey: text])
    }
    private func exists(_ file: URL) -> Bool { fm.fileExists(atPath: file.path) }
    private func verified(_ file: URL, _ proof: Proof) throws {
        guard Self.validTag(proof.tag), Self.validDigest(proof.sha256),
              try Self.hash(file) == proof.sha256.lowercased() else { throw Self.error("Media tool SHA-256 verification failed") }
    }
    private func readProof() throws -> Proof {
        let proof = try JSONDecoder().decode(Proof.self, from: Data(contentsOf: proofFile))
        try verified(payload, proof)
        return proof
    }
    func stagedVersion() throws -> String? {
        guard exists(pending) else { return nil }
        return try readProof().tag
    }
    func stage(candidate: URL, proof: Proof) throws {
        try verified(candidate, proof)
        if exists(pending) {
            _ = try readProof()
            return
        }
        let dir = root.appendingPathComponent("pending-\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: dir, withIntermediateDirectories: false)
        defer { try? fm.removeItem(at: dir) }
        let file = dir.appendingPathComponent("tool")
        try fm.copyItem(at: candidate, to: file)
        try verified(file, proof)
        try JSONEncoder().encode(proof).write(to: dir.appendingPathComponent("proof.json"), options: .atomic)
        try fm.moveItem(at: dir, to: pending)
    }
    private func readActivation() throws -> Activation? {
        guard exists(marker) else { return nil }
        return try JSONDecoder().decode(Activation.self, from: Data(contentsOf: marker))
    }
    func rollbackBoot() throws {
        guard let activation = try readActivation(), let previousDigest = activation.previousDigest else { return }
        let currentDigest = exists(live) ? try Self.hash(live) : nil
        if currentDigest != previousDigest {
            guard exists(previous), try Self.hash(previous) == previousDigest else { throw Self.error("Previous media tool could not be verified") }
            if exists(live) {
                try verified(live, activation.proof)
                let failed = root.appendingPathComponent("yt-dlp.failed-\(UUID().uuidString)")
                try fm.moveItem(at: live, to: failed)
                do { try fm.moveItem(at: previous, to: live) }
                catch { try? fm.moveItem(at: failed, to: live); throw error }
                try? fm.removeItem(at: failed)
            } else {
                try fm.moveItem(at: previous, to: live)
            }
        }
        if let value = activation.previousVersion { try value.write(to: versionFile, atomically: true, encoding: .utf8) }
        else if exists(versionFile) { try fm.removeItem(at: versionFile) }
        try fm.removeItem(at: marker)
    }
    func activateForBoot() throws -> String? {
        if let interrupted = try readActivation() {
            if interrupted.previousDigest != nil {
                try rollbackBoot()
            } else if exists(live) {
                try verified(live, interrupted.proof)
                return interrupted.proof.tag
            }
        }
        guard exists(pending) else { return nil }
        let proof: Proof
        do { proof = try readProof() }
        catch {
            guard exists(live) else { throw error }
            let rejected = root.appendingPathComponent("yt-dlp.rejected-\(UUID().uuidString)", isDirectory: true)
            try fm.moveItem(at: pending, to: rejected)
            return nil
        }
        let oldDigest = exists(live) ? try Self.hash(live) : nil
        let oldVersion = try? String(contentsOf: versionFile, encoding: .utf8)
        if exists(previous) {
            guard oldDigest != nil, oldVersion != nil else { throw Self.error("Previous media tool retained; current version not confirmed") }
            try fm.removeItem(at: previous)
        }
        try JSONEncoder().encode(Activation(proof: proof, previousDigest: oldDigest, previousVersion: oldVersion))
            .write(to: marker, options: .atomic)
        do {
            if exists(live) { try fm.moveItem(at: live, to: previous) }
            if exists(versionFile) { try fm.removeItem(at: versionFile) }
            try fm.moveItem(at: payload, to: live)
            try verified(live, proof)
            try fm.removeItem(at: pending)
            return proof.tag
        } catch {
            try? rollbackBoot()
            throw error
        }
    }
    func confirmBoot(version: String) throws {
        if let activation = try readActivation() {
            guard version == activation.proof.tag.replacingOccurrences(of: "^v", with: "", options: .regularExpression) else {
                try rollbackBoot()
                throw Self.error("Media tool version did not match the verified release")
            }
            try verified(live, activation.proof)
            try version.write(to: versionFile, atomically: true, encoding: .utf8)
            try fm.removeItem(at: marker)
        } else {
            try version.write(to: versionFile, atomically: true, encoding: .utf8)
        }
    }
}
