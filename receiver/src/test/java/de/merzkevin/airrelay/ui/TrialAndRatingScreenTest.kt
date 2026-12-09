/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.ui

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import de.merzkevin.airrelay.MainActivity
import de.merzkevin.airrelay.R
import de.merzkevin.airrelay.ReceiverService
import de.merzkevin.airrelay.billing.StoreClient
import de.merzkevin.airrelay.billing.Subscriptions
import de.merzkevin.airrelay.core.Access
import de.merzkevin.airrelay.core.FreeTrialRules
import de.merzkevin.airrelay.core.LicenseGate
import de.merzkevin.airrelay.core.ReceiverState
import de.merzkevin.airrelay.core.ServerStatus
import de.merzkevin.airrelay.core.Size
import de.merzkevin.airrelay.core.Skus
import de.merzkevin.airrelay.core.SubscriptionStatus
import de.merzkevin.airrelay.core.TrialDecision
import de.merzkevin.airrelay.core.UsagePrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * What a viewer can do with the free trial and the rating request on the TV, in German
 * (T-AIRRELAY-GRATISPROBE, T-AIRRELAY-BEWERTUNG, Prüfer N3, N5, N7). Fit in every language is
 * ScreenFitTest's job; the logic behind it is FreeTrialSessionTest and RatingPromptTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "de-w960dp-h540dp-xhdpi")
class TrialAndRatingScreenTest {

