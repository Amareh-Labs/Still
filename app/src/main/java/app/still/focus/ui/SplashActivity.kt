package app.still.focus.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import androidx.appcompat.app.AppCompatActivity
import app.still.focus.data.AppRepository
import app.still.focus.databinding.ActivitySplashBinding

@SuppressLint("CustomSplashScreen")
class SplashActivity : AppCompatActivity() {

    private lateinit var b: ActivitySplashBinding
    private val handler = Handler(Looper.getMainLooper())
    private var navigated = false
    private val smoothEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(b.root)

        startBrandSequence()
    }

    private fun startBrandSequence() {
        val dp = resources.displayMetrics.density

        // Phase 1: Amareh Labs mark + split-word glide ("AMAREH" <- | -> "LABS")
        b.imgAmarehLogo.scaleX = 0.88f
        b.imgAmarehLogo.scaleY = 0.88f
        b.imgAmarehLogo.translationY = 8f * dp
        b.imgAmarehLogo.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(480L)
            .setInterpolator(smoothEase)
            .start()

        b.txtAmarehLeft.translationX = -18f * dp
        b.txtAmarehLeft.animate()
            .alpha(1f)
            .translationX(0f)
            .setStartDelay(120L)
            .setDuration(520L)
            .setInterpolator(smoothEase)
            .start()

        b.txtAmarehRight.translationX = 18f * dp
        b.txtAmarehRight.animate()
            .alpha(1f)
            .translationX(0f)
            .setStartDelay(160L)
            .setDuration(520L)
            .setInterpolator(smoothEase)
            .start()

        b.txtAmarehSub.animate()
            .alpha(1f)
            .setStartDelay(320L)
            .setDuration(380L)
            .start()

        // Phase 2: Transition smoothly to Still + thin editorial fill bar
        handler.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            b.groupAmareh.animate()
                .alpha(0f)
                .translationY(-10f * dp)
                .setDuration(300L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction { b.groupAmareh.visibility = View.GONE }
                .start()

            b.groupStill.visibility = View.VISIBLE
            b.groupStill.translationY = 14f * dp
            b.groupStill.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(140L)
                .setDuration(460L)
                .setInterpolator(smoothEase)
                .start()

            b.txtSplashFooter.animate()
                .alpha(1f)
                .setStartDelay(280L)
                .setDuration(400L)
                .start()

            // Fill minimal loading bar smoothly
            b.loadingTrack.post {
                val targetW = b.loadingTrack.width
                if (targetW > 0) {
                    ValueAnimator.ofInt(0, targetW).apply {
                        duration = 820L
                        startDelay = 200L
                        interpolator = smoothEase
                        addUpdateListener { anim ->
                            val lp = b.loadingFill.layoutParams
                            lp.width = anim.animatedValue as Int
                            b.loadingFill.layoutParams = lp
                        }
                        start()
                    }
                }
            }
        }, 1050L)

        // Phase 3: Enter app cleanly
        handler.postDelayed({
            navigateNext()
        }, 2250L)
    }

    private fun navigateNext() {
        if (navigated || isFinishing || isDestroyed) return
        navigated = true
        val done = AppRepository.get(this).getShieldState().onboardingDone
        val next = if (done) MainActivity::class.java else OnboardingActivity::class.java
        startActivity(Intent(this, next))
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
