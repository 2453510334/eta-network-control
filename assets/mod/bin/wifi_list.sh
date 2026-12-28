#!/system/bin/sh
# 列出已保存的 WiFi，并标注当前是否在信号范围内、信号强度、计费状态
# 输出：SSID|信号|计费状态|在范围(1/0)
# 信号为空表示当前扫不到
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}

# 已保存 + 计费状态（格式：SSID;true|false|none）
SAVED=$(cmd netpolicy list wifi-networks 2>/dev/null | sort -u)

# 当前扫描结果，取 信号|SSID
SCAN=$(cmd wifi list-scan-results 2>/dev/null | awk 'NF>=5{print $3"|"$5}' | sort -u)

printf '%s\n' "$SAVED" | while IFS=';' read -r ssid met; do
  [ -z "$ssid" ] && continue
  sig=$(printf '%s\n' "$SCAN" | awk -F'|' -v s="$ssid" '$2==s{print $1; exit}')
  if [ -n "$sig" ]; then
    echo "$ssid|$sig|${met:-none}|1"
  else
    echo "$ssid||${met:-none}|0"
  fi
done
