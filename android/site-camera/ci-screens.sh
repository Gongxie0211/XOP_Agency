#!/bin/bash
# 仮想のスマホで一通り動かし、画面と出来上がった写真を out/ に取り出す（CI用）。
# 送信先を空にしたデバッグ版を使うので、本番のGoogleドライブには何も送らない。
set -x
P=jp.crux.sitecamera
OUT=${1:-out-screens}; mkdir -p "$OUT"
# 起動の途中だと許可の設定が消えるので、ホーム画面が出るまで待つ
for i in $(seq 60); do adb shell dumpsys window | grep -q "mCurrentFocus.*[Ll]auncher" && break; sleep 3; done
sleep 10
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb root; sleep 3; adb wait-for-device
adb shell settings put secure location_mode 3
adb shell cmd uimode night no
for p in CAMERA ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do adb shell pm grant $P android.permission.$p; done
DATA=/data/data/$P/shared_prefs
SITES='[{"id":"t1","name":"20261222_テスト千代田","customer":"見本様","address":"","lat":35.69,"lng":139.75,"webOk":false,"memo":"","createdAt":1},{"id":"t2","name":"20261211_テスト田無","customer":"","address":"","lat":0,"lng":0,"webOk":false,"memo":"","createdAt":2}]'
cat > /tmp/site_camera.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="photographer">見本</string><string name="sites">$(echo "$SITES" | sed 's/"/\&quot;/g')</string></map>
XML
adb shell mkdir -p $DATA
adb push /tmp/site_camera.xml $DATA/site_camera.xml
U=$(adb shell stat -c %u /data/data/$P | tr -d '\r'); adb shell chown -R "$U:$U" $DATA; adb shell restorecon -R /data/data/$P
( while true; do adb emu geo fix 139.7530 35.6938 >/dev/null; sleep 2; done ) & GEO=$!
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
tap() { # 画面の文字や名前から場所を探して押す
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null; adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null
  X=; Y=; read -r X Y < <(python3 - "$1" <<'PY'
import re,sys
for n in re.findall(r'<node [^>]*>', open('/tmp/ui.xml',encoding='utf-8').read()):
    if f'/{sys.argv[1]}"' in n:
        a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups()); print((a+c)//2,(b+d)//2); break
PY
)
  if [ -z "$X" ]; then echo "見つからない: $1"; shot "error_$1"; else adb shell input tap "$X" "$Y"; fi
}
adb logcat -c
adb shell am start -n $P/.MainActivity; sleep 8; shot 1_main
adb shell am start -n $P/.CameraActivity --es siteId t1; sleep 45; shot 2_before
tap shutter; sleep 8; tap stDuring; sleep 1; shot 3_during
adb shell input keyevent KEYCODE_VOLUME_DOWN; sleep 8
tap stAfter; sleep 1; tap btnOverlay; sleep 2; shot 4_after_overlay
tap shutter; sleep 1; tap shutter; sleep 10
tap btnZoom; sleep 2; tap stM3; sleep 1; shot 5_month3
adb shell input keyevent KEYCODE_BACK; sleep 3; shot 6_main_after
kill $GEO
adb pull /sdcard/Android/data/$P/files/Pictures "$OUT/pictures"
adb logcat -d | grep -E "AndroidRuntime|FATAL|$P" | tail -200 > "$OUT/log.txt"
find "$OUT/pictures" -type f | sort
# 期待：施工前1・施工中1・施工後2 と、それぞれの元画像
N=$(find "$OUT/pictures" -name '*.jpg' | wc -l)
if grep -q "FATAL EXCEPTION" "$OUT/log.txt"; then echo "アプリが落ちた"; exit 1; fi
if [ "$N" -ne 8 ]; then echo "写真の数が違う: $N"; exit 1; fi
