import argparse
import os
import re
import subprocess
import sys
import urllib.request
import zipfile
import shutil

APP_NAME = "Max"
SOURCE_DIR = "src"
JAVA_FILE = os.path.join(SOURCE_DIR, f"{APP_NAME}.java")
CLASSES_DIR = "build_classes"
LIB_DIR = "lib"
DEFAULT_VERSION = "1.0.0"

CLDC_JAR_URL = "https://repo1.maven.org/maven2/org/microemu/cldcapi11/2.0.3/cldcapi11-2.0.3.jar"
MIDP_JAR_URL = "https://repo1.maven.org/maven2/org/microemu/microemu-midp/2.0.4/microemu-midp-2.0.4.jar"
JSR75_JAR_URL = "https://repo1.maven.org/maven2/org/microemu/microemu-jsr-75/2.0.4/microemu-jsr-75-2.0.4.jar"
PROGUARD_JAR_URL = "https://repo1.maven.org/maven2/net/sf/proguard/proguard/4.4/proguard-4.4.jar"

# Строка с версией в заголовке главной формы внутри src/Max.java: new Form("Max v1.0.0")
ABOUT_RE = re.compile(r'(new\s+Form\(\s*")' + re.escape(APP_NAME) + r' v[^"]*("\s*\))')
VERSION_RE = re.compile(r"^\s*MIDlet-Version\s*:\s*(\S+)\s*$", re.IGNORECASE | re.MULTILINE)


# ---------- Версия ----------

def version_tuple(v):
    nums = [int(x) for x in re.findall(r"\d+", v)]
    return tuple(nums + [0] * (3 - len(nums)))


def read_jad_version(path):
    """Версия из готового .jad (MIDlet-Version) или None, если файла нет или версии в нём нет."""
    if not os.path.exists(path):
        return None
    with open(path, "rb") as f:
        text = f.read().decode("iso-8859-1")
    m = VERSION_RE.search(text)
    return m.group(1) if m else None


def read_java_version():
    """Версия из заголовка формы в src/Max.java (например Max v1.0.9 или v1.09) или None."""
    if not os.path.exists(JAVA_FILE):
        return None
    with open(JAVA_FILE, "r", encoding="utf-8", errors="replace") as f:
        m = re.search(r'new\s+Form\(\s*"' + re.escape(APP_NAME) + r' v([^"]*)"\s*\)', f.read())
    return m.group(1) if m else None


def current_version():
    """Самая свежая версия из .jad обеих сборок; если их нет, то из src/Max.java; иначе по умолчанию."""
    found = []
    for name in (f"{APP_NAME}.jad", f"{APP_NAME}_s40_fix.jad"):
        v = read_jad_version(name)
        if v:
            found.append(v)
    if found:
        return max(found, key=version_tuple)
    jv = read_java_version()
    if jv:
        nums = re.findall(r"\d+", jv)
        # Старый формат "1.09" читаем как 1.0.9
        if len(nums) == 2 and len(nums[1]) == 2:
            return f"{nums[0]}.{nums[1][0]}.{int(nums[1][1])}"
        return ".".join(nums) if nums else DEFAULT_VERSION
    return DEFAULT_VERSION


def bump(v):
    parts = [int(x) for x in re.findall(r"\d+", v)] or [1, 0, 0]
    while len(parts) < 3:
        parts.append(0)
    parts[-1] += 1
    return ".".join(str(p) for p in parts)


def write_java_version(ver):
    """Меняет цифру версии в заголовке формы файла src/Max.java. Возвращает True, если строка найдена."""
    with open(JAVA_FILE, "r", encoding="utf-8", errors="replace", newline="") as f:
        src = f.read()
    new_src, n = ABOUT_RE.subn(lambda m: f'{m.group(1)}{APP_NAME} v{ver}{m.group(2)}', src, count=1)
    if n == 0:
        return False
    with open(JAVA_FILE, "w", encoding="utf-8", newline="") as f:
        f.write(new_src)
    return True


def choose_version(args):
    cur = current_version()
    if args.version:
        return args.version
    if args.bump:
        return bump(cur)
    if args.no_bump or not sys.stdin.isatty():
        return cur
    nxt = bump(cur)
    ans = input(f"Текущая версия {cur}. Поднять до {nxt}? [y = да / N = нет, оставить {cur} / или введи свою]: ").strip()
    if ans.lower() in ("y", "yes", "д", "да"):
        return nxt
    if re.fullmatch(r"\d+(\.\d+){1,3}", ans):
        return ans
    return cur


# ---------- Иконка и настройки ----------

def ensure_icon(path="icon.png", size=32):
    """Если icon.png нет, рисует простую заглушку (градиент с рамкой), чтобы манифест не ссылался в пустоту."""
    if os.path.exists(path):
        return
    import struct
    import zlib
    rows = bytearray()
    for y in range(size):
        rows.append(0)  # фильтр строки: none
        for x in range(size):
            if x < 2 or y < 2 or x >= size - 2 or y >= size - 2:
                rows += bytes((235, 240, 255))
            else:
                rows += bytes((50 + y * 3, 70 + x * 2, 200 - y * 2))

    def chunk(tag, data):
        body = tag + data
        return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(rows), 9))
    png += chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(png)
    print(f"[+] {path} не найден, создана иконка-заглушка")


