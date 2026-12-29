#!/usr/bin/env python3
"""
sideload_push.py: 通过 ADB (run-as) 将本地 .hap / .hsp / .app 批量安全推送到
Droidmony / Droidmony-NEXT 容器专属导入目录 files/sideload-drop/<deviceId>/，
并在推送后进行远端 SHA-256 完整性校验。

仅使用 Python 3 标准库，支持 Windows / macOS / Linux 与含中文/空格路径。
"""
import argparse
import base64
import hashlib
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

VALID_EXTS = (".hap", ".hsp", ".app")
PKG_PREFIXES = ("moe.n4tsu.ash", "com.harmory.kun")
PKG_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$")
DEVICE_ID_RE = re.compile(r"^[a-z0-9][a-z0-9-]{0,30}$")
SAFE_NAME_RE = re.compile(r"^[A-Za-z0-9._-]{1,120}$")
EXCLUDED_FILES_ENTRIES = {"devices", "sideload-drop", "lan-drop", "profileInstalled", "camera.look"}
# 严格为 3 字节倍数（192 KiB），确保分块流式 Base64 编码无中间填充字符且内存占用恒定
CHUNK_SIZE = 192 * 1024


def die(msg: str, code: int = 1) -> None:
    print(f"错误: {msg}", file=sys.stderr)
    sys.exit(code)


def find_adb(explicit: str | None) -> str:
    """按严格顺序查找 adb：--adb > 环境变量 ADB > ANDROID_HOME/platform-tools/adb(.exe) > PATH。"""
    if explicit:
        p = Path(explicit)
        if p.is_file():
            return str(p)
        resolved = shutil.which(explicit)
        if resolved:
            return resolved
        die(f"指定的 --adb 路径不存在或不可执行: {explicit}")

    env_adb = os.environ.get("ADB", "").strip()
    if env_adb:
        p = Path(env_adb)
        if p.is_file():
            return str(p)
        resolved = shutil.which(env_adb)
        if resolved:
            return resolved
        die(f"环境变量 ADB 指向的文件不存在: {env_adb}")

    android_home = os.environ.get("ANDROID_HOME", "").strip()
    if android_home:
        exe = "adb.exe" if os.name == "nt" else "adb"
        cand = Path(android_home) / "platform-tools" / exe
        if cand.is_file():
            return str(cand)

    in_path = shutil.which("adb")
    if in_path:
        return in_path

    die(
        "未找到 adb 可执行文件。请通过 --adb PATH 指定，或设置环境变量 ADB / ANDROID_HOME，或将 adb 加入 PATH。"
    )
    raise AssertionError("unreachable")


def run_adb(adb: str, serial: str | None, args: list[str], check: bool = True) -> subprocess.CompletedProcess[bytes]:
    cmd = [adb]
    if serial:
        cmd += ["-s", serial]
    cmd += args
    res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if check and res.returncode != 0:
        err = res.stderr.decode("utf-8", errors="replace").strip()
        out = res.stdout.decode("utf-8", errors="replace").strip()
        detail = err or out or f"exit code {res.returncode}"
        die(f"adb 命令失败 ({' '.join(args)}): {detail}")
    return res


def select_serial(adb: str, explicit: str | None) -> str:
    res = run_adb(adb, None, ["devices"])
    lines = res.stdout.decode("utf-8", errors="replace").splitlines()
    devices: list[str] = []
    for line in lines[1:]:
        parts = line.strip().split()
        if len(parts) >= 2 and parts[1] == "device":
            devices.append(parts[0])
    if explicit:
        if devices and explicit not in devices:
            die(f"指定设备 {explicit} 未处于在线 device 状态；当前在线设备: {', '.join(devices)}")
        return explicit
    if not devices:
        die("未检测到已连接且已授权调试的 Android 设备（请检查 adb devices）。")
    if len(devices) > 1:
        die(
            "检测到多台在线设备，请使用 --serial 指定目标设备:\n  "
            + "\n  ".join(devices)
        )
    return devices[0]


