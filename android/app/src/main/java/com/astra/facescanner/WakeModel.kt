package com.astra.facescanner

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Русская модель Vosk (Apache-2.0): скачивается один раз и проверяется по контрольной сумме. */
object WakeModel {
    private const val NAME = "vosk-model-small-ru-0.22"
    private const val URL_ZIP = "https://alphacephei.com/vosk/models/$NAME.zip"
    private const val SHA256 = "961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4"

    fun directory(filesDir: File) = File(filesDir, NAME)

    fun isReady(filesDir: File) = File(directory(filesDir), "ready").exists()

    /** Долгая операция: вызывать не из UI-потока. progress — проценты. */
    fun download(filesDir: File, cacheDir: File, progress: (Int) -> Unit) {
        val zip = File(cacheDir, "$NAME.zip")
        try {
            val connection = URL(URL_ZIP).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                if (connection.responseCode != 200) throw IOException("ошибка ${connection.responseCode}")
                val total = connection.contentLength
                var done = 0L
                var shown = -1
                connection.inputStream.use { input ->
                    zip.outputStream().use { output ->
                        val buffer = ByteArray(65_536)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            done += read
                            val percent = if (total > 0) (done * 100 / total).toInt() else 0
                            if (percent / 5 != shown) { shown = percent / 5; progress(percent) }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != SHA256) throw IOException("файл модели повреждён или изменён")
            directory(filesDir).deleteRecursively()
            zip.inputStream().use { unzip(it, filesDir) }
            File(directory(filesDir), "ready").createNewFile()
        } finally {
            zip.delete()
        }
    }

    fun unzip(input: InputStream, target: File) {
        val root = target.canonicalPath + File.separator
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val file = File(target, entry.name)
                if (!file.canonicalPath.startsWith(root)) throw IOException("неверный путь в архиве")
                if (entry.isDirectory) file.mkdirs()
                else {
                    file.parentFile?.mkdirs()
                    file.outputStream().use { zip.copyTo(it) }
                }
            }
        }
    }
}
