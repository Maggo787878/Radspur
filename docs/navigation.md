# Navigation mit Abbiegehinweisen

Radspur plant Routen in der Weboberfläche (Reiter **Routen**). Die Routenberechnung (BRouter) liefert
dabei für jede Abbiegung einen Hinweis – „Rechts abbiegen“, „Leicht links abbiegen“, „Im Kreisverkehr
3. Ausfahrt nehmen“ … Auf der Karte erscheinen sie als **orange Punkte**; mit der Maus darüber sieht man
die Ansage.

Es gibt zwei Downloads:

| Knopf | Für | Inhalt |
|---|---|---|
| **GPX für Radcomputer** | Garmin, Wahoo, Sigma, Hammerhead, Bryton … | Strecke + jede Abbiegung als Wegpunkt mit kurzem Namen („Rechts“, „Kreisel 3. Ausf.“) |
| **GPX für OsmAnd (Sprachansage)** | Handy mit der kostenlosen App [OsmAnd](https://osmand.net) | Strecke + Abbiegeanweisungen im OsmAnd-Format → Sprachansage |

Die Wahl spielt erst beim Herunterladen eine Rolle; gespeichert wird die Route einmal.

## Schnell in der App planen

Am Startbildschirm der App gibt es neben **Rad** und **Laufen** den Reiter **Route**:

1. **Start** ist automatisch dein Standort (Symbol ⌖ holt ihn neu). Für einen anderen Start den Ort
   eintippen und auf der Tastatur „Suchen“ drücken.
2. **Ziel** eintippen und suchen – oder einfach **auf die Karte tippen**.
3. **Profil** wählen (Trekking, Rennrad, Gravel, MTB, Sicher, zu Fuß). Die Route wird sofort berechnet
   und mit den Abbiegungen auf der Karte gezeigt; ⇅ tauscht Start und Ziel.
4. **Mit Route losfahren** – die Aufzeichnung startet wie gewohnt, zusätzlich:
   - die Route ist **blau** auf der Karte, die gefahrene Strecke rot darüber,
   - oben steht die **nächste Abbiegung** mit Entfernung und die Restdistanz,
   - die App **sagt die Abbiegungen an** (Rad: ca. 200 m vorher und direkt davor; Laufen: ca. 80 m vorher),
     auch bei gesperrtem Bildschirm; Musik wird dabei kurz leiser. Kurz aufeinanderfolgende Abbiegungen
     kommen in einer Ansage („Jetzt rechts abbiegen, dann links abbiegen“),
   - „Du hast die Route verlassen“ / „Zurück auf der Route“ und am Ende „Ziel erreicht“.

   Mit dem Lautsprecher-Symbol schaltest du die Ansage aus und ein, mit ✕ beendest du die Führung (die
   Aufzeichnung läuft weiter). Mit „Beenden“ der Tour endet auch die Führung.
5. Oder statt selbst zu führen:
   - **In OsmAnd öffnen** → Sprachansage am Handy (ist OsmAnd nicht installiert, bietet die App den
     Play Store an),
   - **GPX teilen** → an Garmin Connect, die Wahoo-App usw. (GPX mit Abbiegepunkten),
   - **Am Server speichern** → erscheint in der Weboberfläche unter Routen.

Die Berechnung läuft am eigenen Server (BRouter); das Handy braucht dafür Netz und muss in den
Einstellungen angemeldet sein. Für Routen mit Zwischenzielen die Weboberfläche verwenden.

## Radcomputer

1. Route speichern, **GPX für Radcomputer** herunterladen.
2. Wie bisher aufs Gerät bringen:
   - **Garmin**: Garmin Connect (Web) → Training & Planung → Strecken → Importieren → Datei wählen →
     „Auf Gerät senden“. Die Abbiegungen werden als Streckenpunkte übernommen.
   - **Wahoo**: ELEMNT-App → Routen → „+“ → Datei importieren (oder Datei per „Teilen“ an die App).
   - andere Geräte: über die Hersteller-App oder per USB in den Ordner für Strecken/Kurse.
3. Unterwegs zeigt das Gerät den nächsten Hinweis mit Entfernung und meldet ihn mit Ton an.

Wie die Hinweise genau aussehen, hängt vom Gerät ab: manche zeigen nur den Namen („Rechts“), manche
zusätzlich einen Pfeil. Viele Garmin- und Wahoo-Geräte berechnen bei Strecken außerdem eigene
Abbiegehinweise aus ihrer Karte – dann erscheinen beide.

Mit einer Route **vor diesem Update** gespeichert? Kein Problem: beim ersten Download werden die
Abbiegehinweise einmal nachberechnet (die Route wird dabei mit den aktuellen Kartendaten neu berechnet).

## Sprachansage am Handy (OsmAnd)

1. **OsmAnd** aus dem Play Store installieren (kostenlos) und beim ersten Start die Karte für Österreich
   laden (OsmAnd navigiert offline).
2. In der Weboberfläche am Handy die Route öffnen und **GPX für OsmAnd (Sprachansage)** antippen –
   oder am PC herunterladen und aufs Handy schicken.
3. Die Datei mit OsmAnd öffnen („Öffnen mit …“ bzw. „Teilen“ → OsmAnd). OsmAnd fragt, ob die Strecke
   importiert werden soll.
4. In OsmAnd: Menü → **Meine Orte** → **Tracks** → die Route → **Navigation starten** (Profil
   Fahrrad). OsmAnd folgt genau der geplanten Strecke und sagt die Abbiegungen auf Deutsch an.
5. Gleichzeitig kann die Radspur-App die Fahrt aufzeichnen – beide Apps laufen nebeneinander.

Tipp: Sprachansage in OsmAnd unter Einstellungen → Fahrrad-Profil → Navigation → Sprachführung
(„Deutsch“ wählen; mit Kopfhörern oder Lautsprecher am Lenker).

## Grenzen

- Die Hinweise stammen aus den OpenStreetMap-Daten. An Stellen mit ungenauer Kartierung (Feldwege,
  große Plätze) können sie fehlen oder zu viel sein.
- Auf Strecken, die einfach der Straße folgen, gibt es bewusst keinen Hinweis – „Geradeaus weiter“
  an Kreuzungen steht nur in der OsmAnd-Datei, nicht im GPX für den Radcomputer (sonst piepst er an
  jeder Kreuzung).
- Die Führung in der App folgt der geplanten Strecke; wer sie verlässt, wird nicht neu geroutet, sondern
  zurück zur blauen Linie geschickt (Neuberechnung: Ziel im Reiter Route neu planen).
- Die Ansage nutzt die Sprachausgabe des Handys (Einstellungen → Sprachausgabe, Deutsch).
