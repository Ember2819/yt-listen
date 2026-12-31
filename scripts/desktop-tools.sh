#!/usr/bin/env bash
# Build a small independent FFmpeg executable and stage the pinned yt-dlp release.
# Run from Bash on Linux or macOS, or a MinGW UCRT64 shell on Windows.
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
cache="$root/desktop/build/tools-cache"
ff_version=8.1.4
yt_version=2026.12.12
jobs=${LISTEN_BUILD_JOBS:-2}
mkdir -p "$cache"

case "$(uname -m)" in
    x86_64|amd64) arch=x64 ;;
    aarch64|arm64) arch=arm64 ;;
    *) echo "This CPU has no supported desktop package." >&2; exit 1 ;;
esac
suffix=
platform_flags=()
libc=system
case "$(uname -s)" in
    Linux)
        os=linux
        camera=v4l2
        if [[ ${LISTEN_STATIC_FFMPEG:-0} == 1 ]]; then
            # Keep a release build independent of the build host's glibc. Only add the
            # kernel header directories required by V4L2, not the host's libc headers.
            libc=musl
            command -v musl-gcc >/dev/null || { echo "Install musl-tools or musl for a static build." >&2; exit 1; }
            headers="$cache/kernel-$arch"
            mkdir -p "$headers"
            for header in asm asm-generic linux; do
                dir=/usr/include/$header
                if [[ ! -d "$dir" ]]; then dir="/usr/include/$(gcc -print-multiarch)/$header"; fi
                [[ -d "$dir" ]] || { echo "Missing Linux headers: $header" >&2; exit 1; }
                ln -sfn "$dir" "$headers/$header"
            done
            platform_flags=(--cc=musl-gcc --host-cc=cc --host-ld=cc --extra-ldflags=-static "--extra-cflags=-isystem../kernel-$arch")
        fi
        if [[ $arch == x64 ]]; then
            yt_asset=yt-dlp_linux
            yt_hash=57fb976d662123be366065e364f0f4a8924007c2988c7b1ca3b309201333cc7a
        else
            yt_asset=yt-dlp_linux_aarch64
            yt_hash=13bfe554bc33a4c476a57f95484ddc3003a67d57381002ce2193005b84cbb81a
        fi ;;
    Darwin)
        os=macos
        camera=avfoundation
        platform_flags=(--enable-avfoundation)
        yt_asset=yt-dlp_macos
        yt_hash=1f5896e8d8f6a29c97ce1b9831923284cbe852d086a52b9d7286065e5bbed619 ;;
    MINGW*|MSYS*|UCRT*)
        os=windows
        suffix=.exe
        camera=dshow
        platform_flags=(--extra-ldflags=-static)
        if [[ $arch == x64 ]]; then
            yt_asset=yt-dlp.exe
            yt_hash=4ecf269cf8d492df9a1e5c8b52658a2b531bb18cb7739045229707fa3d8c76b6
        else
            yt_asset=yt-dlp_arm64.exe
            yt_hash=3d672ebda85418e572033f6239c9f93f1c93b0db4f85460a84e62333e3e2a229
        fi ;;
    *) echo "Unsupported desktop OS" >&2; exit 1 ;;
esac

digest() {
    if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d ' ' -f1
    else shasum -a 256 "$1" | cut -d ' ' -f1
    fi
}

fetch() {
    local url=$1 target="$cache/$2" expected=$3
    if [[ -f "$target" ]] && [[ $(digest "$target") == "$expected" ]]; then return; fi
    curl --fail --location --proto '=https' --proto-redir '=https' --retry 3 --connect-timeout 30 --max-time 600 \
        --silent --show-error "$url" -o "$target.part"
    if [[ $(digest "$target.part") != "$expected" ]]; then
        echo "Checksum mismatch for $2" >&2
        exit 1
    fi
    mv "$target.part" "$target"
}

