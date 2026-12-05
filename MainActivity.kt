package com.example.gamemonitor

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // لازم إذن "العرض فوق التطبيقات"
        if (!Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            Toast.makeText(this, "فعّل الإذن ثم افتح التطبيق تاني", Toast.LENGTH_LONG).show()
        } else {
            startForegroundService(Intent(this, OverlayService::class.java))
            Toast.makeText(this, "المراقب شغال، افتح اللعبة", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