    private val fakeStore = object : StoreClient {
        override fun start(context: Context, listener: StoreClient.Listener) = Unit
        override fun requestUserData() = Unit
        override fun requestProducts(skus: Set<String>) = Unit
        override fun requestReceipts(reset: Boolean) = Unit
        override fun purchase(sku: String) = Unit
        override fun notifyFulfillment(receiptId: String) = Unit
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val saved = arrayOf<Any?>(LicenseGate.trialUsed, LicenseGate.freeSinceMs, LicenseGate.trialLock)

    @Before fun setUp() {
        Subscriptions.init(app, fakeStore)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, ReceiverService::class.java))
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        LicenseGate.freeSinceMs = -1
        LicenseGate.trialLock = null
    }

    private val opened = ArrayList<ActivityController<MainActivity>>()

    @After fun restore() {
        // every activity goes, so none of them answers a later subscription change
        for (c in opened) c.pause().stop().destroy()
        LicenseGate.trialUsed = saved[0] as Int
        LicenseGate.freeSinceMs = saved[1] as Long
        LicenseGate.trialLock = saved[2] as TrialDecision?
    }

    private fun expired() = Subscriptions.debugSet(SubscriptionStatus.EXPIRED, null, false,
        mapOf(Skus.YEARLY to "14,99 €", Skus.MONTHLY to "2,49 €"), mapOf(Skus.YEARLY to "Weekly", Skus.MONTHLY to "Weekly"))

    private fun active() = Subscriptions.debugSet(SubscriptionStatus.ACTIVE, null, false, null, null)

    private fun open(): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().also { opened += it }

    /** Lays the window out at 1920x1080 as the TV does (Robolectric does not on its own); the
     *  picture screen sizes its picture only once the frame has a size. */
    private fun settle(a: MainActivity) {
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 1920, 1080)
        ShadowLooper.idleMainLooper()
    }

    private fun waiting() = ReceiverState(server = ServerStatus.RUNNING, name = "Fire TV", ip = "192.168.178.20", port = 7000)

    private fun mirroring(warning: Boolean = false) = waiting().copy(connections = 1, mirroring = true, firstFrameShown = true,
        videoSize = Size(1920, 1080), trialWarning = warning)

    private fun MainActivity.shown(id: Int) = findViewById<View>(id).visibility == View.VISIBLE
    private fun MainActivity.text(id: Int) = findViewById<TextView>(id).text.toString()

    // ---- free trial on screen ----

    /** Prüfer N5: while free transfers are left, the offer is there to take (as in 0.1.7), with the counter. */
    @Test
    fun theOfferAndTheCounterAreThereWhileFreeTransfersAreLeft() {
        expired()
        for ((used, line) in listOf(0 to "Noch 3 Gratis-Übertragungen", 1 to "Noch 2 Gratis-Übertragungen", 2 to "Noch 1 Gratis-Übertragung")) {
            LicenseGate.trialUsed = used
            val a = open().get()
            a.onStateChanged(waiting())
            assertTrue("used=$used: offer box", a.shown(R.id.offer_box))
            assertTrue("used=$used: the terms to buy", a.shown(R.id.offer_actions) && a.shown(R.id.option_yearly))
            assertTrue("used=$used: the yearly term has the focus", a.findViewById<View>(R.id.option_yearly).isFocused)
            assertTrue("used=$used: counter", a.shown(R.id.trial_counter))
            assertEquals(line, a.text(R.id.trial_counter))
            assertTrue("used=$used: the how-to stays", a.shown(R.id.steps_block))
            assertEquals("used=$used: the counter takes the big name's place", false, a.shown(R.id.title_text))
            assertTrue("used=$used: step 3 names the TV", a.text(R.id.step3).contains("Fire TV"))
            assertEquals("no attempt line before anything happened", false, a.shown(R.id.attempt_text))
        }
    }

    /** While a purchase answers in the box the how-to steps aside, and the name comes back. */
    @Test
    fun aPurchaseMessageWithFreeTransfersLeftShowsTheNameInsteadOfTheHowTo() {
        expired()
        LicenseGate.trialUsed = 2
        Subscriptions.debugMessage(de.merzkevin.airrelay.core.OfferMessage.PURCHASE_CANCELLED)
        val a = open().get()
        a.onStateChanged(waiting())
        assertEquals("Der Kauf wurde abgebrochen. Es wurde nichts berechnet.", a.text(R.id.offer_message))
        assertEquals("Noch 1 Gratis-Übertragung", a.text(R.id.trial_counter))
        assertEquals(false, a.shown(R.id.steps_block))
        assertTrue(a.shown(R.id.title_text))
        assertEquals("Fire TV", a.text(R.id.title_text))
        Subscriptions.debugMessage(de.merzkevin.airrelay.core.OfferMessage.NONE)
    }

    @Test
    fun aRunningFreeTransferShowsThePictureAndTheWarningInItsLastMinute() {
        expired()
        LicenseGate.trialUsed = 1
        LicenseGate.freeSinceMs = 1L
        val a = open().get()
        a.onStateChanged(mirroring())
        settle(a)
        assertTrue(a.shown(R.id.video_frame))
        assertEquals(false, a.shown(R.id.trial_warning))
        a.onStateChanged(mirroring(warning = true))
        assertTrue(a.shown(R.id.trial_warning))
        assertEquals("Die Gratis-Übertragung endet in 1 Minute.", a.text(R.id.trial_warning))
    }

    @Test
    fun afterTheLastFreeTransferTheReasonStandsAboveTheOffer() {
        expired()
        for ((lock, line) in listOf(TrialDecision.TIME_UP to "Die Gratis-Übertragung ist nach 15 Minuten beendet.",
                TrialDecision.USED_UP to "Du hast alle Gratis-Übertragungen genutzt.")) {
            LicenseGate.trialUsed = FreeTrialRules.FREE_TRANSFERS
            LicenseGate.trialLock = lock
            val a = open().get()
            a.onStateChanged(waiting())
            assertTrue(a.shown(R.id.attempt_text))
            assertEquals(line, a.text(R.id.attempt_text))
            assertEquals("none left: no counter", false, a.shown(R.id.trial_counter))
            assertTrue(a.shown(R.id.offer_actions))
            assertEquals("the how-to gives the offer its room", false, a.shown(R.id.steps_block))
        }
    }

    /** Prüfer N7: a subscriber whose confirmation is overdue reads why, not "all free transfers used". */
    @Test
    fun anOverdueSubscriberReadsTheConfirmationNotTheTrial() {
        Subscriptions.debugSet(SubscriptionStatus.ACTIVE, 4L * 24 * 60 * 60 * 1000, true, null, null)
        assertEquals(Access.CONFIRMATION_OVERDUE, Subscriptions.access)
        LicenseGate.trialUsed = FreeTrialRules.FREE_TRANSFERS
        LicenseGate.trialLock = TrialDecision.USED_UP
        val a = open().get()
        a.onStateChanged(waiting())
        assertEquals("Dein Abo muss bestätigt werden", a.text(R.id.offer_headline))
        assertEquals(false, a.shown(R.id.attempt_text))
        Subscriptions.onSenderRefused()
        ShadowLooper.idleMainLooper()
        a.onStateChanged(waiting())
        assertTrue(a.text(R.id.attempt_text), a.text(R.id.attempt_text).startsWith("Ein iPhone oder iPad wollte gerade"))
    }

    @Test
    fun aSubscriberSeesNoCounterAndNoOffer() {
        active()
        LicenseGate.trialUsed = 0
        val a = open().get()
        a.onStateChanged(waiting())
        assertEquals(false, a.shown(R.id.trial_counter))
        assertEquals(false, a.shown(R.id.offer_box))
        assertTrue(a.shown(R.id.status_label))
    }

    // ---- rating request ----

    private fun prefs() = app.getSharedPreferences(UsagePrefs.FILE, Context.MODE_PRIVATE)

    private fun successDays(n: Int) = prefs().edit().putInt(UsagePrefs.KEY_RATING_SUCCESS_DAYS, n).commit()

    private fun latestDialog(): AlertDialog? = ShadowAlertDialog.getLatestAlertDialog() as AlertDialog?

    /** A transfer ends: mirroring, then the waiting screen. */
    private fun transferEnds(a: MainActivity) {
        a.onStateChanged(mirroring())
        a.onStateChanged(waiting())
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun theRatingDialogComesAfterATransferEndsOnTheFifthDay() {
        active()
        successDays(4)
        val a = open().get()
        transferEnds(a)
        assertNull("four days: not yet", latestDialog()?.takeIf { it.isShowing })
        successDays(5)
        transferEnds(a)
        val d = latestDialog()
        assertNotNull("five days: asked", d)
        assertTrue(d!!.isShowing)
        val title = shadowOf(d).title.toString()
        assertEquals("Gefällt dir AirRelay?", title)
        // sound only ends the same way
        d.dismiss()
        ShadowAlertDialog.reset()
        a.onStateChanged(waiting().copy(connections = 1, audioSession = true))
        a.onStateChanged(waiting())
        assertTrue("after sound only: asked", latestDialog()?.isShowing == true)
    }

    @Test
    fun withoutSubscriptionNobodyIsAsked() {
        expired()
        LicenseGate.trialUsed = 0
        LicenseGate.freeSinceMs = 1L
        successDays(9)
        val a = open().get()
        a.onStateChanged(mirroring())
        LicenseGate.freeSinceMs = -1
        a.onStateChanged(waiting())
        assertNull(latestDialog()?.takeIf { it.isShowing })
    }

    private fun askedDialog(): AlertDialog {
        ShadowAlertDialog.reset()
        active()
        successDays(5)
        val a = open().get()
        transferEnds(a)
        return latestDialog()!!.also { assertTrue(it.isShowing) }
    }

    /** The remote: "Rate now" has the focus, Left reaches "No thanks" and "Later", all three are buttons that work. */
    @Test
    fun theRemoteReachesEveryButtonOfTheRatingDialog() {
        val d = askedDialog()
        val yes = d.getButton(AlertDialog.BUTTON_POSITIVE)
        val no = d.getButton(AlertDialog.BUTTON_NEGATIVE)
        val later = d.getButton(AlertDialog.BUTTON_NEUTRAL)
        assertEquals("Jetzt bewerten", yes.text.toString())
        assertEquals("Nein danke", no.text.toString())
        assertEquals("Später", later.text.toString())
        for (b in listOf(yes, no, later)) {
            assertTrue("${b.text} visible", b.visibility == View.VISIBLE && b.isShown)
            assertTrue("${b.text} reachable with the D-pad", b.isFocusable && b.isEnabled)
        }
        assertTrue("the first button has the focus", yes.isFocused)
        val reached = HashSet<Button>()
        var at: View? = yes
        while (at is Button && reached.add(at)) at = at.focusSearch(View.FOCUS_LEFT)
        assertEquals("Left from \"Rate now\" reaches all three", setOf(yes, no, later), reached)
    }

    private fun stored() = Triple(prefs().getInt(UsagePrefs.KEY_RATING_LATER_COUNT, 0), prefs().getBoolean(UsagePrefs.KEY_RATING_DONE, false),
        prefs().getLong(UsagePrefs.KEY_RATING_LATER_DAY, -1))

    @Test
    fun rateNowOpensTheStorePageAndEndsIt() {
        val d = askedDialog()
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(true, stored().second)
        val started: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started!!.action)
        assertTrue(started.dataString, started.dataString!!.startsWith("amzn://apps/android?p=") || started.dataString!!.startsWith("market://details?id="))
    }

    @Test
    fun laterAndBackAskAgainLaterNoThanksEndsIt() {
        askedDialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(1, stored().first)
        assertTrue(stored().third >= 0)
        assertEquals(false, stored().second)
        val back = askedDialogAfterWaiting()
        back.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        back.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        ShadowLooper.idleMainLooper()
        assertEquals("Back counts as Later", 2, stored().first)
        askedDialogAfterWaiting().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(true, stored().second)
    }

    /** "Later" waits seven days; the stored day is moved back so the dialog is due again. */
    private fun askedDialogAfterWaiting(): AlertDialog {
        prefs().edit().putLong(UsagePrefs.KEY_RATING_LATER_DAY, 0L).commit()
        return askedDialog()
    }
}