def check_settings():
    """Предупреждает, если в src/Max.java остались значения-заглушки."""
    with open(JAVA_FILE, "r", encoding="utf-8", errors="replace") as f:
        text = f.read()
    for marker in ("SUBDOMAIN", "YOUR_APP_KEY"):
        if marker in text:
            print(f"[!] В {JAVA_FILE} осталась заглушка {marker}: впиши адрес прокси и APP_KEY в блоке НАСТРОЙКИ")


# ---------- Зависимости ----------

def download_deps():
    os.makedirs(LIB_DIR, exist_ok=True)
    cldc_path = os.path.join(LIB_DIR, "cldcapi11.jar")
    midp_path = os.path.join(LIB_DIR, "midp20.jar")
    jsr75_path = os.path.join(LIB_DIR, "jsr75.jar")
    proguard_path = os.path.join(LIB_DIR, "proguard.jar")

    headers = {'User-Agent': 'Mozilla/5.0'}
    deps = [
        (CLDC_JAR_URL, cldc_path),
        (MIDP_JAR_URL, midp_path),
        (JSR75_JAR_URL, jsr75_path),
        (PROGUARD_JAR_URL, proguard_path)
    ]

    for url, path in deps:
        if not os.path.exists(path) or os.path.getsize(path) < 1000:
            print(f"[-] Скачиваю {os.path.basename(path)}...")
            req = urllib.request.Request(url, headers=headers)
            with urllib.request.urlopen(req) as resp, open(path, 'wb') as f:
                f.write(resp.read())

    return cldc_path, midp_path, jsr75_path, proguard_path


# ---------- Сборка ----------

def manifest_attributes(version, is_s40):
    attributes = [
        ("Manifest-Version", "1.0"),
        ("Created-By", "1.0 (Sun Microsystems Inc.)"),
        ("MIDlet-Name", APP_NAME),
        ("MIDlet-Version", version),
        ("MIDlet-Vendor", "Bebrarush"),
        ("MicroEdition-Profile", "MIDP-2.0"),
        ("MicroEdition-Configuration", "CLDC-1.1"),
    ]
    if is_s40:
        # Строгий набор для S40 без лишних тач-тегов, ломающих валидатор
        attributes.append(("MIDlet-1", f"{APP_NAME}, icon.png, {APP_NAME}"))
    else:
        # Симбиан-версия со старыми параметрами
        attributes.extend([
            ("Ant-Version", "Apache Ant 1.7.1"),
            ("MIDlet-1", f"{APP_NAME}, icon.png, {APP_NAME}"),
            ("Nokia-Touch-Support", "true"),
            ("UseNativeTextInput", "false"),
            ("Touch-Screen-Device", "touch"),
            ("MIDlet-Permissions", "javax.microedition.io.Connector.http,javax.microedition.io.Connector.https"),
        ])
    return attributes

def create_jar(jar_name, target_dir, version, wtk_style=False, is_s40=False, write_jad=True):
    jad_name = jar_name.replace(".jar", ".jad")
    attributes = manifest_attributes(version, is_s40)

    manifest_lines = [f"{k}: {v}" for k, v in attributes]
    manifest_lines.append("")  # Пустая строка в конце обязательна

    # Строго бинарная запись в iso-8859-1 без дублирования \r\r\n
    manifest_bytes = "\r\n".join(manifest_lines).encode("iso-8859-1")

    with zipfile.ZipFile(jar_name, "w", zipfile.ZIP_DEFLATED) as jar:
        # MANIFEST.MF всегда идет самым первым в архиве
        jar.writestr("META-INF/MANIFEST.MF", manifest_bytes)

        if wtk_style:
            all_files = []
            for root, dirs, files in os.walk(target_dir):
                for file in files:
                    if file.endswith(".class"):
                        full_path = os.path.join(root, file)
                        arcname = os.path.relpath(full_path, target_dir).replace("\\", "/")
                        all_files.append((full_path, arcname))

            for file in os.listdir("."):
                if file.lower().endswith(".png"):
                    all_files.append((file, file))

            all_files.sort(key=lambda x: x[1])
            for src, arcname in all_files:
                jar.write(src, arcname)
        else:
            for root, dirs, files in os.walk(target_dir):
                for file in files:
                    if file.upper() == "MANIFEST.MF" and os.path.basename(root).upper() == "META-INF":
                        continue  # манифест уже записан выше
                    full_path = os.path.join(root, file)
                    arcname = os.path.relpath(full_path, target_dir).replace("\\", "/")
                    jar.write(full_path, arcname)

            for file in os.listdir("."):
                if file.lower().endswith(".png"):
                    jar.write(file, file)

    if not write_jad:
        return
    jar_size = os.path.getsize(jar_name)
    jad_lines = [f"{k}: {v}" for k, v in attributes]
    jad_lines.append(f"MIDlet-Jar-URL: {jar_name}")
    jad_lines.append(f"MIDlet-Jar-Size: {jar_size}")
    jad_lines.append("")

    jad_bytes = "\r\n".join(jad_lines).encode("iso-8859-1")
    with open(jad_name, "wb") as f:
        f.write(jad_bytes)


