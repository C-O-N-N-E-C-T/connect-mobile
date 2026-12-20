package com.connect.mobile.sos.broadcast

import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/**
 * OSP-88 (K4): yayın günlüğü dosya yazıcısı. `dir/broadcast_log.jsonl` (güncel) ve `.1` (önceki); en çok
 * 2 dosya. Bir satır eklenince sınır ([maxBytes]) aşılacaksa önce `.1` silinir, güncel dosya `.1` olur ve
 * yeni dosya açılır; bir satır asla iki dosyaya bölünmez.
 *
 * [append] bloklamaz: satırlar 256'lık bir kanala girer (doluysa en eskisi düşer). Yazma [scope]'ta
 * (üretimde `Dispatchers.IO.limitedParallelism(1)`) sırayla yapılır. Her satır tek `write()` + `flush()`
 * ile eklenir (satır başına fsync yok). Her G/Ç hatası yutulur ve debug loglanır; günlük yayını asla
 * etkilemez, sonraki kayıt yeniden dener.
 *
 * OSP-103: aktarıcı günlüğü (relay_log.jsonl) aynı yazıcıyı kendi [fileName] ve [capacity] değeriyle kullanır;
 * varsayılanlar broadcast_log içindir ve değişmedi.
 */
class JsonlBroadcastLogWriter(
    private val dir: File,
    scope: CoroutineScope,
    private val log: AppLogger,
    private val maxBytes: Long = MAX_BYTES,
    private val fileName: String = FILE_NAME,
    capacity: Int = CAPACITY,
) : LineWriter {

    private val lines = Channel<String>(capacity = capacity, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Logcat'teki ad: "broadcast log" / "relay log". */
    private val label = fileName.removeSuffix(".jsonl").replace('_', ' ')

    /** Açılan dosyanın kuyruğu (güç kesintisinden kalma yarım satır) bu süreçte denetlendi mi. */
    private var tailChecked = false

    init {
        scope.launch {
            for (line in lines) write(line)
        }
    }

    override fun append(line: String) {
        lines.trySend(line)
    }

    private fun write(line: String) {
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        val current = File(dir, fileName)
        try {
            if (!tailChecked) {
                terminateTornTail(current)
                tailChecked = true
            }
            val size = current.length()
            if (size > 0 && size + bytes.size > maxBytes) rotate(current)
            FileOutputStream(current, true).use {
                it.write(bytes)
                it.flush()
            }
        } catch (e: IOException) {
            dropped(e)
        } catch (e: RuntimeException) {
            dropped(e)
        }
    }

    private fun dropped(e: Exception) {
        tailChecked = false
        log.debug("$label write failed: ${e.javaClass.simpleName}; record dropped")
    }

    /** Dosya '\n' ile bitmiyorsa önce '\n' yazılır; sonraki kayıt her zaman yeni satırda başlar. */
    private fun terminateTornTail(file: File) {
        if (!file.isFile || file.length() == 0L) return
        val last = RandomAccessFile(file, "r").use {
            it.seek(it.length() - 1)
            it.read()
        }
        if (last != '\n'.code) FileOutputStream(file, true).use { it.write('\n'.code) }
    }

    private fun rotate(current: File) {
        val previous = File(dir, fileName + ROTATED_SUFFIX)
        val rotated = (!previous.exists() || previous.delete()) && current.renameTo(previous)
        if (rotated) return
        // Review R15: `.1` silinemiyor ya da ad değiştirilemiyorsa her sonraki yazma da düşerdi ve günlük süreç
        // boyunca dururdu. Son çare: güncel dosya boşaltılır (eski satırlar kaybolur, 2 dosya / ~2 MiB sınırı
        // korunur). Boşaltma da başarısızsa IOException → kayıt düşer, sonraki kayıt yeniden dener.
        log.debug("$label rotation failed; current file truncated")
        FileOutputStream(current, false).use { }
    }

    companion object {
        const val FILE_NAME = "broadcast_log.jsonl"
        const val ROTATED_SUFFIX = ".1"
        const val MAX_BYTES = 1_048_576L
        private const val CAPACITY = 256
    }
}
