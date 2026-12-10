/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.ui

import android.app.AlertDialog
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import de.merzkevin.airrelay.BuildConfig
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
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowDialog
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

    private fun MainActivity.focusName(): String = currentFocus?.let {
        if (it.id == View.NO_ID) it.javaClass.simpleName else resources.getResourceEntryName(it.id)
    } ?: "none"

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
            assertEquals("none left: no button for a next one", false, a.shown(R.id.trial_continue))
            assertEquals("none left: the sentence of 0.1.7", a.getString(R.string.offer_renewal), a.text(R.id.offer_body))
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

    /** The store this build is sold in, as the texts must name it. */
    private val storeName = if (BuildConfig.FLAVOR == "play") "Google Play" else "Amazon"

    /** Befund 1 (Prüfer 10.12.): while free transfers are left the box does not say a subscription is needed. */
    @Test
    fun theOfferSaysMirroringIsFreeWhileFreeTransfersAreLeft() {
        expired()
        for (used in 0..3) {
            LicenseGate.trialUsed = used
            val a = open().get()
            a.onStateChanged(waiting())
            val body = a.text(R.id.offer_body)
            if (used < FreeTrialRules.FREE_TRANSFERS) {
                assertTrue("used=$used: $body", body.startsWith("Du kannst jetzt gratis spiegeln und später abonnieren."))
                assertFalse("used=$used: $body", body.contains("brauchst du ein Abo"))
            } else {
                assertTrue("used=$used: $body", body.startsWith("Zum Spiegeln brauchst du ein Abo."))
            }
            assertTrue("used=$used: the renewal note stays next to the purchase: $body", body.contains("Verlängert sich automatisch") || body.contains("verlängert sich automatisch"))
            assertTrue("used=$used: names the store of this build: $body", body.contains(storeName))
        }
    }

    /**
     * Befund 3 (Prüfer 10.12.): after 15 minutes with free transfers left the iPhone that comes
     * back by itself is held; the next one starts with the button, which has the focus so a stray
     * OK does not open a purchase. Up leads into the offer, down from the offer back to it.
     */
    @Test
    fun afterFifteenMinutesTheButtonForTheNextFreeTransferHasTheFocus() {
        expired()
        for ((used, left) in listOf(1 to "Noch 2 Gratis-Übertragungen", 2 to "Noch 1 Gratis-Übertragung")) {
            LicenseGate.trialUsed = used
            LicenseGate.trialLock = TrialDecision.TIME_UP
            val a = open().get()
            a.onStateChanged(waiting())
            settle(a)
            assertEquals("Die Gratis-Übertragung ist nach 15 Minuten beendet.", a.text(R.id.attempt_text))
            assertEquals(left, a.text(R.id.trial_counter))
            val button = a.findViewById<TextView>(R.id.trial_continue)
            assertTrue("used=$used: button", button.isShown && button.width > 0)
            assertEquals("Gratis weiterspiegeln", button.text.toString())
            assertTrue("used=$used: the button has the focus, not ${a.focusName()}", button.isFocused)
            assertTrue("the offer is still there to take", a.shown(R.id.offer_actions))
            val up = button.focusSearch(View.FOCUS_UP)
            assertNotNull("Up from the button goes somewhere", up)
            assertTrue("Up from the button leads into the offer: ${up?.id}", isInside(up!!, a.findViewById(R.id.offer_box)))
            val yearly = a.findViewById<View>(R.id.option_yearly)
            assertEquals("Down from the yearly term comes back to the button", button, yearly.focusSearch(View.FOCUS_DOWN))
        }
    }

    /** The real order: the yearly term had the focus before the transfer, the 15 minutes run out while mirroring. */
    @Test
    fun theButtonTakesTheFocusFromTheOfferWhenTheFifteenMinutesRunOut() {
        expired()
        LicenseGate.trialUsed = 0
        val a = open().get()
        a.onStateChanged(waiting())
        val yearly = a.findViewById<View>(R.id.option_yearly)
        assertTrue("before: the yearly term has the focus", yearly.isFocused)
        LicenseGate.trialUsed = 1
        LicenseGate.freeSinceMs = 1L
        a.onStateChanged(mirroring())
        LicenseGate.freeSinceMs = -1
        LicenseGate.trialLock = TrialDecision.TIME_UP
        a.onStateChanged(waiting())
        val button = a.findViewById<View>(R.id.trial_continue)
        assertTrue(button.isShown)
        assertTrue("after the time-up the button has the focus, not ${a.focusName()}", button.isFocused)
        // the iPhone comes back by itself and is refused: the focus stays on the button
        Subscriptions.onSenderRefused()
        ShadowLooper.idleMainLooper()
        a.onStateChanged(waiting())
        assertTrue(button.isFocused)
        // the viewer moves into the offer: a later render does not pull the focus back
        yearly.requestFocus()
        a.onStateChanged(waiting())
        assertTrue("the viewer's choice stays", yearly.isFocused)
    }

    private fun isInside(v: View, box: View): Boolean {
        var p: Any? = v
        while (p is View) {
            if (p === box) return true
            p = p.parent
        }
        return false
    }

    @Test
    fun theButtonIsThereOnlyAfterATimeUpWithFreeTransfersLeft() {
        val cases = listOf(
            Triple(1, null, false), Triple(1, TrialDecision.TIME_UP, true), Triple(2, TrialDecision.TIME_UP, true),
            Triple(3, TrialDecision.TIME_UP, false), Triple(3, TrialDecision.USED_UP, false), Triple(0, null, false),
        )
        expired()
        for ((used, lock, shown) in cases) {
            LicenseGate.trialUsed = used
            LicenseGate.trialLock = lock
            val a = open().get()
            a.onStateChanged(waiting())
            assertEquals("used=$used lock=$lock", shown, a.shown(R.id.trial_continue))
            assertEquals("used=$used lock=$lock: the row only with its counter", used < 3, a.shown(R.id.trial_row))
        }
        // a subscriber, and a check of the subscription, never show it
        for (set in listOf({ active() }, { Subscriptions.debugSet(SubscriptionStatus.UNKNOWN, 0L, false, null, null) })) {
            set()
            LicenseGate.trialUsed = 1
            LicenseGate.trialLock = TrialDecision.TIME_UP
            val a = open().get()
            a.onStateChanged(waiting())
            assertEquals(false, a.shown(R.id.trial_continue))
        }
    }

    /** The held iPhone was refused ("an iPhone wanted to..."): the button answers that too, and the how-to comes back. */
    @Test
    fun theButtonAnswersTheRefusedIPhone() {
        expired()
        LicenseGate.trialUsed = 1
        LicenseGate.trialLock = TrialDecision.TIME_UP
        val a = open().get()
        Subscriptions.onSenderRefused()
        ShadowLooper.idleMainLooper()
        assertEquals(Access.OFFER_AFTER_ATTEMPT, Subscriptions.access)
        a.onStateChanged(waiting())
        assertEquals("the time-up line stays while held", "Die Gratis-Übertragung ist nach 15 Minuten beendet.", a.text(R.id.attempt_text))
        a.findViewById<View>(R.id.trial_continue).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals("the refusal is answered", Access.OFFER, Subscriptions.access)
        // the service (not bound here) clears the reason and tells the screen (FreeTrialSessionTest)
        LicenseGate.trialLock = null
        a.onStateChanged(waiting())
        assertEquals(false, a.shown(R.id.attempt_text))
        assertEquals(false, a.shown(R.id.trial_continue))
        assertTrue("the how-to: choose this TV on the iPhone", a.shown(R.id.steps_block))
    }

    /**
     * Nachprüfung 10.12., Befund 2: while free transfers are left, a refused iPhone never reads
     * "mirroring needs a subscription" (the counter could not be stored, or the subscription is
     * being checked while the iPhone is held after a time-up). With none left, the line of 0.1.7.
     */
    @Test
    fun aRefusedIPhoneWithFreeTransfersLeftReadsNoSubscriptionLine() {
        val notStarted = "Ein iPhone oder iPad wollte gerade auf diesen Fernseher spiegeln. Die Gratis-Übertragung " +
            "konnte nicht starten, bitte versuche es in ein paar Minuten noch einmal."
        val cases = listOf<Triple<() -> Unit, TrialDecision?, String>>(
            Triple({ expired() }, null, "offer, nothing stored"),
            Triple({ expired() }, TrialDecision.USED_UP, "offer, stale used-up reason"),
            Triple({ Subscriptions.debugSet(SubscriptionStatus.UNKNOWN, 0L, false, null, null) }, TrialDecision.TIME_UP, "checking, held after a time-up"),
        )
        for ((set, lock, what) in cases) for (used in 0 until FreeTrialRules.FREE_TRANSFERS) {
            set()
            LicenseGate.trialUsed = used
            LicenseGate.trialLock = lock
            val a = open().get()
            Subscriptions.onSenderRefused()
            ShadowLooper.idleMainLooper()
            a.onStateChanged(waiting())
            assertTrue("$what used=$used", a.shown(R.id.attempt_text))
            assertEquals("$what used=$used", notStarted, a.text(R.id.attempt_text))
            assertFalse("$what used=$used: no subscription line", a.text(R.id.attempt_text).contains("Abo"))
        }
        // none left: the sentence of 0.1.7, unchanged
        expired()
        LicenseGate.trialUsed = FreeTrialRules.FREE_TRANSFERS
        LicenseGate.trialLock = null
        val a = open().get()
        Subscriptions.onSenderRefused()
        ShadowLooper.idleMainLooper()
        a.onStateChanged(waiting())
        assertEquals(a.getString(R.string.attempt_refused), a.text(R.id.attempt_text))
        assertTrue(a.text(R.id.attempt_text).contains("aktives Abo"))
    }

    // ---- rating request ----

    private fun prefs() = app.getSharedPreferences(UsagePrefs.FILE, Context.MODE_PRIVATE)

    private fun successDays(n: Int) = prefs().edit().putInt(UsagePrefs.KEY_RATING_SUCCESS_DAYS, n).commit()

    private fun latestDialog(): Dialog? = ShadowDialog.getLatestDialog()

    private fun Dialog.button(id: Int): TextView = findViewById(id)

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
        assertEquals("Gefällt dir AirRelay?", d.findViewById<TextView>(R.id.rating_title_text).text.toString())
        // sound only ends the same way
        d.dismiss()
        ShadowDialog.reset()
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

    private fun askedDialog(): Dialog {
        ShadowDialog.reset()
        active()
        successDays(5)
        val a = open().get()
        transferEnds(a)
        return latestDialog()!!.also { assertTrue(it.isShowing) }
    }

    /**
     * The remote: "Rate now" has the focus, Right reaches "Later" and "No thanks", all three are
     * buttons that work. Befund 2 (Prüfer 10.12.): the app's own card, not a grey system alert,
     * the buttons as written (no capitals), readable from the sofa.
     */
    @Test
    fun theRemoteReachesEveryButtonOfTheRatingDialog() {
        val d = askedDialog()
        assertFalse("not the system alert", d is AlertDialog)
        val yes = d.button(R.id.rating_button_yes)
        val later = d.button(R.id.rating_button_later)
        val no = d.button(R.id.rating_button_no)
        assertEquals("Jetzt bewerten", yes.text.toString())
        assertEquals("Später", later.text.toString())
        assertEquals("Nein danke", no.text.toString())
        fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, app.resources.displayMetrics)
        for (b in listOf(yes, later, no)) {
            assertTrue("${b.text} visible", b.visibility == View.VISIBLE && b.isShown)
            assertTrue("${b.text} reachable with the D-pad", b.isFocusable && b.isEnabled && b.isClickable)
            assertFalse("${b.text} not in capitals", b.isAllCaps)
            assertTrue("${b.text} readable from 3 m", b.textSize >= sp(20f) - 0.5f)
        }
        assertTrue("title readable from 3 m", d.findViewById<TextView>(R.id.rating_title_text).textSize >= sp(28f) - 0.5f)
        assertTrue("text readable from 3 m", d.findViewById<TextView>(R.id.rating_body_text).textSize >= sp(20f) - 0.5f)
        assertTrue("the first button has the focus", yes.isFocused)
        val reached = LinkedHashSet<View>()
        var at: View? = yes
        while (at != null && at in listOf(yes, later, no) && reached.add(at)) at = at.focusSearch(View.FOCUS_RIGHT)
        assertEquals("Right from \"Rate now\" reaches all three", listOf<View>(yes, later, no), reached.toList())
        assertTrue("Left from \"Rate now\" stays in the dialog", yes.focusSearch(View.FOCUS_LEFT).let { it == null || it in listOf(yes, later, no) })
    }

    /** Befund 2: the text names the store this build comes from, never a generic "App Store". */
    @Test
    fun theRatingDialogNamesTheStoreOfThisBuild() {
        val d = askedDialog()
        val body = d.findViewById<TextView>(R.id.rating_body_text).text.toString()
        val expected = if (BuildConfig.FLAVOR == "play") "Eine kurze Bewertung bei Google Play hilft sehr. Danke!"
        else "Eine kurze Bewertung im Amazon Appstore hilft sehr. Danke!"
        assertEquals(expected, body)
        assertFalse(body.contains("App-Store"))
    }

    private fun stored() = Triple(prefs().getInt(UsagePrefs.KEY_RATING_LATER_COUNT, 0), prefs().getBoolean(UsagePrefs.KEY_RATING_DONE, false),
        prefs().getLong(UsagePrefs.KEY_RATING_LATER_DAY, -1))

    @Test
    fun rateNowOpensTheStorePageAndEndsIt() {
        val d = askedDialog()
        d.button(R.id.rating_button_yes).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(true, stored().second)
        assertFalse("the dialog goes", d.isShowing)
        val started: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started!!.action)
        val link = if (BuildConfig.FLAVOR == "play") "market://details?id=" else "amzn://apps/android?p="
        assertTrue(started.dataString, started.dataString!!.startsWith(link))
    }

    @Test
    fun laterAndBackAskAgainLaterNoThanksEndsIt() {
        val first = askedDialog()
        first.button(R.id.rating_button_later).performClick()
        ShadowLooper.idleMainLooper()
        assertFalse("Later closes it", first.isShowing)
        assertEquals(1, stored().first)
        assertTrue(stored().third >= 0)
        assertEquals(false, stored().second)
        val back = askedDialogAfterWaiting()
        back.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        back.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        ShadowLooper.idleMainLooper()
        assertEquals("Back counts as Later", 2, stored().first)
        assertFalse("Back closes it", back.isShowing)
        val last = askedDialogAfterWaiting()
        last.button(R.id.rating_button_no).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(true, stored().second)
        assertFalse("No thanks closes it", last.isShowing)
    }

    /** "Later" waits seven days; the stored day is moved back so the dialog is due again. */
    private fun askedDialogAfterWaiting(): Dialog {
        prefs().edit().putLong(UsagePrefs.KEY_RATING_LATER_DAY, 0L).commit()
        return askedDialog()
    }
}
