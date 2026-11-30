# PLAY-BERICHT: AirRelay als Google-Play-Fassung (T-AIRRELAY-PLAY, Schritt 1)

Stand: 30.11.2026. Zweig `claude/airrelay-play-flavor`. Nichts hochgeladen, kein Konto angelegt, nichts gekauft, keine Store-Einträge, 0 Aufrufe bezahlter APIs. Nicht auf `main` gemergt.

## Kurzfassung

- Neue Gradle-Produktvariante `store` mit `amazon` und `play`. Gemeinsamer Code bleibt in `src/main`, der Kaufweg liegt hinter der schon vorhandenen Schnittstelle `billing/StoreClient.kt` (sie ist das gewünschte SubscriptionGateway, darum kein zweites Interface).
- `amazon` nutzt `AmazonStoreClient.kt` byteidentisch (nur verschoben, `git diff -M`: 0 Zeilen geändert).
- `play` nutzt die Google Play Billing Library 9.1.0 über `PlayStoreClient.kt` (Adapter) und `PlayBillingCore.kt` (reine Kauflogik, ohne Android testbar).
- **Gebaut mit Gradle: NEIN (ungebaut).** Die VM erreicht `dl.google.com` nicht (Proxy 403). Damit fehlen Android-SDK, NDK, Android Gradle Plugin und die Billing-Bibliothek. `./gradlew testAmazonDebugUnitTest testPlayDebugUnitTest` und `assemble` beider Varianten liefen deshalb nicht.
- Ersatzweise liefen alle reinen JVM-Tests (Kauflogik, Vertrag, Wächter, Entscheidungstabellen) in einem Maven-Gerüst mit Kotlin 2.1.0 und JUnit 4.13.2 aus Maven Central, je Variante getrennt. Zahlen unten.
- **Vertrag unverändert.** `receiver/contract/compat-contract.txt` hat keine Änderung, `CompatContractTest` ist in beiden Varianten grün.

## Geänderte Dateien

Geändert:

| Datei | Änderung |
|---|---|
| `receiver/build.gradle.kts` | `flavorDimensions += "store"`, Varianten `amazon` und `play` ohne eigene applicationId, versionCode, Signatur; Amazon-SDK nur `amazonImplementation`, Billing 9.1.0 nur `playImplementation`; Pack-Sperre gilt für alle vier Varianten und für das Play-Bundle (`package…Bundle`) |
| `receiver/src/main/AndroidManifest.xml` | nur der `<queries>`-Block für Amazon zog nach `src/amazon` (Ergebnis der Amazon-Fassung gleich) |
| `receiver/src/main/java/.../billing/Subscriptions.kt` | eine Zeile: Vorgabe `StoreClients.create()` statt `AmazonStoreClient()` |
| `receiver/src/test/java/.../core/GuardsExistTest.kt` | Fulfillment-Wächter liest jetzt `src/main` und `src/amazon` |
| `LICENSE-EXCEPTION.md` | zweiter Absatz der §7-Erlaubnis für die Google Play Billing Library, gleiche Form; Dateiliste nennt die Variantenordner |
| `THIRD-PARTY.md` | Zeile Play Billing Library, Amazon-SDK als „nur amazon“ markiert |
| `README.md` | Bauen und Testen mit Varianten |
| `tools/build_release.sh` | `assembleAmazonRelease`, neuer APK-Pfad, PEM-Pfad `src/amazon/assets` |
| `tools/mutation_check.py` | neuer Pfad des Amazon-Clients, beide Testaufgaben, Mutante der Pack-Sperre an neuen Text angepasst |

Verschoben (Inhalt unverändert):

- `receiver/src/main/java/.../billing/AmazonStoreClient.kt` nach `receiver/src/amazon/java/...`
- `receiver/src/main/assets/AppstoreAuthenticationKey.pem` nach `receiver/src/amazon/assets/` (Pfad im APK bleibt `assets/AppstoreAuthenticationKey.pem`)

Neu:

