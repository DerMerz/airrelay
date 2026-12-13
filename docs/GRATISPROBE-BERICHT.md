# Gratisprobe: Bericht 13.12.2026

## Ausgangslage

Der Auftrag ging davon aus, dass ohne Abo alles gesperrt ist. Das stimmt nicht mehr: Die Gratisprobe ist schon umgesetzt (aa869c8, T-AIRRELAY-GRATISPROBE) und mit 0.1.8 ausgeliefert (1d19474). Sie umfasst drei Proben zu je 15 Minuten, die Vorwarnung, den Sperrbildschirm mit dem 7-Tage-Angebot, den Zähler `Noch N Gratis-Übertragungen` als Plural in 12 Sprachen und den Schlüssel `airrelay_usage/trial_transfers_used`. Ich habe diesen Stand gegen den Auftrag geprüft und drei Lücken geschlossen:

1. **Zählpunkt.** Bisher wurde die Probe schon beim ersten SETUP des Senders gezählt (`onSenderAsks`). Ein abgebrochener Verbindungsaufbau hat also eine Probe gekostet. Jetzt wird erst gezählt, wenn wirklich Bild oder Ton ankommt.
2. **Kaputter Zählerwert.** Ein Wert mit falschem Typ hätte `SharedPreferences.getInt` mit einer ClassCastException abstürzen lassen. Werte über 3 wurden nicht geklemmt.
3. **Tests.** Es fehlten Grenzfälle (14:59/15:00/15:01, 0 bis 4 verbrauchte Proben, Abo endet nach der Probe) und eine Prüfung der Textbreite, die ohne SDK läuft.

## Entwurf

- `trialDecision(subscribed, used, runningMs)` in `core/FreeTrial.kt` bleibt die reine Entscheidungsfunktion ohne Android. Das Abo wird zuerst geprüft und schlägt die Probe immer.
- `FreeTrialSession.onSenderAsks()` startet die Probe. Das Tor geht auf und die 15 Minuten laufen ab diesem Moment, gezählt wird aber noch nicht.
- **Die Zählstelle ist `FreeTrialSession.onMediaArrived()`.** Sie wird an genau drei Stellen in `ReceiverService.kt` aufgerufen, und GuardsExistTest pinnt alle drei:
  - `onFirstFrameRendered()`: das erste Spiegelbild ist wirklich gerendert (VideoRenderer),
  - `onAudioFormat(..., usingScreen = false)`: der Ton einer reinen Ton-Übertragung beginnt,
  - `hlsReporter` mit `ready == true`: der HLS-Player ist bereit (STATE_READY).
- Gezählt wird nur einmal pro Probe (Feld `counted`). Abonnenten werden nie gezählt. Lässt sich der Zähler nicht speichern, endet die Probe sofort: `Actions.countFailed` stoppt Spiegeln und HLS und zeigt den Sperrbildschirm.
- Die Rückgabe einer Probe, wenn das Abo während der Probe bestätigt wird, gilt nur noch für eine wirklich gezählte Probe.
- `TrialCounter.used` liest einen fehlenden oder unlesbaren Wert als 0 und klemmt auf 0..3. `UsageStore` liefert bei einem falschen Typ den Standardwert.

## Geänderte Dateien

| Datei | Änderung |
|---|---|
| `receiver/src/main/java/.../core/FreeTrial.kt` | Zählung in `onMediaArrived`, `counted`, `Actions.countFailed`, Klemmung und Abfangen in `TrialCounter` |
| `receiver/src/main/java/.../core/ScreenDecision.kt` | nur der Kommentar zu `admitsSender` |
| `receiver/src/main/java/.../ReceiverService.kt` | 3 Aufrufe von `onMediaArrived`, `countFailed` |
| `receiver/src/main/java/.../UsageStore.kt` | ClassCastException wird zum Standardwert |
| `receiver/src/test/.../core/FreeTrialSessionTest.kt` | Bestandstests auf `senderWithPicture()` umgestellt, 6 neue Tests, `aFailedWriteStartsNothing` wird zu `aFailedWriteEndsTheTransferAtThePicture` |
| `receiver/src/test/.../core/FreeTrialTest.kt` + `trial-table.txt` | Tabelle 40 auf 70 Fälle (14m59/15m/15m01), Test für kaputten Wert, 2 neue falsche Regeln |
| `receiver/src/test/.../core/GuardsExistTest.kt` | pinnt die drei Zählstellen und `countFailed` |
| `receiver/src/test/.../res/TrialTextWidthTest.kt` | neu: Textbreite gegen das Layout, keine Auslassungspunkte |
| `receiver/src/test/.../UsageStoreTest.kt` | neu: kaputter Wert in echten SharedPreferences (Robolectric) |

