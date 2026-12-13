# Befunde 2 und 3 aus pruefbericht-gratisprobe-777b35a

Basis: 777b35a (Zweig claude/firetv-free-trial-transfers-7sngkq, Version 0.1.9). Nur Testcode, kein Produktcode, keine Versionsnummer, kein Manifest geändert.

## Befund 2: foregroundServiceType im Manifest gepinnt

- Datei: `receiver/src/test/java/de/merzkevin/airrelay/core/StoreFlavorGuardTest.kt`, Test `tvManifestIsInPlace`.
- Neu: `assertTrue(..., m.contains("android:foregroundServiceType=\"connectedDevice\""))`, im Stil der Zeilen für `LEANBACK_LAUNCHER` und `touchscreen`.
- Grund: Die lint-Baseline-Einträge B8/B9 (ForegroundServiceType, `ReceiverService.kt`) würden einen echten Verlust des Attributs verdecken. Auf Android 14+ bricht `startForeground` dann zur Laufzeit ab. Jetzt fällt ein Verlust im Unit-Test auf.
- Gegenprobe: in `receiver/src/main/AndroidManifest.xml` Zeile 44 `android:foregroundServiceType="connectedDevice" />` durch `/>` ersetzen. Erwartet: `StoreFlavorGuardTest.tvManifestIsInPlace` rot mit "startForeground fails on Android 14+ without it".

## Befund 3: Sicherheitsfaktor nur auf Textbreiten

- Datei: `receiver/src/test/java/de/merzkevin/airrelay/res/TrialTextWidthTest.kt`.
- `widthDp` liefert jetzt die reine gemessene Textbreite, ohne Faktor.
- Zähler allein: `counterText * SAFETY + counterPad` (wie bisher, rechnerisch gleich).
- Mit Knopf: `(counterText + buttonText) * SAFETY_WITH_BUTTON + counterPad + buttonPad`. Vorher `(alone + buttonDp) / SAFETY * SAFETY_WITH_BUTTON`, wodurch die festen 84 dp (Polster und Abstand) mit etwa 0,91 geschrumpft wurden, also rund 7 dp zu klein. Jetzt werden sie unskaliert addiert; die Prüfung mit Knopf ist damit etwas strenger.
- `aTooLongCounterIsCaught`: `widthDp(long, 16) * SAFETY + 32`, rechnerisch unverändert.
- Absicht, Faktoren (1.15 / 1.05), Spaltenbreite 500 dp und Mindestanzahl der geprüften Texte unverändert.
- Gegenprobe: in `receiver/src/main/res/values/strings_trial.xml` Zeile 6 `<item quantity="other">%d free transfers left</item>` ersetzen durch `<item quantity="other">%d free transfers are still left on this television for you today</item>`. Erwartet: `TrialTextWidthTest.theCounterFitsOnOneLineInEveryLanguage` rot, Meldung nennt den Standardtext ("" Locale) mit Breite über 500 dp.

## Nicht geprüft

- Kein Testlauf, kein Kompilieren, kein lint: die Cloud hat kein Android-SDK. Beide Gegenproben und der grüne Lauf stehen für den Mac-Lauf aus.
- Ob ein heute vorhandener Text durch die strengere Knopf-Formel neu rot wird, ist ohne Messung offen. Falls ja, ist das ein echter Befund am Text oder Layout, kein Grund, die Formel zurückzunehmen.
- Bezahlte APIs: 0 Aufrufe. Keine Schlüssel berührt.

## Mac-Lauf 13.12.2026 (eb460fd und fe3738d)

Protokolle liegen außerhalb des Repos (Scratch des Engineers); hier die Zahlen zum Wiederholen.

- eb460fd, `clean` plus `testPlayDebugUnitTest testAmazonDebugUnitTest testAmazonReleaseUnitTest lintAmazonDebug lintPlayDebug lintAmazonRelease`: playDebug 386 Tests 0 rot, amazonDebug 335/0, amazonRelease 335/0 (je 1 übersprungen). lint 0 Fehler in allen drei. Die 12 roten amazonDebug-Tests von 777b35a kamen nur mit `-PairrelayIdSuffix=.dev`; ohne Suffix ist amazonDebug grün.
- Gegenproben auf eb460fd: Attribut weg rot (tvManifestIsInPlace), langer Standardtext rot (505 dp), Knopf-Polster 20 auf 120 dp rot (545 dp mit Knopf). Alte Knopf-Formel zurück blieb GRÜN: die Formel war nicht festgelegt.
- fe3738d schließt das: `aloneDp`/`withButtonDp` sind die eine Stelle der Rechnung, `theSafetyFactorScalesTextsNotPaddings` nagelt Festwerte fest, `aTooLongButtonIsCaught` prüft den Pfad mit Knopf, `tvManifestIsInPlace` prüft den Typ am Element von ReceiverService und die Berechtigung FOREGROUND_SERVICE_CONNECTED_DEVICE.
- fe3738d, derselbe volle Lauf: playDebug 388/0, amazonDebug 337/0, amazonRelease 337/0 (je 1 übersprungen), lint 0 Fehler.
- Gegenproben auf fe3738d, jede rot und zurückgebaut: alte Formel in `withButtonDp` (399 erwartet, 391,70 gemessen); Knopftext aus der Summe (aTooLongButtonIsCaught und Festwerttest rot); Berechtigung entfernt; Typ von ReceiverService zu PurchasingService verschoben, die Zeichenkette steht weiter im Manifest (rot über die Eingrenzung aufs Element).
- lint ist für diesen Verlust KEIN Wächter: Ohne das Attribut meldet lintAmazonRelease 0 Fehler (die Baseline-Einträge ForegroundServiceType bleiben dort unpassend), lintPlayDebug filtert mit und ohne Attribut gleich 8 Fehler über die Baseline. Wächter ist allein der Unit-Test: mit entferntem Attribut scheitert `assembleAmazonRelease` an `testAmazonReleaseUnitTest`, `packageAmazonRelease` läuft nicht, es entsteht kein APK.
- Zusammengeführte Manifeste (amazonDebug, amazonRelease, playDebug) und das Release-APK tragen am ReceiverService-Element `foregroundServiceType="connectedDevice"` und die Berechtigung.
- Release-APK fe3738d (amazonRelease, Upload-Key): versionCode 10, versionName 0.1.9, targetSdk 36, Signatur v2, Zertifikat SHA-256 9b305bbdfdaba06171cdfb7c8082ff14cfac50a9598f42bd4ea621dec7e449c8 (gleich `UPLOAD_CERT_SHA256` in tools/build_release.sh). Kein Store-Bau: der kommt nur über build_release.sh vom öffentlichen Tag.
- Vertrag: Tree-Hash von `receiver/contract` in v0.1.8, 777b35a, eb460fd und fe3738d gleich 092536795135e48499d92762ebfd5d254197cdbd; `compat-contract.txt` gleich `released/compat-contract-0.1.8.txt`.
