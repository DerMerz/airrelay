# Prüfbericht Gratisprobe, Commit 84e2400

Geprüft: Zweig `claude/firetv-free-trial-transfers-7sngkq`, Commit 84e2400 gegen Elterncommit 1d19474 (Tag v0.1.8). Grundlage ist der Code und eigene Testläufe, nicht `docs/GRATISPROBE-BERICHT.md`. Produktcode wurde nicht geändert.

## Urteil: NACHARBEIT

Die Zählung bei Bild oder Ton ist sauber gebaut, die Tests bestätigen den Bericht. Es gibt aber einen neuen Weg, auf dem HLS-Video läuft und keine Probe gezählt wird (Befund 1). Er ist am Code belegt, nicht am Gerät.

## Befunde

### 1. HLS kann ungezählt laufen (neu durch 84e2400, plausibel, nicht am Gerät belegt)

Ablauf:

1. Sender macht SETUP: `onSenderAsks` startet die Probe, gezählt wird noch nicht.
2. Sender schickt `/play`: `onVideoPlay` lässt zu (`admitsSender`, `freeSinceMs >= 0`), der Player puffert.
3. Die Verbindung fällt weg, bevor der Player `STATE_READY` meldet (iPhone ins Flugmodus, WLAN aus, App beendet). `onConnectionDestroy` ruft `trial.onLastSenderGone`, die Probe endet ungezählt (`freeSinceMs = -1`).
4. Der Player wird dabei nicht gestoppt: `onConnectionDestroy` (`ReceiverService.kt:422-435`) ruft kein `hls?.stop()`. Der native Weg stoppt bei `RESET_TYPE_HLS_CONN_CLOSED` nur, wenn der Player schon bereit **und** pausiert ist (`android_raop_callbacks.c:321-327`). Beim Puffern ist er weder noch.
5. Der Player wird bereit, `hlsReporter` ruft `onMediaArrived`, das wegen `freeSinceMs < 0` sofort zurückkehrt (`FreeTrial.kt:321`). Es wird nichts gezählt, und es gibt kein Zeitlimit mehr, weil der Timer der beendeten Probe nichts mehr tut.

Folge: ein ganzer Film ohne Probe und ohne 15-Minuten-Grenze, beliebig oft wiederholbar. In 0.1.8 war dieser Weg gezählt (Zählung beim SETUP), das fehlende Zeitlimit nach Abbruch gab es dort schon (siehe Befund 2).

Vorschlag: Eine Probe, die beim Ende (`end`) nicht gezählt ist, beendet auch HLS (z. B. `onLastSenderGone` meldet zurück, ob die Probe ungezählt endete, und der Service ruft dann `hls?.stop()`). Alternativ HLS beim angenommenen `/play` zählen. Dazu ein Test in `FreeTrialSessionTest` und ein Pin in `GuardsExistTest`.

### 2. HLS läuft nach Senderabbruch ohne Zeitlimit weiter (Altlast, schon in 0.1.8)

Gleiche Ursache wie Befund 1, aber mit bereits gezählter Probe: Spielt der Player schon, wenn der Sender wegfällt, endet die Probe in `onLastSenderGone`, der Player läuft weiter und der Timer greift nicht mehr. Eine Probe reicht so für beliebig lange Wiedergabe. Nicht durch 84e2400 verursacht, aber mit Befund 1 zusammen zu beheben.

### 3. Geringfügig: alter HLS-Player kann die nächste Probe vorzeitig zählen

Läuft nach Befund 2 noch ein Player und ein neuer Sender startet eine Probe, zählt der nächste `hlsReporter`-Takt (ready) diese Probe sofort, auch wenn der neue Sender noch kein Bild hat. Zulasten des Nutzers, kein Gratis-Weg. Erledigt sich mit Befund 1.

### 4. Geringfügig: Ton beim Spiegeln ohne Bild wird nicht gezählt

