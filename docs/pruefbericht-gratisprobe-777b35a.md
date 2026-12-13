FREIGABE ZUR GERÄTEPROBE

# Prüfbericht Gratisprobe, Commit 777b35a

Geprüft: Zweig `claude/firetv-free-trial-transfers-7sngkq`, nur das Delta 28351c3..777b35a (Commits 85e08d7, 4075d01, 777b35a; 4 Dateien). 28351c3 ist mit `docs/pruefbericht-gratisprobe-28351c3.md` (Zweig `pruefbericht/gratisprobe-28351c3`) bereits freigegeben. Produktcode wurde nicht geändert. Bezahlte APIs: 0 Aufrufe.

**Kein Android-SDK, kein Gerät in der Cloud.** Ein Ausführungsversuch des TrialTextWidthTest in einem Hilfsprojekt (Gradle 8.14.3, Robolectric 4.14.1 aus Maven Central) scheiterte an `androidx.test:monitor:1.7.2`: das liegt nur auf Google Maven, das auf dl.google.com umleitet, und dieser Host ist in dieser Umgebung gesperrt. Frage 3 ist deshalb aus dem Code beurteilt, nicht gelaufen.

## Urteil

Das Delta ändert für Nutzer nichts Sichtbares, die Baseline versteckt heute keinen echten Fehler, der neue Test misst echt und kann rot werden. Kompatibilität ist gewahrt. Die Befunde 2 bis 4 sind Hinweise ohne Blockerwirkung für die Geräteprobe; Befund 2 sollte vor dem Store-Build erledigt sein.

## 1. SDK_INT-Schutz in `showOpenAlert`: kein Verhaltenswechsel

- Einziger Aufrufer: `ReceiverService.kt:613` `if (needsFullScreenAlert(Build.VERSION.SDK_INT) && !MainActivity.visible) showOpenAlert(reason)`.
- `needsFullScreenAlert` ist `sdkInt >= 29` (`core/ReceiverConfig.kt:58`), im Delta unverändert, gepinnt durch `DecisionTablesTest.kt:197`.
- Der neue Schutz `if (Build.VERSION.SDK_INT < 29) return` (`ReceiverService.kt:621`) ist also exakt dieselbe Bedingung wie beim Aufrufer. Auf API 25 bis 28 wurde `showOpenAlert` schon in 28351c3 nie erreicht; auf API 29+ greift der Schutz nie. Es verschwindet keine Meldung.
- Was ein Nutzer auf API 28 (Fire OS 7) sieht, wie in 28351c3: `bringToFront` startet `MainActivity` per `startActivity` mit `FLAG_ACTIVITY_NEW_TASK | REORDER_TO_FRONT` (`ReceiverService.kt:606-611`). Aus einem Vordergrunddienst ist das bis Android 9 erlaubt, die App kommt mit dem Sperr- bzw. Ablehnungsbildschirm nach vorn. Keine Benachrichtigung, kein Vollbild-Intent. Auf API 25 (Fire OS 6) gleich.
- Nutzen des Schutzes: lint (NewApi für `NotificationChannel`, API 26) wird an der Stelle selbst erfüllt statt per Baseline unterdrückt. Richtig gelöst, die Begründung im Kommentar stimmt (ein `NoClassDefFoundError` würde vom `catch (e: Exception)` nicht gefangen).

## 2. lint-baseline.xml: Einträge einzeln

Die Baseline hat `variant="all"`, lint gleicht Einträge über ID, Datei und Meldungstext ab, nicht über die Zeile. Ein Eintrag deckt also auch einen künftigen Fehler mit gleichem Text in derselben Datei.

| # | ID | Ort | Einordnung | Beleg |
|---|---|---|---|---|
| B1 | NotificationPermission | `ReceiverService.kt:635` (`nm.notify`) | harmlos | Fehlt nur im Amazon-Build: `src/amazon/AndroidManifest.xml` deklariert `POST_NOTIFICATIONS` nicht (0 Treffer), Fire OS ist höchstens Android 11, dort keine Laufzeitberechtigung. Play deklariert sie (`src/play/AndroidManifest.xml:13`). Ein Verlust in Play wäre von der Baseline gedeckt, wird aber von `ui/NotificationPermissionTest.kt:84` erkannt. Restrisiko nur, falls Amazon je ein Fire OS auf Android 13+ ausliefert: die Öffnen-Meldung fiele dort still weg. |
| B2 | MissingClass `ResponseReceiver` | `src/play/AndroidManifest.xml:20` | harmlos | Zeile ist `tools:node="remove"`, die Klasse soll in Play fehlen. Gepinnt durch `StoreFlavorGuardTest.kt:70`. |
| B3 | MissingClass `PurchasingService` | `src/play/AndroidManifest.xml:21` | harmlos | wie B2, `StoreFlavorGuardTest.kt:71`. |
| B4 | MissingClass `ResponseReceiver` | `src/main/AndroidManifest.xml:48` | harmlos | Klasse kommt im Amazon-Build aus `amazon-appstore-sdk:3.0.9` (`build.gradle.kts`, `amazonImplementation`), in Play wird der Eintrag entfernt. Meldung entsteht nur bei der Gesamtauswertung über alle Varianten. |
| B5 | MissingClass `PurchasingService` | `src/main/AndroidManifest.xml:57` | harmlos | wie B4. |
| B6 | MissingLeanbackLauncher | `src/play/AndroidManifest.xml:2` | harmlos | Das Play-Fragment allein hat keine Activity; `src/main/AndroidManifest.xml:37` hat `LEANBACK_LAUNCHER`, gepinnt durch `StoreFlavorGuardTest.kt:83`. |
| B7 | ImpliedTouchscreenHardware | `src/play/AndroidManifest.xml:2` | harmlos | `src/main/AndroidManifest.xml:17` setzt `touchscreen required="false"`, gepinnt durch `StoreFlavorGuardTest.kt:84`. |
| B8 | ForegroundServiceType | `ReceiverService.kt:663` | heute harmlos, **Versteck-Risiko** | `src/main/AndroidManifest.xml:44` hat `android:foregroundServiceType="connectedDevice"`. Die Meldung ist eine Fehlauswertung. Aber: genau dieser Meldungstext an genau dieser Datei ist auch das, was lint meldet, wenn das Attribut wirklich fehlt. Kein Test pinnt das Attribut (`grep connectedDevice src/test` leer). Siehe Befund 2. |
| B9 | ForegroundServiceType | `ReceiverService.kt:665` | wie B8 | Zweig für API < 29, dort ohne Typ, unkritisch; Risiko wie B8. |

