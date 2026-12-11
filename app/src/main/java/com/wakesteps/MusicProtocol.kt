package com.wakesteps

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal const val MUSIC_QUIET = "quiet"
internal const val MUSIC_NORMAL = "normal"

/** 同期の失敗。[reason] で画面の出し分け（番号の入れ直しなど）を決める。文面は日本語でそのまま見せられる。 */
internal class MusicError(val reason: Reason, message: String) : Exception(message) {
    enum class Reason { TOKEN, LOCKED, CODE, OTHER }
}

/** PC が一覧で見せる1曲。応答は信用せず、[MusicProtocol.parseList] で確かめたものだけを使う。 */
internal data class RemoteTrack(val key: String, val kind: String, val name: String, val size: Long, val sha256: String, val ext: String) {
    val file get() = "$sha256.$ext"
}

/** 端末に保存した曲。実体は music/<sha256>.<ext>。 */
internal data class StoredTrack(val kind: String, val name: String, val sha256: String, val ext: String) {
    val file get() = "$sha256.$ext"
}

internal data class MusicManifest(val syncedAt: Long?, val tracks: List<StoredTrack>)

internal data class MusicPc(val id: String, val name: String, val host: String, val port: Int)

/** PC との約束事（tools/music_sync.py と同じ上限）と、応答の検証・差分・選曲。Android に依存しない。 */
internal object MusicProtocol {
    const val APP = "wakesteps-music"
    const val VERSION = 1
    const val UDP_PORT = 47810
    const val TCP_PORT = 47811
    const val MAX_FILE_BYTES = 50L * 1024 * 1024
    const val MAX_FILES = 200
    const val MAX_TOTAL_BYTES = 500L * 1024 * 1024
    const val MAX_LIST_LINE = 1_000_000
    const val MAX_LINE = 4096
    val EXTENSIONS = setOf("mp3", "ogg", "wav", "m4a", "flac", "aac", "opus")
    private val SHA256 = Regex("[0-9a-f]{64}")
    private val PC_ID = Regex("[A-Za-z0-9_-]{1,64}")

    fun discoveryRequest(): ByteArray = JSONObject().put("app", APP).put("v", VERSION).toString().toByteArray()

    /** ブロードキャストへの返事。IP は応答の送信元 [host] を使い、私設アドレス以外は捨てる。 */
    fun parseDiscovery(text: String, host: String): MusicPc? {
        if (!isPrivateHost(host)) return null
        val json = parseObject(text) ?: return null
        val id = json.opt("id") as? String ?: return null
        val port = json.integer("port") ?: return null
        if (json.opt("app") != APP || json.integer("v") != VERSION.toLong() || !PC_ID.matches(id) || port !in 1..65535) return null
        return MusicPc(id, cleanName(json.opt("name") as? String, "PC"), host, port.toInt())
    }

    /** 手入力のIP。IPv4 の私設アドレスだけ通す（名前解決はしない）。 */
    fun parseHost(input: String): String? {
        val text = input.trim()
        return text.takeIf { isPrivateHost(it) }
    }

