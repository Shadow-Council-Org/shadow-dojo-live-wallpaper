#!/usr/bin/env python3
"""
Shadow Council Dojo — Multi-Device Android Emulator Benchmark Suite (API 26..36).

Orchestrates provisioning, headless hardware-accelerated emulator lifecycle, on-device
OpenGL ES 3.0 instrumentation benchmarking (DojoDeviceBenchmarkTest), cold-start +
memory telemetry, live wallpaper validation, strict threshold gating, and permanent
JSON / Markdown / JUnit XML report generation.

Invoked natively via Gradle:
    ./gradlew benchmarkEmulatorMatrix
    ./gradlew benchmarkEmulatorMatrix -PbenchmarkProvision=true
    ./gradlew benchmarkEmulatorMatrix -PbenchmarkDevices=api26_pixel2,api34_pixel8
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
from pathlib import Path
from typing import Any


REPO_ROOT = Path(__file__).resolve().parent.parent
MATRIX_PATH = REPO_ROOT / "tools" / "benchmark_matrix.json"
REPORTS_DIR = REPO_ROOT / "app" / "build" / "reports" / "emulator-benchmark"
SCREENSHOTS_DIR = REPORTS_DIR / "screenshots"

DEBUG_APK = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
TEST_APK = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "androidTest" / "debug" / "app-debug-androidTest.apk"
APP_ID = "com.shadowcouncildojo.livewallpaper"
TEST_RUNNER = "com.shadowcouncildojo.livewallpaper.test/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = "com.shadowcouncildojo.livewallpaper.DojoDeviceBenchmarkTest"


def resolve_sdk_root() -> Path:
    for env_key in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        val = os.environ.get(env_key)
        if val and Path(val).is_dir():
            return Path(val)
    if os.name == "nt":
        candidate = Path.home() / "AppData" / "Local" / "Android" / "Sdk"
    else:
        candidate = Path.home() / "Android" / "Sdk"
    if candidate.is_dir():
        return candidate
    raise RuntimeError("Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.")


def resolve_storage_roots(sdk_root: Path) -> tuple[Path, Path]:
    """
    Keep heavy system images and AVDs off tight C: / V: drives when D: is available,
    unless overridden by DOJO_BENCH_SDK_CACHE / DOJO_BENCH_AVD_HOME.
    """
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
    # system-images;android-26;default;x86_64 -> system-images/android-26/default/x86_64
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
    api_dir_name = pkg.split(";")[1]  # e.g., android-26
    rel = sysimage_rel_dir(pkg)
    sdk_img_dir = sdk_root / rel
    cache_img_dir = sdk_cache / rel

    sdkmanager = tool_path(sdk_root, "cmdline-tools", "latest", "bin", "sdkmanager")
    avdmanager = tool_path(sdk_root, "cmdline-tools", "latest", "bin", "avdmanager")

    if not sdk_img_dir.is_dir():
        if not cache_img_dir.is_dir():
            print(f"[provision] Downloading {pkg} into {sdk_cache} ...", flush=True)
            sdk_cache.mkdir(parents=True, exist_ok=True)
            proc = run_cmd(
                [str(sdkmanager), f"--sdk_root={sdk_cache}", pkg],
                env=env,
                timeout=900,
                input_text="y\n" * 10,
            )
            if proc.returncode != 0:
                raise RuntimeError(f"sdkmanager failed for {pkg}:\n{proc.stdout}\n{proc.stderr}")
        if sdk_cache.resolve() != sdk_root.resolve():
            ensure_junction(sdk_root / "system-images" / api_dir_name, sdk_cache / "system-images" / api_dir_name)
    else:
        print(f"[provision] System image already present: {pkg}", flush=True)

    avd_home.mkdir(parents=True, exist_ok=True)
    avd_name = device["avdName"]
    avd_ini = avd_home / f"{avd_name}.ini"
    avd_dir = avd_home / f"{avd_name}.avd"

    if not avd_ini.is_file() or not avd_dir.is_dir():
        print(f"[provision] Creating AVD {avd_name} ({device['deviceProfile']}, API {device['api']}) ...", flush=True)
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

    # Tune config.ini for deterministic headless hardware-accelerated benchmarking & small disk footprint
    cfg_path = avd_dir / "config.ini"
    if cfg_path.is_file():
        lines = cfg_path.read_text(encoding="utf-8", errors="replace").splitlines()
        overrides = {
            "hw.gpu.enabled": "yes",
            "hw.gpu.mode": "host",
            "hw.ramSize": "2048",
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


def wait_for_boot(adb: Path, serial: str, env: dict[str, str], timeout_sec: int = 210) -> float:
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
                    # Wait briefly for SurfaceFlinger & package manager stabilization
                    time.sleep(2.5)
                    return time.monotonic() - t0
        time.sleep(2.0)
    raise TimeoutError(f"Emulator {serial} did not complete boot within {timeout_sec}s")


def reclaim_avd_disk(avd_home: Path, avd_name: str) -> None:
    """
    Reclaims multi-GB runtime QEMU disk images after a benchmark run completes so
    running all 11 supported Android AVDs stays under a small disk footprint while
    preserving the AVD configuration and downloaded system images.
    """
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


def extract_bench_json(instr_stdout: str, adb: Path, serial: str, env: dict[str, str]) -> dict[str, Any]:
    # 1. Preferred: direct INSTRUMENTATION_STATUS output
    m = re.search(r"INSTRUMENTATION_STATUS:\s+dojo_benchmark_json=(\{.*\})", instr_stdout)
    if m:
        return json.loads(m.group(1))

    # 2. Fallback: read app-private filesDir via run-as
    cat_proc = run_cmd(
        [str(adb), "-s", serial, "shell", "run-as", APP_ID, "cat", "files/dojo_device_benchmark.json"],
        env=env,
        timeout=15,
    )
    if cat_proc.returncode == 0 and cat_proc.stdout.strip().startswith("{"):
        return json.loads(cat_proc.stdout.strip())

    # 3. Fallback: logcat BENCH_JSON= line
    lc = run_cmd([str(adb), "-s", serial, "logcat", "-d", "-s", "DojoBenchmark:I"], env=env, timeout=15)
    for line in reversed(lc.stdout.splitlines()):
        idx = line.find("BENCH_JSON=")
        if idx != -1:
            return json.loads(line[idx + len("BENCH_JSON=") :].strip())

    raise RuntimeError(f"Could not extract dojo_benchmark_json from instrumentation run.\nSTDOUT:\n{instr_stdout}")


def launch_and_benchmark_device(
    device: dict[str, Any],
    thresholds: dict[str, Any],
    port: int,
    sdk_root: Path,
    env: dict[str, str],
) -> dict[str, Any]:
    adb = tool_path(sdk_root, "platform-tools", "adb")
    emulator = tool_path(sdk_root, "emulator", "emulator")
    avd_name = device["avdName"]
    serial = f"emulator-{port}"
    dev_id = device["id"]

    result: dict[str, Any] = {
        "id": dev_id,
        "avdName": avd_name,
        "targetApi": device["api"],
        "androidVersion": device["androidVersion"],
        "deviceProfile": device["deviceProfile"],
        "formFactor": device["formFactor"],
        "milestone": device["milestone"],
        "passed": False,
        "failures": [],
    }

    gpu_modes = ["host", "swiftshader_indirect"]
    boot_ok = False
    emu_proc: subprocess.Popen[str] | None = None
    emu_log_path = REPORTS_DIR / f"{dev_id}_emulator.log"

    for gpu_mode in gpu_modes:
        emu_log_file = emu_log_path.open("w", encoding="utf-8")
        emu_cmd = [
            str(emulator),
            "-avd",
            avd_name,
            "-port",
            str(port),
            "-gpu",
            gpu_mode,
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
        print(f"\n[{dev_id}] Booting {avd_name} (API {device['api']}, {device['deviceProfile']}, gpu={gpu_mode}) on {serial} ...", flush=True)
        emu_proc = subprocess.Popen(
            emu_cmd,
            env=env,
            stdout=emu_log_file,
            stderr=subprocess.STDOUT,
            text=True,
        )
        try:
            boot_sec = wait_for_boot(adb, serial, env, timeout_sec=240)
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
        result["failures"].append("Emulator failed to boot in both host and swiftshader_indirect GPU modes")
        return result

    try:
        # Disable animations, keep screen awake, and reliably dismiss keyguard across API 26..36
        for prop in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            run_cmd([str(adb), "-s", serial, "shell", "settings", "put", "global", prop, "0"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "svc", "power", "stayon", "true"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "locksettings", "set-disabled", "true"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "224"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "wm", "dismiss-keyguard"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "82"], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "shell", "input", "swipe", "500", "1500", "500", "300", "200"], env=env, timeout=15)

        # 1. Install Debug APK + AndroidTest APK
        t_inst = time.monotonic()
        ins_app = run_cmd([str(adb), "-s", serial, "install", "-r", "-t", str(DEBUG_APK)], env=env, timeout=90)
        ins_test = run_cmd([str(adb), "-s", serial, "install", "-r", "-t", str(TEST_APK)], env=env, timeout=90)
        result["installSec"] = round(time.monotonic() - t_inst, 2)
        if ins_app.returncode != 0 or ins_test.returncode != 0:
            result["failures"].append(f"APK install failed: app={ins_app.stdout.strip()} {ins_app.stderr.strip()} test={ins_test.stdout.strip()}")
            return result

        # 2. Run On-Device OpenGL ES 3.0 + Direct Boot + Resource + EGL Recovery Instrumentation Suite
        run_cmd([str(adb), "-s", serial, "logcat", "-c"], env=env, timeout=15)
        print(f"[{dev_id}] Running {TEST_CLASS} (native GLES 3.0 multi-preset benchmark) ...", flush=True)
        t_bench = time.monotonic()
        instr = run_cmd(
            [
                str(adb),
                "-s",
                serial,
                "shell",
                "am",
                "instrument",
                "-w",
                "-r",
                "-e",
                "class",
                TEST_CLASS,
                TEST_RUNNER,
            ],
            env=env,
            timeout=300,
        )
        result["instrumentationSec"] = round(time.monotonic() - t_bench, 2)
        instr_ok = instr.returncode == 0 and "FAILURES!!!" not in instr.stdout and "Process crashed" not in instr.stdout
        if not instr_ok:
            result["failures"].append(f"Instrumentation test failed:\n{instr.stdout[-1200:]}")
            return result

        bench_json = extract_bench_json(instr.stdout, adb, serial, env)
        result["deviceMetrics"] = bench_json

        # 3. Live Settings Activity Cold Start + Memory Footprint + Visual Capture
        run_cmd([str(adb), "-s", serial, "shell", "am", "force-stop", APP_ID], env=env, timeout=15)
        run_cmd([str(adb), "-s", serial, "logcat", "-c"], env=env, timeout=15)
        cold_start_ms = -1
        wait_time_ms = -1
        try:
            start_proc = run_cmd(
                [str(adb), "-s", serial, "shell", "am", "start", "-S", "-W", "-n", f"{APP_ID}/.MainActivity"],
                env=env,
                timeout=35,
            )
            total_m = re.search(r"TotalTime:\s+(\d+)", start_proc.stdout)
            wait_m = re.search(r"WaitTime:\s+(\d+)", start_proc.stdout)
            if total_m:
                cold_start_ms = int(total_m.group(1))
            if wait_m:
                wait_time_ms = int(wait_m.group(1))
        except subprocess.TimeoutExpired:
            # Fallback for legacy API 26/27 headless keyguard quirk: launch without -W and parse Displayed logcat metric
            run_cmd([str(adb), "-s", serial, "shell", "input", "keyevent", "82"], env=env, timeout=10)
            run_cmd(
                [str(adb), "-s", serial, "shell", "am", "start", "-S", "-n", f"{APP_ID}/.MainActivity"],
                env=env,
                timeout=20,
            )

        time.sleep(3.0)
        lc = run_cmd([str(adb), "-s", serial, "logcat", "-d"], env=env, timeout=20)
        if cold_start_ms <= 0:
            disp_m = re.search(
                r"Displayed\s+com\.shadowcouncildojo\.livewallpaper/\.MainActivity:\s+\+(?:(\d+)s)?(\d+)ms",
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

        # Capture live screenshot
        SCREENSHOTS_DIR.mkdir(parents=True, exist_ok=True)
        shot_path = SCREENSHOTS_DIR / f"{dev_id}.png"
        shot = subprocess.run(
            [str(adb), "-s", serial, "exec-out", "screencap", "-p"],
            env=env,
            capture_output=True,
            timeout=20,
        )
        if shot.returncode == 0 and len(shot.stdout) > 512:
            png_sig = b"\x89PNG\r\n\x1a\n"
            png_idx = shot.stdout.find(png_sig)
            if png_idx >= 0:
                shot_path.write_bytes(shot.stdout[png_idx:])
                result["screenshot"] = str(shot_path.relative_to(REPO_ROOT)).replace("\\", "/")

        # Verify live logcat shader init + zero fatal crashes
        crashes = len(re.findall(r"FATAL EXCEPTION|AndroidRuntime:.*com\.shadowcouncildojo", lc.stdout))
        shader_init_logged = "OpenGL ES 3.0 Dojo shader initialized cleanly" in lc.stdout
        result["crashCount"] = crashes
        result["activityShaderInitLogged"] = shader_init_logged
        if crashes > 0 or not shader_init_logged:
            (REPORTS_DIR / f"{dev_id}_logcat.txt").write_text(lc.stdout, encoding="utf-8", errors="replace")

        # 4. Evaluate Strict Threshold Gates
        is_sw = bool(bench_json.get("isSoftwareRenderer", False))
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
        sat_budget = thresholds["maxSoftwareDefaultP95Ms"] * 2.0 if is_sw else thresholds["maxHostGpuSatsuiP95Ms"]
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
        print(
            f"[{dev_id}] {status_str} | API {bench_json.get('apiLevel')} | "
            f"{bench_json.get('displayWidth')}x{bench_json.get('displayHeight')} | "
            f"GPU={bench_json.get('glRenderer')} | "
            f"Default={def_sc.get('meanMs')}ms (p95={def_sc.get('p95Ms')}ms, {def_sc.get('fps')}fps) | "
            f"Satsui={sat_sc.get('meanMs')}ms | Land={land_sc.get('meanMs')}ms | "
            f"Init={bench_json.get('glInitMs')}ms | ColdStart={cold_start_ms}ms | "
            f"Dalvik={mem['dalvikHeapMb']}MB PSS={mem['totalPssMb']}MB",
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
    total_time = sum((r.get("bootSec", 0.0) + r.get("instrumentationSec", 0.0)) for r in results)
    suite.set("time", f"{total_time:.2f}")

    for r in results:
        tc = ET.SubElement(suite, "testcase")
        tc.set("classname", "EmulatorBenchmarkMatrix")
        tc.set("name", f"{r['id']}_api{r['targetApi']}_{r['deviceProfile']}")
        tc.set("time", f"{r.get('instrumentationSec', 0.0):.2f}")
        if not r.get("passed"):
            fail = ET.SubElement(tc, "failure")
            fail.set("message", "; ".join(r.get("failures", ["Unknown failure"])))
            fail.text = json.dumps(r, indent=2)

    tree = ET.ElementTree(suite)
    ET.indent(tree, space="  ")
    tree.write(out_path, encoding="utf-8", xml_declaration=True)


def write_markdown_report(summary: dict[str, Any], out_path: Path) -> None:
    lines = [
        "# Shadow Council Dojo — Supported Android Device Benchmark Matrix",
        "",
        f"- **Generated UTC**: `{summary['generatedUtc']}`",
        f"- **Coverage**: `{summary['passedCount']}/{summary['totalCount']}` supported Android devices passed (`API {summary['minApi']}..{summary['maxApi']}`)",
        f"- **APK**: `{summary['debugApkBytes']:,}` bytes debug / `{summary['releaseApkBytes']:,}` bytes release",
        "",
        "| Device | API | Res | GPU Renderer | Init (ms) | Default mean/p95 (ms) | Satsui mean/p95 (ms) | Landscape mean (ms) | Cold Start (ms) | Dalvik / PSS (MB) | Status |",
        "|---|---|---|---|---:|---:|---:|---:|---:|---:|---|",
    ]
    for r in summary["results"]:
        dm = r.get("deviceMetrics", {})
        sc = dm.get("scenarios", {})
        d_sc = sc.get("dojo_default_portrait", {})
        s_sc = sc.get("satsui_full_portrait", {})
        l_sc = sc.get("dojo_default_landscape", {})
        mem = r.get("memory", {})
        res = f"{dm.get('displayWidth', '?')}x{dm.get('displayHeight', '?')}"
        gpu = str(dm.get("glRenderer", "n/a"))
        if len(gpu) > 28:
            gpu = gpu[:25] + "..."
        status = "PASS" if r.get("passed") else "FAIL"
        lines.append(
            f"| `{r['id']}` ({r['formFactor']}) | `{r['targetApi']}` ({r['androidVersion']}) | `{res}` | `{gpu}` | "
            f"{dm.get('glInitMs', '-')} | {d_sc.get('meanMs', '-')} / {d_sc.get('p95Ms', '-')} | "
            f"{s_sc.get('meanMs', '-')} / {s_sc.get('p95Ms', '-')} | {l_sc.get('meanMs', '-')} | "
            f"{r.get('coldStartMs', '-')} | {mem.get('dalvikHeapMb', '-')} / {mem.get('totalPssMb', '-')} | **{status}** |"
        )
    out_path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Android Emulator Multi-Device Benchmark Suite")
    parser.add_argument("--provision", action="store_true", help="Provision missing system images and AVDs before running")
    parser.add_argument("--provision-only", action="store_true", help="Only provision missing system images and AVDs")
    parser.add_argument("--devices", type=str, default="", help="Comma-separated device IDs from benchmark_matrix.json")
    parser.add_argument("--base-port", type=int, default=5570, help="Starting emulator console port (even integer)")
    parser.add_argument("--keep-userdata", action="store_true", help="Keep per-AVD runtime userdata-qemu images on disk")
    args = parser.parse_args()

    matrix = json.loads(MATRIX_PATH.read_text(encoding="utf-8"))
    devices = matrix["devices"]
    if args.devices.strip():
        wanted = {d.strip() for d in args.devices.split(",") if d.strip()}
        devices = [d for d in devices if d["id"] in wanted]
        if not devices:
            print(f"ERROR: No matching device IDs in {wanted}", file=sys.stderr)
            return 2

    sdk_root = resolve_sdk_root()
    sdk_cache, avd_home = resolve_storage_roots(sdk_root)
    env = build_env(sdk_root, avd_home)
    REPORTS_DIR.mkdir(parents=True, exist_ok=True)

    print(f"SDK_ROOT={sdk_root} | SDK_CACHE={sdk_cache} | AVD_HOME={avd_home}", flush=True)

    if args.provision or args.provision_only:
        for dev in devices:
            provision_device(dev, sdk_root, sdk_cache, avd_home, env)
        if args.provision_only:
            print(f"Provisioned {len(devices)} supported device emulator(s).", flush=True)
            return 0

    if not DEBUG_APK.is_file() or not TEST_APK.is_file():
        print("ERROR: Debug or AndroidTest APK missing. Run `./gradlew assembleDebug assembleDebugAndroidTest` first.", file=sys.stderr)
        return 2

    results: list[dict[str, Any]] = []
    for idx, dev in enumerate(devices):
        # Ensure AVD exists even if --provision wasn't explicitly passed
        if not (avd_home / f"{dev['avdName']}.ini").is_file():
            provision_device(dev, sdk_root, sdk_cache, avd_home, env)
        port = args.base_port + (idx * 2)
        res = launch_and_benchmark_device(dev, matrix["thresholds"], port, sdk_root, env)
        if not args.keep_userdata:
            reclaim_avd_disk(avd_home, dev["avdName"])
        results.append(res)
        # Incremental checkpoint save after each device
        (REPORTS_DIR / "benchmark-matrix.partial.json").write_text(json.dumps(results, indent=2), encoding="utf-8")

    rel_apk = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
    summary = {
        "schemaVersion": 1,
        "generatedUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "minApi": min(d["api"] for d in devices),
        "maxApi": max(d["api"] for d in devices),
        "totalCount": len(results),
        "passedCount": sum(1 for r in results if r.get("passed")),
        "debugApkBytes": DEBUG_APK.stat().st_size,
        "releaseApkBytes": rel_apk.stat().st_size if rel_apk.is_file() else 0,
        "thresholds": matrix["thresholds"],
        "results": results,
    }

    json_out = REPORTS_DIR / "benchmark-matrix.json"
    md_out = REPORTS_DIR / "benchmark-matrix.md"
    junit_out = REPORTS_DIR / "TEST-EmulatorBenchmarkMatrix.xml"
    json_out.write_text(json.dumps(summary, indent=2), encoding="utf-8")
    write_markdown_report(summary, md_out)
    write_junit_xml(results, junit_out)

    partial = REPORTS_DIR / "benchmark-matrix.partial.json"
    if partial.exists():
        partial.unlink()

    print("\n" + "=" * 72, flush=True)
    print(f"BENCHMARK MATRIX COMPLETE: {summary['passedCount']}/{summary['totalCount']} PASSED", flush=True)
    print(f"  JSON:  {json_out}", flush=True)
    print(f"  MD:    {md_out}", flush=True)
    print(f"  JUnit: {junit_out}", flush=True)
    print("=" * 72, flush=True)

    return 0 if summary["passedCount"] == summary["totalCount"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