| Datei | Inhalt |
|---|---|
| `receiver/src/amazon/AndroidManifest.xml` | Amazon-`<queries>` |
| `receiver/src/amazon/java/.../billing/StoreClients.kt` | liefert `AmazonStoreClient()` |
| `receiver/src/play/AndroidManifest.xml` | entfernt Amazon-Receiver und -Service, entfernt `USE_FULL_SCREEN_INTENT`, Leanback `required="true"` |
| `receiver/src/play/java/.../billing/PlayBillingCore.kt` | Kauflogik Play, Produkt-ID-Konstante `PlayProducts.PRODUCT_ID` |
| `receiver/src/play/java/.../billing/PlayStoreClient.kt` | Adapter auf die Billing Library |
| `receiver/src/play/java/.../billing/StoreClients.kt` | liefert `PlayStoreClient()` |
| `receiver/src/play/res/values/strings.xml`, `values-de/strings.xml` | Texte mit „Google Play“ und „TV“ statt „Amazon“ und „Fire TV“ |
| `receiver/src/test/java/.../core/StoreFlavorGuardTest.kt` | Wächter der Variantentrennung (8 Tests) |
| `receiver/src/testPlay/java/.../billing/PlayBillingCoreTest.kt` | Kauflogik Play gegen Attrappe (19 Tests) |
| `receiver/src/testAmazon/java/.../billing/AmazonStoreClientTest.kt` | Amazon-Antworten mit den SDK-eigenen Buildern (5 Tests) |
| `PLAY-BERICHT.md` | dieser Bericht |

## Play-Fassung im Einzelnen

**applicationId: gleich (`de.merzkevin.airrelay`).** Begründung: Paketnamen sind nur innerhalb eines Stores eindeutig, Amazon und Google prüfen sie nicht gegeneinander. Eine eigene ID brächte nur Nachteile (zweiter Vertragsstand, andere Datei-Pfade, Code-Package bleibt ohnehin gleich). Beide Fassungen auf einem Gerät sind nicht vorgesehen; sie würden sich wegen verschiedener Signaturen gegenseitig ablehnen, Daten gehen dabei nicht verloren (siehe unten). Voraussetzung: der Name ist in Google Play noch frei, das zeigt erst die Play Console beim ersten Upload.

**Produkt:** ein Abo mit der Produkt-ID `de.merzkevin.airrelay.pro` (gleich der Amazon-Eltern-SKU, Konstante `PlayProducts.PRODUCT_ID = Skus.PARENT`) und zwei Basis-Abos `yearly` und `monthly` (Konstanten `BASE_PLAN_YEARLY`, `BASE_PLAN_MONTHLY`). Das entspricht Amazons Eltern-SKU mit zwei Laufzeiten; der Rest der App arbeitet weiter mit den Laufzeit-SKUs.

**Abläufe (alle in `PlayBillingCore`):**

- Kauf: Angebot mit Gratis-Testphase, falls Play es diesem Kunden anbietet, sonst Basis-Abo. Sind die Produktdaten noch nicht geladen, werden sie zuerst geholt.
- Abbruch: `USER_CANCELED` wird `FAILED`, die Box zeigt „abgebrochen“, nichts wird freigeschaltet.
- Fehler: Netzwerk, Dienst nicht verfügbar, Billing nicht verfügbar, getrennt werden `UNKNOWN` (Meldung „nicht erreichbar“), `ITEM_ALREADY_OWNED` wird `ALREADY_PURCHASED` (startet Wiederherstellen), `ITEM_UNAVAILABLE` wird `INVALID_SKU`.
- Wiederherstellen: `queryPurchasesAsync(SUBS)` beim Start (`onResume`) und bei „Kauf wiederherstellen“, wie bisher bei Amazon `getPurchaseUpdates`.
- acknowledge: jeder gekaufte, nicht bestätigte Kauf wird bestätigt, sobald er gesehen wird; schlägt es fehl, beim nächsten Start erneut (Google erstattet sonst nach drei Tagen).
- PENDING: wird gemeldet („Kauf ausstehend“), schaltet nie frei, wird nicht bestätigt; schließt Play ihn später ab, kommt er über `onPurchasesUpdated` oder beim nächsten Start und schaltet dann frei.
- Ausgesetzte Abos (`isSuspended`, seit Billing 8.1): schalten nicht frei.
- Offline: jede Anfrage meldet „fehlgeschlagen“; dann entscheidet wie bei Amazon der gespeicherte Stand mit drei Tagen Kulanz (`Subscriptions`, unverändert).

**Google-Play-Vorgaben im Code:**

