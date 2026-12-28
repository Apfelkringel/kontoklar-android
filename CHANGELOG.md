# KontoKlar – Release Notes

Alle veröffentlichten Versionen werden signiert über GitHub Actions bereitgestellt; die App lädt Updates direkt aus dem öffentlichen GitHub-Release und verifiziert SHA-256, Paket-ID, Versionscode und Signaturzertifikat, bevor sie Android den Paketinstaller anzeigt.

## v0.90.0 – 28.12.2026

- Alle Fenster sehen jetzt gleich aus: dieselben Abstände, feine Linien statt Kacheln, fette Titel und Eingabefelder über die ganze Breite.
- Kleine Texte in Fenstern sind etwas größer.
- „Annehmen“ bei Angeboten ist wieder lesbar. Der Knopf war auf dem Handy zu einem grünen Balken zusammengedrückt.
- Projekte nutzen die ganze Breite. Bisher stand dort fast jedes Wort in einer eigenen Zeile.
- Auch mit großer Schrift bleiben alle Knöpfe vollständig lesbar.
- Formulare nutzen die Höhe des Bildschirms, du musst weniger scrollen.
- Version 107 / 0.90.0.

## v0.89.0 – 26.12.2026

- Buchungen zuordnen und kennzeichnen geht ohne Warten, auch mit vielen Daten. Die App speichert direkt danach im Hintergrund und meldet sich, wenn das nicht klappt.
- Große Listen und verschlüsselte Belege bleiben auf jeder Android-Version lesbar. Unter Android 8 und 9 konnten Listen ab etwa 128 KB beim Speichern kaputtgehen. Kann eine Liste nicht mehr gelesen werden, startet die App trotzdem, bewahrt sie auf und nennt sie.
- Belege öffnen sich sofort, und Sicherungen mit vielen Belegen sind in Sekunden statt Minuten eingespielt.
- Mit vielen Daten sind Start, Bankseite, lange Auswahllisten und Vorschläge für Rechnungen deutlich schneller.
- Kontoauszüge als CSV, Excel und lange PDF-Dateien werden schneller gelesen.
- Ein abgebrochener Download eines Updates geht dort weiter, wo er aufgehört hat.
- Mit mehr als 500 offenen Rechnungen oder Steuerterminen stürzt die App nicht mehr ab. Sie plant die nächsten Erinnerungen und holt die späteren nach.
- Version 106 / 0.89.0.

## v0.88.0 – 24.12.2026

- Updates lassen sich in der App laden. Bisher brach jeder Download mit einer Fehlermeldung ab.
- Eine neue Version steht jetzt auf der Übersicht und lässt sich dort mit einem Tipp laden. Der Fortschritt ist sichtbar, und nach einem Abbruch geht es ohne neuen Download weiter.
- Version 105 / 0.88.0.

## v0.87.0 – 24.12.2026

- Die Übersicht sagt in einem Satz, was dir noch zusteht und was überfällig ist. Darunter steht, was auf dich wartet.
- Rechnungen sind nach überfällig, offen, Entwurf und bezahlt gruppiert, Ausgaben und Buchungen nach Monat.
- Die Bankseite zeigt zuerst Buchungen, die zu einer Rechnung oder einem Beleg passen.
- „Bank“ steht unten in der Navigation. „Steuern“ findest du unter „Mehr“, das jetzt nach Themen gegliedert ist.
- Dunkles Aussehen folgt der Einstellung des Geräts. Auf Tablets steht die Navigation links.
- Der Download ist 25 statt 64 MB groß. Die App startet etwas schneller und braucht weniger Speicher.
- Beträge zwischen −0,01 € und −0,99 € zeigen ihr Minuszeichen.
- Für Ausgaben, deren Zahlung schon erfasst ist, schlägt die Bankseite keine Buchung mehr vor.
- Version 104 / 0.87.0.

## v0.86.0 – 24.12.2026

- Erfasste Zahlungen bleiben erhalten. Bisher ging der Zahlungsverlauf bei jeder neuen Zahlung verloren. Zahlungen aus Kontoauszügen stellt die App beim Start wieder her. Von Hand erfasste Ausgabenzahlungen und die Daten von Hand erfasster Rechnungszahlungen fehlen weiterhin.
- Sicherungen mit Zahlungen oder gelöschten Projekten lassen sich wiederherstellen.
- Neues Aussehen mit eigenem App-Symbol und einheitlichen Farben.
- Datumsangaben erscheinen als TT.MM.JJJJ und werden im Kalender gewählt.
- Die Zurück-Taste führt zur Übersicht, statt die App zu schließen.
- Das Jahr der Übersicht lässt sich umschalten. Offene Rechnungen und letzte Aktivitäten stehen vor dem Monatsverlauf.
- Im Rechnungsdialog steht der nächste Schritt oben. Fehlende Angaben für die XRechnung erscheinen als Liste.
- Uhrzeit und Akkustand sind über der App wieder lesbar.
- Die App ist durchgehend deutsch. Die unvollständige englische Übersetzung entfällt.
- Lizenzen und Versionshinweise öffnen als eigene Seite. Lange Dialoge lassen sich scrollen.
- Version 103 / 0.86.0.

## v0.85.0 – 22.12.2026

