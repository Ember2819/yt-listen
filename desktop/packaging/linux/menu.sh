#!/usr/bin/env bash
# Add the extracted Linux archive to this user's app menu without moving any files.
set -euo pipefail
root=$(cd -- "$(dirname -- "$0")" && pwd -P)
data=${XDG_DATA_HOME:-$HOME/.local/share}
if [[ "$data" != /* ]]; then data="$HOME/.local/share"; fi
target="$data/applications/dev.ytlisten.Listen.desktop"
marker="X-Listen-Portable=true"
if [[ -e "$target" || -L "$target" ]]; then
    if [[ -L "$target" || ! -f "$target" ]] || ! grep -Fxq "$marker" "$target"; then
        echo "An existing launcher at $target belongs to a different installation." >&2
        exit 1
    fi
fi
case "${1:-}" in
    --remove)
        rm -f -- "$target"
        echo "Removed the menu entry. Your Listen files and library are unchanged."
        exit ;;
    "") ;;
    *) echo "Run menu.sh to add Listen to your applications or menu.sh --remove to remove the entry." >&2; exit 2 ;;
esac
if [[ ! -x "$root/bin/Listen" || ! -f "$root/lib/Listen.png" ]]; then
    echo "Keep this script in the extracted Listen directory." >&2
    exit 1
fi
if [[ "$root" == *[[:cntrl:]]* ]]; then
    echo "Choose an installation path without control characters." >&2
    exit 1
fi

# Desktop Entry format applies value escaping first, then Exec quoting and field codes.
icon=$(printf %s "$root/lib/Listen.png" | sed 's/\\/\\\\/g')
command=$(printf %s "$root/bin/Listen" | sed 's/\\/\\\\\\\\/g; s/["$`]/\\\\&/g; s/%/%%/g')
mkdir -p -- "$data/applications"
temp=$(mktemp "$data/applications/.listen-XXXXXXXX")
trap 'rm -f -- "$temp"' EXIT
cat > "$temp" <<ENTRY
[Desktop Entry]
Type=Application
Name=Listen
GenericName=Audio Player
Comment=Play and manage your audio library
Exec="$command" %u
Icon=$icon
StartupWMClass=dev-ytlisten-MainKt
Terminal=false
Categories=AudioVideo;Audio;Player;
Keywords=Audio;Music;Library;Playlists;
$marker
ENTRY
chmod 644 "$temp"
mv -f -- "$temp" "$target"
echo "Listen is in your application menu. Run this script again if you move the folder."
