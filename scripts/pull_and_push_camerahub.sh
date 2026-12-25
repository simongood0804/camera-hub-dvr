#!/usr/bin/env bash
# 从远端编译服务器拉取指定产品（默认 van233-userdebug）的 camera-hub 编译产物，并推送到 adb 设备。
# 远端根目录默认：/home/guoshun/qcom_6125_s1/android
# 本地缓存目录默认：<repo>/artifacts/<PRODUCT>（保留远端相对路径）
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

PRODUCT="${PRODUCT:-van233}"
REMOTE_HOST="${REMOTE_HOST:-guoshun208}"
REMOTE_ROOT="${REMOTE_ROOT:-/home/guoshun/qcom_6125_s1/android}"
LOCAL_DIR_EXPLICIT=0
if [[ -n "${LOCAL_DIR:-}" ]]; then
    LOCAL_DIR_EXPLICIT=1
else
    LOCAL_DIR="$REPO_ROOT/artifacts/$PRODUCT"
fi
ADB_BIN="${ADB:-adb}"
SERIAL="${ANDROID_SERIAL:-}"

DO_PULL=1
DO_PUSH=1
DO_VERIFY=1
DO_REBOOT=0
SHOW_LIST=0

# 清单格式：远端相对路径|设备路径(空=仅拉取不推送)|权限|说明
# 远端路径中的 {{PRODUCT}} 会在构建清单时替换为当前 PRODUCT
ARTIFACTS=(
    # 可执行程序
    "out/target/product/{{PRODUCT}}/system/bin/camera-hub-service|/system/bin/camera-hub-service|755|exec"
    "out/target/product/{{PRODUCT}}/system/bin/camera-hub-probe|/system/bin/camera-hub-probe|755|exec"
    "out/target/product/{{PRODUCT}}/system/bin/camera-hub-cli|/system/bin/camera-hub-cli|755|exec"
    "out/target/product/{{PRODUCT}}/data/nativetest64/camera-hub-core-test/camera-hub-core-test|/data/nativetest64/camera-hub-core-test/camera-hub-core-test|755|exec"
    "out/target/product/{{PRODUCT}}/testcases/camera-hub-core-test/arm64/camera-hub-core-test||755|local-only(testcases)"
    # 共享库
    "out/target/product/{{PRODUCT}}/system/lib64/libmedia_record_core_shared.so|/system/lib64/libmedia_record_core_shared.so|644|lib64"
    "out/target/product/{{PRODUCT}}/system/lib64/libdatachannel.so.0.21|/system/lib64/libdatachannel.so.0.21|644|lib64"
    "out/target/product/{{PRODUCT}}/system/lib64/camerahub_aidl_interface-cpp.so|/system/lib64/camerahub_aidl_interface-cpp.so|644|lib64"
    "out/target/product/{{PRODUCT}}/system/lib/camerahub_aidl_interface-cpp.so|/system/lib/camerahub_aidl_interface-cpp.so|644|lib32"
    "out/target/product/{{PRODUCT}}/system/lib64/libcamerahub_mock_avm.so|/system/lib64/libcamerahub_mock_avm.so|644|mock"
    "out/target/product/{{PRODUCT}}/system/lib64/libcamerahub_mock_dms.so|/system/lib64/libcamerahub_mock_dms.so|644|mock"
    # JAR / odex / vdex
    "out/target/product/{{PRODUCT}}/system/framework/camerahub_aidl_interface-java.jar|/system/framework/camerahub_aidl_interface-java.jar|644|jar"
    "out/target/product/{{PRODUCT}}/system/framework/oat/arm64/camerahub_aidl_interface-java.odex|/system/framework/oat/arm64/camerahub_aidl_interface-java.odex|644|odex64"
    "out/target/product/{{PRODUCT}}/system/framework/oat/arm64/camerahub_aidl_interface-java.vdex|/system/framework/oat/arm64/camerahub_aidl_interface-java.vdex|644|vdex64"
    "out/target/product/{{PRODUCT}}/system/framework/oat/arm/camerahub_aidl_interface-java.odex|/system/framework/oat/arm/camerahub_aidl_interface-java.odex|644|odex32"
    "out/target/product/{{PRODUCT}}/system/framework/oat/arm/camerahub_aidl_interface-java.vdex|/system/framework/oat/arm/camerahub_aidl_interface-java.vdex|644|vdex32"
    # 静态库（仅拉取到本地，不推设备）
    "out/target/product/{{PRODUCT}}/obj/STATIC_LIBRARIES/libcamera_hub_core_intermediates/libcamera_hub_core.a||644|static"
    "out/soong/.intermediates/packages/services/Car/evs/camera-hub/libcamera_hub_core/android_arm64_armv8-a_kryo300_core_static/libcamera_hub_core.a||644|static-soong"
)