- PDF-Kontoauszüge von C24, comdirect und Trade Republic werden im tatsächlichen Layout der Banken gelesen. Der Import prüft, ob die Buchungen vom Anfangs- zum Endsaldo passen, und bricht sonst ab.
- Sicherungen mit Buchungen aus MT940-Dateien oder Live-Verbindungen lassen sich wiederherstellen.
- MT940: Stornos haben das richtige Vorzeichen, mehrere Konten bleiben getrennt, Name und Verwendungszweck werden erkannt.
- MT940 und CAMT.053: Gleiche Buchungen am selben Tag gehen nicht mehr verloren. Vorgemerkte CAMT-Umsätze werden übersprungen.
- CSV: „1,230.00“ und „1.200“ werden nicht mehr falsch gelesen, der Saldo gilt nie als Betrag, und die Exporte von ING, DKB und N26 werden erkannt.
- Rechnungen werden nur noch bei passender Nummer, passendem Kunden oder genau passendem Betrag vorgeschlagen.
- Beim Löschen des Anbieterprofils bleibt das lokal importierte Trade-Republic-Depot erhalten.
- Version 102 / 0.85.0.

## v0.84.0 – 22.09.2026

- Projektverwaltung mit Kundenbezug, Umsatz-/Kosten-/Ergebnisübersicht und Projektauswahl in Rechnungs- und Ausgabenerfassung.
- Arbeitszeiterfassung pro Projekt mit Datum, Minuten, Stundensatz und Notiz; Einträge werden verschlüsselt gespeichert und gesichert.
- Bankseite mit Schnellaktionen für C24, comdirect und Trade Republic sowie klarer Rückmeldung zur verfügbaren Anbieterabdeckung.
- Version 93 / 0.84.0.

## v0.84.1 – 22.09.2026

- Stabilerer GitHub-Release-Prozess für Updates.
- APK wird zusammen mit einer SHA-256-Prüfsummendatei veröffentlicht.
- Version 94 / 0.84.1.

## v0.84.2 – 22.09.2026

- Direkte Import-Schaltflächen für C24, comdirect und Trade Republic im Bank-Dialog.
- Version 95 / 0.84.2.

## v0.84.3 – 22.09.2026

- Versionsverlauf-Anfragen im Update-Bereich begrenzt, damit nur ein kleiner, kontrollierter GitHub-Datensatz geladen wird.
- Version 96 / 0.84.3.

## v0.84.4 – 22.09.2026

- Projekte und Zeiterfassungen werden jetzt im Buchhaltungs- und Steuerberater-CSV-Export mitgeführt.
- Version 97 / 0.84.4.

## v0.84.5 – 22.09.2026

- Rechnungen können aus dem Detaildialog als neue Entwürfe dupliziert werden.
- Neue Rechnungsnummer und Fälligkeit werden automatisch vergeben; Zahlungen werden nicht übernommen.
- Version 98 / 0.84.5.

## v0.84.6 – 22.09.2026

- Ausgaben können als neue lokale Einträge dupliziert werden.
- Zahlungen und der Originalbeleg werden dabei nicht übernommen oder verändert.
- Version 99 / 0.84.6.

## v0.83.9 – 20.09.2026

- Weitere kostenlose Bankimporte: CSV-Parser unterstützt jetzt auch DKB („Betrag (EUR)“), ING („Saldo nach Buchung“) und N26-Exporte neben C24 und comdirect.
- Verschlüsseltes Backup direkt in den gewählten Google-Drive-Ordner: SAF-Picker öffnet den zuletzt verwendeten Drive-Ordner, Datei wird AES-verschlüsselt gespeichert.
- Neuer Einstellungspunkt „Open-Source-Lizenzen“ mit allen verwendeten Bibliothekslizenzen.
- Deutsch/Englisch-Lokalisierung der Kern-Navigation, des Dokumente-Dialogs und der MoreScreen-Menüeinträge.
- Version 92 / 0.83.9.

## v0.83.5 – 17.09.2026

- Empfohlene Reihenfolge für kostenlose Bankimporte angepasst: offizieller Trade-Republic-Transaktions-Export bzw. Kontoauszug-PDF zuerst, pytr nur als optionaler Fallback außerhalb der App.
- Android-26-Kompatibilität für CSV-, XLSX- und MT940-Importe wiederhergestellt (vorher `InputStream.readNBytes`-Nutzung ab API 33).
- GitHub-Release-Upload robuster gemacht: ersetzt `softprops/action-gh-release` durch direkten `gh release upload --clobber`, um sporadische Temp-Dir-Fehler zu vermeiden.
- APK und signiertes Artefakt:
  - GitHub Release: https://github.com/Apfelkringel/kontoklar-android/releases/tag/v0.83.5
  - Drive-Ordner „KontoKlar Android“: https://drive.google.com/drive/folders/1FnRMk7gf9xzqqJuMFsmIQmO1bNKbRrPf
  - APK: https://github.com/Apfelkringel/kontoklar-android/releases/download/v0.83.5/app-release.apk
  - SHA-256: `aeea3d6cac5cfadfc8229c5bb95db38577a91204eed07c6da57ad68891e6ab3e`

## v0.83.4 – 17.09.2026

- Erste Veröffentlichung mit aktualisiertem Bankimport-Workflow und Android-26-Fix.
- GitHub Release: https://github.com/Apfelkringel/kontoklar-android/releases/tag/v0.83.4

## v0.83.3 – 17.09.2026

- Vorheriger stabiler Stand (Build 86), identisches Sicherheitsprofil.

## Quellenarchiv für Drive

Das vollständige Quellarchiv enthält neben `app/` auch `banking-api/` (Cloudflare-Worker, Migrationen und Tests), aber keine Build-Artefakte, `node_modules/`, `.dev.vars` oder den privaten Ordner `signing/`.
