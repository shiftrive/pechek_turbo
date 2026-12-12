"""One-time, local copy from the original debug app to an unconfigured preview."""
import subprocess

SOURCE = "pechek.turbo"
DESTINATION = "pechek.turbo.preview"
FILE = "files/datastore/booth.preferences_pb"


def shell(command, data=b""):
    return subprocess.run(
        ["adb", "shell", "-T", command], input=data, stdout=subprocess.PIPE, check=True
    ).stdout


def migrate():
    settings = shell(f"run-as {SOURCE} cat {FILE}")
    if b"config" not in settings or b'"preset"' not in settings:
        raise SystemExit("Не удалось прочитать настройки старой версии.")
    shell(f"am force-stop {DESTINATION}")
    # Android can forbid hard links. Publish the verified file without replacing existing settings.
    prefix = f"run-as {DESTINATION} sh -c "
    temp = FILE + ".import"
    try:
        shell(prefix + f"'mkdir -p files/datastore && cat > {temp}'", settings)
        if shell(f"run-as {DESTINATION} cat {temp}") != settings:
            raise SystemExit("Ошибка проверки копии.")
        shell(prefix + f"'test ! -e {FILE} && mv -n {temp} {FILE} && test ! -e {temp}'")
    finally:
        shell(f"run-as {DESTINATION} rm -f {temp}")
    print("Настройки перенесены. Можно открыть версию 1.6.")


if __name__ == "__main__":
    try:
        migrate()
    except (OSError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"Копирование остановлено. Проверьте подключение и наличие настроек. {error}")