dest="$root/desktop/build/native-resources/$os-$arch"
bin="$dest/bin"
notices="$dest/notices"
mkdir -p "$bin" "$notices"
ff_archive="ffmpeg-$ff_version.tar.xz"
fetch "https://ffmpeg.org/releases/$ff_archive" "$ff_archive" 8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac
yt_release="https://github.com/yt-dlp/yt-dlp/releases/download/$yt_version"
yt_repo="https://raw.githubusercontent.com/yt-dlp/yt-dlp/$yt_version"
fetch "$yt_release/$yt_asset" "$yt_asset" "$yt_hash"
fetch "$yt_release/yt-dlp.tar.gz" "yt-dlp-$yt_version.tar.gz" 8376e3b29d340851a8e17fe1d061dc78c9e9ff137f0e3bc21581105039acec25
fetch "$yt_repo/LICENSE" yt-dlp-LICENSE 7e12e5df4bae12cb21581ba157ced20e1986a0508dd10d0e8a4ab9a4cf94e85c
fetch "$yt_repo/THIRD_PARTY_LICENSES.txt" yt-dlp-THIRD_PARTY_LICENSES.txt 510233b06ab5222b087d3384ac82ee3f369fde9991fb71e08175d88b72383584
cp "$cache/$yt_asset" "$bin/yt-dlp$suffix"
cp "$cache"/yt-dlp-{LICENSE,THIRD_PARTY_LICENSES.txt} "$notices/"
cp "$cache/$ff_archive" "$cache/yt-dlp-$yt_version.tar.gz" "$notices/"
cp "$root/scripts/desktop-tools.sh" "$notices/"
cp "$root/LICENSE" "$notices/Listen-LICENSE.txt"
if [[ $libc == musl ]]; then
    license=${LISTEN_MUSL_LICENSE:-/usr/share/licenses/musl/COPYRIGHT}
    if [[ ! -f "$license" ]]; then license=/usr/share/doc/musl/copyright; fi
    cp "$license" "$notices/musl-COPYRIGHT"
else
    rm -f "$notices/musl-COPYRIGHT"
fi

src="$cache/ffmpeg-$ff_version"
if [[ ! -e "$src/configure" ]]; then tar -xJf "$cache/$ff_archive" -C "$cache"; fi
cp "$src/COPYING.LGPLv2.1" "$notices/FFmpeg-COPYING.LGPLv2.1"
cp "$src/COPYING.GPLv3" "$notices/COPYING.GPLv3"
work="$cache/ffmpeg-$os-$arch-$libc-$(digest "$root/scripts/desktop-tools.sh" | cut -c1-12)"
mkdir -p "$work"
cd "$work"
if [[ ! -f ffbuild/config.mak ]]; then
    # FFmpeg recognises a local src/ link. This keeps checkout names out of
    # compiled diagnostics and supports source paths containing spaces.
    if [[ $os != windows ]]; then ln -sfn "../ffmpeg-$ff_version" src; fi
    "$src/configure" \
        --disable-autodetect --disable-everything --disable-doc --disable-debug --disable-ffplay --disable-ffprobe \
        --disable-shared --enable-static --enable-small --enable-ffmpeg \
        --enable-protocol=file,pipe,http,tcp,crypto \
        --enable-demuxer=aac,ac3,aiff,ape,asf,au,eac3,flac,hls,matroska,mp3,mov,mpegts,ogg,wav,wv \
        --enable-parser=aac,aac_latm,ac3,flac,mjpeg,mpegaudio,opus,vorbis \
        --enable-decoder=aac,aac_latm,ac3,alac,ape,eac3,flac,mjpeg,mp1,mp2,mp3,mp3float,opus,rawvideo,vorbis,wavpack,wmav1,wmav2,wmapro,wmalossless \
        --enable-decoder=pcm_u8,pcm_alaw,pcm_mulaw,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_s32be,pcm_f32le,pcm_f32be,pcm_f64le,pcm_f64be \
        --enable-encoder=pcm_s16le,rawvideo,aac --enable-muxer=pcm_s16le,mp4,rawvideo,hls,null,wav \
        --enable-bsf=aac_adtstoasc --enable-indev="$camera",lavfi \
        --enable-filter=aresample,atempo,dynaudnorm,anullsrc,crop,fps,scale,format \
        ${platform_flags[@]+"${platform_flags[@]}"}
fi
make -j "$jobs" "ffmpeg$suffix"
cp "ffmpeg$suffix" "$bin/ffmpeg$suffix"
chmod +x "$bin/"*
ffmpeg="$bin/ffmpeg$suffix"
if [[ $libc == musl ]] && readelf -l "$ffmpeg" | grep -q 'INTERP'; then
    echo "Expected a static FFmpeg build" >&2
    exit 1
fi
"$ffmpeg" -hide_banner -devices 2>&1 | grep -q "$camera" || { echo "Missing $camera camera input" >&2; exit 1; }
"$ffmpeg" -nostdin -loglevel error -f lavfi -i anullsrc -t 0.1 -af atempo=1.1,dynaudnorm -c:a pcm_s16le -f s16le - >/dev/null
"$ffmpeg" -version > "$notices/FFmpeg-build.txt"
"$bin/yt-dlp$suffix" --ignore-config --no-plugin-dirs --version
cat > "$notices/README.txt" <<NOTICE
Listen runs FFmpeg $ff_version and yt-dlp $yt_version as independent processes.
These programs are provided without warranty. The source archives and the FFmpeg
build script are included in this directory. FFmpeg is unmodified and built with
its LGPL options. The standalone yt-dlp distribution includes third-party
components under GPLv3 or later. See the license files for terms and credits.

https://ffmpeg.org/releases/$ff_archive
$yt_release/$yt_asset
$yt_release/yt-dlp.tar.gz
NOTICE
echo "Staged tools in $dest"
