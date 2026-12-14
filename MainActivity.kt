package com.billing.wifi

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.print.PrintManager
import android.webkit.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Jembatan Android untuk Billing WiFi.
 * Nama method sama persis dengan yang dipanggil index.html (window.Android.*).
 * Printer: Bluetooth klasik (SPP/RFCOMM) + ESC/POS, kertas 58 mm.
 */
class MainActivity : Activity() {

    private lateinit var web: WebView
    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private var pendingPermId: String? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var printWeb: WebView? = null

    companion object {
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val REQ_BT = 11
        private const val REQ_FILE = 12
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.addJavascriptInterface(Bridge(), "Android")
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams
            ): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = cb
                try { startActivityForResult(p.createIntent(), REQ_FILE) }
                catch (e: Exception) { fileCb = null; return false }
                return true
            }
        }
        web.loadUrl("file:///android_asset/index.html")
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == REQ_FILE) {
            fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data))
            fileCb = null
        }
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, r: IntArray) {
        if (req == REQ_BT) {
            val id = pendingPermId ?: return
            pendingPermId = null
            val ok = r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED
            if (!ok) {
                // Dialog izin tidak muncul lagi setelah ditolak: buka pengaturan aplikasi
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            }
            done(id, ok, if (ok) "ok" else "ditolak")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    /** Balas ke JS: window.onNative(id, ok, pesan) */
    private fun done(id: String, ok: Boolean, msg: String) {
        runOnUiThread {
            web.evaluateJavascript(
                "window.onNative(${JSONObject.quote(id)},$ok,${JSONObject.quote(msg)})", null
            )
        }
    }

    private fun btPermitted() =
        Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun ascii(t: String): ByteArray {
        val s = Normalizer.normalize(t, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .map { if (it == '\n' || it.code in 0x20..0x7E) it else '?' }
            .joinToString("")
        return s.toByteArray(Charsets.US_ASCII)
    }

    private fun connect(dev: BluetoothDevice): BluetoothSocket {
        try { adapter?.cancelDiscovery() } catch (_: SecurityException) {}
        var s = dev.createRfcommSocketToServiceRecord(SPP)
        try {
            s.connect()
        } catch (e: Exception) {
            try { s.close() } catch (_: Exception) {}
            // cadangan untuk printer murah yang menolak UUID standar
            s = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                .invoke(dev, 1) as BluetoothSocket
            s.connect()
        }
        return s
    }

    inner class Bridge {
        @JavascriptInterface fun btOn(): Boolean = adapter?.isEnabled == true

        @JavascriptInterface fun btReady(): Boolean = btPermitted()

        @JavascriptInterface fun requestBt(id: String) {
            if (btPermitted()) { done(id, true, "ok"); return }
            pendingPermId = id
            runOnUiThread {
                requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
            }
        }

        @JavascriptInterface fun pairedPrinters(): String {
            val arr = JSONArray()
            try {
                adapter?.bondedDevices?.forEach {
                    arr.put(JSONObject().put("name", it.name ?: "Perangkat").put("address", it.address))
                }
            } catch (_: SecurityException) {}
            return arr.toString()
        }

        @JavascriptInterface fun openBtSettings() {
            runOnUiThread { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        }

        @JavascriptInterface fun printText(id: String, addr: String, text: String) {
            thread {
                var sock: BluetoothSocket? = null
                try {
                    if (adapter?.isEnabled != true) throw Exception("Bluetooth mati")
                    sock = connect(adapter.getRemoteDevice(addr))
                    val out = sock.outputStream
                    val data = byteArrayOf(0x1B, 0x40) + ascii(text) + "\n\n\n\n".toByteArray()
                    var i = 0
                    while (i < data.size) {
                        val n = minOf(512, data.size - i)
                        out.write(data, i, n); out.flush()
                        i += n
                        Thread.sleep(20)
                    }
                    Thread.sleep(600) // beri waktu printer menyelesaikan buffer
                    done(id, true, "ok")
                } catch (e: SecurityException) {
                    done(id, false, "izin Bluetooth: " + (e.message ?: "ditolak sistem"))
                } catch (e: Exception) {
                    done(id, false, "printer tidak terhubung (nyalakan, dekatkan, pastikan sudah dipasangkan)")
                } finally {
                    try { sock?.close() } catch (_: Exception) {}
                }
            }
        }

        @JavascriptInterface fun printHtml(title: String, html: String) {
            runOnUiThread {
                val w = WebView(this@MainActivity)
                printWeb = w
                w.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView, url: String?) {
                        val pm = getSystemService(PRINT_SERVICE) as PrintManager
                        pm.print(title, v.createPrintDocumentAdapter(title), null)
                    }
                }
                w.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        }

        @JavascriptInterface fun saveFile(id: String, name: String, mime: String, data: String) {
            thread {
                try {
                    val v = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                        ?: throw Exception("gagal")
                    contentResolver.openOutputStream(uri)!!.use { it.write(data.toByteArray(Charsets.UTF_8)) }
                    done(id, true, "ok")
                } catch (e: Exception) {
                    done(id, false, "gagal menyimpan")
                }
            }
        }

        @JavascriptInterface fun setStatusColor(c: String) {
            runOnUiThread {
                try { window.statusBarColor = Color.parseColor(c) } catch (_: Exception) {}
            }
        }
    }
}
