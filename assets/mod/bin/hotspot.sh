#!/system/bin/sh
# 热点开关：走系统 WifiService（cmd wifi start-softap / stop-softap）
# SSID 和密码沿用手机里保存的那套，不修改用户配置
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
. "$MODDIR/bin/lib.sh"

XML_NEW=/data/misc/apexdata/com.android.wifi/WifiConfigStoreSoftAp.xml
XML_OLD=/data/misc/wifi/WifiConfigStoreSoftAp.xml

need_root() {
  if [ "$(id -u 2>/dev/null)" != "0" ]; then
    echo "ERR 需要 root：当前身份 uid=$(id -u 2>/dev/null)，请先在 KernelSU 里授予超级用户权限"
    exit 2
  fi
  if ! command -v cmd >/dev/null 2>&1; then
    echo "ERR 找不到 cmd 命令，系统环境异常"
    exit 2
  fi
}

cfgfile() {
  if [ -f "$XML_NEW" ]; then echo "$XML_NEW"
  elif [ -f "$XML_OLD" ]; then echo "$XML_OLD"
  fi
}

xml_unesc() {
  printf '%s' "$1" | sed -e 's/&quot;/"/g' -e "s/&apos;/'/g" -e 's/&lt;/</g' -e 's/&gt;/>/g' -e 's/&amp;/\&/g'
}

read_ap() {
  F=$(cfgfile)
  [ -z "$F" ] && return 1
  A_SSID=$(sed -n 's/.*name="WifiSsid">&quot;\(.*\)&quot;<\/string>.*/\1/p' "$F" | head -1)
  [ -z "$A_SSID" ] && A_SSID=$(sed -n 's/.*name="WifiSsid">\(.*\)<\/string>.*/\1/p' "$F" | head -1)
  A_SSID=$(xml_unesc "$A_SSID")
  A_PASS=$(sed -n 's/.*name="Passphrase">\([^<]*\)<.*/\1/p' "$F" | head -1)
  A_SEC=$(sed -n 's/.*name="SecurityType" value="\([0-9]*\)".*/\1/p' "$F" | head -1)
  [ -z "$A_SSID" ] && return 1
  return 0
}

# SoftApConfiguration.SECURITY_TYPE_* → cmd wifi 的参数
secname() {
  case "$1" in
    0) echo open ;;
    2) echo wpa3_transition ;;
    3) echo wpa3 ;;
    4) echo owe ;;
    5) echo owe_transition ;;
    *) echo wpa2 ;;
  esac
}

iface_ip() { ip -o -4 addr show "$1" 2>/dev/null | awk '{print $4}' | head -1; }
nat_ok()   { iptables -t nat -S 2>/dev/null | grep -E 'tetherctrl_nat_POSTROUTING.*MASQUERADE' >/dev/null 2>&1; }

# 真实状态：接口在不在、有没有分到 IP、tethering 的 NAT 在不在
# 输出 on iface=wlan2 ip=10.66.18.6/24 nat=1   （nat=0 表示起来了但没建立共享）
# 或 off
state() {
  I=$(hotspot_iface)
  if [ -z "$I" ]; then echo "off"; return 1; fi
  IP=$(iface_ip "$I")
  N=0; nat_ok && N=1
  echo "on iface=$I ip=${IP:-none} nat=$N"
  return 0
}

wait_on()  { i=0; while [ $i -lt 12 ]; do hotspot_iface >/dev/null 2>&1 && [ -n "$(hotspot_iface)" ] && return 0; sleep 0.5; i=$((i+1)); done; return 1; }
wait_off() { i=0; while [ $i -lt 12 ]; do [ -z "$(hotspot_iface)" ] && return 0; sleep 0.5; i=$((i+1)); done; return 1; }


case "$1" in
  status)
    need_root
    state ;;

  on)
    need_root
    if [ -n "$(hotspot_iface)" ]; then
      echo "already-on $(state)"
      exit 0
    fi
    if ! read_ap; then
      echo "ERR 读不到系统热点配置，请先在系统设置里手动开一次热点（或设置好名称密码）"
      exit 1
    fi
    S=$(secname "$A_SEC")
    out=$(cmd wifi start-softap "$A_SSID" "$S" "$A_PASS" 2>&1)
    if wait_on; then
      # 接口起来不等于能用：再看 IP 和 NAT，缺哪项都如实标出来
      R=$(state)
      echo "$R ssid=$A_SSID sec=$S"
      case "$R" in
        *nat=1*) exit 0 ;;
        *) echo "WARN 热点已开但没有检测到 tethering 共享（客户端可能上不了网）"; exit 3 ;;
      esac
    fi
    echo "ERR 启动失败: $(printf '%s' "$out" | tail -2 | tr '\n' ' ')"
    exit 1 ;;

  off)
    need_root
    if [ -z "$(hotspot_iface)" ]; then echo "already-off"; exit 0; fi
    cmd wifi stop-softap >/dev/null 2>&1
    if wait_off; then echo "off"; exit 0; fi
    echo "ERR 关闭超时，接口仍在: $(hotspot_iface)"
    exit 1 ;;

  toggle)
    if [ -n "$(hotspot_iface)" ]; then exec /system/bin/sh "$0" off; else exec /system/bin/sh "$0" on; fi ;;

  *)
    echo "usage: hotspot.sh status|on|off|toggle" ;;
esac
