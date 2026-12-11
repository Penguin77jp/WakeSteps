package com.wakesteps

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.Random

class MusicProtocolTest {
    private val sha = "a".repeat(64)

    private fun file(
        key: Any? = "k1", kind: Any? = "quiet", name: Any? = "曲", size: Any? = 100, sha256: Any? = sha, ext: Any? = "mp3"
    ) = JSONObject().put("key", key).put("kind", kind).put("name", name).put("size", size).put("sha256", sha256).put("ext", ext)

    private fun list(vararg files: JSONObject) = JSONObject().put("ok", true).put("files", JSONArray(files.toList())).toString()

    private fun reason(block: () -> Unit): MusicError.Reason {
        try {
            block()
        } catch (error: MusicError) {
            return error.reason
        }
        fail("MusicError が出ませんでした")
        throw AssertionError()
    }

    @Test fun parsesDiscoveryReplyUsingTheSenderAddress() {
        val reply = """{"app":"wakesteps-music","v":1,"id":"abc123","name":"デスクトップ","port":47811}"""
        assertEquals(MusicPc("abc123", "デスクトップ", "192.168.0.5", 47811), MusicProtocol.parseDiscovery(reply, "192.168.0.5"))
        // 送信元が私設アドレスでなければ捨てる
        assertNull(MusicProtocol.parseDiscovery(reply, "8.8.8.8"))
        assertNull(MusicProtocol.parseDiscovery(reply.replace("wakesteps-music", "other"), "192.168.0.5"))
        assertNull(MusicProtocol.parseDiscovery(reply.replace("\"v\":1", "\"v\":2"), "192.168.0.5"))
        assertNull(MusicProtocol.parseDiscovery(reply.replace("47811", "70000"), "192.168.0.5"))
        assertNull(MusicProtocol.parseDiscovery(reply.replace("abc123", "../x"), "192.168.0.5"))
        assertNull(MusicProtocol.parseDiscovery("not json", "192.168.0.5"))
    }

    @Test fun acceptsOnlyPrivateIpv4Literals() {
        assertEquals("192.168.0.5", MusicProtocol.parseHost(" 192.168.0.5 "))
        assertEquals("10.0.2.2", MusicProtocol.parseHost("10.0.2.2"))
        assertEquals("172.16.0.1", MusicProtocol.parseHost("172.16.0.1"))
        for (bad in listOf("8.8.8.8", "172.32.0.1", "example.com", "192.168.0", "192.168.0.256", "192.168.0.05", "", "192.168.0.1:80", "::1")) {
            assertNull(bad, MusicProtocol.parseHost(bad))
        }
    }

    @Test fun readsOneLineWithoutConsumingTheBytesAfterIt() {
        val input = ByteArrayInputStream("{\"ok\":true}\nRAW".toByteArray())
        assertEquals("{\"ok\":true}", MusicProtocol.readLine(input, 100))
        assertEquals('R'.code, input.read())
    }

