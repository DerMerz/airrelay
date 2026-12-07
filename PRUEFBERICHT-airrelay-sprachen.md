# Prüfbericht AirRelay: Sprachen, Gratisprobe, Bewertungsbitte

Zweig `cloud/airrelay-sprachen-2026-12-07`, Stand 07.12.2026. Drei Commits auf 0.1.7 (ba88195):

| Teil | Commit | Inhalt |
|---|---|---|
| 1 | 594df03 | Sprachen |
| 2 | aa869c8 | Gratisprobe (T-AIRRELAY-GRATISPROBE) |
| 3 | a74696c | Bewertungsbitte (T-AIRRELAY-BEWERTUNG) |

versionCode und versionName sind unverändert (8 / 0.1.7). Bezahlte APIs: 0 Aufrufe. Die Übersetzungen sind selbst erstellt.

## Wichtig vorab: kein Gradle/AGP-Build möglich

Die VM hat kein Android-SDK. dl.google.com ist vom Netz gesperrt (403 vom Proxy), und darüber laufen auch maven.google.com, die SDK-Plattform, AGP, Media3 und die Play Billing Library. `./gradlew` mit AGP, lint und die Robolectric-Tests (ScreenFitTest, WifiHintTest, UsageStoreTest, testPlay, testAmazon) liefen deshalb **nicht**.

Gelaufen ist stattdessen:

- **Alle reinen JVM-Unit-Tests** unter `src/test/java/.../core` und `.../res`. Dafür gab es ein Hilfs-Gradle-Projekt (Kotlin 2.1.0, JUnit 4.13.2) außerhalb des Repos. Es nutzt die Quellen und Testressourcen des Repos unverändert, Arbeitsverzeichnis `receiver/`.
- **Kompilierprüfung des App-Codes** (Amazon-Flavor + Debug-Quellset, `allWarningsAsErrors`). Kompiliert wurde gegen `org.robolectric:android-all:14` und `amazon-appstore-sdk:3.0.9` von Maven Central. Die R- und BuildConfig-Klassen wurden aus `res/` erzeugt. Einzige Ausnahme: `HlsVideoFactory.kt` (Media3) wurde durch einen Stub ersetzt. Ergebnis: **kompiliert fehlerfrei** nach Teil 2 und nach Teil 3. Der Play-Flavor wurde nicht kompiliert (Billing-AAR nicht erreichbar), dort wurde aber auch kein Code geändert.

**Auf dem Mac vor dem Release nachholen:** `./gradlew :receiver:lintAmazonRelease :receiver:testAmazonDebugUnitTest :receiver:testPlayDebugUnitTest`. ScreenFitTest prüft jetzt alle 12 Sprachen (2 × 12 × 5 Schriftgrößen) und läuft entsprechend länger.

## 1) Sprachen

### Liste und Quelle