def select_package(adb: str, serial: str, explicit: str) -> str:
    if explicit != "auto":
        if not PKG_RE.match(explicit):
            die(f"非法包名（仅允许标准 Android 包名字符）: {explicit}")
        return explicit

    res = run_adb(adb, serial, ["shell", "pm", "list", "packages"])
    cands: list[str] = []
    for raw in res.stdout.decode("utf-8", errors="replace").splitlines():
        line = raw.strip()
        if not line.startswith("package:"):
            continue
        pkg = line[len("package:"):].strip()
        if any(pkg == p or pkg.startswith(p + ".") for p in PKG_PREFIXES):
            cands.append(pkg)
    cands = sorted(set(cands))
    if not cands:
        die(
            "设备上未找到已安装的 Droidmony / Droidmony-NEXT 应用（匹配 moe.n4tsu.ash* 或 com.harmory.kun*）。"
            "请使用 --package 显式指定。"
        )
    if len(cands) > 1:
        die(
            "检测到多个候选应用，为避免推送到错误包，请使用 --package 显式指定其一:\n  "
            + "\n  ".join(cands)
        )
    return cands[0]


def ensure_run_as(adb: str, serial: str, pkg: str) -> None:
    res = run_adb(adb, serial, ["shell", f"run-as {pkg} id"], check=False)
    if res.returncode != 0:
        err = (res.stderr + res.stdout).decode("utf-8", errors="replace").strip()
        die(
            f"无法通过 run-as 访问 {pkg} 的私有存储（{err or 'run-as 失败'}）。\n"
            "注意：run-as 仅支持 debuggable 调试包（如 *.mtk）；若为正式 Release 包，请改用应用内“选择安装包文件”或“从电脑浏览器导入”。"
        )


def select_device_id(adb: str, serial: str, pkg: str, explicit: str) -> str:
    if explicit != "auto":
        if not DEVICE_ID_RE.match(explicit):
            die(f"非法容器 ID（仅允许小写字母/数字/连字符，1-31 位，与 Fleet.valid 一致）: {explicit}")
        return explicit

    # 优先通过 files/devices/<id>.conf 发现容器，同时核验 files/<id> 目录存在
    cands: set[str] = set()
    res_conf = run_adb(adb, serial, ["shell", f"run-as {pkg} ls -1 files/devices 2>/dev/null"], check=False)
    if res_conf.returncode == 0:
        for raw in res_conf.stdout.decode("utf-8", errors="replace").splitlines():
            name = raw.strip()
            if name.endswith(".conf"):
                cid = name[:-5]
                if DEVICE_ID_RE.match(cid):
                    cands.add(cid)

    if not cands:
        res_files = run_adb(adb, serial, ["shell", f"run-as {pkg} ls -1 files 2>/dev/null"], check=False)
        if res_files.returncode == 0:
            for raw in res_files.stdout.decode("utf-8", errors="replace").splitlines():
                cid = raw.strip()
                if not cid or cid in EXCLUDED_FILES_ENTRIES or cid.startswith(("part.", "gone.")):
                    continue
                if not DEVICE_ID_RE.match(cid):
                    continue
                chk = run_adb(adb, serial, ["shell", f"run-as {pkg} test -d files/{cid}/root"], check=False)
                if chk.returncode == 0:
                    cands.add(cid)

    ordered = sorted(cands)
    if not ordered:
        die(
            f"在 {pkg} 中未发现已创建的容器（files/devices/*.conf 为空）。"
            "请先在应用中创建容器，或使用 --device <id> 手动指定目标容器 ID。"
        )
    if len(ordered) > 1:
        die(
            "检测到多个容器，请使用 --device 显式指定目标容器 ID:\n  "
            + "\n  ".join(ordered)
        )
    return ordered[0]


