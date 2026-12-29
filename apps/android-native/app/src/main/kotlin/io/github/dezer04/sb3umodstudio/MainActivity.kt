package io.github.dezer04.sb3umodstudio

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import io.github.dezer04.sb3umodstudio.ui.LocalViewer
import io.github.dezer04.sb3umodstudio.ui.Section
import io.github.dezer04.sb3umodstudio.ui.StudioApp
import io.github.dezer04.sb3umodstudio.ui.StudioTheme

class MainActivity : ComponentActivity(), Host {
    private val vm: StudioViewModel by viewModels()

    // the system pickers (Storage Access Framework): one request at a time
    private var onDoc: ((Uri?) -> Unit)? = null
    private var onTree: ((Uri?) -> Unit)? = null
    private var onSave: ((Uri?) -> Unit)? = null
    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u -> onDoc?.invoke(u); onDoc = null }
    private val openTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> onTree?.invoke(u); onTree = null }
    private val savePng = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { u -> onSave?.invoke(u); onSave = null }
    private val saveZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u -> onSave?.invoke(u); onSave = null }
    private val saveGlb = registerForActivityResult(ActivityResultContracts.CreateDocument("model/gltf-binary")) { u -> onSave?.invoke(u); onSave = null }
    private val saveBin = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> onSave?.invoke(u); onSave = null }

    // the microphone, asked for when "Rekam" is pressed
    private var onMic: ((Boolean, Boolean) -> Unit)? = null
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> onMic?.invoke(ok, shouldShowRequestPermissionRationale(MIC)); onMic = null }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        vm.host = this
        val ui = vm.ui
        setContent {
            // the system bars' icons follow the studio's theme (it can differ from the phone's: "terang" / "gelap")
            val dark = when (ui.theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
            DisposableEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            StudioTheme(ui.theme) {
                CompositionLocalProvider(LocalViewer provides { m ->
                    AndroidView(factory = { vm.viewer().also { v -> (v.parent as? ViewGroup)?.removeView(v) } }, modifier = m)
                }) {
                    StudioApp(ui, vm)
                }
                BackHandler {
                    when {
                        ui.confirm != null -> ui.confirm = null
                        ui.drawerOpen -> ui.drawerOpen = false
                        ui.atDetail != null -> vm.atClose()
                        ui.section == Section.CHARS && ui.light != null -> vm.closeLight()
                        ui.section == Section.CHARS && ui.imp != null -> vm.cancelImport()
                        ui.section == Section.CHARS && ui.panelTab == "efek" && ui.fx.open != null -> vm.effects.close()
                        ui.section == Section.CHARS && ui.panelTab == "suara" && ui.snd.open != null -> vm.sound.close()
                        ui.section == Section.MAKER && ui.maker.d != null -> vm.maker.home()
                        ui.section == Section.MAKER || ui.section == Section.ALLTEX || ui.section == Section.MOD || (ui.section == Section.START && ui.hasGame) -> vm.go(Section.CHARS)
                        else -> vm.confirmExit { finish() }
                    }
                }
            }
        }
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    /** "open with" / share of a .sb3umod (Buka .sb3umod) */
    private fun handleIntent(i: Intent?) {
        val u: Uri? = when (i?.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") (i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            else -> null
        }
        if (u != null) vm.openPackageUri(u)
    }

    /** nothing plays and nothing records behind another app or a dark screen */
    override fun onStop() { vm.away(); super.onStop() }
    override fun onDestroy() { if (vm.host === this) vm.host = null; super.onDestroy() }

    // hardware keyboards: Ctrl+Z / Ctrl+Y (Ctrl+Shift+Z), Alt+1..3
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) {
            if (e.isCtrlPressed && !e.isAltPressed) when (e.keyCode) {
                KeyEvent.KEYCODE_Z -> { if (e.isShiftPressed) vm.redo() else vm.undo(); return true }
                KeyEvent.KEYCODE_Y -> { vm.redo(); return true }
            }
            if (e.isAltPressed) when (e.keyCode) {
                KeyEvent.KEYCODE_1 -> { vm.go(Section.CHARS); return true }
                KeyEvent.KEYCODE_2 -> { vm.go(Section.ALLTEX); return true }
                KeyEvent.KEYCODE_3 -> { vm.go(Section.MOD); return true }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    // ---------------------------------------------------------------------------------------------- Host
    override fun openDocument(mimes: Array<String>, cb: (Uri?) -> Unit) { onDoc = cb; launch { openDoc.launch(mimes) } }
    override fun openTree(cb: (Uri?) -> Unit) { onTree = cb; launch { openTree.launch(null) } }
    override fun createDocument(name: String, mime: String, cb: (Uri?) -> Unit) {
        onSave = cb
        launch { when (mime) { "image/png" -> savePng.launch(name); "application/zip" -> saveZip.launch(name); "model/gltf-binary" -> saveGlb.launch(name); else -> saveBin.launch(name) } }
    }
    override fun openUrl(url: String) { launch { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
    override fun hasMicrophone() = ContextCompat.checkSelfPermission(this, MIC) == PackageManager.PERMISSION_GRANTED
    override fun askMicrophone(cb: (Boolean, Boolean) -> Unit) { if (hasMicrophone()) cb(true, true) else { onMic = cb; askMic.launch(MIC) } }
    override fun openAppSettings() { launch { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) } }
    private fun launch(f: () -> Unit) {
        try { f() } catch (e: ActivityNotFoundException) { vm.toast("Tidak ada aplikasi untuk membuka ini di HP.", err = true) }
    }

    private companion object { const val MIC = android.Manifest.permission.RECORD_AUDIO }
}
