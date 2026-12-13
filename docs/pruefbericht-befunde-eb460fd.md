# Prüfbericht Nacharbeit Befunde 2 und 3 (eb460fd)

- Geprüft: Zweig `cloud/airrelay-befunde-777b35a`, Commit `eb460fd`, Basis `777b35a` (direkter Elternteil).
- Auftrag der Nacharbeit: Befunde 2 und 3 aus `docs/pruefbericht-gratisprobe-777b35a.md` (Zweig `pruefbericht/gratisprobe-777b35a`).
- Prüfer: unabhängig, nur lesen und ausführen. Kein Produktcode geändert; die Gegenprobe am Manifest wurde nach jedem Lauf mit `git checkout` zurückgesetzt, Arbeitsbaum danach sauber.
- Bezahlte APIs: 0 Aufrufe. Keine Schlüssel berührt.

## Urteil

**FREIGABE ZUM MAC-LAUF**

Befund 2 ist erledigt und per echter Gegenprobe rot/grün belegt. Befund 3 ist rechnerisch korrekt umgesetzt, konnte hier aber nicht laufen (Robolectric braucht dl.google.com) und ist durch keinen Test gegen ein Zurückdrehen gesichert (siehe Befund 2 unten, nicht blockierend).

## 1. Umfang des Diffs 777b35a..eb460fd

| Datei | Art |
|---|---|
| `docs/befunde-777b35a.md` | neu, Dokumentation (+26) |
| `receiver/src/test/java/de/merzkevin/airrelay/core/StoreFlavorGuardTest.kt` | Test (+1) |
| `receiver/src/test/java/de/merzkevin/airrelay/res/TrialTextWidthTest.kt` | Test (+6/-5) |

- `git diff 777b35a eb460fd -- receiver/src/main receiver/build.gradle.kts receiver/lint-baseline.xml`: leer.
- `receiver/contract`: Diff leer, Tree-Hash in beiden Commits identisch `09253679…`.
- Die lint-Baseline ist ebenfalls unverändert (B8/B9 bleiben drin, wie vorgesehen).
- Kein Produktverhalten ändert sich. Bestätigt.

## 2. Testläufe und Gegenproben

### Umgebung

Kein Android-SDK in der VM, `dl.google.com` ist gesperrt (Proxy 403); `maven.google.com` leitet dorthin um. Der Gradle-Build des Moduls `receiver` (AGP) läuft deshalb nicht. Ersatz: ein Behelfsprojekt außerhalb des Repos (Kotlin/JVM 2.1.0, JUnit 4.13.2, Abhängigkeiten von repo1.maven.org), das die unveränderte Datei `StoreFlavorGuardTest.kt` aus `eb460fd` übersetzt und mit Arbeitsverzeichnis `receiver/` ausführt. Der Test liest nur Dateien und braucht kein Android. Wichtig: Der Gradle-Test-Task kennt das Manifest nicht als Eingabe, daher jeder Lauf mit `cleanTest`, sonst meldet ein gecachter Lauf fälschlich grün (beim ersten Versuch so passiert und verworfen).

### Befund 2: foregroundServiceType gepinnt

Neue Zusicherung in `StoreFlavorGuardTest.tvManifestIsInPlace`:
`m.contains("android:foregroundServiceType=\"connectedDevice\"")`, Meldung "startForeground fails on Android 14+ without it".

| Lauf | Manifest Zeile 44 | StoreFlavorGuardTest | Ergebnis |
|---|---|---|---|
| Grün (Ausgang) | `android:foregroundServiceType="connectedDevice" />` | 8 Tests, 0 Fehler | grün |
| Gegenprobe | Attribut entfernt, nur `/>` | 8 Tests, 1 Fehler: `tvManifestIsInPlace`, `AssertionError: startForeground fails on Android 14+ without it` | **rot** |
| Zurückgesetzt | wie Ausgang | 8 Tests, 0 Fehler | grün |

Damit verdecken B8/B9 der Baseline einen Verlust des Attributs nicht mehr. Erledigt.

### Befund 3: Sicherheitsfaktor nur auf Textbreiten

Nicht ausführbar hier: `TrialTextWidthTest` läuft unter Robolectric (`@GraphicsMode(NATIVE)`, `@Config(sdk = [34])`), dessen Abhängigkeit `androidx.test:monitor:1.7.2` nur im Google-Maven liegt (dl.google.com, gesperrt). Statische Prüfung:

Abstände aus `activity_main.xml`: Zähler 16 + 16 = 32 dp, Knopf 20 + 20 + 12 = 52 dp, zusammen 84 dp. T_c, T_b = gemessene Textbreiten.

