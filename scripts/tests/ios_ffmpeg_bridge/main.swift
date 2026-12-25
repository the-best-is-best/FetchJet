import Foundation

let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let raw = directory.appendingPathComponent("synthetic.yuv")
let pcm = directory.appendingPathComponent("silence.pcm")
let input = directory.appendingPathComponent("source.mp4").path
let output = directory.appendingPathComponent("framehash.txt").path
var frames = Data()
for i in 0..<30 {
    frames.append(Data(repeating: UInt8(32 + i * 5), count: 64 * 64))
    frames.append(Data(repeating: 128, count: 64 * 64 / 2))
}
try frames.write(to: raw)
try Data(repeating: 0, count: 48_000 * 2).write(to: pcm)
let create = EmbeddedFFmpeg.run(tool: "ffmpeg", arguments: ["-y", "-f", "rawvideo", "-pix_fmt", "yuv420p", "-s", "64x64", "-r", "30", "-i", raw.path, "-f", "s16le", "-ar", "48000", "-ac", "1", "-i", pcm.path, "-c:v", "mpeg4", "-g", "1", "-c:a", "aac", input])
precondition(create.0 == 0, "fixture creation failed: \(create.2)")
let version = EmbeddedFFmpeg.run(tool: "ffmpeg", arguments: ["-version"])
precondition(version.0 == 0 && version.1.contains("9.1"), "ffmpeg version: \(version)")
let pv = EmbeddedFFmpeg.run(tool: "ffprobe", arguments: ["-version"])
precondition(pv.0 == 0 && pv.1.contains("ffprobe version 9.1"), "ffprobe version: \(pv)")
let probe = EmbeddedFFmpeg.run(tool: "ffprobe", arguments: ["-v", "error", "-show_format", "-show_streams", "-print_format", "json", input])
let parsed = try? JSONSerialization.jsonObject(with: Data(probe.1.utf8)) as? [String: Any]
let streams = parsed?["streams"] as? [[String: Any]]
precondition(probe.0 == 0 && streams?.count == 2, "probe JSON: \(probe)")
let bad = EmbeddedFFmpeg.run(tool: "ffmpeg", arguments: ["-no-such-option"])
precondition(bad.0 != 0 && bad.2.contains("Unrecognized option"), "error propagation: \(bad)")
let lock = NSLock()
var liveCount = 0
// The app's codec probe uses -y, then first-frame verification uses -n. The latter
// must succeed even after the native tool previously saw -y, without overwriting files.
let hashArgs = ["-n", "-nostdin", "-v", "info", "-protocol_whitelist", "file", "-i", input, "-map", "0:v:0", "-an", "-enc_time_base:v", "demux", "-fps_mode", "passthrough", "-f", "framehash", output]
let hash = EmbeddedFFmpeg.run(tool: "ffmpeg", arguments: hashArgs, live: { _ in lock.lock(); liveCount += 1; lock.unlock() })
let report = try String(contentsOfFile: output, encoding: .utf8)
precondition(hash.0 == 0 && report.contains("#tb") && report.split(separator: "\n").filter { $0.hasPrefix("0,") }.count == 30, "framehash: \(hash)")
precondition(liveCount > 0 && !hash.2.isEmpty, "live progress missing after ffprobe")
let original = try Data(contentsOf: URL(fileURLWithPath: output))
let refused = EmbeddedFFmpeg.run(tool: "ffmpeg", arguments: hashArgs)
precondition(refused.0 != 0 && (try? Data(contentsOf: URL(fileURLWithPath: output))) == original, "existing file was overwritten")
// The app's section timing checks use -copyts, then a new yt-dlp probe seeks
// to a nonzero start and expects timestamps relative to that seek, not the prior run.
let copyReport = directory.appendingPathComponent("copyts.framecrc").path
let copy = EmbeddedFFmpeg.run(tool: "ffmpeg", arguments: ["-y", "-v", "error", "-copyts", "-i", input, "-map", "0:v:0", "-an", "-c:v", "wrapped_avframe", "-f", "framecrc", copyReport])
precondition(copy.0 == 0, "copyts timing check failed: \(copy)")
let seekReport = directory.appendingPathComponent("seek.framehash").path
let seek = EmbeddedFFmpeg.run(tool: "ffmpeg", arguments: ["-y", "-nostdin", "-v", "error", "-ss", "0.5", "-noaccurate_seek", "-i", input, "-map", "0:v:0", "-an", "-vf", "trim=end_frame=602,trim=end=0.12,select=(not(n)+gte(t\\,0))", "-frames:v", "2", "-c:v", "rawvideo", "-fps_mode:v", "passthrough", "-enc_time_base:v", "demux", "-avoid_negative_ts", "disabled", "-f", "framehash", seekReport])
let seekText = (try? String(contentsOfFile: seekReport, encoding: .utf8)) ?? ""
precondition(seek.0 == 0 && seekText.split(separator: "\n").filter { $0.hasPrefix("0,") }.count == 2, "nonzero seek after copyts: \(seek) \(seekText)")
print("9/9 iOS FFmpeg bridge checks passed")