| Vorgabe | Stand |
|---|---|
| targetSdk für neue Apps | `targetSdk = 36` (schon vorher), Wächter verlangt mindestens 35 |
| 16-KB-Seiten der nativen Bibliotheken | `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON` mit NDK 27 (schon vorher), wirkt auf `libairrelay_native.so` und das Programm `libairrelay_playfair.so`; FFmpeg, OpenSSL, Oboe sind statisch hineingelinkt. Nicht gemessen, weil ungebaut (Prüfbefehl unten) |
| `USE_FULL_SCREEN_INTENT` | in der Play-Fassung entfernt (`tools:node="remove"`). Play erlaubt es nur Anruf- und Wecker-Apps. Folge: auf Android 10 und neuer holt sich die App beim Spiegeln aus dem Hintergrund nicht mehr selbst nach vorn, die Meldung bleibt eine normale Benachrichtigung. Amazon-Fassung unverändert |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | bleibt (nötig für den Empfänger-Dienst); in der Play Console zu erklären, siehe Liste |
| `RECEIVE_BOOT_COMPLETED`, `CHANGE_WIFI_MULTICAST_STATE`, `WAKE_LOCK` | keine sensiblen Play-Berechtigungen, bleiben |
| Leanback/TV | Banner `@drawable/banner`, `LEANBACK_LAUNCHER`, `touchscreen required=false` waren schon da; Play-Fassung setzt `android.software.leanback required="true"`, damit Play sie nur auf TV-Geräten anbietet |
| Billing-Version | 9.1.0 (laut Release Notes vom 18.06.2026 die neueste stabile; Google Maven selbst war nicht erreichbar, vor dem ersten Upload auf neuere 9.x prüfen) |

## Abwärtskompatibilität: Was passiert mit Daten und Abos der Amazon-Käufer?

Nichts ändert sich für sie.

- Die Amazon-Fassung behält applicationId `de.merzkevin.airrelay`, versionCode 6 / versionName 0.1.5 (die Varianten überschreiben nichts, Wächter `flavoursShareIdVersionAndSigning`), die Signatur-Einstellung (unverändert in `signingConfigs`/`buildTypes`), die Produkt-IDs (`Skus` unverändert), den Speicherort `filesDir/entitlement.txt` mit denselben Schlüsseln und Werten. SharedPreferences gibt es weiterhin keine.
- Der Amazon-Kaufcode ist byteidentisch, ebenso `Subscriptions` bis auf die Zeile, die den Client wählt. Das zusammengeführte Manifest der Amazon-Fassung hat dieselben Komponenten, Berechtigungen und `<queries>`.
- Ein Amazon-Kunde bekommt das nächste Update wie bisher über den Amazon Appstore. Der gespeicherte Abo-Stand wird weiter gelesen, das Abo läuft weiter bei Amazon.
- Ein Amazon-Abo gilt nicht in der Play-Fassung und umgekehrt; die Stores kennen die Käufe des anderen nicht. Wer wechseln will, kündigt bei Amazon und schließt bei Google neu ab.
- Die Play-Fassung lässt sich nicht über eine Amazon-Installation spielen (andere Signatur, Android lehnt ab); die Amazon-Daten bleiben dann unberührt.
- Einzige sichtbare Änderung für Kevin: das Amazon-APK heißt beim Bauen `receiver/build/outputs/apk/amazon/release/receiver-amazon-release.apk` (vorher `.../release/receiver-release.apk`); `tools/build_release.sh` ist angepasst.

**Vertrag unverändert.** `git diff receiver/contract/compat-contract.txt` ist leer; `CompatContractTest` (6 Tests) grün in beiden Varianten.

## Tests

**Gradle: ungebaut.** `./gradlew testAmazonDebugUnitTest testPlayDebugUnitTest` und `assembleAmazonDebug assemblePlayDebug` liefen nicht (kein Android-SDK, `dl.google.com` gesperrt).

Ersatzlauf im Maven-Gerüst (Kotlin 2.1.0, JUnit 4.13.2, Amazon-SDK 3.0.9, android-all 14 von Maven Central), alle reinen JVM-Testklassen aus `src/test/java/.../core` plus die Variantentests:

| Variante | Tests | grün | rot |
|---|---|---|---|
| play (`core/*` + `PlayBillingCoreTest`) | 217 | 216 | 1 |
| amazon (`core/*` + `AmazonStoreClientTest`) | 202 | 201 | 1 |

Neu davon: `PlayBillingCoreTest` 20, `AmazonStoreClientTest` 5, `StoreFlavorGuardTest` 8 (in beiden Läufen).