| Größe | vorher (777b35a) | nachher (eb460fd) |
|---|---|---|
| Zähler allein | T_c · 1,15 + 32 | T_c · 1,15 + 32 (gleich) |
| Mit Knopf | ((T_c·1,15+32) + (T_b·1,15+52)) / 1,15 · 1,05 = (T_c+T_b) · 1,05 + 76,7 | (T_c+T_b) · 1,05 + 84 |
| `aTooLongCounterIsCaught` | widthDp(long,16) (enthielt 1,15) + 32 | widthDp(long,16) · 1,15 + 32 (gleich) |

- Nachgerechnet (Python): die neue Knopf-Formel ist unabhängig von den Textbreiten um genau 7,3 dp strenger. Die Abstände werden nun unskaliert addiert, wie in Befund 3 empfohlen.
- `widthDp` hat genau drei Aufrufer (Zeilen 112, 116, 152); alle sind angepasst, kein Aufrufer verliert den Faktor unbemerkt.
- Faktoren 1,15/1,05, Spalte 500 dp, Locale-Liste unverändert.

Gegenprobe "Skalierung zurückdrehen": **nicht rot zu erwarten.** Ein Zurückdrehen macht die Prüfung um 7,3 dp lockerer; rot würde der Test nur, wenn ein heutiger Text genau in diesem 7,3-dp-Fenster liegt. Das ist ohne Messung offen und ohnehin keine Absicherung. `aTooLongCounterIsCaught` deckt nur den Pfad "Zähler allein" ab. Siehe Befund 2 unten.

## 3. Determinismus

- `StoreFlavorGuardTest`: liest nur Dateien des Repos, kein Gerät, keine Zeit, kein Netz. Deterministisch, hier dreimal reproduziert.
- `TrialTextWidthTest`: misst mit Robolectric Native Graphics und den Schriften aus dessen Laufzeit-Artefakten, SDK fest auf 34, Spalte aus dem Layout gelesen. Kein Gerät beteiligt. Restunsicherheit: die native Textbibliothek ist je Host-Betriebssystem eine eigene Binärdatei (macOS/Linux); minimale Breitenunterschiede zwischen Mac und Linux sind nicht ausgeschlossen, aber kein Gerätebezug.

## Befunde

1. **Freigabe-relevant: keiner.**
2. **Hinweis (Absicherung Befund 3):** Kein Test nagelt die neue Knopf-Formel fest. Ein Zurückdrehen auf die alte Formel bliebe grün. Empfehlung: analog zu `aTooLongCounterIsCaught` einen Grenzfall für den Pfad mit Knopf, oder die Formel in eine kleine Funktion ziehen und mit festen Zahlen prüfen (etwa T_c + T_b = 300 dp: erwartet 399 dp, alte Formel ergäbe 391,7 dp).
3. **Hinweis (Befund 2, Reichweite):** Die Zusicherung prüft das Attribut irgendwo im Manifest, nicht am `<service android:name=".ReceiverService">`. Heute trägt nur dieser Dienst einen Typ, daher ausreichend. Die Berechtigung `FOREGROUND_SERVICE_CONNECTED_DEVICE` (Zeile 12), ohne die `startForeground` auf Android 14+ ebenfalls abbricht, ist nicht gepinnt. Empfehlung: eine weitere `contains`-Zeile dafür.
4. **Hinweis (Mac-Lauf):** Der Mac-Lauf muss zeigen: `TrialTextWidthTest` grün mit der strengeren Formel. Wird er rot, ist das ein echter Befund an Text oder Layout, kein Grund, die Formel zurückzunehmen. Dazu die in `docs/befunde-777b35a.md` beschriebene Gegenprobe (Standardtext künstlich verlängern, muss rot werden) und die Gegenprobe aus Abschnitt 2 dieses Berichts im echten Modul-Build wiederholen.

## Testzahlen

| Test | Lauf hier | Ergebnis |
|---|---|---|
| `StoreFlavorGuardTest` (8 Tests), Ausgang | ja, Behelfsprojekt | 8/8 grün |
| `StoreFlavorGuardTest`, Gegenprobe ohne Attribut | ja | 7/8, `tvManifestIsInPlace` rot |
| `StoreFlavorGuardTest`, zurückgesetzt | ja | 8/8 grün |
| `TrialTextWidthTest` | nein (Robolectric, dl.google.com gesperrt) | nur statisch |
| übrige Unit-Tests des Moduls | nein (AGP ohne SDK) | nicht geprüft |

## Nicht geprüft

- Lauf von `TrialTextWidthTest` und aller übrigen Unit-Tests im echten Modul-Build (kein Android-SDK, dl.google.com gesperrt).
- Ob ein heutiger Text durch die 7,3 dp strengere Knopf-Formel rot wird.
- lint, Kompilieren mit AGP, Release-Build.
- Gerät: Fire OS, Google TV, Android 14+ Laufzeitverhalten von `startForeground`.
- `StoreFlavorGuardTest` lief mit Kotlin 2.1.0 auf JDK 21 außerhalb von AGP; die Testdatei selbst ist unverändert aus `eb460fd`.
