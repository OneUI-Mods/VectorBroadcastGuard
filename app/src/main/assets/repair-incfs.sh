#!/system/bin/sh
set -u
umask 022

vector_pid="$(pidof vectord | cut -d ' ' -f 1)"
if [ -z "$vector_pid" ] || [ ! -e "/proc/$vector_pid/ns/mnt" ]; then
    echo 'Vector daemon is not running' >&2
    exit 2
fi

cleanup_mirrors() {
    nsenter -t "$vector_pid" -m -- sh -c '
            for marker in /data/app/~~*/"$1"-*/.vector-incfs-guard; do
                [ -f "$marker" ] || continue
                directory="${marker%/*}"
                [ "$directory" = "$2" ] && continue
                for file in "$directory"/*.apk "$directory"/.*.vector-guard-*; do
                    [ -f "$file" ] && unlink "$file"
                done
                unlink "$marker"
                rmdir "$directory"
                echo "Cleaned $1"
            done
        ' sh "$1" "$2"
}

if [ "${1:-}" = '--cleanup' ]; then
    shift
    for package in "$@"; do
        case "$package" in
            *[!a-zA-Z0-9_.]*|*..*|'') continue ;;
        esac
        # A delayed removal broadcast must not erase a newer installation.
        [ -n "$(pm path "$package" 2>/dev/null | sed -n 's/^package://p')" ] && continue
        cleanup_mirrors "$package" '' || exit 3
        echo "Removed $package"
    done
    exit 0
fi

copied=0
for package in "$@"; do
    case "$package" in
        *[!a-zA-Z0-9_.]*|*..*|'') continue ;;
    esac

    paths="$(pm path "$package" 2>/dev/null | sed -n 's/^package://p')"
    [ -n "$paths" ] || continue

    module=0
    current_dir=''
    while IFS= read -r apk; do
        case "$apk" in
            /data/app/*/*/*.apk) ;;
            *) continue ;;
        esac
        case "$apk" in *..*) continue ;; esac
        [ -n "$current_dir" ] || current_dir="${apk%/*}"
        if unzip -Z -1 "/proc/1/root$apk" 2>/dev/null |
            grep -Eq '^(META-INF/xposed/java_init.list|assets/xposed_init)$'; then
            module=1
            break
        fi
    done <<EOF
$paths
EOF
    cleanup_mirrors "$package" "$current_dir" || exit 3
    [ "$module" -eq 1 ] || continue

    while IFS= read -r apk; do
        case "$apk" in
            /data/app/*/*/*.apk) ;;
            *) continue ;;
        esac
        case "$apk" in *..*) continue ;; esac

        source="/proc/1/root$apk"
        [ -f "$source" ] || continue
        if nsenter -t "$vector_pid" -m -- cmp -s "$source" "$apk"; then
            continue
        fi

        target_dir="${apk%/*}"
        target_name="${apk##*/}"
        temporary="$target_dir/.$target_name.vector-guard-$$"
        nsenter -t "$vector_pid" -m -- mkdir -p "$target_dir" || exit 3
        nsenter -t "$vector_pid" -m -- chmod 755 "$target_dir" || exit 3
        nsenter -t "$vector_pid" -m -- cp "$source" "$temporary" || exit 3
        nsenter -t "$vector_pid" -m -- chmod 644 "$temporary" || exit 3
        nsenter -t "$vector_pid" -m -- mv "$temporary" "$apk" || exit 3
        nsenter -t "$vector_pid" -m -- cmp -s "$source" "$apk" || exit 3
        nsenter -t "$vector_pid" -m -- sh -c ': > "$1/.vector-incfs-guard"' sh "$target_dir" || exit 3
        copied=1
        echo "Mirrored $package $target_name"
    done <<EOF
$paths
EOF

done
echo "copied=$copied"
