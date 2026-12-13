FREIGABE ZUM MAC-LAUF

# Prüfbericht Gratisprobe, Commit 28351c3

Geprüft: Zweig `claude/firetv-free-trial-transfers-7sngkq`, Commit 28351c3 gegen 84e2400, als Nacharbeit zu `docs/pruefbericht-gratisprobe-84e2400.md` (Zweig `pruefbericht/gratisprobe-84e2400`, Commit 83bdb35). Grundlage ist der Code und eigene Testläufe, nicht `docs/GRATISPROBE-BERICHT.md`. Produktcode wurde nicht geändert, Gegenproben liefen in einem getrennten Arbeitsbaum und wurden verworfen. Bezahlte APIs: 0 Aufrufe.

**Ein Gerätelauf ist in der Cloud nicht möglich.** Kein Fire-TV-Stick, kein iPhone, kein Android-SDK. Alles unten ist am Code und mit JVM-Tests belegt, nicht am Gerät.

## Urteil

Befund 1 und 2 aus 84e2400 sind für Nicht-Abonnenten geschlossen, Befund 3 ist per Test abgedeckt. Abonnenten bleiben unberührt. Alle Tests sind echte Zusicherungen (Gegenproben rot). Keine Speicheränderung. Die verbleibenden Punkte sind geringfügig und kein Gratis-Weg. Freigabe zum Mac-Lauf (Gerätetest siehe „Nicht geprüft“).

## Befunde

### 1. Fix stimmt (Befund 1 und 2 aus 84e2400 geschlossen)

- `receiver/src/main/java/de/merzkevin/airrelay/core/FreeTrial.kt:351-358`: `onLastSenderGone` ruft nach erfolgreichem `end(...)` ohne Abo `actions.freeEnded()`. Das gilt für gezählte und ungezählte Proben, also Befund 1 (Abbruch vor `STATE_READY`) und Befund 2 (Abbruch während der Wiedergabe).
- `receiver/src/main/java/de/merzkevin/airrelay/ReceiverService.kt:475-478`: `freeEnded()` ruft `hls?.stop()`. Aufrufer ist `onConnectionDestroy` (`ReceiverService.kt:422-435`) auf dem UxPlay-Thread, nur beim letzten Sender.
- `HlsVideoFactory.kt:80-101`: `play` und `stop` posten beide auf den Hauptthread, die Reihenfolge bleibt erhalten. Ein `/play` eines später verbundenen Senders wird also nicht vom alten Stop getroffen. `close` (`HlsVideoFactory.kt:137-149`) ist ohne laufenden Player harmlos (Ton-Probe, Spiegel-Probe).
- Ein `hlsReporter`-Takt, der vor dem Stop noch in der Warteschlange stand, ruft `onMediaArrived` bei `freeSinceMs < 0` auf und kehrt zurück (`FreeTrial.kt:324`). Kein Zählen, kein Fehler.
- Spiegeln war schon vorher abgedeckt (`renderer.stopSession()` und `nativeAudioStop` in `onConnectionDestroy`). Kein `nativeDisconnect` im neuen Weg, richtig, sonst träfe es einen sofort neu verbundenen Sender.

### 2. Abonnenten unberührt

- Abo von Anfang an: `onSenderAsks` startet keine Probe, `end` liefert false, `freeEnded` wird nie gerufen. Wiedergabe läuft wie in 0.1.8 weiter.
- Abo während der Probe: `end` erstattet die gezählte Probe (`FreeTrial.kt:416`, unverändert), danach verhindert `!LicenseGate.subscribed()` (`FreeTrial.kt:354`) den Stop.
- Gerät ohne Netz: `LicenseGate.subscribed()` liest `access`, das `Subscriptions` aus dem `EntitlementCache` füllt (bis drei Tage offline, unverändert). Ein bestätigter Abonnent ohne Netz gilt also weiter als Abonnent und wird nicht gestoppt. Nur ein Abonnent ohne gültigen Cache (Erststart offline, Cache älter als drei Tage) läuft als Nicht-Abonnent in der Probe und wird beim Senderende gestoppt. Das ist dieselbe Einstufung wie in 84e2400, nur jetzt mit Stop des Videos. Hinnehmbar.