def collect_inputs(raw_paths: list[str]) -> list[Path]:
    files: list[Path] = []
    seen: set[Path] = set()
    for raw in raw_paths:
        p = Path(raw)
        if not p.exists():
            die(f"输入路径不存在: {raw}")
        if p.is_file():
            if not p.name.lower().endswith(VALID_EXTS):
                die(f"不支持的文件扩展名（仅支持 .hap / .hsp / .app）: {p.name}")
            rp = p.resolve()
            if rp not in seen:
                seen.add(rp)
                files.append(p)
        elif p.is_dir():
            # 按要求只扫描当前层文件，不递归子目录
            matched = sorted(
                (child for child in p.iterdir() if child.is_file() and child.name.lower().endswith(VALID_EXTS)),
                key=lambda x: x.name.lower(),
            )
            for m in matched:
                rp = m.resolve()
                if rp not in seen:
                    seen.add(rp)
                    files.append(m)
        else:
            die(f"无效路径类型: {raw}")

    if not files:
        die("未找到任何可推送的 .hap / .hsp / .app 文件。")
    return files


def make_safe_name(src: Path, used: set[str]) -> str:
    ext = src.suffix.lower()
    if ext not in VALID_EXTS:
        die(f"非法扩展名: {src.name}")
    stem = src.stem
    cleaned = re.sub(r"[^A-Za-z0-9._-]+", "_", stem).strip("._-")
    if not cleaned:
        cleaned = "pkg_" + hashlib.sha256(src.name.encode("utf-8")).hexdigest()[:8]
    max_stem = 110 - len(ext)
    cleaned = cleaned[:max_stem].rstrip("._-") or "pkg"
    candidate = f"{cleaned}{ext}"
    if candidate in used or ".." in candidate:
        tag = hashlib.sha256(str(src.resolve()).encode("utf-8")).hexdigest()[:6]
        candidate = f"{cleaned[: max_stem - 7]}_{tag}{ext}"
    idx = 2
    while candidate in used:
        suffix = f"_{idx}"
        candidate = f"{cleaned[: max_stem - len(suffix)]}{suffix}{ext}"
        idx += 1
    if not SAFE_NAME_RE.match(candidate) or ".." in candidate:
        die(f"生成的安全文件名未通过白名单校验: {candidate}")
    used.add(candidate)
    return candidate


