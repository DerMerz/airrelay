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
