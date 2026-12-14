package com.cheems.clash

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

private const val ReleaseBase =
    "https://github.com/Cheems-gta/Cheems-Clash/releases/download/doreena-stable/"
private const val MaxApkBytes = 200L * 1024 * 1024
private const val MaxManifestBytes = 64 * 1024
private val UpdateHosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

private data class StableUpdate(val code: Long, val name: String, val size: Long, val sha256: String, val notes: String)

private class UpdateClient(private val context: Context) {
    @Suppress("DEPRECATION")
    private fun installed() = context.packageManager.getPackageInfo(
        context.packageName, PackageManager.GET_SIGNING_CERTIFICATES
    )

    fun versionName(): String = installed().versionName ?: "未知"

    private fun connect(initial: String): HttpsURLConnection {
        var url = URL(initial)
        repeat(6) {
            require(url.protocol == "https" && url.host.lowercase(java.util.Locale.ROOT) in UpdateHosts &&
                url.userInfo == null && (url.port == -1 || url.port == 443)) { "更新地址不受信任" }
            val c = url.openConnection() as HttpsURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 15000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", "Doreena-Update")
                val code = c.responseCode
                if (code in 300..399) {
                    url = URL(url, c.getHeaderField("Location") ?: error("更新重定向无效"))
                    c.disconnect()
                } else if (code == 200) {
                    return c
                } else {
                    error(if (code == 404) "暂未发布正式更新清单" else "更新服务响应 HTTP " + code)
                }
            } catch (e: Exception) {
                c.disconnect()
                throw e
            }
        }
        error("更新重定向次数过多")
    }

    suspend fun check(): StableUpdate? = withContext(Dispatchers.IO) {
        val c = connect(ReleaseBase + "update.json")
        val bytes = try {
            c.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= MaxManifestBytes) { "更新清单过大" }
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        } finally { c.disconnect() }
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        require(json.getString("channel") == "stable") { "不是正式更新" }
        require(json.getString("packageName") == context.packageName) { "更新包名不匹配" }
        val code = json.getLong("versionCode")
        val name = json.getString("versionName")
        val size = json.getLong("sizeBytes")
        val hash = json.getString("sha256").lowercase(java.util.Locale.ROOT)
        require(code in 1..Int.MAX_VALUE.toLong() && name.isNotBlank() && name.length <= 80 &&
            size in 1..MaxApkBytes && hash.matches(Regex("[0-9a-f]{64}"))) { "更新清单无效" }
        if (code <= installed().longVersionCode) null
        else StableUpdate(code, name, size, hash, json.optString("notes").take(4000))
    }

    suspend fun download(update: StableUpdate, progress: suspend (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates")
        check(dir.isDirectory || dir.mkdirs()) { "无法创建更新目录" }
        val file = File.createTempFile("doreena-", ".apk", dir)
        try {
            val c = connect(ReleaseBase + "Doreena.apk")
            try {
                c.inputStream.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        var shown = -1
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= update.size) { "更新包大小超出清单" }
                            output.write(buffer, 0, n)
                            val percent = (total * 100 / update.size).toInt()
                            if (percent != shown) { progress(percent); shown = percent }
                        }
                        require(total == update.size) { "更新包下载不完整" }
                    }
                }
            } finally { c.disconnect() }
            verify(file, update)
            file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    @Suppress("DEPRECATION")
    suspend fun verify(file: File, update: StableUpdate) = withContext(Dispatchers.IO) {
        require(file.isFile && file.length() == update.size) { "更新包大小不符" }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        require(hash == update.sha256) { "更新包完整性校验失败" }
        val current = installed()
        val archive = context.packageManager.getPackageArchiveInfo(
            file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES
        ) ?: error("无法解析 APK")
        require(archive.packageName == context.packageName &&
            archive.longVersionCode == update.code &&
            archive.longVersionCode > current.longVersionCode) { "更新版本或包名不匹配" }
        val expected = current.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val actual = archive.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        require(expected.isNotEmpty() && actual == expected) { "更新签名与已安装版本不一致" }
    }
}

@Composable
internal fun DoreenaUpdateSection() {
    val context = LocalContext.current
    val client = remember(context) { UpdateClient(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<StableUpdate?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("手动检查正式版本") }
    var percent by remember { mutableIntStateOf(0) }

    Text("软件更新", color = Color.White, fontSize = 16.sp)
    Text("当前版本：" + remember(client) { client.versionName() }, color = Color.LightGray, fontSize = 12.sp)
    OutlinedButton(enabled = !busy, onClick = {
        scope.launch {
            busy = true
            apk?.delete()
            apk = null
            info = null
            status = "正在检查…"
            try {
                info = client.check()
                status = if (info == null) "当前已是最新正式版本" else "发现新版本"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = "检查失败：" + (e.message?.take(160) ?: "网络错误") }
            finally { busy = false }
        }
    }) { Text("检查更新") }

    info?.let { update ->
        Text("新版本：" + update.name, color = Color.White)
        if (update.notes.isNotBlank()) Text(update.notes, color = Color.LightGray, fontSize = 12.sp)
        if (apk == null) {
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    percent = 0
                    status = "正在下载…"
                    try {
                        apk = client.download(update) { p ->
                            withContext(Dispatchers.Main) { percent = p; status = "正在下载… $p%" }
                        }
                        status = "下载完成，已校验更新包"
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { status = "下载失败：" + (e.message?.take(160) ?: "网络错误") }
                    finally { busy = false }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("下载更新") }
        } else {
            Button(enabled = !busy, onClick = {
                val file = apk ?: return@Button
                scope.launch {
                    busy = true
                    try {
                        client.verify(file, update)
                        if (!context.packageManager.canRequestPackageInstalls()) {
                            status = "请允许 Doreena 安装更新，然后返回点击安装"
                            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + context.packageName)))
                        } else {
                            val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", file)
                            context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "application/vnd.android.package-archive")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                            status = "请在 Android 安装界面确认"
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { status = "安装失败：" + (e.message?.take(160) ?: "无法安装") }
                    finally { busy = false }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("安装更新") }
        }
    }
    if (busy && status.startsWith("正在下载")) {
        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
    }
    Text(status, color = Color.LightGray, fontSize = 12.sp)
    Spacer(Modifier.height(4.dp))
}
