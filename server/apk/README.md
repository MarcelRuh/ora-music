# Android-App für Updates über den Server

Der Server bietet die Datei `ora-music.apk` aus diesem Ordner der App als Update an
(`GET /api/app/latest`, `GET /api/app/apk`). `release.json` beschreibt die Version:

```json
{"version_code": 3, "version_name": "1.2.0", "sha256": "<SHA-256 der APK>"}
```

- Die APK selbst liegt nicht auf `main`, sondern auf dem Zweig `app-release` (ein einziger Commit,
  wird bei jeder Version ersetzt). Die CI holt sie beim Image-Bau hierher und prüft die Prüfsumme.
- Passt die Prüfsumme nicht, bietet der Server die APK nicht an.
- Eigener Ordner statt Image-Inhalt: Umgebungsvariable `ORA_APK_DIR` setzen.
- Die Release-APK ist mit einem Schlüssel signiert, der nicht im Repository liegt.