Strings und Layout sind unverändert. Die Texte gab es schon in allen 12 Sprachen mit korrekten Pluralformen (`trial_remaining`, pl one/few/many/other).

## Abwärtskompatibilität

- **Speicher.** Es kommt kein neuer Schlüssel dazu. Der eine additive Zählerschlüssel `trial_transfers_used` (Int) gibt es seit 0.1.8. Format und Bedeutung bleiben gleich (begonnene, gezählte Proben). `compat-contract.txt` ist unverändert, CompatContractTest ist grün.
- **Abonnenten.** Sie merken nichts. Der Weg `SUBSCRIBED` ist unverändert, und der Zähler wird für sie nie geschrieben.
- **Gesperrte Installationen von 0.1.7 und älter.** Der Schlüssel fehlt, wird also als 0 gelesen, und sie bekommen 3 Proben.
- **Installationen mit 0.1.8.** Der Zählerstand bleibt erhalten. Wer dort durch abgebrochene Verbindungen schon Proben verloren hat, bekommt sie nicht zurück, weil der Wert nicht umgedeutet wird.
- **Alte Builds auf demselben Stick (Downgrade).** 0.1.7 ignoriert den Schlüssel. 0.1.8 liest denselben Int und zählt wieder beim SETUP. Die neue Version schreibt immer einen Int, deshalb sieht 0.1.8 nie einen Typfehler.
- **Kaputter Wert.** Falscher Typ oder fehlender Wert gilt als 0. Negative Werte werden auf 0 geklemmt, Werte über 3 auf 3. Die nächste Zählung überschreibt den Wert mit einem gültigen Int.

## Tests

Weil es kein Android-SDK gibt (dl.google.com ist gesperrt), laufen die Tests in einem JVM-Hilfsprojekt außerhalb des Repos. Kotlin 2.1.0, JUnit 4.13.2, die Quellen des Repos unverändert, ohne Robolectric- und ui/video-Tests.

| Stand | Tests | grün | rot |
|---|---|---|---|
| vorher (1d19474, Elterncommit) | 260 | 255 | 5 |
| nachher | 270 | 265 | 5 |

Die 5 roten Tests sind in beiden Ständen dieselben und kommen von der Umgebung, nicht von der Änderung:

- `BuildReleaseScriptTest` (2): Die Sandbox setzt GIT_CONFIG_*-Variablen.
- `EntitlementCacheTest.failedWriteReportsFalseAndKeepsTheOldFile`: Der Test läuft als root, und root kann schreibgeschützte Dateien trotzdem schreiben.
- `NativeHostTest`: Der Native-Build `buildHostNativeTests` fehlt.
- `GuardsExistTest.gplOnlyPartsStayOutOfTheLibrary`: NPE, weil der Native-/Drittquellen-Pfad fehlt.

Neu sind 10 Tests, die hier laufen. Dazu kommt 1 Robolectric-Test (`UsageStoreTest.aDamagedCounterReadsAsZeroAndIsRepaired`), der hier **nicht** ausführbar ist.

Abdeckung der geforderten Fälle:

- 0/1/2/3/4 verbrauchte Proben: `zeroToFourUsedTransfers` und die Tabelle
- 14:59/15:00/15:01: `trial-table.txt` und `boundariesOfTheWarningAndTheEnd`
- Vorwarnung: `aFreeTransferWarnsAfterFourteenMinutesAndEndsAfterFifteen`
- Abo schlägt Probe: Tabelle, `aSubscriptionBeatsTheTrialAndCountsNothing`, `aSubscriptionBeforeThePictureCountsNothing`
- Neustart behält den Zähler: `theCounterSurvivesARestart`
- kaputter Wert: `aDamagedCounterIsReadAsZeroOrClamped`
- Abo endet nach Probe: `aSubscriptionThatEndsLeavesTheFreeTransfersThatWereLeft`
- Abbruch vor dem Bild: `aConnectionThatBreaksOffBeforeThePictureCountsNothing`
- Textlänge: `TrialTextWidthTest`

## Gegenproben

Jede Absicherung wurde einzeln herausgenommen, die betroffenen Tests liefen erneut, danach wurde die Datei wiederhergestellt. **Alle 17 wurden rot.**

| # | Absicherung herausgenommen | rot |
|---|---|---|
| G1 | Zählen schon beim SETUP | aConnectionThatBreaksOff..., thePictureCountsOncePerTransfer, aSubscriptionBeforeThePicture... |
| G2 | Einmal-Sperre `counted` | thePictureCountsOncePerTransfer, aSecondConnection..., aSenderThatCameInBefore... |
| G3 | Abo-Prüfung in `onMediaArrived` | aSubscriptionBeforeThePictureCountsNothing |
| G4 | Abo schlägt Probe (`trialDecision`) | decisionMatchesTheTable, aSubscriptionBeatsTheTrial..., aSubscriptionConfirmedDuring... |
| G5 | Speicherfehler beendet die Probe | aFailedWriteEndsTheTransferAtThePicture |
| G6 | Abfangen des kaputten Werts | aDamagedCounterIsReadAsZeroOrClamped |
| G7 | Klemmung nach oben | aDamagedCounter..., zeroToFourUsedTransfers |
| G8 | Klemmung nach unten | aDamagedCounter... |
| G9 | Grenze 15:00 (`>` statt `>=`) | decisionMatchesTheTable, boundaries... |
| G10 | Vorwarnung (0 statt 60 s) | Tabelle, boundaries..., aFreeTransferWarns... |
| G11 | Neustart liest den Zähler | theCounterSurvivesARestart, zeroToFour..., theButtonDoesNothing... |
| G12 | drei Proben (4 statt 3) | 11 Tests |
| G13 | Zählung beim ersten Bild (Service) | GuardsExistTest.freeTrialIsWiredIntoTheService |
| G14 | keine Zählung im SETUP (Service) | GuardsExistTest.freeTrialIsWiredIntoTheService |
| G15 | `countFailed` stoppt Spiegeln | GuardsExistTest.freeTrialIsWiredIntoTheService |
| G16 | de-Zählertext zu lang | TrialTextWidthTest.theCounterFits... |
| G17 | `ellipsize` am Zähler | TrialTextWidthTest.noTrialTextIsCut... |

Bei G13 bis G15 war auch `gplOnlyPartsStayOutOfTheLibrary` rot, das ist der bekannte Umgebungsfehler. Die Gegenprobe zur Absicherung in `UsageStore` (ClassCastException) ist Robolectric und lief hier nicht.

## Textlänge (1080p)

Fire TV hat 960x540 dp, die Schriftskalierung ist auf 1,0 gedeckelt (FontScale). Die Textspalte neben dem Hero-Bild ist laut Layout 960 - 72 - 56 - 300 - 32 = 500 dp breit.

Gemessen wurde mit der System-Sans (Inter, breiter als Roboto) bei 16 sp:

- **Zähler allein:** höchstens etwa 310 dp inklusive 15 % Aufschlag (pl).
- **Zähler mit „Gratis weiter"-Knopf** (nach Zeitende): höchstens 464 dp ohne Aufschlag, geprüft mit 5 % Aufschlag gegen 500 dp.

Alle 12 Sprachen passen auf eine Zeile. Kein Probe-Text und keine Probe-View verwendet `ellipsize`, `maxLines` oder `singleLine`.

## Nicht geprüft

