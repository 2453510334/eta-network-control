#!/system/bin/sh
# 把本机 VPN 共享给热点客户端
# 思路：客户端源网段 → 策略路由进 VPN 接口 → POSTROUTING 做 MASQUERADE。
# 注意：这是给"连热点的那几台设备"单独铺的一条路，跟 VPN 应用自己按 uid 建的路由互不影响。
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
. "$MODDIR/bin/lib.sh"

IPT=/system/bin/iptables
TAG="eta-vpn"
TABLE=8800
PREF=8800

vpn_iface() {
  for i in $($IP -o link show up 2>/dev/null | $AWK -F': ' '{print $2}'); do
    case "$i" in
      tun[0-9]*|wg[0-9]*|ppp[0-9]*|ipsec[0-9]*|utun[0-9]*|tap[0-9]*)
        [ "$i" = "$(hotspot_iface)" ] && continue
        printf '%s' "$i"; return 0;;
    esac
  done
  return 1
}

subnet_of() { # iface -> a.b.c.0/len
  $IP -4 -o addr show dev "$1" 2>/dev/null | $AWK '{print $4; exit}' | $AWK -F'[/.]' '
    NF>=5 {
      len=$5+0
      if (len==24)      print $1"."$2"."$3".0/24"
      else if (len==16) print $1"."$2".0.0/16"
      else if (len==8)  print $1".0.0.0/8"
      else              print $1"."$2"."$3"."$4"/"len
    }'
}

clear_rules() {
  # FORWARD
  n=0
  while [ $n -lt 20 ]; do
    line=$($IPT -S FORWARD 2>/dev/null | /system/bin/grep -F "$TAG" | head -1)
    [ -z "$line" ] && break
    eval "$IPT $(printf '%s' "$line" | sed 's/^-A /-D /')" 2>/dev/null || break
    n=$((n+1))
  done
  # nat POSTROUTING
  n=0
  while [ $n -lt 20 ]; do
    line=$($IPT -t nat -S POSTROUTING 2>/dev/null | /system/bin/grep -F "$TAG" | head -1)
    [ -z "$line" ] && break
    eval "$IPT -t nat $(printf '%s' "$line" | sed 's/^-A /-D /')" 2>/dev/null || break
    n=$((n+1))
  done
  # 策略规则
  for p in $($IP rule show 2>/dev/null | /system/bin/grep "lookup $TABLE" | $AWK -F: '{print $1}'); do
    $IP rule del pref "$p" 2>/dev/null
  done
  $IP route flush table "$TABLE" 2>/dev/null
  return 0
}

apply() {
  clear_rules
  if [ "$(cfg_get VPNSHARE 0)" != "1" ]; then
    echo "[vpn] 未开启"
    return 0
  fi
  AP=$(hotspot_iface)
  if [ -z "$AP" ]; then echo "[vpn] 未开热点，跳过"; return 0; fi
  SUB=$(subnet_of "$AP")
  if [ -z "$SUB" ]; then echo "[vpn] 取不到热点网段"; return 0; fi
  VPN=$(vpn_iface)
  if [ -z "$VPN" ]; then echo "[vpn] 未检测到 VPN 接口（先连上 VPN）"; return 0; fi

  $IP route replace default dev "$VPN" table "$TABLE" 2>/dev/null

  DEVS=$(cfg_get VPN_DEVS "")
  MODE=$(cfg_get VPN_MODE all)
  if [ "$MODE" != "some" ]; then
    # 全部设备走 VPN
    $IPT -I FORWARD 1 -i "$AP" -o "$VPN" -m comment --comment "$TAG" -j ACCEPT 2>/dev/null
    $IPT -I FORWARD 1 -i "$VPN" -o "$AP" -m comment --comment "$TAG" -j ACCEPT 2>/dev/null
    $IPT -t nat -I POSTROUTING 1 -s "$SUB" -o "$VPN" -m comment --comment "$TAG" -j MASQUERADE 2>/dev/null
    $IP rule add from "$SUB" lookup "$TABLE" pref "$PREF" 2>/dev/null
    echo "[vpn] 全部设备 $SUB -> $VPN"
    return 0
  fi

  # 只给白名单里的设备走 VPN（按 MAC 解析成当前 IP，逐台铺）
  N=0
  OLDIFS=$IFS; IFS=';'
  for m in $DEVS; do
    IFS=';'
    m=$(printf '%s' "$m" | tr 'A-F' 'a-f')
    [ -z "$m" ] && continue
    dip=$(ip_for_mac "$m" "$AP")
    [ -z "$dip" ] && continue
    $IPT -I FORWARD 1 -s "$dip" -o "$VPN" -m comment --comment "$TAG" -j ACCEPT 2>/dev/null
    $IPT -I FORWARD 1 -i "$VPN" -d "$dip" -m comment --comment "$TAG" -j ACCEPT 2>/dev/null
    $IPT -t nat -I POSTROUTING 1 -s "$dip/32" -o "$VPN" -m comment --comment "$TAG" -j MASQUERADE 2>/dev/null
    $IP rule add from "$dip/32" lookup "$TABLE" pref "$PREF" 2>/dev/null
    N=$((N+1))
  done
  IFS=$OLDIFS
  echo "[vpn] 白名单 $N 台 -> $VPN"
}

