package com.hmu.muye.ui.scan

import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.fengkao.timetable.R
import com.journeyapps.barcodescanner.CaptureManager
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/**
 * 竖屏全屏二维码扫描页。
 *
 * 替代 zxing-android-embedded 默认的横屏 CaptureActivity，避免全屏竖向拉伸畸变，
 * 并统一提供返回键与手电筒开关。
 */
class PortraitCaptureActivity : ComponentActivity() {

    private lateinit var capture: CaptureManager
    private lateinit var barcodeScannerView: DecoratedBarcodeView
    private var torchOn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_portrait_capture)

        barcodeScannerView = findViewById(R.id.barcode_scanner)
        val topBar = findViewById<View>(R.id.top_bar)
        ViewCompat.setOnApplyWindowInsetsListener(topBar) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(v.paddingLeft, top + dp(10), v.paddingRight, dp(12))
            insets
        }

        val prompt = intent.getStringExtra("PROMPT_MESSAGE")?.takeIf { it.isNotBlank() }
        if (prompt != null) {
            findViewById<TextView>(R.id.tv_scan_title).text = prompt
        }

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }

        val torchBtn = findViewById<TextView>(R.id.btn_torch)
        val hasFlash = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
        if (!hasFlash) {
            torchBtn.visibility = View.INVISIBLE
        } else {
            torchBtn.setOnClickListener {
                torchOn = !torchOn
                if (torchOn) {
                    barcodeScannerView.setTorchOn()
                    torchBtn.text = "关灯"
                } else {
                    barcodeScannerView.setTorchOff()
                    torchBtn.text = "手电筒"
                }
            }
        }

        capture = CaptureManager(this, barcodeScannerView)
        capture.initializeFromIntent(intent, savedInstanceState)
        capture.decode()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        capture.onResume()
    }

    override fun onPause() {
        super.onPause()
        capture.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        capture.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        capture.onSaveInstanceState(outState)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        capture.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return barcodeScannerView.onKeyDown(keyCode, event) || super.onKeyDown(keyCode, event)
    }
}
