package com.wakesteps

import android.content.Context
import android.media.MediaPlayer
import android.os.SystemClock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

/** 同期の結果。[note] があるときは何も変えていない（PCに曲がない・鳴らせる曲がない）。 */
internal data class MusicResult(val quiet: Int, val normal: Int, val skipped: List<String>, val note: String? = null)

/**
 * PC（tools/music_sync.py）との通信。生の Socket / DatagramSocket で、connect 5秒・read 15秒。
 * 通信は暗号化されないので、同じ LAN 内の信頼できる Wi-Fi が前提。
 */
internal object MusicClient {
    private const val CONNECT_MS = 5_000
    private const val READ_MS = 15_000
    private const val FREE_MARGIN = 20L * 1024 * 1024

    /** UDP で PC を探す。ブロードキャストを2秒ほどのあいだに数回送り、id で重複を除く。[targets] を渡すとそこへだけ送る。 */
    suspend fun discover(targets: List<InetAddress>? = null): List<MusicPc> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, MusicPc>()
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 250
                val request = MusicProtocol.discoveryRequest()
                val destinations = targets ?: broadcastAddresses()
                val buffer = ByteArray(1024)
                val end = SystemClock.elapsedRealtime() + 2_200
                var sent = 0
                var nextSend = 0L
                while (isActive && SystemClock.elapsedRealtime() < end) {
                    val now = SystemClock.elapsedRealtime()
                    if (sent < 3 && now >= nextSend) {
                        destinations.forEach { runCatching { socket.send(DatagramPacket(request, request.size, it, MusicProtocol.UDP_PORT)) } }
                        sent++
                        nextSend = now + 600
                    }
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val host = packet.address?.hostAddress ?: continue
                    MusicProtocol.parseDiscovery(String(packet.data, 0, packet.length, Charsets.UTF_8), host)
                        ?.let { found.putIfAbsent(it.id, it) }
                }
            }
        } catch (error: IOException) {
            android.util.Log.w("WakeSteps", "Could not search for a PC", error)
        }
        found.values.toList()
    }

    /** IPを直接指定したときに、そのPCの id と名前を尋ねる。答えがなければ null。 */
    suspend fun probe(host: String): MusicPc? =
        discover(listOf(InetAddress.getByName(host))).firstOrNull { it.host == host }

    private fun broadcastAddresses(): List<InetAddress> {
        val all = mutableListOf(InetAddress.getByName("255.255.255.255"))
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }
                .mapNotNullTo(all) { it.broadcast }
        }
        return all.distinct()
    }

    suspend fun pair(pc: MusicPc, code: String, device: String): Triple<String, String, String> =
        talk(pc, JSONObject().put("cmd", "pair").put("code", code).put("device", device)) {
            MusicProtocol.parsePair(MusicProtocol.readLine(it, MusicProtocol.MAX_LINE))
        }

    /** PC の曲を端末へ反映する。途中で失敗・キャンセルしても、前の曲と manifest はそのまま。 */
    suspend fun sync(context: Context, pc: MusicPc, token: String, progress: (done: Int, total: Int) -> Unit): MusicResult {
        val remote = talk(pc, JSONObject().put("cmd", "list").put("token", token)) {
            MusicProtocol.parseList(MusicProtocol.readLine(it, MusicProtocol.MAX_LIST_LINE))
        }
        if (remote.isEmpty()) {
            return MusicResult(0, 0, emptyList(), "PCのフォルダーに曲がありません。スマホの曲はそのままです。")
        }
        val dir = Music.dir(context)
        if (!dir.isDirectory && !dir.mkdirs()) throw MusicError(MusicError.Reason.OTHER, "曲の保存場所を用意できませんでした。")
        dir.listFiles { file -> file.name.endsWith(".part") }?.forEach { it.delete() }
        val have = dir.listFiles().orEmpty().filter { it.isFile }.associate { it.name to it.length() }
        val wanted = remote.distinctBy { it.file }
        val need = MusicProtocol.toDownload(remote, have)
        if (dir.usableSpace < need.sumOf { it.size } + FREE_MARGIN) {
            throw MusicError(MusicError.Reason.OTHER, "スマホの空き容量が足りません。")
        }

        val unusable = mutableSetOf<String>()
        val skipped = mutableListOf<String>()
        progress(wanted.size - need.size, wanted.size)
        need.forEachIndexed { index, track ->
            currentCoroutineContext().ensureActive()
            val part = File.createTempFile("dl-", ".part", dir)
            try {
                download(pc, token, track, part)
                if (!playable(part)) {
                    unusable += track.file
                    skipped += track.name
                } else if (!part.renameTo(File(dir, track.file))) {
                    throw MusicError(MusicError.Reason.OTHER, "曲を保存できませんでした。")
                }
            } finally {
                part.delete()
            }
            progress(wanted.size - need.size + index + 1, wanted.size)
        }

        val tracks = remote.filter { it.file !in unusable }.distinctBy { it.kind + it.file }
            .map { StoredTrack(it.kind, it.name, it.sha256, it.ext) }
        if (tracks.isEmpty()) {
            return MusicResult(0, 0, skipped, "鳴らせる曲がありませんでした。スマホの曲はそのままです。")
        }
        currentCoroutineContext().ensureActive()
        try {
            Music.commit(context, MusicManifest(System.currentTimeMillis(), tracks))
        } catch (error: IOException) {
            throw MusicError(MusicError.Reason.OTHER, "曲の一覧を保存できませんでした。空き容量を確かめます。")
        }
        val keep = tracks.map { it.file }.toSet() + Music.MANIFEST
        dir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
        return MusicResult(tracks.count { it.kind == MUSIC_QUIET }, tracks.count { it.kind == MUSIC_NORMAL }, skipped)
    }

    private suspend fun download(pc: MusicPc, token: String, track: RemoteTrack, part: File) {
        val request = JSONObject().put("cmd", "get").put("token", token).put("key", track.key)
        talk(pc, request) { input ->
            MusicProtocol.parseGetSize(MusicProtocol.readLine(input, MusicProtocol.MAX_LINE), track.size)
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var left = track.size
            part.outputStream().use { out ->
                while (left > 0) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (count < 0) throw MusicError(MusicError.Reason.OTHER, "PCとの通信が途中で切れました。")
                    digest.update(buffer, 0, count)
                    try {
                        out.write(buffer, 0, count)
                    } catch (error: IOException) {
                        throw MusicError(MusicError.Reason.OTHER, "曲を保存できませんでした。空き容量を確かめます。")
                    }
                    left -= count
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != track.sha256) {
                throw MusicError(MusicError.Reason.OTHER, "「${track.name}」の内容が一覧と合いません。もう一度同期すると直ることがあります。")
            }
        }
    }

    private fun playable(file: File): Boolean {
        val player = MediaPlayer()
        return try {
            player.setDataSource(file.path)
            player.prepare()
            true
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        } finally {
            player.release()
        }
    }

    /** 1接続＝1要求。キャンセルされたらソケットを閉じて、読み待ちもすぐ終わらせる。 */
    private suspend fun <T> talk(pc: MusicPc, command: JSONObject, read: (BufferedInputStream) -> T): T = withContext(Dispatchers.IO) {
        coroutineScope {
            val socket = Socket()
            val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    socket.close()
                }
            }
            try {
                socket.connect(InetSocketAddress(pc.host, pc.port), CONNECT_MS)
                socket.soTimeout = READ_MS
                socket.getOutputStream().apply {
                    write((command.toString() + "\n").toByteArray(Charsets.UTF_8))
                    flush()
                }
                read(BufferedInputStream(socket.getInputStream(), 64 * 1024))
            } catch (error: IOException) {
                if (!isActive) throw CancellationException("cancelled")
                throw MusicError(
                    MusicError.Reason.OTHER,
                    when (error) {
                        is ConnectException, is java.net.NoRouteToHostException, is java.net.UnknownHostException ->
                            "PCにつながりませんでした。PCで music_sync が動いていて、同じWi-Fiにつながっていると接続できます。"
                        is SocketTimeoutException -> "PCから返事がありませんでした。"
                        else -> "PCとの通信が途中で切れました。"
                    }
                )
            } finally {
                closer.cancel()
                socket.close()
            }
        }
    }
}
