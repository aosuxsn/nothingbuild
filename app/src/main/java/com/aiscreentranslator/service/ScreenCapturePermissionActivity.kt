package com.aiscreentranslator.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.aiscreentranslator.domain.model.CaptureMode

/**
 * Transparent trampoline Activity used to obtain a fresh single-use MediaProjection
 * permission token (required on Android 14/15/16 whenever starting or restarting screen capture).
 */
class ScreenCapturePermissionActivity : ComponentActivity() {

    private var requestedMode: CaptureMode = CaptureMode.INSTANT

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenTranslatorForegroundService.startWithProjection(
                context = this,
                resultCode = result.resultCode,
                projectionData = data,
                mode = requestedMode
            )
        } else {
            Toast.makeText(
                this,
                "ไม่ได้รับอนุญาตให้จับภาพหน้าจอ ระบบจะไม่เริ่มการทำงาน",
                Toast.LENGTH_LONG
            ).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val modeName = intent.getStringExtra(EXTRA_CAPTURE_MODE)
        requestedMode = runCatching { CaptureMode.valueOf(modeName ?: "") }.getOrDefault(CaptureMode.INSTANT)

        if (!PermissionHelper.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "กรุณาอนุญาตสิทธิ์แสดงหน้าต่างลอย (Display over other apps) ก่อนเริ่มแปล",
                Toast.LENGTH_LONG
            ).show()
            startActivity(PermissionHelper.createOverlayPermissionIntent(this))
            finish()
            return
        }

        captureLauncher.launch(PermissionHelper.createScreenCaptureIntent(this))
    }

    companion object {
        private const val EXTRA_CAPTURE_MODE = "extra_capture_mode"

        fun launch(context: Context, mode: CaptureMode) {
            val intent = Intent(context, ScreenCapturePermissionActivity::class.java).apply {
                putExtra(EXTRA_CAPTURE_MODE, mode.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
