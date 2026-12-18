"""Signs several manga extensions with the Yomori keystore and publishes them in the `repo` branch.

Run it through PUBLICAR_FUENTES.bat, which builds them first. The keystore password is asked once, kept only in
memory while this runs and handed to apksigner through an environment variable: it is never written anywhere.
"""
import getpass
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SOURCE_REPO = os.path.abspath(os.path.join(HERE, ".."))
REPO_DIR = os.path.abspath(os.path.join(SOURCE_REPO, "..", "ext-repo"))
KEYSTORE = os.path.join(SOURCE_REPO, "yomori-extension.keystore")
FINGERPRINT = "ffdd82d14d32b14c510a896f2143132b9d58df8b27a9fd4e65ce77175084ebac"
MODULES = ["olympusscanlation"]


def build_tools():
    sdk = os.environ.get("ANDROID_HOME") or os.path.join(os.environ["LOCALAPPDATA"], "Android", "Sdk")
    versions = sorted(os.listdir(os.path.join(sdk, "build-tools")), key=lambda v: [int(x) for x in re.findall(r"\d+", v)])
    return os.path.join(sdk, "build-tools", versions[-1])


def git(*args):
    print("> git", " ".join(args))
    if subprocess.run(["git", "-C", REPO_DIR, *args]).returncode != 0:
        sys.exit("git fallo, no se publico nada")


def read_version(module):
    gradle = open(os.path.join(HERE, module, "build.gradle.kts"), encoding="utf-8").read()
    return int(re.search(r"versionCode\s*=\s*(\d+)", gradle).group(1)), re.search(r'versionName\s*=\s*"([^"]+)"', gradle).group(1)


def sign(module, tools, env):
    built = os.path.join(HERE, module, "build", "outputs", "apk", "release", module + "-release.apk")
    out_dir = os.path.join(HERE, module, "build", "signed")
    os.makedirs(out_dir, exist_ok=True)
    aligned = os.path.join(out_dir, "aligned.apk")
    signed = os.path.join(out_dir, "signed.apk")
    if subprocess.run([os.path.join(tools, "zipalign.exe"), "-p", "-f", "4", built, aligned]).returncode != 0:
        sys.exit("zipalign fallo en " + module)
    command = [os.path.join(tools, "apksigner.bat"), "sign", "--ks", KEYSTORE, "--ks-pass", "env:YOMORI_PASS", "--out", signed]
    if os.environ.get("YOMORI_KEY_ALIAS"):
        command += ["--ks-key-alias", os.environ["YOMORI_KEY_ALIAS"]]
    if subprocess.run(command + [aligned], env=env).returncode != 0:
        sys.exit("No se pudo firmar %s (contrasena incorrecta?)" % module)
    certs = subprocess.run([os.path.join(tools, "apksigner.bat"), "verify", "--print-certs", signed], capture_output=True, text=True).stdout
    match = re.search(r"SHA-256 digest:\s*([0-9a-fA-F]+)", certs)
    if not match or match.group(1).lower() != FINGERPRINT:
        sys.exit("La firma de %s no coincide con la llave del repo. No se publica." % module)
    return signed


def update_json(path, update):
    full = os.path.join(REPO_DIR, path)
    if not os.path.exists(full):
        return
    with open(full, encoding="utf-8") as f:
        data = json.load(f)
    update(data)
    with open(full, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write("\n")


def publish(module, signed):
    package = "eu.kanade.tachiyomi.extension.es." + module
    apk_name = "es-%s-release.apk" % module
    code, version = read_version(module)
    for folder in ("apk", os.path.join("dist", "apk")):
        os.makedirs(os.path.join(REPO_DIR, folder), exist_ok=True)
        shutil.copyfile(signed, os.path.join(REPO_DIR, folder, apk_name))
    sha = hashlib.sha256(open(signed, "rb").read()).hexdigest()
    size_kb = round(os.path.getsize(signed) / 1024, 2)

    def bump_index(data):
        for ext in data["extensionList"]["extensions"]:
            if ext["packageName"] == package:
                ext["versionCode"] = str(code) if isinstance(ext.get("versionCode"), str) else code
                ext["versionName"] = version
                # Some entries also carry the legacy fields; keep them in step with the new file
                for key, value in (("code", code), ("version", version), ("hash", sha), ("size", size_kb)):
                    if key in ext:
                        ext[key] = value

    def bump_legacy(data):
        for ext in data.get("extensions", []):
            if ext.get("pkg") == package:
                ext.update({"code": code, "version": version, "hash": sha, "size": size_kb})
                for key, value in (("versionCode", code), ("versionName", version)):
                    if key in ext:
                        ext[key] = value

    for path in ("index.json", os.path.join("dist", "index.json")):
        update_json(path, bump_index)
    for path in ("repo.json", os.path.join("dist", "repo.json")):
        update_json(path, bump_legacy)
    return "%s %s" % (module, version)


def main():
    if not os.path.exists(KEYSTORE):
        sys.exit("No encuentro el keystore: %s" % KEYSTORE)
    if not os.path.isdir(REPO_DIR):
        sys.exit("No encuentro la copia de la rama repo: %s" % REPO_DIR)

    print("\nEscribe la contrasena del keystore Yomori (no se muestra ni se guarda).")
    env = dict(os.environ, YOMORI_PASS=getpass.getpass("Contrasena: "))
    tools = build_tools()
    signed = {module: sign(module, tools, env) for module in MODULES}
    del env["YOMORI_PASS"]
    print("Firmas verificadas.")

    git("fetch", "origin", "repo")
    git("checkout", "--detach", "origin/repo")
    done = [publish(module, signed[module]) for module in MODULES]
    git("add", "apk", "dist", "index.json", "repo.json")
    git("commit", "-m", "Manga repo: " + ", ".join(done))
    print("\nSubiendo a GitHub (rama repo)...")
    git("push", "origin", "HEAD:repo")
    print("\nListo: " + ", ".join(done))


if __name__ == "__main__":
    main()
