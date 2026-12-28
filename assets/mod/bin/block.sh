#!/system/bin/sh
# 拉黑 / 踢下线
# 拉黑：按 MAC 在 FORWARD 上 DROP（上行按 mac-source，下行按解析到的 IP 双向）
#       规则都带 --comment eta-block，清理时按标记扫，不会误删系统的 tethering 规则
# 踢下线：优先 hostapd_cli deauthenticate，失败回退 iw station del
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
. "$MODDIR/bin/lib.sh"

IPT=/system/bin/iptables
TAG="eta-block"
# 注意：这里不能用 $2，add/del/kick 的 $2 是 MAC，会把 MAC 当成接口名
IF=$(hotspot_iface)

clear_rules() {
  n=0
  while [ $n -lt 40 ]; do
    line=$($IPT -S FORWARD 2>/dev/null | /system/bin/grep -F "$TAG" | head -1)
    [ -z "$line" ] && break
    rule=$(printf '%s' "$line" | sed 's/^-A /-D /')
    eval "$IPT $rule" 2>/dev/null || break
    n=$((n+1))
  done
  return 0
}

installed() { $IPT -S FORWARD 2>/dev/null | /system/bin/grep -c -F "$TAG" 2>/dev/null || echo 0; }

apply() {
  clear_rules
  BL=$(cfg_get BLOCKED "")
  if [ -z "$BL" ]; then echo "[block] 无拉黑设备"; return 0; fi
  if [ -z "$IF" ]; then echo "[block] 未开热点，规则未安装"; return 0; fi
  OLDIFS=$IFS; IFS=';'
  for m in $BL; do
    IFS=';'
    m=$(printf '%s' "$m" | tr 'A-F' 'a-f')
    [ -z "$m" ] && continue
    if [ "$m" = "zz:zz" ]; then continue; fi
    $IPT -I FORWARD 1 -i "$IF" -m mac --mac-source "$m" -m comment --comment "$TAG" -j DROP 2>/dev/null
    ip=$(ip_for_mac "$m" "$IF")
    if [ -n "$ip" ]; then
      $IPT -I FORWARD 1 -d "$ip" -m comment --comment "$TAG" -j DROP 2>/dev/null
      $IPT -I FORWARD 1 -s "$ip" -m comment --comment "$TAG" -j DROP 2>/dev/null
    fi
    echo "[block] $m ${ip:-(暂无IP，按 MAC 拦上行)}"
  done
  IFS=$OLDIFS
  echo "[block] 生效规则 $(installed) 条"
  return 0
}

add_mac() {
  m=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  [ -z "$m" ] && { echo "ERR 缺少 MAC"; return 1; }
  NEW=$(cfg_get BLOCKED "" | tr ';' '\n' | $AWK -v m="$m" '$0!="" && $0!=m' | tr '\n' ';' | sed 's/;$//')
  [ -n "$NEW" ] && NEW="$NEW;"
  /system/bin/sh "$MODDIR/bin/set_cfg.sh" "BLOCKED=$NEW$m" >/dev/null 2>&1
  apply >/dev/null 2>&1
  echo "OK $m 已拉黑"
}

del_mac() {
  m=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  NEW=$(cfg_get BLOCKED "" | tr ';' '\n' | $AWK -v m="$m" '$0!="" && $0!=m' | tr '\n' ';' | sed 's/;$//')
  /system/bin/sh "$MODDIR/bin/set_cfg.sh" "BLOCKED=$NEW" >/dev/null 2>&1
  apply >/dev/null 2>&1
  echo "OK $m 已取消拉黑"
}

kick() {
  m=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  [ -z "$m" ] && { echo "ERR 缺少 MAC"; return 1; }
  [ -z "$IF" ] && { echo "ERR 未开热点"; return 1; }
  online() { /system/bin/iw dev "$IF" station dump 2>/dev/null | /system/bin/grep -ci "station $m"; }

  if [ "$(online)" = "0" ]; then
    echo "ERR $m 当前不在线"
    return 1
  fi

  # 1) nl80211 直接删站点：本机实测有效，hostapd_cli 在这台机器上所有命令都超时
  /system/bin/iw dev "$IF" station del "$m" >/dev/null 2>&1
  i=0
  while [ $i -lt 10 ]; do
    sleep 0.2
    [ "$(online)" = "0" ] && break
    i=$((i+1))
  done
  if [ "$(online)" = "0" ]; then
    echo "OK $m 已断开（设备一般会自动重连）"
    return 0
  fi

  # 2) 回退 hostapd_cli（不同 ROM 可用性不同；超时视为失败）
  if [ -x /vendor/bin/hostapd_cli ]; then
    for p in /data/vendor/wifi/hostapd/ctrl /data/vendor/wifi/hostapd/sockets; do
      out=$(/vendor/bin/hostapd_cli -p "$p" -i "$IF" deauthenticate "$m" 2>&1)
      case "$out" in *"timed out"*|*"Failed"*|*"UNKNOWN"*) continue ;; esac
      sleep 1
      [ "$(online)" = "0" ] && { echo "OK $m 已断开（设备一般会自动重连）"; return 0; }
    done
  fi

  echo "ERR 踢下线没生效，改用「拉黑」可以强制断网"
  return 1
}

case "$1" in
  apply)   IF=${2:-$IF}; apply ;;
  clear)   clear_rules; echo "OK 已清除拉黑规则" ;;
  add)     add_mac "$2" ;;
  del)     del_mac "$2" ;;
  kick)    kick "$2" ;;
  list)    cfg_get BLOCKED "" | tr ';' '\n' | sed '/^$/d' ;;
  count)   installed ;;
  *) echo "用法: block.sh apply|clear|add <mac>|del <mac>|kick <mac>|list|count" ;;
esac
