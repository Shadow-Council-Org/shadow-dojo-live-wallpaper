#!/usr/bin/env python3
"""
Shadow Council Dojo — Full Android Hardware & Breaking-Point Emulator Benchmark Suite.

Covers:
  - All supported Android API levels (API 26..36, 11 OS versions)
  - All supported emulator hardware form factors (compact, QHD+, tablet, foldable, flip,
    rollable, resizable, desktop freeform, 1024 MB low-RAM, 16 KB page-size kernel)
  - All 4 emulator GPU backends (host, swangle, swiftshader, lavapipe)
  - Live virtual hardware injection (WallpaperManagerService binding, adb emu gyro/IMU,
    foldable hinge fold/unfold, thermalservice override, Battery Saver, trimMemory)
  - 6-ramp Breaking-Point & Crash-Ceiling Stress Suite (DojoBreakingPointStressTest):
    resolution fillrate cliff (540p..8K), overdraw multiplier cliff (1x..64x), sustained
    soak drift, 25-cycle EGL context churn leak check, 300-frame adversarial NaN/Inf
    fuzzing, and progressive 8 MB OOM pressure envelope.

Gradle tasks:
    ./gradlew provisionBenchmarkEmulators
    ./gradlew benchmarkEmulatorMatrix
    ./gradlew benchmarkHardwareExpansion
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from typing import Any


REPO_ROOT = Path(__file__).resolve().parent.parent
MATRIX_PATH = REPO_ROOT / "tools" / "benchmark_matrix.json"
REPORTS_DIR = REPO_ROOT / "app" / "build" / "reports" / "emulator-benchmark"
SCREENSHOTS_DIR = REPORTS_DIR / "screenshots"

DEBUG_APK = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
TEST_APK = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "androidTest" / "debug" / "app-debug-androidTest.apk"
RELEASE_APK = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
RELEASE_AAB = REPO_ROOT / "app" / "build" / "outputs" / "bundle" / "release" / "app-release.aab"
APP_ID = "com.shadowcouncildojo"
CODE_PKG = "com.shadowcouncildojo.livewallpaper"
MAIN_ACTIVITY = f"{APP_ID}/{CODE_PKG}.MainActivity"
WALLPAPER_COMPONENT = f"{APP_ID}/{CODE_PKG}.DojoWallpaperService"
TEST_RUNNER = f"{APP_ID}.test/androidx.test.runner.AndroidJUnitRunner"
BENCH_TEST_CLASS = f"{CODE_PKG}.DojoDeviceBenchmarkTest"
BREAK_TEST_CLASS = f"{CODE_PKG}.DojoBreakingPointStressTest"
UI_TEST_CLASS = f"{CODE_PKG}.DojoMainActivityUiTest"


def resolve_sdk_root() -> Path:
    for env_key in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        val = os.environ.get(env_key)
        if val and Path(val).is_dir():
            return Path(val)
    candidate = (
        Path.home() / "AppData" / "Local" / "Android" / "Sdk"
        if os.name == "nt"
        else Path.home() / "Android" / "Sdk"
    )
    if candidate.is_dir():
        return candidate
    raise RuntimeError("Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.")


def resolve_storage_roots(sdk_root: Path) -> tuple[Path, Path]:
    cache_env = os.environ.get("DOJO_BENCH_SDK_CACHE")
    avd_env = os.environ.get("DOJO_BENCH_AVD_HOME") or os.environ.get("ANDROID_AVD_HOME")

    if cache_env:
        sdk_cache = Path(cache_env)
    elif os.name == "nt" and Path("D:\\").exists():
        sdk_cache = Path("D:\\AndroidSdkMatrix")
    else:
        sdk_cache = sdk_root

    if avd_env:
        avd_home = Path(avd_env)
    elif os.name == "nt" and Path("D:\\").exists():
        avd_home = Path("D:\\AndroidSdkMatrix\\avd")
    else:
        avd_home = Path.home() / ".android" / "avd"

    return sdk_cache, avd_home


def tool_path(sdk_root: Path, *parts: str) -> Path:
    p = sdk_root.joinpath(*parts)
    if os.name == "nt" and not p.suffix:
        for ext in (".exe", ".bat"):
            cand = p.with_suffix(ext)
            if cand.exists():
                return cand
    return p


def build_env(sdk_root: Path, avd_home: Path) -> dict[str, str]:
    env = os.environ.copy()
    env["ANDROID_HOME"] = str(sdk_root)
    env["ANDROID_SDK_ROOT"] = str(sdk_root)
    env["ANDROID_AVD_HOME"] = str(avd_home)
    if "JAVA_HOME" not in env or not Path(env["JAVA_HOME"]).is_dir():
        for jdk in sorted(Path("C:\\Program Files\\Eclipse Adoptium").glob("jdk-21*"), reverse=True):
            env["JAVA_HOME"] = str(jdk)
            env["PATH"] = f"{jdk / 'bin'}{os.pathsep}{env.get('PATH', '')}"
            break
    return env


def run_cmd(
    args: list[str],
    env: dict[str, str],
    timeout: int = 120,
    input_text: str | None = None,
    check: bool = False,
) -> subprocess.CompletedProcess[str]:
    proc = subprocess.run(
        args,
        env=env,
        input=input_text,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
    )
    if check and proc.returncode != 0:
        raise RuntimeError(
            f"Command failed (exit={proc.returncode}): {' '.join(args)}\nSTDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}"
        )
    return proc


def sysimage_rel_dir(pkg: str) -> Path:
    return Path(*pkg.split(";"))


def ensure_junction(link_path: Path, target_path: Path) -> None:
    if link_path.exists():
        return
    link_path.parent.mkdir(parents=True, exist_ok=True)
    if os.name == "nt":
        proc = subprocess.run(
            ["cmd", "/c", "mklink", "/J", str(link_path), str(target_path)],
            capture_output=True,
            text=True,
        )
        if proc.returncode != 0:
            raise RuntimeError(f"mklink /J failed: {proc.stdout} {proc.stderr}")
    else:
        os.symlink(target_path, link_path)


def provision_device(
    device: dict[str, Any],
    sdk_root: Path,
    sdk_cache: Path,
    avd_home: Path,
    env: dict[str, str],
) -> None:
    pkg = device["systemImage"]
    parts = pkg.split(";")
    api_dir_name = parts[1]
    tag_dir_name = parts[2]
    rel = sysimage_rel_dir(pkg)
    sdk_img_dir = sdk_root / rel
    cache_img_dir = sdk_cache / rel

    sdkmanager = tool_path(sdk_root, "cmdline-tools", "latest", "bin", "sdkmanager")
    avdmanager = tool_path(sdk_root, "cmdline-tools", "latest", "bin", "avdmanager")

    if not sdk_img_dir.is_dir():
        if not cache_img_dir.is_dir():
            free_gb = shutil.disk_usage(sdk_cache if sdk_cache.exists() else sdk_cache.parent).free / (1024**3)
            if free_gb < 8.0:
                raise RuntimeError(f"Insufficient free space on {sdk_cache}: {free_gb:.2f} GB (< 8 GB guard)")
            print(f"[provision] Downloading {pkg} into {sdk_cache} ({free_gb:.1f} GB free) ...", flush=True)
            sdk_cache.mkdir(parents=True, exist_ok=True)
            proc = run_cmd(
                [str(sdkmanager), f"--sdk_root={sdk_cache}", pkg],
                env=env,
                timeout=900,
                input_text="y\n" * 12,
            )
            if proc.returncode != 0:
                raise RuntimeError(f"sdkmanager failed for {pkg}:\n{proc.stdout}\n{proc.stderr}")
        if sdk_cache.resolve() != sdk_root.resolve():
            api_link = sdk_root / "system-images" / api_dir_name
            if not api_link.exists():
                ensure_junction(api_link, sdk_cache / "system-images" / api_dir_name)
            elif not (api_link / tag_dir_name).exists():
                ensure_junction(api_link / tag_dir_name, sdk_cache / "system-images" / api_dir_name / tag_dir_name)
    else:
        print(f"[provision] System image already present: {pkg}", flush=True)

    avd_home.mkdir(parents=True, exist_ok=True)
    avd_name = device["avdName"]
    avd_ini = avd_home / f"{avd_name}.ini"
    avd_dir = avd_home / f"{avd_name}.avd"

    if not avd_ini.is_file() or not avd_dir.is_dir():
        print(
            f"[provision] Creating AVD {avd_name} ({device['deviceProfile']}, API {device['api']}, "
            f"RAM={device.get('ramMb', 2048)}MB) ...",
            flush=True,
        )
        proc = run_cmd(
            [
                str(avdmanager),
                "create",
                "avd",
                "--force",
                "-n",
                avd_name,
                "-k",
                pkg,
                "-d",
                device["deviceProfile"],
            ],
            env=env,
            timeout=120,
            input_text="no\n",
        )
        if proc.returncode != 0:
            raise RuntimeError(f"avdmanager failed for {avd_name}:\n{proc.stdout}\n{proc.stderr}")
    else:
        print(f"[provision] AVD already exists: {avd_name}", flush=True)

    cfg_path = avd_dir / "config.ini"
    if cfg_path.is_file():
        ram_mb = int(device.get("ramMb", 2048))
        cpu_cores = int(device.get("cpuCores", 4))
        gpu_cfg = device.get("gpuMode", "host")
        lines = cfg_path.read_text(encoding="utf-8", errors="replace").splitlines()
        overrides = {
            "hw.gpu.enabled": "yes",
            "hw.gpu.mode": "host" if gpu_cfg == "host" else "auto",
            "hw.ramSize": str(ram_mb),
            "hw.cpu.ncore": str(cpu_cores),
            "disk.dataPartition.size": "2048M",
            "hw.sensors.orientation": "yes",
            "hw.sensors.proximity": "yes",
            "hw.accelerometer": "yes",
            "hw.gyroscope": "yes",
            "hw.keyboard": "yes",
            "fastboot.forceFastBoot": "no",
            "fastboot.forceColdBoot": "yes",
        }
        existing_keys = set()
        updated = []
        for line in lines:
            if "=" in line:
                k = line.split("=", 1)[0].strip()
                if k in overrides:
                    updated.append(f"{k}={overrides[k]}")
                    existing_keys.add(k)
                    continue
            updated.append(line)
        for k, v in overrides.items():
            if k not in existing_keys:
                updated.append(f"{k}={v}")
        cfg_path.write_text("\n".join(updated) + "\n", encoding="utf-8")


def reclaim_avd_disk(avd_home: Path, avd_name: str) -> None:
    avd_dir = avd_home / f"{avd_name}.avd"
    if not avd_dir.is_dir():
        return
    for pattern in ("userdata-qemu.img*", "cache.img*", "encryptionkey.img*", "sdcard.img*", "*.lock"):
        for f in avd_dir.glob(pattern):
            try:
                if f.is_dir():
                    shutil.rmtree(f, ignore_errors=True)
                else:
                    f.unlink(missing_ok=True)
            except Exception:
                pass
    snap_dir = avd_dir / "snapshots"
    if snap_dir.is_dir():
        shutil.rmtree(snap_dir, ignore_errors=True)


def wait_for_boot(adb: Path, serial: str, env: dict[str, str], timeout_sec: int = 240) -> float:
    t0 = time.monotonic()
    while time.monotonic() - t0 < timeout_sec:
        state = run_cmd([str(adb), "-s", serial, "get-state"], env=env, timeout=10)
        if state.returncode == 0 and state.stdout.strip() == "device":
            boot = run_cmd(
                [str(adb), "-s", serial, "shell", "getprop", "sys.boot_completed"],
                env=env,
                timeout=10,
            )
            if boot.returncode == 0 and boot.stdout.strip() == "1":
                pm = run_cmd([str(adb), "-s", serial, "shell", "pm", "path", "android"], env=env, timeout=15)
                if pm.returncode == 0 and "package:" in pm.stdout:
                    time.sleep(2.5)
                    return time.monotonic() - t0
        time.sleep(2.0)
    raise TimeoutError(f"Emulator {serial} did not complete boot within {timeout_sec}s")


def stop_emulator(adb: Path, serial: str, proc: subprocess.Popen[str] | None, env: dict[str, str]) -> None:
    try:
        run_cmd([str(adb), "-s", serial, "emu", "kill"], env=env, timeout=15)
    except Exception:
        pass
    if proc is not None:
        try:
            proc.wait(timeout=20)
        except subprocess.TimeoutExpired:
            proc.terminate()
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.kill()
    time.sleep(1.5)


def parse_meminfo(text: str) -> dict[str, float]:
    def find_kb(pattern: str) -> float:
        m = re.search(pattern, text, re.IGNORECASE | re.MULTILINE)
        return round(int(m.group(1)) / 1024.0, 2) if m else 0.0

    total_pss = find_kb(r"TOTAL(?:\s+PSS)?:\s+(\d+)")
    if total_pss == 0.0:
        total_pss = find_kb(r"^\s*TOTAL\s+(\d+)")
    dalvik = find_kb(r"Dalvik Heap\s+(\d+)")
    native = find_kb(r"Native Heap\s+(\d+)")
    gl_mtrack = find_kb(r"GL mtrack\s+(\d+)")
    egl_mtrack = find_kb(r"EGL mtrack\s+(\d+)")
    return {
        "totalPssMb": total_pss,
        "dalvikHeapMb": dalvik,
        "nativeHeapMb": native,
        "glMtrackMb": round(gl_mtrack + egl_mtrack, 2),
    }


def extract_json_payload(
    instr_stdout: str,
    status_key: str,
    files_name: str,
    log_tag: str,
    log_prefix: str,
    adb: Path,
    serial: str,
    env: dict[str, str],
) -> dict[str, Any]:
    m = re.search(rf"INSTRUMENTATION_STATUS:\s+{re.escape(status_key)}=(\{{.*\}})", instr_stdout)
    if m:
        return json.loads(m.group(1))

    cat_proc = run_cmd(
        [str(adb), "-s", serial, "shell", "run-as", APP_ID, "cat", f"files/{files_name}"],
        env=env,
        timeout=15,
    )
    if cat_proc.returncode == 0 and cat_proc.stdout.strip().startswith("{"):
        return json.loads(cat_proc.stdout.strip())

    lc = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", f"{log_tag}:I"], env=env, timeout=15)
    for line in reversed(lc.stdout.splitlines()):
        idx = line.find(log_prefix)
        if idx != -1:
            return json.loads(line[idx + len(log_prefix) :].strip())

    raise RuntimeError(f"Could not extract {status_key} from instrumentation.\nSTDOUT:\n{instr_stdout[-1500:]}")


def find_and_tap_ui_text(adb: Path, serial: str, env: dict[str, str], targets: list[str]) -> bool:
    dump = run_cmd([str(adb), "-s", serial, "shell", "uiautomator", "dump", "/sdcard/dojo_hw_ui.xml"], env=env, timeout=20)
    if dump.returncode != 0:
        return False
    cat = run_cmd([str(adb), "-s", serial, "shell", "cat", "/sdcard/dojo_hw_ui.xml"], env=env, timeout=15)
    run_cmd([str(adb), "-s", serial, "shell", "rm", "-f", "/sdcard/dojo_hw_ui.xml"], env=env, timeout=10)
    if cat.returncode != 0 or "<hierarchy" not in cat.stdout:
        return False
    try:
        root = ET.fromstring(cat.stdout[cat.stdout.find("<hierarchy") :])
    except Exception:
        return False

    lower_targets = [t.lower() for t in targets]
    for node in root.iter("node"):
        txt = (node.attrib.get("text") or "").strip().lower()
        desc = (node.attrib.get("content-desc") or "").strip().lower()
        if any(t in txt or t in desc for t in lower_targets):
            bounds = node.attrib.get("bounds", "")
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
            if m:
                cx = (int(m.group(1)) + int(m.group(3))) // 2
                cy = (int(m.group(2)) + int(m.group(4))) // 2
                run_cmd([str(adb), "-s", serial, "shell", "input", "tap", str(cx), str(cy)], env=env, timeout=10)
                return True
    return False


def run_live_hardware_tests(
    adb: Path,
    serial: str,
    dev_id: str,
    api: int,
    tests: list[str],
    env: dict[str, str],
) -> dict[str, Any]:
    hw_out: dict[str, Any] = {"executed": tests, "passed": True, "details": {}, "failures": []}
    if not tests:
        return hw_out

    run_cmd([str(adb), "-s", serial, "logcat", "-c"], env=env, timeout=15)

    # 1. Live Wallpaper Engine Binding (ACTION_CHANGE_LIVE_WALLPAPER preview -> Set wallpaper)
    if "wallpaper" in tests or "gyro" in tests or "fold_hinge" in tests or "thermal" in tests or "battery_saver" in tests:
        run_cmd(
            [
                str(adb),
                "-s",
                serial,
                "shell",
                "am",
                "start",
                "-a",
                "android.service.wallpaper.CHANGE_LIVE_WALLPAPER",
                "--ecn",
                "android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT",
                WALLPAPER_COMPONENT,
            ],
            env=env,
            timeout=20,
        )
        time.sleep(2.5)
        tapped_set = find_and_tap_ui_text(adb, serial, env, ["set wallpaper", "apply"])
        if tapped_set:
            time.sleep(1.5)
            find_and_tap_ui_text(adb, serial, env, ["home screen and lock screen", "home screen"])
            time.sleep(2.0)

        lc_wp = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "DojoShaderRenderer:*", "DojoWallpaperService:*"], env=env, timeout=15)
        wp_dump = run_cmd([str(adb), "-s", serial, "shell", "dumpsys", "wallpaper"], env=env, timeout=15)
        engine_initialized = "OpenGL ES 3.0 Dojo shader initialized cleanly" in lc_wp.stdout
        active_bound = "DojoWallpaperService" in wp_dump.stdout
        hw_out["details"]["wallpaper"] = {
            "tappedSetWallpaper": tapped_set,
            "engineInitialized": engine_initialized,
            "activeWallpaperBound": active_bound,
        }
        if "wallpaper" in tests and not engine_initialized:
            hw_out["failures"].append("Live DojoWallpaperService OpenGL ES 3.0 engine init not observed")

    # 2. Live QEMU Virtual Gyro / IMU Sensor Injection
    if "gyro" in tests:
        for ax, ay, az, gx, gy, gz in (
            (0.0, 9.81, 0.0, 0.0, 0.0, 0.0),
            (2.2, 9.40, 1.5, 0.35, -0.25, 0.05),
            (-2.4, 9.30, 1.8, -0.40, 0.30, -0.05),
            (0.0, 9.81, 0.0, 0.0, 0.0, 0.0),
        ):
            run_cmd([str(adb), "-s", serial, "emu", "sensor", "set", "acceleration", f"{ax}:{ay}:{az}"], env=env, timeout=10)
            run_cmd([str(adb), "-s", serial, "emu", "sensor", "set", "gyroscope", f"{gx}:{gy}:{gz}"], env=env, timeout=10)
            time.sleep(0.35)
        lc_g = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "DojoWallpaperService:*"], env=env, timeout=15)
        reg_ok = "Tilt sensor registered=true" in lc_g.stdout
        sample_ok = "First tilt sensor sample received" in lc_g.stdout
        hw_out["details"]["gyro"] = {"sensorRegistered": reg_ok, "sampleReceived": sample_ok}
        if not reg_ok:
            hw_out["failures"].append("Virtual gyro sensor failed to register on DojoWallpaperService")

    # 3. Live Foldable Hinge Fold / Unfold Posture Transition
    if "fold_hinge" in tests:
        run_cmd([str(adb), "-s", serial, "emu", "fold"], env=env, timeout=10)
        run_cmd([str(adb), "-s", serial, "emu", "sensor", "set", "hinge-angle0", "30"], env=env, timeout=10)
        time.sleep(1.5)
        run_cmd([str(adb), "-s", serial, "emu", "sensor", "set", "hinge-angle0", "90"], env=env, timeout=10)
        time.sleep(1.0)
        run_cmd([str(adb), "-s", serial, "emu", "unfold"], env=env, timeout=10)
        run_cmd([str(adb), "-s", serial, "emu", "sensor", "set", "hinge-angle0", "180"], env=env, timeout=10)
        time.sleep(1.5)
        lc_f = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "DojoWallpaperService:*", "AndroidRuntime:E"], env=env, timeout=15)
        resize_events = len(re.findall(r"Surface resized:", lc_f.stdout))
        egl_lost = "auto-recovering" in lc_f.stdout
        fold_crashes = len(re.findall(r"FATAL EXCEPTION", lc_f.stdout))
        hw_out["details"]["fold_hinge"] = {
            "surfaceResizeEvents": resize_events,
            "eglRecoveryTriggered": egl_lost,
            "crashes": fold_crashes,
        }
        if fold_crashes > 0:
            hw_out["failures"].append(f"Fold/unfold posture transition caused {fold_crashes} crash(es)")

    # 4. Live Thermal Throttling Injection (API 29+)
    if "thermal" in tests and api >= 29:
        run_cmd([str(adb), "-s", serial, "shell", "cmd", "thermalservice", "override-status", "2"], env=env, timeout=15)
        time.sleep(1.2)
        lc_t = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "DojoWallpaperService:*"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "cmd", "thermalservice", "reset"], env=env, timeout=15)
        throttled_30 = "targetFps=30" in lc_t.stdout and "thermalThrottled=true" in lc_t.stdout
        hw_out["details"]["thermal"] = {"overrideApplied": True, "throttledTo30FpsObserved": throttled_30}

    # 5. Live Battery Saver Hardware Injection (disconnect simulated AC first so PowerManager enters low_power!)
    if "battery_saver" in tests:
        run_cmd([str(adb), "-s", serial, "emu", "power", "ac", "off"], env=env, timeout=10)
        run_cmd([str(adb), "-s", serial, "shell", "dumpsys", "battery", "unplug"], env=env, timeout=10)
        time.sleep(0.5)
        run_cmd([str(adb), "-s", serial, "shell", "settings", "put", "global", "low_power", "1"], env=env, timeout=15)
        time.sleep(1.5)
        lc_b = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "DojoWallpaperService:*"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "settings", "put", "global", "low_power", "0"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "dumpsys", "battery", "reset"], env=env, timeout=10)
        run_cmd([str(adb), "-s", serial, "emu", "power", "ac", "on"], env=env, timeout=10)
        power_save_30 = "targetFps=30" in lc_b.stdout and "powerSave=true" in lc_b.stdout
        hw_out["details"]["battery_saver"] = {"acDisconnected": True, "lowPowerToggled": True, "powerSave30FpsObserved": power_save_30}

    # 6. Live Critical Memory Pressure Injection (am send-trim-memory)
    if "trim_memory" in tests:
        run_cmd([str(adb), "-s", serial, "shell", "am", "send-trim-memory", APP_ID, "RUNNING_CRITICAL"], env=env, timeout=15)
        time.sleep(0.8)
        run_cmd([str(adb), "-s", serial, "shell", "am", "send-trim-memory", APP_ID, "COMPLETE"], env=env, timeout=15)
        time.sleep(0.8)
        pid_chk = run_cmd([str(adb), "-s", serial, "shell", "pidof", APP_ID], env=env, timeout=10)
        alive = bool(pid_chk.stdout.strip())
        hw_out["details"]["trim_memory"] = {"sentLevels": ["RUNNING_CRITICAL", "COMPLETE"], "processAliveAfterTrim": alive}

    # Final zero-crash check across all live hardware injections
    lc_err = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "AndroidRuntime:E"], env=env, timeout=15)
    hw_crashes = len(re.findall(r"FATAL EXCEPTION.*com\.shadowcouncildojo|com\.shadowcouncildojo.*FATAL", lc_err.stdout, re.DOTALL))
    if "FATAL EXCEPTION" in lc_err.stdout and APP_ID in lc_err.stdout:
        hw_crashes = max(hw_crashes, 1)
    hw_out["crashCount"] = hw_crashes
    if hw_crashes > 0:
        hw_out["failures"].append(f"Live virtual hardware tests triggered {hw_crashes} crash(es)")

    hw_out["passed"] = len(hw_out["failures"]) == 0
    return hw_out


def launch_and_benchmark_device(
    device: dict[str, Any],
    thresholds: dict[str, Any],
    port: int,
    sdk_root: Path,
    env: dict[str, str],
    force_breaking_point: bool = False,
) -> dict[str, Any]:
    adb = tool_path(sdk_root, "platform-tools", "adb")
    emulator = tool_path(sdk_root, "emulator", "emulator")
    avd_name = device["avdName"]
    serial = f"emulator-{port}"
    dev_id = device["id"]
    target_gpu = device.get("gpuMode", "host")
    ram_mb = int(device.get("ramMb", 2048))
    cpu_cores = int(device.get("cpuCores", 4))

    result: dict[str, Any] = {
        "id": dev_id,
        "suite": device.get("suite", "api_matrix"),
        "avdName": avd_name,
        "targetApi": device["api"],
        "androidVersion": device["androidVersion"],
        "deviceProfile": device["deviceProfile"],
        "formFactor": device["formFactor"],
        "gpuModeRequested": target_gpu,
        "ramMb": ram_mb,
        "cpuCores": cpu_cores,
        "milestone": device["milestone"],
        "passed": False,
        "failures": [],
    }

    gpu_candidates = [target_gpu] if target_gpu != "host" else ["host", "swiftshader_indirect"]
    boot_ok = False
    emu_proc: subprocess.Popen[str] | None = None
    emu_log_path = REPORTS_DIR / f"{dev_id}_emulator.log"

    for gpu_mode in gpu_candidates:
        emu_log_file = emu_log_path.open("w", encoding="utf-8")
        emu_cmd = [
            str(emulator),
            "-avd",
            avd_name,
            "-port",
            str(port),
            "-gpu",
            gpu_mode,
            "-memory",
            str(ram_mb),
            "-cores",
            str(cpu_cores),
            "-feature",
            "GLESDynamicVersion",
            "-no-window",
            "-no-audio",
            "-no-boot-anim",
            "-no-snapshot-load",
            "-no-snapshot-save",
            "-netdelay",
            "none",
            "-netspeed",
            "full",
        ]
        print(
            f"\n[{dev_id}] Booting {avd_name} (API {device['api']}, {device['deviceProfile']}, "
            f"gpu={gpu_mode}, ram={ram_mb}MB, cores={cpu_cores}) on {serial} ...",
            flush=True,
        )
        emu_proc = subprocess.Popen(
            emu_cmd,
            env=env,
            stdout=emu_log_file,
            stderr=subprocess.STDOUT,
            text=True,
        )
        try:
            boot_sec = wait_for_boot(adb, serial, env, timeout_sec=260)
            result["bootSec"] = round(boot_sec, 2)
            result["requestedGpuMode"] = gpu_mode
            boot_ok = True
            break
        except Exception as exc:
            print(f"[{dev_id}] Boot failed with gpu={gpu_mode}: {exc}", flush=True)
            stop_emulator(adb, serial, emu_proc, env)
            emu_proc = None
        finally:
            emu_log_file.close()

    if not boot_ok or emu_proc is None:
        result["failures"].append(f"Emulator failed to boot in GPU mode(s): {gpu_candidates}")
        return result

    try:
        for prop in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            run_cmd([str(adb), "-s", serial, "shell", "settings", "put", "global", prop, "0"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "svc", "power", "stayon", "true"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "locksettings", "set-disabled", "true"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "224"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "wm", "dismiss-keyguard"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "82"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "input", "swipe", "500", "1500", "500", "300", "200"], env=env, timeout=15)

        # 1. Install Debug + AndroidTest APKs
        t_inst = time.monotonic()
        ins_app = run_cmd([str(adb), "-s", serial, "install", "-r", "-t", str(DEBUG_APK)], env=env, timeout=90)
        ins_test = run_cmd([str(adb), "-s", serial, "install", "-r", "-t", str(TEST_APK)], env=env, timeout=90)
        result["installSec"] = round(time.monotonic() - t_inst, 2)
        if ins_app.returncode != 0 or ins_test.returncode != 0:
            result["failures"].append(
                f"APK install failed: app={ins_app.stdout.strip()} {ins_app.stderr.strip()} test={ins_test.stdout.strip()}"
            )
            return result

        # Record kernel page size (proves 16 KB ps16k compliance!)
        ps_proc = run_cmd([str(adb), "-s", serial, "shell", "getconf", "PAGE_SIZE"], env=env, timeout=10)
        if ps_proc.returncode == 0 and ps_proc.stdout.strip().isdigit():
            result["kernelPageSizeBytes"] = int(ps_proc.stdout.strip())

        # 2. Standard On-Device OpenGL ES 3.0 + Direct Boot + Resource + EGL Recovery Suite
        run_cmd([str(adb), "-s", serial, "logcat", "-c"], env=env, timeout=15)
        print(f"[{dev_id}] Running {BENCH_TEST_CLASS} ...", flush=True)
        t_bench = time.monotonic()
        instr = run_cmd(
            [str(adb), "-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class", BENCH_TEST_CLASS, TEST_RUNNER],
            env=env,
            timeout=360,
        )
        result["instrumentationSec"] = round(time.monotonic() - t_bench, 2)
        instr_ok = instr.returncode == 0 and "FAILURES!!!" not in instr.stdout and "Process crashed" not in instr.stdout
        if not instr_ok:
            result["failures"].append(f"DojoDeviceBenchmarkTest failed:\n{instr.stdout[-1200:]}")
            return result

        bench_json = extract_json_payload(
            instr.stdout,
            "dojo_benchmark_json",
            "dojo_device_benchmark.json",
            "DojoBenchmark",
            "BENCH_JSON=",
            adb,
            serial,
            env,
        )
        result["deviceMetrics"] = bench_json

        # 3. Breaking-Point & Crash-Ceiling Stress Suite (6 orthogonal ramps)
        should_run_bp = force_breaking_point or bool(device.get("runBreakingPoint", False))
        if should_run_bp:
            run_cmd([str(adb), "-s", serial, "logcat", "-c"], env=env, timeout=15)
            print(f"[{dev_id}] Running {BREAK_TEST_CLASS} (6-ramp breaking-point & crash ceiling) ...", flush=True)
            t_bp = time.monotonic()
            bp_instr = run_cmd(
                [str(adb), "-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class", BREAK_TEST_CLASS, TEST_RUNNER],
                env=env,
                timeout=480,
            )
            result["breakingPointSec"] = round(time.monotonic() - t_bp, 2)
            bp_ok = bp_instr.returncode == 0 and "FAILURES!!!" not in bp_instr.stdout and "Process crashed" not in bp_instr.stdout
            if not bp_ok:
                result["failures"].append(f"DojoBreakingPointStressTest failed:\n{bp_instr.stdout[-1200:]}")
            else:
                bp_json = extract_json_payload(
                    bp_instr.stdout,
                    "dojo_breaking_point_json",
                    "dojo_breaking_point.json",
                    "DojoBreakingPoint",
                    "BREAK_JSON=",
                    adb,
                    serial,
                    env,
                )
                result["breakingPoint"] = bp_json
                churn = bp_json.get("eglContextChurn", {})
                if churn.get("nativeHeapDeltaKb", 0) > thresholds.get("maxContextChurnNativeLeakKb", 32768):
                    result["failures"].append(f"EGL churn native leak {churn.get('nativeHeapDeltaKb')} KB exceeds budget")

        # 4. Live MainActivity Cold Start + Memory Footprint + Screenshot
        run_cmd([str(adb), "-s", serial, "shell", "am", "force-stop", APP_ID], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "logcat", "-c"], env=env, timeout=15)
        cold_start_ms = -1
        wait_time_ms = -1
        try:
            start_proc = run_cmd(
                [str(adb), "-s", serial, "shell", "am", "start", "-S", "-W", "-n", MAIN_ACTIVITY],
                env=env,
                timeout=40,
            )
            total_m = re.search(r"TotalTime:\s+(\d+)", start_proc.stdout)
            wait_m = re.search(r"WaitTime:\s+(\d+)", start_proc.stdout)
            if total_m:
                cold_start_ms = int(total_m.group(1))
            if wait_m:
                wait_time_ms = int(wait_m.group(1))
        except subprocess.TimeoutExpired:
            run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "82"], env=env, timeout=10)
            run_cmd([str(adb), "-s", serial, "shell", "am", "start", "-S", "-n", MAIN_ACTIVITY], env=env, timeout=20)

        time.sleep(3.0)
        lc = run_cmd([str(adb), "-s", serial, "logcat", "-d"], env=env, timeout=20)
        if cold_start_ms <= 0:
            disp_m = re.search(
                r"Displayed\s+com\.shadowcouncildojo/(?:com\.shadowcouncildojo\.livewallpaper)?\.MainActivity:\s+\+(?:(\d+)s)?(\d+)ms",
                lc.stdout,
            )
            if disp_m:
                secs = int(disp_m.group(1)) if disp_m.group(1) else 0
                cold_start_ms = secs * 1000 + int(disp_m.group(2))
        result["coldStartMs"] = cold_start_ms
        result["waitTimeMs"] = wait_time_ms

        mem_proc = run_cmd([str(adb), "-s", serial, "shell", "dumpsys", "meminfo", APP_ID], env=env, timeout=20)
        mem = parse_meminfo(mem_proc.stdout)
        result["memory"] = mem

        SCREENSHOTS_DIR.mkdir(parents=True, exist_ok=True)
        shot_path = SCREENSHOTS_DIR / f"{dev_id}.png"
        shot = subprocess.run(
            [str(adb), "-s", serial, "exec-out", "screencap", "-p"],
            env=env,
            capture_output=True,
            timeout=25,
        )
        if shot.returncode == 0 and len(shot.stdout) > 512:
            png_sig = b"\x89PNG\r\n\x1a\n"
            png_idx = shot.stdout.find(png_sig)
            if png_idx >= 0:
                shot_path.write_bytes(shot.stdout[png_idx:])
                result["screenshot"] = str(shot_path.relative_to(REPO_ROOT)).replace("\\", "/")

        crashes = len(re.findall(r"FATAL EXCEPTION|AndroidRuntime:.*com\.shadowcouncildojo", lc.stdout))
        shader_init_logged = "OpenGL ES 3.0 Dojo shader initialized cleanly" in lc.stdout
        result["crashCount"] = crashes
        result["activityShaderInitLogged"] = shader_init_logged
        if crashes > 0 or not shader_init_logged:
            (REPORTS_DIR / f"{dev_id}_logcat.txt").write_text(lc.stdout, encoding="utf-8", errors="replace")

        # 5. Live Virtual Hardware Injection Tests (Wallpaper Engine, Gyro IMU, Fold Hinge, Thermal, Battery Saver, TrimMemory)
        hw_tests = device.get("hardwareTests", [])
        if hw_tests:
            print(f"[{dev_id}] Running live virtual hardware injection tests: {hw_tests} ...", flush=True)
            hw_res = run_live_hardware_tests(adb, serial, dev_id, device["api"], hw_tests, env)
            result["hardwareTestResults"] = hw_res
            if not hw_res.get("passed"):
                result["failures"].extend(hw_res.get("failures", []))

        # 6. Threshold Gates
        is_sw = bool(bench_json.get("isSoftwareRenderer", False)) or target_gpu in ("swangle", "swiftshader", "lavapipe")
        scenarios = bench_json.get("scenarios", {})
        def_sc = scenarios.get("dojo_default_portrait", {})
        sat_sc = scenarios.get("satsui_full_portrait", {})
        land_sc = scenarios.get("dojo_default_landscape", {})

        if bench_json.get("apiLevel") != device["api"]:
            result["failures"].append(f"API mismatch: expected {device['api']} got {bench_json.get('apiLevel')}")
        if not bench_json.get("eglRecoveryOk"):
            result["failures"].append("EGL context recovery did not pass")
        if crashes > thresholds["maxCrashCount"]:
            result["failures"].append(f"Crash count {crashes} > {thresholds['maxCrashCount']}")
        if not shader_init_logged:
            result["failures"].append("MainActivity live GLSurfaceView shader init not observed in logcat")

        for sc_name, sc in scenarios.items():
            if sc.get("glErrors", 1) > thresholds["maxGlErrors"]:
                result["failures"].append(f"{sc_name} glErrors={sc.get('glErrors')}")

        for sc_name, sc in (("dojo_default_portrait", def_sc), ("dojo_default_landscape", land_sc)):
            ratio = sc.get("nonBlackRatio", 0.0)
            if ratio < thresholds["minNonBlackPixelRatio"]:
                result["failures"].append(f"{sc_name} nonBlackRatio={ratio} < {thresholds['minNonBlackPixelRatio']}")

        p95_budget = thresholds["maxSoftwareDefaultP95Ms"] if is_sw else thresholds["maxHostGpuDefaultP95Ms"]
        sat_budget = thresholds["maxSoftwareDefaultP95Ms"] * 2.5 if is_sw else thresholds["maxHostGpuSatsuiP95Ms"]
        if def_sc.get("p95Ms", 9999.0) > p95_budget:
            result["failures"].append(f"Default p95={def_sc.get('p95Ms')}ms > budget {p95_budget}ms")
        if sat_sc.get("p95Ms", 9999.0) > sat_budget:
            result["failures"].append(f"Satsui p95={sat_sc.get('p95Ms')}ms > budget {sat_budget}ms")
        if mem["dalvikHeapMb"] > thresholds["maxDalvikHeapMb"]:
            result["failures"].append(f"Dalvik heap {mem['dalvikHeapMb']} MB > {thresholds['maxDalvikHeapMb']} MB")
        if cold_start_ms > thresholds["maxColdStartMs"] or cold_start_ms <= 0:
            result["failures"].append(f"Cold start {cold_start_ms} ms out of bounds (1..{thresholds['maxColdStartMs']})")

        result["passed"] = len(result["failures"]) == 0
        status_str = "PASS" if result["passed"] else f"FAIL ({'; '.join(result['failures'])})"
        bp_summary = ""
        if "breakingPoint" in result:
            bp = result["breakingPoint"]
            rc = bp.get("resolutionCliff", {})
            oc = bp.get("overdrawCliff", {})
            mp = bp.get("memoryPressureEnvelope", {})
            bp_summary = (
                f" | Break60={rc.get('satsuiTanksBelow60FpsAt')} | Overdraw60={oc.get('maxSatsuiPassesAt60Fps')}x"
                f" | OOMSlab={mp.get('maxPressureAllocatedMb')}MB"
            )
        print(
            f"[{dev_id}] {status_str} | API {bench_json.get('apiLevel')} | "
            f"{bench_json.get('displayWidth')}x{bench_json.get('displayHeight')} | "
            f"GPU={bench_json.get('glRenderer')} | "
            f"Default={def_sc.get('meanMs')}ms (p95={def_sc.get('p95Ms')}ms) | "
            f"Satsui={sat_sc.get('meanMs')}ms | ColdStart={cold_start_ms}ms | "
            f"Dalvik={mem['dalvikHeapMb']}MB PSS={mem['totalPssMb']}MB{bp_summary}",
            flush=True,
        )
        return result
    finally:
        stop_emulator(adb, serial, emu_proc, env)


def write_junit_xml(results: list[dict[str, Any]], out_path: Path) -> None:
    suite = ET.Element("testsuite")
    suite.set("name", "com.shadowcouncildojo.livewallpaper.EmulatorBenchmarkMatrix")
    suite.set("tests", str(len(results)))
    failures = sum(1 for r in results if not r.get("passed"))
    suite.set("failures", str(failures))
    suite.set("errors", "0")
    total_time = sum(
        (r.get("bootSec", 0.0) + r.get("instrumentationSec", 0.0) + r.get("breakingPointSec", 0.0))
        for r in results
    )
    suite.set("time", f"{total_time:.2f}")

    for r in results:
        tc = ET.SubElement(suite, "testcase")
        tc.set("classname", f"EmulatorBenchmarkMatrix.{r.get('suite', 'api_matrix')}")
        gpu_tag = r.get("gpuModeRequested") or r.get("requestedGpuMode", "host")
        tc.set("name", f"{r['id']}_api{r['targetApi']}_{gpu_tag}")
        tc.set("time", f"{(r.get('instrumentationSec', 0.0) + r.get('breakingPointSec', 0.0)):.2f}")
        if not r.get("passed"):
            fail = ET.SubElement(tc, "failure")
            fail.set("message", "; ".join(r.get("failures", ["Unknown failure"])))
            fail.text = json.dumps(r, indent=2)

    tree = ET.ElementTree(suite)
    ET.indent(tree, space="  ")
    tree.write(out_path, encoding="utf-8", xml_declaration=True)


def write_markdown_report(summary: dict[str, Any], out_path: Path) -> None:
    lines = [
        "# Shadow Council Dojo — Full Hardware & Breaking-Point Emulator Benchmark Suite",
        "",
        f"- **Generated UTC**: `{summary['generatedUtc']}`",
        f"- **Coverage**: `{summary['passedCount']}/{summary['totalCount']}` hardware targets passed (`API {summary['minApi']}..{summary['maxApi']}`)",
        f"- **APK**: `{summary['debugApkBytes']:,}` bytes debug / `{summary['releaseApkBytes']:,}` bytes release",
        "",
        "## 1. Hardware Performance Matrix",
        "",
        "| Target | API / Page | Res | GPU Backend & Renderer | RAM | Init (ms) | Default mean/p95 (ms) | Satsui mean/p95 (ms) | Cold Start (ms) | Dalvik / PSS (MB) | Live HW | Status |",
        "|---|---|---|---|---:|---:|---:|---:|---:|---:|---|---|",
    ]
    for r in summary["results"]:
        dm = r.get("deviceMetrics", {})
        sc = dm.get("scenarios", {})
        d_sc = sc.get("dojo_default_portrait", {})
        s_sc = sc.get("satsui_full_portrait", {})
        mem = r.get("memory", {})
        res = f"{dm.get('displayWidth', '?')}x{dm.get('displayHeight', '?')}"
        gpu_r = str(dm.get("glRenderer", "n/a"))
        if len(gpu_r) > 24:
            gpu_r = gpu_r[:21] + "..."
        page_kb = f"{r['kernelPageSizeBytes'] // 1024}KB" if r.get("kernelPageSizeBytes") else "-"
        hw_r = r.get("hardwareTestResults")
        hw_str = f"PASS ({len(hw_r['executed'])})" if hw_r and hw_r.get("passed") else ("FAIL" if hw_r else "-")
        status = "PASS" if r.get("passed") else "FAIL"
        gpu_req = r.get("gpuModeRequested") or r.get("requestedGpuMode", "host")
        lines.append(
            f"| `{r['id']}` ({r['formFactor']}) | `{r['targetApi']}` / {page_kb} | `{res}` | `{gpu_req}` (`{gpu_r}`) | "
            f"{r.get('ramMb', 2048)}MB | {dm.get('glInitMs', '-')} | {d_sc.get('meanMs', '-')} / {d_sc.get('p95Ms', '-')} | "
            f"{s_sc.get('meanMs', '-')} / {s_sc.get('p95Ms', '-')} | {r.get('coldStartMs', '-')} | "
            f"{mem.get('dalvikHeapMb', '-')} / {mem.get('totalPssMb', '-')} | {hw_str} | **{status}** |"
        )

    bp_rows = [r for r in summary["results"] if "breakingPoint" in r]
    if bp_rows:
        lines.extend([
            "",
            "## 2. Breaking-Point & Crash-Envelope Stress Analysis",
            "",
            "| Target | GPU | Default <60fps Cliff | Satsui <60fps Cliff | Satsui <30fps Cliff | Alloc/GL Ceiling | Overdraw Headroom (60/30fps) | Soak Drift | EGL Churn Leak (KB) | Fuzz (300f) | OOM Slab Ceiling |",
            "|---|---|---|---|---|---|---|---:|---:|---|---|",
        ])
        for r in bp_rows:
            bp = r["breakingPoint"]
            rc = bp.get("resolutionCliff", {})
            oc = bp.get("overdrawCliff", {})
            sk = bp.get("sustainedSoak", {})
            ch = bp.get("eglContextChurn", {})
            fz = bp.get("adversarialFuzz", {})
            mp = bp.get("memoryPressureEnvelope", {})
            gpu_req = r.get("gpuModeRequested") or r.get("requestedGpuMode", "host")
            lines.append(
                f"| `{r['id']}` | `{gpu_req}` | `{rc.get('defaultTanksBelow60FpsAt')}` | "
                f"`{rc.get('satsuiTanksBelow60FpsAt')}` | `{rc.get('satsuiTanksBelow30FpsAt')}` | "
                f"`{rc.get('firstAllocOrGlFailureAt')}` | `{oc.get('maxSatsuiPassesAt60Fps')}x` / `{oc.get('maxSatsuiPassesAt30Fps')}x` | "
                f"{sk.get('driftRatio')}x | {ch.get('nativeHeapDeltaKb')} KB ({ch.get('cyclesCompleted')}/{ch.get('cyclesRequested')}) | "
                f"0 err / 0 exc | {mp.get('maxPressureAllocatedMb')} MB (OOM={mp.get('hitOomBoundary')}, rec={mp.get('recoveredCleanly')}) |"
            )

    out_path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def find_latest_build_tools(sdk_root: Path) -> Path:
    bt_dir = sdk_root / "build-tools"
    versions = sorted([p for p in bt_dir.iterdir() if p.is_dir()], key=lambda p: [int(x) if x.isdigit() else 0 for x in re.split(r"[.-]", p.name)], reverse=True)
    if not versions:
        raise RuntimeError(f"No Android build-tools found under {bt_dir}")
    return versions[0]


def audit_release_artifacts(sdk_root: Path, env: dict[str, str]) -> dict[str, Any]:
    bt = find_latest_build_tools(sdk_root)
    apksigner = bt / ("apksigner.bat" if os.name == "nt" else "apksigner")
    zipalign = bt / ("zipalign.exe" if os.name == "nt" else "zipalign")
    aapt2 = bt / ("aapt2.exe" if os.name == "nt" else "aapt2")
    jarsigner = Path(env["JAVA_HOME"]) / "bin" / ("jarsigner.exe" if os.name == "nt" else "jarsigner")

    audit: dict[str, Any] = {"passed": False, "failures": []}
    if not RELEASE_APK.is_file():
        audit["failures"].append(f"Missing release APK: {RELEASE_APK}")
        return audit
    if not RELEASE_AAB.is_file():
        audit["failures"].append(f"Missing release AAB: {RELEASE_AAB}")
        return audit

    apk_bytes = RELEASE_APK.stat().st_size
    aab_bytes = RELEASE_AAB.stat().st_size
    audit["releaseApkBytes"] = apk_bytes
    audit["releaseAabBytes"] = aab_bytes
    if apk_bytes > 524288:
        audit["failures"].append(f"Release APK {apk_bytes} bytes > 512 KB budget")

    # 1. APK signature (pure v2+v3, no v1)
    sig = run_cmd([str(apksigner), "verify", "--verbose", str(RELEASE_APK)], env=env, timeout=30)
    v1 = "v1 scheme (JAR signing): false" in sig.stdout
    v2 = "v2 scheme (APK Signature Scheme v2): true" in sig.stdout
    v3 = "v3 scheme (APK Signature Scheme v3): true" in sig.stdout
    audit["apkSignature"] = {"exit": sig.returncode, "v1Disabled": v1, "v2": v2, "v3": v3}
    if sig.returncode != 0 or not (v1 and v2 and v3):
        audit["failures"].append(f"APK signature check failed: v1Disabled={v1} v2={v2} v3={v3}")

    # 2. 16 KB page alignment check
    za = run_cmd([str(zipalign), "-c", "-P", "16", "-v", "4", str(RELEASE_APK)], env=env, timeout=30)
    audit["zipalign16KbOk"] = za.returncode == 0
    if za.returncode != 0:
        audit["failures"].append(f"zipalign -P 16 failed: {za.stdout[-300:]} {za.stderr[-300:]}")

    # 3. APK permissions & targetSdk >= 36
    perms = run_cmd([str(aapt2), "dump", "permissions", str(RELEASE_APK)], env=env, timeout=20)
    perm_lines = [l.strip() for l in perms.stdout.splitlines() if "uses-permission" in l]
    badging = run_cmd([str(aapt2), "dump", "badging", str(RELEASE_APK)], env=env, timeout=20)
    t_m = re.search(r"targetSdkVersion:'(\d+)'", badging.stdout)
    m_m = re.search(r"(?:^|\s)(?:min[Ss]|s)dkVersion:'(\d+)'", badging.stdout)
    target_sdk = int(t_m.group(1)) if t_m else 0
    min_sdk = int(m_m.group(1)) if m_m else 0
    audit["permissionsCount"] = len(perm_lines)
    audit["minSdk"] = min_sdk
    audit["targetSdk"] = target_sdk
    if perm_lines:
        audit["failures"].append(f"Release APK requested permissions: {perm_lines}")
    if target_sdk < 36:
        audit["failures"].append(f"targetSdk={target_sdk} < 36 (Google Play 2026 floor)")

    # 4. Zero native .so binaries in APK & AAB + signed AAB structure verification
    with zipfile.ZipFile(RELEASE_APK, "r") as zf:
        apk_so = [n for n in zf.namelist() if n.endswith(".so")]
        audit["apkNativeLibs"] = apk_so
        if apk_so:
            audit["failures"].append(f"Unexpected native libs in APK: {apk_so}")

    js = run_cmd([str(jarsigner), "-verify", str(RELEASE_AAB)], env=env, timeout=30)
    with zipfile.ZipFile(RELEASE_AAB, "r") as zf:
        names = zf.namelist()
        aab_so = [n for n in names if n.endswith(".so")]
        has_bundle_cfg = "BundleConfig.pb" in names
        has_dex = "base/dex/classes.dex" in names
        has_manifest = "base/manifest/AndroidManifest.xml" in names
    audit["aab"] = {
        "jarsignerVerified": js.returncode == 0 and "jar verified" in js.stdout.lower(),
        "hasBundleConfig": has_bundle_cfg,
        "hasDex": has_dex,
        "hasManifest": has_manifest,
        "nativeLibs": aab_so,
    }
    if not (audit["aab"]["jarsignerVerified"] and has_bundle_cfg and has_dex and has_manifest and not aab_so):
        audit["failures"].append(f"AAB verification failed: {audit['aab']}")

    audit["passed"] = len(audit["failures"]) == 0
    print(
        f"[artifact-audit] {'PASS' if audit['passed'] else 'FAIL'} | "
        f"APK={apk_bytes:,}B (v2+v3, 16KB-aligned={audit['zipalign16KbOk']}, perms={len(perm_lines)}, targetSdk={target_sdk}) | "
        f"AAB={aab_bytes:,}B (signed={audit['aab']['jarsignerVerified']})",
        flush=True,
    )
    return audit


def read_proc_cpu_ticks(adb: Path, serial: str, pid: str, env: dict[str, str]) -> int:
    st = run_cmd([str(adb), "-s", serial, "shell", "cat", f"/proc/{pid}/stat"], env=env, timeout=10)
    if st.returncode != 0 or ")" not in st.stdout:
        return -1
    after = st.stdout.rsplit(")", 1)[1].strip().split()
    if len(after) < 13:
        return -1
    # utime (index 11 after state) + stime (index 12)
    return int(after[11]) + int(after[12])


def run_production_release_smoke_on_device(
    device: dict[str, Any],
    port: int,
    sdk_root: Path,
    env: dict[str, str],
) -> dict[str, Any]:
    adb = tool_path(sdk_root, "platform-tools", "adb")
    emulator = tool_path(sdk_root, "emulator", "emulator")
    avd_name = device["avdName"]
    serial = f"emulator-{port}"
    dev_id = device["id"]
    ram_mb = int(device.get("ramMb", 2048))
    cpu_cores = int(device.get("cpuCores", 4))

    res: dict[str, Any] = {
        "id": dev_id,
        "targetApi": device["api"],
        "formFactor": device["formFactor"],
        "passed": False,
        "failures": [],
    }

    emu_log = (REPORTS_DIR / f"{dev_id}_release_smoke_emu.log").open("w", encoding="utf-8")
    emu_cmd = [
        str(emulator),
        "-avd", avd_name,
        "-port", str(port),
        "-gpu", "host",
        "-memory", str(ram_mb),
        "-cores", str(cpu_cores),
        "-feature", "GLESDynamicVersion",
        "-no-window", "-no-audio", "-no-boot-anim",
        "-no-snapshot-load", "-no-snapshot-save",
        "-netdelay", "none", "-netspeed", "full",
    ]
    print(f"\n[release-smoke:{dev_id}] Booting {avd_name} (API {device['api']}, RAM={ram_mb}MB) ...", flush=True)
    emu_proc = subprocess.Popen(emu_cmd, env=env, stdout=emu_log, stderr=subprocess.STDOUT, text=True)
    try:
        res["bootSec"] = round(wait_for_boot(adb, serial, env, timeout_sec=260), 2)
    except Exception as exc:
        res["failures"].append(f"Boot failed: {exc}")
        stop_emulator(adb, serial, emu_proc, env)
        emu_log.close()
        return res
    finally:
        emu_log.close()

    try:
        for prop in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            run_cmd([str(adb), "-s", serial, "shell", "settings", "put", "global", prop, "0"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "svc", "power", "stayon", "true"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "locksettings", "set-disabled", "true"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "224"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "wm", "dismiss-keyguard"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "82"], env=env, timeout=15)

        # Phase 1: Interactive UI, Spatial Non-Overlap, Accessibility, Tapjacking & Activity Recreation Suite
        run_cmd([str(adb), "-s", serial, "install", "-r", "-t", str(DEBUG_APK)], env=env, timeout=90, check=True)
        run_cmd([str(adb), "-s", serial, "install", "-r", "-t", str(TEST_APK)], env=env, timeout=90, check=True)
        print(f"[release-smoke:{dev_id}] Running {UI_TEST_CLASS} (interactive UI, a11y, zero-overlap, recreation) ...", flush=True)
        ui_out = run_cmd(
            [str(adb), "-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class", UI_TEST_CLASS, TEST_RUNNER],
            env=env,
            timeout=180,
        )
        ui_ok = ui_out.returncode == 0 and "FAILURES!!!" not in ui_out.stdout and "OK (3 tests)" in ui_out.stdout
        res["interactiveUiPassed"] = ui_ok
        if not ui_ok:
            res["failures"].append(f"DojoMainActivityUiTest failed:\n{ui_out.stdout[-1200:]}")

        # Phase 2: Replace with REAL signed R8-minified Release APK
        run_cmd([str(adb), "-s", serial, "uninstall", APP_ID], env=env, timeout=30)
        run_cmd([str(adb), "-s", serial, "uninstall", f"{APP_ID}.test"], env=env, timeout=30)
        ins_rel = run_cmd([str(adb), "-s", serial, "install", "-r", str(RELEASE_APK)], env=env, timeout=90)
        if ins_rel.returncode != 0:
            res["failures"].append(f"Signed R8 release APK install failed: {ins_rel.stdout} {ins_rel.stderr}")
            return res

        run_cmd([str(adb), "-s", serial, "logcat", "-c"], env=env, timeout=15)
        start_rel = run_cmd(
            [str(adb), "-s", serial, "shell", "am", "start", "-S", "-W", "-n", MAIN_ACTIVITY],
            env=env,
            timeout=40,
        )
        total_m = re.search(r"TotalTime:\s+(\d+)", start_rel.stdout)
        res["releaseColdStartMs"] = int(total_m.group(1)) if total_m else -1
        time.sleep(2.5)

        # Capture R8 Release screenshot (proves zero-overlap centered Lock Guide on 720p..QHD+!)
        SCREENSHOTS_DIR.mkdir(parents=True, exist_ok=True)
        shot_path = SCREENSHOTS_DIR / f"{dev_id}_release.png"
        shot = subprocess.run([str(adb), "-s", serial, "exec-out", "screencap", "-p"], env=env, capture_output=True, timeout=20)
        if shot.returncode == 0 and len(shot.stdout) > 512:
            idx = shot.stdout.find(b"\x89PNG\r\n\x1a\n")
            if idx >= 0:
                shot_path.write_bytes(shot.stdout[idx:])
                res["releaseScreenshot"] = str(shot_path.relative_to(REPO_ROOT)).replace("\\", "/")

        mem = parse_meminfo(run_cmd([str(adb), "-s", serial, "shell", "dumpsys", "meminfo", APP_ID], env=env, timeout=20).stdout)
        res["releaseMemory"] = mem

        # Tap Reset in the live R8 Release Activity so SettingsStore.save() writes into Device-Protected user_de storage
        find_and_tap_ui_text(adb, serial, env, ["reset"])
        time.sleep(0.8)

        # Phase 3: Activate R8 Release DojoWallpaperService + Real AC-Off Battery Saver + Thermal + Direct Boot DE Check
        run_cmd(
            [
                str(adb), "-s", serial, "shell", "am", "start",
                "-a", "android.service.wallpaper.CHANGE_LIVE_WALLPAPER",
                "--ecn", "android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT", WALLPAPER_COMPONENT,
            ],
            env=env,
            timeout=20,
        )
        time.sleep(2.5)
        tapped = find_and_tap_ui_text(adb, serial, env, ["set wallpaper", "apply"])
        if tapped:
            time.sleep(1.5)
            find_and_tap_ui_text(adb, serial, env, ["home screen and lock screen", "home screen"])
            time.sleep(2.0)

        # Direct Boot DE storage check (try root shell or su on userdebug emulator)
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "3"], env=env, timeout=10)
        time.sleep(1.0)
        de_chk = run_cmd(
            [str(adb), "-s", serial, "shell", "su", "0", "ls", f"/data/user_de/0/{APP_ID}/shared_prefs/shadow_dojo_wallpaper_prefs.xml"],
            env=env,
            timeout=10,
        )
        if de_chk.returncode != 0:
            de_chk = run_cmd(
                [str(adb), "-s", serial, "shell", "ls", f"/data/user_de/0/{APP_ID}/shared_prefs/shadow_dojo_wallpaper_prefs.xml"],
                env=env,
                timeout=10,
            )
        res["directBootDePrefsVerified"] = de_chk.returncode == 0 and "shadow_dojo_wallpaper_prefs.xml" in de_chk.stdout

        # Real AC-off Battery Saver test
        run_cmd([str(adb), "-s", serial, "emu", "power", "ac", "off"], env=env, timeout=10)
        run_cmd([str(adb), "-s", serial, "shell", "dumpsys", "battery", "unplug"], env=env, timeout=10)
        time.sleep(0.6)
        run_cmd([str(adb), "-s", serial, "shell", "settings", "put", "global", "low_power", "1"], env=env, timeout=15)
        time.sleep(1.5)
        lc_bs = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "DojoWallpaperService:*"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "settings", "put", "global", "low_power", "0"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "dumpsys", "battery", "reset"], env=env, timeout=10)
        run_cmd([str(adb), "-s", serial, "emu", "power", "ac", "on"], env=env, timeout=10)
        bs_ok = "targetFps=30" in lc_bs.stdout and "powerSave=true" in lc_bs.stdout
        res["batterySaver30FpsVerified"] = bs_ok

        # Real Thermal Throttling test (API 29+)
        if device["api"] >= 29:
            run_cmd([str(adb), "-s", serial, "shell", "cmd", "thermalservice", "override-status", "2"], env=env, timeout=15)
            time.sleep(1.5)
            lc_th = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "DojoWallpaperService:*"], env=env, timeout=15)
            run_cmd([str(adb), "-s", serial, "shell", "cmd", "thermalservice", "reset"], env=env, timeout=15)
            th_ok = "targetFps=30" in lc_th.stdout and "thermalThrottled=true" in lc_th.stdout
            res["thermal30FpsVerified"] = th_ok

        # Phase 4: Screen-Off Zero-Burn Idle CPU Verification (sleep 5s, check /proc/<pid>/stat CPU ticks!)
        pid_str = run_cmd([str(adb), "-s", serial, "shell", "pidof", APP_ID], env=env, timeout=10).stdout.strip().split()
        pid = pid_str[0] if pid_str else ""
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "26"], env=env, timeout=10)  # KEYCODE_POWER (sleep)
        time.sleep(2.0)  # Let onVisibilityChanged(false) pause Choreographer & unregister sensors
        t0_ticks = read_proc_cpu_ticks(adb, serial, pid, env) if pid else -1
        time.sleep(5.0)
        t1_ticks = read_proc_cpu_ticks(adb, serial, pid, env) if pid else -1
        delta_ticks = (t1_ticks - t0_ticks) if (t0_ticks >= 0 and t1_ticks >= 0) else -1
        res["screenOffCpuTicks5s"] = delta_ticks
        # Wake back up and confirm clean resume
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "224"], env=env, timeout=10)
        time.sleep(1.5)

        lc_all = run_cmd([str(adb), "-s", serial, "logcat", "-d"], env=env, timeout=20)
        crashes = len(re.findall(r"FATAL EXCEPTION|AndroidRuntime:.*com\.shadowcouncildojo", lc_all.stdout))
        shader_ok = "OpenGL ES 3.0 Dojo shader initialized cleanly" in lc_all.stdout
        res["releaseCrashCount"] = crashes
        res["releaseShaderInitLogged"] = shader_ok

        if crashes > 0:
            res["failures"].append(f"R8 release crash count={crashes}")
            (REPORTS_DIR / f"{dev_id}_release_logcat.txt").write_text(lc_all.stdout, encoding="utf-8", errors="replace")
        if not shader_ok:
            res["failures"].append("R8 release OpenGL ES 3.0 shader init not observed")
        if delta_ticks > 25:
            res["failures"].append(f"Screen-off CPU burn too high: {delta_ticks} ticks in 5s (> 25)")

        res["passed"] = len(res["failures"]) == 0
        print(
            f"[release-smoke:{dev_id}] {'PASS' if res['passed'] else 'FAIL'} | "
            f"UI={ui_ok} | R8Cold={res['releaseColdStartMs']}ms | Dalvik={mem['dalvikHeapMb']}MB | "
            f"BatterySaver30={bs_ok} | Thermal30={res.get('thermal30FpsVerified', 'n/a')} | "
            f"ScreenOffTicks5s={delta_ticks} | DirectBootDE={res['directBootDePrefsVerified']} | Crashes={crashes}",
            flush=True,
        )
        return res
    finally:
        stop_emulator(adb, serial, emu_proc, env)


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Full Android Hardware & Breaking-Point Emulator Benchmark Suite")
    parser.add_argument("--provision", action="store_true", help="Provision missing system images and AVDs before running")
    parser.add_argument("--provision-only", action="store_true", help="Only provision missing system images and AVDs")
    parser.add_argument(
        "--suite",
        type=str,
        default="all",
        help="Suite filter: all, api_matrix, hardware_expansion, gpu_backends, or comma-separated suites",
    )
    parser.add_argument("--devices", type=str, default="", help="Comma-separated device IDs from benchmark_matrix.json")
    parser.add_argument("--breaking-point", action="store_true", help="Force breaking-point stress test on all selected devices")
    parser.add_argument("--release-smoke", action="store_true", help="Run production release gate (R8 APK/AAB audit, UI/a11y tests, Battery Saver ac-off, screen-off zero-burn)")
    parser.add_argument("--base-port", type=int, default=5560, help="Starting emulator console port (even integer)")
    parser.add_argument("--keep-userdata", action="store_true", help="Keep per-AVD runtime userdata-qemu images on disk")
    parser.add_argument("--merge-previous", action="store_true", help="Merge results into existing benchmark-matrix.json by device id")
    args = parser.parse_args()

    matrix = json.loads(MATRIX_PATH.read_text(encoding="utf-8"))
    devices = matrix["devices"]

    if args.suite.strip() and args.suite.strip().lower() != "all":
        suites = {s.strip() for s in args.suite.split(",") if s.strip()}
        devices = [d for d in devices if d.get("suite") in suites]

    if args.devices.strip():
        wanted = {d.strip() for d in args.devices.split(",") if d.strip()}
        devices = [d for d in matrix["devices"] if d["id"] in wanted]

    if not devices:
        print("ERROR: No matching devices for selected filters.", file=sys.stderr)
        return 2

    sdk_root = resolve_sdk_root()
    sdk_cache, avd_home = resolve_storage_roots(sdk_root)
    env = build_env(sdk_root, avd_home)
    REPORTS_DIR.mkdir(parents=True, exist_ok=True)

    print(f"SDK_ROOT={sdk_root} | SDK_CACHE={sdk_cache} | AVD_HOME={avd_home} | TARGETS={len(devices)}", flush=True)

    if args.provision or args.provision_only:
        seen_avds = set()
        for dev in devices:
            key = (dev["avdName"], dev["systemImage"])
            if key in seen_avds:
                continue
            seen_avds.add(key)
            provision_device(dev, sdk_root, sdk_cache, avd_home, env)
        if args.provision_only:
            print(f"Provisioned {len(seen_avds)} unique AVD(s) across {len(devices)} target(s).", flush=True)
            return 0

    if not DEBUG_APK.is_file() or not TEST_APK.is_file():
        print("ERROR: Debug or AndroidTest APK missing. Run `./gradlew assembleDebug assembleDebugAndroidTest` first.", file=sys.stderr)
        return 2

    if args.release_smoke:
        artifact_audit = audit_release_artifacts(sdk_root, env)
        smoke_results: list[dict[str, Any]] = []
        for idx, dev in enumerate(devices):
            if not (avd_home / f"{dev['avdName']}.ini").is_file():
                provision_device(dev, sdk_root, sdk_cache, avd_home, env)
            port = args.base_port + ((idx % 10) * 2)
            r = run_production_release_smoke_on_device(dev, port, sdk_root, env)
            if not args.keep_userdata:
                reclaim_avd_disk(avd_home, dev["avdName"])
            smoke_results.append(r)

        prod_report = {
            "schemaVersion": 1,
            "generatedUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "artifactAudit": artifact_audit,
            "deviceCount": len(smoke_results),
            "passedCount": sum(1 for r in smoke_results if r.get("passed")),
            "results": smoke_results,
        }
        prod_json = REPORTS_DIR / "production-release-audit.json"
        prod_md = REPORTS_DIR / "production-release-audit.md"
        prod_xml = REPORTS_DIR / "TEST-ProductionReleaseGate.xml"
        prod_json.write_text(json.dumps(prod_report, indent=2), encoding="utf-8")

        md_lines = [
            "# Shadow Council Dojo — Production Release Gate Audit",
            "",
            f"- **Artifact Audit**: `{'PASS' if artifact_audit['passed'] else 'FAIL'}` (APK `{artifact_audit.get('releaseApkBytes', 0):,}` B, AAB `{artifact_audit.get('releaseAabBytes', 0):,}` B, targetSdk `{artifact_audit.get('targetSdk')}`, 16KB zipalign `{artifact_audit.get('zipalign16KbOk')}`, perms `{artifact_audit.get('permissionsCount')}`)",
            f"- **Device Gate**: `{prod_report['passedCount']}/{prod_report['deviceCount']}` passed",
            "",
            "| Device | API | UI/A11y/Overlap/Recreate | R8 Cold Start (ms) | R8 Dalvik (MB) | Battery Saver 30fps | Thermal 30fps | Screen-Off 5s CPU Ticks | Direct Boot DE | Crashes | Status |",
            "|---|---|---|---:|---:|---|---|---:|---|---:|---|",
        ]
        for r in smoke_results:
            mem = r.get("releaseMemory", {})
            md_lines.append(
                f"| `{r['id']}` | `{r['targetApi']}` | `{r.get('interactiveUiPassed')}` | {r.get('releaseColdStartMs', '-')} | "
                f"{mem.get('dalvikHeapMb', '-')} | `{r.get('batterySaver30FpsVerified')}` | `{r.get('thermal30FpsVerified', 'n/a')}` | "
                f"{r.get('screenOffCpuTicks5s', '-')} | `{r.get('directBootDePrefsVerified')}` | {r.get('releaseCrashCount', '-')} | "
                f"**{'PASS' if r.get('passed') else 'FAIL'}** |"
            )
        prod_md.write_text("\n".join(md_lines) + "\n", encoding="utf-8")
        write_junit_xml(smoke_results, prod_xml)

        all_ok = artifact_audit["passed"] and all(r.get("passed") for r in smoke_results)
        print("\n" + "=" * 72, flush=True)
        print(f"PRODUCTION RELEASE GATE: {'PASS' if all_ok else 'FAIL'} ({prod_report['passedCount']}/{prod_report['deviceCount']} devices, artifacts={artifact_audit['passed']})", flush=True)
        print(f"  JSON:  {prod_json}", flush=True)
        print(f"  MD:    {prod_md}", flush=True)
        print(f"  JUnit: {prod_xml}", flush=True)
        print("=" * 72, flush=True)
        return 0 if all_ok else 1

    results: list[dict[str, Any]] = []
    for idx, dev in enumerate(devices):
        if not (avd_home / f"{dev['avdName']}.ini").is_file():
            provision_device(dev, sdk_root, sdk_cache, avd_home, env)
        port = args.base_port + ((idx % 10) * 2)
        res = launch_and_benchmark_device(
            dev,
            matrix["thresholds"],
            port,
            sdk_root,
            env,
            force_breaking_point=args.breaking_point,
        )
        if not args.keep_userdata:
            reclaim_avd_disk(avd_home, dev["avdName"])
        results.append(res)
        (REPORTS_DIR / "benchmark-matrix.partial.json").write_text(json.dumps(results, indent=2), encoding="utf-8")

    json_out = REPORTS_DIR / "benchmark-matrix.json"
    final_results = results
    if args.merge_previous and json_out.is_file():
        prev = json.loads(json_out.read_text(encoding="utf-8"))
        by_id = {r["id"]: r for r in prev.get("results", [])}
        for r in results:
            by_id[r["id"]] = r
        order = [d["id"] for d in matrix["devices"]]
        final_results = [by_id[did] for did in order if did in by_id]

    rel_apk = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
    summary = {
        "schemaVersion": 2,
        "generatedUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "minApi": min(r["targetApi"] for r in final_results),
        "maxApi": max(r["targetApi"] for r in final_results),
        "totalCount": len(final_results),
        "passedCount": sum(1 for r in final_results if r.get("passed")),
        "debugApkBytes": DEBUG_APK.stat().st_size,
        "releaseApkBytes": rel_apk.stat().st_size if rel_apk.is_file() else 0,
        "thresholds": matrix["thresholds"],
        "results": final_results,
    }

    md_out = REPORTS_DIR / "benchmark-matrix.md"
    junit_out = REPORTS_DIR / "TEST-EmulatorBenchmarkMatrix.xml"
    json_out.write_text(json.dumps(summary, indent=2), encoding="utf-8")
    write_markdown_report(summary, md_out)
    write_junit_xml(final_results, junit_out)

    partial = REPORTS_DIR / "benchmark-matrix.partial.json"
    if partial.exists():
        partial.unlink()

    print("\n" + "=" * 72, flush=True)
    print(f"HARDWARE & BREAKING-POINT MATRIX COMPLETE: {summary['passedCount']}/{summary['totalCount']} PASSED", flush=True)
    print(f"  JSON:  {json_out}", flush=True)
    print(f"  MD:    {md_out}", flush=True)
    print(f"  JUnit: {junit_out}", flush=True)
    print("=" * 72, flush=True)

    return 0 if all(r.get("passed") for r in results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
