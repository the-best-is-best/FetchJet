import Foundation
import Darwin

/// Serialized in-process FFmpeg adapter. The C library owns the tool's stdout capture.
enum EmbeddedFFmpeg {
    private final class Capture {
        private let lock = NSLock()
        private var log = ""
        private let live: ((String) -> Void)?
        init(live: ((String) -> Void)?) { self.live = live }
        func append(_ message: String) {
            lock.lock()
            log += message
            lock.unlock()
            for line in message.split(whereSeparator: { $0 == "\r" || $0 == "\n" }) {
                let text = line.trimmingCharacters(in: .whitespaces)
                if !text.isEmpty { live?(text) }
            }
        }
        func result() -> String {
            lock.lock(); defer { lock.unlock() }
            return log
        }
    }

    private static let executionLock = NSLock()
    private static let logCallback: FJMunimLog = { context, message in
        guard let context, let message else { return }
        Unmanaged<Capture>.fromOpaque(context).takeUnretainedValue().append(String(cString: message))
    }
    private static let installCallbacks: Void = {
        munim_ffmpeg_set_callbacks(logCallback, nil, nil)
    }()

    static func run(tool: String, arguments: [String], live: ((String) -> Void)? = nil) -> (Int32, String, String) {
        guard tool == "ffmpeg" || tool == "ffprobe", arguments.count <= Int(Int32.max),
              arguments.allSatisfy({ !$0.utf8.contains(0) }) else { return (1, "", "Invalid FFmpeg arguments") }
        executionLock.lock(); defer { executionLock.unlock() }
        _ = installCallbacks
        // FFmpeg 9.1's embedded command runner retains its process-global -y/-n
        // flags across calls. Never send -n to it after another operation used -y.
        // Preserve the original no-overwrite contract with a private sibling output
        // and an atomic hard-link to the requested name, which fails if it exists.
        if tool == "ffmpeg", arguments.contains("-n") {
            return runWithoutOverwrite(arguments: arguments, live: live)
        }
        return execute(tool: tool, arguments: arguments, live: live)
    }

    private static func runWithoutOverwrite(arguments: [String], live: ((String) -> Void)?) -> (Int32, String, String) {
        guard arguments.filter({ $0 == "-n" }).count == 1, !arguments.contains("-y"),
              let whitelist = arguments.firstIndex(of: "-protocol_whitelist"),
              whitelist + 1 < arguments.count, arguments[whitelist + 1] == "file",
              let output = arguments.last, output.hasPrefix("/"), !output.hasSuffix("/"),
              arguments.contains("-f") else { return (1, "", "Unsupported no-overwrite operation") }
        let target = URL(fileURLWithPath: output)
        // Avoid spending time on an already existing output. The final link is the race-safe check.
        var info = stat()
        guard lstat(target.path, &info) != 0, errno == ENOENT else { return (1, "", "Output already exists or is unavailable") }
        let staging = target.deletingLastPathComponent().appendingPathComponent(".fj-no-overwrite-\(UUID().uuidString)", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: staging, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        } catch { return (1, "", "Could not create temporary FFmpeg output") }
        defer { try? FileManager.default.removeItem(at: staging) }
        let temporary = staging.appendingPathComponent(target.lastPathComponent)
        var normalized = arguments.map { $0 == "-n" ? "-y" : $0 }
        normalized[normalized.count - 1] = temporary.path
        let result = execute(tool: "ffmpeg", arguments: normalized, live: live)
        guard result.0 == 0 else { return result }
        var completed = stat()
        guard lstat(temporary.path, &completed) == 0, (completed.st_mode & S_IFMT) == S_IFREG else {
            return (1, result.1, "FFmpeg did not create a regular output file")
        }
        guard Darwin.link(temporary.path, target.path) == 0 else {
            return (1, result.1, "Could not publish FFmpeg output without overwriting an existing file")
        }
        return result
    }

    private static func execute(tool: String, arguments: [String], live: ((String) -> Void)?) -> (Int32, String, String) {
        if tool == "ffprobe", arguments.contains("-version"), arguments.allSatisfy({ $0 == "-version" || $0 == "-hide_banner" }) {
            guard let version = munim_ffmpeg_version() else { return (1, "", "Missing FFmpeg version") }
            return (0, "ffprobe version \(String(cString: version))\n", "")
        }
        let resultPath = FileManager.default.temporaryDirectory.appendingPathComponent("fj-fftool-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: resultPath) }
        // Allocate only for the duration of the C call. The library copies argv synchronously.
        let allocated = arguments.map { strdup($0) }
        defer { allocated.forEach { free($0) } }
        guard allocated.allSatisfy({ $0 != nil }) else { return (1, "", "Out of memory") }
        let argv: [UnsafePointer<CChar>?] = allocated.map { $0.map { UnsafePointer($0) } }
        let capture = Capture(live: live)
        let context = Unmanaged.passRetained(capture)
        defer { context.release() }
        fflush(stdout); fflush(stderr)
        fj_munim_prepare_log(logCallback, context.toOpaque())
        defer { fj_munim_clear_log() }
        let code = argv.withUnsafeBufferPointer { buffer in
            resultPath.path.withCString { path in
                if tool == "ffprobe" {
                    return munim_ffmpeg_probe_ctx(Int32(buffer.count), buffer.baseAddress, path, context.toOpaque())
                }
                return munim_ffmpeg_execute_ctx(Int32(buffer.count), buffer.baseAddress, path, context.toOpaque())
            }
        }
        fflush(stdout); fflush(stderr)
        let output = (try? String(contentsOf: resultPath, encoding: .utf8)) ?? ""
        let log = capture.result()
        let error = code != 0 && log.isEmpty ? (output.isEmpty ? "FFmpeg exited with \(code)" : output) : log
        return (code, output, error)
    }
}
