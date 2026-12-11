package com.wakesteps

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 設定画面に見せる、いま端末にある曲。 */
internal data class MusicInfo(val quiet: List<String>, val normal: List<String>, val syncedAt: Long?)

/**
 * PC から同期した曲の置き場。再起動直後（ロック解除前）でも鳴るよう、端末保護ストレージに
 * music/<sha256>.<ext> と manifest.json を置く。アラームは PC がつながっていなくてもここから鳴る。
 */
internal object Music {
    const val MANIFEST = "manifest.json"

    fun dir(context: Context) = File(context.createDeviceProtectedStorageContext().filesDir, "music")

    fun manifest(context: Context): MusicManifest =
        MusicProtocol.parseManifest(runCatching { File(dir(context), MANIFEST).readText() }.getOrNull())

    /** manifest を一時ファイル経由で原子的に差し替える。途中で切れても前の manifest が残る。 */
    @Throws(IOException::class)
    fun commit(context: Context, manifest: MusicManifest) {
        val dir = dir(context).also { it.mkdirs() }
        val temporary = File(dir, "$MANIFEST.tmp")
        temporary.writeText(MusicProtocol.manifestJson(manifest))
        try {
            Files.move(temporary.toPath(), File(dir, MANIFEST).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), File(dir, MANIFEST).toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** ファイルが実在する曲だけ。 */
    fun tracks(context: Context, kind: String): List<StoredTrack> =
        manifest(context).tracks.filter { it.kind == kind && File(dir(context), it.file).isFile }.distinctBy { it.sha256 }

    fun info(context: Context): MusicInfo {
        val manifest = manifest(context)
        fun names(kind: String) = tracks(context, kind).map { it.name }
        return MusicInfo(names(MUSIC_QUIET), names(MUSIC_NORMAL), manifest.syncedAt)
    }

    /**
     * [kind] の曲を1つ選んで、ループで鳴らし始める。開けない曲は飛ばして次へ。鳴らせる曲が1つもなければ null
     * （呼び出し側が既定の音で鳴らす）。鳴らし始めたあとの再生エラーは [onError] で知らせる。
     */
    fun play(context: Context, kind: String, store: WakeStore, audio: AudioAttributes, volume: Float, onError: () -> Unit): MediaPlayer? {
        val candidates = tracks(context, kind).toMutableList()
        while (candidates.isNotEmpty()) {
            val sha = pickTrack(candidates.map { it.sha256 }, store.recentTracks(kind)) ?: break
            val track = candidates.first { it.sha256 == sha }
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(audio)
                player.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
                player.setDataSource(File(dir(context), track.file).path)
                player.isLooping = true
                player.setVolume(volume, volume)
                player.prepare()
                player.setOnErrorListener { mp, _, _ ->
                    mp.release()
                    onError()
                    true
                }
                player.start()
                store.usedTrack(kind, track.sha256)
                return player
            } catch (error: IOException) {
                Log.w("WakeSteps", "Could not play ${track.file}", error)
            } catch (error: RuntimeException) {
                Log.w("WakeSteps", "Could not play ${track.file}", error)
            }
            player.release()
            candidates.remove(track)
        }
        return null
    }
}
