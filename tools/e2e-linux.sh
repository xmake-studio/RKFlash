#!/bin/bash
# Сквозная проверка в Linux (от root): модель устройства -> USB/IP -> ядро -> программа.
# e2e-linux.sh <update.img> <папка с jar> [параметры flash]
set -u
here=$(dirname "$(readlink -f "$0")"); img=$1; cp=$2; shift 2
work=$(mktemp -d); java=${JAVA:-java}
modprobe vhci-hcd || exit 1
python3 "$here/rkemu.py" "$img" "$work/emu.log" & emu=$!
trap 'usbip detach -p 0 >/dev/null 2>&1; kill $emu $loop 2>/dev/null; rm -rf "$work"' EXIT
sleep 1
# Модель «переподключается» после запуска загрузчика: подключаем её снова.
( while kill -0 $emu 2>/dev/null; do usbip port 2>/dev/null | grep -q 2207 || usbip attach -r 127.0.0.1 -b 1-1 >/dev/null 2>&1; sleep 0.5; done ) & loop=$!
for i in $(seq 20); do grep -ls 2207 /sys/bus/usb/devices/*/idVendor >/dev/null 2>&1 && break; sleep 0.5; done
"$java" -cp "$cp/*" ru.rkflash.desktop.MainKt --cli list
"$java" -Xmx512m -cp "$cp/*" ru.rkflash.desktop.MainKt --cli flash "$img" "$@"; code=$?
sleep 0.5; echo "--- журнал модели"; cat "$work/emu.log"
exit $code