- **Echter Fire-TV-Stick:** nicht geprüft. Offen sind insbesondere, wann genau das erste Bild bei schwachem WLAN kommt, ob STATE_READY bei HLS wirklich Bild bedeutet und das Verhalten bei vollem Speicher.
- **AGP-Build, lint, Robolectric** (ScreenFitTest mit Zähler in 12 Sprachen, UsageStoreTest, TrialAndRatingScreenTest, testAmazon/testPlay) liefen nicht, weil das SDK fehlt. `ReceiverService.kt` und `UsageStore.kt` wurden **nicht kompiliert**. Auf dem Mac nachholen: `./gradlew :receiver:lintAmazonRelease :receiver:testAmazonDebugUnitTest :receiver:testPlayDebugUnitTest`.
- **Bekannte Grenzfälle:**
  - Ein Sender, der 15 Minuten verbindet, ohne je Bild zu liefern, bekommt am Ende den Hinweis „15 Minuten vorbei“, verbraucht aber keine Probe.
  - Die 15 Minuten laufen ab dem SETUP, nicht ab dem ersten Bild. Das ist die strengere Wahl.

## Nacharbeit (Prüfbericht 84e2400)

Grundlage: `docs/pruefbericht-gratisprobe-84e2400.md` auf Zweig `pruefbericht/gratisprobe-84e2400`, Urteil NACHARBEIT.

### Befund 1 und 2: HLS läuft nach Senderabbruch weiter

- **Befund 1:** Sender bricht ab, bevor der HLS-Player bereit ist. Die Probe endet ungezählt, der Player puffert weiter, wird bereit und spielt ohne Zählung und ohne Zeitlimit.
- **Befund 2 (Altlast 0.1.8):** Spielt der Player schon, endet die Probe beim Senderabbruch ebenso, der Player läuft ohne Zeitlimit weiter.
- **Ursache:** `onConnectionDestroy` beendet die Probe (`onLastSenderGone`), stoppt aber den HLS-Player nicht. Der native Stopp bei `HLS_CONN_CLOSED` greift nur, wenn der Player bereit und pausiert ist.
- **Fix:** Neue Aktion `FreeTrialSession.Actions.freeEnded()`. `onLastSenderGone` ruft sie, wenn dabei eine Probe endet (gezählt oder nicht) und kein Abo besteht. Der Service stoppt darin `hls?.stop()`. Spiegeln ist an dieser Stelle schon gestoppt (`renderer.stopSession()` in `onConnectionDestroy`); `stopMirroring()` wird bewusst nicht gerufen, weil dessen `nativeDisconnect` einen gerade neu verbundenen Sender treffen könnte. `hls.stop()` und `hls.play()` laufen beide über `main.post`, ein `/play` eines zurückkehrenden Senders wird daher nicht vom Stopp überholt.
- **Grundsatz jetzt vollständig:** Endet eine Probe für einen Nicht-Abonnenten, läuft nichts weiter. Zeitlimit (`timeUp`) und Zählfehler (`countFailed`) stoppten HLS und Spiegeln schon, Senderabbruch jetzt auch.
- **Abonnenten:** unberührt. Mit Abo beim SETUP läuft keine Probe, `end` liefert false. Abo während der Probe: `subscribed()` ist true, kein Stopp. Ein Sender, der vor dem Ende wieder da ist (`stillGone` false), behält Probe und Video.
- **Abwärtskompatibilität:** kein neuer Speicherschlüssel, `compat-contract.txt` unverändert, Zählerstände bleiben.

### Befund 3: alter Player zählt die nächste Probe

Erledigt sich mit dem Fix: der alte Player ist gestoppt und meldet kein `ready` mehr.

### Tests (FreeTrialSessionTest, Fake-Player: `freeEnded` stoppt ihn, `ready` zählt nur, solange er läuft)