def build_variant(final_jar, version, proguard, bootclasspath, is_s40, wtk_style):
    """Одна сборка: сырой jar, преверификация ProGuard (обязательна), финальная упаковка. True при успехе."""
    tag = final_jar.replace(".jar", "")
    temp_raw = f"{tag}_temp_raw.jar"
    pre_jar = f"{tag}_preverified.jar"
    extract_dir = f"build_{tag}"

    create_jar(temp_raw, CLASSES_DIR, version, wtk_style=False, is_s40=is_s40, write_jad=False)

    print(f"[-] Преверификация ProGuard: {final_jar}...")
    pg_cmd = [
        "java", "-jar", proguard,
        "-injars", temp_raw,
        "-outjars", pre_jar,
        "-libraryjars", bootclasspath,
        "-microedition",
        "-dontobfuscate",
        "-dontshrink",
        "-dontoptimize",
        "-keep", f"public class {APP_NAME} extends javax.microedition.midlet.MIDlet {{ public *; }}"
    ]
    pg_res = subprocess.run(pg_cmd, capture_output=True, text=True)
    if os.path.exists(temp_raw):
        os.remove(temp_raw)

    if pg_res.returncode != 0 or not os.path.exists(pre_jar):
        print(f"[!] Ошибка ProGuard для {final_jar} (сборка без преверификации не выпускается):\n", pg_res.stderr or pg_res.stdout)
        if os.path.exists(pre_jar):
            os.remove(pre_jar)
        return False

    if os.path.exists(extract_dir):
        shutil.rmtree(extract_dir)
    os.makedirs(extract_dir, exist_ok=True)
    with zipfile.ZipFile(pre_jar, "r") as zf:
        zf.extractall(extract_dir)
    os.remove(pre_jar)

    create_jar(final_jar, extract_dir, version, wtk_style=wtk_style, is_s40=is_s40)
    shutil.rmtree(extract_dir)
    print(f"[+] Готово: {final_jar} + {tag}.jad (версия {version}, преверифицирован)")
    return True


def main():
    parser = argparse.ArgumentParser(description="Сборка Max: Symbian (Max.jar) и S40 (Max_s40_fix.jar), обе с преверификацией")
    g = parser.add_mutually_exclusive_group()
    g.add_argument("--bump", action="store_true", help="поднять версию без вопроса")
    g.add_argument("--no-bump", action="store_true", help="оставить текущую версию без вопроса")
    g.add_argument("--version", help="задать версию вручную, например 1.1.0")
    args = parser.parse_args()

    print(f"=== {APP_NAME} Builder ===")
    if not os.path.exists(JAVA_FILE):
        print(f"[!] Ошибка: {JAVA_FILE} не найден!")
        return

    check_settings()
    ensure_icon()
    version = choose_version(args)
    print(f"[i] Версия сборки: {version}")

    # Версия в окне About меняется только когда она действительно изменилась, и до компиляции
    if read_java_version() != version:
        if write_java_version(version):
            print(f'[+] В {JAVA_FILE} обновлена строка new Form("{APP_NAME} v{version}")')
        else:
            print(f'[!] В {JAVA_FILE} не найдена строка new Form("{APP_NAME} v...") - версия в заголовке не изменена')

    if os.path.exists(CLASSES_DIR):
        shutil.rmtree(CLASSES_DIR)
    os.makedirs(CLASSES_DIR, exist_ok=True)

    cldc, midp, jsr75, proguard = download_deps()
    sep = ';' if os.name == 'nt' else ':'
    bootclasspath = f"{cldc}{sep}{midp}{sep}{jsr75}"

    print("[-] Компиляция Java 1.3...")
    java_files = sorted(
        os.path.join(SOURCE_DIR, name)
        for name in os.listdir(SOURCE_DIR)
        if name.endswith(".java")
    )
    if not java_files:
        print(f"[!] Ошибка: Java-файлы в папке {SOURCE_DIR} не найдены!")
        return
    javac_cmd = [
        "javac",
        "-source", "1.3",
        "-target", "1.3",
        "-encoding", "UTF-8",
        "-bootclasspath", bootclasspath,
        "-d", CLASSES_DIR,
    ] + java_files
    res = subprocess.run(javac_cmd, capture_output=True, text=True)
    if res.returncode != 0:
        print("[!] Ошибка javac:\n", res.stderr)
        return

    ok_sym = build_variant(f"{APP_NAME}.jar", version, proguard, bootclasspath, is_s40=False, wtk_style=False)
    ok_s40 = build_variant(f"{APP_NAME}_s40_fix.jar", version, proguard, bootclasspath, is_s40=True, wtk_style=True)

    if ok_sym and ok_s40:
        print("[+] Обе сборки готовы. Для обновления по воздуху загрузи в релиз GitHub оба .jar и оба .jad.")
    else:
        print("[!] Часть сборок не создана, смотри ошибки выше.")


if __name__ == "__main__":
    main()