### 3. Tests sind echte Zusicherungen (Gegenproben)

Neue Tests in `receiver/src/test/java/de/merzkevin/airrelay/core/FreeTrialSessionTest.kt`: Zeile 94 (Befund 1), 111 (Befund 2), 126 (Befund 3), 141 (Abonnent), 159 (Sender kam zurück). Pin in `GuardsExistTest.kt:128-129`.

Je eine Änderung im Produktcode, Teilsatz FreeTrialSessionTest, FreeTrialTest, GuardsExistTest (61 Tests, Basis 1 rot = bekannte Umgebungsaltlast `gplOnlyPartsStayOutOfTheLibrary`):

| # | Änderung | neu rot |
|---|---|---|
| G1 | `actions.freeEnded()` entfernt (`FreeTrial.kt:355`) | anHlsVideoThatIsNotReady…, aPlayingHlsVideoStopsWithItsSender, theOldPlayerDoesNotCountTheNextTransfer |
| G2 | Stop nur bei gezählter Probe (nur Befund 2 behoben) | anHlsVideoThatIsNotReadyWhenTheSenderLeavesIsStopped |
| G3 | Stop nur bei ungezählter Probe (nur Befund 1 behoben) | aPlayingHlsVideoStopsWithItsSender, theOldPlayerDoesNotCountTheNextTransfer |
| G4 | Abo-Prüfung `if (!LicenseGate.subscribed())` zu `if (true)` | aSubscriberIsNotStoppedWhenTheSenderLeaves |
| G5 | `hls?.stop()` aus `ReceiverService.freeEnded` | GuardsExistTest.freeTrialIsWiredIntoTheService |
| G6 | `|| !stillGone()` aus `end` | aSenderThatCameBackKeepsTheVideo, aSenderThatCameInBeforeTheOldEndKeepsTheRunningTransfer |

Jeder Befund hat damit einen eigenen Test, der rot wird, wenn genau sein Teil fehlt (G2, G3). Befund 3 hängt am Stop und wird mit G1 und G3 rot.

Einschränkung: Der HLS-Player ist im Test ein Merker (`hlsPlaying`, `FreeTrialSessionTest.kt:35-50`), `freeEnded` setzt ihn zurück. Dass der echte Service wirklich `hls?.stop()` ruft, sichert nur der Textpin G5. Das ist dieselbe Art Absicherung wie bei `timeUp` und `countFailed`, für einen JVM-Test angemessen.

Hinweis zu G4: Der erste Teil des Abonnententests (Abo von Anfang an) bleibt auch ohne Abo-Prüfung grün, weil dann gar keine Probe läuft. Rot wird nur der zweite Teil (Abo während der Probe). Kein Mangel, nur zur Einordnung.

### 4. Kompatibilität

- Gelesen und geschrieben wird weiter nur `airrelay_usage` / `trial_transfers_used` (Int), über `TrialCounter` (`FreeTrial.kt:162`, `168`, `172`). 28351c3 ändert daran nichts, der Diff enthält keinen Speicherzugriff im Produktcode.
- `receiver/contract/compat-contract.txt`: Blob `c264d70f…` in 1d19474 (v0.1.8), 84e2400 und 28351c3 identisch. Kein Diff unter `receiver/contract/`, kein neuer Schlüssel. `trial_transfers_used int` steht unverändert seit `released/compat-contract-0.1.8.txt:33`.
- Sticks mit 0.1.7 (Schlüssel fehlt, liest 0), Sticks mit 0.1.8 (Wert bleibt, gleiche Bedeutung), Downgrade auf 0.1.8 oder 0.1.7: wie im Bericht zu 84e2400, durch 28351c3 unverändert. Vorhandene Zählerstände bleiben korrekt.

### 5. Restfälle

