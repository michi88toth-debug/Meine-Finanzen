# CloudMusic

Android-Musikplayer für eine persönliche Musikbibliothek in OneDrive.

## Aktueller Stand
- Separater Branch: `cloudmusic` (BudgetPro / Meine-Finanzen auf `main` bleibt unverändert).
- Ordnerauswahl über den Android-Dateiauswahldialog (Storage Access Framework).
- Rekursives Einlesen von unterstützten Audiodateien.
- Wiedergabe über Media3 / ExoPlayer und Medien-Session als Grundlage für Android Auto.
- GitHub Actions baut eine Debug-APK und stellt sie als Workflow-Artefakt bereit.

## Wichtiger OneDrive-Hinweis
Die Ordnerauswahl funktioniert nur, wenn OneDrive auf dem Gerät im Android-Dateiauswahldialog als Speicheranbieter angeboten wird und dauerhaften Lesezugriff gewährt. Das muss auf dem Samsung-Gerät getestet werden. Microsoft Graph OAuth ist in dieser Variante nicht eingerichtet.

## APK bauen
GitHub → Actions → CloudMusic Android APK → Run workflow. Nach erfolgreichem Build das Artefakt `CloudMusic-debug-apk` herunterladen.
