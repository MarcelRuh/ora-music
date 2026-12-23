# Android-App für Updates über den Server

Der Server bietet die Datei `ora-music.apk` aus diesem Ordner der App als Update an
(`GET /api/app/latest`, `GET /api/app/apk`). `release.json` beschreibt die Version:

```json
{"version_code": 6, "version_name": "1.4.1", "sha256": "<SHA-256 der APK>"}
```

- Die APK selbst liegt nicht auf `main`, sondern auf dem Zweig `app-release`. Die CI holt sie
  beim Image-Bau hierher und bricht bei fehlender APK oder falscher Prüfsumme ab.
- Passt die Prüfsumme nicht, bietet der Server die APK nicht an.
- Eigener Ordner statt Image-Inhalt: Umgebungsvariable `ORA_APK_DIR` setzen.
- Die Release-APK ist mit einem Schlüssel signiert, der nicht im Repository liegt.
