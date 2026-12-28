#!/system/bin/sh
# 写入配置：set_cfg.sh 'KEY=VALUE' ...
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
CFG=$MODDIR/config.sh
TMP=$CFG.tmp
cp "$CFG" "$TMP" || { echo "ERR copy"; exit 1; }
for kv in "$@"; do
  k=${kv%%=*}
  v=${kv#*=}
  case "$k" in
    ENABLED|IFACE|TOTAL_DL|TOTAL_UL|DEFAULT_DL|DEFAULT_DL_CEIL|DEFAULT_UL|DEFAULT_UL_CEIL|DELAY_MS|JITTER_MS|LOSS_PCT|RULES|DEV_RULES|BLOCKED|VPNSHARE|VPN_DEVS|VPN_MODE|HOTOPEN|HOTCOOLDOWN|APP_RULES|APP_IFACE|NET_MODE|WIFI_METERED) ;;
    *) continue;;
  esac
  K="$k" V="$v" /system/bin/awk '
    BEGIN{done=0; k=ENVIRON["K"]; v=ENVIRON["V"]}
    { if (index($0, k"=") == 1) { if(!done){print k"="v; done=1}; next } print }
    END{ if(!done) print k"="v }
  ' "$TMP" > "$TMP.2" && mv "$TMP.2" "$TMP"
done
mv "$TMP" "$CFG"
rm -f "$TMP.2"
echo OK