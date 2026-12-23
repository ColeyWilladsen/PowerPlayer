package com.powerplayer.android

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.util.TypedValue

class MainActivity : Activity() {
    private lateinit var accessStatus: TextView
    private lateinit var accessButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }
        val title = TextView(this).apply {
            text = getString(R.string.welcome_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val message = TextView(this).apply {
            text = getString(R.string.welcome_message)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(12), 0, dp(24))
        }
        accessStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
        accessButton = Button(this).apply {
            setOnClickListener { requestMissingPermissions() }
        }

        content.addView(title, matchWidth())
        content.addView(message, matchWidth())
        content.addView(accessStatus, matchWidth())
        content.addView(accessButton, matchWidth())
        setContentView(content)
        updatePermissionStatus()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatus()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS) updatePermissionStatus()
    }

    private fun updatePermissionStatus() {
        val hasAudioAccess = checkSelfPermission(audioPermission()) == PackageManager.PERMISSION_GRANTED
        accessStatus.setText(
            if (hasAudioAccess) R.string.audio_access_granted else R.string.audio_access_needed,
        )
        accessButton.isEnabled = !hasAudioAccess
        accessButton.setText(
            if (hasAudioAccess) R.string.audio_access_granted else R.string.grant_audio_access,
        )
    }

    private fun requestMissingPermissions() {
        val permissions = buildList {
            if (checkSelfPermission(audioPermission()) != PackageManager.PERMISSION_GRANTED) {
                add(audioPermission())
            }
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (permissions.isNotEmpty()) {
            requestPermissions(permissions.toTypedArray(), REQUEST_PERMISSIONS)
        }
    }

    private fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private companion object {
        const val REQUEST_PERMISSIONS = 100
    }
}