Der eine rote Test ist in beiden Läufen `EntitlementCacheTest.failedWriteReportsFalseAndKeepsTheOldFile`. Ursache ist die VM, nicht der Code: sie läuft als root, root schreibt auch in ein Verzeichnis mit `chmod 555` (in der VM nachgeprüft). Test und `EntitlementCache` sind unverändert; auf Kevins Rechner (kein root) ist er grün zu erwarten.

Nicht im Gerüst: `ScreenFitTest`, `WifiHintTest`, `HlsPlayerTest` (Robolectric mit androidx.test, nur auf Google Maven) und `NativeHostTest` (Host-Build der C-Teile über Gradle).

## Gegenproben

Jede neue Absicherung einmal herausgenommen, zugehöriger Test im Gerüst gelaufen, Datei danach zurückgesetzt. Ergebnis: **36 von 36 rot** (im ersten Durchgang 35 von 36, siehe Nr. 8).

| Nr. | Absicherung herausgenommen | Test | Ergebnis |
|---|---|---|---|
| 1 | PENDING-Kauf schaltet frei | PlayBillingCoreTest | rot |
| 2 | ausgesetztes Abo schaltet frei | PlayBillingCoreTest | rot |
| 3 | fremdes Produkt schaltet frei | PlayBillingCoreTest | rot |
| 4 | bereits bestätigter Kauf wird erneut bestätigt | PlayBillingCoreTest | rot |
| 5 | Bestätigung ohne Gedächtnis (doppelt) | PlayBillingCoreTest | rot |
| 6 | fehlgeschlagene Bestätigung nie wiederholt | PlayBillingCoreTest | rot |
| 7 | Gratis-Testangebot beim Kauf übergangen | PlayBillingCoreTest | rot |
| 8 | bezahltes Einführungsangebot gilt als Gratis-Test | PlayBillingCoreTest | erst **grün**, Lücke; Test `aPaidIntroductoryOfferIsNoFreeTrial` ergänzt, danach rot |
| 9 | Abbruch als Erfolg gemeldet | PlayBillingCoreTest | rot |
| 10 | „bereits gekauft“ falsch abgebildet | PlayBillingCoreTest | rot |
| 11 | PENDING als Fehler gemeldet | PlayBillingCoreTest | rot |
| 12 | offline wie verbunden behandelt | PlayBillingCoreTest | rot |
| 13 | fehlgeschlagene Kaufabfrage als „nichts gekauft“ | PlayBillingCoreTest | rot |
| 14 | Produkt-ID weicht von Amazon-Eltern-SKU ab | PlayBillingCoreTest | rot |
| 15 | fehlendes Basis-Abo nicht gemeldet | PlayBillingCoreTest | rot |
| 16 | je Anfrage eine eigene Verbindung | PlayBillingCoreTest | rot |
| 17 | Amazon PENDING als UNKNOWN | AmazonStoreClientTest | rot |
| 18 | weitere Amazon-Belegseiten verworfen | AmazonStoreClientTest | rot |
| 19 | Amazon-Kündigung geht verloren | AmazonStoreClientTest | rot |
| 20 | fehlgeschlagenes Amazon-Wiederherstellen als Erfolg | AmazonStoreClientTest | rot |
| 21 | Amazon-Variante meldet anderen Store | AmazonStoreClientTest | rot |
| 22 | Amazon-Fulfillment erstattet (Wächter nach Umzug) | GuardsExistTest | rot |
| 23 | Amazon-Receiver bleibt in Play | StoreFlavorGuardTest | rot |
| 24 | USE_FULL_SCREEN_INTENT bleibt in Play | StoreFlavorGuardTest | rot |
| 25 | Play-Fassung auch für Telefone | StoreFlavorGuardTest | rot |
| 26 | Amazon-SDK in allen Varianten | StoreFlavorGuardTest | rot |
| 27 | Play Billing in allen Varianten | StoreFlavorGuardTest | rot |
| 28 | Play bekommt eigene applicationId | StoreFlavorGuardTest | rot |
| 29 | Amazon bekommt eigenen versionCode | StoreFlavorGuardTest | rot |
| 30 | Play-Release ohne Tests gepackt | StoreFlavorGuardTest | rot |
| 31 | Play-Bundle ohne Tests gepackt | StoreFlavorGuardTest | rot |
| 32 | targetSdk unter Play-Minimum | StoreFlavorGuardTest | rot |
| 33 | gemeinsamer Code wieder an Amazon gebunden | StoreFlavorGuardTest | rot |
| 34 | Lizenz-Ausnahme ohne Play Billing | StoreFlavorGuardTest | rot |
| 35 | Kauftest wegbenannt | StoreFlavorGuardTest | rot |
| 36 | applicationId im gemeinsamen Teil geändert | CompatContractTest | rot |

