#!/bin/sh
# Runs inside the Linux system: display server, window manager and Chromium.
# Args: width height scale
set -f
W=$1; H=$2; DSF=$3
export HOME=/root DISPLAY=:1 XDG_RUNTIME_DIR=/tmp/runtime
export GOOGLE_API_KEY=no GOOGLE_DEFAULT_CLIENT_ID=no GOOGLE_DEFAULT_CLIENT_SECRET=no
export NO_AT_BRIDGE=1

mkdir -p /tmp/.X11-unix /tmp/runtime /tmp/.desk /root/Downloads /root/.config/gtk-3.0
# Shortcuts in the open/save file window.
printf 'file:///root/Phone Phone\nfile:///root/Downloads Downloads\n' > /root/.config/gtk-3.0/bookmarks
chmod 1777 /tmp /tmp/.X11-unix 2>/dev/null
chmod 700 /tmp/runtime
rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 /tmp/.desk/vnc.sock

# The screen is only reachable through a socket in the app's private storage.
Xvnc :1 -geometry "${W}x${H}" -depth 24 -SecurityTypes None \
  -rfbport -1 -rfbunixpath /tmp/.desk/vnc.sock -rfbunixmode 0600 \
  -nolisten tcp -nolisten local -extension MIT-SHM \
  -AlwaysShared -AcceptSetDesktopSize -dpi 96 -CompareFB 0 -FrameRate 60 &

i=0
while [ ! -e /tmp/.X11-unix/X1 ] && [ $i -lt 100 ]; do sleep 0.1; i=$((i+1)); done

if command -v matchbox-window-manager >/dev/null; then
  matchbox-window-manager -use_titlebar no &
else
  openbox &
fi

PROFILE=/root/.config/chromium
while true; do
  rm -f "$PROFILE"/Singleton*
  # Don't offer "Restore pages?" after Android stopped the app.
  [ -f "$PROFILE/Default/Preferences" ] && \
    sed -i 's/"exit_type":"Crashed"/"exit_type":"Normal"/; s/"exited_cleanly":false/"exited_cleanly":true/' "$PROFILE/Default/Preferences"
  chromium \
    --no-sandbox --test-type --no-first-run --no-default-browser-check \
    --password-store=basic --enable-remote-extensions \
    --disable-gpu --disable-dev-shm-usage --disable-features=Vulkan \
    --renderer-process-limit=4 --no-zygote \
    --force-device-scale-factor="$DSF" \
    --start-maximized --restore-last-session --enable-smooth-scrolling \
    --hide-crash-restore-bubble \
    $(cat /tmp/.desk/open-url 2>/dev/null)
  rm -f /tmp/.desk/open-url
  sleep 1
done
