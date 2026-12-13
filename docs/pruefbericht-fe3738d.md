FREIGABE

# Prüfbericht fe3738d (Zweig cloud/airrelay-befunde-777b35a, Stand f85c363)

Unabhängige Prüfung in der Cloud am 13.12.2026. Kein Produktcode geändert. Bezahlte APIs: 0 Aufrufe.

## 1) Testen die neuen Tests das Verhalten?

- `theCounterFitsOnOneLineInEveryLanguage` ruft jetzt `aloneDp` und `withButtonDp` auf. Die Ausdrücke sind zeichengleich mit den bisherigen Inline-Formeln aus eb460fd (`counterText * SAFETY + counterPad` und `(counterText + buttonText) * SAFETY_WITH_BUTTON + counterPad + buttonPad`). Der Festwerttest nagelt also genau die Rechnung fest, die die eigentliche Breitenprüfung benutzt, nicht eine Kopie.
- `theSafetyFactorScalesTextsNotPaddings`: Die Prüfung ist reiner Testcode, ihr "Verhalten" ist die Formel selbst. Ein Festwerttest ist hier das richtige Mittel. Er fängt: Faktor auf Polster (32 bzw. 84 statt Festwert), alte Formel, geänderte Faktoren 1.15/1.05.
- `aTooLongButtonIsCaught`: stellt erst sicher, dass der Zähler allein passt, dann dass Zähler plus zu langer Knopftext über 500 dp geht. Prüft den Pfad mit Knopf mit echter Messung (buttonPaint, sans-serif-medium). Die Festwerte 16 sp, 32 dp und 52 dp stimmen mit `activity_main.xml` überein (Zähler 16+16, Knopf 20+20+12, beide 16 sp).
- `tvManifestIsInPlace`: grenzt auf das Element von `.ReceiverService` ein (`substringAfter(name).substringBefore(">")`) und prüft dort `foregroundServiceType="connectedDevice"`, zusätzlich `FOREGROUND_SERVICE_CONNECTED_DEVICE`. Im Quellmanifest steht der Typ am ReceiverService (Zeile 42 bis 44), PurchasingService (Zeile 56 bis 59) hat ihn nicht. Ein Verschieben des Attributs auf PurchasingService wird rot, weil die Eingrenzung aufs Element greift. Einschränkung: Steht das Attribut im Element vor `android:name`, gäbe es ein falsches Rot (kein falsches Grün); unkritisch.

## 2) Festwert 399 nachgerechnet

- Neue Formel: (200 + 100) * 1,05 + 32 + 52 = 315 + 84 = 399,0.
- Alte Formel aus 777b35a: alone = 200 * 1,15 + 32 = 262, Knopf = 100 * 1,15 + 52 = 167, (262 + 167) / 1,15 * 1,05 = 391,6957. Das deckt sich mit den im Mac-Protokoll gemessenen 391,70. Der Festwert ist aus der Formel hergeleitet, nicht abgeschrieben, und trennt alte und neue Formel um 7,3 dp.
- 377 = 300 * 1,15 + 32; 32 und 84 sind die reinen Polster bei Textbreite 0. Alle vier Werte nachgerechnet.

## 3) Fehlende Gegenproben

Keine, die eine Freigabe verhindert. Hinweise:

- H1: Die Gegenprobe "Knopf-Polster 20 auf 120 dp" lief nur auf eb460fd. fe3738d hat die Zeile in der Hauptprüfung auf `withButtonDp` umgestellt. Da die Ausdrücke zeichengleich sind (oben geprüft), ist das Risiko gering; beim nächsten Mac-Lauf trotzdem einmal auf fe3738d wiederholen.
- H2: `aTooLongButtonIsCaught` nutzt feste Polster (32/52) statt der Werte aus dem Layout. Ändert sich das Layout, bleibt dieser Test eine Demonstration mit alten Zahlen; die Hauptprüfung liest weiter aus dem Layout. Kein Handlungsbedarf.
- H3: Der Manifest-Test liest das Quellmanifest, nicht das zusammengeführte. Laut Mac-Protokoll wurden die zusammengeführten Manifeste und das Release-APK von Hand geprüft. In der Cloud nicht nachprüfbar.

## 4) Keine Produktcodeänderung

`git diff eb460fd..f85c363 --stat`:

```
 docs/befunde-777b35a.md                                           | 14 +++++
 .../de/merzkevin/airrelay/core/StoreFlavorGuardTest.kt            |  6 +++
 .../de/merzkevin/airrelay/res/TrialTextWidthTest.kt               | 38 +++++++++++--
 3 files changed, 55 insertions(+), 3 deletions(-)
```

`git diff --stat eb460fd fe3738d -- ':!receiver/src/test'` ist leer. fe3738d ändert nur Testcode.

## 5) Vertrag receiver/contract

Tree-Hash in v0.1.8 (32a9ba8), fe3738d und f85c363 jeweils `092536795135e48499d92762ebfd5d254197cdbd`. `compat-contract.txt` gleich `released/compat-contract-0.1.8.txt`. Unverändert.

## Nicht geprüft

- Kein Gradle-Lauf, kein Kompilieren, kein lint: Die VM hat kein Android-SDK (ANDROID_HOME nicht gesetzt). Die Zahlen playDebug 388/0, amazonDebug 337/0, amazonRelease 337/0 und die Gegenproben c1/c2 sind aus dem Mac-Protokoll übernommen, nicht hier wiederholt. Die rechnerische Seite von c1 (399 gegen 391,70) ist hier unabhängig bestätigt.
- Release-APK, Signatur und zusammengeführte Manifeste: nicht nachprüfbar.