dev_on() {
  m=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  [ -z "$m" ] && { echo "ERR 缺少 MAC"; return 1; }
  CUR=$(cfg_get VPN_DEVS "")
  NEW=$(printf '%s\n' "$(printf '%s' "$CUR" | tr ';' '\n')" | $AWK -v m="$m" '$0!="" && $0!=m' | tr '\n' ';' | sed 's/;$//')
  [ -n "$NEW" ] && NEW="$NEW;"
  /system/bin/sh "$MODDIR/bin/set_cfg.sh" "VPN_DEVS=$NEW$m" >/dev/null 2>&1
  apply >/dev/null 2>&1
  echo "OK $m 已加入 VPN 白名单"
}

dev_off() {
  m=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  NEW=$(printf '%s\n' "$(printf '%s' "$(cfg_get VPN_DEVS "")" | tr ';' '\n')" | $AWK -v m="$m" '$0!="" && $0!=m' | tr '\n' ';' | sed 's/;$//')
  /system/bin/sh "$MODDIR/bin/set_cfg.sh" "VPN_DEVS=$NEW" >/dev/null 2>&1
  apply >/dev/null 2>&1
  echo "OK $m 已移出 VPN 白名单"
}

status() {
  AP=$(hotspot_iface); VPN=$(vpn_iface); SUB="-"
  [ -n "$AP" ] && SUB=$(subnet_of "$AP")
  DEVS=$(cfg_get VPN_DEVS "")
  echo "enabled=$(cfg_get VPNSHARE 0)"
  echo "mode=$(cfg_get VPN_MODE all)"
  echo "devs=$DEVS"
  echo "ap_if=${AP:-none}"
  echo "ap_subnet=${SUB:--}"
  echo "vpn_if=${VPN:-none}"
  echo "fw_rules=$($IPT -S FORWARD 2>/dev/null | /system/bin/grep -c -F "$TAG")"
  echo "nat_rules=$($IPT -t nat -S POSTROUTING 2>/dev/null | /system/bin/grep -c -F "$TAG")"
  echo "ip_rule=$($IP rule show 2>/dev/null | /system/bin/grep -c "lookup $TABLE")"
  echo "route=$($IP route show table "$TABLE" 2>/dev/null | tr '\n' ' ')"
  echo "ip_forward=$(cat /proc/sys/net/ipv4/ip_forward 2>/dev/null)"
}

case "$1" in
  on)
    /system/bin/sh "$MODDIR/bin/set_cfg.sh" "VPNSHARE=1" >/dev/null 2>&1
    apply
    ;;
  off)
    /system/bin/sh "$MODDIR/bin/set_cfg.sh" "VPNSHARE=0" >/dev/null 2>&1
    clear_rules
    echo "OK 已取消 VPN 共享"
    ;;
  apply)   apply ;;
  clear)   clear_rules; echo "OK 已清除 VPN 共享规则" ;;
  devon)   dev_on "$2" ;;
  devoff)  dev_off "$2" ;;
  status)  status ;;
  *) echo "用法: vpn_share.sh on|off|apply|clear|devon <mac>|devoff <mac>|status" ;;
esac
