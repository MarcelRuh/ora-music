#!/bin/sh
# Startet als root nur, um /data dem Benutzer ora (1000:1000) zu geben, und läuft dann ohne Root weiter.
# Mit "user:" in Compose gestartet (kein root), wird direkt ausgeführt.
set -e
if [ "$(id -u)" = "0" ]; then
    if [ "$(stat -c %u:%g /data)" != "$(id -u ora):$(id -g ora)" ]; then
        chown -R ora:ora /data
    fi
    # Downloads brauchen Schreibrechte im Musikordner. Nur auf ausdrücklichen Wunsch Besitzer ändern.
    if [ -d /music ]; then
        case "${ORA_MUSIC_CHOWN:-false}" in
            1|true|yes|on) chown -R ora:ora /music || echo "ora-music: chown /music fehlgeschlagen" >&2 ;;
        esac
        if ! setpriv --reuid=ora --regid=ora --clear-groups -- test -w /music; then
            echo "ora-music: /music ist für UID 1000 nicht beschreibbar – Downloads sind deaktiviert (Abspielen geht weiter)." >&2
        fi
    fi
    # Gruppen von ora (audio) plus per group_add zugewiesene Gruppen behalten, root-Gruppe 0 nicht.
    groups="$( { id -G ora; id -G; } | tr ' ' '\n' | grep -vx 0 | sort -un | paste -sd, -)"
    export HOME=/home/ora USER=ora
    exec setpriv --reuid=ora --regid=ora --groups="$groups" -- "$@"
fi
exec "$@"