Quelle ist die Amazon-Entwicklerdoku "Distribute Your App Internationally" (https://developer.amazon.com/docs/app-submission/distribute-your-app-internationally). developer.amazon.com war aus der VM nicht direkt abrufbar (DNS/Proxy), belegt ist die Liste deshalb über die Suchtreffer dieser Seite. Dort aufgeführt: English (UK, US), Español (México, España), Français (Canada, France), Italiano, Nederlands, 日本語, Polskie, Português (Brasil, Portugal), Svenska, dazu Deutsch. Ergänzend: Release Notes des Appstores, April 2023: Niederländisch, Polnisch, Portugiesisch (Portugal) und Schwedisch kamen dazu.

| Ordner | Sprache | Hinweis |
|---|---|---|
| values | Englisch (Standard) | bestand |
| values-de | Deutsch | bestand |
| values-fr | Französisch | deckt auch fr-CA ab |
| values-es | Spanisch | deckt auch es-MX ab, neutral formuliert, "tú" |
| values-it | Italienisch | |
| values-pt-rBR | Portugiesisch (Brasilien) | |
| values-pt | Portugiesisch (Portugal) | |
| values-ja | Japanisch | |
| values-hi | Hindi | Pflicht laut Auftrag. In der gefundenen Amazon-Liste **nicht** belegt (Fire TV in Indien bietet Hindi an, eine Amazon-Doku dazu habe ich nicht erreicht) |
| values-nl | Niederländisch | |
| values-pl | Polnisch | |
| values-sv | Schwedisch | |

Nicht aufgenommen: Arabisch. Es ist in der gefundenen Liste nicht belegt und bräuchte eine RTL-Prüfung des Layouts.

Jede Sprache gibt es im Hauptset und im Play-Flavor. Platzhalter, Pluralformen nach CLDR (pl: one/few/many/other, fr/es/it/pt: one/many/other, ja: other) und Markennamen (AirPlay, AirRelay, iPhone, iPad, Fire TV, Amazon, Google Play, Apple, GNU) sind erhalten. iOS-Begriffe stehen so, wie iOS sie in der jeweiligen Sprache nennt (z. B. "Recopie de l'écran", "Duplicar pantalla", 「画面ミラーリング」). Lint: `MissingTranslation` und `MissingQuantity` sind `error` (`receiver/build.gradle.kts`).

### Feste Breiten, Textmessung

`TextWidthTest` setzt jeden Text in die Box seiner Ansicht auf der 960×540-dp-Fläche: Schriftgröße in sp und nutzbare Breite aus `activity_main.xml`, also Status-Pill, Titel, Schritte, Offer-Box, Buttons, einzeilige WLAN-Hinweise. Dann bricht er die Zeilen um wie ein TextView, mit einer echten Schrift (AWT, Fallback für Devanagari und Japanisch). 1920×1080 und 1280×720 sind beide 960×540 dp und damit für diese Messung identisch.

Regel: Bis Schriftgröße 1,3 braucht keine Sprache mehr Zeilen als Deutsch oder Englisch, denn die beiden sind per ScreenFitTest auf beiden Ausgängen nachgewiesen. Einzeilige Ansichten (`maxLines=1`) bleiben bei 1,0 einzeilig.

- Erste Messung: 90 Texte zu lang. Alle wurden gekürzt (74 Strings, z. B. fr `start_failed_title` "Démarrage impossible", ja `no_network_title` "ネット未接続"). Danach grün.
- Bei Schriftgröße 2,0 brauchen 48 Texte eine Zeile mehr als de/en. Ob das abschneidet, entscheidet nur der absolute Robolectric-Lauf (ScreenFitTest). **Nicht geprüft**, siehe oben.

## 2) Gratisprobe

- `core/FreeTrial.kt`: Die reine Funktion `trialDecision(subscribed, used, runningMs)` liefert `TrialDecision` = SUBSCRIBED, START_FREE, FREE_RUNNING, WARN, TIME_UP oder USED_UP. Ein Abo schlägt die Probe immer.
- 3 Proben zu je 15 Minuten. Die Vorwarnung kommt 1 Minute vor Ende (Pill oben im Videobild). Bei TIME_UP wird die Übertragung beendet und der Sperrbildschirm mit dem 7-Tage-Angebot und "Die Gratis-Übertragung ist nach 15 Minuten beendet." erscheint. Nach der dritten Probe kommt derselbe Sperrbildschirm mit "Du hast alle Gratis-Übertragungen genutzt."
- Zähler "Noch N Gratis-Übertragungen" (plurals, alle Sprachen) auf dem Warte- und dem Sperrbildschirm, nur ohne Abo.
- Gezählt wird beim ersten SETUP eines Senders und gespeichert per `commit()`, bevor er zugelassen wird. Lässt sich der Zähler nicht schreiben, wird die Übertragung nicht gestartet. Nach einem Neustart liest der Service den Zähler wieder (`LicenseGate.trialUsed`). Bis dahin ist die Probe geschlossen.

### Abwärtskompatibilität

- **Daten auf den Geräten:** `filesDir/entitlement.txt` ist unverändert, kein Schlüssel wurde umbenannt oder entfernt. Neu ist genau eine SharedPreferences-Datei `airrelay_usage` mit dem Zählerschlüssel `trial_transfers_used` (int).
- **Abonnenten:** Der Weg SUBSCRIBED zählt nichts und zeigt nichts an, das Verhalten ist unverändert.
- **Bestehende gesperrte Installationen:** Dort fehlt der Schlüssel, er wird als 0 gelesen. Diese Geräte bekommen also ihre drei Proben (getestet: `counterSurvivesARestartAndStartsAtThreeOnOldDevices`).
- **Installierte Builds:** 0.1.7 kennt `airrelay_usage` nicht und ignoriert die Datei. Ein Downgrade verliert nichts.
- **Persistenzvertrag:** `contract/compat-contract.txt` wurde vorgefunden und ist nur additiv gewachsen (Diff ausschließlich `+`): `persistence: getSharedPreferences`, `stored-file: shared_prefs/airrelay_usage.xml` und die Schlüsselzeilen. Neu ist `contract/released/compat-contract-0.1.7.txt`, der eingefrorene Vertrag von 0.1.7. Der neue Test `everyReleasedPromiseIsKept` verlangt, dass jede Zeile eines veröffentlichten Vertrags weiter versprochen wird.

## 3) Bewertungsbitte

- `core/RatingPrompt.kt`: Die reine Funktion `ratingDecision(subscribed, successDays, laterCount, daysSinceLater, done)` liefert `RatingDecision` = NEVER, NOT_SUBSCRIBED, TOO_FEW_DAYS, WAIT_AFTER_LATER oder ASK.
- Nur Abonnenten werden gefragt, und erst nach mindestens 5 Tagen mit erfolgreicher Übertragung (erstes Bild oder Ton). Jeder Kalendertag zählt einmal, die Zeitzone ist die des Geräts.
- Antworten: "Später" fragt nach 7 Tagen wieder, nach dem dritten "Später" nie wieder. "Nein danke" fragt nie wieder. "Jetzt bewerten" fragt ebenfalls nie wieder. Die Zurück-Taste zählt als "Später".
- Der Dialog erscheint, wenn eine Übertragung endet und der Wartebildschirm zurückkommt. Es ist ein `AlertDialog` mit drei Buttons, der D-Pad-Fokus liegt beim Öffnen auf "Jetzt bewerten".
- "Ja" öffnet `amzn://apps/android?p=<applicationId>`, als Rückfall `https://www.amazon.com/gp/mas/dl/android?p=<applicationId>`. Im Play-Flavor stattdessen `market://details?id=` und dann play.google.com.
- Debug-Auslöser: `adb shell am start -n <appId>/de.merzkevin.airrelay.MainActivity --ez debug_rating true`. Er steht nur in `src/debug` (DebugHooks), ein Test stellt sicher, dass er weder in `src/main` noch in `src/release` vorkommt.

## Neue Schlüssel (alle in SharedPreferences `airrelay_usage`, additiv)

| Schlüssel | Art | Teil | Fehlt er (ältere Builds) |
|---|---|---|---|
| trial_transfers_used | int | 2 | 0 = drei Proben |
| rating_success_days | int | 3 | 0 |
| rating_last_success_day | long | 3 | -1 |
| rating_later_count | int | 3 | 0 |
| rating_later_day | long | 3 | -1 |
| rating_done | boolean | 3 | false |

## Tests

Ausgangsstand 0.1.7 in derselben Umgebung: 200 Tests, 196 bestanden, 4 fehlgeschlagen. Die vier Fehler sind umgebungsbedingt und waren vor jeder Änderung schon da:

- `BuildReleaseScriptTest` (2 Tests): Die Sandbox setzt eigene GIT_*-Variablen.
- `EntitlementCacheTest.failedWriteReportsFalseAndKeepsTheOldFile`: Die VM läuft als root, root darf auch schreibgeschützte Dateien schreiben.
- `GuardsExistTest.gplOnlyPartsStayOutOfTheLibrary`: Die Submodule sind nicht ausgecheckt.

| Stand | Tests | bestanden | fehlgeschlagen |
|---|---|---|---|
| 0.1.7 (Ausgang) | 200 | 196 | 4 (vorbestehend) |
| nach Teil 1 | 210 | 206 | 4 (dieselben) |
| nach Teil 2 | 219 | 215 | 4 (dieselben) |
| nach Teil 3 (Endstand) | 229 | 225 | 4 (dieselben) |

Jeder Stand wurde aus einem sauberen Worktree des jeweiligen Commits gemessen. Neue Tests: TranslationCompletenessTest 6, TextWidthTest 4, FreeTrialTest 7, CompatContractTest +2, RatingPromptTest 10. Geschrieben, aber hier nicht ausführbar (Robolectric): UsageStoreTest 1 (Zähler über echte SharedPreferences nach neuem Store) und die erweiterte ScreenFitTest-Matrix.

Fallzahlen sind festgehalten:

- FreeTrialTest `CASES = 2 × 5 × 4 = 40`: Abo ja/nein × 0 bis 4 Proben × Zeit Start / 5 min / 14:30 (Vorwarnung) / 16 min, gegen `trial-table.txt`. Dazu Grenzwerte 14:00, 14:59,999 und 15:00.
- RatingPromptTest `CASES = 2 × 2 × 4 × 2 × 2 = 64`: Abo × Tage 4/5 × Später 0 bis 3 × 6/7 Tage seit Später × beantwortet, gegen `rating-table.txt`.

### Gegenproben

| Gegenprobe | Ergebnis |
|---|---|
| `network_settings` aus values-it entfernt | TranslationCompletenessTest rot: "main values-it: missing network_settings". Zurückgenommen |
| values-it `retry` auf einen langen Text gesetzt | TextWidthTest rot: "it retry x1.0: 2 lines, de/en 1". Zurückgenommen |
| eingebaut: Übersetzung, Platzhalter, Pluralform, Marke entfernt | je ein Test, alle rot erkannt |
| `FREE_TRANSFERS = 4` statt 3 | FreeTrialTest 3 Tests rot. Zurückgenommen |
| Schlüssel `trial_transfers_used` umbenannt | CompatContractTest rot: "BREAKING (no longer promised): stored-key: airrelay_usage trial_transfers_used int". Zurückgenommen |
| eingebaut: 4 falsche Gratisproben-Regeln (4 Proben, Probe schlägt Abo, keine Warnung, kein Zeitlimit) | alle von der Tabelle erkannt |
| `LATER_WAIT_DAYS = 6` statt 7 | RatingPromptTest 2 Tests rot (Tabelle, Ablauf). Zurückgenommen |
| eingebaut: 5 falsche Bewertungsregeln (auch ohne Abo, 4 Tage reichen, 6 Tage Wartezeit, Später unbegrenzt, Nein danke vergessen) | alle von der Tabelle erkannt |

## Was NICHT geprüft ist

- **Echtes Fire-TV-Gerät:** Darstellung der neuen Sprachen, Zähler-Pill, Vorwarnung, Ende nach 15 Minuten (`nativeDisconnect`) und D-Pad-Bedienung des Dialogs sind nicht auf einem Stick gesehen. Ungeklärt ist auch, ob ein iPhone nach dem Ende einer Probe von sich aus neu verbindet und damit sofort die nächste Probe verbraucht. Das sollte am Gerät beobachtet werden.
- **Amazon-Kauf und Appstore:** kein echter Kauf, kein Abo-Wechsel während einer Probe, kein Öffnen von `amzn://` auf einem Gerät.
- **AGP-Build, lint, Robolectric** (ScreenFitTest mit 12 Sprachen, WifiHintTest, UsageStoreTest, testPlay/testAmazon): mangels SDK nicht ausgeführt, siehe oben. Damit ist auch nicht absolut belegt, dass bei Schriftgröße 2,0 nichts abgeschnitten wird.
- **Play-Flavor:** nicht kompiliert. Der Code ist dort unverändert, die Strings sind übersetzt.
- **Menüpfade** in `subscription_info` (Amazon- und Google-Play-Menünamen je Sprache) und Wortwahl der Übersetzungen: nicht gegen die echten Store-Oberflächen geprüft. Muttersprachliche Durchsicht empfohlen, besonders ja, hi, pl.
- **Bekannte Grenze:** Wird eine Probe gestartet, während das Abo noch geprüft wird (Access CHECKING, höchstens 15 s nach dem Start ohne gespeicherten Stand), verbraucht auch ein Abonnent eine Probe. Für ihn ohne Folgen, der Zähler ist danach nicht mehr sichtbar.
- Der Gratisproben-Zähler ist in ScreenFitTest nicht eigens abgedeckt. Im Test sind die Proben verbraucht, die Pill wird dort also nicht angezeigt.