| Test | Befund |
|---|---|
| `anHlsVideoThatIsNotReadyWhenTheSenderLeavesIsStopped` | 1 |
| `aPlayingHlsVideoStopsWithItsSender` | 2 |
| `theOldPlayerDoesNotCountTheNextTransfer` | 3 |
| `aSubscriberIsNotStoppedWhenTheSenderLeaves` | Abonnenten |
| `aSenderThatCameBackKeepsTheVideo` | Rückkehrer |

Dazu Pin in `GuardsExistTest.freeTrialIsWiredIntoTheService`: `freeEnded` im Service enthält `hls?.stop()`.

JVM-Hilfsprojekt wie im Prüfbericht (Gradle 8.14, Kotlin 2.1.0, JUnit 4.13.2; Hauptquellen `core/`, Tests `core/`, `res/` ohne die zwei Robolectric-Dateien, `nativecode/`, Testressourcen, Arbeitsverzeichnis `receiver/`):

| Stand | Tests | grün | rot |
|---|---|---|---|
| 84e2400 | 270 | 265 | 5 |
| Nacharbeit | 275 | 270 | 5 |

Die 5 roten sind in beiden Ständen dieselben Umgebungsfehler wie im Prüfbericht: `BuildReleaseScriptTest` (2, `GIT_CONFIG_*`/`GIT_ASKPASS` der Sandbox), `EntitlementCacheTest.failedWriteReportsFalseAndKeepsTheOldFile` (root), `NativeHostTest` (`airrelay.hostNative` fehlt), `GuardsExistTest.gplOnlyPartsStayOutOfTheLibrary` (Native-Quellen fehlen).

### Gegenproben

**N1, Stand 84e2400 mit den neuen Tests.** Produktcode von 84e2400, nur die leere Methode `freeEnded()` im Interface ergänzt, damit der Fake übersetzt (kein Aufruf). Ergebnis 275 Tests, 9 rot, davon 4 neu:

```
GuardsExistTest.freeTrialIsWiredIntoTheService :: a free transfer that ends with its sender leaves the HLS player running (Befund 1/2)
FreeTrialSessionTest.anHlsVideoThatIsNotReadyWhenTheSenderLeavesIsStopped :: an uncounted free transfer ended, the player must not run on
FreeTrialSessionTest.aPlayingHlsVideoStopsWithItsSender :: the free transfer is over, so is its video
FreeTrialSessionTest.theOldPlayerDoesNotCountTheNextTransfer :: the next transfer waits for its own picture expected:<1> but was:<2>
```

Danach mit Fix: alle vier grün.

**N2, Abo-Prüfung herausgenommen** (`if (!LicenseGate.subscribed())` zu `if (true)`): 6 rot, neu rot `aSubscriberIsNotStoppedWhenTheSenderLeaves :: subscribed during the free transfer: plays on`. Danach zurückgesetzt, wieder 5 rot.

### Befund 4 und 5: stehen gelassen

- **Befund 4 (Ton beim Spiegeln ohne Bild zählt nicht):** Nur bei Decoderfehler. Das 15-Minuten-Limit greift, danach Sperrbildschirm, und jetzt stoppt auch der Senderabbruch alles. Ton mit `usingScreen` zu zählen hieße, beim Spiegeln vor dem ersten Bild zu zählen, und verstieße gegen „Zählung erst bei Bild“. Kein Gratis-Weg, keine Änderung.
- **Befund 5 (TrialTextWidthTest unscharf):** Testgenauigkeit, kein Produktfehler. Bei 464 von 500 dp deckt der Aufschlag die Medium-Schrift ab, die verbindliche Prüfung bleibt ScreenFitTest (Robolectric). Keine Änderung.

### Nicht geprüft

- Echter Fire-TV-Stick, insbesondere Abbruch während HLS-Puffern (Flugmodus, WLAN aus) und ob danach kein Ton oder Bild mehr kommt.
- `ReceiverService.kt` nicht kompiliert (kein Android-SDK), nur per Quelltext-Pin geprüft. AGP-Build, lint, Robolectric, Native-Tests liefen nicht.
- Reihenfolge `hls.stop()` vor `hls.play()` eines sofort zurückkehrenden Senders ist aus dem Code (beide `main.post`) abgeleitet, nicht beobachtet.
