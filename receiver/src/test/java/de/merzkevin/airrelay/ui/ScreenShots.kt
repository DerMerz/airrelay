/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.ui

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import de.merzkevin.airrelay.BuildConfig
import de.merzkevin.airrelay.MainActivity
import de.merzkevin.airrelay.ReceiverService
import de.merzkevin.airrelay.billing.StoreClient
import de.merzkevin.airrelay.billing.Subscriptions
import de.merzkevin.airrelay.core.LicenseGate
import de.merzkevin.airrelay.core.ReceiverState
import de.merzkevin.airrelay.core.ServerStatus
import de.merzkevin.airrelay.core.Skus
import de.merzkevin.airrelay.core.SubscriptionStatus
import de.merzkevin.airrelay.core.TrialDecision
import de.merzkevin.airrelay.core.UsagePrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowInstrumentation
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Pictures for the human eye, plus the focus each one must show: the lock screen after 15 minutes and the rating
 * request, at 1080p and 720p, in German, French and Japanese. Runs only when
 * AIRRELAY_SHOT_DIR names a folder (skipped in every normal test run).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreenShots {

    private val dir = System.getenv("AIRRELAY_SHOT_DIR")?.let { File(it) }
    private val opened = ArrayList<ActivityController<MainActivity>>()
    private val app get() = RuntimeEnvironment.getApplication()

    private val fakeStore = object : StoreClient {
        override fun start(context: Context, listener: StoreClient.Listener) = Unit
        override fun requestUserData() = Unit
        override fun requestProducts(skus: Set<String>) = Unit
        override fun requestReceipts(reset: Boolean) = Unit
        override fun purchase(sku: String) = Unit
        override fun notifyFulfillment(receiptId: String) = Unit
    }

    @After fun close() {
        for (c in opened) c.pause().stop().destroy()
        if (dir != null) ShadowInstrumentation.getInstrumentation().setInTouchMode(true)
        LicenseGate.trialLock = null
        LicenseGate.freeSinceMs = -1
    }

    private class Out(val name: String, val qualifier: String, val w: Int, val h: Int)
    private val outs = listOf(Out("1080p", "w960dp-h540dp-xhdpi", 1920, 1080), Out("720p", "w960dp-h540dp-tvdpi", 1280, 720))

    private fun open(lang: String, out: Out, fontScale: Float = 1f): MainActivity {
        RuntimeEnvironment.setQualifiers("+$lang-${out.qualifier}")
        RuntimeEnvironment.setFontScale(fontScale)
        Subscriptions.init(app, fakeStore)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, ReceiverService::class.java))
        val c = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        opened += c
        return c.get()
    }

    private fun layout(root: View, w: Int, h: Int, exact: Boolean) {
        val mode = if (exact) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST
        root.measure(View.MeasureSpec.makeMeasureSpec(w, mode), View.MeasureSpec.makeMeasureSpec(h, mode))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun screen(a: MainActivity, out: Out): Bitmap {
        ShadowLooper.idleMainLooper()
        val decor = a.window.decorView
        layout(decor, out.w, out.h, true)
        ShadowLooper.idleMainLooper()
        layout(decor, out.w, out.h, true)
        val bmp = Bitmap.createBitmap(out.w, out.h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        return bmp
    }

    /** Which control has the focus, and whether the window is in touch mode (no focus drawn then). */
    private fun focusOf(root: View): String = (root.findFocus()?.let {
        if (it.id == View.NO_ID) it.javaClass.simpleName else it.resources.getResourceEntryName(it.id)
    } ?: "none") + " touchMode=" + root.isInTouchMode
    private val focusLog = StringBuilder()

    private fun save(bmp: Bitmap, name: String) {
        dir!!.mkdirs()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val waiting = ReceiverState(server = ServerStatus.RUNNING, name = "Wohnzimmer Fire TV Stick 4K", ip = "192.168.178.20", port = 7000)

    private fun expired(lang: String) = Subscriptions.debugSet(SubscriptionStatus.EXPIRED, null, false,
        if (lang == "de") mapOf(Skus.YEARLY to "14,99 €", Skus.MONTHLY to "2,49 €") else mapOf(Skus.YEARLY to "€14.99", Skus.MONTHLY to "€2.49"),
        mapOf(Skus.YEARLY to "Weekly", Skus.MONTHLY to "Weekly"))

    @Test
    fun render() {
        assumeTrue("set AIRRELAY_SHOT_DIR to render", dir != null)
        // a Fire TV has no touch screen and never is in touch mode: the focus is drawn as on the TV
        ShadowInstrumentation.getInstrumentation().setInTouchMode(false)
        val flavor = BuildConfig.FLAVOR
        for (lang in listOf("de", "fr", "ja")) for (out in outs) {
            // lock screen after 15 minutes, one free transfer used, an iPhone came back by itself
            expired(lang)
            LicenseGate.trialUsed = 1
            LicenseGate.trialLock = TrialDecision.TIME_UP
            Subscriptions.onSenderRefused()
            var a = open(lang, out)
            ShadowLooper.idleMainLooper()
            a.onStateChanged(waiting)
            save(screen(a, out), "$flavor-$lang-${out.name}-gesperrt")
            focusLog.append("$flavor-$lang-${out.name}-gesperrt: ${focusOf(a.window.decorView)}\n")
            assertEquals("gesperrt $lang ${out.name}", "trial_continue touchMode=false", focusOf(a.window.decorView))
            // Nachprüfung 10.12., Befund 2: refused while free transfers are left (nothing could be stored)
            expired(lang)
            LicenseGate.trialUsed = 1
            LicenseGate.trialLock = null
            Subscriptions.onSenderRefused()
            a = open(lang, out)
            ShadowLooper.idleMainLooper()
            a.onStateChanged(waiting)
            save(screen(a, out), "$flavor-$lang-${out.name}-nichtgestartet")
            focusLog.append("$flavor-$lang-${out.name}-nichtgestartet: ${focusOf(a.window.decorView)}\n")
            // waiting with no free transfer used yet: the offer sentence while free transfers are left
            expired(lang)
            LicenseGate.trialUsed = 0
            LicenseGate.trialLock = null
            a = open(lang, out)
            a.onStateChanged(waiting)
            save(screen(a, out), "$flavor-$lang-${out.name}-warten")
            focusLog.append("$flavor-$lang-${out.name}-warten: ${focusOf(a.window.decorView)}\n")
            assertEquals("warten $lang ${out.name}", "option_yearly touchMode=false", focusOf(a.window.decorView))
            // the rating request over the waiting screen
            Subscriptions.debugSet(SubscriptionStatus.ACTIVE, null, false, null, null)
            app.getSharedPreferences(UsagePrefs.FILE, Context.MODE_PRIVATE).edit()
                .putInt(UsagePrefs.KEY_RATING_SUCCESS_DAYS, 5).putBoolean(UsagePrefs.KEY_RATING_DONE, false)
                .putInt(UsagePrefs.KEY_RATING_LATER_COUNT, 0).putLong(UsagePrefs.KEY_RATING_LATER_DAY, -1).commit()
            ShadowDialog.reset()
            a = open(lang, out)
            a.onStateChanged(waiting.copy(connections = 1, audioSession = true))
            a.onStateChanged(waiting)
            ShadowLooper.idleMainLooper()
            val d = ShadowDialog.getLatestDialog() ?: error("no rating dialog in $lang ${out.name}")
            val bg = screen(a, out)
            val c = Canvas(bg)
            c.drawColor(Color.argb((0.75f * 255).toInt(), 0, 0, 0))
            val dv = d.window!!.decorView
            layout(dv, out.w, out.h, false)
            ShadowLooper.idleMainLooper()
            layout(dv, out.w, out.h, false)
            c.save()
            c.translate(((out.w - dv.measuredWidth) / 2).toFloat(), ((out.h - dv.measuredHeight) / 2).toFloat())
            dv.draw(c)
            c.restore()
            save(bg, "$flavor-$lang-${out.name}-bewertung")
            focusLog.append("$flavor-$lang-${out.name}-bewertung: ${focusOf(dv)}\n")
            assertEquals("bewertung $lang ${out.name}", "rating_button_yes touchMode=false", focusOf(dv))
            d.dismiss()
        }
        File(dir, "$flavor-fokus.txt").writeText(focusLog.toString())
    }
}
