#!/bin/sh
# Compila e instala en la tele: ./deploy.sh ip:puerto  (o deja la direccion en el fichero tv.local)
set -e
cd "$(dirname "$0")"; O=$(./build.sh); echo "$O" | tail -1 # sin tuberia: si no compila, no se instala el apk anterior
D=${1:-$(cat tv.local 2>/dev/null || true)}; [ -n "$D" ] || { echo "Uso: ./deploy.sh ip:puerto"; exit 1; }
adb -s $D install -r tvhome.apk
adb -s $D shell 'pm grant local.tv.home android.permission.READ_TV_LISTINGS; pm grant local.tv.home android.permission.WRITE_SECURE_SETTINGS; appops set local.tv.home GET_USAGE_STATS allow'
# Boton de ajustes del mando: se anade a los servicios ya activos, sin quitar ninguno
adb -s $D shell 'S=local.tv.home/local.tv.home.KeyService; C=$(settings get secure enabled_accessibility_services); case "$C" in *$S*) ;; null|"") settings put secure enabled_accessibility_services $S;; *) settings put secure enabled_accessibility_services "$C:$S";; esac; settings put secure accessibility_enabled 1'