    @Test fun rejectsTooLongOrUnterminatedLines() {
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.readLine(ByteArrayInputStream("x".repeat(50).toByteArray() + "\n".toByteArray()), 10) })
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.readLine(ByteArrayInputStream("abc".toByteArray()), 10) })
        assertEquals("x".repeat(10), MusicProtocol.readLine(ByteArrayInputStream(("x".repeat(10) + "\n").toByteArray()), 10))
    }

    @Test fun mapsErrorRepliesToReasons() {
        assertEquals(MusicError.Reason.TOKEN, reason { MusicProtocol.parseReply("""{"ok":false,"error":"token"}""") })
        assertEquals(MusicError.Reason.LOCKED, reason { MusicProtocol.parseReply("""{"ok":false,"error":"locked"}""") })
        assertEquals(MusicError.Reason.CODE, reason { MusicProtocol.parseReply("""{"ok":false,"error":"code"}""") })
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseReply("""{"ok":false}""") })
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseReply("[1]") })
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseReply("""{"ok":"true"}""") })
    }

    @Test fun parsesPairReply() {
        assertEquals(Triple("tok", "pc1", "PC"), MusicProtocol.parsePair("""{"ok":true,"token":"tok","id":"pc1","name":"PC"}"""))
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parsePair("""{"ok":true,"id":"pc1"}""") })
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parsePair("""{"ok":true,"token":"t","id":"a/b"}""") })
    }

    @Test fun parsesAValidList() {
        val tracks = MusicProtocol.parseList(list(file(), file(key = "k2", kind = "normal", name = "  朝\n", ext = "flac")))
        assertEquals(RemoteTrack("k1", "quiet", "曲", 100, sha, "mp3"), tracks[0])
        assertEquals("朝", tracks[1].name)
        assertEquals("$sha.flac", tracks[1].file)
        assertTrue(MusicProtocol.parseList(list()).isEmpty())
    }

    @Test fun rejectsListsThatBreakTheRules() {
        val bad = listOf(
            file(sha256 = "A".repeat(64)), file(sha256 = "a".repeat(63)), file(sha256 = "../" + "a".repeat(61)),
            file(ext = "exe"), file(ext = "mp3/../x"), file(kind = "loud"), file(kind = null),
            file(size = 0), file(size = -1), file(size = MusicProtocol.MAX_FILE_BYTES + 1), file(size = "100"), file(size = 1.5),
            file(key = ""), file(key = null)
        )
        bad.forEach { assertEquals(it.toString(), MusicError.Reason.OTHER, reason { MusicProtocol.parseList(list(it)) }) }
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseList("""{"ok":true,"files":{}}""") })
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseList("""{"ok":true,"files":[1]}""") })
        assertEquals(MusicError.Reason.TOKEN, reason { MusicProtocol.parseList("""{"ok":false,"error":"token"}""") })
    }

    @Test fun enforcesCountAndTotalLimits() {
        val many = Array(MusicProtocol.MAX_FILES + 1) { file(key = "k$it") }
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseList(list(*many)) })
        assertEquals(MusicProtocol.MAX_FILES, MusicProtocol.parseList(list(*many.copyOf(MusicProtocol.MAX_FILES).requireNoNulls())).size)
        val heavy = Array(11) { file(key = "k$it", size = MusicProtocol.MAX_FILE_BYTES) }
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseList(list(*heavy)) })
        assertEquals(10, MusicProtocol.parseList(list(*heavy.copyOf(10).requireNoNulls())).size)
    }

    @Test fun getHeaderMustMatchTheListedSize() {
        MusicProtocol.parseGetSize("""{"ok":true,"size":100}""", 100)
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseGetSize("""{"ok":true,"size":101}""", 100) })
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseGetSize("""{"ok":true}""", 100) })
        assertEquals(MusicError.Reason.OTHER, reason { MusicProtocol.parseGetSize("""{"ok":false,"error":"key"}""", 100) })
    }

    @Test fun downloadsOnlyWhatIsMissingWithoutDuplicates() {
        val a = RemoteTrack("1", "quiet", "A", 10, "a".repeat(64), "mp3")
        val aAgain = a.copy(key = "2", kind = "normal")
        val b = RemoteTrack("3", "normal", "B", 20, "b".repeat(64), "ogg")
        val c = RemoteTrack("4", "normal", "C", 30, "c".repeat(64), "wav")
        val have = mapOf(a.file to 10L, b.file to 5L, "other.mp3" to 1L)
        // b は大きさが違うので持っていない扱い。a は静か・通常の両方にあっても1回。
        assertEquals(listOf(b, c), MusicProtocol.toDownload(listOf(a, aAgain, b, c), have))
        assertTrue(MusicProtocol.toDownload(listOf(a, aAgain), have).isEmpty())
    }

    @Test fun manifestRoundTripsAndSkipsBrokenEntries() {
        val tracks = listOf(StoredTrack("quiet", "子守唄", sha, "mp3"), StoredTrack("normal", "朝", "b".repeat(64), "opus"))
        val manifest = MusicManifest(1_700_000_000_000, tracks)
        assertEquals(manifest, MusicProtocol.parseManifest(MusicProtocol.manifestJson(manifest)))
        val broken = JSONObject().put("tracks", JSONArray()
            .put(JSONObject().put("kind", "quiet").put("name", "x").put("sha256", "../etc").put("ext", "mp3"))
            .put(JSONObject().put("kind", "quiet").put("name", "x").put("sha256", sha).put("ext", "sh"))
            .put(JSONObject().put("kind", "other").put("name", "x").put("sha256", sha).put("ext", "mp3"))
            .put("junk")
            .put(JSONObject().put("kind", "normal").put("name", "ok").put("sha256", sha).put("ext", "wav"))).toString()
        assertEquals(listOf(StoredTrack("normal", "ok", sha, "wav")), MusicProtocol.parseManifest(broken).tracks)
        assertTrue(MusicProtocol.parseManifest(null).tracks.isEmpty())
        assertTrue(MusicProtocol.parseManifest("{broken").tracks.isEmpty())
    }

    @Test fun pickTrackAvoidsTheLastFewButNeverBreaks() {
        val random = Random(7)
        assertNull(pickTrack(emptyList(), listOf("x"), random))
        // 1曲なら毎回それ
        repeat(20) { assertEquals("a", pickTrack(listOf("a"), listOf("a"), random)) }
        // 2曲なら交互
        repeat(50) { assertEquals("b", pickTrack(listOf("a", "b"), listOf("a"), random)) }
        repeat(50) { assertEquals("a", pickTrack(listOf("a", "b"), listOf("a", "b"), random)) }
        // 3曲なら直近1曲、4曲なら直近2曲、6曲以上は直近3曲
        repeat(100) { assertTrue(pickTrack(listOf("a", "b", "c"), listOf("a"), random) != "a") }
        repeat(100) { assertTrue(pickTrack(listOf("a", "b", "c", "d"), listOf("a", "b"), random) in setOf("c", "d")) }
        repeat(100) { assertTrue(pickTrack("abcdef".map(Char::toString), listOf("a", "b", "c"), random) in setOf("d", "e", "f")) }
        // 古い記録（今は無い曲）が混ざっていても選べる
        repeat(50) { assertTrue(pickTrack(listOf("a", "b"), listOf("z", "y", "x"), random) in setOf("a", "b")) }
        // 全曲が選ばれうる
        val seen = (1..200).mapNotNull { pickTrack(listOf("a", "b", "c", "d", "e"), emptyList(), random) }.toSet()
        assertEquals(5, seen.size)
        assertFalse(seen.isEmpty())
    }
}