def push_one(adb: str, serial: str, pkg: str, device_id: str, src: Path, safe_name: str) -> tuple[int, str]:
    target_dir = f"files/sideload-drop/{device_id}"
    part_path = f"{target_dir}/{safe_name}.part"
    final_path = f"{target_dir}/{safe_name}"

    # 再次核验全部拼接进远端 shell 的路径仅包含安全字符
    for token in (pkg, device_id, safe_name):
        if not re.fullmatch(r"[A-Za-z0-9._-]+", token) or ".." in token:
            die(f"路径安全校验失败: {token}")

    # 通过纯 ASCII 流式 Base64 管道传入并在远端 base64 -d 解码落盘，
    # 彻底规避 Windows adb.exe 文本模式对 0x1a (EOF) / CRLF / PTY 控制字符破坏原始二进制流的问题。
    remote_cmd = (
        f"run-as {pkg} sh -c "
        f"'mkdir -p {target_dir} && (base64 -d 2>/dev/null || toybox base64 -d) > {part_path} "
        f"&& chmod 600 {part_path} && mv -f {part_path} {final_path}'"
    )
    cmd = [adb, "-s", serial, "shell", remote_cmd]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    assert proc.stdin is not None

    hasher = hashlib.sha256()
    total = 0
    try:
        with src.open("rb") as f:
            while True:
                chunk = f.read(CHUNK_SIZE)
                if not chunk:
                    break
                hasher.update(chunk)
                proc.stdin.write(base64.b64encode(chunk) + b"\n")
                total += len(chunk)
        proc.stdin.flush()
        proc.stdin.close()
    except Exception as exc:
        try:
            proc.kill()
        except Exception:
            pass
        run_adb(adb, serial, ["shell", f"run-as {pkg} rm -f {part_path}"], check=False)
        die(f"流式推送 {src.name} 时写入失败: {exc}")

    out, err = proc.communicate()
    if proc.returncode != 0:
        run_adb(adb, serial, ["shell", f"run-as {pkg} rm -f {part_path}"], check=False)
        msg = (err + out).decode("utf-8", errors="replace").strip()
        die(f"推送 {src.name} 失败 (exit {proc.returncode}): {msg}")

    local_sha = hasher.hexdigest().lower()

    # 远端 SHA-256 完整性校验
    chk = run_adb(
        adb,
        serial,
        ["shell", f"run-as {pkg} sh -c 'sha256sum {final_path} 2>/dev/null || toybox sha256sum {final_path}'"],
        check=False,
    )
    if chk.returncode != 0:
        run_adb(adb, serial, ["shell", f"run-as {pkg} rm -f {final_path}"], check=False)
        msg = (chk.stderr + chk.stdout).decode("utf-8", errors="replace").strip()
        die(f"远端计算 SHA-256 失败，已删除远端文件 {final_path}: {msg}")

    chk_text = chk.stdout.decode("utf-8", errors="replace").strip()
    remote_sha = chk_text.split()[0].lower() if chk_text.split() else ""
    if not re.fullmatch(r"[0-9a-f]{64}", remote_sha) or remote_sha != local_sha:
        run_adb(adb, serial, ["shell", f"run-as {pkg} rm -f {final_path}"], check=False)
        die(
            f"SHA-256 校验不一致，已删除远端损坏文件 {final_path}！\n"
            f"  本地: {local_sha}\n  远端: {remote_sha or chk_text}"
        )

    return total, local_sha


def fmt_size(n: int) -> str:
    if n >= 1 << 20:
        return f"{n / (1 << 20):.2f} MB"
    if n >= 1 << 10:
        return f"{n / (1 << 10):.1f} KB"
    return f"{n} B"


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(
        description="通过 ADB (run-as) 批量推送 .hap/.hsp/.app 至 Droidmony 容器私有导入目录并做 SHA-256 校验。"
    )
    parser.add_argument("--package", default="auto", help="目标 Android 包名（默认 auto 自动发现）")
    parser.add_argument("--device", default="auto", help="目标容器 ID，如 d1（默认 auto 自动发现）")
    parser.add_argument("--serial", default=None, help="ADB 设备序列号（连接多台设备时必填）")
    parser.add_argument("--adb", default=None, help="显式指定 adb 可执行文件路径")
    parser.add_argument("paths", nargs="+", help="一个或多个 .hap/.hsp/.app 文件或包含它们的目录（不递归）")
    args = parser.parse_args(argv)

    files = collect_inputs(args.paths)
    adb = find_adb(args.adb)
    serial = select_serial(adb, args.serial)
    pkg = select_package(adb, serial, args.package)
    ensure_run_as(adb, serial, pkg)
    device_id = select_device_id(adb, serial, pkg, args.device)

    print(f"目标设备: {serial} | 应用包名: {pkg} | 容器 ID: {device_id}")
    print(f"待推送文件 ({len(files)} 个) -> files/sideload-drop/{device_id}/")

    used_names: set[str] = set()
    pushed: list[tuple[str, str, int, str]] = []
    for src in files:
        safe = make_safe_name(src, used_names)
        size, sha = push_one(adb, serial, pkg, device_id, src, safe)
        pushed.append((src.name, safe, size, sha))
        print(f"  [OK] {src.name} -> {safe} ({fmt_size(size)}, sha256={sha[:16]}...)")

    print(
        f"\n推送完成！共 {len(pushed)} 个文件已通过 SHA-256 校验，位于容器 {device_id} 的导入目录。\n"
        "请在手机上打开 Droidmony-NEXT → 进入该容器 → 应用 → 右下角菜单 → 选择“从导入目录安装”并勾选安装。"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