    fun isPrivateHost(host: String): Boolean {
        val parts = host.split(".")
        if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || !it.all(Char::isDigit) || (it.length > 1 && it[0] == '0') }) return false
        val n = parts.map { it.toInt() }
        if (n.any { it > 255 }) return false
        return n[0] == 10 || n[0] == 127 || (n[0] == 172 && n[1] in 16..31) ||
            (n[0] == 192 && n[1] == 168) || (n[0] == 169 && n[1] == 254)
    }

    /** 1行（\n 終端）を最大 [max] バイトまで読む。直後の生バイトは読み進めない。 */
    fun readLine(input: InputStream, max: Int): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw MusicError(MusicError.Reason.OTHER, "PCとの通信が途中で切れました。")
            if (b == '\n'.code) break
            if (line.size() >= max) throw MusicError(MusicError.Reason.OTHER, "PCの応答が大きすぎます。")
            line.write(b)
        }
        return line.toString("UTF-8")
    }

    /** 応答の ok を確かめて返す。ok:false は error に応じた [MusicError]。 */
    fun parseReply(line: String): JSONObject {
        val json = parseObject(line) ?: throw badReply()
        if (json.opt("ok") == true) return json
        throw when (json.opt("error")) {
            "token" -> MusicError(MusicError.Reason.TOKEN, "ペアリングが切れています。番号の入れ直しで再びつながります。")
            "locked" -> MusicError(MusicError.Reason.LOCKED, "番号の間違いが続いたため、PCの music_sync を起動し直すまで受け付けません。")
            "code" -> MusicError(MusicError.Reason.CODE, "番号が違います。")
            "changed" -> MusicError(MusicError.Reason.OTHER, "PCで曲が書き換えられました。もう一度同期すると反映されます。")
            else -> badReply()
        }
    }

    fun parsePair(line: String): Triple<String, String, String> {
        val json = parseReply(line)
        val token = json.opt("token") as? String
        val id = json.opt("id") as? String
        if (token.isNullOrEmpty() || token.length > 200 || id == null || !PC_ID.matches(id)) throw badReply()
        return Triple(token, id, cleanName(json.opt("name") as? String, "PC"))
    }

    /** 一覧を検証する。上限を超える・形が違うものが1つでもあれば全体を受け付けない。 */
    fun parseList(line: String): List<RemoteTrack> {
        val files = parseReply(line).opt("files") as? JSONArray ?: throw badReply()
        if (files.length() > MAX_FILES) throw MusicError(MusicError.Reason.OTHER, "PCの曲が${MAX_FILES}曲を超えています。")
        var total = 0L
        val tracks = (0 until files.length()).map { i ->
            val item = files.opt(i) as? JSONObject ?: throw badReply()
            val key = item.opt("key") as? String
            val kind = item.opt("kind") as? String
            val size = item.integer("size")
            val sha = item.opt("sha256") as? String
            val ext = item.opt("ext") as? String
            if (key.isNullOrEmpty() || key.length > 200 || (kind != MUSIC_QUIET && kind != MUSIC_NORMAL) ||
                size == null || size !in 1..MAX_FILE_BYTES || sha == null || !SHA256.matches(sha) ||
                ext == null || ext !in EXTENSIONS
            ) throw badReply()
            total += size
            RemoteTrack(key, kind, cleanName(item.opt("name") as? String, "曲${i + 1}"), size, sha, ext)
        }
        if (total > MAX_TOTAL_BYTES) throw MusicError(MusicError.Reason.OTHER, "PCの曲の合計が${MAX_TOTAL_BYTES / (1024 * 1024)}MBを超えています。")
        return tracks
    }

    /** get の応答の先頭行。size が一覧と同じときだけ続きの生バイトを読む。 */
    fun parseGetSize(line: String, expected: Long) {
        if (parseReply(line).integer("size") != expected) throw badReply()
    }

    /** 持っていない曲（ファイル名 [RemoteTrack.file] と大きさが同じものは持っている扱い）だけ、重複なしで返す。 */
    fun toDownload(remote: List<RemoteTrack>, have: Map<String, Long>): List<RemoteTrack> =
        remote.distinctBy { it.file }.filter { have[it.file] != it.size }

    fun manifestJson(manifest: MusicManifest): String = JSONObject()
        .put("synced_at", manifest.syncedAt ?: JSONObject.NULL)
        .put("tracks", JSONArray(manifest.tracks.map {
            JSONObject().put("kind", it.kind).put("name", it.name).put("sha256", it.sha256).put("ext", it.ext)
        })).toString()

    /** 壊れていたり形が違う項目は読み飛ばす。ファイル名に使う sha256・ext は必ず検証する。 */
    fun parseManifest(text: String?): MusicManifest {
        val json = text?.let(::parseObject) ?: return MusicManifest(null, emptyList())
        val array = json.opt("tracks") as? JSONArray ?: return MusicManifest(null, emptyList())
        val tracks = (0 until array.length()).mapNotNull { i ->
            val item = array.opt(i) as? JSONObject ?: return@mapNotNull null
            val kind = item.opt("kind") as? String
            val sha = item.opt("sha256") as? String
            val ext = item.opt("ext") as? String
            if ((kind != MUSIC_QUIET && kind != MUSIC_NORMAL) || sha == null || !SHA256.matches(sha) || ext == null || ext !in EXTENSIONS) null
            else StoredTrack(kind, cleanName(item.opt("name") as? String, "曲"), sha, ext)
        }
        return MusicManifest(json.integer("synced_at"), tracks)
    }

    private fun parseObject(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (_: JSONException) {
        null
    }

    private fun badReply() = MusicError(MusicError.Reason.OTHER, "PCの応答を読めませんでした。アプリとPCのツールのバージョンが合っているか確かめます。")

    /** 整数だけ受け付ける（"5" や 5.5 は不可）。 */
    private fun JSONObject.integer(key: String): Long? {
        val n = opt(key) as? Number ?: return null
        return n.toLong().takeIf { n.toDouble() == it.toDouble() }
    }

    private fun cleanName(raw: String?, fallback: String): String =
        raw.orEmpty().filter { !it.isISOControl() }.trim().take(120).ifEmpty { fallback }
}

/**
 * 同期した曲から1曲を選ぶ。直近 min(3, 曲数/2) 曲を避けるので、2曲なら交互、1曲なら毎回それになる。
 * [recent] は古い順の sha256。
 */
internal fun pickTrack(hashes: List<String>, recent: List<String>, random: java.util.Random = java.util.Random()): String? {
    if (hashes.isEmpty()) return null
    val avoid = recent.filter { it in hashes }.takeLast(minOf(3, hashes.size / 2)).toSet()
    val options = hashes.filter { it !in avoid }.ifEmpty { hashes }
    return options[random.nextInt(options.size)]
}
