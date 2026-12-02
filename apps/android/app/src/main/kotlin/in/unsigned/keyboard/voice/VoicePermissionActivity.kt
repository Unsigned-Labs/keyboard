package `in`.unsigned.keyboard.voice

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

/**
 * An input method cannot show the runtime permission prompt itself, so the mic key opens this
 * translucent activity. It only asks; recording starts when the user taps the mic again in the
 * same field. After a permanent denial Android shows no prompt, so app settings are opened.
 */
class VoicePermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { finish(); return }
        if (savedInstanceState == null) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when {
            granted -> Toast.makeText(this, "Microphone allowed. Tap the mic key to speak.", Toast.LENGTH_LONG).show()
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) -> {
                Toast.makeText(this, "Allow Microphone in app permissions to use voice typing.", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            else -> Toast.makeText(this, "Voice typing needs microphone access.", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    private companion object { const val REQUEST = 7 }
}
