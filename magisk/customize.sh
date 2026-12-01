#!/system/bin/sh
# Eseguito da Magisk durante l'installazione del modulo.
APK="$MODPATH/system/priv-app/PrivateDialer/PrivateDialer.apk"
if [ ! -f "$APK" ]; then
  abort "! APK mancante nel modulo: ricrea lo zip con scripts/build-magisk.sh"
fi
if [ "$API" -lt 29 ]; then
  abort "! Serve Android 10 o successivo"
fi
ui_print "- Dialer Privato installato come app privilegiata"
ui_print "- Se avevi installato l'APK a mano, disinstallalo prima di riavviare"
set_perm_recursive "$MODPATH/system" 0 0 0755 0644