| Fall | Ergebnis am Code |
|---|---|
| Abbruch mitten im Laden (HLS puffert) | `freeEnded` stoppt den Player, nichts gezählt, kein Weiterlaufen. Test Zeile 94. |
| Zwei Sender nacheinander | Erster geht: Probe endet, Player gestoppt. Zweiter startet neue Probe, wird erst bei eigenem Bild gezählt. Test Zeile 126. Überlappend (zweiter verbindet vor dem Ende des ersten): `stillGone` hält die Probe und das Video, Test Zeile 159. |
| Probe endet während Spiegeln mit Ton ohne Bild (B4) | Zeitende: `timeUp` (`ReceiverService.kt:453-457`) ruft `stopMirroring()` mit `nativeDisconnect`, Ton endet. Senderende: `nativeAudioStop` in `onConnectionDestroy`. Unverändert ungezählt bei Decoderfehler, aber begrenzt. Kein Gratis-Weg. |
| Gerät ohne Netz | Zähler ist lokal, Zählen und Stop brauchen kein Netz. Abo-Einstufung siehe Befund 2. |
| HLS-Verbindung schließt, andere Verbindung bleibt | Kein `onLastSenderGone`, Probe läuft weiter, Timer begrenzt auf 15 Minuten. Kein Gratis-Weg. |

### 6. Geringfügig: kurzes Fenster zwischen Probenende und Stop

`FreeTrial.kt:352-355`: `end` gibt die Sperre frei, `changed()` und `freeEnded()` laufen danach. Verbindet in genau diesem Fenster ein neuer Sender, macht Pairing, SETUP und `/play`, und wird sein `/play` vor dem Stop gepostet, stoppt der alte Stop das neue Video. Ebenso könnte ein noch wartender Takt des alten Players die neue Probe zählen. Das Fenster liegt im Bereich von Mikrosekunden, ein AirPlay-Handshake dauert Millisekunden. Zulasten des Nutzers, kein Gratis-Weg. Kein Handlungsbedarf.

## JVM-Tests Modul receiver

Hilfsprojekt im Scratchpad wie im Bericht zu 84e2400 (Gradle 8.14.3, Kotlin 2.1.0, JUnit 4.13.2, JDK 21, Abhängigkeiten über repo1.maven.org). Hauptquellen `core/`, Tests `core/`, `nativecode/`, `res/` ohne die zwei Robolectric-Dateien, Testressourcen, Arbeitsverzeichnis `receiver/`.

| Stand | Tests | grün | rot |
|---|---|---|---|
| 84e2400 | 270 | 265 | 5 |
| 28351c3 | 275 | 270 | 5 |

Plus 5 = die fünf neuen Tests in FreeTrialSessionTest. Die 5 roten sind in beiden Ständen dieselben bekannten Umgebungsaltlasten:

- `BuildReleaseScriptTest` (2): Sandbox setzt `GIT_ASKPASS`, `GIT_CONFIG_*`.
- `EntitlementCacheTest.failedWriteReportsFalseAndKeepsTheOldFile`: läuft als root.
- `NativeHostTest`: `airrelay.hostNative` nicht gesetzt (kein Native-Build).
- `GuardsExistTest.gplOnlyPartsStayOutOfTheLibrary`: NullPointerException, Native-Quellen (Submodule) fehlen.

`GuardsExistTest.freeTrialIsWiredIntoTheService` mit dem neuen Pin ist grün.

## Nicht geprüft

- **Gerät:** Kein Lauf auf einem Fire-TV-Stick, in der Cloud nicht möglich. Insbesondere offen: iPhone bricht während HLS-Puffern ab (Flugmodus, WLAN aus, App beendet), Video stoppt sichtbar; Wechsel Spiegeln zu Video und zurück ohne ungewollten Stop; Abonnent sieht Video nach Senderabbruch weiterlaufen.
- `ReceiverService.kt` und `HlsVideoFactory.kt` nicht kompiliert (Android-SDK fehlt), nur gelesen.
- Robolectric (UsageStoreTest, ScreenFitTest, TrialAndRatingScreenTest, OpenAlertTest, RefusalAlertTextTest), AGP-Build, lint.
- Native-Tests und Native-Build, Verhalten der UxPlay-Verbindungen beim HLS-Wechsel nur am Patch gelesen.
