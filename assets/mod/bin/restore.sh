#!/system/bin/sh
# 恢复系统默认：删除本模块加的 qdisc，ifb0 关闭。不触发任何重启。
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
. "$MODDIR/bin/lib.sh"

APPLIED=$(cat "$STATEDIR/applied" 2>/dev/null)

# 1) 有记录：精确清理记录的接口
if [ -n "$APPLIED" ]; then
  $TC qdisc del dev "$APPLIED" root 2>/dev/null
  $TC qdisc del dev "$APPLIED" ingress 2>/dev/null
  # 清掉挂在 clsact ingress 上的重定向 filter（不删 clsact 本身，保留 tethering BPF）
  $TC filter del dev "$APPLIED" parent ffff:fff2 2>/dev/null
  $TC filter del dev "$APPLIED" parent ffff: 2>/dev/null
  # 恢复 WiFi 驱动默认的 mq 多队列
  $TC qdisc replace dev "$APPLIED" root mq 2>/dev/null
fi

# 2) 兜底：扫 AP 形态接口（不含 wlan0，避免动到 WiFi 上网口）
for i in $($IP -o link 2>/dev/null | $AWK -F': ' '{print $2}'); do
  case "$i" in
    wlan[1-9]*|softap[0-9]*|ap[0-9]*|ap_br_wlan*|ap_br_softap*)
      $TC qdisc del dev "$i" root 2>/dev/null
      $TC qdisc del dev "$i" ingress 2>/dev/null
      $TC filter del dev "$i" parent ffff:fff2 2>/dev/null
      $TC filter del dev "$i" parent ffff: 2>/dev/null
      $TC qdisc replace dev "$i" root mq 2>/dev/null
      ;;
  esac
done

# 3) ifb0 完全复位
$TC qdisc del dev ifb0 root 2>/dev/null
$IP link set ifb0 down 2>/dev/null

# 4) 清掉拉黑规则（配置里的名单保留，重新开热点还会装回去）
/system/bin/sh "$MODDIR/bin/block.sh" clear >/dev/null 2>&1

# 5) 清掉 VPN 共享规则（开关状态保留）
/system/bin/sh "$MODDIR/bin/vpn_share.sh" clear >/dev/null 2>&1

rm -f "$STATEDIR/applied"
echo "[restore] 已恢复默认 qdisc"
[ -n "$APPLIED" ] && $TC qdisc show dev "$APPLIED" 2>/dev/null | head -3
exit 0