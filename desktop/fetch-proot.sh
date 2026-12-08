#!/usr/bin/env bash
# Puts proot (from Termux's Android builds) into the APK as native libraries:
#   libproot.so, libproot-loader.so, libproot-loader32.so, libtalloc.so
set -euo pipefail
OUT=${1:-desktop/src/main/jniLibs/arm64-v8a}
REPO=https://packages-cf.termux.dev/apt/termux-main
U=data/data/com.termux/files/usr
work=$(mktemp -d)
curl -fsSL "$REPO/dists/stable/main/binary-aarch64/Packages" > "$work/Packages"
field() { awk -v p="$1" -v f="$2:" '$1=="Package:"{cur=$2} cur==p && $1==f {sub(/^[^ ]+ /,""); print; exit}' "$work/Packages"; }
for p in proot libtalloc libandroid-shmem; do
  f=$(field "$p" Filename)
  echo "$p: $(field "$p" Version) ($f) depends: $(field "$p" Depends)"
  curl -fsSL "$REPO/$f" -o "$work/$p.deb"
  mkdir "$work/$p"
  (cd "$work/$p" && ar x "../$p.deb" && tar -xf data.tar.*)
done
mkdir -p "$OUT"
cp "$work/proot/$U/bin/proot" "$OUT/libproot.so"
cp "$work/proot/$U/libexec/proot/loader" "$OUT/libproot-loader.so"
if [ -f "$work/proot/$U/libexec/proot/loader32" ]; then
  cp "$work/proot/$U/libexec/proot/loader32" "$OUT/libproot-loader32.so"
fi
cp "$(readlink -f "$work/libtalloc/$U/lib/libtalloc.so.2")" "$OUT/libtalloc.so"
cp "$(readlink -f "$work/libandroid-shmem/$U/lib/libandroid-shmem.so")" "$OUT/libandroid-shmem.so"
patchelf --remove-rpath "$OUT/libandroid-shmem.so" || true
patchelf --replace-needed libtalloc.so.2 libtalloc.so "$OUT/libproot.so"
patchelf --set-soname libtalloc.so "$OUT/libtalloc.so"
patchelf --remove-rpath "$OUT/libproot.so"
patchelf --remove-rpath "$OUT/libtalloc.so" || true
chmod 755 "$OUT"/*.so
echo "== needed by libproot.so"; readelf -d "$OUT/libproot.so" | grep NEEDED
for lib in $(readelf -d "$OUT/libproot.so" "$OUT/libtalloc.so" "$OUT/libandroid-shmem.so" | sed -n 's/.*Shared library: \[\(.*\)\]/\1/p' | sort -u); do
  case "$lib" in
    libc.so|libdl.so|libm.so|liblog.so|libtalloc.so|libandroid-shmem.so) ;;
    *) echo "Unexpected dependency: $lib" >&2; exit 1 ;;
  esac
done
ls -la "$OUT"