Ton mit `usingScreen = true` zählt nicht. Startet der Decoder nicht (`VideoRenderer.kt:270-272`, `decoder could not be started`), hört man Ton, ohne dass gezählt wird. Das 15-Minuten-Limit greift aber, danach Sperrbildschirm. Nur bei Decoderfehler, kein praktikabler Gratis-Weg.

### 5. TrialTextWidthTest: misst das Richtige, mit Unschärfen

Er liest die Spaltenbreite aus `activity_main.xml` (960 − 72 − 56 − 300 − 32 = 500 dp) und pinnt sie, nimmt Schriftgröße und Innenabstände von `trial_counter` und `trial_continue` aus dem Layout und prüft alle Pluralformen in 12 Sprachen mit 1 bis 3. Die Verschachtelung stimmt: `trial_row` liegt in der Spalte mit `layout_width=0dp` neben dem Hero-Bild, ohne weiteren Innenabstand. Damit misst er eine echte Abschneidegefahr.

Unschärfen:

- Der Knopf nutzt `sans-serif-medium` (Stil `TvButton`), gemessen wird mit `Font.PLAIN`. Medium ist breiter. Bei 464 von 500 dp bleibt genug Luft, der Aufschlag von 5 % deckt das ab.
- Die Messung hängt von der JVM-Schrift ab (hier Inter per fontconfig, auf dem Mac eine andere). Das Ergebnis ist nicht reproduzierbar zwischen Rechnern.
- Ein zu breiter Zähler würde umbrechen, nicht abgeschnitten (kein `ellipsize`, kein `maxLines`, das prüft der zweite Test). Abschneiden droht eher beim Knopf, der gequetscht wird.

Kein Blocker. Die echte Prüfung bleibt ScreenFitTest (Robolectric), der hier nicht lief.

## 1. Abwärtskompatibilität

- `receiver/contract/compat-contract.txt`: Blob-Hash in 1d19474 und 84e2400 identisch (`c264d70f…`), also byteweise unverändert. Kein Diff unter `receiver/contract/`.
- Kein neuer Schlüssel. `trial_transfers_used int` steht seit `compat-contract-0.1.8.txt` im Vertrag, in `compat-contract-0.1.7.txt` fehlt er.
- **Sticks mit 0.1.7:** Schlüssel fehlt, `TrialCounter.used` liest 0, drei Proben. Korrekt.
- **Sticks mit 0.1.8:** Wert bleibt, Bedeutung (gezählte Proben) unverändert. Durch frühe SETUP-Zählung verlorene Proben werden nicht erstattet. Vertretbar, so im Bericht dokumentiert.
- **Abonnenten:** `onMediaArrived` kehrt bei `subscribed()` zurück, die Rückgabe bei Abo während der Probe gilt nur noch für gezählte Proben (`counted && …`). Abonnenten schreiben den Zähler nie.
- **Downgrade:** 0.1.8 liest denselben Int und zählt wieder beim SETUP. 0.1.7 ignoriert den Schlüssel. 84e2400 schreibt nur Int, also kein Typfehler in 0.1.8.
- **Kaputter Wert:** `UsageStore` fängt ClassCastException, `TrialCounter` fängt RuntimeException und klemmt auf 0..3. Gegenprobe zur Klemmung selbst gemacht (rot, siehe unten). Der UsageStore-Teil ist Robolectric und lief nicht.

## 2. Doppelt oder gar nicht gezählt