Kein Eintrag versteckt heute einen echten Fehler. Der Kommentar in `build.gradle.kts` („Nothing new may join it“) gilt nur für neue IDs oder neue Dateien, nicht für Rückfälle mit gleichem Text (B8, B9).

## 3. TrialTextWidthTest: misst echt, kann rot werden

Nicht ausgeführt (siehe oben). Am Code:

- `@GraphicsMode(NATIVE)` und `@Config(sdk = [34])`: `Paint.measureText` läuft durch den echten Android-Textsatz (Minikin), nicht durch den Legacy-Schatten.
- Drei Sicherungen gegen eine leere oder falsche Messung:
  - `widthDp` prüft jedes Zeichen mit `paint.hasGlyph` (kein Tofu) und `w > 0`.
  - `aTooLongCounterIsCaught`: ein langer französischer Text muss die Spalte sprengen. Lieferte die Messung Unsinn (0 oder Legacy-Werte von etwa 1 px pro Zeichen), wäre dieser Test rot.
  - `fontsAreTheOnesOfTheViews`: medium muss breiter messen als regular. Löste `Typeface.create("sans-serif-medium")` nicht auf, wäre der Test rot. Zusätzlich gepinnt: Zähler ohne eigene Schrift, `TvButton` mit `sans-serif-medium` (`values/themes.xml:58`).
- Die Werte stammen aus dem Layout (`activity_main.xml:174-196`: Zähler 16sp, Padding 16+16; Knopf 16sp, Padding 20+20, Abstand 12), Spalte 500 dp aus dem Layout errechnet und gegen 500 gepinnt. Beide Views sind `TextView`, kein `textAllCaps`.
- Ergebnis: ein zu langer Text in einer Sprache führt zu `tooWide` nicht leer, also rot. Der Test kann rot werden.

Grenzen (kein Mangel des Deltas, aber für die Geräteprobe wichtig):

- Gemessen wird mit den AOSP-Schriften aus Robolectric android-all 34, nicht mit den Schriften auf dem Stick. Der Puffer (15 % allein, 5 % mit Knopf) deckt Abweichungen nur begrenzt; 5 % ist knapp.
- Siehe Befund 3 zur Formel mit Knopf.

## 4. Kompatibilität

- `git diff --stat 28351c3 777b35a -- receiver/contract`: leer. `receiver/contract` unverändert.
- versionCode 9 → 10, versionName 0.1.8 → 0.1.9 (`build.gradle.kts:71-72`). Nur steigend.
- Produktcode-Änderung im Delta ist allein die Rückkehr in `showOpenAlert`. Kein Speicherzugriff, kein neuer persistierter Schlüssel. Weiterhin nur `airrelay_usage` / `trial_transfers_used` wie in 28351c3 geprüft.

## Befunde

1. **Freigabe-relevant: keiner.** Fragen 1 bis 4 ohne Blocker.
2. **Hinweis (vor Store-Build erledigen):** Baseline-Einträge B8/B9 (ForegroundServiceType, `ReceiverService.kt`) würden einen echten Verlust von `android:foregroundServiceType="connectedDevice"` in `src/main/AndroidManifest.xml:44` verdecken. Auf Android 14+ (Google TV, Play) bricht `startForeground` mit Typ dann zur Laufzeit ab. Empfehlung: in `StoreFlavorGuardTest` eine Zeile `assertTrue(m.contains("android:foregroundServiceType=\"connectedDevice\""))` ergänzen, wie für `LEANBACK_LAUNCHER` und `touchscreen`.
3. **Hinweis (Altlast, nicht im Delta):** `TrialTextWidthTest.kt`, Zeile `val withButton = (alone + buttonDp) / SAFETY * SAFETY_WITH_BUTTON`. Der Faktor 1.05/1.15 trifft auch die festen dp-Abstände (32 + 52 = 84 dp), die damit um etwa 7 dp zu klein gerechnet werden. Bei 5 % Puffer ist das ein spürbarer Teil der Reserve. Empfehlung: nur die Textbreiten skalieren, Abstände unskaliert addieren.
4. **Hinweis (nicht nachprüfbar hier):** Der Test lief in der Cloud nicht. Der Mac-Lauf muss `TrialTextWidthTest` grün zeigen; zur Sicherheit eine Gegenprobe (einen `trial_remaining`-Text künstlich verlängern, Test muss rot werden). Auf dem Stick bei der Geräteprobe die Zeile Zähler plus „Gratis weiter“-Knopf nach einem Zeitende in der längsten Sprache ansehen.

## Nicht geprüft

- Lauf von TrialTextWidthTest und lint (kein Android-SDK, dl.google.com gesperrt).
- Gerät: Fire OS 6/7/8, Google TV.
