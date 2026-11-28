package com.visionit.watermark

import android.animation.ObjectAnimator
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.visionit.watermark.databinding.ActivitySplashBinding
import com.visionit.watermark.util.ThemePrefs

class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding
    private val handler = Handler(Looper.getMainLooper())
    private val launchRunnable = Runnable {
        startActivity(Intent(this, MainActivity::class.java))
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemePrefs.applySavedTheme(this)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Apply Raleway Bold font to splash title
        try {
            binding.tvSplashTitle.typeface = Typeface.createFromAsset(assets, "fonts/Raleway-Bold.ttf")
        } catch (_: Exception) {
        }

        // Fast, smooth line bar animation (750ms) so app opens almost instantly!
        ObjectAnimator.ofInt(binding.splashProgress, "progress", 0, 100).apply {
            duration = 720L
            interpolator = DecelerateInterpolator()
            start()
        }

        handler.postDelayed(launchRunnable, 760L)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(launchRunnable)
    }
}