| Fall | Ergebnis am Code |
|---|---|
| Spiegeln plus Ton gleichzeitig | Ton beim Spiegeln hat `usingScreen = true`, ruft nicht. Selbst bei zwei Aufrufen schützt `counted`. Einmal gezählt. |
| HLS nach Spiegeln, gleiche Sitzung, Verbindung bleibt | Probe läuft weiter, `counted` bleibt true. Einmal gezählt. |
| HLS nach Spiegeln, Spiegelverbindung zuerst ganz weg | Neue Probe, neue Zählung beim HLS-ready. Wie in 0.1.8. |
| Reconnect | `onLastSenderGone` beendet, neues SETUP startet neue Probe, `firstFrameSeen` wird bei jedem Decoderstart zurückgesetzt (`VideoRenderer.kt:274`), also erneut gezählt. Nach Zeitende 5 Minuten Sperre wie bisher. |
| Mehrere Sender nacheinander | Je Probe eine Zählung beim ersten Bild. Überlappende Sender laufen in der bestehenden Probe mit. |
| Abo während der Probe | Vor dem Bild: nichts gezählt. Nach dem Bild: beim nächsten Takt Rückgabe. |
| Inhalt läuft ohne Meldung | Ja, über HLS: Befund 1. Spiegeln und Ton: nein, außer Befund 4. |

## 3. Wiederholte Abbrüche kurz vor dem Bild

Kein Gewinn an sichtbarer Zeit. Jeder Abbruch vor dem Bild beendet die Probe ohne Zählung, die nächste startet mit neuen 15 Minuten, aber in dieser Zeit wurde kein Bild und kein Ton geliefert. Sobald Bild kommt, wird gezählt. Ausnahme ist Befund 1: der Abbruch vor HLS-ready lässt den Player weiterlaufen.

## 4. Tests

JVM-Hilfsprojekt im Scratchpad (Gradle 8, Kotlin 2.1.0, JUnit 4.13.2, JDK 21). Hauptquellen nur `core/`, Tests `core/`, `res/` (ohne die zwei Robolectric-Dateien), `nativecode/`, Testressourcen, Arbeitsverzeichnis `receiver/`.

| Stand | Tests | grün | rot |
|---|---|---|---|
| 1d19474 | 260 | 255 | 5 |
| 84e2400 | 270 | 265 | 5 |

Die 5 roten sind in beiden Ständen dieselben, Ursache aus der Fehlermeldung:

- `BuildReleaseScriptTest` (2): Sandbox setzt `GIT_CONFIG_*` und `GIT_ASKPASS`.
- `EntitlementCacheTest.failedWriteReportsFalseAndKeepsTheOldFile`: läuft als root.
- `NativeHostTest`: `airrelay.hostNative` nicht gesetzt (kein Native-Build).
- `GuardsExistTest.gplOnlyPartsStayOutOfTheLibrary`: NullPointerException, Native-Quellen fehlen.

Eigene Gegenproben (je eine Zeile geändert, danach zurückgesetzt):

| # | Änderung | rot |
|---|---|---|
| P1 | `counted` aus der Bedingung in `onMediaArrived` | thePictureCountsOncePerTransfer, aSecondConnectionDuringAFreeTransferIsNotCounted, aSenderThatCameInBeforeTheOldEndKeepsTheRunningTransfer |
| P2 | Abo-Prüfung aus `onMediaArrived` | aSubscriptionBeforeThePictureCountsNothing |
| P3 | Klemmung `coerceIn(0, 3)` zu `coerceAtLeast(0)` | aDamagedCounterIsReadAsZeroOrClamped, zeroToFourUsedTransfers |
| P4 | `trial.onMediaArrived()` aus `onFirstFrameRendered` | GuardsExistTest.freeTrialIsWiredIntoTheService (plus bekannter Umgebungsfehler) |

Alle vier rot wie im Bericht (G2, G3, G7, G13). Für Befund 1 gibt es keinen Test, der rot werden könnte.

## Nicht geprüft

- Echter Fire-TV-Stick: nichts davon. Befund 1 ist aus dem Code abgeleitet, Verhalten des iPhones beim Abbruch während HLS-Puffern nicht beobachtet.
- Robolectric (UsageStoreTest, ScreenFitTest, TrialAndRatingScreenTest, OpenAlertTest, RefusalAlertTextTest), AGP-Build, lint: Android-SDK fehlt.
- `ReceiverService.kt` und `UsageStore.kt` wurden nicht kompiliert.
- Native-Tests und Native-Build.
- Restliche 13 Gegenproben des Berichts nicht nachgestellt.
