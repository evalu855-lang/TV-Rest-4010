package com.tvrest4010

import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

class TimerService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    private var blackScreen: View? = null
    private lateinit var windowManager: WindowManager

    private val playTime = 40 * 60 * 1000L
    private val restTime = 15 * 60 * 1000L

    private val prefs by lazy {
        getSharedPreferences("TV_REST_STATE", Context.MODE_PRIVATE)
    }

    companion object {
        const val ACTION_BOOT = "com.tvrest4010.ACTION_BOOT"
        const val ACTION_START = "com.tvrest4010.ACTION_START"

        private const val KEY_PHASE = "phase"
        private const val KEY_DEADLINE = "deadline"
        private const val KEY_REMAINING = "remaining"
        private const val KEY_SLEEPING = "sleeping"

        private const val PLAY = "PLAY"
        private const val REST = "REST"
    }

    private var currentPhase = PLAY
    private var sleeping = false
    private var receiverRegistered = false

    private val playRunnable = Runnable {
        if (!sleeping && currentPhase == PLAY) {
            startRest()
        }
    }

    private val restRunnable = Runnable {
        if (!sleeping && currentPhase == REST) {
            startPlay()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> onSleep()
                Intent.ACTION_SCREEN_ON -> onWake()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()

        windowManager =
            getSystemService(Context.WINDOW_SERVICE) as WindowManager

        createNotification()
        registerScreenReceiver()
    }

    private fun registerScreenReceiver() {
        if (receiverRegistered) return

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }

        receiverRegistered = true
    }

    private fun createNotification() {
        val channelId = "tv_rest_channel"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "TV Rest 40/15",
                NotificationManager.IMPORTANCE_LOW
            )

            val manager =
                getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager

            manager.createNotificationChannel(channel)
        }

        val builder: Notification.Builder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, channelId)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }

        val notification = builder
            .setContentTitle("TV Rest 40/15")
            .setContentText("播放40分鐘，休息15分鐘")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .build()

        startForeground(1, notification)
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_START -> startPlay()
            ACTION_BOOT -> restoreAfterBoot()
            else -> restoreState()
        }

        return START_STICKY
    }

    private fun saveState(
        phase: String,
        deadline: Long,
        remaining: Long = 0L,
        isSleeping: Boolean = false
    ) {
        prefs.edit()
            .putString(KEY_PHASE, phase)
            .putLong(KEY_DEADLINE, deadline)
            .putLong(KEY_REMAINING, remaining)
            .putBoolean(KEY_SLEEPING, isSleeping)
            .commit()
    }

    private fun restoreAfterBoot() {
        val phase = prefs.getString(KEY_PHASE, PLAY) ?: PLAY
        val deadline = prefs.getLong(KEY_DEADLINE, 0L)
        val now = System.currentTimeMillis()

        if (phase == REST && deadline > now) {
            currentPhase = REST
            sleeping = false
            resumeRest(deadline)
        } else {
            startPlay()
        }
    }

    private fun restoreState() {
        val phase = prefs.getString(KEY_PHASE, PLAY) ?: PLAY
        val deadline = prefs.getLong(KEY_DEADLINE, 0L)

        if (phase == REST && deadline > System.currentTimeMillis()) {
            currentPhase = REST
            resumeRest(deadline)
        } else {
            startPlay()
        }
    }

    private fun onSleep() {
        if (sleeping) return

        sleeping = true

        val deadline = prefs.getLong(KEY_DEADLINE, 0L)
        val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)

        handler.removeCallbacks(playRunnable)
        handler.removeCallbacks(restRunnable)

        saveState(currentPhase, deadline, remaining, true)

        if (currentPhase == REST) {
            removeBlackScreen()
        }
    }

    private fun onWake() {
        if (!sleeping) return

        sleeping = false

        when (currentPhase) {
            PLAY -> startPlay()

            REST -> {
                val remaining = prefs.getLong(KEY_REMAINING, 0L)
                resumeRest(
                    System.currentTimeMillis() + remaining
                )
            }
        }
    }

    private fun startPlay() {
        handler.removeCallbacks(playRunnable)
        handler.removeCallbacks(restRunnable)

        currentPhase = PLAY
        sleeping = false

        removeBlackScreen()

        val deadline = System.currentTimeMillis() + playTime

        saveState(PLAY, deadline)

        handler.postDelayed(playRunnable, playTime)
    }

    private fun startRest() {
        handler.removeCallbacks(playRunnable)
        handler.removeCallbacks(restRunnable)

        currentPhase = REST
        sleeping = false

        val deadline = System.currentTimeMillis() + restTime

        saveState(REST, deadline)

        showBlackScreen()

        handler.postDelayed(restRunnable, restTime)
    }

    private fun resumeRest(deadline: Long) {
        handler.removeCallbacks(playRunnable)
        handler.removeCallbacks(restRunnable)

        currentPhase = REST

        val remaining = deadline - System.currentTimeMillis()

        if (remaining > 0) {
            saveState(REST, deadline)
            showBlackScreen()
            handler.postDelayed(restRunnable, remaining)
        } else {
            startPlay()
        }
    }

    private fun showBlackScreen() {
        if (blackScreen != null) return

        val view = View(this)
        view.setBackgroundColor(Color.BLACK)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.OPAQUE
        )

        params.gravity = Gravity.TOP or Gravity.START

        try {
            windowManager.addView(view, params)
            blackScreen = view
        } catch (e: Exception) {
            blackScreen = null
        }
    }

    private fun removeBlackScreen() {
        blackScreen?.let {
            try {
                windowManager.removeView(it)
            } catch (e: Exception) {
            }
        }

        blackScreen = null
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)

        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (e: Exception) {
            }
        }

        removeBlackScreen()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }
}