REMOTE_FILES=()
LOCAL_PATHS=()
DEVICE_PATHS=()
MODES=()
NOTES=()

build_artifacts() {
    REMOTE_FILES=()
    LOCAL_PATHS=()
    DEVICE_PATHS=()
    MODES=()
    NOTES=()
    for entry in "${ARTIFACTS[@]}"; do
        IFS='|' read -r rel dev mode note <<< "$entry"
        rel="${rel//\{\{PRODUCT\}\}/$PRODUCT}"
        REMOTE_FILES+=("$rel")
        LOCAL_PATHS+=("$LOCAL_DIR/$rel")
        DEVICE_PATHS+=("$dev")
        MODES+=("$mode")
        NOTES+=("$note")
    done
}

usage() {
    cat <<EOF
用法: $(basename "$0") [选项]

从远端服务器拉取 camera-hub 编译产物（默认拉取全部 18 个文件到本地），
然后推送到 adb 设备（跳过仅本地使用的 testcases / 静态库）。

产品:     $PRODUCT（远端 out/target/product/$PRODUCT）
远端默认: $REMOTE_HOST:$REMOTE_ROOT
本地默认: $LOCAL_DIR
设备:     ${SERIAL:-自动选择唯一 adb 设备}

选项:
  --product <name>               产品名（默认: $PRODUCT，也可用 PRODUCT 环境变量）
  --host <user@host|ssh-alias>   远端 SSH 目标（默认: $REMOTE_HOST）
  --remote-root <dir>            远端 android 根目录（默认: $REMOTE_ROOT）
  --local-dir <dir>              本地缓存目录（默认: <repo>/artifacts/<product>）
  --serial <serial>              adb 设备序列号（默认取 ANDROID_SERIAL 或自动选择）
  --pull-only                    只从远端拉取，不推设备
  --push-only                    只推送本地已拉取的产物，不连远端
  --no-verify                    跳过 sha256 校验（不建议）
  --reboot                       推送完成后重启设备
  --list                         列出清单后退出
  -h, --help                     显示帮助

环境变量:
  PRODUCT, REMOTE_HOST, REMOTE_ROOT, LOCAL_DIR, ANDROID_SERIAL, ADB

示例:
  $(basename "$0")
  $(basename "$0") --product van233
  $(basename "$0") --product other_product --local-dir /tmp/other
  $(basename "$0") --host guoshun@10.14.101.208
  $(basename "$0") --pull-only
  $(basename "$0") --push-only --serial 5063268e
EOF
}

die() {
    echo "错误: $*" >&2
    exit 1
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --product)
            [[ $# -ge 2 ]] || die "--product 需要参数"
            PRODUCT="$2"; shift 2 ;;
        --product=*) PRODUCT="${1#*=}"; shift ;;
        --host)
            [[ $# -ge 2 ]] || die "--host 需要参数"
            REMOTE_HOST="$2"; shift 2 ;;
        --host=*) REMOTE_HOST="${1#*=}"; shift ;;
        --remote-root)
            [[ $# -ge 2 ]] || die "--remote-root 需要参数"
            REMOTE_ROOT="$2"; shift 2 ;;
        --remote-root=*) REMOTE_ROOT="${1#*=}"; shift ;;
        --local-dir)
            [[ $# -ge 2 ]] || die "--local-dir 需要参数"
            LOCAL_DIR="$2"; LOCAL_DIR_EXPLICIT=1; shift 2 ;;
        --local-dir=*) LOCAL_DIR="${1#*=}"; LOCAL_DIR_EXPLICIT=1; shift ;;
        --serial)
            [[ $# -ge 2 ]] || die "--serial 需要参数"
            SERIAL="$2"; shift 2 ;;
        --serial=*) SERIAL="${1#*=}"; shift ;;
        --pull-only) DO_PULL=1; DO_PUSH=0; shift ;;
        --push-only) DO_PULL=0; DO_PUSH=1; shift ;;
        --no-verify) DO_VERIFY=0; shift ;;
        --reboot) DO_REBOOT=1; shift ;;
        --list) SHOW_LIST=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) die "未知参数: $1（使用 --help 查看用法）" ;;
    esac
done