`tools/mutation_check.py` (Gradle-Gegenprobe des Repos) ist auf die Varianten angepasst, lief aber mangels Gradle nicht.

## Was NICHT geprüft ist

- Kein Gradle-Lauf: weder Kompilierung von `PlayStoreClient.kt` gegen die echte Billing Library 9.1.0 noch Lint, R8, Manifest-Zusammenführung, `assemble` oder `bundle`. Der Adapter ist gegen die API aus den Release Notes geschrieben (8.0: `QueryProductDetailsResult`, `PendingPurchasesParams`; 8.1: `isSuspended`; 9.0 ohne entfernte APIs), aber nicht übersetzt. `allWarningsAsErrors = true` kann bei einer Veraltungswarnung anschlagen.
- Die Robolectric-Tests (`ScreenFitTest`, `WifiHintTest`, `HlsPlayerTest`) und `NativeHostTest` liefen nicht. `ScreenFitTest` misst in der Play-Variante die Play-Texte; einige sind etwas länger („Google Play“ statt „Amazon“, „Fernseher“ statt „Fire TV“). Ob sie auf allen Bildschirmgrößen passen, zeigt erst der Gradle-Lauf.
- `AmazonStoreClientTest` lief im Gerüst ohne Robolectric: `Handler`, `Looper`, `Log` und der Robolectric-Runner waren einfache Ersatzklassen (androidx.test liegt nur auf Google Maven). Die Amazon-Antwortobjekte waren echt (SDK 3.0.9 von Maven Central).
- Kein Gerätetest, keine Testkäufe, keine Prüfung auf einem Xiaomi-TV.
- 16-KB-Ausrichtung nicht gemessen. Nach dem Bauen: `llvm-readelf -lW lib/arm64-v8a/*.so | grep LOAD` muss `0x4000` als Ausrichtung zeigen.
- Ob der Paketname in Play frei ist.

## Was Kevin und Leo in der Play Console tun müssen

1. **Kontoart und Alter prüfen.** Privates Entwicklerkonto, das nach dem 13.11.2023 angelegt wurde: vor der Produktion ein geschlossener Test mit mindestens 12 Testern, die 14 Tage am Stück dabei sind; danach Produktionszugang beantragen. Seit wann das Konto privat besteht, muss Kevin nachsehen (Konto-Details).
2. Identität und Zahlungsprofil (Händlerkonto) für den Verkauf von Abos einrichten, Steuerdaten hinterlegen.
3. App anlegen mit Paketname `de.merzkevin.airrelay`, Play App Signing annehmen, als Upload-Schlüssel den vorhandenen Upload-Schlüssel verwenden oder einen neuen anlegen. Hochgeladen wird `bundlePlayRelease` (.aab).
4. Formfaktor Android TV freischalten (Erweiterte Einstellungen, Formfaktoren), TV-Banner 1280 x 720 und TV-Screenshots, Prüfung der TV-Qualitätsrichtlinien abwarten.
5. **Abo-Produkt anlegen** mit Produkt-ID `de.merzkevin.airrelay.pro` (dieselbe wie bei Amazon), Basis-Abos `yearly` (1 Jahr, automatisch verlängernd) und `monthly` (1 Monat), Preise je Land. Optional je Basis-Abo ein Angebot mit kostenloser Testphase für Neukunden. Aktivieren.
6. Lizenztester eintragen (Einstellungen, Lizenztests), damit Testkäufe nichts kosten.
7. **Datensicherheitsformular** ausfüllen. Empfehlung nach Code-Lage: die App erhebt und teilt keine Nutzerdaten (Gerätename und AirPlay-Kennung bleiben auf dem Gerät, das Abo wickelt Google Play ab). Kevin prüft und bestätigt.
8. Erklärung zur Vordergrunddienst-Berechtigung `FOREGROUND_SERVICE_CONNECTED_DEVICE` (Zweck: AirPlay-Empfang, mit kurzem Video).
9. Datenschutzerklärung (URL), Einstufung des Inhalts, Zielgruppe, Werbung (keine), App-Zugriff: Hinweis für die Prüfer, dass Spiegeln ein Abo braucht, und wie sie es testen können.
10. Kein Formular für `USE_FULL_SCREEN_INTENT` nötig, weil die Play-Fassung die Berechtigung nicht hat.