REMOTE_ROOT="${REMOTE_ROOT%/}"
[[ -n "$PRODUCT" ]] || die "PRODUCT 不能为空"
if [[ "$PRODUCT" == */* || "$PRODUCT" == ".." || "$PRODUCT" == "." ]]; then
    die "非法产品名: $PRODUCT"
fi
if [[ "$LOCAL_DIR_EXPLICIT" -eq 0 ]]; then
    LOCAL_DIR="$REPO_ROOT/artifacts/$PRODUCT"
fi
build_artifacts

if [[ "$SHOW_LIST" -eq 1 ]]; then
    printf '产品: %s\n' "$PRODUCT"
    printf '%-4s %-12s %-46s %s\n' "序号" "类型" "远端相对路径" "设备路径"
    for i in "${!REMOTE_FILES[@]}"; do
        printf '%-4d %-12s %-46s %s\n' "$((i + 1))" "${NOTES[$i]}" "${REMOTE_FILES[$i]}" "${DEVICE_PATHS[$i]:--(仅本地)}"
    done
    exit 0
fi

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/camerahub-sync.XXXXXX")"
SSH_CTL="$TMP_DIR/ssh-ctl"
SSH_OPTS=(
    -o ControlMaster=auto
    -o ControlPersist=120
    -o "ControlPath=$SSH_CTL"
    -o ServerAliveInterval=30
)

ADB=()
SERVICE_NEEDS_RESTORE=0
RESTART_SERVICE=0
ORIG_ENABLE=""

cleanup() {
    set +e
    if [[ "${SERVICE_NEEDS_RESTORE:-0}" == "1" ]]; then
        restore_service
    fi
    if [[ -n "${REMOTE_HOST:-}" && -e "$SSH_CTL" ]] && command -v ssh >/dev/null 2>&1; then
        ssh -o "ControlPath=$SSH_CTL" -O exit "$REMOTE_HOST" >/dev/null 2>&1
    fi
    rm -rf "$TMP_DIR"
}
trap cleanup EXIT

restore_service() {
    SERVICE_NEEDS_RESTORE=0
    if [[ "$RESTART_SERVICE" != "1" || ${#ADB[@]} -eq 0 ]]; then
        return 0
    fi
    echo "[恢复] 启动 camera-hub-service ..."
    if [[ -n "$ORIG_ENABLE" && "$ORIG_ENABLE" != "0" ]]; then
        "${ADB[@]}" shell setprop persist.sys.camerahub.enable "$ORIG_ENABLE" >/dev/null 2>&1 || true
    else
        "${ADB[@]}" shell setprop persist.sys.camerahub.enable 1 >/dev/null 2>&1 || true
    fi
    "${ADB[@]}" shell start camera-hub-service >/dev/null 2>&1 || true
    local state=""
    for _ in $(seq 1 40); do
        state="$("${ADB[@]}" shell getprop init.svc.camera-hub-service 2>/dev/null | tr -d '\r' || true)"
        [[ "$state" == "running" ]] && break
        sleep 0.25
    done
    if [[ "$state" == "running" ]]; then
        echo "  camera-hub-service: running"
    else
        echo "  警告: camera-hub-service 当前状态为 '${state:-unknown}'" >&2
    fi
}

do_pull() {
    local remote_hashes="$TMP_DIR/remote.sha256"
    local remote_err="$TMP_DIR/remote.err"

    echo "[1/4] 检查远端产物: $REMOTE_HOST:$REMOTE_ROOT"
    if ! printf '%s\n' "${REMOTE_FILES[@]}" | ssh "${SSH_OPTS[@]}" "$REMOTE_HOST" \
        "cd $(printf '%q' "$REMOTE_ROOT") || exit 1; rc=0; while IFS= read -r p; do if [ -f \"\$p\" ]; then sha256sum \"\$p\" || rc=1; else echo \"MISSING \$p\" >&2; fi; done; exit \$rc" \
        >"$remote_hashes" 2>"$remote_err"; then
        sed 's/^/  /' "$remote_err" >&2 || true
        die "远端文件检查失败（请确认 SSH 登录/密钥和路径 $REMOTE_ROOT）"
    fi

    # 缺失的远端产物只提示并跳过，不中断整个同步
    declare -A missing_map=()
    while IFS= read -r line; do
        [[ "$line" == "MISSING "* ]] || continue
        local rel="${line#MISSING }"
        missing_map["$rel"]=1
        echo "  警告: 远端缺少产物，跳过: $rel" >&2
    done < "$remote_err"
    local missing_count="${#missing_map[@]}"
    if [[ "$missing_count" -gt 0 ]]; then
        local -a f_remote=() f_local=() f_dev=() f_mode=() f_note=()
        for i in "${!REMOTE_FILES[@]}"; do
            [[ -n "${missing_map[${REMOTE_FILES[$i]}]:-}" ]] && continue
            f_remote+=("${REMOTE_FILES[$i]}")
            f_local+=("${LOCAL_PATHS[$i]}")
            f_dev+=("${DEVICE_PATHS[$i]}")
            f_mode+=("${MODES[$i]}")
            f_note+=("${NOTES[$i]}")
        done
        REMOTE_FILES=("${f_remote[@]}")
        LOCAL_PATHS=("${f_local[@]}")
        DEVICE_PATHS=("${f_dev[@]}")
        MODES=("${f_mode[@]}")
        NOTES=("${f_note[@]}")
    fi

    echo "[2/4] 拉取产物到: $LOCAL_DIR"
    mkdir -p "$LOCAL_DIR"
    if [[ ${#REMOTE_FILES[@]} -gt 0 ]]; then
        if ! printf '%s\n' "${REMOTE_FILES[@]}" | ssh "${SSH_OPTS[@]}" "$REMOTE_HOST" \
            "cd $(printf '%q' "$REMOTE_ROOT") && tar -cf - -T -" \
            | tar -xf - -C "$LOCAL_DIR"; then
            die "拉取远端产物失败"
        fi
    else
        echo "  远端无可用产物，跳过拉取"
    fi

    if [[ "$DO_VERIFY" -eq 1 ]]; then
        declare -A expect_hash=()
        while read -r hash path; do
            [[ -n "${hash:-}" && -n "${path:-}" ]] || continue
            expect_hash["$path"]="$hash"
        done < "$remote_hashes"

        local checked=0
        for rel in "${REMOTE_FILES[@]}"; do
            local lf="$LOCAL_DIR/$rel"
            [[ -f "$lf" ]] || die "本地缺少产物: $lf"
            local expected="${expect_hash[$rel]:-}"
            [[ -n "$expected" ]] || die "远端未返回校验值: $rel"
            local actual
            actual="$(sha256sum "$lf" | awk '{print $1}')"
            [[ "$actual" == "$expected" ]] || die "拉取校验失败: $rel"
            checked=$((checked + 1))
        done
        echo "  拉取完成: $checked 个文件，sha256 校验通过$( [[ "$missing_count" -gt 0 ]] && echo "，跳过缺失 $missing_count 个" )"
    else
        echo "  拉取完成（已跳过 sha256 校验）$( [[ "$missing_count" -gt 0 ]] && echo "，跳过缺失 $missing_count 个" )"
    fi
}

find_adb_device() {
    local -a devices=()
    mapfile -t devices < <("$ADB_BIN" devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1}')
    if [[ -n "$SERIAL" ]]; then
        ADB=("$ADB_BIN" -s "$SERIAL")
        if ! "${ADB[@]}" get-state >/dev/null 2>&1; then
            die "adb 设备不可用: $SERIAL"
        fi
    else
        if [[ ${#devices[@]} -eq 0 ]]; then
            die "未找到已连接的 adb 设备"
        elif [[ ${#devices[@]} -gt 1 ]]; then
            die "检测到多个 adb 设备（${devices[*]}），请使用 --serial 指定"
        fi
        SERIAL="${devices[0]}"
        ADB=("$ADB_BIN" -s "$SERIAL")
    fi
    echo "使用 adb 设备: $SERIAL"
}

do_push() {
    echo "[3/4] 准备 adb 设备: $ADB_BIN"
    find_adb_device

    local uid
    uid="$("${ADB[@]}" shell id -u 2>/dev/null | tr -d '\r' || true)"
    if [[ "$uid" != "0" ]]; then
        echo "  尝试 adb root ..."
        "${ADB[@]}" root >/dev/null 2>&1 || true
        "${ADB[@]}" wait-for-device || true
    fi
    "${ADB[@]}" remount >/dev/null 2>&1 || true
    "${ADB[@]}" shell remount >/dev/null 2>&1 || true
    if ! "${ADB[@]}" shell 'test -w /system/bin && test -w /system/lib64 && test -w /system/framework' >/dev/null 2>&1; then
        die "设备 /system 不可写（需要 root + remount）"
    fi

    # 拉取/停止服务，避免覆盖正在运行的 camera-hub-service
    ORIG_ENABLE="$("${ADB[@]}" shell getprop persist.sys.camerahub.enable 2>/dev/null | tr -d '\r' || true)"
    local was_running
    was_running="$("${ADB[@]}" shell getprop init.svc.camera-hub-service 2>/dev/null | tr -d '\r' || true)"
    if [[ "$ORIG_ENABLE" == "0" ]]; then
        RESTART_SERVICE=0
    else
        RESTART_SERVICE=1
    fi

    if [[ "$was_running" == "running" || "$ORIG_ENABLE" == "1" ]]; then
        echo "  停止 camera-hub-service ..."
        "${ADB[@]}" shell setprop persist.sys.camerahub.enable 0 >/dev/null 2>&1 || true
        "${ADB[@]}" shell stop camera-hub-service >/dev/null 2>&1 || true
        SERVICE_NEEDS_RESTORE=1
        local state="$was_running"
        for _ in $(seq 1 30); do
            state="$("${ADB[@]}" shell getprop init.svc.camera-hub-service 2>/dev/null | tr -d '\r' || true)"
            [[ "$state" != "running" ]] && break
            sleep 0.2
        done
        if [[ "$state" == "running" ]]; then
            die "无法停止 camera-hub-service"
        fi
    fi

    local -a push_paths=()
    local -a exec_paths=()
    local -a data_paths=()
    local skipped_local=0

    echo "  推送产物 ..."
    for i in "${!REMOTE_FILES[@]}"; do
        local dev="${DEVICE_PATHS[$i]}"
        [[ -n "$dev" ]] || continue
        local lf="${LOCAL_PATHS[$i]}"
        if [[ ! -f "$lf" ]]; then
            echo "  警告: 本地缺少产物，跳过: ${REMOTE_FILES[$i]}" >&2
            skipped_local=$((skipped_local + 1))
            continue
        fi
        local mode="${MODES[$i]}"
        local dir
        dir="$(dirname "$dev")"
        "${ADB[@]}" shell mkdir -p "$dir" >/dev/null 2>&1 || die "创建设备目录失败: $dir"
        if ! "${ADB[@]}" push "$lf" "$dev" >/dev/null 2>&1; then
            die "adb push 失败: $lf -> $dev"
        fi
        push_paths+=("$dev")
        if [[ "$mode" == "755" ]]; then
            exec_paths+=("$dev")
        else
            data_paths+=("$dev")
        fi
        echo "  push ${dev#/system/}"
    done

    if [[ ${#push_paths[@]} -eq 0 ]]; then
        echo "  无可推送文件，跳过推送"
        restore_service
        return 0
    fi

    if [[ ${#exec_paths[@]} -gt 0 ]]; then
        "${ADB[@]}" shell chmod 755 "${exec_paths[@]}" >/dev/null 2>&1 || die "chmod 755 失败"
    fi
    if [[ ${#data_paths[@]} -gt 0 ]]; then
        "${ADB[@]}" shell chmod 644 "${data_paths[@]}" >/dev/null 2>&1 || die "chmod 644 失败"
    fi
    if ! "${ADB[@]}" shell restorecon -F "${push_paths[@]}" >/dev/null 2>&1; then
        echo "  警告: restorecon 执行失败，请检查 SELinux 上下文" >&2
    fi

    if [[ "$DO_VERIFY" -eq 1 ]]; then
        echo "[4/4] 校验设备端 sha256 ..."
        local -a dev_lines=()
        mapfile -t dev_lines < <("${ADB[@]}" shell sha256sum "${push_paths[@]}" 2>/dev/null | tr -d '\r')
        declare -A dev_hash=()
        for line in "${dev_lines[@]}"; do
            [[ -n "$line" ]] || continue
            local h p
            read -r h p <<< "$line"
            [[ -n "${h:-}" && -n "${p:-}" ]] && dev_hash["$p"]="$h"
        done

        local pushed=0
        for i in "${!REMOTE_FILES[@]}"; do
            local dev="${DEVICE_PATHS[$i]}"
            [[ -n "$dev" ]] || continue
            local lf="${LOCAL_PATHS[$i]}"
            [[ -f "$lf" ]] || continue
            local lh="${dev_hash[${dev}]:-}"
            local expected
            expected="$(sha256sum "$lf" | awk '{print $1}')"
            if [[ -z "$lh" || "$lh" != "$expected" ]]; then
                die "设备端校验失败: $dev"
            fi
            pushed=$((pushed + 1))
        done
        echo "  推送完成: $pushed 个文件，sha256 校验通过$( [[ "$skipped_local" -gt 0 ]] && echo "，跳过缺失 $skipped_local 个" )"
    else
        echo "  推送完成（已跳过 sha256 校验）$( [[ "$skipped_local" -gt 0 ]] && echo "，跳过缺失 $skipped_local 个" )"
    fi

    restore_service

    if [[ "$DO_REBOOT" -eq 1 ]]; then
        echo "重启设备 ..."
        "${ADB[@]}" reboot || true
    fi
}

if [[ "$DO_PULL" -eq 1 ]]; then
    do_pull
fi
if [[ "$DO_PUSH" -eq 1 ]]; then
    do_push
fi

echo "完成。"
